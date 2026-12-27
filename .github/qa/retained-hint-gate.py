#!/usr/bin/env python3
"""Strict receipt for exact owned synthetic retained-only hint UI test; no raw output."""
import os
import selectors
import subprocess
import sys
import time

adb,serial,avd,profile=sys.argv[1:]
base=[adb,"-s",serial]
identity="cn.levanll.inventory.qa.RetainedHintQaTest"
method="actualRetainedHintBilingualNoWrite"
runner="cn.levanll.inventory.next.test/androidx.test.runner.AndroidJUnitRunner"
def expected_markers(profile):
    common=["BODY","FRESH_OWNED","SEED_EXACT","STARTUP_RESOLVED_EMPTY","ZH_DEFAULT_NO_HINT"]
    if profile=="240-1":
        common.extend(("LITERAL_FIELD_FOCUS_IME","LITERAL_VALUE_EXACT","LITERAL_BACK_OWNED",
                       "ZH_LITERAL_RETAINED_EXACT","LANGUAGE_SWITCH","EN_LITERAL_RETAINED_EXACT",
                       "EN_TRUE_NO_MATCH","EN_LITERAL_REENTRY","EN_CLEAR_NO_HINT"))
    elif profile=="320-2":
        common.extend(("ZH_HIERARCHY_RETAINED_EXACT","LANGUAGE_SWITCH","EN_HIERARCHY_RETAINED_EXACT",
                       "EN_HIERARCHY_CLEAR","EN_MIXED_NO_HINT"))
    elif profile=="400-1":
        common.extend(("ZH_DEFAULT_TOGGLE_EXACT","LANGUAGE_SWITCH","EN_DEFAULT_TOGGLE_EXACT",
                       "EN_MIXED_NO_HINT","EN_ACTIVE_ONLY_NO_HINT"))
    else:
        raise SystemExit("QA_RETAINED_PROFILE")
    common.extend(("EN_SOURCE_UNCHANGED","TERMINAL_TYPED_SCHEMA_SEQUENCE_UNCHANGED"))
    return tuple(common)

markers=expected_markers(profile)

def require(ok,code):
    if not ok:raise SystemExit(code)

def bounded(command,cap=8192):
    p=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=15)
    require(p.returncode==0 and len(p.stdout)<=cap,"QA_RETAINED_OWNED_QUERY")
    return p.stdout.decode("utf-8","strict").strip()

require(serial=="emulator-5562" and profile in ("240-1","320-2","400-1"),"QA_RETAINED_PROFILE")
require([x.split() for x in bounded([adb,"devices"]).splitlines()[1:] if x.strip()]==[[serial,"device"]],"QA_RETAINED_DEVICE")
require(bounded(base+["emu","avd","name"]).splitlines()==[avd,"OK"],"QA_RETAINED_AVD")
def shell(*args):return bounded(base+["shell",*args])
require(shell("getprop","ro.build.fingerprint")=="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
        and shell("getprop","ro.build.version.sdk")=="34" and shell("getprop","ro.hardware")=="ranchu"
        and shell("getprop","ro.product.model")=="sdk_gphone64_x86_64" and shell("getprop","ro.build.type")=="userdebug","QA_RETAINED_IDENTITY")
require(shell("settings","get","global","airplane_mode_on")=="1" and shell("settings","get","global","mobile_data")=="0","QA_RETAINED_SETTINGS")
if profile=="240-1":
    require(shell("settings","get","secure","show_ime_with_hard_keyboard")=="1","QA_RETAINED_IME_SETTING")
command=base+["shell","am","instrument","-w","-r","-e","class",identity+"#"+method,
              "-e","disposableEmulator","true","-e","profile",profile,runner]
proc=subprocess.Popen(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
selector=selectors.DefaultSelector()
bundle={};state="before";seen=[];terminal=[];ok_count=0;size=0;pending=b""
deadline=time.monotonic()+600

def handle(raw):
    global bundle,state,ok_count
    line=raw.decode("utf-8","strict").rstrip("\r")
    if line.startswith(("INSTRUMENTATION_FAILED:","INSTRUMENTATION_ABORTED:",
                        "INSTRUMENTATION_RESULT: shortMsg=","INSTRUMENTATION_RESULT: longMsg=")):
        raise SystemExit("QA_RETAINED_INSTRUMENT_ABORTED")
    if line.startswith("INSTRUMENTATION_STATUS: "):
        key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
        require(sep and key not in bundle,"QA_RETAINED_BUNDLE");bundle[key]=value
    elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
        code=line.rsplit(" ",1)[-1]
        if code=="2":
            require(state=="running" and set(bundle)=={"qa_retained_marker"},"QA_RETAINED_MARKER_BUNDLE")
            marker=bundle["qa_retained_marker"]
            require(len(seen)<len(markers) and marker==markers[len(seen)],"QA_RETAINED_MARKER_ORDER")
            seen.append(marker);print("QA_RETAINED_STAGE="+marker,flush=True)
        else:
            require(code in ("1","0") and bundle.get("class")==identity and bundle.get("test")==method
                    and bundle.get("numtests")=="1" and bundle.get("current")=="1","QA_RETAINED_TEST_IDENTITY_OR_FAILURE")
            if code=="1":
                require(state=="before","QA_RETAINED_DUPLICATE_START");state="running"
            else:
                require(state=="running" and seen==list(markers),"QA_RETAINED_INCOMPLETE_PASS");state="passed"
            print(f"QA_RETAINED_TEST_STATUS={identity}#{method}:{code}",flush=True)
        bundle={}
    elif line.startswith("INSTRUMENTATION_CODE: "):
        terminal.append(line.rsplit(" ",1)[-1])
    elif line=="OK (1 test)":
        ok_count+=1

try:
    selector.register(proc.stdout,selectors.EVENT_READ)
    while True:
        remaining=deadline-time.monotonic()
        require(remaining>0,"QA_RETAINED_WATCHDOG")
        if not selector.select(min(remaining,1.0)):continue
        chunk=os.read(proc.stdout.fileno(),8192)
        if not chunk:break
        size+=len(chunk);require(size<=262144,"QA_RETAINED_STATUS_LIMIT")
        pending+=chunk
        while b"\n" in pending:
            line,pending=pending.split(b"\n",1);handle(line)
    if pending:handle(pending)
    require(proc.wait(timeout=max(.01,deadline-time.monotonic()))==0,"QA_RETAINED_EXIT")
finally:
    selector.close()
    if proc.poll() is None:
        proc.terminate()
        try:proc.wait(timeout=5)
        except subprocess.TimeoutExpired:raise SystemExit("QA_RETAINED_HOST_CLIENT_UNCONFIRMED") from None
    proc.stdout.close()
require(not bundle and state=="passed" and terminal==["-1"] and ok_count==1 and seen==list(markers),"QA_RETAINED_COMPLETION")
print("QA_RETAINED_CASE="+profile+";ZH;EN;PASS;zero skipped",flush=True)
