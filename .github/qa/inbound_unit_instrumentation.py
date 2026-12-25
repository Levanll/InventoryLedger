"""Bounded singleton raw instrumentation gate, QA only.

Scope: the branch-pinned AndroidJUnitRunner, one named test on owned API34.
No raw output, stack, UI tree or user data is printed; any unfamiliar grammar
fails closed. The launcher uses shell-free argv and only kills its own adb
client on a failed watchdog; emulator ownership/cleanup remains in workflow.
"""
import os
import re
import selectors
import subprocess
import sys
import time

PREFIX = "cn.levanll.inventory."
UI = PREFIX + "InboundUnitMismatchActivityTest"
ROOM = PREFIX + "domain.InboundUnitSafetyRoomTest"
FONT = PREFIX + "CompactFontScaleRestorationProbeTest"
PROBE = "observeActualDefaultFontScaleAndRawKeyPresence"
RUNNER = "cn.levanll.inventory.next.test/androidx.test.runner.AndroidJUnitRunner"
MODES = {
    "normal": ("cn.levanll.inventory.InboundUnitMismatchActivityTest", "actualNormalBilingualMismatchAndExpiryRefusal"),
    "compact": ("cn.levanll.inventory.InboundUnitMismatchActivityTest", "actualCompactBilingualMismatchAndExpiryRefusal"),
    "new1": ("cn.levanll.inventory.domain.InboundUnitSafetyRoomTest", "actualPositiveMismatchAndMatchingAppend"),
    "new2": ("cn.levanll.inventory.domain.InboundUnitSafetyRoomTest", "actualZeroNegativeMismatchSeparateAndSameUnitRevival"),
    "new3": ("cn.levanll.inventory.domain.InboundUnitSafetyRoomTest", "actualMalformedUnitQuantityAndTypedRefusal"),
    "new4": ("cn.levanll.inventory.domain.InboundUnitSafetyRoomTest", "actualQueuedLiveUnitDriftAndExpiryPriority"),
    "expiry1": ("cn.levanll.inventory.domain.InboundExpiryRoomTest", "mixedExpiryConflictDoesNotMutateRowsRecordsOrMemos"),
    "expiry2": ("cn.levanll.inventory.domain.InboundExpiryRoomTest", "equalEffectiveDeadlineMergesAndKeepsExistingExpiryTuple"),
    "expiry3": ("cn.levanll.inventory.domain.InboundExpiryRoomTest", "zeroStockRefillCanClearOldExpiry"),
    "unlinked1": ("cn.levanll.inventory.ui.UnlinkedBarcodeSaveRoomTest", "choosingAndCancellingDraftLeaveAllRowsAndSequencesUnchanged"),
    "unlinked2": ("cn.levanll.inventory.ui.UnlinkedBarcodeSaveRoomTest", "normalSaveOfUnlinkedNewItemKeepsOriginalBarcodeMemoAndHistory"),
    "unlinked3": ("cn.levanll.inventory.ui.UnlinkedBarcodeSaveRoomTest", "failedNewSaveDoesNotDetachOrModifyOriginalLink"),
    "unlinked4": ("cn.levanll.inventory.ui.UnlinkedBarcodeSaveRoomTest", "blockedZeroStockDuplicateCannotBeSilentlyRevived"),
    "unlinked5": ("cn.levanll.inventory.ui.UnlinkedBarcodeSaveRoomTest", "blockedPositiveDuplicateAndExplicitAppendByOldIdRefuseWithoutWriting"),
    "unlinked6": ("cn.levanll.inventory.ui.UnlinkedBarcodeSaveRoomTest", "ordinaryUnblockedPositiveAndZeroDuplicatesKeepNormalBehavior"),
    "unlinked7": ("cn.levanll.inventory.ui.UnlinkedBarcodeSaveRoomTest", "freshFormWithNoBlockedCodesCanAppendToOriginalNormally"),
    "barcode1": ("cn.levanll.inventory.domain.NewBarcodeInsertGuardRoomTest", "newInsertRefusesExistingPositiveZeroNegativeEvenAllowCreateSpec"),
    "barcode2": ("cn.levanll.inventory.domain.NewBarcodeInsertGuardRoomTest", "multipleExistingOwnersRefuseNewButRawCaseAndWhitespaceAreNotAliases"),
    "barcode3": ("cn.levanll.inventory.domain.NewBarcodeInsertGuardRoomTest", "deletedOnlyOwnerDoesNotBlockGenuineNewCodeAndNoCodeInsert"),
    "barcode4": ("cn.levanll.inventory.domain.NewBarcodeInsertGuardRoomTest", "ordinaryAppendAndZeroStockRevivalDoNotCreateSecondOwner"),
    "barcode5": ("cn.levanll.inventory.domain.NewBarcodeInsertGuardRoomTest", "directCreateNewDraftPreservesOriginalAssociationOnChoiceCancelAndSave"),
    "barcode6": ("cn.levanll.inventory.domain.NewBarcodeInsertGuardRoomTest", "queuedNewInsertRechecksAfterCompetingWriterCommits"),
}
DIAG_METHOD = "observeNormalAppendLabelSemanticLayoutDiagnostic"
DIAG_FIELDS = {
    "qa_unit_diag": {"APPEND_LABEL_V1"},
    "qa_unit_input_equal": {"YES", "NO"},
    "qa_unit_overflow_width": {"YES", "NO"},
    "qa_unit_overflow_height": {"YES", "NO"},
    "qa_unit_visual_overflow": {"YES", "NO"},
    "qa_unit_ellipsized": {"YES", "NO"},
    "qa_unit_lines": {"ZERO", "ONE", "MULTI"},
    "qa_unit_layout_multi_width": {"LT", "EQ", "GT"},
    "qa_unit_layout_multi_height": {"LT", "EQ", "GT"},
    "qa_unit_node_layout_width": {"LT", "EQ", "GT"},
    "qa_unit_node_layout_height": {"LT", "EQ", "GT"},
    "qa_unit_paragraph_max_width": {"LT", "EQ", "GT", "UNBOUNDED"},
    "qa_unit_paragraph_layout_ratio": {"LE_ONE", "GT_ONE_LE_TWO", "GT_TWO"},
}
FONT_CLASSES = {"ABSENT", "ONE", "CANONICAL", "TWO_DECIMALS"}
ASSERTION_STAGES = {
    UI: {"ACTION_DISJOINT", "ACTION_LABEL", "ACTION_LABEL_CONTAINED", "ACTUAL_ACTIVITY_PROFILE", "ACTUAL_DECISION", "ACTUAL_SEED_COUNTS", "APPEND", "DISABLED_PHYSICAL_TAP", "DRAFT_UNIT", "EDIT", "EDITABLE_", "EDIT_NO_DML", "EXACT_DUPLICATE_UNBOUND", "EXACT_MANUAL_DRAFT", "EXACT_PRELAUNCH_SYNTHETIC", "EXACT_QTY_APPLY", "EXACT_QTY_DRAFT", "EXACT_QTY_OPEN", "EXACT_SEED_CATEGORY", "EXACT_SEED_RULE", "EXACT_STARTUP_STOCK_AND_LANGUAGE", "EXPECTED_SEED_FIXTURE", "EXPIRY_BACK", "EXPIRY_REFUSAL_UNBOUND", "FORM_BACK", "FORM_CLOSE_NO_DML", "FRESH_DUPLICATE", "FRESH_UNBOUND", "FULL_TEXT_", "IDENTITY_VIRGIN_PROFILE", "IME_ACTIVITY", "INVENTORY_TAB", "LABEL_CONTAINED_", "LANGUAGE_ONLY", "MIN_TARGET_", "MISMATCH_EXACT_COPY", "MISMATCH_NO_DML", "NAME", "NATURAL_IME_NOT_SETTLED", "ONLY_EXACT_STARTUP_SEED_DELTA", "ONLY_EXPLICIT_UNIT_PREFERENCE", "POSITIVE_GEOMETRY_", "POSTLAUNCH_SEQUENCE_PRESENCE", "PRELAUNCH_SEQUENCE_PRESENCE", "PRE_SAVE_IME", "RETURN_EDIT", "SAME_ACTIVITY_VM", "SAME_UNIT_ACTUAL_APPEND", "SAME_UNIT_EXPIRY_NO_DML", "SAVE_MANUAL", "SEED_CATEGORY_PATH_UNIQUE", "SEED_VERSION_AND_TIME", "SEPARATE", "SEQUENCE_TYPED_BOUND", "SEQUENCE_UNIQUE", "SETTINGS_BACK", "SETTINGS_ENTRY", "SETTINGS_LANGUAGE", "SPEC", "STATS_TAB", "STOCK_UNIT", "SYSTEM_BACK_NO_DML", "TEXT_LAYOUT_AVAILABLE_", "TEXT_LAYOUT_UNIQUE_", "UNCLIPPED_GEOMETRY_", "UNIT_BEFORE", "UNIT_OPEN", "UNIT_OPTION", "UNIT_UNBOUND", "VIRGIN_SYNTHETIC_ID"},
    ROOM: {"BLOCKED_ACTUAL_ROW_PRECEDENCE", "EXACT_ALLOWED_MEMOS", "EXACT_DUPLICATE_RECEIPT", "EXACT_NEW_RECORD", "EXACT_OBSERVED_SQLITE_REAL_INFINITY", "EXACT_REFUSAL_", "EXPLICIT_SEPARATE_EXACT_NEW_ITEM", "HELD_WRITER_CONTENDER_ENTERED", "IDENTITY", "MALFORMED_INPUT_NO_DML", "NONPOSITIVE_MISMATCH_UNCHANGED", "NO_MALFORMED_RECEIPT", "OBSERVED_REAL_INFINITY", "ONLY_EXPLICIT_WRITER_CHANGED", "OTHER_ROWS_AND_SEQUENCES", "POSITIVE_DUPLICATE_UNCHANGED", "POSITIVE_MATCHING_EXACT_ITEM", "POSITIVE_MISMATCH_UNCHANGED", "RAW_AGGREGATE_BOUND", "RAW_BOUNDED_BYTES", "RAW_BYTE_LENGTH", "RAW_CELL_BOUND", "RAW_CURSOR_BOUND", "RAW_CURSOR_COUNT", "RAW_CURSOR_COUNT_FINAL", "RAW_INTEGER", "RAW_NULL", "RAW_REAL", "RAW_SCHEMA_COLUMNS", "RAW_SCHEMA_COLUMN_BOUND", "RAW_SIX_TABLES_SEQUENCE_CHANGED", "RAW_TABLE_COUNT", "RAW_TABLE_SHAPE", "RAW_TRANSACTION", "RAW_TYPE_TAG", "RAW_UTF8", "SAME_UNIT_EXPIRY_UNCHANGED", "ZERO_BARCODE_GUARDS", "ZERO_MATCHING_RETAINED_ID", "EXACT_REFUSAL_DUPLICATE_ITEM", "EXACT_REFUSAL_INBOUND_UNIT_MISMATCH", "EXACT_REFUSAL_INBOUND_UNIT_UNVERIFIED", "EXACT_REFUSAL_UNLINKED_DRAFT_CONFLICT", "EXACT_REFUSAL_BARCODE_ALREADY_LINKED", "EXACT_REFUSAL_INVALID_ARG", "EXACT_REFUSAL_ITEM_NOT_FOUND", "EXACT_REFUSAL_EXPIRY_BATCH_CONFLICT"},
}
ASSERTION_PREFIX = {UI: "QA_INBOUND_UNIT_UI_", ROOM: "QA_INBOUND_UNIT_ROOM_"}
STATUS = "INSTRUMENTATION_STATUS: "
STATUS_CODE = "INSTRUMENTATION_STATUS_CODE: "
RESULT = "INSTRUMENTATION_RESULT: "
FINAL = "INSTRUMENTATION_CODE: "


class Refused(Exception):
    """Only fixed internal stages are passed to this exception."""


def require(ok, stage):
    if not ok:
        raise Refused(stage)


class Singleton:
    def __init__(self, identity, method, phase=None, expected="", emit=lambda _: None):
        self.identity = identity
        self.method = method
        self.phase = phase
        self.expected = expected
        self.emit = emit
        self.diagnostic = identity == UI and method == DIAG_METHOD
        self.observation = None
        require(
            (identity == FONT and method == PROBE and phase in ("baseline", "effective", "final")
             and ((phase == "baseline" and expected == "") or
                  (phase == "effective" and expected == "CANONICAL") or
                  (phase == "final" and expected in FONT_CLASSES)))
            or (((identity, method) in MODES.values() or self.diagnostic) and phase is None and expected == ""),
            "configuration")
        self.state = "before_start"
        self.bundle = {}
        self.stream_class = False
        self.last_key = None
        self.classification = None
        self.frames = []

    def method_identity(self):
        return (self.bundle.get("class") == self.identity and self.bundle.get("test") == self.method
                and self.bundle.get("current") == "1" and self.bundle.get("numtests") == "1"
                and self.bundle.get("id") == "AndroidJUnitRunner")

    def handle(self, raw):
        try:
            line = raw.decode("utf-8", errors="strict").removesuffix("\r")
        except UnicodeError:
            raise Refused("invalid_utf8") from None
        if not line:
            return
        require(self.state != "done", "after_final")
        if line.startswith(STATUS):
            require(self.state in ("before_start", "started", "font_observed", "diagnostic_observed"), "status_order")
            key, sep, value = line.removeprefix(STATUS).partition("=")
            require(sep and key not in self.bundle and key in {
                "class", "test", "current", "numtests", "id", "stream", "stack",
                "qa_font_phase", "qa_font_raw_class", "qa_font_effective_bits"} | (set(DIAG_FIELDS) if self.diagnostic else set()), "malformed_status_key")
            self.bundle[key] = value
            self.last_key = key
            return
        if line.startswith(STATUS_CODE):
            self.status_code(line.removeprefix(STATUS_CODE))
            return
        if line == RESULT + "stream=":
            require(self.state == "passed" and not self.bundle, "result_stream_order")
            self.state = "result_stream"
            return
        if line.startswith(FINAL):
            require(self.state == "summary_ok" and not self.bundle and
                    line.removeprefix(FINAL) == "-1", "final_order_or_code")
            self.state = "done"
            return
        # An unknown/malformed reserved prefix is never a continuation, including
        # FAILED/ABORTED/RESULT without correct delimiters or leading whitespace.
        require(not line.lstrip().startswith(("INSTRUMENTATION", "onError:")), "reserved_prefix")
        if line == "OK (1 test)":
            require(self.state == "summary_time" and not self.bundle, "summary_ok_order")
            self.state = "summary_ok"
            return
        if self.state == "result_stream" and re.fullmatch(r"Time: [0-9]+(?:\.[0-9]+)?", line):
            self.state = "summary_time"
            return
        # AndroidJUnitRunner emits a multiline start stream with the exact class.
        if (self.state == "before_start" and self.last_key == "stream" and
                self.bundle.get("stream") == "" and not self.stream_class and
                line == self.identity + ":"):
            self.stream_class = True
            return
        # Failure-only continuation. Once stack is observed, successful status
        # rejects it unconditionally. Bound diagnostics to known fixture frames;
        # no arbitrary continuation can become a successful method.
        if self.state in ("started", "font_observed", "diagnostic_observed") and "stack" in self.bundle and self.last_key in ("stack", "stream"):
            if self.identity in ASSERTION_PREFIX and self.last_key == "stack" and len(self.frames) < 5:
                filename = self.identity.rsplit(".", 1)[1]
                frame = re.fullmatch(r"\s*at " + re.escape(self.identity) + r"[^\r\n]*\(" +
                                     re.escape(filename) + r"\.kt:(\d{1,4})\)", line)
                if frame:
                    self.frames.append(int(frame.group(1)))
            return
        # No unknown nonblank text is permitted in a successful stream; this
        # includes all failure/ignore/skip summaries and extra status material.
        raise Refused("unexpected_nonblank")

    def status_code(self, code):
        valid = self.method_identity()
        method_keys = {"class", "test", "current", "numtests", "id", "stream"}
        if code == "1":
            require(self.state == "before_start" and valid and set(self.bundle) == method_keys
                    and self.bundle["stream"] == "" and self.stream_class, "start_bundle_or_order")
            self.state = "started"
            if self.phase is None:
                self.emit(f"QA_TEST_STATUS={self.identity}#{self.method}:1")
        elif code == "2" and self.diagnostic:
            require(self.state == "started" and set(self.bundle) == set(DIAG_FIELDS)
                    and all(self.bundle[k] in options for k, options in DIAG_FIELDS.items()), "diagnostic_custom_bundle_or_order")
            b = self.bundle
            # The width relation has zero tolerance in the fixture. Node-vs-layout
            # relationships use a 1px tolerance and cannot establish overflow.
            width = b["qa_unit_overflow_width"] == "YES"
            height = b["qa_unit_overflow_height"] == "YES"
            require(width == (b["qa_unit_layout_multi_width"] == "LT")
                    and width == (b["qa_unit_paragraph_layout_ratio"] != "LE_ONE")
                    and (b["qa_unit_layout_multi_height"] != "LT" or height)
                    and (b["qa_unit_visual_overflow"] == "YES") == (width or height),
                    "diagnostic_contradiction")
            self.observation = dict(b)
            self.state = "diagnostic_observed"
        elif code == "2":
            require(self.phase is not None and self.state == "started" and
                    set(self.bundle) == {"qa_font_phase", "qa_font_raw_class", "qa_font_effective_bits"} and
                    self.bundle["qa_font_phase"] == self.phase and
                    self.bundle["qa_font_raw_class"] in FONT_CLASSES and
                    self.bundle["qa_font_effective_bits"] == "3f800000", "font_custom_bundle_or_order")
            self.classification = self.bundle["qa_font_raw_class"]
            require(self.phase == "baseline" or self.classification == self.expected, "font_raw_class_mismatch")
            self.state = "font_observed"
        elif code == "0":
            require(self.state == ("font_observed" if self.phase is not None else ("diagnostic_observed" if self.diagnostic else "started")) and
                    valid and set(self.bundle) == method_keys and self.bundle["stream"] == ".", "pass_bundle_or_order")
            self.state = "passed"
            if self.phase is None:
                self.emit(f"QA_TEST_STATUS={self.identity}#{self.method}:0")
        else:
            if (code == "-2" and self.identity in ASSERTION_PREFIX and self.state == "started" and valid and
                    "stack" in self.bundle and set(self.bundle) == method_keys | {"stack"}):
                value = self.bundle["stack"]
                prefix = re.fullmatch(r"(?:java\.lang\.AssertionError|junit\.framework\.AssertionFailedError): " +
                                      re.escape(ASSERTION_PREFIX[self.identity]) + r"([A-Z0-9_]+)", value)
                if prefix and prefix.group(1) in ASSERTION_STAGES[self.identity]:
                    self.emit(ASSERTION_PREFIX[self.identity] + "ASSERTION_STAGE=" + prefix.group(1))
                if self.frames:
                    self.emit(ASSERTION_PREFIX[self.identity] + "ASSERTION_LINES=" + ",".join(map(str, self.frames)))
            raise Refused("method_failed_skipped_or_malformed_code")
        self.bundle = {}
        self.last_key = None
        self.stream_class = False
        self.frames = []

    def complete(self, exit_code):
        require(exit_code == 0, "adb_exit")
        require(self.state == "done" and not self.bundle and
                (self.phase is None or self.classification in FONT_CLASSES), "completion")
        if self.phase is not None:
            return f"QA_FONT_PROBE_RESULT={self.phase}:{self.classification}:3f800000:start1:pass0:exit0:runner-1:OK1"
        if self.diagnostic:
            require(self.observation is not None, "diagnostic_missing")
            # No observation is emitted before both runner and adb exits pass.
            return "QA_INBOUND_UNIT_DIAGNOSTIC_OBSERVED=" + ":".join(
                self.observation[k] for k in DIAG_FIELDS) + ":start1:custom2:pass0:exit0:runner-1:OK1"
        return f"QA_PASSED_CLASS={self.identity}:methods=1:exit0"


def run(command, parser):
    is_font = parser.phase is not None
    total_deadline = time.monotonic() + (90 if is_font else (420 if parser.identity == UI else 150))
    deadline = total_deadline if is_font else min(total_deadline, time.monotonic() + 45)
    proc = None
    sel = selectors.DefaultSelector()
    pending = b""
    output_bytes = 0
    def handle(raw):
        nonlocal deadline
        previous = parser.state
        parser.handle(raw)
        if not is_font and parser.state != previous:
            if parser.state == "started":
                deadline = total_deadline
            elif parser.state == "passed":
                deadline = min(total_deadline, time.monotonic() + 15)
    try:
        proc = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        sel.register(proc.stdout, selectors.EVENT_READ)
        while True:
            remaining = min(deadline, total_deadline) - time.monotonic()
            require(remaining > 0, "watchdog")
            if not sel.select(min(remaining, 1.0)):
                continue
            chunk = os.read(proc.stdout.fileno(), 8192)
            if not chunk:
                break
            output_bytes += len(chunk)
            require(output_bytes <= (64 if is_font else 256) * 1024, "output_limit")
            pending += chunk
            while b"\n" in pending:
                raw, pending = pending.split(b"\n", 1)
                handle(raw)
        if pending:
            handle(pending)
        remaining = min(deadline, total_deadline) - time.monotonic()
        require(remaining > 0, "watchdog")
        return parser.complete(proc.wait(timeout=remaining))
    except subprocess.TimeoutExpired:
        raise Refused("watchdog") from None
    except OSError:
        raise Refused("adb_io") from None
    finally:
        sel.close()
        if proc is not None:
            try:
                if proc.poll() is None:
                    proc.kill()
                    proc.wait(timeout=5)
            except (OSError, subprocess.TimeoutExpired):
                raise Refused("adb_client_cleanup") from None
            finally:
                proc.stdout.close()


def main(argv):
    phase = None
    try:
        require(len(argv) >= 3, "cli")
        adb, serial, mode, *args = argv
        if mode == "font":
            require(len(args) == 2, "cli")
            phase, expected = args
            parser = Singleton(FONT, PROBE, phase, expected)
            extra = ["-e", "fontProbePhase", phase]
            if phase != "baseline":
                extra += ["-e", "expectedFontRawClass", expected]
        elif mode == "diagnostic":
            require(not args, "cli")
            parser = Singleton(UI, DIAG_METHOD, emit=lambda msg: print(msg, flush=True))
            extra = ["-e", "responsiveGeometryMode", "normal"]
            print(f"QA_BEGIN_CLASS={UI}:expected=1:diagnostic_only", flush=True)
        else:
            require(not args and mode in MODES, "cli")
            identity, method = MODES[mode]
            parser = Singleton(identity, method, emit=lambda msg: print(msg, flush=True))
            extra = ["-e", "responsiveGeometryMode", mode] if identity == UI else []
            print(f"QA_BEGIN_CLASS={identity}:expected=1", flush=True)
        command = [adb, "-s", serial, "shell", "am", "instrument", "--user", "0", "-w", "-r",
                   "-e", "class", parser.identity + "#" + parser.method,
                   "-e", "disposableEmulator", "true"] + extra + [RUNNER]
        print(run(command, parser), flush=True)
    except Refused as refused:
        prefix = ("QA_FONT_PROBE_FAIL=" + phase + ":") if phase in ("baseline", "effective", "final") else "QA_INBOUND_UNIT_RUNTIME_FAIL="
        print(prefix + str(refused), file=sys.stderr, flush=True)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
