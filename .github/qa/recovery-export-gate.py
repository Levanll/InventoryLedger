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

adb, serial, source, picker, component = sys.argv[1:]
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
    state = "before"
    terminal = []
    ok_count = 0
    size = 0
    pending = b""
    deadline = time.monotonic() + seconds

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
                require(state == "running" and set(bundle) == {"qa_recovery_marker"}, "QA_MARKER_BUNDLE")
                marker = bundle["qa_recovery_marker"]
                require(len(seen_markers) < len(markers) and marker == markers[len(seen_markers)], "QA_MARKER_ORDER")
                seen_markers.append(marker)
                print("QA_RECOVERY_STAGE=" + marker, flush=True)
            else:
                require(code in ("1", "0") and bundle.get("class") == identity and
                        bundle.get("test") == method and bundle.get("numtests") == "1" and
                        bundle.get("current") == "1", "QA_TEST_IDENTITY_OR_FAILURE")
                if code == "1":
                    require(state == "before", "QA_DUPLICATE_START")
                    state = "running"
                else:
                    require(state == "running" and seen_markers == list(markers), "QA_INCOMPLETE_PASS")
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

instrument("cn.levanll.inventory.ui.RecoveryExportIntentTest",
    "exactCreateDocumentOpenableJsonWithoutPathOrGrantPersistenceRequest", (), 90)
instrument("cn.levanll.inventory.qa.RecoveryPickerRegistryQaTest",
    "exactRegistryCallbackAndRetiredTombstoneCannotRebind", ("REGISTRY_TOMBSTONE",), 90)
instrument("cn.levanll.inventory.qa.RecoveryExportActivityQaTest",
    "actualSystemPickerExportCancelAndDeniedReadPreserveAllSyntheticData",
    ("TEST_BODY_ENTER", "PREFLIGHT_ARGUMENT", "PREFLIGHT_TARGET_ID", "PREFLIGHT_TEST_ID",
     "PREFLIGHT_DB_ABSENT", "PREFLIGHT_PREFS_ABSENT", "PREFLIGHT_PICKER_PIN", "FRESH_OWNED",
     "SEED_BEGIN", "SEED_COMPLETE", "ACTIVITY_READY", "BASELINE", "RECOVERY_ROUTE",
     "GOOD_DISCLOSURE", "GOOD_PICKER_VISIBLE", "GOOD_ROOT_READY", "GOOD_PICKER_RETURN",
     "GOOD_DOCUMENT_EXACT", "CANCEL_DISCLOSURE", "CANCEL_PICKER_VISIBLE", "CANCEL_PICKER_RETURN",
     "PICKER_CANCEL_NO_WRITE", "DENIED_DISCLOSURE", "DENIED_PICKER_VISIBLE", "DENIED_ROOT_READY",
     "DENIED_PICKER_RETURN", "DENIED_READ_UNVERIFIED", "SOURCE_PREFS_UNCHANGED"), 360)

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
