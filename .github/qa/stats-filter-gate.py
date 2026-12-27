#!/usr/bin/env python3
"""Strict receipt for exact owned synthetic stats filter UI test; no raw output."""
import os
import selectors
import subprocess
import sys
import time

adb,serial,avd,profile=sys.argv[1:]
base=[adb,"-s",serial]
identity="cn.levanll.inventory.qa.StatsRecordFilterQaTest"
method="actualStatsNoMatchDiagnosticNoWrite"
runner="cn.levanll.inventory.next.test/androidx.test.runner.AndroidJUnitRunner"
markers=(
    "BODY",
    "FRESH_OWNED",
    "SEED_EXACT",
    "GEOMETRY_BASELINE",
    "ZH_FIRST_ROUTE_UNKNOWN",
    "ZH_FIRST_OUTBOUND_BEGIN",
    "ZH_FIRST_OUTBOUND_REACHED",
    "ZH_FIRST_OUTBOUND_BOUNDS",
    "ZH_FIRST_OUTBOUND_LABEL_UNIQUE",
    "ZH_FIRST_OUTBOUND_LABEL_VISIBLE",
    "ZH_FIRST_OUTBOUND_LABEL_LAYOUT",
    "ZH_FIRST_OUTBOUND_LABEL_FULL",
    "ZH_FIRST_OUTBOUND_CLICK_SENT",
    "ZH_FIRST_OUTBOUND_SELECTED",
    "ZH_FIRST_OUTBOUND_ORDER",
    "ZH_REVERT_KEY_SCROLL",
    "ZH_REVERT_NOTE_UNIQUE",
    "ZH_REVERT_NOTE_VISIBLE",
    "ZH_REVERT_BADGE_UNIQUE",
    "ZH_REVERT_VISIBLE",
    "ZH_INBOUND_ORDER",
    "ZH_ADJUSTMENT_ORDER",
    "ZH_TYPE_ORDER",
    "ZH_FIRST_QUERY_BEGIN",
    "ZH_FIRST_QUERY_REACHED_BOUNDS",
    "ZH_FIRST_QUERY_CLICK_SENT",
    "ZH_FIRST_QUERY_FOCUS_IME",
    "ZH_FIRST_QUERY_VALUE_EXACT",
    "ZH_FIRST_QUERY_BACK_READY",
    "ZH_FIRST_QUERY_BACK_SENT",
    "ZH_FIRST_QUERY_DISMISSED_PENDING",
    "ZH_NAME_PENDING_ALL",
    "ZH_NAME_LITERAL_ORDER",
    "ZH_NAME_TYPE_COMBINED",
    "ZH_NAME_TEA_OUT",
    "ZH_NAME_TEA_ALL",
    "ZH_NAME_BLANK_PENDING",
    "ZH_NAME_BLANK_APPLIED",
    "ZH_ABSENT_QUERY_BEGIN",
    "ZH_ABSENT_QUERY_REACHED_BOUNDS",
    "ZH_ABSENT_QUERY_CLICK_SENT",
    "ZH_ABSENT_QUERY_FOCUS_IME",
    "ZH_ABSENT_QUERY_VALUE_EXACT",
    "ZH_ABSENT_QUERY_BACK_READY",
    "ZH_ABSENT_QUERY_BACK_SENT",
    "ZH_ABSENT_QUERY_DISMISSED_PENDING",
    "ZH_ABSENT_PENDING_ALL",
    "ZH_ABSENT_APPLY_BEGIN",
    "ZH_ABSENT_APPLY_REACHED",
    "ZH_ABSENT_APPLY_BOUNDS",
    "ZH_ABSENT_APPLY_LABEL_UNIQUE",
    "ZH_ABSENT_APPLY_LABEL_VISIBLE",
    "ZH_ABSENT_APPLY_LABEL_LAYOUT",
    "ZH_ABSENT_APPLY_LABEL_FULL",
    "ZH_ABSENT_APPLY_CLICK_SENT",
    "ZH_ABSENT_COUNT_INDEX_EXACT",
    "ZH_ABSENT_NO_MATCH_KEY_SCROLL",
    "ZH_ABSENT_NO_MATCH_UNIQUE",
    "ZH_NAME_NO_MATCH",
    "ZH_DIAGNOSTIC_SOURCE_UNCHANGED",
    "TERMINAL_TYPED_SCHEMA_SEQUENCE_UNCHANGED",
)

def require(ok,code):
    if not ok:raise SystemExit(code)

def bounded(command,cap=8192):
    p=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=15)
    require(p.returncode==0 and len(p.stdout)<=cap,"QA_STATS_OWNED_QUERY")
    return p.stdout.decode("utf-8","strict").strip()

require(serial=="emulator-5562" and profile=="240-1","QA_STATS_PROFILE")
require([x.split() for x in bounded([adb,"devices"]).splitlines()[1:] if x.strip()]==[[serial,"device"]],"QA_STATS_DEVICE")
require(bounded(base+["emu","avd","name"]).splitlines()==[avd,"OK"],"QA_STATS_AVD")
def shell(*args):return bounded(base+["shell",*args])
require(shell("getprop","ro.build.fingerprint")=="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
        and shell("getprop","ro.build.version.sdk")=="34" and shell("getprop","ro.hardware")=="ranchu"
        and shell("getprop","ro.product.model")=="sdk_gphone64_x86_64" and shell("getprop","ro.build.type")=="userdebug","QA_STATS_IDENTITY")
require(shell("settings","get","global","airplane_mode_on")=="1" and shell("settings","get","global","mobile_data")=="0"
        and shell("settings","get","secure","show_ime_with_hard_keyboard")=="1","QA_STATS_SETTINGS")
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
        raise SystemExit("QA_STATS_INSTRUMENT_ABORTED")
    if line.startswith("INSTRUMENTATION_STATUS: "):
        key,sep,value=line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
        require(sep and key not in bundle,"QA_STATS_BUNDLE");bundle[key]=value
    elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
        code=line.rsplit(" ",1)[-1]
        if code=="2":
            require(state=="running" and set(bundle)=={"qa_stats_marker"},"QA_STATS_MARKER_BUNDLE")
            marker=bundle["qa_stats_marker"]
            require(len(seen)<len(markers) and marker==markers[len(seen)],"QA_STATS_MARKER_ORDER")
            seen.append(marker);print("QA_STATS_STAGE="+marker,flush=True)
        else:
            require(code in ("1","0") and bundle.get("class")==identity and bundle.get("test")==method
                    and bundle.get("numtests")=="1" and bundle.get("current")=="1","QA_STATS_TEST_IDENTITY_OR_FAILURE")
            if code=="1":
                require(state=="before","QA_STATS_DUPLICATE_START");state="running"
            else:
                require(state=="running" and seen==list(markers),"QA_STATS_INCOMPLETE_PASS");state="passed"
            print(f"QA_STATS_TEST_STATUS={identity}#{method}:{code}",flush=True)
        bundle={}
    elif line.startswith("INSTRUMENTATION_CODE: "):
        terminal.append(line.rsplit(" ",1)[-1])
    elif line=="OK (1 test)":
        ok_count+=1

try:
    selector.register(proc.stdout,selectors.EVENT_READ)
    while True:
        remaining=deadline-time.monotonic()
        require(remaining>0,"QA_STATS_WATCHDOG")
        if not selector.select(min(remaining,1.0)):continue
        chunk=os.read(proc.stdout.fileno(),8192)
        if not chunk:break
        size+=len(chunk);require(size<=262144,"QA_STATS_STATUS_LIMIT")
        pending+=chunk
        while b"\n" in pending:
            line,pending=pending.split(b"\n",1);handle(line)
    if pending:handle(pending)
    require(proc.wait(timeout=max(.01,deadline-time.monotonic()))==0,"QA_STATS_EXIT")
finally:
    selector.close()
    if proc.poll() is None:
        proc.terminate()
        try:proc.wait(timeout=5)
        except subprocess.TimeoutExpired:raise SystemExit("QA_STATS_HOST_CLIENT_UNCONFIRMED") from None
    proc.stdout.close()
require(not bundle and state=="passed" and terminal==["-1"] and ok_count==1 and seen==list(markers),"QA_STATS_COMPLETION")
print("QA_STATS_CASE="+profile+";ZH;DIAGNOSTIC_ONLY;PASS;zero skipped",flush=True)
