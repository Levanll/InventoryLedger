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

adb,serial,avd,api,pid,start_identity=sys.argv[1:]
base=[adb,"-s",serial]
identity="cn.levanll.inventory.domain.AndroidOriginalUpdatePreferenceStoreTest"
runner="cn.levanll.inventory.test/androidx.test.runner.AndroidJUnitRunner"
model,fingerprint={
    "24":("Android SDK built for x86_64","Android/sdk_google_phone_x86_64/generic_x86_64:7.0/NYC/6696031:userdebug/dev-keys"),
    "34":("sdk_gphone64_x86_64","google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"),
}[api]
cases=[
    ("actualPrivateLegacyTypesCommitAndSingleProcessOwner",[
        "PREFS_PREFLIGHT","MALFORMED_UNCHANGED","MISSING_DENIED_NO_WORK",
        "TRUE_RESERVE_THROTTLE_MANUAL","REVOKE_DRAIN_EXACT","TERMINAL_SENTINEL_NO_DB"]),
    ("failedNativeAdapterCommitMayChangeRawButNeverAuthorizes",[
        "FAKE_PREFLIGHT","FAILED_COMMIT_RAW_TRUE_BLOCKED","FAKE_NO_DB"]),
]

def require(ok,code):
    if not ok: raise SystemExit(code)

def bounded(command,cap=1048576):
    p=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=20)
    require(p.returncode==0 and len(p.stdout)<=cap and len(p.stderr)<=cap,"QA_PREFS_OWNED_QUERY")
    return p.stdout.decode("utf-8","strict").strip()

def shell(*args): return bounded(base+["shell",*args])
def owned_offline():
    raw=Path("/proc",pid,"stat").read_text()
    fields=raw.rsplit(")",1)[1].split()
    require(raw.startswith(pid+" (") and len(fields)>=20 and fields[19]==start_identity and fields[0]!="Z","QA_PREFS_PROCESS")
    require([x.split() for x in bounded([adb,"devices"],8192).splitlines()[1:] if x.strip()]==[[serial,"device"]],"QA_PREFS_DEVICE")
    require(bounded(base+["emu","avd","name"],8192).splitlines()==[avd,"OK"],"QA_PREFS_AVD")
    require(shell("getprop","ro.build.fingerprint")==fingerprint and shell("getprop","ro.build.version.sdk")==api
            and shell("getprop","ro.hardware")=="ranchu" and shell("getprop","ro.product.model")==model
            and shell("getprop","ro.build.type")=="userdebug","QA_PREFS_IDENTITY")
    require(shell("settings","get","global","mobile_data")=="0","QA_PREFS_MOBILE")
    if api=="34":
        require(shell("settings","get","global","airplane_mode_on")=="1" and
                "Wifi is disabled" in shell("cmd","wifi","status"),"QA_PREFS_WIFI_AIRPLANE")
    else:
        require(shell("settings","get","global","wifi_on")=="0","QA_PREFS_WIFI")
    require("Active default network: none" in [x.strip() for x in shell("dumpsys","connectivity").splitlines()],"QA_PREFS_DEFAULT_NETWORK")

require(serial=="emulator-5562" and api=="34","QA_PREFS_API")
require(re.fullmatch("[1-9][0-9]*",pid) and re.fullmatch("[0-9]+",start_identity),"QA_PREFS_PROCESS_ARGS")

def run_case(method,markers):
    owned_offline()
    remote=["am","instrument","-w","-r","-e","class",identity+"#"+method]
    arguments={"qaFixture":"synthetic-original-update-pref"}
    for key,value in arguments.items(): remote.extend(("-e",key,value))
    remote.append(runner)
    proc=subprocess.Popen(base+["shell",shlex.join(remote)],stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
    selector=selectors.DefaultSelector()
    bundle={};state="before";seen=[];terminal=[];ok_count=0;size=0;pending=b""
    deadline=time.monotonic()+120

    def handle(raw):
        nonlocal bundle,state,ok_count
        line=raw.decode("utf-8","strict").rstrip("\r")
        if line.startswith(("INSTRUMENTATION_FAILED:","INSTRUMENTATION_ABORTED:",
                            "INSTRUMENTATION_RESULT: shortMsg=","INSTRUMENTATION_RESULT: longMsg=")):
            raise SystemExit("QA_PREFS_INSTRUMENT_ABORTED")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(sep and key not in bundle,"QA_PREFS_BUNDLE");bundle[key]=value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=line.rsplit(" ",1)[-1]
            if code=="2":
                require(state=="running" and set(bundle)=={"original_native_prefs"},"QA_PREFS_MARKER_BUNDLE")
                marker=bundle["original_native_prefs"]
                require(len(seen)<len(markers) and marker==markers[len(seen)],"QA_PREFS_MARKER_ORDER")
                seen.append(marker);print(f"QA_PREFS_STAGE={api};{method};{marker}",flush=True)
            else:
                require(code in ("1","0") and bundle.get("class")==identity and bundle.get("test")==method
                        and bundle.get("numtests")=="1" and bundle.get("current")=="1","QA_PREFS_TEST_IDENTITY_OR_FAILURE")
                if code=="1":
                    require(state=="before","QA_PREFS_DUPLICATE_START");state="running"
                else:
                    require(state=="running" and seen==markers,"QA_PREFS_INCOMPLETE_PASS");state="passed"
                print(f"QA_PREFS_TEST_STATUS={api};{identity}#{method}:{code}",flush=True)
            bundle={}
        elif line.startswith("INSTRUMENTATION_CODE: "):
            require(state=="ok" and not terminal and line.rsplit(" ",1)[-1]=="-1","QA_PREFS_TERMINAL_ORDER")
            terminal.append("-1")
            state="terminal"
        elif line=="OK (1 test)":
            require(state=="passed" and ok_count==0,"QA_PREFS_OK_ORDER")
            ok_count+=1
            state="ok"
    try:
        selector.register(proc.stdout,selectors.EVENT_READ)
        while True:
            remaining=deadline-time.monotonic()
            require(remaining>0,"QA_PREFS_WATCHDOG")
            if not selector.select(min(remaining,1.0)): continue
            chunk=os.read(proc.stdout.fileno(),8192)
            if not chunk: break
            size+=len(chunk);require(size<=262144,"QA_PREFS_STATUS_LIMIT")
            pending+=chunk
            while b"\n" in pending:
                line,pending=pending.split(b"\n",1);handle(line)
        if pending: handle(pending)
        require(proc.wait(timeout=max(.01,deadline-time.monotonic()))==0,"QA_PREFS_EXIT")
    finally:
        selector.close()
        if proc.poll() is None:
            proc.terminate()
            try: proc.wait(timeout=5)
            except subprocess.TimeoutExpired: raise SystemExit("QA_PREFS_HOST_CLIENT_UNCONFIRMED") from None
        proc.stdout.close()
    require(not bundle and state=="terminal" and terminal==["-1"] and ok_count==1 and seen==markers,"QA_PREFS_COMPLETION")
    owned_offline()
    print(f"QA_PREFS_METHOD={api};{method};PASS;zero skipped",flush=True)

for method,markers in cases:
    run_case(method,markers)
print(f"QA_PREFS_RUNTIME={api};2 exact methods;zero skipped",flush=True)
