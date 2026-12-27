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

adb, serial, source, picker, component, avd, profile = sys.argv[1:]
if profile != '320-2':
    raise SystemExit('QA_COMPACT_PROFILE')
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
        "-e", "expectedPickerPackage", picker, "-e", "expectedPickerComponent", component,
        "-e", "compactProfile", profile, runner]
    proc = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    selector = selectors.DefaultSelector()
    bundle = {}
    seen_markers = []
    seen_observations = []
    scans = {"GOOD": 0, "DENIED": 0}
    scrolls = {"GOOD": 0, "DENIED": 0}
    ended = set()
    expected_observations = [
        ('GOOD','INITIAL'), ('GOOD','NORMALIZED'), ('GOOD','OPEN_CONFIRMED'), ('GOOD','ROOT_SELECTED'),
        ('DENIED','INITIAL'), ('DENIED','NORMALIZED'), ('DENIED','OPEN_CONFIRMED'), ('DENIED','ROOT_SELECTED')]
    require(method == 'actualCompactRecoveryTwoConsentBilingualNoWrite', "QA_COMPACT_METHOD")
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
            seen_markers == list(markers), "QA_TEST_COMPLETION")

instrument("cn.levanll.inventory.qa.RecoveryExportActivityQaTest",
    "actualCompactRecoveryTwoConsentBilingualNoWrite",
    ("COMPACT_BODY", "PREFLIGHT_ARGUMENT", "PREFLIGHT_TARGET_ID", "PREFLIGHT_TEST_ID",
     "PREFLIGHT_DB_ABSENT", "PREFLIGHT_PREFS_ABSENT", "PREFLIGHT_PICKER_PIN", "FRESH_OWNED",
     "SEED_BEGIN", "SEED_COMPLETE", "COMPACT_GEOMETRY", "COMPACT_BASELINE",
     "ZH_DISCLOSURE_TEXT", "ZH_COMPACT_ACTIONS",
     "GOOD_DISCLOSURE", "GOOD_PICKER_VISIBLE", "GOOD_DRAWER_BEGIN", "GOOD_DRAWER_NORMALIZED",
     "GOOD_OPEN_SENT", "GOOD_DRAWER_OPEN",
     "GOOD_ROOT_CLICK_WAIT", "GOOD_ROOT_CLICK_UNIQUE", "GOOD_ROOT_CLICK_FIRST_DRAWER", "GOOD_ROOT_CLICK_FIRST_LABEL", "GOOD_ROOT_CLICK_FIRST_OWNER", "GOOD_ROOT_CLICK_FIRST_LOCATOR", "GOOD_ROOT_CLICK_FIRST_VERIFIED", "GOOD_ROOT_CLICK_SECOND_DRAWER", "GOOD_ROOT_CLICK_SECOND_LABEL", "GOOD_ROOT_CLICK_SECOND_OWNER", "GOOD_ROOT_CLICK_SECOND_LOCATOR", "GOOD_ROOT_CLICK_SECOND_VERIFIED", "GOOD_ROOT_CLICK_BOUNDS_CHECK", "GOOD_ROOT_CLICK_BOUNDS_MATCH", "GOOD_ROOT_CLICK_LOCATOR_CHECK", "GOOD_ROOT_CLICK_LOCATOR_MATCH", "GOOD_ROOT_CLICK_FINAL_OWNER", "GOOD_ROOT_CLICK_FINAL_DRAWER", "GOOD_ROOT_CLICK_TAP_ATTEMPT", "GOOD_ROOT_CLICK_TAP_RETURNED",
     "GOOD_ROOT_TAP", "GOOD_ROOT_TITLE_PROFILE",
     "GOOD_ROOT_SELECTED", "GOOD_ROOT_READY", "GOOD_PICKER_RETURN",
     "ZH_CONFIRM_MEASURED_ZERO_IO", "ZH_CANCEL_UNCHANGED", "COMPACT_LANGUAGE_SWITCH",
     "EN_DISCLOSURE_TEXT", "EN_COMPACT_ACTIONS",
     "DENIED_DISCLOSURE", "DENIED_PICKER_VISIBLE", "DENIED_DRAWER_BEGIN", "DENIED_DRAWER_NORMALIZED",
     "DENIED_OPEN_SENT", "DENIED_DRAWER_OPEN",
     "DENIED_ROOT_CLICK_WAIT", "DENIED_ROOT_CLICK_UNIQUE", "DENIED_ROOT_CLICK_FIRST_DRAWER", "DENIED_ROOT_CLICK_FIRST_LABEL", "DENIED_ROOT_CLICK_FIRST_OWNER", "DENIED_ROOT_CLICK_FIRST_LOCATOR", "DENIED_ROOT_CLICK_FIRST_VERIFIED", "DENIED_ROOT_CLICK_SECOND_DRAWER", "DENIED_ROOT_CLICK_SECOND_LABEL", "DENIED_ROOT_CLICK_SECOND_OWNER", "DENIED_ROOT_CLICK_SECOND_LOCATOR", "DENIED_ROOT_CLICK_SECOND_VERIFIED", "DENIED_ROOT_CLICK_BOUNDS_CHECK", "DENIED_ROOT_CLICK_BOUNDS_MATCH", "DENIED_ROOT_CLICK_LOCATOR_CHECK", "DENIED_ROOT_CLICK_LOCATOR_MATCH", "DENIED_ROOT_CLICK_FINAL_OWNER", "DENIED_ROOT_CLICK_FINAL_DRAWER", "DENIED_ROOT_CLICK_TAP_ATTEMPT", "DENIED_ROOT_CLICK_TAP_RETURNED",
     "DENIED_ROOT_TAP", "DENIED_ROOT_TITLE_PROFILE",
     "DENIED_ROOT_SELECTED", "DENIED_ROOT_READY", "DENIED_PICKER_RETURN",
     "EN_CONFIRM_MEASURED_ZERO_IO", "EN_CANCEL_UNCHANGED",
     "COMPACT_SOURCE_PREFS_UNCHANGED", "COMPACT_POST_CLOSE_UNCHANGED"), 540)

# Independent read-only test-provider receipt. No target app private data,
# retained URI grant assumption, arbitrary paths, provider document reads
# or permissions changes. Only fixed test APK package/UID and known files.
package = "cn.levanll.inventory.next.test"
def bounded(command, cap=4096):
    p = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=15)
    require(p.returncode == 0 and len(p.stdout) <= cap, "QA_PROVIDER_RECEIPT_COMMAND")
    return p.stdout
def shell(*args, cap=4096):
    return bounded(base + ["shell", *args], cap).decode("utf-8", "strict").strip()
def owner():
    devices = bounded([adb, "devices"]).decode("ascii").splitlines()
    require(serial == "emulator-5562" and devices and devices[0] == "List of devices attached" and
        [x.split() for x in devices[1:] if x.strip()] == [[serial, "device"]], "QA_PROVIDER_RECEIPT_SERIAL")
    require(bounded(base + ["emu", "avd", "name"]).decode("ascii").splitlines() == [avd,"OK"], "QA_PROVIDER_RECEIPT_AVD")
    require(shell("getprop","ro.build.fingerprint") == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" and
        shell("getprop","ro.build.version.sdk") == "34" and shell("getprop","ro.build.type") == "userdebug" and
        shell("getprop","ro.hardware") == "ranchu" and shell("getprop","ro.product.model") == "sdk_gphone64_x86_64",
        "QA_PROVIDER_RECEIPT_BUILD")
    require(shell("settings","get","global","airplane_mode_on") == "1" and
        shell("settings","get","global","mobile_data") == "0" and
        re.search("wifi is disabled", shell("cmd","wifi","status"), re.I) is not None and
        "Active default network: none" in [x.strip() for x in shell("dumpsys","connectivity",cap=262144).splitlines()],
        "QA_PROVIDER_RECEIPT_OFFLINE")
    uid = re.fullmatch(r"package:"+re.escape(package)+r" uid:(1[0-9]{4})",
        shell("pm","list","packages","-U",package))
    require(uid is not None and shell("run-as",package,"id","-u") == uid.group(1), "QA_PROVIDER_RECEIPT_UID")
    root = shell("run-as",package,"readlink","-f",".")
    require(root in ("/data/user/0/"+package,"/data/data/"+package), "QA_PROVIDER_RECEIPT_ROOT")
    return uid.group(1), root

uid, root = owner()
def meta(relative, expected_type):
    require(relative in (".", "shared_prefs", "shared_prefs/qa-recovery-receipts.xml",
        "app_qa-recovery-documents", "app_qa-recovery-documents/good.json",
        "app_qa-recovery-documents/denied.json"), "QA_PROVIDER_RECEIPT_PATH")
    expected = root if relative == "." else root + "/" + relative
    require(shell("run-as",package,"readlink","-f",relative) == expected,
        "QA_PROVIDER_RECEIPT_CANONICAL")
    mode = shell("run-as",package,"stat","-c","%f",relative)
    require(re.fullmatch(r"[0-9a-fA-F]{4,8}",mode) is not None and (int(mode,16)&0xf000)==expected_type,
        "QA_PROVIDER_RECEIPT_TYPE")
    require(shell("run-as",package,"stat","-c","%u",relative) == uid, "QA_PROVIDER_RECEIPT_OWNER")
    size = shell("run-as",package,"stat","-c","%s",relative)
    require(re.fullmatch(r"0|[1-9][0-9]{0,9}",size) is not None, "QA_PROVIDER_RECEIPT_SIZE")
    return int(size)

def check_files():
    meta(".",0x4000)
    meta("shared_prefs",0x4000)
    meta("app_qa-recovery-documents",0x4000)
    require(meta("app_qa-recovery-documents/good.json",0x8000) == 0 and
        meta("app_qa-recovery-documents/denied.json",0x8000) == 0, "QA_PROVIDER_NOT_EMPTY")
    length = meta("shared_prefs/qa-recovery-receipts.xml",0x8000)
    require(0 < length <= 4096, "QA_PROVIDER_RECEIPT_SIZE")
    return length

length = check_files()
raw = bounded(base + ["exec-out","run-as",package,"cat","shared_prefs/qa-recovery-receipts.xml"])
require(len(raw) == length and b"<!" not in raw, "QA_PROVIDER_RECEIPT_XML")
receipt = ET.fromstring(raw)
require(receipt.tag == "map" and not receipt.attrib and not (receipt.text or "").strip(), "QA_PROVIDER_RECEIPT_XML")
expected = {"qa-good-document:qa_creates", "qa-denied-document:qa_creates"}
seen = set()
for child in receipt:
    key = child.get("name")
    require(child.tag == "int" and set(child.attrib) == {"name","value"} and key in expected and
        key not in seen and child.get("value") == "1" and len(child) == 0 and
        not (child.text or "").strip() and not (child.tail or "").strip(), "QA_PROVIDER_RECEIPT_XML")
    seen.add(key)
require(seen == expected, "QA_PROVIDER_RECEIPT_XML")
require(owner() == (uid,root) and check_files() == length, "QA_PROVIDER_RECEIPT_DRIFT")
require(bounded(base + ["exec-out","run-as",package,"cat","shared_prefs/qa-recovery-receipts.xml"]) == raw,
    "QA_PROVIDER_RECEIPT_DRIFT")
require(owner() == (uid,root) and check_files() == length, "QA_PROVIDER_RECEIPT_DRIFT")
print("QA_RECOVERY_PROVIDER_EMPTY_RECEIPTS=GOOD_CREATE1_WRITE0_READ0;DENIED_CREATE1_WRITE0_READ0", flush=True)
print("QA_RECOVERY_COMPACT_RUNTIME=PASS; 1 exact method; 2 locale/profile cases; fresh "+profile+"; zero skipped; no confirmation tap", flush=True)
