#!/usr/bin/env python3
"""Owned disposable no-app Inventory feature-host ADB root qualification only."""
import os
from pathlib import Path
import re
import subprocess
import selectors
import signal
import sys
import time

PKG="cn.levanll.inventory"
SERIAL="emulator-5562"
FP="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
RESTART=b"restarting adbd as root"
ALREADY=b"adbd is already running as root"
REFUSAL=b"adbd cannot run as root in production builds"
PHASE="ENTRY"

class Hold(Exception): pass

def check(condition):
    if not condition: raise Hold()

def need(condition,label):
    if not condition: raise Hold(label)

class CleanupHold(Hold):
    """Exact command cleanup could not be established; do not claim outer clean."""

def proc_record(pid):
    need(type(pid) is int and pid>0,"COMMAND_PID")
    with (Path("/proc")/str(pid)/"stat").open("rb") as f:
        raw=f.read(8193)
    need(len(raw)<=8192,"COMMAND_PROC_BOUND")
    prefix,sep,rest=raw.rpartition(b") ")
    fields=rest.split()
    need(sep and prefix.startswith(str(pid).encode()+b" (") and len(fields)>=20
         and all(re.fullmatch(rb"[0-9]+",fields[i]) for i in (2,3,19)),
         "COMMAND_PROC_SHAPE")
    return fields[0],int(fields[2]),int(fields[3]),int(fields[19])

def leader_witness(pid,expected=None):
    state,pgid,sid,start=proc_record(pid)
    need(pgid==sid==pid and os.getpgid(pid)==pid and os.getsid(pid)==pid
         and start>0 and (expected is None or expected==start),"COMMAND_LEADER_IDENTITY")
    # A zombie is still the exact unreaped leader and retains its PID/group identity.
    return start

def terminal_unreaped(pid):
    info=os.waitid(os.P_PID,pid,os.WEXITED|os.WNOHANG|os.WNOWAIT)
    need(info is None or info.si_pid==pid,"COMMAND_WAIT_IDENTITY")
    return info is not None

def live_session_members(pid,start):
    leader_witness(pid,start)
    found=[]
    count=0
    with os.scandir("/proc") as scan:
        for item in scan:
            if not re.fullmatch("[1-9][0-9]*",item.name): continue
            count+=1
            need(count<=8192,"COMMAND_PROC_SCAN_BOUND")
            other=int(item.name)
            if other==pid: continue
            try: state,pgid,sid,_=proc_record(other)
            except (FileNotFoundError,ProcessLookupError): continue
            if sid==pid and state not in (b"Z",b"X"): found.append((other,pgid))
    leader_witness(pid,start)
    return found

def bounded_run(cmd, timeout=30, stdout_cap=2*1024*1024, stderr_cap=1024*1024, input_bytes=None):
    need(input_bytes is None or (type(input_bytes) is bytes and len(input_bytes)<=4096),"COMMAND_INPUT_BOUND")
    argv=[str(x) for x in cmd]
    cap,errcap=stdout_cap,stderr_cap
    """Bound both pipes, keep exact leader unreaped until group cleanup is verified."""
    p=subprocess.Popen(argv,stdin=subprocess.PIPE if input_bytes is not None else subprocess.DEVNULL,stdout=subprocess.PIPE,
                       stderr=subprocess.PIPE,start_new_session=True)
    sel=selectors.DefaultSelector()
    streams={p.stdout:bytearray(),p.stderr:bytearray()}
    limits={p.stdout:cap,p.stderr:errcap}
    deadline=time.monotonic()+timeout
    start=None
    reaped=False
    try:
        # Never call poll() before residual-group proof: it reaps the leader and
        # makes a subsequent process-group signal vulnerable to PID/group reuse.
        try: start=leader_witness(p.pid)
        except (Hold,OSError):
            raise CleanupHold("COMMAND_LEADER_UNCONFIRMED") from None
        registrations_complete=False
        try:
            for stream in streams: sel.register(stream,selectors.EVENT_READ)
            registrations_complete=True
            if input_bytes is not None:
                p.stdin.write(input_bytes);p.stdin.close()
            while sel.get_map():
                remaining=deadline-time.monotonic()
                need(remaining>0,"COMMAND_WATCHDOG")
                for event,_ in sel.select(min(remaining,0.5)):
                    stream=event.fileobj
                    data=os.read(stream.fileno(),min(16384,limits[stream]-len(streams[stream])+1))
                    if not data:
                        sel.unregister(stream)
                    else:
                        streams[stream].extend(data)
                        need(len(streams[stream])<=limits[stream],"COMMAND_BYTE_BOUND")
            while not terminal_unreaped(p.pid):
                need(time.monotonic()<deadline,"COMMAND_WATCHDOG")
                time.sleep(0.02)
            need(time.monotonic()<deadline,"COMMAND_WATCHDOG")
            # A leader that exits after forking a pipe-closing child is also not
            # a normal clean command. There must be no live member of its session.
            need(not live_session_members(p.pid,start),"COMMAND_RESIDUAL_SESSION")
            need(time.monotonic()<deadline,"COMMAND_WATCHDOG")
            rc=p.wait(timeout=max(.01,deadline-time.monotonic()))
            reaped=True
        except BaseException:
            # Keep the leader unreaped and verify identity immediately before the
            # exact owned group signal, even if its parent process already exited.
            # Other sessions/groups are never signalled by guesswork.
            if reaped: raise
            try:
                leader_witness(p.pid,start)
                os.killpg(p.pid,signal.SIGKILL)
                cleanup_end=time.monotonic()+5
                drained=0
                while sel.get_map():
                    left=cleanup_end-time.monotonic()
                    need(left>0,"COMMAND_DRAIN_TIMEOUT")
                    for event,_ in sel.select(min(left,0.1)):
                        stream=event.fileobj
                        raw=os.read(stream.fileno(),min(16384,1048576-drained+1))
                        if not raw: sel.unregister(stream)
                        else:
                            drained+=len(raw)
                            need(drained<=1048576,"COMMAND_DRAIN_BOUND")
                while True:
                    need(time.monotonic()<cleanup_end,"COMMAND_REAP_TIMEOUT")
                    if terminal_unreaped(p.pid) and not live_session_members(p.pid,start):
                        break
                    time.sleep(0.05)
                leader_witness(p.pid,start)
                p.wait(timeout=max(.01,cleanup_end-time.monotonic()))
                reaped=True
                need(registrations_complete,"COMMAND_PIPE_REGISTRATION_UNCONFIRMED")
            except (Hold,OSError,subprocess.SubprocessError):
                # A changed leader, unresolved member/pipe, or failed reap is an
                # explicit cleanup-uncertain terminal. The shell must not delete
                # the private root or report a green cleanup in that case.
                raise CleanupHold("COMMAND_RESIDUAL_CLEANUP_UNCONFIRMED") from None
            raise
        return subprocess.CompletedProcess(argv,rc,bytes(streams[p.stdout]),bytes(streams[p.stderr]))
    finally:
        sel.close()
        for stream in streams: stream.close()
        if p.stdin is not None and not p.stdin.closed: p.stdin.close()


def run(args, timeout=30):
    out=bounded_run(args,timeout)
    check(out.returncode==0 and not out.stderr.strip())
    return out.stdout.decode("utf-8", errors="strict")



def emit(kind,value="PASS"):
    print("QA_INVENTORY_NO_APP_ROOT_"+kind+"="+value,flush=True)

def stage(name):
    global PHASE
    PHASE=name
    emit("STAGE",name)

def envelope(raw):
    if type(raw) is not bytes:return "OTHER"
    if not raw:return "EMPTY"
    if not raw.strip(b"\r\n"):return "TERMINATOR_ONLY"
    for prefix,kind in ((RESTART,"RESTART"),(ALREADY,"ALREADY"),(REFUSAL,"REFUSAL")):
        if not raw.startswith(prefix):continue
        tail=raw[len(prefix):]
        if tail==b"":return kind+"_BARE"
        if tail==b"\n":return kind+"_LF"
        if tail==b"\r\n":return kind+"_CRLF"
        if re.fullmatch(rb"(?:\r\n|\n){2,}",tail):return kind+"_MULTI_EOL"
    return "OTHER"

def strict_root(rc,out,err):
    return rc==0 and err==b"" and out in (RESTART+b"\n",RESTART+b"\r\n")

def uid_category(s):
    return {"0":"ROOT","2000":"SHELL"}.get(s.strip(),"OTHER")

class Device:
    def __init__(self,work):
        self.serial=SERIAL
        self.pkg=PKG
        self.work=work
        self.width,self.height=0,0
    def adb(self, *args, timeout=30):
        return run(["adb", "-s", self.serial, *args], timeout)

    def shell(self, *args, timeout=30):
        return self.adb("shell", *args, timeout=timeout)

    def host_pid_owned(self):
        pid=os.environ.get("QA_OWNED_PID","")
        start=os.environ.get("QA_OWNED_STARTTIME","")
        check(re.fullmatch(r"[1-9][0-9]*",pid) and re.fullmatch(r"[1-9][0-9]*",start))
        path=Path("/proc")/pid/"stat"
        check(path.stat().st_uid==os.getuid())
        raw=path.read_text(encoding="ascii")
        fields=raw.rsplit(") ",1)[-1].split()
        check(raw.startswith(pid+" (") and len(fields)>=20 and fields[0]!="Z" and fields[19]==start)

    def device_rows(self):
        lines=run(["adb","devices"],timeout=10).splitlines()
        check(lines and lines[0]=="List of devices attached")
        rows=[x.split() for x in lines[1:] if x.strip()]
        check(all(len(x)==2 for x in rows))
        return rows

    def owner_now(self):
        self.host_pid_owned()
        check(self.device_rows()==[[self.serial,"device"]])
        avd=os.environ.get("QA_OWNED_AVD","")
        check(avd=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.work.name))
        check(self.adb("emu","avd","name",timeout=10).splitlines()==[avd,"OK"])
        check(self.device_rows()==[[self.serial,"device"]])
        self.host_pid_owned()

    def offline(self):
        self.owner_now()
        wifi=[x.strip().lower() for x in self.shell("cmd","wifi","status").splitlines() if x.strip().lower().startswith("wifi is ")]
        default=[x.strip() for x in self.shell("dumpsys","connectivity").splitlines() if x.strip().startswith("Active default network:")]
        check(self.shell("settings","get","global","airplane_mode_on").strip()=="1" and
              self.shell("settings","get","global","mobile_data").strip()=="0" and
              wifi==["wifi is disabled"] and default==["Active default network: none"])
        self.owner_now()

    def absence(self,label):
        for suffix in ("",".test",".debug",".debug.test",".next",".next.test",".next.debug",".next.debug.test"):
            self.offline();self.owner_now()
            result=bounded_run(["adb","-s",self.serial,"shell","pm","list","packages","-u",self.pkg+suffix],
                               timeout=15,stdout_cap=65536,stderr_cap=65536)
            check(result.returncode==0 and not result.stdout and not result.stderr)
            self.offline()
        emit(label,"8/8")

    def preflight(self):
        stage("SERIAL_API")
        check(self.serial=="emulator-5562")
        self.owner_now()
        check(self.shell("getprop","ro.build.version.sdk").strip()=="34")
        stage("MODEL_HARDWARE")
        check(self.shell("getprop","ro.product.model").strip()=="sdk_gphone64_x86_64")
        check(self.shell("getprop","ro.hardware").strip()=="ranchu")
        stage("FINGERPRINT")
        fp="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
        check(self.shell("getprop","ro.build.fingerprint").strip()==fp)
        stage("USERDEBUG")
        check(self.shell("getprop","ro.build.type").strip()=="userdebug")
        check(self.shell("getprop","ro.debuggable").strip()=="1")
        stage("GEOMETRY")
        sizes=re.findall(r"(?:Physical|Override) size: (\d+)x(\d+)",self.shell("wm","size"))
        check(sizes and tuple(map(int,sizes[-1]))==(1080,1920)); self.width,self.height=1080,1920
        den=re.findall(r"(?:Physical|Override) density: (\d+)",self.shell("wm","density"))
        check(den and int(den[-1])==360)
        stage("FONT")
        check(self.shell("settings","get","system","font_scale").strip()=="1.0")
        stage("INITIAL_OFFLINE")
        self.owner_now();self.shell("cmd","connectivity","airplane-mode","enable")
        self.owner_now();self.shell("svc","wifi","disable")
        self.owner_now();self.shell("svc","data","disable")
        end=time.monotonic()+20
        while True:
            try:
                self.offline(); break
            except CleanupHold:raise
            except Hold:
                check(time.monotonic()<end); time.sleep(0.5)
        stage("ABSENT_PACKAGES")
        self.absence("PRE_ABSENCE")
        stage("TRUSTED_AVD")
        avd=self.adb("emu","avd","name").splitlines()
        check(avd and avd[0]=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.work.name))

    def root_once(self):
        stage("PRE_OWNER")
        self.offline();self.owner_now()
        emit("PRE_OWNER")
        stage("PRE_USER")
        check(self.shell("am","get-current-user").strip()=="0")
        emit("PRE_USER","ZERO")
        stage("PRE_UID")
        observed=uid_category(self.shell("id","-u"))
        emit("PRE_UID",observed)
        check(observed=="SHELL")
        stage("PRE_ROOT_OWNER")
        self.offline();self.owner_now()
        emit("PRE_ROOT_OWNER")
        stage("PRE_ROOT_UID_RECHECK")
        observed=uid_category(self.shell("id","-u"))
        emit("PRE_ROOT_UID_RECHECK",observed)
        check(observed=="SHELL")
        stage("ROOT_REQUEST")
        try:
            result=bounded_run(["adb","-s",self.serial,"root"],timeout=20,stdout_cap=4096,stderr_cap=4096)
        except CleanupHold:raise
        except Hold as e:
            emit("COMMAND",{"COMMAND_WATCHDOG":"TIMEOUT","COMMAND_BYTE_BOUND":"OUTPUT_CAP","COMMAND_RESIDUAL_SESSION":"RESIDUAL_SESSION"}.get(str(e),"HOLD_OTHER"))
            raise
        except Exception:
            emit("COMMAND","HOLD_IO");raise Hold() from None
        emit("COMMAND","RETURNED")
        emit("RC","ZERO" if result.returncode==0 else "NONZERO")
        emit("STDERR","EMPTY" if not result.stderr else "PRESENT")
        emit("ENVELOPE",envelope(result.stdout))
        check(strict_root(result.returncode,result.stdout,result.stderr))
        emit("STRICT_RESPONSE")
        # Only the original exact response may authorize the bounded readback.
        # No follow-up request, unroot, input, package install or data access.
        stage("RECONNECT")
        self.host_pid_owned()
        self.adb("wait-for-device",timeout=15)
        end=time.monotonic()+15
        avd=os.environ["QA_OWNED_AVD"]
        while time.monotonic()<end:
            self.host_pid_owned()
            rows=self.device_rows()
            if rows==[[self.serial,"device"]]:
                try:
                    self.owner_now()
                    observed_avd=self.adb("emu","avd","name",timeout=5).splitlines()
                    observed_fp=self.shell("getprop","ro.build.fingerprint",timeout=5).strip()
                    uid=uid_category(self.shell("id","-u",timeout=5))
                except CleanupHold:raise
                except (Hold,subprocess.TimeoutExpired):
                    pass
                else:
                    check(observed_avd==[avd,"OK"] and observed_fp==FP)
                    if uid=="ROOT":break
                    check(uid=="SHELL")
            else:check(rows in ([],[[self.serial,"offline"]]))
            time.sleep(0.5)
        else:raise Hold()
        stage("POST_OWNER")
        self.owner_now()
        check(time.monotonic()<end)
        emit("POST_OWNER")
        stage("POST_OFFLINE")
        deadline=time.monotonic()+15
        while True:
            try:self.offline();break
            except CleanupHold:raise
            except (Hold,subprocess.TimeoutExpired):
                check(time.monotonic()<deadline);time.sleep(0.5)
        check(time.monotonic()<deadline)
        emit("POST_OFFLINE")
        stage("POST_USER_UID")
        self.owner_now()
        check(self.shell("am","get-current-user").strip()=="0")
        check(self.shell("getprop","ro.build.fingerprint").strip()==FP)
        check(uid_category(self.shell("id","-u"))=="ROOT")
        emit("POST_USER","ZERO");emit("POST_UID","ROOT")
        stage("POST_ABSENCE")
        self.absence("POST_ABSENCE")
        self.offline();self.owner_now()
        check(self.shell("am","get-current-user").strip()=="0" and
              uid_category(self.shell("id","-u"))=="ROOT")
        self.owner_now()
        emit("QUALIFICATION","PASS")

def self_test():
    def reject(fn):
        try:fn()
        except CleanupHold:raise
        except Hold:return
        raise AssertionError("unexpected success")
    for p,kind in ((RESTART,"RESTART"),(ALREADY,"ALREADY"),(REFUSAL,"REFUSAL")):
        for tail,name in ((b"","BARE"),(b"\n","LF"),(b"\r\n","CRLF"),(b"\n\r\n","MULTI_EOL")):
            assert envelope(p+tail)==kind+"_"+name
            assert strict_root(0,p+tail,b"")== (kind=="RESTART" and name in ("LF","CRLF"))
    for bad in (b"",b"\n",b"\r",RESTART+b"\x00",RESTART+b" ",b" "+RESTART,RESTART+b"\nextra",b"unknown"):
        assert not strict_root(0,bad,b"")
    assert envelope(b"")=="EMPTY" and envelope(b"\r\n")=="TERMINATOR_ONLY"
    assert envelope(RESTART+b"\x00")=="OTHER"
    assert not strict_root(1,RESTART+b"\n",b"") and not strict_root(0,RESTART+b"\n",b"\n")
    assert uid_category("2000\n")=="SHELL" and uid_category("0\n")=="ROOT" and uid_category("other")=="OTHER"
    cmd=lambda code:[sys.executable,"-c",code]
    check(bounded_run(cmd("import sys;sys.stdout.buffer.write(sys.stdin.buffer.read())"),input_bytes=b"test",stdout_cap=4).stdout==b"test")
    check(bounded_run(cmd("raise SystemExit(7)")).returncode==7)
    for code,timeout,cap,errcap in (("print('x'*32)",5,8,8),("import sys;sys.stderr.write('x'*32)",5,8,8),("import time;time.sleep(3)",.1,8,8),("import os,time;p=os.fork();os._exit(0) if p else time.sleep(30)",.6,8192,8192),("import os,time;p=os.fork();os._exit(0) if p else None;os.close(1);os.close(2);time.sleep(30)",.6,8192,8192)):
        reject(lambda:bounded_run(cmd(code),timeout=timeout,stdout_cap=cap,stderr_cap=errcap))
    # Exercise root_once with one fake request and no actual ADB.
    class Fake(Device):
        def __init__(self):super().__init__(Path("/fixture"));self.rooted=False;self.effects=[]
        def owner_now(self):pass
        def offline(self):pass
        def host_pid_owned(self):pass
        def device_rows(self):return [[SERIAL,"device"]]
        def shell(self,*args,timeout=30):
            if args==("am","get-current-user"):return "0"
            if args==("id","-u"):return "0" if self.rooted else "2000"
            if args==("getprop","ro.build.fingerprint"):return FP
            raise AssertionError("unexpected shell")
        def adb(self,*args,timeout=30):
            self.effects.append(args)
            if args==("wait-for-device",):return ""
            if args==("emu","avd","name"):return "fixture-avd\nOK"
            raise AssertionError("unexpected adb")
        def absence(self,label):pass
    import contextlib,io
    scope=globals();original=scope["bounded_run"];old_avd=os.environ.get("QA_OWNED_AVD")
    try:
        os.environ["QA_OWNED_AVD"]="fixture-avd"
        for rc,out,err,accepted in ((0,RESTART+b"\n",b"",True),(0,RESTART+b"\r\n",b"",True),
                                    (0,RESTART,b"",False),(0,ALREADY+b"\n",b"",False),
                                    (0,REFUSAL+b"\n",b"",False),(0,b"unknown secret",b"",False),
                                    (1,RESTART+b"\n",b"",False),(0,RESTART+b"\n",b"secret stderr",False)):
            dev=Fake();calls=[]
            def fake(argv,timeout,stdout_cap,stderr_cap):
                calls.append((argv,timeout,stdout_cap,stderr_cap))
                dev.rooted=accepted
                return subprocess.CompletedProcess(argv,rc,out,err)
            scope["bounded_run"]=fake
            with contextlib.redirect_stdout(io.StringIO()) as sink:
                if accepted:dev.root_once()
                else:reject(dev.root_once)
            assert calls==[([ "adb","-s",SERIAL,"root"],20,4096,4096)]
            assert ("QUALIFICATION=PASS" in sink.getvalue())==accepted
            assert "unknown secret" not in sink.getvalue() and "secret stderr" not in sink.getvalue()
            assert dev.effects==([("wait-for-device",),("emu","avd","name")] if accepted else [])
    finally:
        scope["bounded_run"]=original
        if old_avd is None:os.environ.pop("QA_OWNED_AVD",None)
        else:os.environ["QA_OWNED_AVD"]=old_avd
    emit("SOURCE_SELF_TEST")

def main():
    check("QA_READ_TOKEN" not in os.environ)
    if sys.argv[1:]==["self-test"]:self_test();return
    check(len(sys.argv)==2 and os.environ.get("GITHUB_ACTIONS")=="true" and
          os.environ.get("GITHUB_RUN_ATTEMPT")=="1" and os.environ.get("GITHUB_EVENT_NAME")=="push" and
          os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted" and os.environ.get("RUNNER_OS")=="Linux" and
          os.environ.get("RUNNER_ARCH")=="X64" and os.getuid()!=0)
    root=Path(sys.argv[1]);check(root.is_absolute() and root.resolve(strict=True)==root and root.is_dir() and not root.is_symlink() and
          root.name.startswith("inventory-original-upgrade-10-"))
    sdk=Path(os.environ["ANDROID_SDK_ROOT"])
    check(sdk.is_absolute() and sdk.resolve(strict=True)==sdk and sdk.is_dir())
    import shutil
    adb=sdk/"platform-tools/adb"
    check(adb.is_file() and not adb.is_symlink() and adb.resolve(strict=True)==adb and os.access(adb,os.X_OK) and shutil.which("adb")==str(adb))
    dev=Device(root);dev.preflight();dev.root_once()

if __name__=="__main__":
    try:main()
    except CleanupHold:
        emit("HOLD","OWNED_COMMAND_CLEANUP_UNCONFIRMED");sys.exit(3)
    except Exception:
        emit("HOLD",PHASE);sys.exit(2)
