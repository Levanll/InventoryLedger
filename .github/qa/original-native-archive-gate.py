#!/usr/bin/env python3
"""Strict ordered six-method D4 actual native QA receipt, no raw device logs."""
import json
import os
import re
import selectors
import shlex
import subprocess
import sys
import time
from pathlib import Path

adb,serial,avd,api,oracle_file=sys.argv[1:]
base=[adb,"-s",serial]
identity="cn.levanll.inventory.domain.OriginalNativeArchiveDeviceTest"
runner="cn.levanll.inventory.test/androidx.test.runner.AndroidJUnitRunner"
model,fingerprint={
    "24":("Android SDK built for x86_64","Android/sdk_google_phone_x86_64/generic_x86_64:7.0/NYC/6696031:userdebug/dev-keys"),
    "34":("sdk_gphone64_x86_64","google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"),
}[api]
terminal_marker="TERMINAL_NO_INSTALL_NO_DB"
cases=[
    ("fullSigningFlagPositiveAndSameLengthTamperedNegative",[
        "IDENTITY","VALID_SIGNING_FLAG_DEBUG_PIN_REJECTED","TAMPER_METADATA_ONLY_VALID",
        "TAMPER_SIGNING_FLAG_REJECTED",terminal_marker]),
    ("exclusiveSealedFdAndForeignPathReplacementRefused",[
        "IDENTITY","FOREIGN_PATH_NOT_READ_OR_DELETED",terminal_marker]),
    ("nativeCloseFailureNeverRetriesOrDeletesUncertainObject",[
        "IDENTITY",*[f"CLOSE_UNCERTAIN_{p}" for p in ("INITIAL","WRITER","SEAL","READ","PM","ANCHOR")],
        "ABANDONMENT_TERMINAL_PRIORITY",terminal_marker]),
    ("unlinkedObjectAnchorPreventsPathInodeReuseAndForeignCleanup",[
        "IDENTITY","ANCHOR_UNLINK_REPLACEMENT_REFUSED",terminal_marker]),
    ("activeOperationsRefuseDiscardAndEarlyIdentityFailureAbandonsBothFds",[
        "IDENTITY","ACTIVE_DISCARD_REFUSED","EARLY_IDENTITY_BOTH_FDS_ABANDONED_NO_UNLINK",terminal_marker]),
    ("staleAndForgedReceiptCannotReadOrDeleteCurrentOwnedObject",[
        "IDENTITY","STALE_AND_FORGED_REFUSED",terminal_marker]),
]

def require(ok,code):
    if not ok: raise SystemExit(code)

def bounded(command,cap=1048576):
    p=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=20)
    require(p.returncode==0 and len(p.stdout)<=cap and len(p.stderr)<=cap,"QA_D4_OWNED_QUERY")
    return p.stdout.decode("utf-8","strict").strip()

def shell(*args): return bounded(base+["shell",*args])
def owned_offline():
    require([x.split() for x in bounded([adb,"devices"],8192).splitlines()[1:] if x.strip()]==[[serial,"device"]],"QA_D4_DEVICE")
    require(bounded(base+["emu","avd","name"],8192).splitlines()==[avd,"OK"],"QA_D4_AVD")
    require(shell("getprop","ro.build.fingerprint")==fingerprint and shell("getprop","ro.build.version.sdk")==api
            and shell("getprop","ro.hardware")=="ranchu" and shell("getprop","ro.product.model")==model
            and shell("getprop","ro.build.type")=="userdebug","QA_D4_IDENTITY")
    require(shell("settings","get","global","mobile_data")=="0","QA_D4_MOBILE")
    if api=="34":
        require(shell("settings","get","global","airplane_mode_on")=="1" and
                "Wifi is disabled" in shell("cmd","wifi","status"),"QA_D4_WIFI_AIRPLANE")
    else:
        require(shell("settings","get","global","wifi_on")=="0","QA_D4_WIFI")
    require("Active default network: none" in [x.strip() for x in shell("dumpsys","connectivity").splitlines()],"QA_D4_DEFAULT_NETWORK")

p=Path(oracle_file)
require(p.is_file() and not p.is_symlink() and p.stat().st_size<=4096,"QA_D4_ORACLE_FILE")
oracle=json.loads(p.read_text("utf-8"))
require(set(oracle)=={"appBytes","appSha256","debugCert","tamperedSha256","tamperPatch","oracle"},"QA_D4_ORACLE_KEYS")
require(oracle["oracle"]=="ZIP_STORED_CRC_VALID_APKSIGNER_DIGEST_REJECTED","QA_D4_ORACLE")
require(all(isinstance(oracle[k],str) and re.fullmatch("[0-9a-f]{64}",oracle[k]) for k in ("appSha256","debugCert","tamperedSha256")),"QA_D4_ORACLE_HASH")
require(oracle["appSha256"]!=oracle["tamperedSha256"] and oracle["debugCert"]!="8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","QA_D4_ORACLE_IDENTITY")
require(re.fullmatch("[1-9][0-9]{0,8}",oracle["appBytes"]) and 1<=int(oracle["appBytes"])<=64*1024*1024,"QA_D4_ORACLE_SIZE")
require(re.fullmatch(r"[1-9][0-9]{0,8}:[0-9]{1,3}:[0-9]{1,3}(?:,[1-9][0-9]{0,8}:[0-9]{1,3}:[0-9]{1,3}){1,8}",oracle["tamperPatch"]),"QA_D4_ORACLE_PATCH")
patch=[tuple(map(int,x.split(":"))) for x in oracle["tamperPatch"].split(",")]
require(all(0<p<int(oracle["appBytes"]) and 0<=a<=255 and 0<=b<=255 and a!=b for p,a,b in patch)
        and all(a[0]<b[0] for a,b in zip(patch,patch[1:])),"QA_D4_ORACLE_PATCH_RANGE")
require(serial=="emulator-5562" and api in ("24","34"),"QA_D4_API")
print(f"QA_D4_TAMPER_ORACLE={oracle['tamperedSha256']};{len(patch)};CRC_VALID_DIGEST_REJECTED",flush=True)

def run_case(method,markers):
    owned_offline()
    remote=["am","instrument","-w","-r","-e","class",identity+"#"+method]
    arguments={"expectedApi":api,"expectedModel":model,"expectedHardware":"ranchu","expectedFingerprint":fingerprint,
               **{k:oracle[k] for k in ("appBytes","appSha256","debugCert","tamperedSha256","tamperPatch")}}
    for key,value in arguments.items(): remote.extend(("-e",key,value))
    remote.append(runner)
    proc=subprocess.Popen(base+["shell",shlex.join(remote)],stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
    selector=selectors.DefaultSelector()
    bundle={};state="before";seen=[];terminal=[];ok_count=0;size=0;pending=b""
    deadline=time.monotonic()+300

    def handle(raw):
        nonlocal bundle,state,ok_count
        line=raw.decode("utf-8","strict").rstrip("\r")
        if line.startswith(("INSTRUMENTATION_FAILED:","INSTRUMENTATION_ABORTED:",
                            "INSTRUMENTATION_RESULT: shortMsg=","INSTRUMENTATION_RESULT: longMsg=")):
            raise SystemExit("QA_D4_INSTRUMENT_ABORTED")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(sep and key not in bundle,"QA_D4_BUNDLE");bundle[key]=value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=line.rsplit(" ",1)[-1]
            if code=="2":
                require(state=="running" and set(bundle)=={"original_native_archive"},"QA_D4_MARKER_BUNDLE")
                marker=bundle["original_native_archive"]
                require(len(seen)<len(markers) and marker==markers[len(seen)],"QA_D4_MARKER_ORDER")
                seen.append(marker);print(f"QA_D4_STAGE={api};{method};{marker}",flush=True)
            else:
                require(code in ("1","0") and bundle.get("class")==identity and bundle.get("test")==method
                        and bundle.get("numtests")=="1" and bundle.get("current")=="1","QA_D4_TEST_IDENTITY_OR_FAILURE")
                if code=="1":
                    require(state=="before","QA_D4_DUPLICATE_START");state="running"
                else:
                    require(state=="running" and seen==markers,"QA_D4_INCOMPLETE_PASS");state="passed"
                print(f"QA_D4_TEST_STATUS={api};{identity}#{method}:{code}",flush=True)
            bundle={}
        elif line.startswith("INSTRUMENTATION_CODE: "):
            terminal.append(line.rsplit(" ",1)[-1])
        elif line=="OK (1 test)":
            ok_count+=1
    try:
        selector.register(proc.stdout,selectors.EVENT_READ)
        while True:
            remaining=deadline-time.monotonic()
            require(remaining>0,"QA_D4_WATCHDOG")
            if not selector.select(min(remaining,1.0)): continue
            chunk=os.read(proc.stdout.fileno(),8192)
            if not chunk: break
            size+=len(chunk);require(size<=262144,"QA_D4_STATUS_LIMIT")
            pending+=chunk
            while b"\n" in pending:
                line,pending=pending.split(b"\n",1);handle(line)
        if pending: handle(pending)
        require(proc.wait(timeout=max(.01,deadline-time.monotonic()))==0,"QA_D4_EXIT")
    finally:
        selector.close()
        if proc.poll() is None:
            proc.terminate()
            try: proc.wait(timeout=5)
            except subprocess.TimeoutExpired: raise SystemExit("QA_D4_HOST_CLIENT_UNCONFIRMED") from None
        proc.stdout.close()
    require(not bundle and state=="passed" and terminal==["-1"] and ok_count==1 and seen==markers,"QA_D4_COMPLETION")
    owned_offline()
    print(f"QA_D4_METHOD={api};{method};PASS;zero skipped",flush=True)

for method,markers in cases:
    run_case(method,markers)
print(f"QA_D4_RUNTIME={api};6 exact methods;zero skipped",flush=True)
