#!/usr/bin/env python3
"""One disposable owned no-app Inventory provider/offline qualification."""
import os
from pathlib import Path
import re
import selectors
import signal
import subprocess
import sys
import time

PKG="cn.levanll.inventory"
SERIAL="emulator-5562"
FP="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
CAP=2*1024*1024
PHASE="ENTRY"
class Hold(Exception):pass
def check(value):
    if not value:raise Hold()
def emit(key,value="PASS"):
    print("QA_INVENTORY_PROVIDER_NO_APP_"+key+"="+value,flush=True)
def stage(key):
    global PHASE
    PHASE=key
    emit("STAGE",key)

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

def bounded_run(cmd, timeout=30, stdout_cap=2*1024*1024, stderr_cap=65536, input_bytes=None):
    need(input_bytes is None and type(stdout_cap) is int and type(stderr_cap) is int and 0<stdout_cap<=CAP and 0<stderr_cap<=65536 and timeout>0,"COMMAND_INPUT_BOUND")
    argv=[str(x) for x in cmd]
    cap,errcap=stdout_cap,stderr_cap
    """Bound both pipes, keep exact leader unreaped until group cleanup is verified."""
    p=subprocess.Popen(argv,stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,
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


def run(args,timeout=30,cap=CAP,strict=True):
    out=bounded_run(args,timeout,cap,min(cap,65536))
    check(out.returncode==0 and (not strict or not out.stderr))
    return out.stdout

def text(args,timeout=30,cap=CAP,strict=True):
    return run(args,timeout,cap,strict).decode("utf-8",errors="strict")


def owned_root(root):
    check(root.is_absolute() and root.is_dir() and not root.is_symlink() and root.resolve(strict=True)==root and
          root.parent==Path(os.environ["RUNNER_TEMP"]).resolve(strict=True) and root.name.startswith("inventory-original-upgrade-provider-diag-"))
    st=root.stat();parent=root.parent.stat();check(st.st_uid==os.getuid() and (st.st_mode&0o7777)==0o700 and
         f"{st.st_dev}:{st.st_ino}:{st.st_uid}:700"==os.environ["ORIGINAL_DIAG_ROOT_PIN"] and
         f"{parent.st_dev}:{parent.st_ino}:{parent.st_uid}:{parent.st_mode&0o7777:o}"==os.environ["ORIGINAL_DIAG_PARENT_PIN"])

def scalar(raw,values):
    # Exact one value, optional one conventional line ending only.
    for item in values:
        if raw in (item,item+"\n",item+"\r\n"):return item
    return None

def binary(raw):
    v=scalar(raw,("0","1"))
    return "ZERO" if v=="0" else "ONE" if v=="1" else "OTHER"

def reserved_lines(raw,key):
    # Strict exact LF or uniform CRLF framing. Python splitlines() accepts
    # many control/Unicode separators; these cannot enter the evidence parser.
    malformed="<malformed_reserved_header>"
    if type(raw) is not str:return [malformed]
    if any((ord(c)<32 and c not in "\t\n\r") or 127<=ord(c)<=159 or c in "\u2028\u2029" for c in raw):
        return [malformed]
    if "\r" in raw:
        residual=raw.replace("\r\n","")
        if "\r" in residual or "\n" in residual:return [malformed]
        lines=raw.split("\r\n")
    else:lines=raw.split("\n")
    def compact(line):return re.sub(r"[^a-z0-9]","",line.casefold())
    found=[]
    compacted=[compact(line) for line in lines]
    for i,normalized in enumerate(compacted):
        if normalized.startswith(key):found.append(lines[i].strip(" \t"))
        elif normalized and key.startswith(normalized):
            # Scan every relevant fragment, not an arbitrary number of
            # following lines. Empty rows consume input positions, each
            # nonempty matching fragment consumes finite key length.
            joined=normalized
            for j in range(i+1,len(compacted)):
                part=compacted[j]
                if not part:continue
                joined+=part
                if joined.startswith(key) or not key.startswith(joined):break
            # Split or even standalone partial reserved prefixes are
            # malformed; no competing partial header may be ignored.
            # Stop at the first such witness, no quadratic rescanning.
            return [malformed]
    return found

def wifi_kind(raw):
    lines=reserved_lines(raw,"wifiis")
    if not lines:return "ABSENT"
    if lines==["Wifi is disabled"]:return "UNIQUE_EXPECTED"
    if lines==["Wifi is enabled"]:return "UNIQUE_ON"
    return "OTHER_OR_MULTIPLE"

def default_kind(raw):
    lines=reserved_lines(raw,"activedefaultnetwork")
    if not lines:return "ABSENT"
    if lines==["Active default network: none"]:return "UNIQUE_EXPECTED"
    if len(lines)==1 and re.fullmatch(r"Active default network: [1-9][0-9]{0,9}",lines[0]):return "UNIQUE_ACTIVE"
    return "OTHER_OR_MULTIPLE"

def offline_state(air,mobile,wifi,network):
    kinds=(binary(air),binary(mobile),wifi_kind(wifi),default_kind(network))
    for k,v in zip(("AIRPLANE","MOBILE_DATA","WIFI","DEFAULT_NETWORK"),kinds):emit("READBACK_"+k,v)
    # Unknown/malformed/absent is a HOLD, never a timing hypothesis.
    check(kinds[0] in ("ZERO","ONE") and kinds[1] in ("ZERO","ONE") and
          kinds[2] in ("UNIQUE_EXPECTED","UNIQUE_ON") and kinds[3] in ("UNIQUE_EXPECTED","UNIQUE_ACTIVE"))
    return kinds==("ONE","ZERO","UNIQUE_EXPECTED","UNIQUE_EXPECTED")

def converge(sample,deadline,now=time.monotonic,sleep=time.sleep):
    # One shared absolute deadline; no effect or command-error retry.
    prior=None
    while True:
        check(now()<deadline)
        stable=sample(deadline)
        observed=now();check(observed<deadline)
        if stable:
            if prior is not None and observed-prior>=.5:
                emit("OFFLINE_STABLE","TWO");return
            prior=observed
        else:prior=None
        check(now()+.5<deadline)
        sleep(.5)

def classify_proc(raw,pid,expected,observed_owner,expected_owner):
    # Fixed types only: no PID, starttime, path, user or command text emitted.
    if type(raw) is not bytes or len(raw)>8192:return ("UNREADABLE","UNKNOWN","UNKNOWN")
    prefix,sep,tail=raw.rpartition(b") ")
    fields=tail.split()
    if not sep or not prefix.startswith(str(pid).encode()+b" (") or len(fields)<20 or not re.fullmatch(rb"[1-9][0-9]*",fields[19]):
        return ("UNREADABLE","UNKNOWN","UNKNOWN")
    state="Z" if fields[0]==b"Z" else "LIVE" if fields[0] in (b"R",b"S",b"D",b"T",b"t",b"I",b"W") else "OTHER"
    start="UNKNOWN" if not re.fullmatch(r"[1-9][0-9]*",expected) else "YES" if fields[19].decode("ascii")==expected else "NO"
    owner="UNKNOWN" if observed_owner is None else "YES" if observed_owner==expected_owner else "NO"
    return state,start,owner

def cleanup_observe(pid_text,expected,uid_text):
    result=("UNREADABLE","UNKNOWN","UNKNOWN")
    if re.fullmatch(r"[1-9][0-9]*",pid_text) and re.fullmatch(r"[0-9]+",uid_text):
        p=Path("/proc")/pid_text/"stat"
        try:
            with p.open("rb") as fp:
                before=os.fstat(fp.fileno());raw=fp.read(8193);after=os.fstat(fp.fileno())
            current=p.stat()
            if (before.st_dev,before.st_ino,before.st_uid)==(after.st_dev,after.st_ino,after.st_uid)==(current.st_dev,current.st_ino,current.st_uid):
                result=classify_proc(raw,int(pid_text),expected,before.st_uid,int(uid_text))
        except FileNotFoundError:result=("ABSENT","UNKNOWN","UNKNOWN")
        except (OSError,ValueError):pass
    for key,value in zip(("PROC_STATE","PROC_START_MATCH","PROC_OWNER_MATCH"),result):emit("CLEANUP_"+key,value)

class Device:
    def __init__(self,root):
        self.root=root
    def command(self,label,args,timeout=15,cap=65536,deadline=None,raw=False):
        stage(label)
        if deadline is not None:
            timeout=min(timeout,deadline-time.monotonic());check(timeout>0)
        try:
            value=run(args,timeout,cap)
        except CleanupHold:raise
        except Hold:
            emit("COMMAND","HOLD");raise
        except Exception:
            emit("COMMAND","HOLD_IO");raise Hold() from None
        if deadline is not None:check(time.monotonic()<deadline)
        emit("COMMAND","ZERO_EMPTY_STDERR")
        if raw:return value
        return value.decode("utf-8",errors="strict")
    def adb(self,label,*args,deadline=None,timeout=15,cap=65536,raw=False):
        return self.command(label,["adb","-s",SERIAL,*args],timeout,cap,deadline,raw)
    def shell(self,label,*args,deadline=None,timeout=15,cap=65536):
        return self.adb(label,"shell",*args,deadline=deadline,timeout=timeout,cap=cap)
    def host_pid(self):
        stage("HOST_PID_START")
        pid=os.environ.get("QA_OWNED_PID","");start=os.environ.get("QA_OWNED_STARTTIME","")
        check(re.fullmatch(r"[1-9][0-9]*",pid) and re.fullmatch(r"[1-9][0-9]*",start))
        path=Path("/proc")/pid/"stat";check(path.stat().st_uid==os.getuid())
        with path.open("rb") as fp:raw=fp.read(8193)
        state,same,owner=classify_proc(raw,int(pid),start,path.stat().st_uid,os.getuid())
        check(state=="LIVE" and same==owner=="YES");emit("HOST_PID_START")
    def owner(self,deadline=None):
        stage("ROOT_PARENT_PIN");owned_root(self.root);emit("ROOT_PARENT_PIN")
        self.host_pid()
        def rows(label):
            lines=self.command(label,["adb","devices"],10,4096,deadline).splitlines()
            check(lines and lines[0]=="List of devices attached")
            check([x.split() for x in lines[1:] if x.strip()]==[[SERIAL,"device"]]);emit(label)
        rows("SERIAL_PRE")
        avd=os.environ.get("QA_OWNED_AVD","")
        check(avd=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.root.name))
        check(self.adb("AVD","emu","avd","name",deadline=deadline,timeout=10,cap=4096).splitlines()==[avd,"OK"]);emit("AVD")
        rows("SERIAL_POST");self.host_pid()
        check(scalar(self.shell("SHELL_UID","id","-u",deadline=deadline,cap=64),("2000",))=="2000");emit("SHELL_UID","SHELL")
        check(scalar(self.shell("CURRENT_USER","am","get-current-user",deadline=deadline,cap=64),("0",))=="0");emit("CURRENT_USER","ZERO")
        stage("ROOT_PARENT_PIN_FINAL");owned_root(self.root);emit("ROOT_PARENT_PIN_FINAL")
        if deadline is not None:check(time.monotonic()<deadline)
        emit("OWNER")
    def exact_scalar(self,label,args,expected):
        raw=self.shell(label,*args)
        check(scalar(raw,(expected,))==expected);emit(label)
    def sample(self,deadline):
        self.owner(deadline)
        air=self.shell("AIRPLANE_READ","settings","get","global","airplane_mode_on",deadline=deadline,cap=64)
        mobile=self.shell("MOBILE_READ","settings","get","global","mobile_data",deadline=deadline,cap=64)
        wifi=self.shell("WIFI_READ","cmd","wifi","status",deadline=deadline,cap=4096)
        network=self.shell("DEFAULT_NETWORK_READ","dumpsys","connectivity",deadline=deadline,cap=CAP)
        self.owner(deadline)
        return offline_state(air,mobile,wifi,network)
    def absence_command(self,package):
        stage("PACKAGE_ABSENCE")
        # Fixed admitted suffix only. No package output or raw stderr printed.
        check(package in {PKG+x for x in ("",".test",".debug",".debug.test",".next",".next.test",".next.debug",".next.debug.test")})
        try:
            result=bounded_run(["adb","-s",SERIAL,"shell","pm","list","packages","-u","--user","0",package],
                               timeout=15,stdout_cap=65536,stderr_cap=65536)
        except CleanupHold:raise
        except Hold as exc:
            emit("ABSENCE_COMMAND",{"COMMAND_WATCHDOG":"TIMEOUT","COMMAND_BYTE_BOUND":"OUTPUT_CAP",
                   "COMMAND_RESIDUAL_SESSION":"RESIDUAL_SESSION"}.get(str(exc),"HOLD_OTHER"));raise
        except Exception:
            emit("ABSENCE_COMMAND","HOLD_IO");raise Hold() from None
        emit("ABSENCE_COMMAND","RETURNED")
        emit("ABSENCE_RC","ZERO" if result.returncode==0 else "NONZERO")
        emit("ABSENCE_STDOUT","EMPTY" if result.stdout==b"" else "PRESENT")
        emit("ABSENCE_STDERR","EMPTY" if result.stderr==b"" else "PRESENT")
        check(result.returncode==0 and result.stdout==b"" and result.stderr==b"")
    def preflight(self):
        self.owner()
        for label,args,expected in (
            ("API",("getprop","ro.build.version.sdk"),"34"),
            ("MODEL",("getprop","ro.product.model"),"sdk_gphone64_x86_64"),
            ("HARDWARE",("getprop","ro.hardware"),"ranchu"),
            ("FINGERPRINT",("getprop","ro.build.fingerprint"),FP),
            ("USERDEBUG",("getprop","ro.build.type"),"userdebug")):
            self.exact_scalar(label,args,expected)
        for label,args,pattern,expected in (
            ("GEOMETRY",("wm","size"),r"(?:Physical|Override) size: ([0-9]+x[0-9]+)","1080x1920"),
            ("DENSITY",("wm","density"),r"(?:Physical|Override) density: ([0-9]+)","360")):
            lines=self.shell(label,*args).splitlines()
            check(1<=len(lines)<=2 and all(re.fullmatch(pattern,x) for x in lines) and lines[0].startswith("Physical ") and (len(lines)==1 or lines[1].startswith("Override ")) and re.fullmatch(pattern,lines[-1])[1]==expected);emit(label)
        self.exact_scalar("FONT",("settings","get","system","font_scale"),"1.0")
        # The exact V3 pre-app configuration sequence, once, no retry.
        self.owner()
        for label,args in (
            ("CONFIG_AIRPLANE",("cmd","connectivity","airplane-mode","enable")),
            ("CONFIG_WIFI",("svc","wifi","disable")),
            ("CONFIG_DATA",("svc","data","disable")),
            ("CONFIG_GLOBAL_MOBILE_DATA",("settings","put","global","mobile_data","0"))):
            self.owner();self.shell(label,*args);emit(label)
        deadline=time.monotonic()+45
        converge(self.sample,deadline)
        for suffix,scope in (("","ORIGINAL"),(".test","ORIGINAL_TEST"),(".debug","ORIGINAL_DEBUG"),(".debug.test","ORIGINAL_DEBUG_TEST"),
                             (".next","NEXT"),(".next.test","NEXT_TEST"),(".next.debug","NEXT_DEBUG"),(".next.debug.test","NEXT_DEBUG_TEST")):
            emit("ABSENCE_SCOPE",scope)
            check(self.sample(time.monotonic()+20));emit("ABSENCE_PRE_OFFLINE")
            self.owner();emit("ABSENCE_PRE_OWNER")
            self.absence_command(PKG+suffix)
            check(self.sample(time.monotonic()+20));emit("ABSENCE_POST_OFFLINE_OWNER")
            emit("ABSENCE_SCOPE_RESULT","PASS")
        emit("ABSENCE","8/8")
        check(self.sample(time.monotonic()+20));self.owner()
        emit("QUALIFICATION","PASS")

def self_test():
    import contextlib,io
    def reject(fn):
        try:fn()
        except CleanupHold:raise
        except Hold:return
        raise AssertionError("negative admitted")
    with contextlib.redirect_stdout(io.StringIO()) as sink:
        assert offline_state("1\n","0\r\n","Wifi is disabled\n","Active default network: none\n")
        assert not offline_state("0\n","1\n","Wifi is enabled\n","Active default network: 101\n")
        for args in (("1\n1\n","0","Wifi is disabled","Active default network: none"),
                     ("1","0","Wifi is disabled\nWifi is enabled","Active default network: none"),
                     ("1","0","Wifi is disabled","Active default network: 10\nActive default network: none"),
                     ("1","0","unknown secret","Active default network: none"),
                     ("1","0","Wifi is disabled","unknown secret")):
            reject(lambda:offline_state(*args))
        for malformed in ("Wifi is\t enabled","Wifi is\tenabled","wifi is enabled","WIFI IS ENABLED","Wifi-is: enabled","Wi-Fi is enabled",
                          "Wifi is","Wifi\nis enabled","Wifi  is enabled"):
            assert wifi_kind(malformed)=="OTHER_OR_MULTIPLE"
            assert wifi_kind("Wifi is disabled\n"+malformed+"\n")=="OTHER_OR_MULTIPLE"
            reject(lambda:offline_state("1","0","Wifi is disabled\n"+malformed,"Active default network: none"))
        for malformed in ("active default network: 101","Active default network : 101","Active\tdefault network: 101",
                          "ACTIVE DEFAULT NETWORK: 101","Active-default-network=101","Active default network",
                          "Active\ndefault network: 101","Active default\nnetwork: 101"):
            assert default_kind(malformed)=="OTHER_OR_MULTIPLE"
            assert default_kind("Active default network: none\n"+malformed+"\n")=="OTHER_OR_MULTIPLE"
            reject(lambda:offline_state("1","0","Wifi is disabled","Active default network: none\n"+malformed))
        for separator in ("\v","\f","\x85","\u2028","\u2029","\r","\x00","\x1c","\x7f"):
            assert wifi_kind("Wifi is disabled"+separator)=="OTHER_OR_MULTIPLE"
            assert default_kind("Active default network: none"+separator)=="OTHER_OR_MULTIPLE"
            reject(lambda:offline_state("1","0","Wifi is disabled"+separator,"Active default network: none"))
            reject(lambda:offline_state("1","0","Wifi is disabled","Active default network: none"+separator))
        for malformed in ("Wifi is disabled\nWifi\n\nis enabled",
                          "Wifi is disabled\nWifi\n", "Wifi is disabled\nWi\nf\ni\ni\ns enabled", "Wifi is disabled\r\nWifi is enabled\n"):
            assert wifi_kind(malformed)=="OTHER_OR_MULTIPLE"
        for malformed in ("Active default network: none\nActive\n\ndefault network: 101",
                          "Active default network: none\nActive default\n", "Active default network: none\nActive\n de\n fault\n net\n work: 101",
                          "Active default network: none\r\nActive default network: 101\n"):
            assert default_kind(malformed)=="OTHER_OR_MULTIPLE"
        assert wifi_kind("Wifi is disabled\r\nother row\r\n")=="UNIQUE_EXPECTED"
        assert default_kind("  Active default network: none\r\nother row\r\n")=="UNIQUE_EXPECTED"
        assert wifi_kind("Wifi is disabled\nother row\n")=="UNIQUE_EXPECTED"
        assert "unknown secret" not in sink.getvalue()
        class Clock:
            def __init__(self):self.t=0
            def now(self):return self.t
            def sleep(self,n):self.t+=n
        c=Clock();values=iter([False,True,False,True,True]);calls=[]
        def sample(deadline):calls.append(deadline);return next(values)
        converge(sample,45,c.now,c.sleep)
        assert calls==[45]*5 and c.t==2
        c=Clock();reject(lambda:converge(lambda _:False,1,c.now,c.sleep))
        c=Clock();calls=[]
        def malformed(d):calls.append(d);raise Hold()
        reject(lambda:converge(malformed,45,c.now,c.sleep));assert calls==[45] and c.t==0
    def proc(state,start):
        fields=[state]+[b"1"]*18+[str(start).encode()]
        return b"42 (private sentinel) "+b" ".join(fields)
    assert classify_proc(proc(b"Z",9),42,"9",1001,1001)==("Z","YES","YES")
    assert classify_proc(proc(b"R",8),42,"9",1002,1001)==("LIVE","NO","NO")
    assert classify_proc(proc(b"X",9),42,"",None,1001)==("OTHER","UNKNOWN","UNKNOWN")
    assert classify_proc(b"private sentinel",42,"9",1001,1001)==("UNREADABLE","UNKNOWN","UNKNOWN")
    # Pure fake preflight call trace: no Android or command effects are used.
    class Fake(Device):
        def __init__(self,fail_owner=False):
            self.events=[];self.fail_owner=fail_owner;self.owner_calls=0
        def owner(self,deadline=None):
            self.owner_calls+=1
            if self.fail_owner:raise Hold()
        def shell(self,label,*args,**kw):
            self.events.append((label,args))
            if label.startswith("CONFIG_"):return ""
            replies={"API":"34","MODEL":"sdk_gphone64_x86_64","HARDWARE":"ranchu","FINGERPRINT":FP,
                     "USERDEBUG":"userdebug","GEOMETRY":"Physical size: 1080x1920","DENSITY":"Physical density: 360","FONT":"1.0"}
            return replies[label]+"\n"
        def sample(self,deadline):
            self.events.append(("SAMPLE",()))
            return True
        def absence_command(self,package):
            self.events.append(("PACKAGE_ABSENCE",(package,)))
    from unittest.mock import patch
    with contextlib.redirect_stdout(io.StringIO()):
        fault=Fake(True);reject(fault.preflight);assert not fault.events
        actual=Fake()
        def model_converge(sample,deadline):assert sample(deadline) and sample(deadline)
        with patch.dict(globals(),{"converge":model_converge}):actual.preflight()
        assert [k for k,v in actual.events if k.startswith("CONFIG_")]==["CONFIG_AIRPLANE","CONFIG_WIFI","CONFIG_DATA","CONFIG_GLOBAL_MOBILE_DATA"]
        assert [v[-1] for k,v in actual.events if k=="PACKAGE_ABSENCE"]==[PKG+x for x in ("",".test",".debug",".debug.test",".next",".next.test",".next.debug",".next.debug.test")]
        assert len([1 for k,v in actual.events if k=="SAMPLE"])==19
        real=Device(Path("/synthetic"))
        for rc,out,err,ok in ((0,b"",b"",True),(1,b"",b"",False),(0,b"private sentinel",b"",False),(0,b"",b"private sentinel",False)):
            calls=[]
            def mock_abs(cmd,timeout,stdout_cap,stderr_cap):
                calls.append((cmd,timeout,stdout_cap,stderr_cap))
                return subprocess.CompletedProcess(cmd,rc,out,err)
            with patch.dict(globals(),{"bounded_run":mock_abs}),contextlib.redirect_stdout(io.StringIO()) as receipt:
                if ok:real.absence_command(PKG)
                else:reject(lambda:real.absence_command(PKG))
            assert calls==[(["adb","-s",SERIAL,"shell","pm","list","packages","-u","--user","0",PKG],15,65536,65536)]
            assert "private sentinel" not in receipt.getvalue()
    cmd=lambda code:[sys.executable,"-c",code]
    check(bounded_run(cmd("raise SystemExit(7)")).returncode==7)
    for code,timeout,cap in (("print('x'*32)",5,8),("import sys;sys.stderr.write('x'*32)",5,8),
        ("import time;time.sleep(3)",.1,8),
        ("import os,time;p=os.fork();os._exit(0) if p else time.sleep(30)",.6,8192),
        ("import os,time;p=os.fork();os._exit(0) if p else None;os.close(1);os.close(2);time.sleep(30)",.6,8192)):
        reject(lambda:bounded_run(cmd(code),timeout=timeout,stdout_cap=cap,stderr_cap=cap))
    emit("SOURCE_SELF_TEST")

def main():
    if sys.argv[1:]==["--self-test"]:self_test();return
    if len(sys.argv)==5 and sys.argv[1]=="cleanup-observe":
        cleanup_observe(*sys.argv[2:]);return
    check(len(sys.argv)==2 and os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_EVENT_NAME")=="push"
          and os.environ.get("GITHUB_RUN_ATTEMPT")=="1" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted"
          and os.environ.get("RUNNER_OS")=="Linux" and os.environ.get("RUNNER_ARCH")=="X64" and os.getuid()!=0
          and all(k not in os.environ for k in ("QA_READ_TOKEN","GITHUB_TOKEN","GH_TOKEN")))
    root=Path(sys.argv[1]);owned_root(root)
    Device(root).preflight()

if __name__=="__main__":
    try:main()
    except CleanupHold:
        try:emit("HOLD","OWNED_COMMAND_CLEANUP_UNCONFIRMED")
        finally:sys.exit(3)
    except Exception:
        emit("HOLD",PHASE);sys.exit(2)
