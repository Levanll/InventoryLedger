#!/usr/bin/env python3
"""No-app recipient resolver preflight. Only fixed read-only PackageManager queries after owned offline setup."""
import json
import os
from pathlib import Path
import re
import selectors
import signal
import stat
import subprocess
import sys
import time

BASE="212d9b82cb778cbda02ed96c84a349e1dd82689c"
PRODUCT="04294ea22beabc35fee4be0f6bd3d38204fcadc5"
PRODUCT_TREE="14c10b054aba4389f9aade875e067f2ff9e7531c"
BASE_TREE="f813517e393aa000855c8eaabff18e0b5eef1bde"
QA_PATHS={".github/workflows/qa-inventory-future-restock-recipient-preflight-api34.yml",
          ".github/qa/restock-recipient-preflight-hosted.sh",
          ".github/qa/restock-recipient-preflight-gate.py"}
PINS=json.loads(r'''{"app/src/main/java/cn/levanll/inventory/i18n/UnitNames.kt":["8a0a2a9894ed05fec0fd0a9507cc025879a64531",967],"app/src/main/java/cn/levanll/inventory/ui/RestockSharePresentation.kt":["98e606968573cb53c9a860d50b8758fa15705924",10043],"app/src/test/java/cn/levanll/inventory/ui/RestockSharePresentationTest.kt":["e19b006c2ca4aa1112999ba8e46972f3de5c1816",9944],"app/src/main/java/cn/levanll/inventory/MainActivity.kt":["c0914873422783a5e936a2e28a489f741a8f2b3d",6763],"app/src/main/java/cn/levanll/inventory/ui/MainScreen.kt":["61b4ab5b208c3c34696276ca4953be0556c859ff",10884],"app/src/main/java/cn/levanll/inventory/ui/InventoryScreen.kt":["8faaefeeb3edac146562be21d949ca970f26c008",90870],"app/src/main/java/cn/levanll/inventory/ui/RestockDialog.kt":["e4d21e81cbf12af34124afacebc703cb6af4cd19",18208],"app/src/main/java/cn/levanll/inventory/i18n/I18n.kt":["649b22b24cd780fc4a23d10406e5cec248c89d62",2442],"app/src/main/java/cn/levanll/inventory/ui/RestockShareRouteGate.kt":["b71a12751858d47733427565bc9168304a90ff79",11718],"app/src/test/java/cn/levanll/inventory/ui/RestockShareGateTest.kt":["3c0b3a316ee5441091243c2632f3f5dacf10077b",10032],"app/src/androidTest/java/cn/levanll/inventory/RestockSharePreviewActivityTest.kt":["2d9cd4d46d64885cb4a6a15ccb51336698f32953",5914]}''')
FIXED={
    ".github/workflows/android-pr-checks.yml":"77dc554d1ad5ea0bf760cdebe2b0d08aef342670",
    "app/build.gradle.kts":"2b878bc5622c7960ad7b66ed4b2d65589cce4414",
    "app/src/main/AndroidManifest.xml":"c1f1efe0e66279abd171582dc71ba14f667e74f0",
    "app/src/main/java/cn/levanll/inventory/domain/recovery/RecoveryCapture.kt":"6b7e014b2b7aa85588d875b4067ea39dcfc0699c",
    "build.gradle.kts":"38bac25b37d856269a894f5fdb2fdd0c31356d64",
    "gradle.properties":"deda0fd031dee53658013ecaa94911f5dbd72fae",
    "settings.gradle.kts":"016762ac77f5575fd1a326332874fc7a81d203f3",
    "scripts/create_release.py":"c99607ac0b8c2c8643b6bdc2604210704301be33",
    "scripts/update_releases.py":"838bad13fde64c0e9ed4b547fc45afa7ed814315",
}
PACKAGE_PREFIX="cn.levanll.inventory"
FINGERPRINT="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
SERIAL="emulator-5562"

class Hold(Exception): pass

def need(ok, code):
    if not ok: raise Hold(code)

def receipt(stage):
    print("QA_RESTOCK_RECIPIENT_PREFLIGHT_"+stage,flush=True)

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

def bounded(cmd, *, timeout=20, cap=262144, errcap=262144):
    """Bound both pipes, keep exact leader unreaped until group cleanup is verified."""
    p=subprocess.Popen(cmd,stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,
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
        need(rc==0,"COMMAND_EXIT")
        return bytes(streams[p.stdout]),bytes(streams[p.stderr])
    finally:
        sel.close()
        for stream in streams: stream.close()

def text(cmd, **kwargs):
    raw,_=bounded(cmd,**kwargs)
    return raw.decode("utf-8","strict").replace("\r\n","\n").rstrip("\n")

def git(*args):
    return text(["git",*args],cap=1024*1024)

def regular(path,cap):
    path=path.absolute()
    s=path.lstat()
    need(path.resolve(strict=True)==path and stat.S_ISREG(s.st_mode)
         and s.st_nlink==1 and 0<s.st_size<=cap,"REGULAR_FILE")
    return s

def file_id(s):
    return (s.st_dev,s.st_ino,s.st_uid,s.st_mode,s.st_nlink,s.st_size,s.st_mtime_ns,s.st_ctime_ns)

def no_release_key():
    for p in (Path("keystore/keystore.properties"),Path("keystore/release.jks")):
        need(not p.exists() and not p.is_symlink(),"ORIGINAL_KEY_ABSENT")

def scope():
    head=os.environ["GITHUB_SHA"]
    need(re.fullmatch("[0-9a-f]{40}",head) and git("rev-parse","HEAD")==head,"SOURCE_HEAD")
    need(git("rev-list","--parents","-n1",head)==head+" "+PRODUCT,"SOURCE_PARENT")
    need(git("rev-list","--parents","-n1",PRODUCT)==PRODUCT+" "+BASE,"SOURCE_BASE")
    need(git("rev-parse",PRODUCT+"^{tree}")==PRODUCT_TREE
         and git("rev-parse",BASE+"^{tree}")==BASE_TREE,"SOURCE_TREE")
    need(len(git("ls-tree","-r",PRODUCT).splitlines())==282
         and len(git("ls-tree","-r",head).splitlines())==285,"SOURCE_LEAVES")
    need(set(git("diff","--name-status","--no-renames",PRODUCT,head).splitlines())
         =={"A\t"+p for p in QA_PATHS},"QA_ONLY_PATHS")
    need({x.split("\t",1)[1] for x in git("diff","--name-status","--no-renames",BASE,PRODUCT).splitlines()}
         ==set(PINS),"SOURCE_PRODUCT_PATHS")
    for path,(sha,size) in PINS.items():
        need(git("rev-parse",PRODUCT+":"+path)==git("rev-parse",head+":"+path)==sha
             and regular(Path(path),size).st_size==size
             and git("hash-object",path)==sha
             and git("ls-tree",head,"--",path).split()[0]=="100644","SOURCE_PRODUCT_PIN")
    for path,sha in FIXED.items():
        need(git("rev-parse",BASE+":"+path)==git("rev-parse",head+":"+path)==sha
             and git("hash-object",path)==sha and regular(Path(path),2*1024*1024),"SOURCE_FIXED_PIN")
    for path in QA_PATHS:
        need(regular(Path(path),128*1024) and git("hash-object",path)==git("rev-parse",head+":"+path)
             and git("ls-tree",head,"--",path).split()[0]=="100644","SOURCE_QA_BYTES")
    need(git("status","--porcelain","--untracked-files=all")=="","SOURCE_WORKTREE")
    no_release_key()
    need(not Path("app/build").exists() and not Path("app/build").is_symlink(),"NO_BUILD")
    receipt("EXACT_SOURCE=PASS")

def root_now(root):
    s=root.lstat()
    need(root.is_absolute() and root.resolve(strict=True)==root and stat.S_ISDIR(s.st_mode)
         and stat.S_IMODE(s.st_mode)==0o700 and s.st_uid==os.getuid()
         and f"{s.st_dev}:{s.st_ino}:{s.st_uid}:700"==os.environ["QA_ROOT_PIN"],"PRIVATE_ROOT")
    parent=root.parent.lstat()
    need(root.parent.resolve(strict=True)==root.parent and stat.S_ISDIR(parent.st_mode)
         and f"{parent.st_dev}:{parent.st_ino}:{parent.st_uid}:{stat.S_IMODE(parent.st_mode):o}"==
         os.environ["QA_ROOT_PARENT_PIN"],"PRIVATE_ROOT_PARENT")

def pid_identity(pid):
    need(type(pid) is str and re.fullmatch("[1-9][0-9]*",pid),"OWNER_PID")
    raw=Path("/proc")/pid/"stat"
    with raw.open("rb") as f: data=f.read(8193)
    need(len(data)<=8192,"OWNER_PID_STAT_BOUND")
    line=data.decode("ascii","strict")
    prefix,sep,rest=line.rpartition(") ")
    vals=rest.split()
    need(sep and prefix.startswith(pid+" (") and len(vals)>=20
         and vals[0]!="Z" and re.fullmatch("[1-9][0-9]*",vals[19]),"OWNER_PID_STAT")
    return vals[19]

def adb_rows(value):
    lines=value.splitlines()
    need(lines and lines[0]=="List of devices attached","ADB_HEADER")
    rows=[x.split() for x in lines[1:] if x.strip()]
    need(all(len(row)==2 for row in rows),"ADB_ROWS")
    return rows

class Owned:
    def __init__(self):
        self.pid=os.environ["QA_OWNED_PID"]
        self.start=os.environ["QA_OWNED_STARTTIME"]
        self.avd=os.environ["QA_OWNED_AVD"]
        self.adb=str(Path(os.environ["ANDROID_SDK_ROOT"])/"platform-tools/adb")
        need(re.fullmatch(r"inventory-restock-recipient-[A-Za-z0-9]+",self.avd),"OWNER_AVD_NAME")
        self.base=[self.adb,"-s",SERIAL]

    def owner(self,deadline=None):
        def run(cmd,cap=8192):
            left=15 if deadline is None else min(15,deadline-time.monotonic())
            need(left>0,"OWNER_DEADLINE")
            return text(cmd,timeout=left,cap=cap)
        need(pid_identity(self.pid)==self.start,"OWNER_PID_CHANGED")
        need(adb_rows(run([self.adb,"devices"]))==[[SERIAL,"device"]],"OWNER_SERIAL")
        need(run(self.base+["emu","avd","name"])==self.avd+"\nOK","OWNER_AVD")
        need(adb_rows(run([self.adb,"devices"]))==[[SERIAL,"device"]]
             and pid_identity(self.pid)==self.start,"OWNER_CHANGED")
        if deadline is not None: need(time.monotonic()<deadline,"OWNER_DEADLINE")

    def shell(self,*args,deadline=None,cap=8192):
        left=15 if deadline is None else min(15,deadline-time.monotonic())
        need(left>0,"GUEST_DEADLINE")
        return text(self.base+["shell",*args],timeout=left,cap=cap)

    def identity(self,deadline=None):
        self.owner(deadline)
        for prop,value in (
            ("ro.build.version.sdk","34"),("ro.hardware","ranchu"),
            ("ro.product.model","sdk_gphone64_x86_64"),("ro.build.fingerprint",FINGERPRINT),
            ("ro.build.type","userdebug"),("sys.boot_completed","1")):
            need(self.shell("getprop",prop,deadline=deadline)==value,"GUEST_IDENTITY")
        self.owner(deadline)

    def offline_read(self,deadline=None):
        self.identity(deadline)
        a=self.shell("settings","get","global","airplane_mode_on",deadline=deadline)
        m=self.shell("settings","get","global","mobile_data",deadline=deadline)
        w=self.shell("cmd","wifi","status",deadline=deadline)
        d=self.shell("dumpsys","connectivity",deadline=deadline,cap=1024*1024)
        wifi=[line.strip().lower() for line in w.splitlines()
              if line.strip().lower().startswith("wifi is ")]
        default=[line.strip() for line in d.splitlines()
                 if line.strip().startswith("Active default network:")]
        ready=(a=="1",m=="0",wifi==["wifi is disabled"],default==["Active default network: none"])
        self.owner(deadline)
        if deadline is not None: need(time.monotonic()<deadline,"OFFLINE_DEADLINE")
        return ready

    def offline(self):
        need(self.offline_read()==(True,True,True,True),"OFFLINE_CHANGED")

    def effect(self,*args):
        need(args in (("cmd","connectivity","airplane-mode","enable"),
                      ("svc","wifi","disable"),("svc","data","disable")),"SETUP_EFFECT_ALLOWLIST")
        self.identity()
        self.owner()
        bounded(self.base+["shell",*args],timeout=15)

    def establish(self):
        self.identity()
        locale=self.shell("getprop","persist.sys.locale") or self.shell("getprop","ro.product.locale")
        need(locale=="en-US","GUEST_LOCALE")
        for args in (("cmd","connectivity","airplane-mode","enable"),
                     ("svc","wifi","disable"),("svc","data","disable")):
            self.effect(*args)
        deadline=time.monotonic()+60
        stable=0
        while time.monotonic()<deadline:
            if self.offline_read(deadline)==(True,True,True,True):
                stable+=1
                receipt("OFFLINE_STABLE="+str(stable))
                if stable==2: break
            else: stable=0
            need(time.monotonic()<deadline,"OFFLINE_DEADLINE")
            time.sleep(1)
        need(stable==2 and time.monotonic()<deadline,"OFFLINE_NOT_READY")
        receipt("OWNED_API34="+FINGERPRINT)
        receipt("PROFILE=EN_US_SYSTEM;NO_APP_NO_DISPLAY_ACTION")
        receipt("OWNED_OFFLINE=PASS")

    def raw_shell(self,*args,cap=32768):
        need(args in (
            ("am","get-current-user"),("pm","list","users"),
            ("pm","list","packages","--user","0",PACKAGE_PREFIX),
            ("settings","get","global","bluetooth_on"),("dumpsys","bluetooth_manager"),
            ("cmd","package","query-activities","--components","--query-flags","65536",
             "--user","0","-a","android.intent.action.SEND","-t","text/plain"),
            ("cmd","package","resolve-activity","--components","--user","0",
             "-a","android.intent.action.CHOOSER")),"FIXED_QUERY_ALLOWLIST")
        self.owner()
        raw,err=bounded(self.base+["shell",*args],timeout=20,cap=cap,errcap=8192)
        need(not err.strip(),"GUEST_QUERY_STDERR")
        self.owner()
        return raw

    def no_app_user(self):
        self.offline()
        need(query_lines(self.raw_shell("am","get-current-user"))==["0"],"CURRENT_USER")
        single_user(self.raw_shell("pm","list","users"))
        # Exact prefix covers original, test, withdrawn Next and proposed dummy.
        # On a successful no-match application package query the output is empty.
        raw=self.raw_shell("pm","list","packages","--user","0",PACKAGE_PREFIX)
        need(raw==b"","NO_APP_PACKAGE_PREFIX")
        self.owner()

    def bluetooth(self):
        self.offline()
        setting=query_lines(self.raw_shell("settings","get","global","bluetooth_on"))
        raw=self.raw_shell("dumpsys","bluetooth_manager",cap=1024*1024)
        # Only typed adapter status, never retain device name/address/history.
        outcome=bluetooth_state(setting,raw)
        self.owner()
        return outcome

    def query_send(self):
        self.no_app_user()
        raw=self.raw_shell("cmd","package","query-activities","--components","--query-flags","65536",
              "--user","0","-a","android.intent.action.SEND","-t","text/plain")
        result=parse_send(raw)
        self.no_app_user()
        return result

    def query_chooser(self):
        self.no_app_user()
        raw=self.raw_shell("cmd","package","resolve-activity","--components","--user","0",
              "-a","android.intent.action.CHOOSER")
        result=parse_chooser(raw)
        self.no_app_user()
        return result

def query_lines(raw,ascii_only=True):
    # AOSP PackageManagerShellCommand uses PrintWriter.println. Require full
    # terminated records, no blank/trailing/malformed lines, only CRLF conversion.
    need(isinstance(raw,bytes) and 0<len(raw)<=32768,"QUERY_BYTE_SHAPE")
    value=raw.decode("ascii" if ascii_only else "utf-8","strict").replace("\r\n","\n")
    need(value.endswith("\n") and "\r" not in value and "\0" not in value,"QUERY_TERMINATOR")
    lines=value[:-1].split("\n")
    need(all(0<len(line)<=512 for line in lines) and len(lines)<=128,"QUERY_RECORD_BOUND")
    return lines

SEG=r"[A-Za-z_][A-Za-z0-9_]*"
CLASS_SEG=r"[A-Za-z_$][A-Za-z0-9_$]*"
PKG=r"(?:"+SEG+r"\.)*"+SEG
CLASS=r"(?:"+CLASS_SEG+r"\.)*"+CLASS_SEG
def component(line):
    # With --components, AOSP prints only ComponentName.flattenToShortString().
    # Reject listing headers, labels, warning/error, duplicates and alternate
    # noncanonical spelling rather than silently dropping unknown lines.
    need(isinstance(line,str) and len(line)<=384,"QUERY_COMPONENT_BOUND")
    match=re.fullmatch("("+PKG+r")/(\.?"+CLASS+r")",line)
    need(match is not None,"QUERY_COMPONENT_SHAPE")
    pkg,cls=match.groups()
    if cls.startswith("."):
        return pkg,pkg+cls
    need(not cls.startswith(pkg+".") and "." in cls,"QUERY_COMPONENT_CANONICAL")
    return pkg,cls

def single_user(raw):
    users=query_lines(raw)
    need(len(users)==2 and users[0]=="Users:" and re.fullmatch(
         r"[ \t]+UserInfo\{0:[^:{}\r\n]{1,80}:[0-9a-fA-F]{1,8}\} running",users[1]),
         "SINGLE_USER_PROFILE")

def parse_send(raw):
    lines=query_lines(raw)
    if lines==["No activities found"]: return ()
    values=tuple(component(line) for line in lines)
    need(len(values)==len(set(values)),"QUERY_COMPONENT_DUPLICATE")
    return values

def parse_chooser(raw):
    lines=query_lines(raw)
    need(len(lines)==1,"CHOOSER_COMPONENT_CARDINALITY")
    if lines==["No activity found"]: return None
    return component(lines[0])

def chooser_class(value):
    # Classifications only, not proof of system signer or actual screen.
    if value is None: return "NO_RESOLVED_ACTIVITY"
    if value==("android","com.android.internal.app.ChooserActivity"):
        return "FRAMEWORK_CHOOSER_COMPONENT"
    if value==("com.android.intentresolver","com.android.intentresolver.ChooserActivity"):
        return "AOSP_INTENTRESOLVER_COMPONENT"
    if value in (("com.google.android.intentresolver","com.google.android.intentresolver.ChooserActivity"),
                 ("com.google.android.intentresolver","com.android.intentresolver.ChooserActivity")):
        return "GOOGLE_INTENTRESOLVER_UNVERIFIED"
    return "OTHER_UNVERIFIED_COMPONENT"

def bluetooth_state(setting,raw):
    # Source-backed top Bluetooth Status header + immediate enabled/state lines.
    # Never interpret a setting alone as proof of adapter state.
    value=raw.decode("utf-8","strict").replace("\r\n","\n")
    need("\r" not in value and "\0" not in value,"BLUETOOTH_SHAPE")
    lines=value.splitlines()
    headers=[i for i,x in enumerate(lines) if x.strip()=="Bluetooth Status"]
    if len(headers)!=1: return "UNCONFIRMED"
    n=headers[0]
    if n+2>=len(lines): return "UNCONFIRMED"
    enabled=re.fullmatch(r"[ \t]+enabled: (true|false)",lines[n+1])
    state=re.fullmatch(r"[ \t]+state: (OFF|ON|TURNING_ON|TURNING_OFF|BLE_ON|BLE_TURNING_ON|BLE_TURNING_OFF)",lines[n+2])
    if not enabled or not state or setting not in (["0"],["1"],["2"]): return "UNCONFIRMED"
    if setting==["0"] and enabled[1]=="false" and state[1]=="OFF": return "OFF"
    return "NOT_OFF_OR_SETTING_MISMATCH"

def runtime(root):
    root_now(root)
    guest=Owned()
    guest.establish()
    guest.no_app_user()
    receipt("CURRENT_USER=0;ONLY_ONE_PROFILE;PRODUCT_TEST_NEXT_DUMMY_ABSENT")
    b1=guest.bluetooth()
    receipt("BLUETOOTH="+b1)
    values=guest.query_send()
    # All components fully validated in memory, only count and fixed known class
    # classification leave this process. No recipient name or raw query.
    bt=sum(x==("com.android.bluetooth","com.android.bluetooth.opp.BluetoothOppLauncherActivity")
           for x in values)
    receipt("SEND_COUNT="+str(len(values))+";KNOWN_BLUETOOTH="+str(bt)+";OTHER="+str(len(values)-bt))
    receipt("SEND_ELIGIBLE="+("ZERO" if not values else "NONZERO"))
    resolved=guest.query_chooser()
    kind=chooser_class(resolved)
    receipt("CHOOSER_RESOLVED_CLASS="+kind)
    b2=guest.bluetooth()
    guest.no_app_user()
    root_now(root)
    need(b1==b2,"BLUETOOTH_OBSERVATION_DRIFT")
    receipt("TERMINAL_IDENTITY_OFFLINE_NO_APP=PASS")
    # This lane is diagnostic only. Even zero recipients authorizes no launch,
    # install or synthetic recipient selection, as dummy/row proof is absent.
    if values:
        reason="NONZERO_BASELINE_RECIPIENTS"
    elif b2!="OFF":
        reason="BLUETOOTH_NOT_CONFIRMED_OFF"
    elif kind not in ("FRAMEWORK_CHOOSER_COMPONENT","AOSP_INTENTRESOLVER_COMPONENT"):
        reason="CHOOSER_COMPONENT_UNRESOLVED_OR_UNVERIFIED"
    else:
        reason="DUMMY_AND_ACTUAL_WINDOW_NOT_VERIFIED"
    receipt("LOCAL_RECEIVER_CLICK=HOLD;REASON="+reason)
    receipt("READ_ONLY_DIAGNOSTIC_COMPLETE=PASS")
    receipt("NO_APP_NO_CHOOSER_NO_SHARE=PASS")

def rejected(fn):
    try: fn()
    except (Hold,UnicodeError): return
    raise Hold("PARSER_NEGATIVE_ACCEPTED")

def self_test():
    need(parse_send(b"No activities found\n")==(),"ZERO_PARSE")
    bt=b"com.android.bluetooth/.opp.BluetoothOppLauncherActivity\n"
    test=b"android/com.android.internal.app.ChooserActivity\n"
    need(parse_send(bt+test)==(("com.android.bluetooth","com.android.bluetooth.opp.BluetoothOppLauncherActivity"),
                              ("android","com.android.internal.app.ChooserActivity")),"COMPONENT_PARSE")
    need(parse_send(bt.replace(b"\n",b"\r\n"))==parse_send(bt),"CRLF_PARSE")
    need(parse_chooser(test)==("android","com.android.internal.app.ChooserActivity")
         and parse_chooser(b"No activity found\n") is None,"CHOOSER_PARSE")
    for bad in (b"",b"No activities found",b"No activities found\n\n",
                b"No activities found\n"+bt,b"1 activities found:\n"+bt,
                b"Warning: query failed\n"+bt,bt+bt,bt+b"com.android.bluetooth/com.android.bluetooth.opp.BluetoothOppLauncherActivity\n",
                b"com.android.bluetooth/.\n",b"com.android.bluetooth/../bad\n",
                b"com.android.bluetooth/.opp.BluetoothOppLauncherActivity extra\n",
                b" "+bt,bt+b"\xff\n",b"android/com.android.internal.app.ChooserActivity\0\n",
                b"com.android.bluetooth/.opp.BluetoothOppLauncherActivity\r",
                b"No activity found\n",b"x"*32769+b"\n"):
        rejected(lambda b=bad:parse_send(b))
    for bad in (bt+test,b"No activities found\n",b"",b"Warning: no activity\n",test+test):
        rejected(lambda b=bad:parse_chooser(b))
    need(chooser_class(parse_chooser(test))=="FRAMEWORK_CHOOSER_COMPONENT"
         and chooser_class(parse_chooser(bt))=="OTHER_UNVERIFIED_COMPONENT","CHOOSER_CLASS_FIXTURE")
    off=b"Bluetooth Status\n  enabled: false\n  state: OFF\n  address: synthetic-ignored\n"
    need(bluetooth_state(["0"],off)=="OFF"
         and bluetooth_state(["1"],off)=="NOT_OFF_OR_SETTING_MISMATCH"
         and bluetooth_state(["0"],off+off)=="UNCONFIRMED"
         and bluetooth_state(["0"],off.replace(b"state: OFF",b"state: BLE_ON"))=="NOT_OFF_OR_SETTING_MISMATCH",
         "BLUETOOTH_FIXTURE")
    need(query_lines(b"0\n")==["0"],"USER_FIXTURE")
    single_user(b"Users:\n\tUserInfo{0:Owner:4c13} running\n")
    for bad in (b"Users:\n",b"Users:\n\tUserInfo{10:Other:30} running\n",
                b"Users:\n\tUserInfo{0:Owner:4c13} running\n\tUserInfo{10:Other:30} running\n",
                b"Users:\n\tUserInfo{0:Owner:4c13} running extra\n"):
        rejected(lambda b=bad:single_user(b))
    for value in ("",SERIAL+"\tdevice\n","List of devices attached\nbad row extra"):
        rejected(lambda v=value:adb_rows(v))
    need(adb_rows("List of devices attached\n"+SERIAL+"\tdevice")==[[SERIAL,"device"]],"ADB_FIXTURE")
    need(bounded([sys.executable,"-c","print('ok')"],cap=3)[0]==b"ok\n","BOUNDARY_FIXTURE")
    for source,timeout,cap,errcap in (
        ("print('x'*40)",5,8,8),("import sys;sys.stderr.write('x'*40)",5,8,8),
        ("import sys;sys.exit(42)",5,8,8),("import time;time.sleep(3)",0.1,8,8)):
        try: bounded([sys.executable,"-c",source],timeout=timeout,cap=cap,errcap=errcap)
        except CleanupHold: raise
        except Hold: pass
        else: raise Hold("COMMAND_NEGATIVE_ACCEPTED")
    inherit=("import os,time; p=os.fork(); "
             "os._exit(0) if p else time.sleep(30)")
    close_pipes=("import os,time; p=os.fork(); "
                 "os._exit(0) if p else None; "
                 "os.close(1); os.close(2); time.sleep(30)")
    for source,expected in ((inherit,"COMMAND_WATCHDOG"),
                            (close_pipes,"COMMAND_RESIDUAL_SESSION")):
        try: bounded([sys.executable,"-c",source],timeout=0.6,cap=8192,errcap=8192)
        except CleanupHold: raise
        except Hold as e: need(str(e)==expected,"COMMAND_ORPHAN_FIXTURE_REASON")
        else: raise Hold("COMMAND_ORPHAN_FIXTURE_ACCEPTED")
    receipt("PARSER_COMMAND_FIXTURES=PASS")

if __name__=="__main__":
    phase="ARGUMENTS"
    try:
        need(len(sys.argv) in (2,3),"ARGUMENTS")
        phase=sys.argv[1]
        if phase=="--scope" and len(sys.argv)==2: scope()
        elif phase=="--self-test" and len(sys.argv)==2: self_test()
        elif phase=="--runtime" and len(sys.argv)==3: runtime(Path(sys.argv[2]))
        else: raise Hold("ARGUMENTS")
    except CleanupHold as e:
        if phase=="--runtime": receipt("LOCAL_RECEIVER_CLICK=HOLD;REASON=PREFLIGHT_UNCONFIRMED")
        receipt("HOLD="+str(e));sys.exit(3)
    except Hold as e:
        if phase=="--runtime": receipt("LOCAL_RECEIVER_CLICK=HOLD;REASON=PREFLIGHT_UNCONFIRMED")
        receipt("HOLD="+str(e));sys.exit(2)
    except (OSError,ValueError,KeyError,IndexError,subprocess.SubprocessError):
        if phase=="--runtime": receipt("LOCAL_RECEIVER_CLICK=HOLD;REASON=PREFLIGHT_UNCONFIRMED")
        receipt("HOLD=COMMAND_OR_PARSE_"+phase.replace("--","").upper());sys.exit(2)
