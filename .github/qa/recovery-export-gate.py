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
import xml.etree.ElementTree as ET

adb, serial, source, picker, component, avd = sys.argv[1:]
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
    seen_observations = []
    title_diagnostics = []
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

    def title_diagnostic(value):
        fields = value.split(";")
        require(len(value)<=6000 and len(fields)==8 and fields[0]=="GOOD" and
                fields[1]==str(len(title_diagnostics)+1) and len(title_diagnostics)<2 and
                bool(expected_observations) and seen_markers[-1:]==["GOOD_ROOT_TAP"], "QA_TITLE_DIAGNOSTIC_ORDER")
        owner,profile,gc,dc,gd,dd=fields[2:]
        if owner=="UNCONFIRMED":
            require(fields[3:]==["UNKNOWN","NA","NA","NA","NA"], "QA_TITLE_DIAGNOSTIC_OWNER")
        else:
            require(owner=="EXACT" and profile in ("OPEN","CLOSED","UNKNOWN"), "QA_TITLE_DIAGNOSTIC_PROFILE")
            ids={"NONE","ANDROID_TITLE","OTHER","toolbar","horizontal_breadcrumb","breadcrumb",
                 "header_title","header_container","app_bar","title","roots_list","container_roots",
                 "drawer_roots","roots_toolbar","container_save"}
            for count,data in ((gc,gd),(dc,dd)):
                require(count in ("0","1","2","3","4","MANY"), "QA_TITLE_DIAGNOSTIC_COUNT")
                if count in ("0","MANY"):
                    require(data=="NA", "QA_TITLE_DIAGNOSTIC_EMPTY")
                    continue
                nodes=data.split("|")
                require(len(nodes)==int(count) and nodes==sorted(nodes), "QA_TITLE_DIAGNOSTIC_NODES")
                for node in nodes:
                    cells=node.split(",")
                    require(len(cells)==5 and cells[0] in ids and cells[1] in ("TEXT","BUTTON","LAYOUT","OTHER") and
                            cells[2] in ("YES","NO") and cells[3] in ("YES","NO"), "QA_TITLE_DIAGNOSTIC_NODE")
                    chain=cells[4].split("+")
                    require(1<=len(chain)<=10 and all(x in ids or x=="FOREIGN" for x in chain),
                            "QA_TITLE_DIAGNOSTIC_CHAIN")
        title_diagnostics.append(value)
        print("QA_RECOVERY_TITLE_DIAGNOSTIC="+value,flush=True)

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
                elif set(bundle) == {"qa_picker_observation"}:
                    observation(bundle["qa_picker_observation"])
                elif set(bundle) == {"qa_title_diagnostic"}:
                    title_diagnostic(bundle["qa_title_diagnostic"])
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
                if code == "0" and expected_observations:
                    raise SystemExit("QA_TITLE_DIAGNOSTIC_ONLY_NO_ACCEPTANCE")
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
            seen_markers == list(markers), "QA_TEST_COMPLETION")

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

instrument("cn.levanll.inventory.ui.RecoveryExportIntentTest",
    "exactCreateDocumentOpenableJsonWithoutPathOrGrantPersistenceRequest", (), 90)
instrument("cn.levanll.inventory.qa.RecoveryPickerRegistryQaTest",
    "exactRegistryCallbackAndRetiredTombstoneCannotRebind", ("REGISTRY_TOMBSTONE",), 90)
provider_diagnostics("BEFORE")
try:
    instrument("cn.levanll.inventory.qa.RecoveryExportActivityQaTest",
        "actualSystemPickerExportCancelAndDeniedReadPreserveAllSyntheticData",
        ("TEST_BODY_ENTER", "PREFLIGHT_ARGUMENT", "PREFLIGHT_TARGET_ID", "PREFLIGHT_TEST_ID",
         "PREFLIGHT_DB_ABSENT", "PREFLIGHT_PREFS_ABSENT", "PREFLIGHT_PICKER_PIN", "FRESH_OWNED",
         "SEED_BEGIN", "SEED_COMPLETE", "ACTIVITY_READY", "BASELINE", "RECOVERY_ROUTE",
         "GOOD_DISCLOSURE", "GOOD_PICKER_VISIBLE", "GOOD_DRAWER_BEGIN", "GOOD_DRAWER_NORMALIZED",
         "GOOD_OPEN_SENT", "GOOD_DRAWER_OPEN", "GOOD_ROOT_TAP", "GOOD_ROOT_SELECTED", "GOOD_ROOT_READY", "GOOD_PICKER_RETURN",
         "GOOD_DOCUMENT_EXACT", "CANCEL_DISCLOSURE", "CANCEL_PICKER_VISIBLE", "CANCEL_DRAWER_BEGIN",
         "CANCEL_DRAWER_NORMALIZED", "CANCEL_PICKER_RETURN", "PICKER_CANCEL_NO_WRITE",
         "DENIED_DISCLOSURE", "DENIED_PICKER_VISIBLE", "DENIED_DRAWER_BEGIN", "DENIED_DRAWER_NORMALIZED",
         "DENIED_OPEN_SENT", "DENIED_DRAWER_OPEN", "DENIED_ROOT_TAP", "DENIED_ROOT_SELECTED", "DENIED_ROOT_READY",
         "DENIED_PICKER_RETURN", "DENIED_READ_UNVERIFIED", "SOURCE_PREFS_UNCHANGED"), 360)
finally:
    provider_diagnostics("AFTER")

# Only test APK-private synthetic provider output, not the target app database.
# The host reads the exact fixed path via its verified installed debuggable test UID.
package = "cn.levanll.inventory.next.test"
path = "app_qa-recovery-documents/good.json"
length = subprocess.run(base + ["shell", "run-as", package, "stat", "-c", "%s", path],
    stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=15).stdout.decode("ascii").strip()
require(re.fullmatch("[1-9][0-9]{0,6}", length) is not None and int(length) <= MAX_DOC, "QA_DOCUMENT_LENGTH")
raw = subprocess.run(base + ["exec-out", "run-as", package, "cat", path],
    stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=20).stdout
require(len(raw) == int(length), "QA_DOCUMENT_READ_LENGTH")
sys.path.insert(0, str(pathlib.Path(source) / "scripts"))
from inventory_recovery_contract import decode_snapshot, encode_snapshot
payload, warnings = decode_snapshot(raw)
expected, _ = decode_snapshot((pathlib.Path(source) / "scripts/recovery_contract_fixture_v1.json").read_bytes())
# The original Room fixture stores positive zero; the wire-only reference uses negative zero.
for item in expected["tables"]["item"]:
    item["low_threshold"] = "0000000000000000"
stamp = "1760000000000"
expected["tables"]["item"].insert(1, {"id":"12", "name":"Synthetic retained zero", "spec":"",
    "unit":"g","barcode":None,"category_id":"3","quantity":"0000000000000000",
    "low_threshold":"0000000000000000","image_uri":None,"note":"Synthetic retained note",
    "expiry_enabled":False,"production_date":None,"shelf_life_days":None,
    "created_at":stamp,"updated_at":stamp,"deleted_at":None})
for rid, kind, delta, before, after, note in (
    ("25","IN","3ff0000000000000","0000000000000000","3ff0000000000000","Synthetic retained inbound"),
    ("26","OUT","bff0000000000000","3ff0000000000000","0000000000000000","Synthetic retained outbound")):
    expected["tables"]["stock_record"].append({"id":rid,"item_id":"12","type":kind,"delta":delta,
        "before_qty":before,"after_qty":after,"batch_id":None,"reason":"MANUAL","note":note,
        "reverted_by":None,"created_at":stamp})
expected["counts"]["item"] = 3
expected["counts"]["stock_record"] = 6
expected["sequences"]["stock_record"] = "30"
expected["created_at"] = payload["created_at"]
expected["app_version"] = "1.4.1"
require(payload == expected and encode_snapshot(expected) == raw, "QA_HOST_TYPED_DOCUMENT_MISMATCH")
print("QA_RECOVERY_DOCUMENT_SHA256=" + hashlib.sha256(raw).hexdigest(), flush=True)
print("QA_RECOVERY_DOCUMENT_BYTES=" + str(len(raw)), flush=True)
print("QA_RECOVERY_HOST_CANONICAL=PASS", flush=True)
print("QA_RECOVERY_PRIMARY_RUNTIME=PASS; 3 exact methods; zero skipped; compact/process recreation not exercised", flush=True)
