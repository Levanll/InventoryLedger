package cn.levanll.inventory.domain

import org.junit.Assert.*
import org.junit.Test

class OriginalInstallFenceTest {
    private val target=OriginalInstallFence.Target("1.4.4",10,"1.4.5",11,12345,"ab".repeat(32))
    private val session=OriginalInstallFence.Session(42,123456L)
    private val records=listOf(
        OriginalInstallFence.Record(target,OriginalInstallFence.Phase.CREATING),
        OriginalInstallFence.Record(target,OriginalInstallFence.Phase.CREATED,session),
        OriginalInstallFence.Record(target,OriginalInstallFence.Phase.SOURCE_RETIRED,session),
        OriginalInstallFence.Record(target,OriginalInstallFence.Phase.COMMIT_RESERVED,session)
    )
    @Test fun exactCanonicalAppendPrefixesAndTornMarkerAlwaysHoldEvidence() {
        val f=OriginalInstallFence
        for(r in records)assertEquals(r,f.decode(f.encode(r)!!))
        for(i in 0 until records.lastIndex){
            val before=f.encode(records[i])!!
            val after=f.encode(records[i+1])!!
            val suffix=f.next(records[i],records[i+1])!!
            assertArrayEquals(after,before+suffix)
            for(n in 1 until suffix.size){
                // Any partial append is unknown, never an absent/clear state.
                assertNull(f.decode(before+suffix.copyOf(n)))
            }
            assertNull(f.next(records[i+1],records[i]))
        }
        assertNull(f.next(records[0],records[2]))
        assertNull(f.next(records[2],records[3].copy(session=session.copy(id=43))))
        assertNull(f.next(records[2],records[3].copy(target=target.copy(sha256="cd".repeat(32)))))
    }

    @Test fun malformedOversizedOrSubstitutedMarkerNeverAdmitted() {
        val f=OriginalInstallFence
        val exact=f.encode(records.last())!!
        val text=exact.toString(Charsets.US_ASCII)
        for(value in listOf("",text.dropLast(1),text+"\n",text.replace("\n","\r\n"),
            text.replace("CREATED 42","CREATED 042"),text.replace("SOURCE_RETIRED\n",""),
            text.replace("COMMIT_RESERVED","COMMIT_ATTEMPTED_EXTRA"),text.replace("\n10\n","\n010\n"),
            text.replace("1.4.5","1.4.4"),text.replace("CREATED 42","CREATED 0"),
            text.replace("ab".repeat(32),"AB".repeat(32)))){
            assertNull(f.decode(value.toByteArray(Charsets.US_ASCII)))
        }
        assertNull(f.decode(ByteArray(f.MAX_BYTES+1){10}))
        assertNull(f.encode(records[0].copy(target=target.copy(bytes=0L))))
        assertNull(f.encode(records[0].copy(session=session)))
        assertNull(f.encode(records[1].copy(session=null)))
        assertNull(f.encode(records[1].copy(session=session.copy(createdMillis=-1L))))
    }

    @Test fun exactLogicalWorkerRejectsForeignConcurrentAndReentrantEffects() {
        val owner=OriginalInstallFence.WorkerAuthority()
        val foreign=OriginalInstallFence.WorkerAuthority()
        val access=OriginalInstallFence.WorkerAccess(owner)
        val effects=java.util.concurrent.atomic.AtomicInteger()
        val entered=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        val task=java.util.concurrent.FutureTask<Boolean>{
            access.run(owner,false){
                effects.incrementAndGet()
                assertFalse(access.run(owner,false){effects.incrementAndGet();true})
                entered.countDown()
                assertTrue(release.await(5,java.util.concurrent.TimeUnit.SECONDS))
                true
            }
        }
        val worker=Thread(task)
        worker.start()
        try {
            assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(access.run(foreign,false){effects.incrementAndGet();true})
            // Concurrent use, including a close with the same logical
            // capability, cannot enter while a synchronous operation holds it.
            assertFalse(access.run(owner,false){effects.incrementAndGet();true})
            assertEquals(1,effects.get())
            release.countDown()
            assertTrue(task.get(5,java.util.concurrent.TimeUnit.SECONDS))
            // Coroutine dispatch may change thread between non-overlapping
            // calls. The exact logical owner is accepted after actual drain.
            assertTrue(access.run(owner,false){effects.incrementAndGet();true})
            assertEquals(2,effects.get())
            assertFalse(access.run(foreign,false){effects.incrementAndGet();true})
            assertEquals(2,effects.get())
        }finally{release.countDown();worker.join(5000)}
    }

    @Test fun admittedUnknownOrThrownObservationLatchesButForeignBusyDoesNot() {
        val owner=OriginalInstallFence.WorkerAuthority()
        val foreign=OriginalInstallFence.WorkerAuthority()
        val access=OriginalInstallFence.WorkerAccess(owner)
        val latch=OriginalInstallFence.ObservationLatch()
        var effects=0
        fun observe(w:OriginalInstallFence.WorkerAuthority,result:String)=access.run(w,"unknown"){
            latch.observe("unknown",{it=="unknown"}){effects++;result}
        }
        assertEquals("unknown",observe(foreign,"absent"))
        assertFalse(latch.held);assertEquals(0,effects)
        assertTrue(access.run(owner,false){
            assertEquals("unknown",observe(owner,"absent"))
            assertFalse(latch.held);true
        })
        assertEquals("absent",observe(owner,"absent"))
        assertEquals(1,effects)
        assertEquals("unknown",observe(owner,"unknown"))
        assertTrue(latch.held);assertEquals(2,effects)
        assertEquals("unknown",observe(owner,"absent"))
        assertEquals(2,effects)
        // begin uses the same held check; no retry/positive observation.
        assertTrue(latch.held)
        for(failure in listOf(java.io.IOException("synthetic read"),
            java.util.concurrent.CancellationException("synthetic cancel"),AssertionError("synthetic fatal"))){
            val fresh=OriginalInstallFence.ObservationLatch()
            var calls=0
            try{
                fresh.observe("unknown",{it=="unknown"}){calls++;throw failure}
                fail("failure swallowed")
            }catch(t:Throwable){assertSame(failure,t)}
            assertTrue(fresh.held)
            assertEquals("unknown",fresh.observe("unknown",{it=="unknown"}){calls++;"absent"})
            assertEquals(1,calls)
        }
    }

    @Test fun frameworkDirectChildShapeAllowsOnlyExactParentLeafAndCanonicalPackage() {
        val shape=AndroidOriginalInstallFence.FrameworkPathShape
        val p=java.io.File("/data/user/0/cn.levanll.inventory")
        val c=java.io.File("/data/data/cn.levanll.inventory")
        val leaf=java.io.File(p,"no_backup")
        assertTrue(shape.lexical(p,p,leaf))
        // An ancestor alias is a possible valid shape, not proof of inode
        // identity. Product checks both lexical and canonical native nodes.
        assertTrue(shape.canonical(c,java.io.File(c,"no_backup")))
        assertFalse(shape.lexical(p,c,leaf))
        assertFalse(shape.lexical(p,p,java.io.File(c,"no_backup")))
        assertFalse(shape.lexical(p,p,java.io.File(p,"other")))
        val relative=java.io.File("cn.levanll.inventory")
        assertFalse(shape.lexical(relative,relative,java.io.File(relative,"no_backup")))
        val dotted=java.io.File("/data/user/0/../0/cn.levanll.inventory")
        assertFalse(shape.lexical(dotted,dotted,java.io.File(dotted,"no_backup")))
        assertFalse(shape.canonical(c,java.io.File(c,"different")))
        val foreign=java.io.File("/data/data/cn.foreign")
        assertFalse(shape.lexical(foreign,foreign,java.io.File(foreign,"no_backup")))
        assertFalse(shape.canonical(foreign,java.io.File(foreign,"no_backup")))
    }
}
