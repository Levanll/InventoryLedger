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
method="actualStatsOutboundLayoutDiagnosticNoWrite"
runner="cn.levanll.inventory.next.test/androidx.test.runner.AndroidJUnitRunner"
markers=("BODY","FRESH_OWNED","SEED_EXACT","GEOMETRY_BASELINE",
    "ZH_TAB_LOOKUP","ZH_TAB_UNIQUE","ZH_TAB_SELECTED","ZH_OVERVIEW_STATE_READY","ZH_OVERVIEW_SCROLL_UNIQUE",
    "ZH_OVERVIEW_ALL_SCROLL","ZH_OVERVIEW_ALL_VISIBLE","ZH_OVERVIEW_ALL_OPEN_SENT",
    "ZH_DETAIL_COUNT_UNIQUE","ZH_DETAIL_LIST_UNIQUE","ZH_PANEL_KEY_SCROLL","ZH_COUNT_VISIBLE","ZH_COUNT_EXACT",
    "ZH_INDEX_MAPPING_PRESENT","ZH_INDEX_HEADER_EXACT",
    "ZH_INDEX_ROW_1","ZH_INDEX_ROW_2","ZH_INDEX_ROW_3","ZH_INDEX_ROW_4",
    "ZH_INDEX_ROW_5","ZH_INDEX_ROW_6","ZH_INDEX_ROW_7","ZH_INDEX_ROW_8",
    "ZH_INDEX_EMPTY_KEYS_ABSENT","ZH_UNKNOWN_KEY_SCROLL","ZH_UNKNOWN_TYPE_VISIBLE","ZH_UNKNOWN_NOTE_VISIBLE",
    "ZH_LAYOUT_OUTBOUND_REACHED","ZH_LAYOUT_OUTBOUND_BOUNDS","ZH_LAYOUT_OUTBOUND_LABEL_UNIQUE","ZH_LAYOUT_OUTBOUND_LABEL_VISIBLE",
    "ZH_LAYOUT_OBSERVATION_DONE","ZH_DIAGNOSTIC_SOURCE_UNCHANGED","TERMINAL_TYPED_SCHEMA_SEQUENCE_UNCHANGED")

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
       ,"QA_STATS_SETTINGS")
command=base+["shell","am","instrument","-w","-r","-e","class",identity+"#"+method,
              "-e","disposableEmulator","true","-e","profile",profile,runner]
proc=subprocess.Popen(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
selector=selectors.DefaultSelector()
bundle={};state="before";seen=[];terminal=[];ok_count=0;size=0;pending=b"";layout_seen=False
deadline=time.monotonic()+600

def handle(raw):
    global bundle,state,ok_count,layout_seen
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
            require(state=="running","QA_STATS_MARKER_BUNDLE")
            if set(bundle)=={"qa_stats_layout"}:
                require(not layout_seen and seen==list(markers[:markers.index("ZH_LAYOUT_OBSERVATION_DONE")]),"QA_STATS_LAYOUT_ORDER")
                fields=bundle["qa_stats_layout"].split(";")
                require(len(fields)==10,"QA_STATS_LAYOUT_SHAPE")
                action,call,count,inspection,text_result,lines,overflow,ellipsis,layout_size,constraints=fields
                require(action in ("ABSENT","NULL","PRESENT"),"QA_STATS_LAYOUT_ACTION")
                if action!="PRESENT":
                    require(fields[1:]==["NA"]*9,"QA_STATS_LAYOUT_ABSENT")
                else:
                    require(call in ("TRUE","FALSE","NOT_INVOKED","THREW") and count in ("ZERO","ONE","MANY"),"QA_STATS_LAYOUT_CALL")
                    if call=="TRUE" and count=="ONE":
                        require(inspection in ("COMPLETE","THREW"),"QA_STATS_LAYOUT_INSPECTION")
                        if inspection=="COMPLETE":
                            require(text_result in ("EXACT","DIFFERENT") and lines in ("UNKNOWN","ZERO","ONE","MANY_BOUNDED","OVER_LIMIT") and
                                    overflow in ("NONE","WIDTH","HEIGHT","BOTH") and
                                    ellipsis in (("YES","NO") if lines in ("ONE","MANY_BOUNDED") else ("UNCONFIRMED",)) and
                                    layout_size in ("MATCH","DIFFER") and constraints in ("GREATER","NOT_GREATER"),"QA_STATS_LAYOUT_ENUMS")
                        else:
                            require(fields[4:]==["NA"]*6,"QA_STATS_LAYOUT_INSPECTION_UNKNOWN")
                    else:
                        require(fields[3:]==["NA"]*7,"QA_STATS_LAYOUT_RESULT_UNKNOWN")
                layout_seen=True
                print("QA_STATS_LAYOUT_OBSERVATION="+bundle["qa_stats_layout"],flush=True)
            else:
                require(set(bundle)=={"qa_stats_marker"},"QA_STATS_MARKER_BUNDLE")
                marker=bundle["qa_stats_marker"]
                require(len(seen)<len(markers) and marker==markers[len(seen)],"QA_STATS_MARKER_ORDER")
                if marker=="ZH_LAYOUT_OBSERVATION_DONE":require(layout_seen,"QA_STATS_LAYOUT_MISSING")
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
require(not bundle and state=="passed" and terminal==["-1"] and ok_count==1 and seen==list(markers) and layout_seen,"QA_STATS_COMPLETION")
print("QA_STATS_CASE="+profile+";ZH;DIAGNOSTIC_ONLY;PASS;zero skipped",flush=True)
