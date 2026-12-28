package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import org.apache.hc.core5.http.HttpVersion
import org.apache.hc.core5.http.message.BasicClassicHttpRequest
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Disposable hosted debug-only test. Server and client both bind/connect only
 * to the owned device's literal IPv4 loopback; the synthetic TLS peer name
 * is never resolved or sent anywhere outside this connection.
 */
class AndroidOriginalPlatformTlsDeviceTest {
    private val goodHost="inventory-fixture.invalid"
    private val loopback=InetAddress.getByAddress(byteArrayOf(127,0,0,1))
    private val expectedGet=("GET /fixture HTTP/1.1\r\nHost: $goodHost\r\nConnection: close\r\n\r\n")
        .toByteArray(Charsets.US_ASCII)
    private fun marker(value:String){
        val bundle=Bundle();bundle.putString("original_install_fence",value)
        InstrumentationRegistry.getInstrumentation().sendStatus(2,bundle)
    }
    private fun fixture(){
        val i=InstrumentationRegistry.getInstrumentation()
        val app=i.targetContext.applicationContext
        assertEquals("synthetic-original-platform-tls",InstrumentationRegistry.getArguments().getString("qaFixture"))
        assertEquals("cn.levanll.inventory",app.packageName)
        assertEquals("cn.levanll.inventory.test",i.context.packageName)
        assertEquals(Process.myUid(),app.applicationInfo.uid)
        assertTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)
        assertEquals(24,app.applicationInfo.minSdkVersion);assertEquals(34,app.applicationInfo.targetSdkVersion)
        val info=app.packageManager.getPackageInfo(app.packageName,0)
        assertEquals("1.4.4",info.versionName);assertEquals(10L,info.longVersionCode)
        assertEquals(34,Build.VERSION.SDK_INT);assertEquals("ranchu",Build.HARDWARE)
        assertEquals("sdk_gphone64_x86_64",Build.MODEL)
        assertEquals("google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys",Build.FINGERPRINT)
        terminal()
    }
    private fun terminal(){
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertTrue(app.databaseList().isEmpty())
        assertTrue(app.packageManager.packageInstaller.mySessions.isEmpty())
    }
    private fun serverContext(foreign:Boolean):SSLContext{
        val password="synthetic-only".toCharArray()
        val asset=if(foreign)"qa-server-foreign.p12" else "qa-server-good.p12"
        val keys=KeyStore.getInstance("PKCS12")
        InstrumentationRegistry.getInstrumentation().context.assets.open(asset).use{keys.load(it,password)}
        assertEquals(1,keys.size())
        val km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply{init(keys,password)}
        password.fill('\u0000')
        return SSLContext.getInstance("TLS").apply{init(km.keyManagers,null,null)}
    }

    private data class Observation(val accepted:Int,val bytes:ByteArray,val delivered:Boolean)
    private fun server(listener:SSLServerSocket,reply:ByteArray?,expectHttp:Boolean,closeAfterReply:Boolean):Observation{
        var accepted=0
        val bytes=ByteArrayOutputStream()
        var delivered=false
        listener.accept().use{connection->
            accepted++
            val socket=connection as SSLSocket
            assertEquals(loopback,socket.inetAddress)
            socket.soTimeout=8000
            try{
                socket.startHandshake()
                if(expectHttp){
                    val input=socket.inputStream
                    while(bytes.size()<expectedGet.size){
                        val n=input.read();if(n<0)break
                        bytes.write(n)
                    }
                    assertArrayEquals(expectedGet,bytes.toByteArray())
                    val output=socket.outputStream
                    output.write(reply?:error("missing synthetic response"));output.flush()
                    delivered=true
                    // The client reads one fixed-length response then closes.
                    // No second HTTP request is permitted on this connection.
                    if(!closeAfterReply)assertEquals(-1,input.read())
                }else{
                    // Successful TLS handshake alone does not authorize HTTP.
                    // The client must reject before writing any HTTP byte.
                    val n=socket.inputStream.read()
                    if(n>=0)bytes.write(n)
                    assertEquals(-1,n)
                }
            }catch(e:SSLException){
                if(expectHttp)throw e
                // Expected peer handshake/closure rejection. Exact negative
                // client exception and zero HTTP bytes are independently required.
                assertEquals(0,bytes.size())
            }
        }
        listener.soTimeout=300
        try{listener.accept().use{accepted++};fail("unexpected extra connection")}
        catch(_:SocketTimeoutException){}
        return Observation(accepted,bytes.toByteArray(),delivered)
    }

    private fun one(host:String,foreign:Boolean,reply:ByteArray?,status:Int?,body:ByteArray?=null){
        val expectHttp=reply!=null
        val listener=serverContext(foreign).serverSocketFactory.createServerSocket(0,1,loopback) as SSLServerSocket
        try{
            assertEquals(loopback,listener.inetAddress)
            listener.soTimeout=8000
            val task=FutureTask{server(listener,reply,expectHttp,expectHttp&&status==null)}
            val thread=Thread(task,"inventory-synthetic-tls-server").apply{isDaemon=true;start()}
            try{
                Socket(Proxy.NO_PROXY).use{raw->
                    raw.soTimeout=8000
                    raw.connect(InetSocketAddress(loopback,listener.localPort),8000)
                    assertEquals(loopback,raw.inetAddress)
                    val created=ApacheOriginalUpdateWire.PlatformTls.create(raw,host)
                    created.use{layer->
                        val tls=layer as SSLSocket
                        val protocols=ApacheOriginalUpdateWire.PlatformTls.configure(tls,host)
                        if(!expectHttp){
                            try{
                                tls.startHandshake()
                                ApacheOriginalUpdateWire.PlatformTls.verifySession(tls,protocols)
                                fail("untrusted TLS peer accepted")
                            }catch(_:SSLHandshakeException){}catch(_:SSLPeerUnverifiedException){}
                        }else{
                            tls.startHandshake()
                            ApacheOriginalUpdateWire.PlatformTls.verifySession(tls,protocols)
                            val conn=ApacheOriginalUpdateWire.FramedConnection()
                            conn.bindOwnedStreams(tls,tls.inputStream,tls.outputStream)
                            val get=BasicClassicHttpRequest("GET","/fixture")
                            get.version=HttpVersion.HTTP_1_1
                            get.setHeader("Host",goodHost);get.setHeader("Connection","close")
                            conn.sendRequestHeader(get);conn.flush()
                            if(status==null){
                                try{conn.receiveFramed();fail("malformed response accepted")}
                                catch(e:IOException){
                                    assertEquals(IOException::class.java,e.javaClass)
                                    assertEquals("update raw header refused",e.message)
                                }
                            }else{
                                val response=conn.receiveFramed()
                                assertEquals(status.toInt(),response.code)
                                assertArrayEquals(body?:byteArrayOf(),response.entity.content.readBytes())
                            }
                        }
                    }
                }
                val observed=task.get(25,TimeUnit.SECONDS)
                thread.join(1000)
                assertFalse(thread.isAlive)
                assertEquals(1,observed.accepted)
                assertEquals(expectHttp,observed.delivered)
                assertArrayEquals(if(expectHttp)expectedGet else byteArrayOf(),observed.bytes)
            }finally{
                // On failure the listener is closed once by the outer owner;
                // the server's own accept/read deadlines remain bounded.
                if(thread.isAlive)thread.join(18000)
                assertFalse(thread.isAlive)
            }
        }finally{listener.close()}
    }

    @Test fun actualPlatformTlsTrustedHostStrictFramedRoundtrip(){
        fixture();marker("IDENTITY_NO_DB_NO_SESSION")
        val body=byteArrayOf(0,13,10,-1,9,32)
        one(goodHost,false,"HTTP/1.1 200 OK\r\nContent-Length: 6\r\n\r\n".toByteArray(Charsets.US_ASCII)+body,200,body)
        marker("TRUSTED_HOST_BINARY_200_ONE_HTTP")
        one(goodHost,false,"HTTP/1.1 302 Found\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII),302)
        marker("TRUSTED_HOST_EMPTY_302_ONE_HTTP")
        one(goodHost,false,"HTTP/1.1 302 Found\r\nContent-Length: 0\r\n".toByteArray(Charsets.US_ASCII),null)
        marker("TRUNCATED_EMPTY_302_REFUSED")
        one(goodHost,false,"HTTP/1.1 200 OK\r\nContent-Length: 1\r\nX: a\r\n folded\r\n\r\nx".toByteArray(Charsets.US_ASCII),null)
        marker("OBS_FOLD_REFUSED")
        terminal();marker("TERMINAL_LOOPBACK_NO_DB_NO_SESSION")
    }

    @Test fun actualPlatformTlsWrongHostAndForeignCaNeverSendHttp(){
        fixture();marker("IDENTITY_NO_DB_NO_SESSION")
        one("wrong-fixture.invalid",false,null,null)
        marker("SAME_CA_WRONG_HOST_REFUSED_ZERO_HTTP")
        one(goodHost,true,null,null)
        marker("FOREIGN_CA_MATCHING_HOST_REFUSED_ZERO_HTTP")
        terminal();marker("TERMINAL_LOOPBACK_NO_DB_NO_SESSION")
    }
}
