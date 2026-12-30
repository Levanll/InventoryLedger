#!/usr/bin/env python3
"""One disposable no-app Inventory direct-parent pidfd provider qualification."""
import os
from pathlib import Path
import re
import selectors
import signal
import stat
import shutil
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
    print("QA_INVENTORY_PIDFD_NO_APP_"+key+"="+value,flush=True)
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
          root.parent==Path(os.environ["RUNNER_TEMP"]).resolve(strict=True) and root.name.startswith("inventory-original-upgrade-pidfd-diag-"))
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
        # No PID-only fallback. Dedicated supervisor supplies this witness.
        raise Hold()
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

# Dedicated direct parent, not a helper that waits on Bash's child. All
# original provider/strict offline/absence source remains inherited above.
LIVE_STATES={b"R",b"S",b"D",b"I"}
def proc_file(pid,kind,cap):
    check(type(pid) is int and pid>0 and kind in ("stat","status") and 0<cap<=65536)
    path=Path("/proc")/str(pid)/kind
    with path.open("rb") as f:
        before=os.fstat(f.fileno());raw=f.read(cap+1);after=os.fstat(f.fileno())
    final=path.stat()
    def pin(x):return x.st_dev,x.st_ino,x.st_uid,x.st_mode
    check(pin(before)==pin(after)==pin(final) and stat.S_ISREG(before.st_mode) and 0<len(raw)<=cap)
    return raw,before.st_uid

def exact_child_stat(raw,pid,parent):
    check(type(raw) is bytes and 0<len(raw)<=8192)
    prefix,sep,tail=raw.rpartition(b") ")
    fields=tail.split()
    check(sep and prefix.startswith(str(pid).encode()+b" (") and len(fields)>=20 and
          all(re.fullmatch(rb"[1-9][0-9]*",fields[j]) for j in (1,2,3,19)))
    state="LIVE" if fields[0] in LIVE_STATES else "Z" if fields[0]==b"Z" else "OTHER"
    check(state!="OTHER" and int(fields[1])==parent and int(fields[2])==int(fields[3])==pid)
    return state,int(fields[19])

def exact_child_status(raw,pid,parent,uid):
    check(type(raw) is bytes and 0<len(raw)<=65536 and raw.endswith(b"\n") and b"\r" not in raw and b"\x00" not in raw)
    lines=raw[:-1].split(b"\n")
    def row(key,pattern):
        marker=re.compile(rb"^[ \t]*"+key+rb"(?=[^A-Za-z0-9]|$)",re.I|re.ASCII)
        found=[x for x in lines if marker.search(x)]
        check(len(found)==1)
        m=re.fullmatch(key+rb":[ \t]+"+pattern,found[0]);check(m is not None)
        return m.groups()
    number=rb"(0|[1-9][0-9]{0,9})"
    for name,expected in ((b"Pid",pid),(b"Tgid",pid),(b"PPid",parent),(b"TracerPid",0)):
        check(int(row(name,number)[0])==expected)
    uids=row(b"Uid",b"[ \t]+".join([number]*4))
    check(tuple(map(int,uids))==(uid,uid,uid,uid))
    state=row(b"State",rb"(R \(running\)|S \(sleeping\)|D \(disk sleep\)|I \(idle\)|Z \(zombie\))")[0]
    return "Z" if state==b"Z (zombie)" else "LIVE"

def terminal_receipt(info,pid,uid):
    check(info is not None and info.si_pid==pid and info.si_uid==uid and info.si_signo==signal.SIGCHLD
          and info.si_code==os.CLD_EXITED and info.si_status==0)
    return info.si_pid,info.si_uid,info.si_signo,info.si_code,info.si_status

def terminal_scan_proc(pid,leader=False):
    # The existing proc_record implementation is called exactly once.
    # Only the diagnostic category is added; no raw row/error or PID.
    try:return proc_record(pid)
    except (FileNotFoundError,ProcessLookupError):
        if leader:emit("TERMINAL_SCAN_PROC_RECORD","LEADER_VANISHED")
        raise
    except Hold as exc:
        emit("TERMINAL_SCAN_PROC_RECORD",{"COMMAND_PID":"PID_HOLD","COMMAND_PROC_BOUND":"BOUND_HOLD",
             "COMMAND_PROC_SHAPE":"SHAPE_HOLD"}.get(str(exc),"OTHER_HOLD"))
        raise
    except OSError:
        emit("TERMINAL_SCAN_PROC_RECORD","IO_HOLD");raise
    except Exception:
        emit("TERMINAL_SCAN_PROC_RECORD","OTHER_HOLD");raise

def terminal_scan_leader(pid,start,which):
    # Exact existing leader_witness checks and short-circuit order, with
    # fixed stage markers to distinguish the original failure condition.
    check(which in ("BEFORE","AFTER"))
    prefix="TERMINAL_SCAN_LEADER_"+which+"_"
    stage(prefix+"PROC")
    state,pgid,sid,seen_start=terminal_scan_proc(pid,leader=True)
    stage(prefix+"PGRP_SESSION")
    need(pgid==sid==pid,"COMMAND_LEADER_IDENTITY")
    stage(prefix+"GETPGID")
    need(os.getpgid(pid)==pid,"COMMAND_LEADER_IDENTITY")
    stage(prefix+"GETSID")
    need(os.getsid(pid)==pid,"COMMAND_LEADER_IDENTITY")
    stage(prefix+"START")
    need(seen_start>0 and (start is None or start==seen_start),"COMMAND_LEADER_IDENTITY")
    emit(prefix+"PASS")

def terminal_session_members(pid,start):
    # Diagnostic copy of the original one complete read-only scan. No
    # settling/retry, no new process access, no altered member predicate.
    # Generic bounded-command live_session_members stays unchanged.
    terminal_scan_leader(pid,start,"BEFORE")
    found=[]
    count=0
    vanished=False
    stage("TERMINAL_SCAN_ENUM_OPEN")
    with os.scandir("/proc") as scan:
        stage("TERMINAL_SCAN_ENUM_ITERATION")
        for item in scan:
            if not re.fullmatch("[1-9][0-9]*",item.name):continue
            count+=1
            if count>8192:stage("TERMINAL_SCAN_ENUM_BOUND")
            need(count<=8192,"COMMAND_PROC_SCAN_BOUND")
            other=int(item.name)
            if other==pid:continue
            try:state,pgid,sid,_=terminal_scan_proc(other)
            except (FileNotFoundError,ProcessLookupError):
                vanished=True;continue
            except Exception:
                stage("TERMINAL_SCAN_PROC_RECORD_HOLD");raise
            if sid==pid and state not in (b"Z",b"X"):found.append((other,pgid))
    terminal_scan_leader(pid,start,"AFTER")
    emit("TERMINAL_SCAN_VANISHED","SOME" if vanished else "NONE")
    emit("TERMINAL_SCAN_LIVE_SESSION_COUNT","ZERO" if not found else "ONE" if len(found)==1 else "MULTIPLE")
    emit("TERMINAL_SCAN_COMPLETE")
    return found

def post_reap_absence(rows,proc_absent,deadline,now=time.monotonic,sleep=time.sleep):
    while now()<deadline:
        check(proc_absent())
        observed=rows()
        if not observed:
            check(now()<deadline and proc_absent())
            return
        # Existing expected serial may disappear asynchronously; no command
        # to it follows the reap. Foreign or unknown rows HOLD.
        check(observed in ([[SERIAL,"offline"]],[[SERIAL,"device"]]))
        sleep(.25)
    raise Hold()

def proc_is_absent(pid):
    check(type(pid) is int and pid>0)
    # Never collapse permission/I/O failures into "absent". Only ENOENT
    # for both original PID directory and stat entry is actual absence.
    for path in (Path("/proc",str(pid),"stat"),Path("/proc",str(pid))):
        try:os.stat(path,follow_symlinks=False)
        except FileNotFoundError:continue
        else:return False
    return True


# A separate narrow owned-cohort qualification. These retained descriptors
# are observation-only, never signalled or waited/reaped by this supervisor.
import select
COHORT_LIMIT=32
COHORT_DEPTH=32
TERMINAL_STATES={b"Z",b"X"}
def cohort_deadline(deadline):
    check(time.monotonic()<deadline)
def cohort_row(raw,pid):
    check(type(raw) is bytes and 0<len(raw)<=8192 and raw.endswith(b"\n") and b"\x00" not in raw)
    prefix,sep,tail=raw.rpartition(b") ")
    f=tail.split()
    check(sep and prefix.startswith(str(pid).encode()+b" (") and len(f)>=20 and
          f[0] in LIVE_STATES|TERMINAL_STATES and
          all(re.fullmatch(rb"[1-9][0-9]*",f[i]) for i in (1,2,3,19)))
    return f[0],int(f[1]),int(f[2]),int(f[3]),int(f[19])

def cohort_status(raw,pid,uid):
    check(type(raw) is bytes and 0<len(raw)<=65536 and raw.endswith(b"\n") and b"\r" not in raw and b"\x00" not in raw)
    lines=raw[:-1].split(b"\n")
    def row(key,pattern):
        marker=re.compile(rb"^[ \t]*"+key+rb"(?=[^A-Za-z0-9]|$)",re.I|re.ASCII)
        found=[x for x in lines if marker.search(x)]
        check(len(found)==1)
        m=re.fullmatch(key+rb":[ \t]+"+pattern,found[0]);check(m is not None)
        return m.groups()
    number=rb"(0|[1-9][0-9]{0,9})"
    for name,expected in ((b"Pid",pid),(b"Tgid",pid),(b"TracerPid",0)):
        check(int(row(name,number)[0])==expected)
    check(tuple(map(int,row(b"Uid",b"[ \t]+".join([number]*4))))==(uid,)*4)
    parent=int(row(b"PPid",number)[0]);check(parent>0)
    state=row(b"State",rb"(R \(running\)|S \(sleeping\)|D \(disk sleep\)|I \(idle\)|Z \(zombie\)|X \(dead\))")[0][:1]
    return state,parent

def cohort_fdinfo(raw,pid,terminal):
    check(type(raw) is bytes and 0<len(raw)<=8192 and raw.endswith(b"\n") and b"\r" not in raw and b"\x00" not in raw)
    lines=raw[:-1].split(b"\n")
    def row(key):
        found=[x for x in lines if re.match(rb"^[ \t]*"+key+rb"(?=[^A-Za-z0-9]|$)",x,re.I|re.ASCII)]
        check(len(found)==1)
        m=re.fullmatch(key+rb":[ \t]+(-1|[1-9][0-9]*)",found[0]);check(m is not None)
        n=int(m.group(1));check(n==pid or (terminal and n==-1));return n
    n=row(b"Pid");check(row(b"NSpid")==n);return n

def cohort_read_fd(fd,cap,deadline):
    cohort_deadline(deadline)
    before=os.fstat(fd)
    check(stat.S_ISREG(before.st_mode))
    chunks=[];size=0
    while True:
        cohort_deadline(deadline)
        data=os.read(fd,min(8192,cap-size+1))
        if not data:break
        size+=len(data);check(size<=cap);chunks.append(data)
    after=os.fstat(fd);cohort_deadline(deadline)
    check((before.st_dev,before.st_ino,before.st_uid,before.st_mode)==(after.st_dev,after.st_ino,after.st_uid,after.st_mode)
          and 0<size<=cap)
    return b"".join(chunks),before.st_uid

def cohort_pin(st):
    check(stat.S_ISDIR(st.st_mode))
    return st.st_dev,st.st_ino

def cohort_scan(pid,start,deadline,known=()):
    # Same complete /proc traversal and original live-membership definition,
    # plus bounded internal rows for all session members and all known PIDs.
    # A seen known PID in any other session is not ignored.
    stage("COHORT_SCAN_BEFORE");cohort_deadline(deadline)
    terminal_scan_leader(pid,start,"BEFORE")
    found={};count=0;vanished=False;numeric=set()
    stage("COHORT_SCAN_ENUM")
    with os.scandir("/proc") as scan:
        for item in scan:
            cohort_deadline(deadline)
            if not re.fullmatch("[1-9][0-9]*",item.name):continue
            count+=1;need(count<=8192,"COMMAND_PROC_SCAN_BOUND")
            other=int(item.name);check(other not in numeric);numeric.add(other)
            if other==pid:continue
            try:row=terminal_scan_proc(other)
            except (FileNotFoundError,ProcessLookupError):vanished=True;continue
            if row[2]==pid or other in known:
                found[other]=row;check(len(found)<=COHORT_LIMIT)
    terminal_scan_leader(pid,start,"AFTER");cohort_deadline(deadline)
    emit("COHORT_SCAN_VANISHED","SOME" if vanished else "NONE")
    return found,numeric

def cohort_lineage(parents,leader):
    check(len(parents)<=COHORT_LIMIT)
    depth={}
    for member in parents:
        seen=set();node=member
        while node!=leader:
            check(node in parents and node not in seen and len(seen)<COHORT_DEPTH)
            seen.add(node);node=parents[node]
        depth[member]=len(seen)
    return depth

class CohortPin:
    def __init__(self,pid,leader,uid):
        self.pid=pid;self.leader=leader;self.uid=uid
        self.dirfd=None;self.pidfd=None;self.pin=None;self.start=None;self.parent=None
        self.reparent=None;self.terminal=False
    def close(self):
        failure=False
        for k in ("pidfd","dirfd"):
            fd=getattr(self,k)
            if fd is not None:
                setattr(self,k,None)
                try:os.close(fd)
                except OSError:failure=True
        check(not failure)
    def current_dir(self):
        # Only current numeric directory metadata, never its new contents.
        try:st=os.stat(Path("/proc")/str(self.pid),follow_symlinks=False)
        except FileNotFoundError:return None
        return cohort_pin(st)
    def anchored(self,kind,cap,deadline):
        check(self.dirfd is not None and cohort_pin(os.fstat(self.dirfd))==self.pin)
        fd=os.open(kind,os.O_RDONLY|os.O_CLOEXEC|os.O_NOFOLLOW,dir_fd=self.dirfd)
        try:raw,owner=cohort_read_fd(fd,cap,deadline)
        finally:os.close(fd)
        check(cohort_pin(os.fstat(self.dirfd))==self.pin)
        return raw,owner
    def observed(self,deadline,terminal):
        check(self.current_dir()==self.pin)
        before,own1=self.anchored("stat",8192,deadline);a=cohort_row(before,self.pid)
        status,own2=self.anchored("status",65536,deadline);state,parent=cohort_status(status,self.pid,self.uid)
        after,own3=self.anchored("stat",8192,deadline);b=cohort_row(after,self.pid)
        check(a[1:]==b[1:] and parent==b[1] and b[2]==b[3]==self.leader
              and self.current_dir()==self.pin)
        check(self.start is None or b[4]==self.start)
        if terminal:
            check(a[0] in TERMINAL_STATES and state in TERMINAL_STATES and b[0] in TERMINAL_STATES)
        else:
            check(a[0] in LIVE_STATES and state in LIVE_STATES and b[0] in LIVE_STATES and
                  own1==own2==own3==os.fstat(self.dirfd).st_uid==self.uid)
        return b
    def readiness(self,deadline):
        cohort_deadline(deadline);check(self.pidfd is not None and not os.get_inheritable(self.pidfd))
        poll=select.poll();poll.register(self.pidfd,select.POLLIN)
        events=poll.poll(0)
        if not events:ready=False
        else:
            check(len(events)==1 and events[0][0]==self.pidfd)
            mask=events[0][1];allowed=select.POLLIN|select.POLLRDNORM|select.POLLHUP
            check(mask&select.POLLIN and not mask&~allowed);ready=True
        fd=os.open("/proc/self/fdinfo/"+str(self.pidfd),os.O_RDONLY|os.O_CLOEXEC|os.O_NOFOLLOW)
        try:raw,_=cohort_read_fd(fd,8192,deadline)
        finally:os.close(fd)
        number=cohort_fdinfo(raw,self.pid,ready)
        check(not self.terminal or ready)
        return ready,number
    def admit(self,row,deadline):
        stage("COHORT_PIN_OPEN")
        check(self.dirfd is None and self.pidfd is None and row[0] in LIVE_STATES and row[1]==row[2]==self.leader)
        self.dirfd=os.open(Path("/proc")/str(self.pid),os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW|os.O_CLOEXEC)
        st=os.fstat(self.dirfd);self.pin=cohort_pin(st)
        check(st.st_uid==self.uid and not os.get_inheritable(self.dirfd))
        first=self.observed(deadline,False);self.start=first[4];self.parent=first[1]
        check(self.start==row[3])
        self.pidfd=os.pidfd_open(self.pid,0)
        check(self.readiness(deadline)==(False,self.pid))
        second=self.observed(deadline,False)
        check(first[1:]==second[1:] and self.readiness(deadline)==(False,self.pid))
        emit("COHORT_PIN")
    def precheck(self,row,deadline):
        check(row[0] in LIVE_STATES and row[1]==row[2]==self.leader and row[3]==self.start)
        check(self.readiness(deadline)==(False,self.pid))
        actual=self.observed(deadline,False)
        check(actual[1]==self.parent and self.readiness(deadline)==(False,self.pid))
        return self.parent
    def parent_check(self,parent,terminal_parents):
        check(parent>0 and parent!=self.pid)
        if self.reparent is not None:check(parent==self.reparent)
        elif parent!=self.parent:
            check(self.parent in terminal_parents)
            self.reparent=parent
    def postcheck(self,row,seen_numeric,deadline,terminal_parents):
        check(type(seen_numeric) is bool and (row is None or seen_numeric))
        # A prior unsupported scan state is already uncertainty; do not
        # poll or accept a later live observation as a cure.
        check(row is None or (row[0] in LIVE_STATES|TERMINAL_STATES and
             row[1]==row[2]==self.leader and row[3]==self.start))
        ready,number=self.readiness(deadline)
        if row is not None:
            check((row[0] in TERMINAL_STATES)==ready)
            check(number==self.pid)
            actual=self.observed(deadline,ready)
            self.parent_check(actual[1],terminal_parents)
            check(self.readiness(deadline)==(ready,self.pid))
        else:
            # Only definite disappearance of the original anchored task,
            # never a numeric replacement (even a foreign-session process).
            check(ready and number==-1 and self.current_dir() is None)
            for kind,cap in (("stat",8192),("status",65536)):
                try:self.anchored(kind,cap,deadline)
                except (FileNotFoundError,ProcessLookupError):pass
                else:raise Hold()
            check(self.current_dir() is None and self.readiness(deadline)==(True,-1))
            # A vanished row may have been enumerated before it disappeared;
            # the retained pidfd and two exact ENOENT witnesses are mandatory.
        self.terminal=ready
        return ready

class OwnedCohort:
    def __init__(self,pid,start,uid):
        self.pid=pid;self.start=start;self.uid=uid;self.members={};self.depth={};self.admitted=False
    def close(self):
        failure=False
        for member in self.members.values():
            try:member.close()
            except (Hold,OSError):failure=True
        check(not failure)
    def first(self,deadline):
        stage("COHORT_PRE_FIRST")
        rows,_=cohort_scan(self.pid,self.start,deadline)
        for p,row in rows.items():
            check(row[0] in LIVE_STATES and row[1]==row[2]==self.pid)
            member=CohortPin(p,self.pid,self.uid);self.members[p]=member
            member.admit(row,deadline)
        parents={p:m.parent for p,m in self.members.items()}
        self.depth=cohort_lineage(parents,self.pid)
        emit("COHORT_PRE_FIRST_COUNT","EMPTY" if not rows else "ONE" if len(rows)==1 else "MULTIPLE")
    def second(self,deadline):
        stage("COHORT_PRE_SECOND")
        rows,_=cohort_scan(self.pid,self.start,deadline,self.members)
        check(set(rows)==set(self.members))
        parents={p:m.precheck(rows[p],deadline) for p,m in self.members.items()}
        check(cohort_lineage(parents,self.pid)==self.depth)
        cohort_deadline(deadline);self.admitted=True;emit("COHORT_PRE_ADMISSION")
    def observe(self,deadline):
        global PHASE
        stage("COHORT_POST_SCAN");check(self.admitted)
        rows,numeric=cohort_scan(self.pid,self.start,deadline,self.members)
        stage("COHORT_POST_ROW_SET")
        admitted=set(rows)<=set(self.members)
        emit("COHORT_POST_ROW_SET","YES" if admitted else "NO")
        check(admitted)
        # Same short-circuit order and single iteration as the earlier all
        # expression; no extra process read/poll and no raw identity output.
        for p,row in rows.items():
            # Assign the exact phase before each existing expression, but
            # only emit a fixed first failure or all-rows aggregate. No
            # repeated per-row labels expose an exact cohort count.
            PHASE="COHORT_POST_ROW_STATE"
            canonical=row[0] in LIVE_STATES|TERMINAL_STATES
            if not canonical:
                stage(PHASE);emit(PHASE,"NO");raise Hold()
            PHASE="COHORT_POST_ROW_SESSION"
            same_session=row[1]==row[2]==self.pid
            if not same_session:
                stage(PHASE);emit(PHASE,"NO");raise Hold()
            PHASE="COHORT_POST_ROW_START"
            same_start=row[3]==self.members[p].start
            if not same_start:
                stage(PHASE);emit(PHASE,"NO");raise Hold()
        stage("COHORT_POST_ROW_GATE")
        for label in ("COHORT_POST_ROW_STATE","COHORT_POST_ROW_SESSION","COHORT_POST_ROW_START"):
            emit(label,"YES")
        emit("COHORT_POST_ROW_GATE")
        terminal={self.pid}
        # Ancestors first; a new PPid is admitted only after its original
        # pre-pinned parent has exact terminal observation in this sample.
        for p in sorted(self.members,key=lambda p:self.depth[p]):
            stage("COHORT_POST_MEMBER")
            if self.members[p].postcheck(rows.get(p),p in numeric,deadline,terminal):terminal.add(p)
        live=[p for p,row in rows.items() if row[0] not in TERMINAL_STATES]
        check(set(live)==set(self.members)-terminal)
        cohort_deadline(deadline)
        emit("COHORT_POST_LIVE_COUNT","ZERO" if not live else "ONE" if len(live)==1 else "MULTIPLE")
        emit("COHORT_POST_ALL_TERMINAL","YES" if not live else "NO")
        return not live

class Supervisor(Device):
    def __init__(self,root,sdk,avd):
        super().__init__(root)
        self.sdk=sdk;self.avd_name=avd
        self.pid=None;self.fd=None;self.start=None
        self.parent=os.getpid();self.uid=os.getuid()
        self.path=None;self.tool_pins={};self.admitted=False;self.kill_sent=False;self.reap_attempted=False;self.reaped=False
        self.cohort=None
        self.launcher=sdk/"emulator/emulator"
        self.engine=sdk/"emulator/qemu/linux-x86_64/qemu-system-x86_64-headless"
        self.adb_path=sdk/"platform-tools/adb"
    def tool_pin(self,path):
        check(path.is_absolute() and path.resolve(strict=True)==path and not path.is_symlink() and self.sdk in path.parents)
        s=path.stat();check(stat.S_ISREG(s.st_mode) and os.access(path,os.X_OK))
        return s.st_dev,s.st_ino
    def raw_stat(self):
        return proc_file(self.pid,"stat",8192)
    def raw_status(self):
        return proc_file(self.pid,"status",65536)
    def wait_event(self,nowait=True):
        check(self.fd is not None and self.pid is not None and not self.reaped)
        flags=os.WEXITED|os.WNOHANG|(os.WNOWAIT if nowait else 0)
        return os.waitid(os.P_PIDFD,self.fd,flags)
    def path_witness(self):
        link=Path("/proc")/str(self.pid)/"exe"
        value=Path(os.readlink(link))
        # Exact -no-window launcher selects the Linux x64 headless engine.
        # Closed categories only: never retain or emit an unknown path.
        emit("LIVE_EXE_CLASS","LAUNCHER" if value==self.launcher else "HEADLESS_ENGINE" if value==self.engine else "OTHER")
        check(value in (self.launcher,self.engine))
        pin=self.tool_pin(value)
        check(self.tool_pins.get(value)==pin)
        got=link.stat();check((got.st_dev,got.st_ino)==pin)
        emit("LIVE_EXE_PIN")
        return value,pin
    def witness(self,terminal=False):
        check(self.fd is not None and self.pid is not None and (not terminal or self.kill_sent))
        prefix="TERMINAL_WITNESS_" if terminal else "LIVE_WITNESS_"
        stage(prefix+"STAT_FIRST")
        a,owner_a=self.raw_stat();s1,start1=exact_child_stat(a,self.pid,self.parent)
        emit(prefix+"STAT_FIRST",s1)
        stage(prefix+"STATUS_UID_PARENT")
        status,owner_status=self.raw_status()
        ss=exact_child_status(status,self.pid,self.parent,self.uid)
        emit(prefix+"STATUS_UID_PARENT",ss)
        executable=None
        if s1==ss=="LIVE":
            stage(prefix+"EXE")
            executable=self.path_witness()
        stage(prefix+"STAT_SECOND")
        b,owner_b=self.raw_stat();s2,start2=exact_child_stat(b,self.pid,self.parent)
        emit(prefix+"STAT_SECOND",s2)
        stage(prefix+"START_MATCH")
        check(start1==start2 and (self.start is None or self.start==start1))
        emit(prefix+"START_MATCH")
        # The retained own-child handle and bracketed actual status are
        # authority. A terminal proc *inode* owner is only a diagnostic.
        if s2=="LIVE":
            stage(prefix+"LIVE_INODE_OWNER")
            check(s1==ss=="LIVE" and owner_a==owner_status==owner_b==self.uid and executable is not None)
            emit(prefix+"LIVE_INODE_OWNER")
            stage(prefix+"PATH_TRANSITION")
            if self.path is not None:
                check(executable==self.path or (not self.admitted and self.path[0]==self.launcher and executable[0]==self.engine))
            emit(prefix+"PATH_TRANSITION","STABLE" if executable==self.path else "INITIAL" if self.path is None else "LAUNCHER_TO_HEADLESS")
            self.path=executable
        else:
            stage(prefix+"TERMINAL_TRANSITION")
            check(terminal and self.start==start1 and self.admitted and
                  (s1,ss,s2) in (("LIVE","LIVE","Z"),("LIVE","Z","Z"),("Z","Z","Z")))
            emit(prefix+"TERMINAL_TRANSITION")
            # No executable read in the stable terminal Z path; actual UID
            # tuple, parent and exact start above are mandatory, not inode UID.
        if self.start is None:
            check(s2=="LIVE");self.start=start1
        return s2,owner_b==self.uid
    def live(self):
        stage("LIVE_PIDFD_PRE_WAIT")
        pre=self.wait_event();emit("LIVE_PIDFD_PRE_WAIT","NO_TERMINAL" if pre is None else "TERMINAL_PRESENT")
        check(pre is None)
        state,_=self.witness()
        stage("LIVE_PIDFD_POST_WAIT")
        check(state=="LIVE")
        post=self.wait_event();emit("LIVE_PIDFD_POST_WAIT","NO_TERMINAL" if post is None else "TERMINAL_PRESENT")
        check(post is None)
    def host_pid(self):
        stage("LIVE_PIDFD_CHILD");self.live();emit("LIVE_PIDFD_CHILD")
    def rows(self):
        raw=self.command("SUPERVISOR_SERIAL_ROWS",["adb","devices"],10,4096)
        lines=raw.splitlines();check(lines and lines[0]=="List of devices attached")
        rows=[x.split() for x in lines[1:] if x.strip()]
        check(all(len(x)==2 for x in rows))
        emit("SUPERVISOR_SERIAL_CLASS","EMPTY" if not rows else "SOLE_EXPECTED_DEVICE" if rows==[[SERIAL,"device"]] else
             "SOLE_EXPECTED_OFFLINE" if rows==[[SERIAL,"offline"]] else "OTHER")
        return rows
    def boot_owner(self):
        owned_root(self.root);self.live()
        check(self.rows()==[[SERIAL,"device"]])
        check(self.adb("SUPERVISOR_AVD","emu","avd","name",timeout=10,cap=4096).splitlines()==[self.avd_name,"OK"])
        check(self.rows()==[[SERIAL,"device"]]);self.live()
    def fork_exec(self,argv):
        check(self.pid is None and self.fd is None and self.parent==os.getpid())
        # CLOEXEC handshake: child writes one fixed failure byte only; EOF
        # after exec plus exact subsequent live identity is required.
        read_fd,write_fd=os.pipe2(os.O_CLOEXEC)
        if min(read_fd,write_fd)<3:
            os.close(read_fd);os.close(write_fd);raise Hold()
        try:pid=os.fork()
        except BaseException:
            os.close(read_fd);os.close(write_fd);raise
        if pid==0:
            try:
                os.close(read_fd)
                os.setsid()
                null=os.open("/dev/null",os.O_RDWR|os.O_CLOEXEC)
                check(null>=3)
                for target in (0,1,2):os.dup2(null,target,inheritable=True)
                os.close(null)
                os.execve(argv[0],argv,dict(os.environ))
            except BaseException:
                try:os.write(write_fd,b"X")
                except BaseException:pass
            finally:os._exit(127)
        self.pid=pid
        os.close(write_fd)
        try:
            self.fd=os.pidfd_open(pid,0)
            check(type(self.fd) is int and self.fd>=0)
            deadline=time.monotonic()+5
            with selectors.DefaultSelector() as sel:
                sel.register(read_fd,selectors.EVENT_READ)
                remaining=deadline-time.monotonic();check(remaining>0 and bool(sel.select(remaining)))
                check(os.read(read_fd,2)==b"" and time.monotonic()<deadline)
        finally:os.close(read_fd)
    def spawn(self):
        stage("PIDFD_SUPPORT")
        check(all(hasattr(os,k) for k in ("pidfd_open","waitid","P_PIDFD","WEXITED","WNOHANG","WNOWAIT","CLD_EXITED","fork","pipe2","setsid","execve"))
              and signal.getsignal(signal.SIGCHLD)==signal.SIG_DFL)
        check(self.parent==os.getpid() and self.uid==os.getuid()==os.geteuid()!=0)
        owned_root(self.root)
        for label,tool in (("SDK_LAUNCHER_PIN",self.launcher),("SDK_HEADLESS_ENGINE_PIN",self.engine),("SDK_ADB_PIN",self.adb_path)):
            stage(label);self.tool_pins[tool]=self.tool_pin(tool);emit(label)
        check(shutil.which("adb")==str(self.adb_path) and self.rows()==[])
        check(self.avd_name=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.root.name))
        os.environ["QA_OWNED_AVD"]=self.avd_name
        argv=[str(self.launcher),"-avd",self.avd_name,"-port","5562","-no-window","-no-audio","-no-snapshot","-wipe-data",
              "-memory","3072","-gpu","swiftshader_indirect","-camera-back","none","-camera-front","none","-no-boot-anim"]
        # Fixed direct fork/exec; the same Python parent retains child and
        # pidfd. No Popen implicit polling or other parent may consume it.
        stage("DIRECT_CHILD_SPAWN")
        self.fork_exec(argv)
        self.live();emit("DIRECT_CHILD_PIDFD")
        stage("AVD_BOOT")
        deadline=time.monotonic()+360
        while time.monotonic()<deadline:
            stage("AVD_BOOT_LIVE")
            self.live();rows=self.rows()
            stage("AVD_BOOT_SERIAL_ADMISSION")
            if rows==[[SERIAL,"device"]]:
                self.boot_owner()
                boot=self.shell("BOOT_COMPLETED","getprop","sys.boot_completed",timeout=15,cap=8192)
                if scalar(boot,("1",))=="1":
                    check(time.monotonic()<deadline)
                    break
                check(scalar(boot,("0","")) in ("0",""))
            else:check(rows in ([],[[SERIAL,"offline"]]))
            time.sleep(2)
        else:raise Hold()
        self.boot_owner();check(self.path is not None and self.path[0]==self.engine)
        # Exact ordinary UID/user0 owner before admitting configuration.
        self.owner();self.admitted=True;emit("DIRECT_CHILD_LIVE_ADMITTED")
        for label,args in (
            ("CONFIG_GEOMETRY",("wm","size","1080x1920")),
            ("CONFIG_DENSITY",("wm","density","360")),
            ("CONFIG_FONT",("settings","put","system","font_scale","1.0"))):
            self.owner();self.shell(label,*args);emit(label)
        self.owner()
    def terminal_wait(self):
        stage("PIDFD_TERMINAL_WAIT")
        check(self.kill_sent and self.admitted and not self.reap_attempted)
        deadline=time.monotonic()+15
        while time.monotonic()<deadline:
            info=self.wait_event()
            if info is not None:
                first=terminal_receipt(info,self.pid,self.uid)
                state,inode_owner=self.witness(terminal=True);check(state=="Z")
                # No raw process identifiers. A mismatching inode owner is
                # expected in some kernels, never a credential exemption.
                emit("TERMINAL_PROC_INODE_OWNER","MATCH" if inode_owner else "MISMATCH")
                emit("TERMINAL_STATUS_UID_PARENT_START")
                check(self.cohort is not None and self.cohort.admitted)
                while True:
                    check(terminal_receipt(self.wait_event(),self.pid,self.uid)==first)
                    check(self.witness(terminal=True)[0]=="Z" and time.monotonic()<deadline)
                    if self.cohort.observe(deadline):break
                    check(time.monotonic()+.15<deadline);time.sleep(.15)
                stage("TERMINAL_SCAN_ZERO_GATE")
                check(self.witness(terminal=True)[0]=="Z" and time.monotonic()<deadline)
                check(terminal_receipt(self.wait_event(),self.pid,self.uid)==first)
                cohort_deadline(deadline)
                # Exactly one reaping wait on retained pidfd, original parent.
                self.reap_attempted=True
                last=terminal_receipt(self.wait_event(nowait=False),self.pid,self.uid)
                check(last==first)
                self.reaped=True;check(time.monotonic()<deadline);emit("OWN_CHILD_REAP")
                return
            state,_=self.witness(terminal=True);check(state in ("LIVE","Z"))
            check(time.monotonic()<deadline);time.sleep(.1)
        raise Hold()
    def shutdown(self):
        stage("GRACEFUL_OWNER_KILL")
        check(self.admitted and not self.kill_sent and not self.reap_attempted)
        check(self.sample(time.monotonic()+20));self.owner()
        self.live()
        deadline=time.monotonic()+45
        self.cohort=OwnedCohort(self.pid,self.start,self.uid)
        self.cohort.first(deadline)
        check(self.sample(deadline));self.owner(deadline)
        self.live();self.cohort.second(deadline)
        self.live();cohort_deadline(deadline);self.kill_sent=True
        # Existing one exact owner-admitted graceful emulator kill only.
        result=bounded_run(["adb","-s",SERIAL,"emu","kill"],timeout=10,stdout_cap=8192,stderr_cap=8192)
        check(result.returncode==0 and result.stderr==b"")
        emit("GRACEFUL_OWNER_KILL")
        self.terminal_wait()
        stage("POST_REAP_ROWS_AND_PROC")
        # No signal or wait on any later process or bare numeric PID.
        check(self.reaped)
        post_reap_absence(self.rows,lambda:proc_is_absent(self.pid),time.monotonic()+10)
        owned_root(self.root);emit("POST_REAP_ROWS_AND_PROC")
        emit("SUPERVISOR_CLEANUP","PASS")
    def close(self):
        try:
            if self.cohort is not None:self.cohort.close()
        finally:
            if self.fd is not None:
                os.close(self.fd);self.fd=None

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

def supervisor_source_self_test():
    from types import SimpleNamespace
    from unittest.mock import patch
    import contextlib,io
    def reject(fn):
        try:fn()
        except (Hold,OSError,ChildProcessError):return
        raise AssertionError("unexpected admission")
    pid,parent,uid,start=42,7,1001,999
    def statrow(state=b"R",ppid=parent,clock=start,group=pid):
        fields=[state,str(ppid).encode(),str(group).encode(),str(group).encode()]+[b"1"]*15+[str(clock).encode()]
        return b"42 (private sentinel) "+b" ".join(fields)+b"\n"
    def statusrow(state=b"R (running)",ppid=parent,owner=uid,pid_value=pid,tracer=0):
        return (b"State:\t"+state+b"\nTgid:\t"+str(pid).encode()+b"\nPid:\t"+str(pid_value).encode()+
                b"\nPPid:\t"+str(ppid).encode()+b"\nTracerPid:\t"+str(tracer).encode()+b"\nUid:\t"+
                b"\t".join([str(owner).encode()]*4)+b"\n")
    assert exact_child_stat(statrow(),pid,parent)==("LIVE",start)
    assert exact_child_status(statusrow(),pid,parent,uid)=="LIVE"
    assert exact_child_stat(statrow(b"Z"),pid,parent)==("Z",start)
    assert exact_child_status(statusrow(b"Z (zombie)"),pid,parent,uid)=="Z"
    for bad in (statrow(ppid=9),statrow(group=41),statrow(b"T"),b"private sentinel"):
        reject(lambda:exact_child_stat(bad,pid,parent))
    for bad in (statusrow(ppid=9),statusrow(owner=0),statusrow(pid_value=43),statusrow(tracer=1),
                statusrow()+b"Uid: 1001 1001 1001 1001\n",statusrow().replace(b"Uid:",b"UID:"),statusrow().replace(b"Uid:",b"Uid :")):
        reject(lambda:exact_child_status(bad,pid,parent,uid))
    class Fake(Supervisor):
        def __init__(self):
            super().__init__(Path("/fixture"),Path("/sdk"),"fixture")
            self.pid=pid;self.fd=123;self.parent=parent;self.uid=uid;self.start=start
            self.path=(self.engine,(1,2));self.admitted=True;self.kill_sent=True
            self.waits=[];self.events=[];self.owner_inode=0;self.bad_status=None;self.bad_stat=None
            self.cohort=SimpleNamespace(admitted=True,observe=lambda deadline:True)
        def raw_stat(self):return self.bad_stat or statrow(b"Z"),self.owner_inode
        def raw_status(self):return self.bad_status or statusrow(b"Z (zombie)"),self.owner_inode
        def path_witness(self):raise AssertionError("terminal exe read")
        def wait_event(self,nowait=True):
            self.waits.append(nowait);return self.receipt
    ok=SimpleNamespace(si_pid=pid,si_uid=uid,si_signo=signal.SIGCHLD,si_code=os.CLD_EXITED,si_status=0)
    f=Fake();f.receipt=ok
    with contextlib.redirect_stdout(io.StringIO()):
        assert f.witness(True)==("Z",False)
    # Exact documented -no-window backend, no ordinary/other binary fallback.
    path_probe=Supervisor(Path("/fixture"),Path("/sdk"),"fixture")
    path_probe.pid=pid;path_probe.tool_pins={path_probe.launcher:(1,2),path_probe.engine:(1,2)}
    assert path_probe.engine==Path("/sdk/emulator/qemu/linux-x86_64/qemu-system-x86_64-headless")
    with contextlib.redirect_stdout(io.StringIO()) as receipt,patch.object(path_probe,"tool_pin",return_value=(1,2)),patch.object(Path,"stat",return_value=SimpleNamespace(st_dev=1,st_ino=2)):
        for value in (path_probe.launcher,path_probe.engine):
            with patch.object(os,"readlink",return_value=str(value)):
                assert path_probe.path_witness()==(value,(1,2))
        for value in (Path("/sdk/emulator/qemu/linux-x86_64/qemu-system-x86_64"),Path("/foreign/private-sentinel")):
            with patch.object(os,"readlink",return_value=str(value)):
                reject(path_probe.path_witness)
        assert "private-sentinel" not in receipt.getvalue()
        path_probe.tool_pins[path_probe.engine]=(9,9)
        with patch.object(os,"readlink",return_value=str(path_probe.engine)):
            reject(path_probe.path_witness)
    class LiveFake(Fake):
        def __init__(self):
            super().__init__();self.admitted=False;self.kill_sent=False;self.owner_inode=uid;self.path=None
            self.executable=(self.launcher,(1,2))
        def raw_stat(self):return statrow(),self.owner_inode
        def raw_status(self):return statusrow(),self.owner_inode
        def path_witness(self):return self.executable
    with contextlib.redirect_stdout(io.StringIO()) as receipt:
        g=LiveFake();assert g.witness()==("LIVE",True) and g.path[0]==g.launcher
        g.executable=(g.engine,(3,4));assert g.witness()==("LIVE",True) and g.path[0]==g.engine
        g.admitted=True;assert g.witness()==("LIVE",True)
        g.executable=(g.launcher,(1,2));reject(g.witness)
        g.executable=(g.engine,(3,5));reject(g.witness)
        assert "LAUNCHER_TO_HEADLESS" in receipt.getvalue()
        f1=Fake();f1.receipt=ok;reject(f1.live);assert f1.waits==[True]
    with contextlib.redirect_stdout(io.StringIO()) as sink,patch.dict(globals(),{"terminal_session_members":lambda pid,clock:[]}):
        f.terminal_wait()
        assert f.reaped and f.reap_attempted and f.waits==[True,True,True,False] and "TERMINAL_PROC_INODE_OWNER=MISMATCH" in sink.getvalue()
        reject(f.terminal_wait);assert f.waits==[True,True,True,False]
        for field,value in (("si_pid",43),("si_uid",0),("si_code",os.CLD_KILLED),("si_status",1),("si_signo",0)):
            f=Fake();f.receipt=SimpleNamespace(**{**vars(ok),field:value})
            reject(f.terminal_wait);assert f.waits==[True] and not f.reap_attempted
        for bad in (statusrow(b"Z (zombie)",owner=0),statusrow(b"Z (zombie)",ppid=9)):
            f=Fake();f.receipt=ok;f.bad_status=bad
            reject(f.terminal_wait);assert f.waits==[True] and not f.reap_attempted
        f=Fake();f.receipt=ok;f.bad_stat=statrow(b"Z",clock=1000)
        reject(f.terminal_wait);assert f.waits==[True] and not f.reap_attempted
        f=Fake();f.receipt=ok
        def unknown(deadline):raise Hold()
        f.cohort.observe=unknown
        reject(f.terminal_wait);assert f.waits==[True,True] and not f.reap_attempted
        f=Fake();f.receipt=ok;clock=[0.]
        def crossing(nowait=True):
            f.waits.append(nowait)
            if len(f.waits)==3:clock[0]=16.
            return ok
        f.wait_event=crossing
        with patch.object(time,"monotonic",side_effect=lambda:clock[0]):
            reject(f.terminal_wait)
        assert f.waits==[True,True,True] and not f.reap_attempted
    # Exact old generic scan vs terminal diagnostic scan: same read/OS call
    # trace, cap, skip and membership result. Pure synthetic, no real proc.
    class Scan:
        def __init__(self,names):self.names=names
        def __enter__(self):return iter(SimpleNamespace(name=n) for n in self.names)
        def __exit__(self,*args):return False
    def scan_model(names,records,fn,leader_after=None,pgid=pid,sid=pid,opening=None):
        trace=[];leader_count=0
        def record(n):
            nonlocal leader_count
            trace.append(("PROC",n))
            if n==pid:
                leader_count+=1
                value=records[n] if leader_count==1 or leader_after is None else leader_after
            else:value=records[n]
            if isinstance(value,Exception):raise value
            return value
        def getpgid(n):trace.append(("PGRP",n));return pgid
        def getsid(n):trace.append(("SID",n));return sid
        def scandir(path):
            assert path=="/proc";trace.append(("ENUM",))
            if opening is not None:raise opening
            return Scan(names)
        with contextlib.redirect_stdout(io.StringIO()) as output,patch.dict(globals(),{"proc_record":record}),patch.object(os,"getpgid",getpgid),patch.object(os,"getsid",getsid),patch.object(os,"scandir",scandir):
            try:result=fn(pid,start);error=None
            except Exception as exc:result=None;error=type(exc).__name__
        return result,error,trace,output.getvalue()
    leader=(b"Z",pid,pid,start)
    cases=(
        ({"42":leader, "43":(b"R",43,99,1000), "44":(b"Z",44,pid,1001), "45":(b"X",45,pid,1002)}, "ZERO"),
        ({"42":leader, "43":(b"S",43,pid,1000), "44":(b"Z",44,pid,1001)}, "ONE"),
        ({"42":leader, "43":(b"R",43,pid,1000), "44":(b"S",44,pid,1001)}, "MULTIPLE"),
        ({"42":leader, "43":FileNotFoundError("private sentinel"), "44":ProcessLookupError("private sentinel")}, "ZERO"))
    for records,kind in cases:
        table={int(k):v for k,v in records.items()}
        names=["nonnumeric"]+list(records)
        original=scan_model(names,table,live_session_members)
        diagnostic=scan_model(names,table,terminal_session_members)
        assert original[:3]==diagnostic[:3] and diagnostic[1] is None
        assert "TERMINAL_SCAN_LIVE_SESSION_COUNT="+kind in diagnostic[3] and "private sentinel" not in diagnostic[3]
        extended=scan_model(names,table,lambda p,c:cohort_scan(p,c,time.monotonic()+5)[0])
        assert extended[1:3]==diagnostic[1:3]
        assert [(n,r[1]) for n,r in extended[0].items() if r[0] not in TERMINAL_STATES]==diagnostic[0]
        assert all(r[2]==pid for r in extended[0].values())
        if any(isinstance(v,Exception) for v in records.values()):assert "TERMINAL_SCAN_VANISHED=SOME" in diagnostic[3]
    foreign=scan_model(["42","43","44"],{pid:leader,43:(b"S",43,99,1000),44:(b"Z",pid,pid,1001)},
                       lambda p,c:cohort_scan(p,c,time.monotonic()+5,{43})[0])
    assert set(foreign[0])=={43,44} and foreign[0][43][2]==99
    for failure,category in ((Hold("COMMAND_PROC_BOUND"),"BOUND_HOLD"),(Hold("COMMAND_PROC_SHAPE"),"SHAPE_HOLD"),
                             (PermissionError("private sentinel"),"IO_HOLD"),(RuntimeError("private sentinel"),"OTHER_HOLD")):
        records={pid:leader,43:failure}
        old=scan_model(["42","43"],records,live_session_members)
        new=scan_model(["42","43"],records,terminal_session_members)
        assert old[:3]==new[:3] and new[1] is not None and "PROC_RECORD="+category in new[3] and "private sentinel" not in new[3]
    for records,after,pgrp,session,expected_stage in (
        ({pid:Hold("COMMAND_PROC_SHAPE")},None,pid,pid,"LEADER_BEFORE_PROC"),
        ({pid:(b"Z",99,pid,start)},None,pid,pid,"LEADER_BEFORE_PGRP_SESSION"),
        ({pid:leader},None,99,pid,"LEADER_BEFORE_GETPGID"),
        ({pid:leader},None,pid,99,"LEADER_BEFORE_GETSID"),
        ({pid:(b"Z",pid,pid,1000)},None,pid,pid,"LEADER_BEFORE_START"),
        ({pid:leader},(b"Z",pid,pid,1000),pid,pid,"LEADER_AFTER_START")):
        old=scan_model(["42"],records,live_session_members,after,pgrp,session)
        new=scan_model(["42"],records,terminal_session_members,after,pgrp,session)
        assert old[:3]==new[:3] and new[1] is not None and expected_stage in new[3]
    old=scan_model([], {pid:leader},live_session_members,opening=PermissionError("private sentinel"))
    new=scan_model([], {pid:leader},terminal_session_members,opening=PermissionError("private sentinel"))
    assert old[:3]==new[:3] and new[1] is not None and "TERMINAL_SCAN_ENUM_OPEN" in new[3] and "private sentinel" not in new[3]
    names=[str(n) for n in range(100,8293)]
    records={int(n):(b"R",int(n),99,1000) for n in names};records[pid]=leader
    old=scan_model(names,records,live_session_members)
    new=scan_model(names,records,terminal_session_members)
    assert old[:3]==new[:3] and new[1] is not None and "TERMINAL_SCAN_ENUM_BOUND" in new[3] and "TERMINAL_SCAN_COMPLETE" not in new[3]
    extended=scan_model(names,records,lambda p,c:cohort_scan(p,c,time.monotonic()+5)[0])
    assert extended[1:3]==new[1:3]
    class Clock:
        def __init__(self):self.t=0
        def now(self):return self.t
        def sleep(self,n):self.t+=n
    c=Clock();rows=iter([[[SERIAL,"offline"]],[]]);calls=[]
    def gone():calls.append("ABSENT");return True
    post_reap_absence(lambda:next(rows),gone,10,c.now,c.sleep)
    assert c.t==.25 and calls==["ABSENT","ABSENT","ABSENT"]
    c=Clock();reject(lambda:post_reap_absence(lambda:[["foreign","device"]],lambda:True,10,c.now,c.sleep))
    c=Clock();reject(lambda:post_reap_absence(lambda:[],lambda:False,10,c.now,c.sleep))
    c=Clock();reject(lambda:post_reap_absence(lambda:[[SERIAL,"offline"]],lambda:True,.5,c.now,c.sleep))
    with patch.object(os,"stat",side_effect=PermissionError("private sentinel")):
        reject(lambda:proc_is_absent(pid))
    with patch.object(os,"stat",side_effect=FileNotFoundError()):
        assert proc_is_absent(pid)
    # Model exact existing graceful command, no retry or signal. No actual
    # process, ADB, filesystem cleanup or APK enters source self-test.
    class StopFake(Fake):
        def __init__(self):
            super().__init__();self.kill_sent=False
        def sample(self,deadline):return True
        def owner(self,deadline=None):self.events.append("OWNER")
        def live(self):self.events.append("LIVE")
        def terminal_wait(self):raise Hold() # stop exactly after modeled kill
    f=StopFake();calls=[]
    def kill_fake(args,timeout,stdout_cap,stderr_cap):
        calls.append((args,timeout,stdout_cap,stderr_cap))
        return subprocess.CompletedProcess(args,0,b"",b"")
    class StopCohort:
        def __init__(self,*args):pass
        def first(self,deadline):pass
        def second(self,deadline):pass
    with contextlib.redirect_stdout(io.StringIO()),patch.dict(globals(),{"bounded_run":kill_fake,"OwnedCohort":StopCohort}):
        reject(f.shutdown);reject(f.shutdown)
    assert calls==[(["adb","-s",SERIAL,"emu","kill"],10,8192,8192)] and f.kill_sent
    emit("SUPERVISOR_SOURCE_SELF_TEST")


def cohort_source_self_test():
    from types import SimpleNamespace
    from unittest.mock import patch
    import contextlib,io
    def reject(fn):
        try:fn()
        except (Hold,OSError):return
        raise AssertionError("unexpected cohort admission")
    pid,uid,leader,start=43,1001,42,999
    def status(parent=leader,state=b"S (sleeping)",owner=uid,pid_value=pid,trace=0):
        return (b"State:\t"+state+b"\nTgid:\t"+str(pid).encode()+b"\nPid:\t"+str(pid_value).encode()+
                b"\nPPid:\t"+str(parent).encode()+b"\nTracerPid:\t"+str(trace).encode()+
                b"\nUid:\t"+b"\t".join([str(owner).encode()]*4)+b"\n")
    def row(parent=leader,state=b"S",group=leader,session=leader,clock=start):
        f=[state,str(parent).encode(),str(group).encode(),str(session).encode()]+[b"1"]*15+[str(clock).encode()]
        return b"43 (private sentinel) "+b" ".join(f)+b"\n"
    assert cohort_row(row(),pid)==(b"S",leader,leader,leader,start)
    assert cohort_status(status(),pid,uid)==(b"S",leader)
    assert cohort_status(status(state=b"Z (zombie)"),pid,uid)==(b"Z",leader)
    for bad in (status(owner=0),status(pid_value=44),status(trace=1),status(parent=0),
                status()+b"UID: 1001 1001 1001 1001\n",status().replace(b"Uid:",b"Uid :"),status(state=b"T (stopped)")):
        reject(lambda:cohort_status(bad,pid,uid))
    for bad in (row(parent=0),row(state=b"T"),row(clock=0),b"private sentinel"):
        reject(lambda:cohort_row(bad,pid))
    assert cohort_fdinfo(b"Pid:\t43\nNSpid:\t43\n",pid,False)==pid
    assert cohort_fdinfo(b"Pid:\t-1\nNSpid:\t-1\n",pid,True)==-1
    for info in (b"Pid:\t44\nNSpid:\t44\n",b"Pid:\t43\nNSpid:\t43\t7\n",
                 b"Pid:\t43\nNSpid:\t0\n",b"Pid:\t43\nPid:\t43\nNSpid:\t43\n",
                 b"pid:\t43\nNSpid:\t43\n",b"Pid:\t-1\nNSpid:\t-1\n"):
        reject(lambda:cohort_fdinfo(info,pid,False))
    class Poll:
        def __init__(self,events):self.events=events
        def register(self,fd,mask):assert fd==123 and mask==select.POLLIN
        def poll(self,timeout):assert timeout==0;return self.events
    cp=CohortPin(pid,leader,uid);cp.pidfd=123
    for events,raw,expected in (([],b"Pid:\t43\nNSpid:\t43\n",(False,pid)),
          ([(123,select.POLLIN)],b"Pid:\t43\nNSpid:\t43\n",(True,pid)),
          ([(123,select.POLLIN|select.POLLHUP)],b"Pid:\t-1\nNSpid:\t-1\n",(True,-1)),
          ([(123,select.POLLERR)],b"Pid:\t43\nNSpid:\t43\n",None),
          ([(123,select.POLLIN|select.POLLNVAL)],b"Pid:\t43\nNSpid:\t43\n",None),
          ([(124,select.POLLIN)],b"Pid:\t43\nNSpid:\t43\n",None)):
        with patch.object(select,"poll",return_value=Poll(events)),patch.object(os,"get_inheritable",return_value=False),patch.object(os,"open",return_value=124),patch.object(os,"close"),patch.dict(globals(),{"cohort_read_fd":lambda *a:(raw,uid)}):
            if expected is None:reject(lambda:cp.readiness(time.monotonic()+1))
            else:assert cp.readiness(time.monotonic()+1)==expected
    assert cohort_lineage({},leader)=={}
    assert cohort_lineage({43:leader,44:43},leader)=={43:1,44:2}
    for parents in ({43:999},{43:44,44:43},{43:43},{n:leader for n in range(50,83)},
                    {n:n-1 for n in range(43,76)}):
        reject(lambda:cohort_lineage(parents,leader))
    class Pin(CohortPin):
        def __init__(self):
            super().__init__(pid,leader,uid);self.start=start;self.parent=leader
            self.ready=False;self.number=pid;self.current=1;self.row=(b"S",leader,leader,leader,start)
        def readiness(self,deadline):return self.ready,self.number
        def observed(self,deadline,terminal):return self.row
        def current_dir(self):return self.current
        def anchored(self,*args):raise FileNotFoundError()
    good=(b"S",leader,leader,start);dead=(b"Z",leader,leader,start)
    deadline=time.monotonic()+100
    p=Pin();assert p.precheck(good,deadline)==leader
    for bad in ((b"Z",leader,leader,start),(b"S",99,leader,start),(b"S",leader,99,start),(b"S",leader,leader,start+1)):
        reject(lambda:p.precheck(bad,deadline))
    p=Pin();p.row=(b"S",1,leader,leader,start)
    reject(lambda:p.postcheck(good,True,deadline,set()))
    assert not p.postcheck(good,True,deadline,{leader}) and p.reparent==1
    p.row=(b"S",2,leader,leader,start)
    reject(lambda:p.postcheck(good,True,deadline,{leader}))
    p=Pin();reject(lambda:p.postcheck(dead,True,deadline,{leader}))
    for unknown_state in (b"T",b"t",b"W",b"P",b"?",b""):
        p=Pin()
        with patch.object(p,"readiness",side_effect=AssertionError("later poll forbidden")),patch.object(p,"observed",side_effect=AssertionError("later read forbidden")):
            reject(lambda:p.postcheck((unknown_state,leader,leader,start),True,deadline,{leader}))
    reject(lambda:p.postcheck(None,False,deadline,{leader}))
    p.ready=True;p.row=(b"Z",1,leader,leader,start)
    assert p.postcheck(dead,True,deadline,{leader})
    reject(lambda:p.postcheck(good,True,deadline,{leader}))
    p.number=-1;p.current=None
    assert p.postcheck(None,False,deadline,{leader})
    p.current=2;reject(lambda:p.postcheck(None,False,deadline,{leader}))
    for drift in ((b"S",leader,99,start),(b"S",99,leader,start),(b"S",leader,leader,start+1)):
        p=Pin()
        with patch.object(p,"readiness",side_effect=AssertionError("later poll forbidden")):
            reject(lambda:p.postcheck(drift,True,deadline,{leader}))
    # Fake complete pre/post snapshots and exact admission/no late cure.
    class M:
        def __init__(self,p,l,u):self.pid=p;self.parent=l;self.closed=False;self.terminal=False
        def admit(self,row,d):self.row=row;self.start=row[3]
        def precheck(self,row,d):check(row==self.row);return self.parent
        def postcheck(self,row,seen,d,parents):
            check(row is not None and row[1:]==self.row[1:])
            self.terminal=row[0] in TERMINAL_STATES;return self.terminal
        def close(self):self.closed=True
    output=io.StringIO()
    with contextlib.redirect_stdout(output),patch.dict(globals(),{"CohortPin":M}):
        for rows in ({},{pid:good}):
            with patch.dict(globals(),{"cohort_scan":lambda *a:(rows,set(rows))}):
                c=OwnedCohort(leader,start,uid);c.first(deadline);c.second(deadline)
                assert c.observe(deadline)==(not rows)
                if rows:
                    with patch.dict(globals(),{"cohort_scan":lambda *a:({pid:dead},{pid})}):assert c.observe(deadline)
                c.close();assert all(x.closed for x in c.members.values())
        both={pid:good,44:good}
        c=OwnedCohort(leader,start,uid)
        with patch.dict(globals(),{"cohort_scan":lambda *a:(both,set(both))}),contextlib.redirect_stdout(io.StringIO()) as receipt:
            c.first(deadline);c.second(deadline);assert not c.observe(deadline)
        for label in ("ROW_SET","ROW_STATE","ROW_SESSION","ROW_START"):
            assert receipt.getvalue().count("COHORT_POST_"+label+"=YES")==1
        assert "COHORT_POST_LIVE_COUNT=MULTIPLE" in receipt.getvalue()
        c=OwnedCohort(leader,start,uid)
        with patch.dict(globals(),{"cohort_scan":lambda *a:({pid:good},{pid})}):c.first(deadline)
        with patch.dict(globals(),{"cohort_scan":lambda *a:({},{})}):reject(lambda:c.second(deadline))
        assert not c.admitted
        for bad in (dead,(b"S",99,leader,start),(b"S",leader,99,start)):
            c=OwnedCohort(leader,start,uid)
            with patch.dict(globals(),{"cohort_scan":lambda *a:({pid:bad},{pid})}):reject(lambda:c.first(deadline))
        c=OwnedCohort(leader,start,uid)
        with patch.dict(globals(),{"cohort_scan":lambda *a:({pid:good},{pid})}):c.first(deadline);c.second(deadline)
        with patch.dict(globals(),{"cohort_scan":lambda *a:({pid:good,44:dead},{pid,44})}),contextlib.redirect_stdout(io.StringIO()) as receipt,patch.object(c.members[pid],"postcheck",side_effect=AssertionError("later member observation forbidden")):
            reject(lambda:c.observe(deadline))
            assert "COHORT_POST_ROW_SET=NO" in receipt.getvalue() and "COHORT_POST_ROW_STATE" not in receipt.getvalue()
        for invalid,failure in (((b"T",leader,leader,start),"STATE"),((b"S",leader,99,start),"SESSION"),
                                ((b"S",99,leader,start),"SESSION"),((b"S",leader,leader,start+1),"START")):
            trace=[]
            class Row:
                def __getitem__(self,i):trace.append(i);return invalid[i]
            with patch.dict(globals(),{"cohort_scan":lambda *a:({pid:Row()},{pid})}),patch.object(c.members[pid],"postcheck",side_effect=AssertionError("later member observation forbidden")),contextlib.redirect_stdout(io.StringIO()) as receipt:
                reject(lambda:c.observe(deadline))
            diagnostic=trace[:];trace.clear()
            row=Row()
            assert not (row[0] in LIVE_STATES|TERMINAL_STATES and row[1]==row[2]==leader and row[3]==c.members[pid].start)
            assert diagnostic==trace
            raw=receipt.getvalue()
            assert "COHORT_POST_ROW_SET=YES" in raw and "COHORT_POST_ROW_"+failure+"=NO" in raw
            assert raw.rstrip().endswith("COHORT_POST_ROW_"+failure+"=NO") and "COHORT_POST_ROW_GATE" not in raw
            assert "COHORT_POST_MEMBER" not in raw
    reject(lambda:cohort_deadline(time.monotonic()-1))
    assert "private sentinel" not in output.getvalue()
    emit("COHORT_SOURCE_SELF_TEST")

def main():
    if sys.argv[1:]==["--self-test"]:
        self_test();supervisor_source_self_test();cohort_source_self_test();return
    check(len(sys.argv)==3 and os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("GITHUB_EVENT_NAME")=="push"
          and os.environ.get("GITHUB_RUN_ATTEMPT")=="1" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted"
          and os.environ.get("RUNNER_OS")=="Linux" and os.environ.get("RUNNER_ARCH")=="X64" and os.getuid()!=0
          and all(k not in os.environ for k in ("QA_READ_TOKEN","GITHUB_TOKEN","GH_TOKEN")))
    root=Path(sys.argv[1]);owned_root(root)
    sdk=Path(os.environ["ANDROID_SDK_ROOT"])
    check(sdk.is_absolute() and sdk.resolve(strict=True)==sdk and sdk.is_dir())
    supervisor=Supervisor(root,sdk,sys.argv[2])
    try:
        supervisor.spawn()
        supervisor.preflight()
        supervisor.shutdown()
        emit("NO_APP_ARTIFACT_OR_RELEASE")
    finally:
        supervisor.close()

if __name__=="__main__":
    try:main()
    except BaseException:
        # Every uncertain or failed supervisor result retains private root.
        # Never issue a second kill, wait or untrusted cleanup on error.
        try:emit("HOLD",PHASE)
        finally:sys.exit(3)
