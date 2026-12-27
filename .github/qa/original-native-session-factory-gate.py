#!/usr/bin/env python3
"""Strict ordered two-method native precommit/factory QA receipt, no raw device logs."""
import json
import os
import re
import selectors
import shlex
import subprocess
import sys
import time
from pathlib import Path

adb,serial,avd,api,pid,start_identity,app_sha,app_bytes,debug_signer=sys.argv[1:]
base=[adb,"-s",serial]
identity="cn.levanll.inventory.domain.AndroidOriginalSessionAndFactoryDeviceTest"
runner="cn.levanll.inventory.test/androidx.test.runner.AndroidJUnitRunner"
model,fingerprint={
    "24":("Android SDK built for x86_64","Android/sdk_google_phone_x86_64/generic_x86_64:7.0/NYC/6696031:userdebug/dev-keys"),
    "34":("sdk_gphone64_x86_64","google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"),
}[api]
cases=[
    ("actualNativeSessionBytesFsyncReadbackAbandonOnly",[
        "IDENTITY_NO_DB","SESSION_EXACT_FSYNC_READBACK",
        ("ABANDON_INITIAL_ABSENT","ABANDON_INITIAL_PRESENT"),
        "ABANDON_ONCE_ACTIVE_ABSENCE_NO_COMMIT"]),
    ("actualFactoryCreatesDistinctWiresAndQuarantinesCleanupUncertainty",[
        "IDENTITY_NO_DB","TWO_DISTINCT_WIRES_CLOSED",
        "FACTORY_CLEANUP_QUARANTINE_DISABLE_NO_NETWORK"]),
]

def require(ok,code):
    if not ok: raise SystemExit(code)

def bounded(command,cap=1048576):
    p=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=20)
    require(p.returncode==0 and len(p.stdout)<=cap and len(p.stderr)<=cap,"QA_SESSION_FACTORY_OWNED_QUERY")
    return p.stdout.decode("utf-8","strict").strip()

def shell(*args): return bounded(base+["shell",*args])
def owned_offline():
    raw=Path("/proc",pid,"stat").read_text()
    fields=raw.rsplit(")",1)[1].split()
    require(raw.startswith(pid+" (") and len(fields)>=20 and fields[19]==start_identity and fields[0]!="Z","QA_SESSION_FACTORY_PROCESS")
    require([x.split() for x in bounded([adb,"devices"],8192).splitlines()[1:] if x.strip()]==[[serial,"device"]],"QA_SESSION_FACTORY_DEVICE")
    require(bounded(base+["emu","avd","name"],8192).splitlines()==[avd,"OK"],"QA_SESSION_FACTORY_AVD")
    require(shell("getprop","ro.build.fingerprint")==fingerprint and shell("getprop","ro.build.version.sdk")==api
            and shell("getprop","ro.hardware")=="ranchu" and shell("getprop","ro.product.model")==model
            and shell("getprop","ro.build.type")=="userdebug","QA_SESSION_FACTORY_IDENTITY")
    require(shell("settings","get","global","mobile_data")=="0","QA_SESSION_FACTORY_MOBILE")
    if api=="34":
        require(shell("settings","get","global","airplane_mode_on")=="1" and
                "Wifi is disabled" in shell("cmd","wifi","status"),"QA_SESSION_FACTORY_WIFI_AIRPLANE")
    else:
        require(shell("settings","get","global","wifi_on")=="0","QA_SESSION_FACTORY_WIFI")
    require("Active default network: none" in [x.strip() for x in shell("dumpsys","connectivity").splitlines()],"QA_SESSION_FACTORY_DEFAULT_NETWORK")

require(serial=="emulator-5562" and api=="34","QA_SESSION_FACTORY_API")
require(re.fullmatch("[1-9][0-9]*",pid) and re.fullmatch("[0-9]+",start_identity),"QA_SESSION_FACTORY_PROCESS_ARGS")

require(re.fullmatch("[0-9a-f]{64}",app_sha) and re.fullmatch("[1-9][0-9]{0,8}",app_bytes)
        and re.fullmatch("[0-9a-f]{64}",debug_signer)
        and debug_signer!="8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","QA_SESSION_FACTORY_APK_ARGS")

def run_case(method,markers):
    owned_offline()
    remote=["am","instrument","-w","-r","-e","class",identity+"#"+method]
    arguments={"qaFixture":"synthetic-original-session-factory","appSha256":app_sha,
               "appBytes":app_bytes,"debugSigner":debug_signer}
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
            raise SystemExit("QA_SESSION_FACTORY_INSTRUMENT_ABORTED")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(sep and key not in bundle,"QA_SESSION_FACTORY_BUNDLE");bundle[key]=value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=line.rsplit(" ",1)[-1]
            if code=="2":
                require(state=="running" and set(bundle)=={"original_session_factory"},"QA_SESSION_FACTORY_MARKER_BUNDLE")
                marker=bundle["original_session_factory"]
                require(len(seen)<len(markers),"QA_SESSION_FACTORY_MARKER_ORDER")
                expected=markers[len(seen)]
                require((marker in expected) if isinstance(expected,tuple) else marker==expected,
                        "QA_SESSION_FACTORY_MARKER_ORDER")
                seen.append(marker);print(f"QA_SESSION_FACTORY_STAGE={api};{method};{marker}",flush=True)
            else:
                require(code in ("1","0") and bundle.get("class")==identity and bundle.get("test")==method
                        and bundle.get("numtests")=="1" and bundle.get("current")=="1","QA_SESSION_FACTORY_TEST_IDENTITY_OR_FAILURE")
                if code=="1":
                    require(state=="before","QA_SESSION_FACTORY_DUPLICATE_START");state="running"
                else:
                    require(state=="running" and len(seen)==len(markers),"QA_SESSION_FACTORY_INCOMPLETE_PASS");state="passed"
                print(f"QA_SESSION_FACTORY_TEST_STATUS={api};{identity}#{method}:{code}",flush=True)
            bundle={}
        elif line.startswith("INSTRUMENTATION_CODE: "):
            require(state=="ok" and not terminal and line.rsplit(" ",1)[-1]=="-1","QA_SESSION_FACTORY_TERMINAL_ORDER")
            terminal.append("-1")
            state="terminal"
        elif line=="OK (1 test)":
            require(state=="passed" and ok_count==0,"QA_SESSION_FACTORY_OK_ORDER")
            ok_count+=1
            state="ok"
    try:
        selector.register(proc.stdout,selectors.EVENT_READ)
        while True:
            remaining=deadline-time.monotonic()
            require(remaining>0,"QA_SESSION_FACTORY_WATCHDOG")
            if not selector.select(min(remaining,1.0)): continue
            chunk=os.read(proc.stdout.fileno(),8192)
            if not chunk: break
            size+=len(chunk);require(size<=262144,"QA_SESSION_FACTORY_STATUS_LIMIT")
            pending+=chunk
            while b"\n" in pending:
                line,pending=pending.split(b"\n",1);handle(line)
        if pending: handle(pending)
        require(proc.wait(timeout=max(.01,deadline-time.monotonic()))==0,"QA_SESSION_FACTORY_EXIT")
    finally:
        selector.close()
        if proc.poll() is None:
            proc.terminate()
            try: proc.wait(timeout=5)
            except subprocess.TimeoutExpired: raise SystemExit("QA_SESSION_FACTORY_HOST_CLIENT_UNCONFIRMED") from None
        proc.stdout.close()
    require(not bundle and state=="terminal" and terminal==["-1"] and ok_count==1 and len(seen)==len(markers),"QA_SESSION_FACTORY_COMPLETION")
    owned_offline()
    print(f"QA_SESSION_FACTORY_METHOD={api};{method};PASS;zero skipped",flush=True)

for method,markers in cases:
    run_case(method,markers)
print(f"QA_SESSION_FACTORY_RUNTIME={api};2 exact methods;zero skipped",flush=True)
