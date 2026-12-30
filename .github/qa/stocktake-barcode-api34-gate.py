#!/usr/bin/env python3
"""Exact isolated combined stocktake + recorded barcode original debug device QA; no raw output or data export."""
import hashlib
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
import xml.etree.ElementTree as ET

BASE="e41727a64d679e50d3efb2bfca496f68a9d1f003"
PRODUCT="c88cab85f9a1fc5a1b91943be12f39f8f8db54b8"
PRODUCT_TREE="cf7f6852a1ec2237a1e42e29dbc43d82ff42bc92"
BASE_TREE="f6576301cfead9c3eb81ebd4d46187764c13c17f"
QA_PATHS={".github/workflows/qa-inventory-stocktake-barcode-api34-once.yml",
          ".github/qa/stocktake-barcode-api34-hosted.sh",
          ".github/qa/stocktake-barcode-api34-gate.py",
          "app/src/androidTest/java/cn/levanll/inventory/StocktakeBarcodeCombinedActivityTest.kt"}
PINS=json.loads(r'''{"app/src/main/java/cn/levanll/inventory/domain/StocktakeChecklist.kt":["3fdfadb1ca0511001daf90353fd498be40441849",6669],"app/src/main/java/cn/levanll/inventory/domain/StocktakeReader.kt":["7413aeaa9f5b447cf34997c5239622695a6afd46",9132],"app/src/main/java/cn/levanll/inventory/domain/CategoryHierarchyReader.kt":["eadb89b7d547c07c2e52abdd171bd6a9f9ff0fa3",10529],"app/src/main/java/cn/levanll/inventory/ui/MainViewModel.kt":["455e77aa368054a16bd43bbed64df45987afa6ec",78532],"app/src/main/java/cn/levanll/inventory/ui/RemovedItemReviewController.kt":["2a35a3e91f74603ca65a13b771f879036c230779",10667],"app/src/main/java/cn/levanll/inventory/ui/SettingsScreen.kt":["6f42b87f5f72e2112ee05c545911abcbfb952d6d",28747],"app/src/main/java/cn/levanll/inventory/ui/StocktakeChecklistController.kt":["3faefe663d9a0e74e2308dc76c49f0c9454ce23b",3298],"app/src/main/java/cn/levanll/inventory/ui/StocktakeChecklistScreen.kt":["2e62da7eb526daaeac64414bc07392e076b656fc",14624],"app/src/test/java/cn/levanll/inventory/domain/StocktakeChecklistTest.kt":["ad9a99f79e60bc6ff3679f96de0a1e06d266d0fc",7379],"app/src/test/java/cn/levanll/inventory/ui/StocktakeChecklistControllerTest.kt":["42af5e18d32cd15e27793f85af4de8a900409eff",5811],"docs/post_release_stocktake_checklist.md":["5fc817d45ec786c14419efe5ab5525ee3dbd47a7",5857],"app/src/main/java/cn/levanll/inventory/domain/ItemJournalModels.kt":["3002c553d70c971660e256c307f40465d824a989",5733],"app/src/main/java/cn/levanll/inventory/domain/ItemJournalReader.kt":["8ff8aa0d9eecd0f5bfa655a39a54681398aed807",10202],"app/src/main/java/cn/levanll/inventory/ui/ItemJournalDialog.kt":["7b0f2ed4618c837e8225252791509c2b56bfa11f",13569],"app/src/test/java/cn/levanll/inventory/domain/ItemJournalModelsTest.kt":["d880ec98e50b2576764c0ad00e86c61d61eae88a",8512],"docs/post_release_recorded_barcode_review.md":["0b9d961d9fdbd52ced7a65fafa3781c95afd3d17",2799]}''')
FIXTURE="app/src/androidTest/java/cn/levanll/inventory/StocktakeBarcodeCombinedActivityTest.kt"
FIXTURE_SHA="49141fcca7d2ca733dda6cf921de6bc38516940e"
FIXTURE_SIZE=21871
FIXED={
    ".github/workflows/android-pr-checks.yml":"fdb5725e98414b45c11787533046c4bc2564c554",
    "app/build.gradle.kts":"2b878bc5622c7960ad7b66ed4b2d65589cce4414",
    "app/src/main/AndroidManifest.xml":"c1f1efe0e66279abd171582dc71ba14f667e74f0",
    "app/src/main/java/cn/levanll/inventory/domain/recovery/RecoveryCapture.kt":"6b7e014b2b7aa85588d875b4067ea39dcfc0699c",
    "app/src/main/java/cn/levanll/inventory/domain/recovery/RecoverySnapshotDecoderV1.kt":"4b95bbd35d9c27d70fec8f18946be54e92f13b69",
    "app/src/main/java/cn/levanll/inventory/domain/recovery/RecoverySnapshotV1.kt":"f7f86cb6d8b634b28f913c40d76f214867468175",
    "app/src/main/java/cn/levanll/inventory/domain/recovery/RecoveryWire.kt":"8f1290fb09961066e8c42174ecd04b26ba4c95f0",
    "build.gradle.kts":"38bac25b37d856269a894f5fdb2fdd0c31356d64",
    "gradle.properties":"deda0fd031dee53658013ecaa94911f5dbd72fae",
    "settings.gradle.kts":"016762ac77f5575fd1a326332874fc7a81d203f3",
    "scripts/create_release.py":"c99607ac0b8c2c8643b6bdc2604210704301be33",
    "scripts/update_releases.py":"838bad13fde64c0e9ed4b547fc45afa7ed814315",
    "app/src/main/java/cn/levanll/inventory/data/dao/BarcodeDao.kt":"a519bf9753920c580af694892d89049e9387aebf",
    "app/src/main/java/cn/levanll/inventory/data/dao/ItemDao.kt":"f2e20bcc45c47da10ed534b0151fec99164cf82b",
    "app/src/main/java/cn/levanll/inventory/data/db/AppDatabase.kt":"d032e4dbb91fc04bb75f0bdb8c69abfd25149f6a",
    "app/src/main/java/cn/levanll/inventory/domain/BarcodeLookupService.kt":"5fd4882a9528b33113659e7768c67a29d152f380",
    "app/src/main/java/cn/levanll/inventory/domain/BarcodeOwnerReader.kt":"910e58dd3655154f2ee39cc4a7d386f416fc3689",
    "app/src/main/java/cn/levanll/inventory/domain/InventoryService.kt":"e4aaf59701ef01d995119abbf92297dec2c3ef4a",
    "app/src/main/java/cn/levanll/inventory/domain/StockSearchLiteral.kt":"df4884c35dfb0ac836d722258b4a5129a4843d7e",
    "app/src/main/java/cn/levanll/inventory/ui/InventoryScreen.kt":"bf61466a95bdc0e6895d07e8b871e11788e22f05",
    "app/src/main/java/cn/levanll/inventory/ui/ItemJournalPresentation.kt":"37be05dc7b9013a34e8eae06f8939b9735acf842",
    "app/src/main/java/cn/levanll/inventory/ui/ItemJournalUiController.kt":"e9c39c8c3ac0b0fc895396a1e514f502351ba2dd",
}
PACKAGE="cn.levanll.inventory"
TEST_PACKAGE=PACKAGE+".test"
ABSENCE_FILTERS=(PACKAGE,PACKAGE+".test",PACKAGE+".debug",PACKAGE+".debug.test",
                 PACKAGE+".next",PACKAGE+".next.test",PACKAGE+".next.debug",PACKAGE+".next.debug.test")
CLASS=PACKAGE+".StocktakeBarcodeCombinedActivityTest"
METHODS=("realStocktakeJournalRoundTripKeepsStockHistoryAndCurrentCode",)
RUNNER=TEST_PACKAGE+"/androidx.test.runner.AndroidJUnitRunner"
FINGERPRINT="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
APK_PATHS=(Path("app/build/outputs/apk/debug/app-debug.apk"),
           Path("app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"))
APK_LIMIT=64*1024*1024
SERIAL="emulator-5562"

class Hold(Exception): pass

def need(ok, code):
    if not ok: raise Hold(code)

def receipt(stage):
    print("QA_COMBINED_API34_"+stage,flush=True)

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

def file_hash(path,cap):
    path=path.absolute()
    first=regular(path,cap)
    fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
    try:
        need(file_id(os.fstat(fd))==file_id(first),"FILE_IDENTITY")
        digest=hashlib.sha256(); total=0
        while True:
            chunk=os.read(fd,min(65536,first.st_size-total+1))
            if not chunk: break
            total+=len(chunk)
            need(total<=first.st_size,"FILE_SIZE_DRIFT")
            digest.update(chunk)
        need(total==first.st_size and file_id(os.fstat(fd))==file_id(first)
             and file_id(path.lstat())==file_id(first),"FILE_IDENTITY")
        return (total,digest.hexdigest())
    finally: os.close(fd)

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
    need(len(git("ls-tree","-r",PRODUCT).splitlines())==285
         and len(git("ls-tree","-r",head).splitlines())==289,"SOURCE_LEAVES")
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
    need(git("rev-parse",head+":"+FIXTURE)==FIXTURE_SHA
         and git("hash-object",FIXTURE)==FIXTURE_SHA
         and regular(Path(FIXTURE),FIXTURE_SIZE).st_size==FIXTURE_SIZE,"SOURCE_FIXTURE")
    need(git("status","--porcelain","--untracked-files=all")=="","SOURCE_WORKTREE")
    no_release_key()
    receipt("EXACT_SOURCE=PASS")

def sdk_tool(name):
    p=Path(os.environ["ANDROID_SDK_ROOT"])/"build-tools/34.0.0"/name
    need(p.is_file() and p.resolve(strict=True)==p and os.access(p,os.X_OK),"SDK_TOOL")
    return str(p)

def analyzer():
    sdk=Path(os.environ["ANDROID_SDK_ROOT"])
    for candidate in (sdk/"cmdline-tools/latest/bin",sdk/"cmdline-tools/12.0/bin",sdk/"tools/bin"):
        if not candidate.is_dir(): continue
        d=candidate.resolve(strict=True)
        allowed=(d==sdk/"tools/bin" or
                 (d.parent.parent==sdk/"cmdline-tools" and d.name=="bin"))
        p=d/"apkanalyzer"
        if allowed and p.is_file() and p.resolve(strict=True)==p and os.access(p,os.X_OK):
            return str(p)
    raise Hold("SDK_ANALYZER")

def unique(lines,prefix):
    found=[x for x in lines if x.startswith(prefix)]
    need(len(found)==1,"APK_METADATA_FIELD")
    return found[0]

def xml_manifest(raw):
    need(len(raw)<=262144,"APK_XML_BOUND")
    raw=raw.decode("utf-8","strict")
    need("\0" not in raw and "<!DOCTYPE" not in raw.upper()
         and "<!ENTITY" not in raw.upper(),"APK_XML_DECLARATION")
    return ET.fromstring(raw)

def apk_profile():
    certs=[]; pair=[]
    a="{http://schemas.android.com/apk/res/android}"
    for path,pkg in zip(APK_PATHS,(PACKAGE,TEST_PACKAGE)):
        identity=file_hash(path,APK_LIMIT)
        badging=text([sdk_tool("aapt"),"dump","badging",str(path)]).splitlines()
        need(unique(badging,"package: ").startswith("package: name='"+pkg+"' "),"APK_PACKAGE")
        sign=text([sdk_tool("apksigner"),"verify","--min-sdk-version","24",
                   "--verbose","--print-certs",str(path)],timeout=60).splitlines()
        need(unique(sign,"Number of signers: ")=="Number of signers: 1","APK_SIGNER_COUNT")
        cert=unique(sign,"Signer #1 certificate SHA-256 digest: ").split(": ",1)[1]
        need(re.fullmatch("[0-9a-f]{64}",cert),"APK_SIGNER")
        certs.append(cert)
        bounded([sdk_tool("zipalign"),"-c","4",str(path)],timeout=60)
        manifest=xml_manifest(bounded([analyzer(),"manifest","print",str(path)])[0])
        need(manifest.tag=="manifest" and manifest.get("package")==pkg
             and manifest.get(a+"sharedUserId") is None,"APK_MANIFEST_PACKAGE")
        apps=manifest.findall("application")
        need(len(apps)==1 and apps[0].get(a+"debuggable")=="true","APK_DEBUG")
        if pkg==PACKAGE:
            need(unique(badging,"package: ").startswith(
                "package: name='"+PACKAGE+"' versionCode='10' versionName='1.4.4'"),"APK_VERSION")
            need(unique(badging,"sdkVersion:")=="sdkVersion:'24'"
                 and unique(badging,"targetSdkVersion:")=="targetSdkVersion:'34'","APK_SDK")
            need(unique(badging,"launchable-activity: ").startswith(
                 "launchable-activity: name='"+PACKAGE+".MainActivity' "),"APK_ACTIVITY")
            need(apps[0].get(a+"allowBackup")=="false","APK_BACKUP")
            need(not manifest.findall("instrumentation"),"APK_APP_RUNNER")
        else:
            inst=manifest.findall("instrumentation")
            need(len(inst)==1 and inst[0].get(a+"name")=="androidx.test.runner.AndroidJUnitRunner"
                 and inst[0].get(a+"targetPackage")==PACKAGE,"APK_TEST_RUNNER")
        need(file_hash(path,APK_LIMIT)==identity,"APK_DIGEST_DRIFT")
        pair.append([pkg,*identity,cert])
    need(certs[0]==certs[1] and certs[0]!="8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","APK_DEBUG_PAIR_SIGNER")
    return pair

def root_now(root):
    s=root.lstat()
    need(root.is_absolute() and root.resolve(strict=True)==root and stat.S_ISDIR(s.st_mode)
         and stat.S_IMODE(s.st_mode)==0o700 and s.st_uid==os.getuid()
         and f"{s.st_dev}:{s.st_ino}:{s.st_uid}:700"==os.environ["QA_ROOT_PIN"],"PRIVATE_ROOT")
    parent=root.parent.lstat()
    need(root.parent.resolve(strict=True)==root.parent and stat.S_ISDIR(parent.st_mode)
         and f"{parent.st_dev}:{parent.st_ino}:{parent.st_uid}:{stat.S_IMODE(parent.st_mode):o}"==
         os.environ["QA_ROOT_PARENT_PIN"],"PRIVATE_ROOT_PARENT")

def build(root):
    root_now(root)
    no_release_key()
    need(not Path("app/build").exists() and not Path("app/build").is_symlink(),"FRESH_BUILD")
    # Only the two debug assemblies, ephemeral hosted Android debug signing, no release tasks.
    raw, _=bounded(["gradle","--console=plain","--no-daemon","--no-configuration-cache",
                    "--no-build-cache","--rerun-tasks","--stacktrace",
                    ":app:assembleDebug",":app:assembleDebugAndroidTest"],timeout=1020,
                    cap=48*1024*1024,errcap=8*1024*1024)
    lines=raw.decode("utf-8","strict").splitlines()
    for task in ("assembleDebug","assembleDebugAndroidTest"):
        need(lines.count("> Task :app:"+task)==1,"BUILD_SELECTED_TASK")
    need(sum(bool(re.fullmatch(r"BUILD SUCCESSFUL in [0-9hms ]+",line)) for line in lines)==1,
         "BUILD_TERMINAL")
    for line in lines:
        m=re.match(r"> Task (:[^\s]+)(?:\s|$)",line)
        if m:
            name=m[1].split(":")[-1].lower()
            need("release" not in name and not name.startswith(("publish","install","uninstall",
                  "connected","manageddevice")),"BUILD_RELEASE_OR_DEVICE_TASK")
    # Only these final APK outputs; AGP may create intermediate APK copies under intermediates.
    outputs=Path("app/build/outputs")
    need(outputs.resolve(strict=True)==outputs.absolute(),"BUILD_OUTPUT_ROOT")
    actual={p for p in outputs.rglob("*") if p.suffix.lower() in (".apk",".aab")}
    need(actual==set(APK_PATHS),"BUILD_OUTPUT_SET")
    profile=apk_profile()
    debugkey=root/"user/debug.keystore"
    need(regular(debugkey,128*1024),"EPHEMERAL_DEBUG_KEY")
    # Only the newly generated standard Android debug key with the public
    # default debug store password; no original key or secret is consulted.
    cert_report=text(["keytool","-list","-v","-keystore",str(debugkey),
                      "-storepass","android","-alias","androiddebugkey"],timeout=20).splitlines()
    cert_lines=[line.strip() for line in cert_report if line.strip().startswith("SHA256:")]
    need(len(cert_lines)==1 and cert_lines[0].split(":",1)[1].strip().replace(":","").lower()
         ==profile[0][3],"EPHEMERAL_DEBUG_CERT")
    no_release_key()
    root_now(root)
    with (root/"apk-profile.json").open("x",encoding="utf-8") as f:
        json.dump(profile,f,separators=(",",":"))
    for pkg,size,digest,cert in profile:
        receipt(f"APK={pkg};BYTES={size};SHA256={digest};DEBUG_CERT={cert}")
    receipt("DEBUG_BUILD_PAIR=PASS")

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
        need(re.fullmatch(r"inventory-stocktake-barcode-api34-[A-Za-z0-9]+",self.avd),"OWNER_AVD_NAME")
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
        self.identity()
        self.owner()
        bounded(self.base+["shell",*args],timeout=15)

    def establish(self):
        self.identity()
        locale=self.shell("getprop","persist.sys.locale") or self.shell("getprop","ro.product.locale")
        need(locale=="en-US","GUEST_LOCALE")
        for args in (("wm","size","900x1600"),("wm","density","360"),
                     ("settings","put","system","font_scale","1.0"),("input","keyevent","KEYCODE_WAKEUP"),
                     ("wm","dismiss-keyguard"),("cmd","connectivity","airplane-mode","enable"),
                     ("svc","wifi","disable"),("svc","data","disable")):
            self.effect(*args)
        need(self.shell("wm","size").splitlines()[-1]=="Override size: 900x1600"
             and self.shell("wm","density").splitlines()[-1] in ("Physical density: 360","Override density: 360")
             and self.shell("settings","get","system","font_scale")=="1.0","GUEST_PROFILE")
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
        receipt("PROFILE=900x1600;360;1.0;EN_US_SYSTEM")
        receipt("OWNED_OFFLINE=PASS")

    def absent(self,pkg):
        need(pkg in ABSENCE_FILTERS,"PACKAGE_FILTER")
        self.offline();self.owner()
        raw,err=bounded(self.base+["shell","pm","list","packages","-u",pkg],timeout=15,cap=65536,errcap=65536)
        need(not raw and not err,"PREINSTALLED_PACKAGE_OR_UNCONFIRMED")
        self.offline();self.owner()
        receipt("PACKAGE_ABSENT="+pkg)

    def uid(self,pkg):
        raw=self.shell("pm","list","packages","-U",pkg)
        exact=[x for x in raw.splitlines() if x.startswith("package:"+pkg+" ")]
        need(len(exact)==1,"INSTALLED_UID")
        match=re.fullmatch(r"package:"+re.escape(pkg)+r" uid:([1-9][0-9]*)",exact[0])
        need(match is not None,"INSTALLED_UID")
        return match[1]

    def path(self,pkg):
        value=self.shell("pm","path",pkg)
        need(re.fullmatch(r"package:/data/app/[A-Za-z0-9_~+=.-]+(?:/[A-Za-z0-9_~+=.-]+)*/base\.apk",value)
             and not any(x in (".","..") for x in value.removeprefix("package:").split("/")),"INSTALLED_PATH")
        return value.removeprefix("package:")

    def installed_stat(self,path,size):
        # Strict canonical monolithic installed APK witness; fixed safe path grammar above.
        self.owner()
        meta=self.shell("sh","-c","'test -f "+path+" && test ! -L "+path+
                        " && readlink -f "+path+" && stat -c %d:%i:%u:%g:%a:%s:%h "+path+"'")
        lines=meta.splitlines()
        need(len(lines)==2 and lines[0]==path,"INSTALLED_REGULAR_PATH")
        fields=lines[1].split(":")
        need(len(fields)==7 and all(re.fullmatch("[0-9]+",x) for x in fields)
             and int(fields[5])==size and fields[6]=="1","INSTALLED_SIZE")
        return tuple(fields)

    def installed(self,profile):
        observed=[]
        for pkg,size,digest,cert in profile:
            self.offline()
            uid=self.uid(pkg)
            path=self.path(pkg)
            first=self.installed_stat(path,size)
            self.owner()
            raw,_=bounded(self.base+["exec-out","head","-c",str(size+1),path],
                          timeout=45,cap=size,errcap=8192)
            need(len(raw)==size and hashlib.sha256(raw).hexdigest()==digest,"INSTALLED_DIGEST")
            need(self.installed_stat(path,size)==first and self.path(pkg)==path
                 and self.uid(pkg)==uid,"INSTALLED_IDENTITY_DRIFT")
            observed.append((pkg,uid,path,first,digest))
        self.absent(PACKAGE+".next")
        self.absent(PACKAGE+".next.test")
        need(self.shell("pm","list","instrumentation",PACKAGE)==
             "instrumentation:"+RUNNER+" (target="+PACKAGE+")","INSTALLED_RUNNER")
        return tuple(observed)

def parse_instrument(raw,method):
    """Actual AndroidJUnitRunner status, no custom marker from fixture."""
    need(method in METHODS,"TEST_METHOD")
    lines=raw.decode("utf-8","strict").replace("\r\n","\n").splitlines()
    bundle={}; result={}; state="before"; terminal=[]; oks=0
    in_stream=False
    for line in lines:
        # A contradictory failure token is fatal even within a stream/status
        # payload that would otherwise take the structured-prefix branch.
        if any(token in line.lower() for token in
               ("instrumentation_failed:","instrumentation_aborted:","failures!!!",
                "test run failed","process crashed","shortmsg=","longmsg=")):
            raise Hold("INSTRUMENT_CONTRADICTION")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            need(not terminal and state!="passed","INSTRUMENT_EXTRA_STATUS")
            key,sep,val=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            need(sep and key not in bundle and key in
                 {"class","test","numtests","current","id","stream"},"INSTRUMENT_STATUS_KEY")
            bundle[key]=val
            in_stream=key=="stream"
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=line.removeprefix("INSTRUMENTATION_STATUS_CODE: ")
            need(not terminal and code in ("1","0") and bundle.get("class")==CLASS
                 and bundle.get("test")==method and bundle.get("numtests")=="1"
                 and bundle.get("current")=="1" and
                 bundle.get("id")=="AndroidJUnitRunner","INSTRUMENT_STATUS_ID_OR_FAILURE")
            need((code=="1" and state=="before") or (code=="0" and state=="running"),
                 "INSTRUMENT_STATUS_ORDER")
            state="running" if code=="1" else "passed"
            bundle={};in_stream=False
        elif line.startswith("INSTRUMENTATION_RESULT: "):
            key,sep,val=line.removeprefix("INSTRUMENTATION_RESULT: ").partition("=")
            need(not terminal and state=="passed" and sep and key=="stream"
                 and key not in result,"INSTRUMENT_RESULT")
            result[key]=val
            in_stream=True
        elif line.startswith("INSTRUMENTATION_CODE: "):
            need(state=="passed" and not bundle and set(result)=={"stream"}
                 and not terminal and line=="INSTRUMENTATION_CODE: -1","INSTRUMENT_FINAL_CODE")
            terminal.append("-1");in_stream=False
        elif line=="OK (1 test)":
            need(state=="passed" and in_stream and not terminal,"INSTRUMENT_OK_ORDER")
            oks+=1
        elif line.startswith("INSTRUMENTATION_"):
            raise Hold("INSTRUMENT_UNEXPECTED_LINE")
        elif line:
            # Runner stream continuation (e.g. test progress, Time:), never used as PASS.
            need(in_stream and not terminal,"INSTRUMENT_LINE")
    need(state=="passed" and not bundle and terminal==["-1"] and oks==1,"INSTRUMENT_COMPLETION")

def runtime(root):
    root_now(root)
    profile_file=root/"apk-profile.json"
    s=regular(profile_file,8192)
    fd=os.open(profile_file,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
    with os.fdopen(fd,"rb") as f:
        need(file_id(os.fstat(f.fileno()))==file_id(s),"PROFILE_ID")
        raw=f.read(s.st_size+1)
        need(len(raw)==s.st_size and file_id(os.fstat(f.fileno()))==file_id(s)
             and file_id(profile_file.lstat())==file_id(s),"PROFILE_ID")
    profile=json.loads(raw)
    need(profile==apk_profile(),"APK_BUILD_PROFILE_DRIFT")
    guest=Owned()
    guest.establish()
    for pkg in ABSENCE_FILTERS:
        guest.absent(pkg)
    for n,(pkg,size,digest,cert) in enumerate(profile):
        need(file_hash(APK_PATHS[n],APK_LIMIT)==(size,digest),"APK_BEFORE_INSTALL")
        guest.offline();guest.owner()
        args=guest.base+["install"]+([] if n==0 else ["-t"])+[str(APK_PATHS[n])]
        out=text(args,timeout=60)
        need(out.splitlines() in (["Success"],["Performing Streamed Install","Success"]),"INSTALL_RESULT")
    witness=guest.installed(profile)
    receipt("INSTALLED_PAIR_EXACT=PASS")
    for method in METHODS:
        root_now(root)
        need(guest.installed(profile)==witness,"PAIR_BEFORE_TEST_DRIFT")
        guest.offline();guest.owner()
        command=guest.base+["shell","am","instrument","-w","-r","-e","class",
             CLASS+"#"+method,"-e","disposableEmulator","true","-e","stocktakeBarcodeCombinedQaOnly","true",RUNNER]
        raw,err=bounded(command,timeout=600,cap=262144,errcap=8192)
        # adb errors/warnings are not fabricated into success; empty stderr expected.
        need(not err.strip(),"INSTRUMENT_STDERR")
        parse_instrument(raw,method)
        receipt("TEST="+CLASS+"#"+method+";START=1;PASS=0;FINAL=-1;EXIT=0;ZERO_SKIP")
        need(guest.installed(profile)==witness,"PAIR_AFTER_TEST_DRIFT")
    guest.offline()
    need(guest.installed(profile)==witness,"PAIR_TERMINAL_DRIFT")
    receipt("ONE_EXACT_COMBINED_METHOD=1/1;ZERO_SKIP")
    receipt("SYNTHETIC_LOGICAL_SCHEMA_PREFS_PER_PHASE_AND_EXACT_LANGUAGE_DELTA=PASS")
    receipt("COMBINED_REAL_ROUTE_ZH_EN_NORMAL_PROFILE_NO_SCAN_LOOKUP_PROVIDER=PASS")
    root_now(root)
    receipt("TERMINAL_IDENTITY_OFFLINE=PASS")

def fixture(method):
    prefix=("INSTRUMENTATION_STATUS: class="+CLASS+"\n"
            "INSTRUMENTATION_STATUS: current=1\n"
            "INSTRUMENTATION_STATUS: id=AndroidJUnitRunner\n"
            "INSTRUMENTATION_STATUS: numtests=1\n"
            "INSTRUMENTATION_STATUS: stream=\n"
            "INSTRUMENTATION_STATUS: test="+method+"\n")
    start=prefix.replace("stream=\n","stream=\n"+CLASS+":\n")
    done=prefix.replace("stream=\n","stream=.\n")
    return (start+"INSTRUMENTATION_STATUS_CODE: 1\n"+done+
            "INSTRUMENTATION_STATUS_CODE: 0\nINSTRUMENTATION_RESULT: stream=\n"
            "Time: 1.2\n\nOK (1 test)\n\nINSTRUMENTATION_CODE: -1\n").encode()

def self_test():
    # Closed exact absence semantics at the real owned-method boundary.
    # Synthetic fake owner and bounded replies only; no ADB or device.
    import contextlib,io
    class FakeOwned:
        base=["/fixture/adb","-s",SERIAL]
        def owner(self): pass
        def offline(self): pass
    saved=globals()["bounded"]
    try:
        for pkg in ABSENCE_FILTERS:
            for raw,err,success in ((b"",b"",True),(b"\n",b"",False),
                                    (b"\r\n",b"",False),(b" ",b"",False),
                                    (("package:"+pkg+"\n").encode(),b"",False),
                                    (b"Error",b"",False),(b"",b"warning",False)):
                def reply(argv,**kw):
                    need(argv==FakeOwned.base+["shell","pm","list","packages","-u",pkg]
                         and kw=={"timeout":15,"cap":65536,"errcap":65536},"PACKAGE_FIXTURE_ARGV")
                    return raw,err
                globals()["bounded"]=reply
                try:
                    with contextlib.redirect_stdout(io.StringIO()):
                        Owned.absent(FakeOwned(),pkg)
                except Hold:
                    need(not success,"PACKAGE_FIXTURE_FALSE_HOLD")
                else:
                    need(success,"PACKAGE_FIXTURE_FALSE_PASS")
    finally:
        globals()["bounded"]=saved
    receipt("STRICT_PACKAGE_ABSENCE_FIXTURES=PASS")
    for method in METHODS:
        raw=fixture(method)
        parse_instrument(raw,method)
        for bad in (
            raw.replace(b"STATUS_CODE: 0",b"STATUS_CODE: -3"),
            raw.replace(b"STATUS_CODE: 0",b"STATUS_CODE: -2"),
            raw.replace(b"STATUS_CODE: 0",b"STATUS_CODE: -1"),
            raw.replace(b"STATUS_CODE: 0",b"STATUS_CODE: 1"),
            raw.replace(method.encode(),b"other"),
            raw.replace(b"INSTRUMENTATION_STATUS: current=1\n",b""),
            raw.replace(b"INSTRUMENTATION_STATUS: current=1\n",b"INSTRUMENTATION_STATUS: current=1\nINSTRUMENTATION_STATUS: current=1\n"),
            raw.replace(b"INSTRUMENTATION_RESULT: stream=",b"INSTRUMENTATION_RESULT: shortMsg=crash"),
            raw.replace(b"INSTRUMENTATION_CODE: -1",b"INSTRUMENTATION_CODE: 0"),
            raw.replace(b"OK (1 test)",b"OK (2 tests)"),
            raw+b"INSTRUMENTATION_CODE: -1\n",
            raw+b"INSTRUMENTATION_FAILED: failed\n",
            raw.replace(b"STATUS_CODE: 0",b"STATUS_CODE: -4"),
            raw.replace(b"INSTRUMENTATION_RESULT: stream=",b"INSTRUMENTATION_RESULT: longMsg=failure"),
            raw.replace(b"INSTRUMENTATION_RESULT: stream=",b"INSTRUMENTATION_RESULT: stream=FAILURES!!!"),
            raw.replace(b"INSTRUMENTATION_STATUS: stream=.",b"INSTRUMENTATION_STATUS: stream=Process crashed"),
            raw.replace(b"Time: 1.2",b"Test run failed")):
            try: parse_instrument(bad,method)
            except Hold: pass
            else: raise Hold("PARSER_NEGATIVE_ACCEPTED")
    for value in ("",SERIAL+"\tdevice\n","List of devices attached\nbad row extra"):
        try: adb_rows(value)
        except Hold: pass
        else: raise Hold("ADB_NEGATIVE_ACCEPTED")
    need(adb_rows("List of devices attached\n"+SERIAL+"\tdevice")==[[SERIAL,"device"]],"ADB_FIXTURE")
    need(bounded([sys.executable,"-c","print('ok')"],cap=3)[0]==b"ok\n","BOUNDARY_FIXTURE")
    for source,timeout,cap,errcap in (
        ("print('x'*40)",5,8,8),("import sys;sys.stderr.write('x'*40)",5,8,8),
        ("import sys;sys.exit(42)",5,8,8),("import time;time.sleep(3)",0.1,8,8)):
        try: bounded([sys.executable,"-c",source],timeout=timeout,cap=cap,errcap=errcap)
        except CleanupHold: raise
        except Hold: pass
        else: raise Hold("COMMAND_NEGATIVE_ACCEPTED")
    # Directly exercise a fast-exiting leader whose same-session child inherits
    # the pipes; no poll/reap may discard its group capability before cleanup.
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
        elif phase in ("--build","--runtime") and len(sys.argv)==3:
            root=Path(sys.argv[2])
            need(root.is_absolute() and root.resolve(strict=True)==root and root.is_dir()
                 and not root.is_symlink() and stat.S_IMODE(root.stat().st_mode)==0o700
                 and root.stat().st_uid==os.getuid(),"PRIVATE_ROOT")
            (build if phase=="--build" else runtime)(root)
        else: raise Hold("ARGUMENTS")
    except CleanupHold as e:
        receipt("HOLD="+str(e));sys.exit(3)
    except Hold as e:
        receipt("HOLD="+str(e));sys.exit(2)
    except (OSError,ValueError,KeyError,IndexError,ET.ParseError,subprocess.SubprocessError):
        receipt("HOLD=COMMAND_OR_PARSE_"+phase.replace("--","").upper());sys.exit(2)
