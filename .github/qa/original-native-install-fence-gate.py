#!/usr/bin/env python3
"""Strict ordered two-method native durable marker QA receipt, no raw device logs."""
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
identity="cn.levanll.inventory.domain.AndroidOriginalInstallFenceDeviceTest"
runner="cn.levanll.inventory.test/androidx.test.runner.AndroidJUnitRunner"
model,fingerprint={
    "24":("Android SDK built for x86_64","Android/sdk_google_phone_x86_64/generic_x86_64:7.0/NYC/6696031:userdebug/dev-keys"),
    "34":("sdk_gphone64_x86_64","google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"),
}[api]
cases=[
    ("actualDurableMarkerAppendAndExactOwnerClose",[
        "IDENTITY_NO_DB_NO_SESSION","ROOT_VERIFIED_ANCESTOR_ALIAS","PID","CREATING_EXACT","SYNTHETIC_CREATED_EXACT_FOREIGN_REFUSED",
        "SYNTHETIC_SOURCE_RETIRED_EXACT","SYNTHETIC_COMMIT_RESERVED_EXACT","EXACT_CLOSE_MARKER_RETAINED_NO_SESSION"]),
    ("actualNewInvocationObservesDurableReservedMarkerWithoutMutation",[
        "IDENTITY_NO_DB_NO_SESSION","ROOT_VERIFIED_ANCESTOR_ALIAS","PID","NEW_INVOCATION_PRESENT_BEGIN_REFUSED_STICKY_NO_SESSION"]),
]

def require(ok,code):
    if not ok: raise SystemExit(code)

def bounded(command,cap=1048576):
    p=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=20)
    require(p.returncode==0 and len(p.stdout)<=cap and len(p.stderr)<=cap,"QA_INSTALL_FENCE_OWNED_QUERY")
    return p.stdout.decode("utf-8","strict").strip()

def shell(*args): return bounded(base+["shell",*args])
def owned_offline():
    raw=Path("/proc",pid,"stat").read_text()
    fields=raw.rsplit(")",1)[1].split()
    require(raw.startswith(pid+" (") and len(fields)>=20 and fields[19]==start_identity and fields[0]!="Z","QA_INSTALL_FENCE_PROCESS")
    require([x.split() for x in bounded([adb,"devices"],8192).splitlines()[1:] if x.strip()]==[[serial,"device"]],"QA_INSTALL_FENCE_DEVICE")
    require(bounded(base+["emu","avd","name"],8192).splitlines()==[avd,"OK"],"QA_INSTALL_FENCE_AVD")
    require(shell("getprop","ro.build.fingerprint")==fingerprint and shell("getprop","ro.build.version.sdk")==api
            and shell("getprop","ro.hardware")=="ranchu" and shell("getprop","ro.product.model")==model
            and shell("getprop","ro.build.type")=="userdebug","QA_INSTALL_FENCE_IDENTITY")
    require(shell("settings","get","global","mobile_data")=="0","QA_INSTALL_FENCE_MOBILE")
    if api=="34":
        require(shell("settings","get","global","airplane_mode_on")=="1" and
                "Wifi is disabled" in shell("cmd","wifi","status"),"QA_INSTALL_FENCE_WIFI_AIRPLANE")
    else:
        require(shell("settings","get","global","wifi_on")=="0","QA_INSTALL_FENCE_WIFI")
    require("Active default network: none" in [x.strip() for x in shell("dumpsys","connectivity").splitlines()],"QA_INSTALL_FENCE_DEFAULT_NETWORK")

require(serial=="emulator-5562" and api=="34","QA_INSTALL_FENCE_API")
require(re.fullmatch("[1-9][0-9]*",pid) and re.fullmatch("[0-9]+",start_identity),"QA_INSTALL_FENCE_PROCESS_ARGS")

require(re.fullmatch("[0-9a-f]{64}",app_sha) and re.fullmatch("[1-9][0-9]{0,8}",app_bytes)
        and re.fullmatch("[0-9a-f]{64}",debug_signer)
        and debug_signer!="8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd","QA_INSTALL_FENCE_APK_ARGS")

def run_case(method,markers,first_pid=None):
    owned_offline()
    remote=["am","instrument","-w","-r","-e","class",identity+"#"+method]
    arguments={"qaFixture":"synthetic-original-install-fence","appSha256":app_sha,
               "appBytes":app_bytes,"debugSigner":debug_signer}
    if first_pid is not None: arguments["firstPid"]=str(first_pid)
    for key,value in arguments.items(): remote.extend(("-e",key,value))
    remote.append(runner)
    proc=subprocess.Popen(base+["shell",shlex.join(remote)],stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
    selector=selectors.DefaultSelector()
    bundle={};state="before";seen=[];terminal=[];ok_count=0;size=0;pending=b"";invocation_pid=None
    deadline=time.monotonic()+120

    def handle(raw):
        nonlocal bundle,state,ok_count,invocation_pid
        line=raw.decode("utf-8","strict").rstrip("\r")
        if line.startswith(("INSTRUMENTATION_FAILED:","INSTRUMENTATION_ABORTED:",
                            "INSTRUMENTATION_RESULT: shortMsg=","INSTRUMENTATION_RESULT: longMsg=")):
            raise SystemExit("QA_INSTALL_FENCE_INSTRUMENT_ABORTED")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(sep and key not in bundle,"QA_INSTALL_FENCE_BUNDLE");bundle[key]=value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code=line.rsplit(" ",1)[-1]
            if code=="2":
                require(state=="running" and set(bundle)=={"original_install_fence"},"QA_INSTALL_FENCE_MARKER_BUNDLE")
                marker=bundle["original_install_fence"]
                require(len(seen)<len(markers),"QA_INSTALL_FENCE_MARKER_ORDER")
                expected=markers[len(seen)]
                if expected=="PID":
                    require(invocation_pid is None and re.fullmatch(r"PID=[1-9][0-9]{0,9}",marker),
                            "QA_INSTALL_FENCE_PID")
                    invocation_pid=int(marker.split("=",1)[1])
                    require(1<=invocation_pid<=2147483647 and invocation_pid!=first_pid,"QA_INSTALL_FENCE_PID_DISTINCT")
                    print(f"QA_INSTALL_FENCE_INVOCATION_PID={api};{method};{invocation_pid}",flush=True)
                else:
                    if expected=="ROOT_VERIFIED_ANCESTOR_ALIAS" and marker in ("ROOT_LEXICAL_DIRECT","ROOT_FRAMEWORK_IDENTITY_HOLD"):
                        print(f"QA_INSTALL_FENCE_PREFLIGHT_HOLD={api};{marker}",flush=True)
                        raise SystemExit("QA_INSTALL_FENCE_ROOT_HOLD")
                    require(marker==expected,"QA_INSTALL_FENCE_MARKER_ORDER")
                    print(f"QA_INSTALL_FENCE_STAGE={api};{method};{marker}",flush=True)
                seen.append(marker)
            else:
                require(code in ("1","0") and bundle.get("class")==identity and bundle.get("test")==method
                        and bundle.get("numtests")=="1" and bundle.get("current")=="1","QA_INSTALL_FENCE_TEST_IDENTITY_OR_FAILURE")
                if code=="1":
                    require(state=="before","QA_INSTALL_FENCE_DUPLICATE_START");state="running"
                else:
                    require(state=="running" and len(seen)==len(markers),"QA_INSTALL_FENCE_INCOMPLETE_PASS");state="passed"
                print(f"QA_INSTALL_FENCE_TEST_STATUS={api};{identity}#{method}:{code}",flush=True)
            bundle={}
        elif line.startswith("INSTRUMENTATION_CODE: "):
            require(state=="ok" and not terminal and line.rsplit(" ",1)[-1]=="-1","QA_INSTALL_FENCE_TERMINAL_ORDER")
            terminal.append("-1")
            state="terminal"
        elif line=="OK (1 test)":
            require(state=="passed" and ok_count==0,"QA_INSTALL_FENCE_OK_ORDER")
            ok_count+=1
            state="ok"
    try:
        selector.register(proc.stdout,selectors.EVENT_READ)
        while True:
            remaining=deadline-time.monotonic()
            require(remaining>0,"QA_INSTALL_FENCE_WATCHDOG")
            if not selector.select(min(remaining,1.0)): continue
            chunk=os.read(proc.stdout.fileno(),8192)
            if not chunk: break
            size+=len(chunk);require(size<=262144,"QA_INSTALL_FENCE_STATUS_LIMIT")
            pending+=chunk
            while b"\n" in pending:
                line,pending=pending.split(b"\n",1);handle(line)
        if pending: handle(pending)
        require(proc.wait(timeout=max(.01,deadline-time.monotonic()))==0,"QA_INSTALL_FENCE_EXIT")
    finally:
        selector.close()
        if proc.poll() is None:
            proc.terminate()
            try: proc.wait(timeout=5)
            except subprocess.TimeoutExpired: raise SystemExit("QA_INSTALL_FENCE_HOST_CLIENT_UNCONFIRMED") from None
        proc.stdout.close()
    require(not bundle and state=="terminal" and terminal==["-1"] and ok_count==1 and len(seen)==len(markers),"QA_INSTALL_FENCE_COMPLETION")
    owned_offline()
    require(invocation_pid is not None,"QA_INSTALL_FENCE_PID_MISSING")
    print(f"QA_INSTALL_FENCE_METHOD={api};{method};PASS;zero skipped",flush=True)
    return invocation_pid

first=run_case(*cases[0])
owned_offline()
# No force-stop/clear/uninstall. Require actual first process gone before a
# separate new invocation, then the fixture and host both require distinct PID.
p=subprocess.run(base+["shell","pidof","cn.levanll.inventory"],stdout=subprocess.PIPE,
                 stderr=subprocess.PIPE,timeout=20)
require(p.returncode==1 and p.stdout.strip()==b"" and p.stderr.strip()==b"",
        "QA_INSTALL_FENCE_FIRST_PROCESS_NOT_ABSENT")
print(f"QA_INSTALL_FENCE_FIRST_PROCESS_ABSENT={api};PASS",flush=True)
second=run_case(*cases[1],first_pid=first)
require(second!=first,"QA_INSTALL_FENCE_PID_DISTINCT")
print(f"QA_INSTALL_FENCE_RUNTIME={api};2 exact methods;zero skipped",flush=True)
