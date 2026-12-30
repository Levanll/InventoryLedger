#!/usr/bin/env python3
"""Owned disposable no-app Inventory root acknowledgment/state diagnostic only."""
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
    p=sel=stdout=stderr=stdin=None
    stdin_attempted=False
    stdin_failed=False
    start=None
    reaped=False
    pending=None
    try:
        # Acquire each actually returned resource within the finalizer scope.
        # A failed constructor/selector/handle acquisition has no proven
        # leader ownership or clean drain; never guess a process or wait.
        try:
            p=subprocess.Popen(argv,stdin=subprocess.PIPE if input_bytes is not None else subprocess.DEVNULL,stdout=subprocess.PIPE,
                               stderr=subprocess.PIPE,start_new_session=True)
            acquired={}
            acquisition_failed=False
            for name in ("stdout","stderr","stdin"):
                try:acquired[name]=getattr(p,name)
                except BaseException:
                    acquired[name]=None;acquisition_failed=True
            stdout=acquired["stdout"];stderr=acquired["stderr"];stdin=acquired["stdin"]
            need(not acquisition_failed and stdout is not None and stderr is not None
                 and stdout is not stderr and (stdin is not None)==(input_bytes is not None)
                 and stdin is not stdout and stdin is not stderr,"COMMAND_PIPE_ACQUISITION_UNCONFIRMED")
            sel=selectors.DefaultSelector()
            need(sel is not None,"COMMAND_SELECTOR_ACQUISITION_UNCONFIRMED")
            streams={stdout:bytearray(),stderr:bytearray()}
            limits={stdout:cap,stderr:errcap}
            deadline=time.monotonic()+timeout
        except CleanupHold:raise
        except BaseException:
            raise CleanupHold("COMMAND_ACQUISITION_UNCONFIRMED") from None
        # Never call poll() before residual-group proof: it reaps the leader and
        # makes a subsequent process-group signal vulnerable to PID/group reuse.
        try: start=leader_witness(p.pid)
        except CleanupHold:raise
        except BaseException:
            raise CleanupHold("COMMAND_LEADER_UNCONFIRMED") from None
        registrations_complete=False
        try:
            for stream in streams: sel.register(stream,selectors.EVENT_READ)
            registrations_complete=True
            if input_bytes is not None:
                stdin.write(input_bytes)
                stdin_attempted=True
                try:stdin.close()
                except BaseException:
                    stdin_failed=True;raise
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
        except BaseException as initial:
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
            except BaseException as cleanup:
                # An interrupted/failed owned cleanup is uncertain even when
                # the interruption is not an ordinary subprocess exception.
                # Preserve the original sticky object if one was pending;
                # otherwise preserve a newly raised sticky cleanup object.
                if isinstance(initial,CleanupHold):raise initial from None
                if isinstance(cleanup,CleanupHold):raise
                raise CleanupHold("COMMAND_RESIDUAL_CLEANUP_UNCONFIRMED") from None
            raise
        return subprocess.CompletedProcess(argv,rc,bytes(streams[stdout]),bytes(streams[stderr]))
    except BaseException as exc:
        # Record this invocation's escaping exception, not sys.exc_info()
        # inherited from a caller's unrelated active exception handler.
        if p is not None and not reaped and not isinstance(exc,CleanupHold):
            pending=CleanupHold("COMMAND_UNREAPED_EXIT_UNCONFIRMED")
            raise pending from None
        pending=exc
        raise
    finally:
        # Exact once-only independent close attempt for every acquired handle.
        # A failed close never skips later acquired handles or replaces an
        # already pending sticky cleanup exception with ordinary uncertainty.
        uncertain=stdin_failed
        attempted=[stdin] if stdin_attempted else []
        for resource in (sel,stdout,stderr,stdin):
            if resource is None or any(resource is prior for prior in attempted):continue
            attempted.append(resource)
            try:resource.close()
            except BaseException:uncertain=True
        if uncertain and not isinstance(pending,CleanupHold):
            raise CleanupHold("COMMAND_RESOURCE_CLEANUP_UNCONFIRMED") from None


def run(args, timeout=30):
    out=bounded_run(args,timeout)
    check(out.returncode==0 and not out.stderr.strip())
    return out.stdout.decode("utf-8", errors="strict")



class OfflineMalformed(Exception):
    """Uncertain readback is terminal, not a retryable convergence state."""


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

def exact_offline_state(air,mobile,wifi,network):
    kinds=(binary(air),binary(mobile),wifi_kind(wifi),default_kind(network))
    if not (kinds[0] in ("ZERO","ONE") and kinds[1] in ("ZERO","ONE") and
            kinds[2] in ("UNIQUE_EXPECTED","UNIQUE_ON") and
            kinds[3] in ("UNIQUE_EXPECTED","UNIQUE_ACTIVE")):
        raise OfflineMalformed()
    return kinds==("ONE","ZERO","UNIQUE_EXPECTED","UNIQUE_EXPECTED")


def emit(kind,value="PASS"):
    print("QA_INVENTORY_NO_APP_ROOT_"+kind+"="+value,flush=True)

def sticky_emit(kind,value):
    # Best-effort fixed diagnostic only while exact CleanupHold is pending.
    # No logging exception (including broken stdout) may replace that state.
    try:emit(kind,value)
    except BaseException:pass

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
    raw=scalar(s,("0","2000"))
    return {"0":"ROOT","2000":"SHELL"}.get(raw,"OTHER")

def diagnostic_root_kind(rc,out,err):
    # Separate no-app read-only state observation admission: an empty host
    # envelope is a missing acknowledgement, NEVER a strict signed receipt.
    if type(rc) is not int or rc!=0 or type(out) is not bytes or type(err) is not bytes or err!=b"":return None
    return {b"":"EMPTY",RESTART+b"\n":"TEXT_LF",RESTART+b"\r\n":"TEXT_CRLF"}.get(out)

def canonical_lines(text):
    check(type(text) is str and not any((ord(c)<32 and c not in "\t\n\r") or 127<=ord(c)<=159 or c in "\u2028\u2029" for c in text))
    if "\r" in text:
        residual=text.replace("\r\n","")
        check("\r" not in residual and "\n" not in residual)
        lines=text.split("\r\n")
    else:lines=text.split("\n")
    if lines and lines[-1]=="":lines.pop()
    return lines

def parse_rows(text):
    lines=canonical_lines(text)
    check(lines and lines[0]=="List of devices attached")
    rows=[]
    for line in lines[1:]:
        if line=="":continue
        check(re.fullmatch(r"[A-Za-z0-9._:-]+[ \t]+[A-Za-z]+",line) is not None)
        rows.append(line.split())
    return rows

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

    def root_owned(self):
        # Same host exact scratch/parent pins, fresh before each PID bracket.
        import stat
        root=self.work;parent=root.parent
        check(root.is_absolute() and root.resolve(strict=True)==root and not root.is_symlink()
              and root.is_dir() and parent.resolve(strict=True)==parent and not parent.is_symlink()
              and str(parent)==os.environ.get("RUNNER_TEMP"))
        a=root.lstat();b=parent.lstat()
        def pin(s):return f"{s.st_dev}:{s.st_ino}:{s.st_uid}:{stat.S_IMODE(s.st_mode):o}"
        check(stat.S_ISDIR(a.st_mode) and a.st_uid==os.getuid() and stat.S_IMODE(a.st_mode)==0o700
              and stat.S_ISDIR(b.st_mode) and pin(a)==os.environ.get("QA_ROOT_PIN")
              and pin(b)==os.environ.get("QA_ROOT_PARENT_PIN"))

    def host_pid_owned(self):
        self.root_owned()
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

    def preapp_command(self,label,argv,deadline=None,timeout=15,cap=65536):
        # Exact no-app provider command bounds; fixed labels only.
        print("QA_INVENTORY_NO_APP_ROOT_PREFLIGHT_STAGE="+label,flush=True)
        if deadline is not None:
            timeout=min(timeout,deadline-time.monotonic())
            if timeout<=0:raise OfflineMalformed()
        try:
            result=bounded_run(argv,timeout,cap,min(cap,65536))
        except CleanupHold:
            sticky_emit("PREFLIGHT_COMMAND","HOLD_CLEANUP_UNCONFIRMED")
            raise
        except Hold as exc:
            reason={"COMMAND_WATCHDOG":"TIMEOUT","COMMAND_BYTE_BOUND":"OUTPUT_CAP",
                    "COMMAND_RESIDUAL_SESSION":"RESIDUAL_SESSION"}.get(str(exc),"HOLD_OTHER")
            print("QA_INVENTORY_NO_APP_ROOT_PREFLIGHT_COMMAND="+reason,flush=True)
            raise OfflineMalformed() from None
        if result.returncode!=0 or result.stderr:
            print("QA_INVENTORY_NO_APP_ROOT_PREFLIGHT_COMMAND="+("NONZERO" if result.returncode!=0 else "STDERR_PRESENT"),flush=True)
            raise OfflineMalformed()
        if deadline is not None and time.monotonic()>=deadline:
            print("QA_INVENTORY_NO_APP_ROOT_PREFLIGHT_COMMAND=DEADLINE",flush=True)
            raise OfflineMalformed()
        try:
            text=result.stdout.decode("utf-8",errors="strict")
        except UnicodeDecodeError:
            print("QA_INVENTORY_NO_APP_ROOT_PREFLIGHT_COMMAND=INVALID_UTF8",flush=True)
            raise OfflineMalformed() from None
        print("QA_INVENTORY_NO_APP_ROOT_PREFLIGHT_COMMAND=ZERO_EMPTY_STDERR",flush=True)
        return text

    def preapp_shell(self,label,*args,deadline=None,cap=65536):
        return self.preapp_command(label,["adb","-s",self.serial,"shell",*args],deadline,cap=cap)

    def strict_rows(self,label,deadline=None):
        text=self.preapp_command(label,["adb","devices"],deadline,10,4096)
        return parse_rows(text)

    def preapp_owner(self,deadline=None,uid="2000"):
        check(uid in ("2000","0"))
        self.host_pid_owned()
        check(self.strict_rows("SERIAL_PRE",deadline)==[[self.serial,"device"]])
        avd=os.environ.get("QA_OWNED_AVD","")
        check(avd=="inventory-original-"+re.sub("[^A-Za-z0-9]","",self.work.name))
        text=self.preapp_command("AVD",["adb","-s",self.serial,"emu","avd","name"],deadline,10,4096)
        check(canonical_lines(text)==[avd,"OK"])
        check(self.strict_rows("SERIAL_POST",deadline)==[[self.serial,"device"]])
        self.host_pid_owned()
        observed=uid_category(self.preapp_shell("SHELL_UID","id","-u",deadline=deadline,cap=64))
        emit("UID_WITNESS",observed)
        check(observed==("SHELL" if uid=="2000" else "ROOT"))
        check(scalar(self.preapp_shell("CURRENT_USER","am","get-current-user",deadline=deadline,cap=64),("0",))=="0")
        emit("CURRENT_USER","ZERO")
        # Re-admit same host/serial/AVD after exact UID/user reads, not just
        # the owner sample from before them. No connection reset or effect.
        self.host_pid_owned()
        check(self.strict_rows("SERIAL_UID_POST_PRE",deadline)==[[self.serial,"device"]])
        text=self.preapp_command("AVD_UID_POST",["adb","-s",self.serial,"emu","avd","name"],deadline,10,4096)
        check(canonical_lines(text)==[avd,"OK"])
        check(self.strict_rows("SERIAL_UID_POST_FINAL",deadline)==[[self.serial,"device"]])
        self.host_pid_owned()
        if deadline is not None:check(time.monotonic()<deadline)
        emit("OWNER")

    def offline_sample(self,deadline,uid):
        self.preapp_owner(deadline,uid)
        air=self.preapp_shell("AIRPLANE_READ","settings","get","global","airplane_mode_on",deadline=deadline,cap=64)
        mobile=self.preapp_shell("MOBILE_READ","settings","get","global","mobile_data",deadline=deadline,cap=64)
        wifi=self.preapp_shell("WIFI_READ","cmd","wifi","status",deadline=deadline,cap=4096)
        network=self.preapp_shell("DEFAULT_NETWORK_READ","dumpsys","connectivity",deadline=deadline,cap=2*1024*1024)
        self.preapp_owner(deadline,uid)
        kinds=(binary(air),binary(mobile),wifi_kind(wifi),default_kind(network))
        for label,value in zip(("AIRPLANE","MOBILE_DATA","WIFI","DEFAULT_NETWORK"),kinds):
            emit("READBACK_"+label,value)
        return exact_offline_state(air,mobile,wifi,network)

    def configure_offline(self):
        self.preapp_owner()
        for label,args in (
            ("CONFIG_AIRPLANE",("cmd","connectivity","airplane-mode","enable")),
            ("CONFIG_WIFI",("svc","wifi","disable")),
            ("CONFIG_DATA",("svc","data","disable")),
            ("CONFIG_GLOBAL_MOBILE_DATA",("settings","put","global","mobile_data","0"))):
            self.preapp_owner()
            self.preapp_shell(label,*args)
            emit(label)
        # Same current shared45s, strict malformed stop, two stable samples.
        deadline=time.monotonic()+45
        prior=None
        while True:
            check(time.monotonic()<deadline)
            stable=self.offline_sample(deadline,"2000")
            observed=time.monotonic();check(observed<deadline)
            if stable:
                if prior is not None and observed-prior>=.5:
                    emit("OFFLINE_STABLE","TWO");return
                prior=observed
            else:prior=None
            check(time.monotonic()+.5<deadline)
            time.sleep(.5)

    def exact_prop(self,key,value,deadline=None):
        check(key in ("ro.build.version.sdk","ro.product.model","ro.hardware","ro.build.fingerprint",
                      "ro.build.type","ro.debuggable","ro.secure"))
        check(scalar(self.preapp_shell("PRODUCT_PROPERTY","getprop",key,deadline=deadline,cap=4096),(value,))==value)

    def absence(self,label,deadline,uid):
        for suffix in ("",".test",".debug",".debug.test",".next",".next.test",".next.debug",".next.debug.test"):
            check(self.offline_sample(deadline,uid))
            timeout=min(15,deadline-time.monotonic());check(timeout>0)
            result=bounded_run(["adb","-s",self.serial,"shell","pm","list","packages","-u","--user","0",self.pkg+suffix],
                               timeout=timeout,stdout_cap=65536,stderr_cap=65536)
            check(result.returncode==0 and result.stdout==b"" and result.stderr==b"")
            emit("ABSENCE_OUTCOME","EMPTY")
            check(self.offline_sample(deadline,uid))
        emit(label+"_ABSENCE","8/8")

    def full_witness(self,label,uid):
        stage(label)
        deadline=time.monotonic()+45
        self.preapp_owner(deadline,uid)
        self.exact_prop("ro.build.fingerprint",FP,deadline)
        self.exact_prop("ro.build.version.sdk","34",deadline)
        check(self.offline_sample(deadline,uid))
        self.absence(label,deadline,uid)
        check(self.offline_sample(deadline,uid))
        self.preapp_owner(deadline,uid)
        check(time.monotonic()<deadline)
        emit(label,"USER0_SHELL_OFFLINE_ABSENT" if uid=="2000" else "USER0_ROOT_OFFLINE_ABSENT")

    def preflight(self):
        stage("SERIAL_API")
        check(self.serial==SERIAL)
        self.preapp_owner()
        self.exact_prop("ro.build.version.sdk","34")
        stage("MODEL_HARDWARE")
        self.exact_prop("ro.product.model","sdk_gphone64_x86_64")
        self.exact_prop("ro.hardware","ranchu")
        stage("FINGERPRINT")
        self.exact_prop("ro.build.fingerprint",FP)
        stage("USERDEBUG")
        self.exact_prop("ro.build.type","userdebug")
        self.exact_prop("ro.debuggable","1")
        self.exact_prop("ro.secure","1")
        stage("GEOMETRY")
        sizes=re.findall(r"(?:Physical|Override) size: (\d+)x(\d+)",self.preapp_shell("GEOMETRY_SIZE","wm","size",cap=4096))
        check(sizes and tuple(map(int,sizes[-1]))==(1080,1920))
        den=re.findall(r"(?:Physical|Override) density: (\d+)",self.preapp_shell("GEOMETRY_DENSITY","wm","density",cap=4096))
        check(den and int(den[-1])==360)
        stage("FONT")
        check(scalar(self.preapp_shell("FONT_SIZE","settings","get","system","font_scale",cap=64),("1.0",))=="1.0")
        stage("INITIAL_OFFLINE")
        self.configure_offline()
        emit("PREFLIGHT")

    def root_once(self):
        self.full_witness("PRE_FIRST","2000")
        self.full_witness("PRE_SECOND","2000")
        stage("PRE_ROOT_OWNER")
        deadline=time.monotonic()+15
        check(self.offline_sample(deadline,"2000"))
        self.preapp_owner(deadline,"2000")
        stage("ROOT_REQUEST")
        try:
            result=bounded_run(["adb","-s",self.serial,"root"],timeout=20,stdout_cap=4096,stderr_cap=4096)
        except CleanupHold:
            sticky_emit("COMMAND","HOLD_CLEANUP_UNCONFIRMED");raise
        except Hold as e:
            emit("COMMAND",{"COMMAND_WATCHDOG":"TIMEOUT","COMMAND_BYTE_BOUND":"OUTPUT_CAP","COMMAND_RESIDUAL_SESSION":"RESIDUAL_SESSION"}.get(str(e),"HOLD_OTHER"))
            raise
        except Exception:
            emit("COMMAND","HOLD_IO");raise Hold() from None
        emit("COMMAND","RETURNED")
        emit("RC","ZERO" if result.returncode==0 else "NONZERO")
        emit("STDERR","EMPTY" if result.stderr==b"" else "PRESENT")
        emit("ENVELOPE",envelope(result.stdout))
        category=diagnostic_root_kind(result.returncode,result.stdout,result.stderr)
        emit("READ_ONLY_OBSERVATION_ADMISSION","PASS" if category is not None else "HOLD")
        check(category is not None)
        emit("ACKNOWLEDGMENT","MISSING" if category=="EMPTY" else ("DOCUMENTED_LF" if category=="TEXT_LF" else "DOCUMENTED_CRLF"))
        # No new root/unroot or reset: one fixed bounded wait, then only
        # independent owned readback. Empty is never accepted as a receipt.
        stage("WAIT_READ_ONLY")
        self.host_pid_owned()
        rows=self.strict_rows("WAIT_PRE_ROWS")
        check(rows in ([],[[self.serial,"offline"]],[[self.serial,"device"]]))
        self.host_pid_owned()
        reply=bounded_run(["adb","-s",self.serial,"wait-for-device"],timeout=15,stdout_cap=4096,stderr_cap=4096)
        check(reply.returncode==0 and reply.stdout==b"" and reply.stderr==b"")
        self.host_pid_owned()
        emit("WAIT")
        self.full_witness("POST_FIRST","0")
        self.full_witness("POST_SECOND","0")
        self.preapp_owner(uid="0")
        emit("EMPTY_ACK_STATE_TRANSITION_OBSERVED" if category=="EMPTY" else "TEXT_ACK_STATE_TRANSITION_OBSERVED")
        emit("TERMINAL","DIAGNOSTIC_ONLY")
        emit("QUALIFICATION")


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
    from unittest.mock import patch
    from types import SimpleNamespace
    import contextlib,io
    check(diagnostic_root_kind(0,b"",b"")=="EMPTY")
    check(diagnostic_root_kind(0,RESTART+b"\n",b"")=="TEXT_LF")
    check(diagnostic_root_kind(0,RESTART+b"\r\n",b"")=="TEXT_CRLF")
    for bad in (b"\n",b"\r",RESTART,ALREADY+b"\n",REFUSAL+b"\n",RESTART+b"\nextra",b"private-synthetic-unknown"):
        check(diagnostic_root_kind(0,bad,b"") is None)
    check(diagnostic_root_kind(1,b"",b"") is None and diagnostic_root_kind(0,b"",b" ") is None
          and diagnostic_root_kind(0,bytearray(),b"") is None)
    for text in ("List of devices attached\n\n","List of devices attached\r\n"):
        check(parse_rows(text)==[])
    check(parse_rows("List of devices attached\nemulator-5562\tdevice\n\n")==[[SERIAL,"device"]])
    check(parse_rows("List of devices attached\r\nemulator-5562 offline\r\n")==[[SERIAL,"offline"]])
    for bad in ("List of devices attached\n\x00","List of devices attached\r\nemulator-5562\tdevice\n",
                "List of devices attached\n  \n","List of devices attached\nemulator-5562\tdevice\tbad\n"):
        reject(lambda:parse_rows(bad))
    good=("1\n","0\n","Wifi is disabled\n","Active default network: none\n")
    check(exact_offline_state(*good))
    check(exact_offline_state(*(x.replace("\n","\r\n") for x in good)))
    check(not exact_offline_state("0\n",*good[1:]))
    for bad in ("wifi is enabled\n","WiFi\tis enabled\n","Wifi\n\n is enabled\n","Wifi is enabled\r","Wifi is enabled\x00\n"):
        try:exact_offline_state(good[0],good[1],good[2]+bad,good[3])
        except OfflineMalformed:pass
        else:raise AssertionError("malformed offline witness admitted")

    # Actual current bounded raw preapp command and strict four-read sample.
    def command_test(rc,stdout,stderr,sticky=False):
        dev=Device(Path("/fixture"));trace=[]
        def command(argv,timeout,stdout_cap,stderr_cap):
            trace.append((argv,timeout,stdout_cap,stderr_cap))
            if sticky:raise CleanupHold("private-synthetic-cleanup")
            return subprocess.CompletedProcess(argv,rc,stdout,stderr)
        with patch.dict(globals(),{"bounded_run":command}),contextlib.redirect_stdout(io.StringIO()) as receipt:
            try:value=dev.preapp_command("TEST",["synthetic-argv"],timeout=10,cap=64)
            except CleanupHold:state="CLEANUP"
            except OfflineMalformed:state="HOLD"
            else:state="PASS"
        check(trace==[(["synthetic-argv"],10,64,64)] and "private-synthetic" not in receipt.getvalue())
        return state,receipt.getvalue()
    for rc,out,err,sticky,state,label in (
            (0,b"1\n",b"",False,"PASS","ZERO_EMPTY_STDERR"),
            (1,b"",b"",False,"HOLD","NONZERO"),
            (0,b"",b" ",False,"HOLD","STDERR_PRESENT"),
            (0,b"private-synthetic-\xff",b"",False,"HOLD","INVALID_UTF8"),
            (0,b"",b"",True,"CLEANUP","HOLD_CLEANUP_UNCONFIRMED")):
        actual,text=command_test(rc,out,err,sticky);check(actual==state and label in text)

    for uid in ("2000","0"):
        for mode in ("stable","unsettled","malformed","sticky"):
            dev=Device(Path("/fixture"));trace=[]
            dev.preapp_owner=lambda deadline=None,uid="2000":trace.append(("owner",uid))
            replies={"AIRPLANE_READ":"1\n","MOBILE_READ":"0\n","WIFI_READ":"Wifi is disabled\n",
                     "DEFAULT_NETWORK_READ":"Active default network: none\n"}
            if mode=="unsettled":replies["AIRPLANE_READ"]="0\n"
            if mode=="malformed":replies["WIFI_READ"]+="wifi is enabled\n"
            def read(label,*args,deadline=None,cap=65536):
                trace.append((label,args,cap))
                if mode=="sticky" and label=="MOBILE_READ":raise CleanupHold()
                return replies[label]
            dev.preapp_shell=read
            with contextlib.redirect_stdout(io.StringIO()):
                try:result=dev.offline_sample(time.monotonic()+30,uid)
                except CleanupHold:state="CLEANUP"
                except OfflineMalformed:state="HOLD"
                else:state="STABLE" if result else "UNSETTLED"
            wanted=[("owner",uid),("AIRPLANE_READ",("settings","get","global","airplane_mode_on"),64),
                    ("MOBILE_READ",("settings","get","global","mobile_data"),64),("WIFI_READ",("cmd","wifi","status"),4096),
                    ("DEFAULT_NETWORK_READ",("dumpsys","connectivity"),2*1024*1024),("owner",uid)]
            check(trace==(wanted[:3] if mode=="sticky" else wanted))
            check(state=={"stable":"STABLE","unsettled":"UNSETTLED","malformed":"HOLD","sticky":"CLEANUP"}[mode])

    # New local root pin check uses only exact prior shell-provided inode pins.
    class Pin:
        def __init__(self,name,parent=None,ino=2,link=False):
            self.name=name;self.parent=parent;self.ino=ino;self.link=link
        def __str__(self):return "/fixture/"+self.name
        def is_absolute(self):return True
        def resolve(self,strict=True):return self
        def is_symlink(self):return self.link
        def is_dir(self):return True
        def lstat(self):return SimpleNamespace(st_dev=1,st_ino=self.ino,st_uid=os.getuid(),st_mode=0o40700)
    parent=Pin("parent",ino=1);root=Pin("root",parent)
    pins={"RUNNER_TEMP":str(parent),"QA_ROOT_PIN":f"1:2:{os.getuid()}:700","QA_ROOT_PARENT_PIN":f"1:1:{os.getuid()}:700"}
    pin_dev=Device(root)
    with patch.dict(os.environ,pins):
        pin_dev.root_owned()
        root.ino=3;reject(pin_dev.root_owned);root.ino=2
        root.link=True;reject(pin_dev.root_owned);root.link=False
        parent.ino=3;reject(pin_dev.root_owned);parent.ino=1

    # Actual source four configuration effects, same initial UID owner and
    # stable two exact samples. No root/guest/device command invoked.
    def config_test(fail=None):
        dev=Device(Path("/fixture"));trace=[];t=[0.0]
        def owner(deadline=None,uid="2000"):trace.append(("owner",uid))
        def shell(label,*args,deadline=None,cap=65536):
            trace.append((label,args))
            if fail==label:raise Hold()
            return ""
        def sample(deadline,uid):
            trace.append(("sample",uid))
            if fail=="sample":raise OfflineMalformed()
            return True
        def sleep(seconds):trace.append(("sleep",seconds));t[0]+=seconds
        dev.preapp_owner=owner;dev.preapp_shell=shell;dev.offline_sample=sample
        with patch.object(time,"monotonic",side_effect=lambda:t[0]),patch.object(time,"sleep",side_effect=sleep),contextlib.redirect_stdout(io.StringIO()):
            try:dev.configure_offline()
            except (Hold,OfflineMalformed):status="HOLD"
            else:status="PASS"
        return trace,status
    trace,status=config_test()
    expected=[("owner","2000"),("owner","2000"),("CONFIG_AIRPLANE",("cmd","connectivity","airplane-mode","enable")),
              ("owner","2000"),("CONFIG_WIFI",("svc","wifi","disable")),("owner","2000"),("CONFIG_DATA",("svc","data","disable")),
              ("owner","2000"),("CONFIG_GLOBAL_MOBILE_DATA",("settings","put","global","mobile_data","0")),
              ("sample","2000"),("sleep",.5),("sample","2000")]
    check(trace==expected and status=="PASS")
    for label in ("CONFIG_AIRPLANE","CONFIG_WIFI","CONFIG_DATA","CONFIG_GLOBAL_MOBILE_DATA","sample"):
        trace,status=config_test(label);i=next(i for i,v in enumerate(expected) if v[0]==label)
        check(trace==expected[:i+1] and status=="HOLD")

    # Actual full witness and eight fixed absence requests use exact read-only
    # methods; a failed row must stop before the next suffix.
    for uid in ("2000","0"):
        for fail_index in (None,1,4,8):
            dev=Device(Path("/fixture"));trace=[];seen=[0]
            dev.preapp_owner=lambda deadline=None,uid="2000":trace.append(("owner",uid))
            dev.exact_prop=lambda key,val,deadline=None:trace.append(("prop",key,val))
            dev.offline_sample=lambda deadline,uid:trace.append(("offline",uid)) or True
            def fake_absence(argv,timeout,stdout_cap,stderr_cap):
                seen[0]+=1;trace.append(("absence",tuple(argv)))
                check(argv[:7]==["adb","-s",SERIAL,"shell","pm","list","packages"]
                      and argv[7:10]==["-u","--user","0"] and 0<timeout<=15 and stdout_cap==stderr_cap==65536)
                return subprocess.CompletedProcess(argv,0,b"private-synthetic" if seen[0]==fail_index else b"",b"")
            with patch.dict(globals(),{"bounded_run":fake_absence}),contextlib.redirect_stdout(io.StringIO()) as receipt:
                if fail_index is None:dev.full_witness("WITNESS",uid)
                else:reject(lambda:dev.full_witness("WITNESS",uid))
            suffixes=("",".test",".debug",".debug.test",".next",".next.test",".next.debug",".next.debug.test")
            check([x[1][-1] for x in trace if x[0]=="absence"]==[PKG+s for s in suffixes[:fail_index]])
            check(seen[0]==(8 if fail_index is None else fail_index))
            if fail_index is not None:check(trace[-1][0]=="absence" and "WITNESS=USER0_" not in receipt.getvalue())
            else:check("WITNESS_ABSENCE=8/8" in receipt.getvalue() and "WITNESS=USER0_" in receipt.getvalue())
            check("private-synthetic" not in receipt.getvalue())

    # Actual source one-root state-gate trace; root reply shape does not
    # substitute for the independently mocked post-owner/UID witnesses.
    def transition(rc,out,err,fail=None,sticky=False):
        dev=Device(Path("/fixture"));trace=[]
        def event(label,*args):
            trace.append((label,*args))
            if fail==label:raise CleanupHold() if sticky else Hold()
        dev.full_witness=lambda label,uid:event(label,uid)
        dev.offline_sample=lambda deadline,uid:event("pre_offline",uid) or True
        def owner(deadline=None,uid="2000"):event("owner_"+uid)
        dev.preapp_owner=owner
        dev.host_pid_owned=lambda:event("host_pid")
        def rows(label,deadline=None):
            event("rows")
            return [["foreign-serial","device"]] if fail=="foreign_rows" else [[SERIAL,"device"]]
        dev.strict_rows=rows
        def fake(argv,timeout,stdout_cap,stderr_cap):
            if argv==["adb","-s",SERIAL,"root"]:
                event("root",timeout,stdout_cap,stderr_cap)
                check((timeout,stdout_cap,stderr_cap)==(20,4096,4096))
                return subprocess.CompletedProcess(argv,rc,out,err)
            check(argv==["adb","-s",SERIAL,"wait-for-device"])
            event("wait",timeout,stdout_cap,stderr_cap)
            check((timeout,stdout_cap,stderr_cap)==(15,4096,4096))
            return subprocess.CompletedProcess(argv,1 if fail=="wait_rc" else 0,b"private-synthetic" if fail=="wait_output" else b"",b" " if fail=="wait_stderr" else b"")
        with patch.dict(globals(),{"bounded_run":fake}),contextlib.redirect_stdout(io.StringIO()) as receipt:
            try:dev.root_once()
            except CleanupHold:status="CLEANUP"
            except Hold:status="HOLD"
            else:status="PASS"
        text=receipt.getvalue()
        check("private-synthetic" not in text)
        return trace,status,text
    prior=[("PRE_FIRST","2000"),("PRE_SECOND","2000"),("pre_offline","2000"),("owner_2000",),("root",20,4096,4096)]
    exact=prior+[("host_pid",),("rows",),("host_pid",),("wait",15,4096,4096),("host_pid",),
                 ("POST_FIRST","0"),("POST_SECOND","0"),("owner_0",)]
    for out,marker in ((b"","EMPTY_ACK_STATE_TRANSITION_OBSERVED"),(RESTART+b"\n","TEXT_ACK_STATE_TRANSITION_OBSERVED"),
                       (RESTART+b"\r\n","TEXT_ACK_STATE_TRANSITION_OBSERVED")):
        trace,status,text=transition(0,out,b"")
        check(trace==exact and status=="PASS" and marker+"=PASS" in text and "TERMINAL=DIAGNOSTIC_ONLY" in text)
        if out==b"":check("ACKNOWLEDGMENT=MISSING" in text and "TEXT_ACK_STATE_TRANSITION_OBSERVED" not in text)
        else:check("EMPTY_ACK_STATE_TRANSITION_OBSERVED" not in text)
    for rc,out,err in ((1,b"",b""),(0,b"",b" "),(0,b"\n",b""),(0,RESTART,b""),
                       (0,ALREADY+b"\n",b""),(0,REFUSAL+b"\n",b""),(0,b"private-synthetic-unknown",b"")):
        trace,status,text=transition(rc,out,err)
        check(trace==prior and status=="HOLD" and "TERMINAL=DIAGNOSTIC_ONLY" not in text)
    for failure in ("PRE_FIRST","PRE_SECOND","pre_offline","owner_2000","root","host_pid","rows","wait",
                    "POST_FIRST","POST_SECOND","owner_0"):
        for sticky in (False,True):
            trace,status,text=transition(0,b"",b"",failure,sticky)
            i=next(i for i,x in enumerate(exact) if x[0]==failure)
            check(trace==exact[:i+1] and status==("CLEANUP" if sticky else "HOLD")
                  and "TRANSITION_OBSERVED=PASS" not in text and "TERMINAL=DIAGNOSTIC_ONLY" not in text)
    for failure,last in (("foreign_rows","rows"),("wait_rc","wait"),("wait_output","wait"),("wait_stderr","wait")):
        trace,status,text=transition(0,b"",b"",failure)
        check(status=="HOLD" and trace[-1][0]==last and "POST_FIRST" not in text and "TRANSITION_OBSERVED=PASS" not in text)

    # Actual owner UID parser refuses contradictory/unknown raw states even
    # if the reply category was empty; exact same user0/owner witness needed.
    for uid in ("2000","0"):
        for observed in ("2000\n","0\r\n","0\n0\n"," 0\n"):
            dev=Device(Path("/fixture"));trace=[]
            dev.host_pid_owned=lambda:trace.append("pid")
            dev.strict_rows=lambda label,deadline=None:trace.append(label) or [[SERIAL,"device"]]
            dev.preapp_command=lambda label,argv,deadline=None,timeout=15,cap=65536:trace.append(label) or "inventory-original-fixture\nOK\n"
            def shell(label,*args,deadline=None,cap=65536):
                trace.append(label);return observed if label=="SHELL_UID" else "0\n"
            dev.preapp_shell=shell
            with patch.dict(os.environ,{"QA_OWNED_AVD":"inventory-original-fixture"}),contextlib.redirect_stdout(io.StringIO()) as receipt:
                if scalar(observed,(uid,))==uid:dev.preapp_owner(uid=uid)
                else:reject(lambda:dev.preapp_owner(uid=uid))
            if scalar(observed,(uid,))!=uid:check(trace[-1]=="SHELL_UID" and "CURRENT_USER=ZERO" not in receipt.getvalue())
            else:check(trace[-5:]==["pid","SERIAL_UID_POST_PRE","AVD_UID_POST","SERIAL_UID_POST_FINAL","pid"]
                       and "OWNER=PASS" in receipt.getvalue())
    # Exact bounded_run finalizer/acquisition tests, all host process calls
    # inert fakes. Each acquired resource independently attempted once.
    def command_resource_case(mode,fail_closes=(),acquisition=None,cleanup_failure=None,cleanup_exception=None,gap_error=None):
        trace=[];sticky=CleanupHold("private-synthetic-sticky");ordinary=Hold("private-synthetic-ordinary")
        class Pipe:
            def __init__(self,name,fd):self.name=name;self.fd=fd
            def fileno(self):return self.fd
            def write(self,data):
                trace.append(("write",self.name))
                if mode=="write_hold":raise ordinary
            def close(self):
                trace.append(("close",self.name))
                if self.name in fail_closes:raise OSError("private-synthetic-close")
        out=Pipe("stdout",10);err=Pipe("stderr",11);inp=Pipe("stdin",12)
        class Proc:
            pid=12345
            @property
            def stdout(self):
                trace.append(("acquire","stdout"))
                if acquisition=="stdout":raise OSError("private-synthetic-acquire")
                return out
            @property
            def stderr(self):
                trace.append(("acquire","stderr"))
                if acquisition=="stderr":raise OSError("private-synthetic-acquire")
                return err
            @property
            def stdin(self):
                trace.append(("acquire","stdin"))
                if acquisition=="stdin":raise OSError("private-synthetic-acquire")
                return inp
            def wait(self,timeout):
                trace.append(("wait",));event("cleanup_wait" if any(x[0]=="kill" for x in trace) else "initial_wait");return 0
        class Sel:
            def __init__(self):self.rows={};self.selected=0
            def register(self,stream,events):trace.append(("register",stream.name));self.rows[stream]=events
            def get_map(self):return self.rows
            def select(self,timeout):
                self.selected+=1;trace.append(("select",))
                if self.selected==1:
                    if mode=="ordinary":raise ordinary
                    if mode=="sticky_owned":raise sticky
                event("drain_select" if self.selected>1 else "initial_select")
                return [(SimpleNamespace(fileobj=stream),selectors.EVENT_READ) for stream in self.rows]
            def unregister(self,stream):self.rows.pop(stream)
            def close(self):
                trace.append(("close","selector"))
                if "selector" in fail_closes:raise OSError("private-synthetic-close")
        def event(label):
            trace.append(("event",label))
            if cleanup_failure==label:raise cleanup_exception
        def popen(*args,**kwargs):
            trace.append(("popen",))
            if acquisition=="popen":raise OSError("private-synthetic-acquire")
            return Proc()
        def selector():
            trace.append(("selector",))
            if acquisition=="selector":raise OSError("private-synthetic-acquire")
            return Sel()
        def leader(pid,expected=None):
            trace.append(("leader",))
            if mode=="sticky":raise sticky
            if expected is not None:event("cleanup_leader_before" if not any(x[0]=="kill" for x in trace) else "cleanup_leader_after")
            return 1
        def killpg(pid,sig):
            trace.append(("kill",pid,sig));event("cleanup_kill")
        def read(fd,size):
            event("cleanup_read" if any(x[0]=="kill" for x in trace) else "initial_read");return b""
        def terminal(pid):
            event("cleanup_terminal" if any(x[0]=="kill" for x in trace) else "initial_terminal");return True
        def members(pid,start):
            event("cleanup_members" if any(x[0]=="kill" for x in trace) else "initial_members");return []
        with patch.object(subprocess,"Popen",side_effect=popen),patch.object(selectors,"DefaultSelector",side_effect=selector), \
             patch.dict(globals(),{"leader_witness":leader,"terminal_unreaped":terminal,
                                   "live_session_members":members}),patch.object(os,"killpg",side_effect=killpg),patch.object(os,"read",side_effect=read):
            import dis
            gap_line=next(x.positions.lineno for x in dis.get_instructions(bounded_run) if x.opname=="STORE_FAST" and x.argval=="registrations_complete")
            def trigger(frame,event_name,arg):
                if frame.f_code is bounded_run.__code__ and event_name=="line" and frame.f_lineno==gap_line:
                    trace.append(("gap",));raise gap_error
                return trigger
            previous_trace=sys.gettrace()
            try:
                if gap_error is not None:sys.settrace(trigger)
                try:result=bounded_run(["synthetic"],input_bytes=b"x")
                except CleanupHold as exc:state="STICKY_EXACT" if exc is sticky else "STICKY_CLEANUP" if exc is cleanup_exception or exc is gap_error else "STICKY_NEW"
                except Hold as exc:check(exc is ordinary);state="ORDINARY"
                else:check(result.returncode==0 and result.stdout==result.stderr==b"");state="PASS"
            finally:sys.settrace(previous_trace)
        return trace,state
    for mode in ("sticky","ordinary","normal","write_hold"):
        trace,state=command_resource_case(mode)
        expected="STICKY_EXACT" if mode=="sticky" else "ORDINARY" if mode in ("ordinary","write_hold") else "PASS"
        check(state==expected)
        check([x[1] for x in trace if x[0]=="close"]==
              (["selector","stdout","stderr","stdin"] if mode in ("sticky","write_hold") else ["stdin","selector","stdout","stderr"]))
        for failed in ("selector","stdout","stderr","stdin"):
            trace,state=command_resource_case(mode,(failed,))
            check(state==("STICKY_EXACT" if mode=="sticky" else "STICKY_NEW"))
            closes=[x[1] for x in trace if x[0]=="close"]
            check(len(closes)==4 and set(closes)=={"selector","stdout","stderr","stdin"})
            if mode=="sticky":check(not any(x[0] in ("register","kill","wait") for x in trace))
        trace,state=command_resource_case(mode,("selector","stdout","stderr","stdin"))
        check(state==("STICKY_EXACT" if mode=="sticky" else "STICKY_NEW"))
        check(len([x for x in trace if x[0]=="close"])==4)
    # Actual owned cleanup failure checkpoints: any BaseException at an
    # existing owned operation stops immediately, with independent finalizers.
    checkpoints=("cleanup_leader_before","cleanup_kill","drain_select","cleanup_read",
                 "cleanup_terminal","cleanup_members","cleanup_leader_after","cleanup_wait")
    for mode in ("ordinary","sticky_owned"):
        trace,state=command_resource_case(mode)
        check(state==("ORDINARY" if mode=="ordinary" else "STICKY_EXACT"))
        for label in checkpoints:
            for error in (KeyboardInterrupt(),ValueError("private-synthetic-cleanup"),CleanupHold("private-synthetic-cleanup")):
                for closes in ((),("selector","stdout","stderr")):
                    observed,actual=command_resource_case(mode,closes,cleanup_failure=label,cleanup_exception=error)
                    boundary=trace.index(("event",label))
                    expected=trace[:boundary+1]+[("close",name) for name in ("selector","stdout","stderr")]
                    check(observed==expected)
                    check(actual==("STICKY_EXACT" if mode=="sticky_owned" else
                                   "STICKY_CLEANUP" if isinstance(error,CleanupHold) else "STICKY_NEW"))

    # Exact actual bounded_run uncovered pre-registration instruction gap.
    # No guessed cleanup actions; finalizers close returned handles once.
    for error in (KeyboardInterrupt(),ValueError("private-synthetic-gap"),CleanupHold("private-synthetic-gap")):
        for closes in ((),("selector","stdout","stderr","stdin")):
            trace,state=command_resource_case("normal",closes,gap_error=error)
            check(state==("STICKY_CLEANUP" if isinstance(error,CleanupHold) else "STICKY_NEW"))
            check(trace[-5:]==[("gap",),("close","selector"),("close","stdout"),("close","stderr"),("close","stdin")])
            check(not any(x[0] in ("register","kill","wait") for x in trace))
    try:raise CleanupHold("private-synthetic-caller-context")
    except CleanupHold:
        # A successful invocation's failed finalizer must still be sticky,
        # even when its caller is handling an unrelated CleanupHold.
        trace,state=command_resource_case("normal",("selector",))
        check(state=="STICKY_NEW")
    # Constructor failure has no returned handle. Selector/partial handle
    # acquisition failures close only known acquired resources, no leader,
    # guessed signal or wait; all are sticky uncertainty.
    for failure,names in (("popen",[]),("selector",["stdout","stderr","stdin"]),
                          ("stdout",["stderr","stdin"]),("stderr",["stdout","stdin"]),
                          ("stdin",["stdout","stderr"])):
        for fail_closes in ((),tuple(names)):
            trace,state=command_resource_case("normal",fail_closes,failure)
            check(state=="STICKY_NEW" and [x[1] for x in trace if x[0]=="close"]==names)
            check(not any(x[0] in ("leader","register","kill","wait") for x in trace))

    # Actual sticky handlers must preserve the exact original CleanupHold
    # even if their newly attempted fixed diagnostic output itself fails.
    for which in ("preapp","root"):
        for output_failure in (OSError("private-synthetic-output"),RuntimeError("private-synthetic-output"),SystemExit(99)):
            sticky=CleanupHold("private-synthetic-cleanup");trace=[];failed=[]
            dev=Device(Path("/fixture"))
            dev.full_witness=lambda label,uid:trace.append(("witness",label,uid))
            dev.offline_sample=lambda deadline,uid:trace.append(("offline",uid)) or True
            dev.preapp_owner=lambda deadline=None,uid="2000":trace.append(("owner",uid))
            def bounded(argv,timeout,stdout_cap,stderr_cap):
                trace.append(("command",tuple(argv)))
                raise sticky
            original_print=print
            target="QA_INVENTORY_NO_APP_ROOT_"+("PREFLIGHT_COMMAND" if which=="preapp" else "COMMAND")+"=HOLD_CLEANUP_UNCONFIRMED"
            def broken_print(*args,**kwargs):
                if args and args[0]==target:
                    failed.append(True);raise output_failure
                return original_print(*args,**kwargs)
            with patch.dict(globals(),{"bounded_run":bounded}),patch("builtins.print",side_effect=broken_print),contextlib.redirect_stdout(io.StringIO()) as receipt:
                try:
                    if which=="preapp":dev.preapp_command("TEST",["synthetic-argv"],timeout=10,cap=64)
                    else:dev.root_once()
                except CleanupHold as exc:check(exc is sticky)
                else:raise AssertionError("sticky cleanup masked by output")
            check(failed==[True] and "private-synthetic" not in receipt.getvalue())
            commands=[x for x in trace if x[0]=="command"]
            check(commands==[("command",("synthetic-argv",) if which=="preapp" else ("adb","-s",SERIAL,"root"))])
            check("WAIT_READ_ONLY" not in receipt.getvalue())

    # Exercise the exact compiled outer handler and emitter code objects in
    # fresh inert child interpreters. A closed real child stdout must not
    # turn pending cleanup exit3 into finalizer flush exit120.
    import marshal,base64
    functions=(emit,sticky_emit,run_main)
    definitions=[(f.__name__,base64.b64encode(marshal.dumps(f.__code__)).decode("ascii")) for f in functions]
    child_source="""import os,sys,base64,marshal,types
class CleanupHold(Exception):pass
class Hold(Exception):pass
PHASE='ENTRY'
for name,code in """+repr(definitions)+""":
    globals()[name]=types.FunctionType(marshal.loads(base64.b64decode(code)),globals(),name)
mode=sys.argv[1]
def main():
    if mode=='normal':return
    if mode=='ordinary':raise Hold()
    raise CleanupHold()
if mode=='broken':
    def print(*a,**kw):raise OSError('private-synthetic-output')
elif mode=='closed':
    os.close(1)
run_main()
"""
    for mode,rc,out in (
        ("normal",0,b""),("ordinary",2,b"QA_INVENTORY_NO_APP_ROOT_HOLD=ENTRY\n"),
        ("sticky",3,b"QA_INVENTORY_NO_APP_ROOT_HOLD=OWNED_COMMAND_CLEANUP_UNCONFIRMED\n"),
        ("broken",3,b""),("closed",3,b"")):
        response=bounded_run([sys.executable,"-c",child_source,mode],timeout=10,stdout_cap=4096,stderr_cap=4096)
        check(response.returncode==rc and response.stdout==out and response.stderr==b"")
    emit("SOURCE_SELF_TEST")

def main():
    check(all(key not in os.environ for key in ("QA_READ_TOKEN","GH_TOKEN","GITHUB_TOKEN")))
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

def run_main():
    try:main()
    except CleanupHold:
        # All in-process bounded-command finally blocks have already run.
        # Outer host cleanup must see exactly exit3 and retain uncertainty.
        # CPython final stdout flushing can replace sys.exit(3) with 120 on
        # EPIPE/EBADF, even after the explicit diagnostic print was caught.
        try:sticky_emit("HOLD","OWNED_COMMAND_CLEANUP_UNCONFIRMED")
        finally:os._exit(3)
    except Exception:
        emit("HOLD",PHASE);sys.exit(2)

if __name__=="__main__":
    run_main()
