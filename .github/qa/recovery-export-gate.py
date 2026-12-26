#!/usr/bin/env python3
"""Owned synthetic Android instrumentation receipt and exact independent document oracle."""
import hashlib
import os
import pathlib
import re
import selectors
import subprocess
import sys
import time
import xml.etree.ElementTree as XML
import xml.etree.ElementTree as ET

adb, serial, source, picker, component, avd, host_pid, host_start = sys.argv[1:]
base = [adb, "-s", serial]
runner = "cn.levanll.inventory.next.test/androidx.test.runner.AndroidJUnitRunner"
if component.split("/", 1)[0] != picker or component not in (
    "com.android.documentsui/com.android.documentsui.picker.PickActivity",
    "com.google.android.documentsui/com.android.documentsui.picker.PickActivity",
    "com.google.android.documentsui/com.google.android.documentsui.picker.PickActivity"):
    raise SystemExit("QA_PICKER_PIN_INVALID")
MAX_STATUS = 256 * 1024
MAX_DOC = 8 * 1024 * 1024

def require(ok, code):
    if not ok:
        raise SystemExit(code)

def instrument(identity, method, markers, seconds):
    command = base + ["shell", "am", "instrument", "-w", "-r",
        "-e", "class", identity + "#" + method, "-e", "disposableEmulator", "true",
        "-e", "expectedPickerPackage", picker, "-e", "expectedPickerComponent", component, runner]
    proc = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    selector = selectors.DefaultSelector()
    bundle = {}
    seen_markers = []
    digests = []
    seen_observations = []
    scans = {"GOOD": 0, "DENIED": 0}
    scrolls = {"GOOD": 0, "DENIED": 0}
    ended = set()
    expected_observations = [] if method != 'actualSystemPickerExportCancelAndDeniedReadPreserveAllSyntheticData' else [
        ('GOOD','INITIAL'), ('GOOD','NORMALIZED'), ('GOOD','OPEN_CONFIRMED'), ('GOOD','ROOT_SELECTED'),
        ('CANCEL','INITIAL'), ('CANCEL','NORMALIZED'),
        ('DENIED','INITIAL'), ('DENIED','NORMALIZED'), ('DENIED','OPEN_CONFIRMED'), ('DENIED','ROOT_SELECTED')]
    state = "before"
    terminal = []
    ok_count = 0
    size = 0
    pending = b""
    deadline = time.monotonic() + seconds

    def observation(value):
        fields = value.split(";")
        require(len(value) <= 768 and len(fields) == 13, "QA_OBSERVATION_SHAPE")
        phase, point, owner = fields[:3]
        require(phase in ("GOOD","CANCEL","DENIED") and owner in ("EXACT","UNCONFIRMED") and
            point in ("INITIAL","NORMALIZED","OPEN_CONFIRMED","ROOT_SELECTED",
                      "HOLD_DRAWER_NORMALIZE","HOLD_OPEN_CLICK","HOLD_OPEN_STATE","HOLD_ROOT_CLICK",
                      "HOLD_ROOT_STATE","HOLD_FILENAME","ROOT_SCAN","HOLD_ROOT_SCAN"), "QA_OBSERVATION_POINT")
        for encoded in fields[3:7]:
            cells=encoded.split(",")
            require(len(cells)==6 and cells[0] in ("NA","ZERO","ONE","MANY"), "QA_OBSERVATION_NODE")
            if cells[0] != "ONE":
                require(cells[1:] == ["NA"]*5, "QA_OBSERVATION_NONUNIQUE")
            else:
                require(cells[1] in ("IMAGE_BUTTON","BUTTON","TEXT","LAYOUT","LIST","OTHER") and
                        cells[2] in ("YES","NO") and cells[3] in ("YES","NO") and
                        cells[4] in ("NONE","FOREIGN","DISABLED","BAD_BOUNDS","SELF","ANCESTOR") and
                        cells[5] in ("OTHER","FOREIGN","ROOTS_LIST","CONTAINER_ROOTS","DRAWER_ROOTS","ROOTS_TOOLBAR","TOOLBAR"),
                        "QA_OBSERVATION_ENUM")
        require(all(x in ("NA","ZERO","ONE","MANY") for x in fields[7:12]), "QA_OBSERVATION_RESOURCE")
        listing = fields[12].split(",")
        require(len(listing) == 5 and listing[0] in ("NA","ZERO","ONE","MANY"), "QA_LIST_PROFILE")
        if listing[0] == "ONE":
            require(listing[1] in ("LIST_VIEW","OTHER") and all(x in ("YES","NO") for x in listing[2:]), "QA_LIST_PROFILE")
        else:
            require(listing[1:] == ["NA"]*4, "QA_LIST_PROFILE")
        if point == "ROOT_SELECTED":
            require(owner == "EXACT" and phase in ("GOOD","DENIED") and
                    fields[5 if phase=="GOOD" else 6] == "MANY,NA,NA,NA,NA,NA" and
                    fields[6 if phase=="GOOD" else 5] == "ZERO,NA,NA,NA,NA,NA" and
                    fields[7:12] == ["ZERO","ZERO","ZERO","ONE","ZERO"], "QA_ROOT_TITLE_OBSERVATION")
        if owner == "UNCONFIRMED":
            require(fields[3:7] == ["NA,NA,NA,NA,NA,NA"]*4 and fields[7:12] == ["NA"]*5 and listing == ["NA"]*5, "QA_OBSERVATION_OWNER")
        require(bool(expected_observations) and len(seen_observations) < len(expected_observations)+1, "QA_OBSERVATION_LIMIT")
        if point == "ROOT_SCAN":
            require(phase in scans and owner == "EXACT" and scans[phase] == scrolls[phase] and
                    scans[phase] < 5 and len(seen_observations) < len(expected_observations) and
                    expected_observations[len(seen_observations)] == (phase,"ROOT_SELECTED"), "QA_SCAN_ORDER")
            scans[phase] += 1
        elif not point.startswith("HOLD_"):
            require(len(seen_observations)<len(expected_observations) and
                    (phase,point)==expected_observations[len(seen_observations)], "QA_OBSERVATION_ORDER")
        if point != "ROOT_SCAN":
            seen_observations.append((phase,point,owner))
        print("QA_RECOVERY_PICKER_OBSERVATION=" + value, flush=True)

    def handle(raw):
        nonlocal bundle, state, ok_count
        line = raw.decode("utf-8", errors="strict").rstrip("\r")
        if line.startswith(("INSTRUMENTATION_FAILED:", "INSTRUMENTATION_ABORTED:",
                            "INSTRUMENTATION_RESULT: shortMsg=", "INSTRUMENTATION_RESULT: longMsg=")):
            raise SystemExit("QA_INSTRUMENT_ABORTED")
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, sep, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            require(sep and key not in bundle, "QA_STATUS_BUNDLE")
            bundle[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = line.rsplit(" ", 1)[-1]
            if code == "2":
                require(state == "running", "QA_MARKER_BUNDLE")
                if set(bundle) == {"qa_recovery_marker"}:
                    marker = bundle["qa_recovery_marker"]
                    require(len(seen_markers) < len(markers) and marker == markers[len(seen_markers)], "QA_MARKER_ORDER")
                    seen_markers.append(marker)
                    print("QA_RECOVERY_STAGE=" + marker, flush=True)
                elif set(bundle) == {"qa_process_digest"}:
                    value=bundle["qa_process_digest"]
                    require(not digests and re.fullmatch("[0-9a-f]{64}",value) is not None and
                            method in ("seedOwnedProcessPreflightAndRecordDigest","verifyOwnedProcessPreflightDigestReadOnly"),
                            "QA_PROCESS_DIGEST")
                    digests.append(value)
                    print("QA_RECOVERY_PROCESS_DIGEST="+value,flush=True)
                elif set(bundle) == {"qa_picker_observation"}:
                    observation(bundle["qa_picker_observation"])
                elif set(bundle) == {"qa_picker_scroll"}:
                    parts = bundle["qa_picker_scroll"].split(";")
                    require(len(parts) == 3, "QA_SCROLL_SHAPE")
                    p, n, result = parts
                    require(p in scans and p not in ended and n in ("1","2","3","4") and
                            int(n) == scrolls[p]+1 == scans[p] and result in ("MORE","END"), "QA_SCROLL_ORDER")
                    scrolls[p] += 1
                    if result == "END":
                        ended.add(p)
                    print("QA_RECOVERY_PICKER_SCROLL=" + bundle["qa_picker_scroll"], flush=True)
                else:
                    raise SystemExit("QA_MARKER_BUNDLE")
            else:
                require(code in ("1", "0") and bundle.get("class") == identity and
                        bundle.get("test") == method and bundle.get("numtests") == "1" and
                        bundle.get("current") == "1", "QA_TEST_IDENTITY_OR_FAILURE")
                if code == "1":
                    require(state == "before", "QA_DUPLICATE_START")
                    state = "running"
                else:
                    require(state == "running" and seen_markers == list(markers) and
                            seen_observations == [(p,s,"EXACT") for p,s in expected_observations] and
                            (not expected_observations or all(scans[p] == scrolls[p]+1 for p in scans)), "QA_INCOMPLETE_PASS")
                    state = "passed"
                print(f"QA_TEST_STATUS={identity}#{method}:{code}", flush=True)
            bundle = {}
        elif line.startswith("INSTRUMENTATION_CODE: "):
            terminal.append(line.rsplit(" ", 1)[-1])
        elif line == "OK (1 test)":
            ok_count += 1

    try:
        selector.register(proc.stdout, selectors.EVENT_READ)
        while True:
            remaining = deadline - time.monotonic()
            require(remaining > 0, "QA_WATCHDOG")
            if not selector.select(min(remaining, 1.0)):
                continue
            chunk = os.read(proc.stdout.fileno(), 8192)
            if not chunk:
                break
            size += len(chunk)
            require(size <= MAX_STATUS, "QA_STATUS_LIMIT")
            pending += chunk
            while b"\n" in pending:
                line, pending = pending.split(b"\n", 1)
                handle(line)
        if pending:
            handle(pending)
        require(proc.wait(timeout=max(0.01, deadline - time.monotonic())) == 0, "QA_INSTRUMENT_EXIT")
    finally:
        selector.close()
        if proc.poll() is None:
            proc.kill()
            proc.wait(timeout=5)
        proc.stdout.close()
    require(not bundle and state == "passed" and terminal == ["-1"] and ok_count == 1 and
            seen_markers == list(markers) and len(digests)==1, "QA_TEST_COMPLETION")
    return digests[0]

def provider_diagnostics(point):
    # Read-only diagnostics for the exact test APK on the already-owned fixture.
    # No provider query/launch, package-state override, raw dump or raw prefs emitted.
    package = "cn.levanll.inventory.next.test"
    authority = package + ".recovery.documents"
    fixed_path = "shared_prefs/qa-recovery-discovery.xml"
    def bounded(command, cap=262144):
        p = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=15)
        if p.returncode or len(p.stdout) > cap:
            raise ValueError()
        return p.stdout
    def shell(*args):
        return bounded(base + ["shell", *args]).decode("utf-8", "strict").strip()
    try:
        devices = bounded([adb, "devices"], 4096).decode("ascii").splitlines()
        if [x.split() for x in devices[1:] if x.strip()] != [[serial, "device"]] or serial != "emulator-5562":
            raise ValueError()
        if bounded(base+["emu","avd","name"],4096).decode("ascii").splitlines() != [avd,"OK"]:
            raise ValueError()
        if (shell("getprop","ro.build.fingerprint") != "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
                or shell("getprop","ro.build.version.sdk") != "34" or
                shell("getprop","ro.hardware") != "ranchu" or shell("getprop","ro.product.model") != "sdk_gphone64_x86_64"):
            raise ValueError()
        dump = shell("dumpsys","package",package)
        users = re.findall(r"^\s*User 0:\s+([^\n]+)$", dump, re.M)
        def field(key, allowed):
            matches = re.findall(r"(?:^|\s)"+key+r"=(\S+)",users[0]) if len(users) == 1 else []
            return matches[0] if len(matches) == 1 and matches[0] in allowed else "UNKNOWN"
        fixed = [field("installed",("true","false")),field("stopped",("true","false")),
                 field("enabled",("0","1","2","3","4"))]
        for token in (authority,"android.content.action.DOCUMENTS_PROVIDER",
                      "cn.levanll.inventory.qa.RecoveryQaDocumentsProvider"):
            fixed.append("PRESENT" if token in dump else "ABSENT")
        print("QA_RECOVERY_PROVIDER_PACKAGE="+point+";"+ ";".join(fixed),flush=True)
        uid = re.fullmatch(r"package:"+re.escape(package)+r" uid:(1[0-9]{4})",shell("pm","list","packages","-U",package))
        if uid is None or shell("run-as",package,"id","-u") != uid.group(1):
            raise ValueError()
        length = subprocess.run(base+["shell","run-as",package,"stat","-c","%s",fixed_path],
             stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=15)
        if length.returncode != 0:
            print("QA_RECOVERY_PROVIDER_COUNTS="+point+";ABSENT_OR_UNAVAILABLE",flush=True)
            return
        count = length.stdout.decode("ascii").strip()
        if re.fullmatch("[1-9][0-9]{0,3}",count) is None or int(count)>4096:
            raise ValueError()
        raw = bounded(base+["exec-out","run-as",package,"cat",fixed_path],4096)
        if len(raw)!=int(count) or b"<!" in raw:
            raise ValueError()
        root = ET.fromstring(raw)
        values = {}
        if root.tag!="map" or root.attrib:
            raise ValueError()
        for child in root:
            k=child.attrib.get("name")
            v=child.attrib.get("value","")
            if (child.tag!="int" or set(child.attrib)!={"name","value"} or len(child) or
                    k not in ("started","roots_requested","roots_returned") or k in values or
                    re.fullmatch("0|[1-9][0-9]{0,3}|10000",v) is None):
                raise ValueError()
            values[k]=v
        print("QA_RECOVERY_PROVIDER_COUNTS="+point+";"+ ";".join(values.get(k,"0") for k in
              ("started","roots_requested","roots_returned")),flush=True)
    except Exception:
        print("QA_RECOVERY_PROVIDER_DIAGNOSTIC="+point+";UNAVAILABLE",flush=True)


TARGET="cn.levanll.inventory.next"
TEST=TARGET+".test"
MAIN=TARGET+"/cn.levanll.inventory.MainActivity"
DUMP="/data/local/tmp/qa-recovery-process-b1.xml"
FP="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"
W,H=1080,1920

class Hold(Exception):
    pass

class DeadPickerFatal(Exception):
    """Terminal ownership or selector integrity failure in dead-picker mode."""
    pass

# Fixed, bounded stage enums only; no command output, PID, task ID or UI text.
last_diagnostic="BEGIN"
seen_diagnostics=set()
def trace(stage):
    global last_diagnostic
    last_diagnostic=stage
    if stage not in seen_diagnostics:
        seen_diagnostics.add(stage)
        print("QA_RECOVERY_B1_PREFLIGHT_STEP="+stage,flush=True)

def need(ok):
    if not ok:
        raise Hold()

def raw(args, cap=262144, seconds=20):
    try:
        p=subprocess.run(args,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=seconds)
        need(p.returncode==0 and len(p.stdout)<=cap)
        return p.stdout
    except (OSError,subprocess.TimeoutExpired):
        raise Hold() from None

def shell(*args, cap=262144, seconds=20):
    return raw(base+["shell",*args],cap,seconds).decode("utf-8","strict").strip()

def offline():
    need(shell("settings","get","global","airplane_mode_on")=="1" and
         shell("settings","get","global","mobile_data")=="0" and
         re.search(r"(?i)wifi is disabled",shell("cmd","wifi","status")) and
         "Active default network: none" in shell("dumpsys","connectivity"))

def host_identity():
    need(re.fullmatch("[1-9][0-9]{0,8}",host_pid) is not None and re.fullmatch("[0-9]+",host_start) is not None)
    stat=pathlib.Path("/proc",host_pid,"stat").read_text()
    need(stat.split(")",1)[1].split()[19]==host_start)

def owned():
    trace("HOST_PROCESS_START")
    host_identity()
    trace("HOST_DEVICE_LIST")
    devices=raw([adb,"devices"],4096).decode("ascii").splitlines()
    need(serial=="emulator-5562" and [x.split() for x in devices[1:] if x.strip()]==[[serial,"device"]])
    trace("HOST_AVD_NAME")
    need(raw(base+["emu","avd","name"],4096).decode("ascii").splitlines()==[avd,"OK"])
    trace("HOST_DEVICE_ID")
    need(shell("getprop","ro.build.fingerprint")==FP and shell("getprop","ro.build.type")=="userdebug" and
         shell("getprop","ro.build.version.sdk")=="34" and shell("getprop","ro.hardware")=="ranchu" and
         shell("getprop","ro.product.model")=="sdk_gphone64_x86_64")
    trace("HOST_GEOMETRY")
    need(shell("wm","size").splitlines()[-1].endswith("size: 1080x1920") and
         shell("wm","density").splitlines()[-1].endswith("density: 360") and
         shell("settings","get","system","font_scale")=="1.0")
    trace("HOST_OFFLINE")
    offline()
    trace("HOST_OWNED_VERIFIED")

def uid(pkg):
    need(pkg in (TARGET,TEST))
    trace("UID_LIST_TEST" if pkg==TEST else "UID_LIST_TARGET")
    line=shell("pm","list","packages","-U",pkg)
    matches=[re.fullmatch(r"package:"+re.escape(pkg)+r" uid:(1[0-9]{4})",x) for x in line.splitlines()]
    matches=[x for x in matches if x]
    need(len(matches)==1)
    value=matches[0][1]
    trace("UID_RUN_AS_TEST" if pkg==TEST else "UID_RUN_AS_TARGET")
    need(shell("run-as",pkg,"id","-u")==value)
    trace("UID_VERIFIED_TEST" if pkg==TEST else "UID_VERIFIED_TARGET")
    return value

def exact_main_pid():
    trace("MAIN_PS")
    listing=shell("ps","-A","-o","PID,NAME")
    pids=[]
    for line in listing.splitlines()[1:]:
        cells=line.split()
        if len(cells)==2 and (cells[1]==TARGET or cells[1].startswith(TARGET+":")):
            need(cells[1]==TARGET and re.fullmatch("[1-9][0-9]{0,8}",cells[0]) is not None)
            pids.append(cells[0])
    trace("MAIN_PID_MATCH")
    need(len(pids)==1 and shell("pidof",TARGET)==pids[0])
    pid=pids[0]
    own=uid(TARGET)
    trace("MAIN_PROC_CMDLINE")
    try:
        cmd=raw(base+["exec-out","run-as",TARGET,"cat","/proc/"+pid+"/cmdline"],4096)
    except Hold:
        trace("MAIN_PROC_CMDLINE_READ_UNAVAILABLE")
        raise
    # AndroidRuntime::setArgv0 zeros the entire argv memory block before
    # writing the name. Require exact ASCII package and ONLY NUL padding.
    expected=TARGET.encode("ascii")
    suffix=cmd[len(expected):] if cmd.startswith(expected) else b""
    if suffix==b"\0":
        trace("MAIN_PROC_CMDLINE_SINGLE_NUL")
    elif len(suffix)>1 and suffix==b"\0"*len(suffix):
        trace("MAIN_PROC_CMDLINE_PADDING")
    else:
        trace("MAIN_PROC_CMDLINE_OTHER")
        raise Hold()
    trace("MAIN_PROC_UID_STATUS")
    status=shell("run-as",TARGET,"cat","/proc/"+pid+"/status")
    us=re.findall(r"(?m)^Uid:\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s*$",status)
    need(us==[(own,own,own,own)])
    trace("MAIN_PROC_START")
    st=shell("run-as",TARGET,"cat","/proc/"+pid+"/stat")
    need(st.startswith(pid+" (") and ")" in st)
    ticks=st.rsplit(")",1)[1].split()[19]
    need(re.fullmatch("[0-9]+",ticks) is not None)
    trace("MAIN_PID_VERIFIED")
    return pid,ticks,own

def normal(c):
    pkg,act=c.split("/",1)
    return pkg+"/"+(pkg+act if act.startswith(".") else act)

record=re.compile(r"ActivityRecord\{([0-9a-fA-F]+)\s+u0\s+([A-Za-z0-9_.$/]+)\s+t([0-9]+)(?:\s|\})")
def records(dump):
    return [(x[1],normal(x[2]),x[3]) for x in record.finditer(dump)]

def current(wanted):
    trace("CURRENT_ACTIVITY_DUMP")
    dump=shell("dumpsys","activity","activities")
    lines=[l for l in dump.splitlines() if re.search(r"(?:topResumedActivity|mResumedActivity)\s*[:=]",l)]
    trace("CURRENT_RESUMED_ZERO" if not lines else "CURRENT_RESUMED_ONE" if len(lines)==1 else "CURRENT_RESUMED_MANY")
    need(lines)
    all_records=[]
    for l in lines:
        one=records(l)
        trace("CURRENT_RECORD_ZERO" if not one else "CURRENT_RECORD_MANY" if len(one)!=1 else "CURRENT_RECORD_COMPONENT_EXACT" if one[0][1]==wanted else "CURRENT_RECORD_COMPONENT_OTHER")
        need(len(one)==1 and one[0][1]==wanted)
        all_records+=one
    trace("CURRENT_RECORD_UNIQUE")
    need(len(set(all_records))==1)
    trace("CURRENT_FOCUS_DUMP")
    focus=[l for l in shell("dumpsys","window").splitlines() if "mCurrentFocus=" in l]
    trace("CURRENT_FOCUS_ZERO" if not focus else "CURRENT_FOCUS_ONE" if len(focus)==1 else "CURRENT_FOCUS_MANY")
    need(len(focus)==1)
    focus_components=re.findall(r"(?<![A-Za-z0-9_.$/])([A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+)(?=\s|\}|$)",focus[0])
    trace("CURRENT_FOCUS_COMPONENT")
    need(len(focus_components)==1 and normal(focus_components[0])==wanted)
    trace("CURRENT_RECORD_VERIFIED")
    return all_records[0]

def wait_current(wanted, seconds=20):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        try: return current(wanted)
        except Hold: time.sleep(.4)
    raise Hold()

pinned_main=None
pinned_pid=None
pinned_picker=None
dead_picker=False

from active_instrumentation_parser import (active_section, controller_fields as parse_controller_fields,
    active_instrumentation_oracle, Hold as InstrumentationParseHold)
controller_active_expected=False

def instrumentation_section():
    # No package filter, no unsupported "instrumentation" subcommand.
    try:
        return active_section(shell("dumpsys","activity","processes",cap=2*1024*1024,seconds=20),trace)
    except InstrumentationParseHold:
        raise Hold() from None

def controller_fields(section):
    try:return parse_controller_fields(section,trace,picker)
    except InstrumentationParseHold:raise Hold() from None

def no_active_instrumentation():
    trace("NO_ACTIVE_INSTRUMENTATION")
    section=instrumentation_section()
    if controller_active_expected:
        controller_fields(section)
    else:
        need(not section)
    trace("NO_ACTIVE_INSTRUMENTATION_VERIFIED")

def target_absent(old):
    # Only the exact package on the owned emulator. Detect any target process
    # or suffix, or PID reuse, rather than taking stronger process action.
    trace("B2_TARGET_ABSENCE_PS")
    listing=shell("ps","-A","-o","PID,NAME")
    found=[]
    old_pid_seen=False
    rows=listing.splitlines()
    need(bool(rows) and rows[0].split()==["PID","NAME"])
    for line in rows[1:]:
        cells=line.split(None,1)
        need(len(cells)==2 and re.fullmatch("[1-9][0-9]{0,8}",cells[0]) is not None)
        if cells[0]==old[0]:
            old_pid_seen=True
        name=cells[1]
        if name==TARGET or name.startswith(TARGET+":"):
            need(name==TARGET)
            found.append(cells[0])
    if found:
        if found!=[old[0]] or exact_main_pid()!=old:
            trace("B2_TARGET_RESTART_BEFORE_SAVE")
            raise Hold()
        return False
    need(not old_pid_seen)
    p=subprocess.run(base+["shell","pidof",TARGET],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=15)
    need(p.returncode==1 and not p.stdout.strip() and not p.stderr.strip())
    trace("B2_TARGET_ABSENCE_VERIFIED")
    return True

def _external_owner(wanted):
    # Binding persists across the entire external picker interval, not merely
    # within each local selector read. Current task/record and target PID,
    # UID/start are rechecked before every snapshot or actual input.
    trace("EXTERNAL_PIN_PRESENT")
    need(pinned_main is not None and pinned_pid is not None)
    expected=pinned_main if wanted==MAIN else pinned_picker if wanted==component else None
    if dead_picker:
        owned()
    need(expected is not None and current(wanted)==expected)
    if dead_picker:
        need(wanted==component and target_absent(pinned_pid))
    else:
        need(exact_main_pid()==pinned_pid)
    no_active_instrumentation()
    trace("EXTERNAL_OWNER_VERIFIED")
    return expected

def external_owner(wanted):
    try:
        return _external_owner(wanted)
    except Hold:
        # Once the original process is proven absent, an observed ownership
        # failure cannot be treated as a transient selector miss.
        if dead_picker:
            raise DeadPickerFatal() from None
        raise

def stopped_record(dump,main_rec,report):
    # Android14 TaskFragment prints "Hist " and ActivityRecord adds " #";
    # older full history uses "Hist" then " #". Both have a literal "* ".
    # Do not accept brief/unstarred or arbitrary whitespace variants.
    need(0<len(dump.encode("utf-8"))<=262144 and
         "DUMP TIMEOUT" not in dump and "DUMP TRUNCATED" not in dump)
    full=re.compile(r"(?m)^([ \t]*)\* Hist {1,2}#[0-9]+: ActivityRecord\{([0-9a-fA-F]+) u0 ([A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+) t([0-9]+)( f\})?( isExiting)?\}$")
    headers=list(full.finditer(dump))
    suspicious=re.findall(r"(?m)^[ \t]*\* Hist[^\n]*$",dump)
    brief=re.findall(r"(?m)^[ \t]*Hist(?:[ \t#]|$)[^\n]*$",dump)
    need(len(suspicious)==len(headers) and not brief)
    report("STOPPED_HISTORY_HEADERS_ZERO" if not headers else "STOPPED_HISTORY_HEADERS_ONE" if len(headers)==1 else "STOPPED_HISTORY_HEADERS_MANY")
    hits=[]
    for x in headers:
        rec=(x.group(2),normal(x.group(3)),x.group(4))
        # Exact complete target record: no finishing/exiting suffix. Only
        # the two known AOSP flags are recognized on unrelated boundaries.
        if rec[1]!=main_rec[1]:
            continue
        need(rec==main_rec and x.group(5) is None and x.group(6) is None)
        indent=x.group(1)
        lines=[]
        boundary=False
        for line in dump[x.end():].splitlines():
            if line.strip() and len(line)-len(line.lstrip(" \t"))<=len(indent):
                boundary=True
                break
            lines.append(line)
        hits.append((indent,lines,boundary))
    report("STOPPED_HISTORY_MATCH_ZERO" if not hits else "STOPPED_HISTORY_MATCH_ONE" if len(hits)==1 else "STOPPED_HISTORY_MATCH_MANY")
    need(len(hits)==1)
    indent,lines,boundary=hits[0]
    report("STOPPED_BODY_BOUNDARY" if boundary else "STOPPED_BODY_NO_BOUNDARY")
    need(boundary)
    block="\n".join(lines)
    report("STOPPED_BODY_NONEMPTY" if block.strip() else "STOPPED_BODY_EMPTY")
    # Raw Android 14 ActivityRecord.dumpActivity: innerPrefix = prefix + two spaces.
    direct_prefix=indent+"  "
    direct=[line[len(direct_prefix):] for line in lines if line.startswith(direct_prefix) and
            len(line)>len(direct_prefix) and line[len(direct_prefix)] not in (" ","\t")]
    for field,expected in (("state","STOPPED"),("finishing","false"),("mAppStopped","true"),
                           ("mVisibleRequested","false"),("mVisible","false"),("mClientVisible","false")):
        prefixes=re.findall(r"(?<![A-Za-z0-9_])"+field+r"\s*=",block)
        vals=re.findall(r"(?<![A-Za-z0-9_])"+field+r"=([A-Za-z0-9_]+)(?=\s|$)",block)
        status="MALFORMED" if len(prefixes)!=len(vals) else "EXACT" if vals==[expected] else "MISSING" if not vals else "OTHER" if len(vals)==1 else "MANY"
        report("STOPPED_FIELD_"+field.upper()+"_"+status)
        need(len(prefixes)==len(vals) and vals==[expected])
    # API34 omits the older stopped token. If present it may not contradict
    # the explicit mAppStopped=true and STOPPED state in this same record.
    old_prefixes=re.findall(r"(?<![A-Za-z0-9_])stopped\s*=",block)
    older=re.findall(r"(?<![A-Za-z0-9_])stopped=([A-Za-z0-9_]+)(?=\s|$)",block)
    report("STOPPED_LEGACY_MALFORMED" if len(old_prefixes)!=len(older) else "STOPPED_LEGACY_ABSENT" if not older else "STOPPED_LEGACY_EXACT" if older==["true"] else "STOPPED_LEGACY_OTHER")
    need(len(old_prefixes)==len(older) and (not older or older==["true"]))
    state_lines=[line for line in direct if re.match(r"^state=STOPPED(?:\s|$)",line)]
    report("STOPPED_STATE_LINE_ZERO" if not state_lines else "STOPPED_STATE_LINE_ONE" if len(state_lines)==1 else "STOPPED_STATE_LINE_MANY")
    need(len(state_lines)==1 and re.search(r"(?:^| )finishing=false(?: |$)",state_lines[0]))
    need(direct.count("mAppStopped=true")==1)
    visibility=[line for line in direct if re.match(r"^mVisibleRequested=false mVisible=false mClientVisible=false(?:\s|$)",line)]
    report("STOPPED_VISIBILITY_LINE_ZERO" if not visibility else "STOPPED_VISIBILITY_LINE_ONE" if len(visibility)==1 else "STOPPED_VISIBILITY_LINE_MANY")
    need(len(visibility)==1)
    report("STOPPED_RECORD_FIELDS_VERIFIED")

def stopped_record_oracle():
    # Harmless fixed synthetic records only, no device, shell, process or UI.
    expected=("abc",MAIN,"42")
    head="  * Hist  #0: ActivityRecord{abc u0 "+MAIN+" t42}\n"
    state="    state=STOPPED delayedResume=false finishing=false\n"
    app="    mAppStopped=true\n"
    vis="    mVisibleRequested=false mVisible=false mClientVisible=false reportedDrawn=true\n"
    tail="  * Hist  #1: ActivityRecord{def u0 com.example.synthetic/.Other t42}\n    state=RESUMED finishing=false\n"
    good=head+state+app+vis+tail
    positives=[good,good.replace("Hist  #0","Hist #0"),
               good.replace("state=STOPPED ","state=STOPPED stopped=true "),
               good.replace(tail,tail.replace("t42}","t42 f}}")),
               good.replace(tail,tail.replace("t42}","t42 isExiting}"))]
    negatives=[
        good.replace("* Hist  #0","  Hist  #0"),
        good.replace("Hist  #0","Hist   #0"),
        good.replace("t42}","t43}",1),
        good.replace("{abc ","{abd ",1),
        good.replace(state,state.replace("STOPPED","PAUSED")),
        good.replace(state,state.replace("finishing=false","finishing=true")),
        good.replace(state,state+"    state=STOPPED finishing=false\n"),
        good.replace(app,""),
        good.replace(app,"    mAppStopped=false\n"),
        good.replace(app,app+app),
        good.replace(app,app+"    mAppStopped=false\n"),
        good.replace(vis,""),
        good.replace(vis,vis.replace("mVisible=false","mVisible=true")),
        good.replace(vis,vis.replace("mVisibleRequested=false","mVisibleRequested=true")),
        good.replace(vis,vis.replace("mClientVisible=false","mClientVisible=true")),
        good.replace(vis,vis+vis),
        good.replace(vis,vis.replace("mVisible=false ","")),
        good.replace(state,state.replace("state=STOPPED ","state=STOPPED stopped=false ")),
        good.replace(state,state.replace("state=STOPPED ","state=STOPPED stopped=true stopped=true ")),
        head+state+app+tail+"    "+vis.lstrip(),
        head+state+app+vis,
        good+head+state+app+vis+tail,
        good+"\nDUMP TIMEOUT"
    ]
    # A malformed field assignment must not disappear beside a valid singleton.
    for key,value in (("state","STOPPED"),("finishing","false"),("mAppStopped","true"),
                      ("mVisibleRequested","false"),("mVisible","false"),("mClientVisible","false")):
        negatives.append(good.replace(tail,"    "+key+"="+value+"!\n"+tail))
    negatives.extend([
        good.replace(tail,"    mAppStopped=false!\n"+tail),
        good.replace(tail,"    mAppStopped =true\n"+tail),
        good.replace(tail,"    stopped=false!\n"+tail),
        good.replace(state,state.replace("state=STOPPED ","state=STOPPED stopped=true ")).replace(tail,"    stopped=false!\n"+tail),
        good.replace(tail,"  * Hist #2: missing-record-brace\n"+tail),
        good.replace(tail,"  * Hist #2: ActivityRecord{abc u0 "+MAIN+" t42\n"+tail),
        good.replace(tail,"  * Hist #2: ActivityRecord{def u0 com.example.synthetic/.Other t42\n"+tail),
        good.replace(tail,"  * Hist #2: ActivityRecord abc u0 "+MAIN+" t42}\n"+tail),
        good.replace(head,head.replace("t42}","t42 malformed}")),
        good.replace(head,head.replace("t42}","t42 f}}")),
        good.replace(head,head.replace("t42}","t42 isExiting}")),
        good.replace(head,head.replace("t42}","t42}}")),
        good+head.replace("* Hist","  Hist")+state+app+vis+tail,
        good+head.replace("{abc ","{abd ")+state+app+vis+tail,
        good.replace(tail,tail.replace("t42}","t42 malformed}")),
        good+head.replace("t42}","t43}")+state+app+vis+tail
    ])
    # Equal fields under one-space/deeper/tab indentation are not the direct record fields.
    for line in (state,app,vis):
        negatives.append(good.replace(line,line[1:]))
        negatives.append(good.replace(line," "+line))
    negatives.append(good.replace(vis,"   \t"+vis.lstrip()))
    quiet=lambda _:None
    for value in positives:
        stopped_record(value,expected,quiet)
    for value in negatives:
        try:
            stopped_record(value,expected,quiet)
        except Hold:
            continue
        raise Hold()
    print("QA_RECOVERY_B1_STOPPED_PARSER_ORACLE=PASS;5 positive;52 negative",flush=True)

def stopped_main(main_rec,picker_rec,pid_identity):
    trace("STOPPED_OWNED_PREFLIGHT")
    owned()
    trace("STOPPED_EXACT_TASK_PID")
    need(external_owner(component)==picker_rec and main_rec[2]==picker_rec[2] and
         exact_main_pid()==pid_identity)
    trace("STOPPED_EXACT_TASK_PID_VERIFIED")
    trace("STOPPED_HISTORY_DUMP")
    dump=shell("dumpsys","activity","activities")
    stopped_record(dump,main_rec,trace)
    trace("STOPPED_ADJ_READ")
    adj=shell("run-as",TARGET,"cat","/proc/"+pid_identity[0]+"/oom_score_adj")
    valid=re.fullmatch("[0-9]{1,4}",adj) is not None
    trace("STOPPED_ADJ_FORMAT_EXACT" if valid else "STOPPED_ADJ_FORMAT_OTHER")
    bucket="PREVIOUS" if valid and int(adj)==700 else "CACHED" if valid and 900<=int(adj)<=1000 else "OTHER"
    trace("STOPPED_ADJ_"+bucket)
    need(valid and (int(adj)==700 or 900<=int(adj)<=1000))
    trace("STOPPED_FINAL_EXACT")
    need(external_owner(component)==picker_rec and exact_main_pid()==pid_identity)
    trace("STOPPED_FINAL_VERIFIED")
    return "CACHED" if int(adj)>=900 else "PREVIOUS"

def snap(wanted, compressed=False):
    need(type(compressed) is bool)
    trace("SNAPSHOT_OWNER_PRE")
    expected=external_owner(wanted)
    trace("SNAPSHOT_FRESH_PATH")
    shell("test","!","-e",DUMP);shell("test","!","-L",DUMP)
    trace("SNAPSHOT_DUMP")
    if compressed:
        out=shell("uiautomator","dump","--compressed",DUMP,seconds=30)
    else:
        out=shell("uiautomator","dump",DUMP,seconds=30)
    need("dumped to:" in out.lower())
    trace("SNAPSHOT_READ")
    data=raw(base+["exec-out","cat",DUMP],512*1024)
    trace("SNAPSHOT_REMOVE_OWNED")
    shell("rm","-f",DUMP)
    trace("SNAPSHOT_PARSE")
    need(b"<!" not in data)
    root=XML.fromstring(data)
    need(root.tag=="hierarchy" and any(n.get("package")==wanted.split("/")[0] for n in root.iter("node")))
    trace("SNAPSHOT_OWNER_POST")
    need(external_owner(wanted)==expected)
    trace("SNAPSHOT_VERIFIED")
    return root

def bounds(n):
    m=re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",n.get("bounds",""))
    need(m is not None)
    x,y,r,b=map(int,m.groups())
    need(0<=x<r<=W and 0<=y<b<=H)
    return x,y,r,b

def nodes(root,pkg,label,attr="text"):
    return [n for n in root.iter("node") if n.get("package")==pkg and n.get(attr)==label]

def lineage(root,n):
    parents={c:p for p in root.iter() for c in p}
    out=[]
    while n in parents:
        out.append(n)
        n=parents[n]
    return out

def signature(root,n):
    parents={c:p for p in root.iter() for c in p}
    out=[]
    while n in parents:
        p=parents[n]
        out.append((list(p).index(n),n.get("package"),n.get("class"),n.get("resource-id","")))
        n=p
    return tuple(reversed(out))

def contains(a,b):
    return a[0]<=b[0]<b[2]<=a[2] and a[1]<=b[1]<b[3]<=a[3]

def clickable(root,pkg,label,attr="text"):
    hits=nodes(root,pkg,label,attr)
    if not hits:return None
    need(len(hits)==1)
    n=hits[0]; bb=bounds(n)
    need(n.get("enabled")=="true")
    for owner in lineage(root,n)[:4]:
        need(owner.get("package")==pkg)
        if owner.get("clickable")=="true":
            ob=bounds(owner)
            need(owner.get("enabled")=="true" and contains(ob,bb) and ob[3]-ob[1]<H//2)
            return owner
    raise Hold()

def await_node(wanted, finder, seconds=20):
    deadline=time.monotonic()+seconds
    while time.monotonic()<deadline:
        try:
            root=snap(wanted); n=finder(root)
            if n is not None and n is not False:return root,n
            if dead_picker and n is False:
                raise DeadPickerFatal()
        except Hold:
            if dead_picker:
                raise DeadPickerFatal() from None
        time.sleep(.3)
    raise Hold()

def act(wanted,finder):
    root,n=await_node(wanted,finder)
    b=bounds(n); sig=signature(root,n); r2=snap(wanted); n2=finder(r2)
    need(n2 is not None and bounds(n2)==b and signature(r2,n2)==sig)
    external_owner(wanted)
    shell("input","tap",str((b[0]+b[2])//2),str((b[1]+b[3])//2))

def visible(wanted,label,attr="text"):
    pkg=wanted.split("/")[0]
    def finder(root):
        hits=nodes(root,pkg,label,attr)
        if not hits:return None
        need(len(hits)==1); bounds(hits[0]); return hits[0]
    return await_node(wanted,finder)

def scroll_find(wanted,label,attr="text",tap=True):
    pkg=wanted.split("/")[0]
    def finder(root):
        if tap:return clickable(root,pkg,label,attr)
        hits=nodes(root,pkg,label,attr)
        if not hits:return None
        need(len(hits)==1); bounds(hits[0]); return hits[0]
    for step in range(6):
        root=snap(wanted)
        if finder(root) is not None:
            if tap:act(wanted,finder)
            return
        need(step<5)
        def list_node(r):
            lists=[n for n in r.iter("node") if n.get("package")==pkg and n.get("scrollable")=="true" and n.get("enabled")=="true"]
            need(len(lists)==1)
            b=bounds(lists[0])
            need(b[3]-b[1]>=150)
            return lists[0]
        n=list_node(root); b=bounds(n); sig=signature(root,n)
        second=snap(wanted); n2=list_node(second)
        need(bounds(n2)==b and signature(second,n2)==sig)
        external_owner(wanted)
        x=(b[0]+b[2])//2; delta=b[3]-b[1]
        shell("input","swipe",str(x),str(b[1]+int(delta*.78)),str(x),str(b[1]+int(delta*.22)),"350")
        time.sleep(.4)
    raise Hold()

def provider_absent():
    trace("PROVIDER_ABSENCE_OWNED")
    owned()
    trace("PROVIDER_ABSENCE_UID")
    uid(TEST)
    trace("PROVIDER_ABSENCE_PATHS")
    shell("run-as "+TEST+" sh -c 'test ! -e app_qa-recovery-documents/good.json && test ! -L app_qa-recovery-documents/good.json && test ! -e app_qa-recovery-documents/denied.json && test ! -L app_qa-recovery-documents/denied.json && test ! -e shared_prefs/qa-recovery-receipts.xml && test ! -L shared_prefs/qa-recovery-receipts.xml'")
    trace("PROVIDER_ABSENCE_VERIFIED")

def dead_picker_fatal_oracle():
    # Pure synthetic calls to the SAME owner/await/action path. The mocked
    # input trap must remain untouched; no adb, OS or device call is possible.
    names=("owned","current","target_absent","no_active_instrumentation","snap","shell",
           "pinned_main","pinned_pid","pinned_picker","dead_picker","trace")
    g=globals(); saved={name:g[name] for name in names}
    called={"snapshot":0,"input":0}
    sentinel=object()
    def fail(*args):
        raise Hold()
    def input_trap(*args,**kwargs):
        called["input"]+=1
        raise AssertionError("synthetic input reached")
    def fake_snapshot(wanted):
        called["snapshot"]+=1
        external_owner(wanted)
        return sentinel
    def shell_free_snapshot(wanted):
        called["snapshot"]+=1
        return sentinel
    def reset():
        g.update(owned=lambda:None,current=lambda wanted:g["pinned_picker"],
                 target_absent=lambda old:True,no_active_instrumentation=lambda:None,
                 snap=fake_snapshot,shell=input_trap,pinned_main=("main",),
                 pinned_pid=("old",),pinned_picker=("picker",),dead_picker=True,
                 trace=lambda stage:None)
        called.update(snapshot=0,input=0)
    def terminal(finder):
        try:
            act(component,finder)
        except DeadPickerFatal:
            need(called=={"snapshot":1,"input":0})
        else:
            raise Hold()
    try:
        # Ownership drift observed once followed by hypothetical recovery
        # must never reach the second snapshot or input.
        for key,value in (("owned",fail),("current",lambda wanted:("wrong",)),
                          ("target_absent",lambda old:False),("target_absent",fail),
                          ("no_active_instrumentation",fail)):
            reset()
            original=g[key]
            attempts=[0]
            def once(*args):
                attempts[0]+=1
                return value(*args) if attempts[0]==1 else original(*args)
            g[key]=once
            terminal(lambda root:sentinel)
            need(attempts==[1])
        reset()
        def failing_snapshot(wanted):
            called["snapshot"]+=1
            raise Hold()
        g["snap"]=failing_snapshot
        terminal(lambda root:sentinel)
        reset(); g["snap"]=shell_free_snapshot
        terminal(fail)
        reset(); g["snap"]=shell_free_snapshot
        terminal(lambda root:False)
        # A legitimate finder-not-ready None may poll in dead-picker mode.
        reset()
        need(await_node(component,lambda root:None if called["snapshot"]==1 else sentinel)==(sentinel,sentinel))
        need(called=={"snapshot":2,"input":0})
        # The inherited non-dead picker Hold polling behavior stays intact.
        reset(); g["dead_picker"]=False
        def live_snapshot(wanted):
            called["snapshot"]+=1
            if called["snapshot"]==1:raise Hold()
            return sentinel
        g["snap"]=live_snapshot
        need(await_node(component,lambda root:sentinel)==(sentinel,sentinel))
        need(called=={"snapshot":2,"input":0})
    finally:
        g.update(saved)
    print("QA_RECOVERY_B2_DEAD_PICKER_FATAL_ORACLE=PASS;8 terminal;2 allowed polls;0 inputs",flush=True)

# B2 V5 no-kill self-target controller read-only diagnostic.
from recovery_process_b2 import run_b2
try:
    stopped_record_oracle()
    dead_picker_fatal_oracle()
    try:active_instrumentation_oracle()
    except InstrumentationParseHold:raise Hold() from None
    run_b2(sys.modules[__name__])
except (Hold,DeadPickerFatal,ValueError,IndexError,XML.ParseError,OSError,subprocess.TimeoutExpired):
    print("QA_RECOVERY_B2_LAST_STEP="+last_diagnostic,flush=True)
    raise SystemExit("QA_RECOVERY_CONTROLLER_DIAGNOSTIC_HOLD") from None
