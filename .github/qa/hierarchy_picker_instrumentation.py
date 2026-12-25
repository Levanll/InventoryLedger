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
UI = PREFIX + "HierarchyPickerActivityTest"
FONT = PREFIX + "CompactFontScaleRestorationProbeTest"
PROBE = "observeActualDefaultFontScaleAndRawKeyPresence"
RUNNER = "cn.levanll.inventory.next.test/androidx.test.runner.AndroidJUnitRunner"
MODES = {
    "normal": "normalBilingualHierarchyPickerScopeAndLegacyControls",
    "compact": "compactBilingualHierarchyPickerScopeAndLegacyControls",
    "long": "compactAdversarialMultilinePathDetailsAndPersistentEscape",
    "rapid": "actualRapidExplicitSearchRetainsExactInputAndWrapper",
    "lifecycle": "actualActivityLifecycleHeldPickerAndTabReturn",
    "stale": "actualStalePathVisibleRefusalPassiveLatchAndDeliberateRecovery",
    "startup": "actualStartupExpiryPriorityBlocksPickerUntilAcknowledged",
    "modal": "actualModalPriorityAndAuthorizedOneSyntheticZeroKeep",
}
FONT_CLASSES = {"ABSENT", "ONE", "CANONICAL", "TWO_DECIMALS"}
ASSERTION_STAGES = {
    "ACTUAL_ACTIVITY_PROFILE",
    "ADD_INBOUND",
    "BACK_NO_SELECTION",
    "CLOSE_NO_SELECTION",
    "COUNT_CLOSE",
    "COUNT_PREVIEW",
    "ERROR_CLEAR_READ_ONLY",
    "EXACT_FIXTURE_RENAME",
    "EXACT_SINGLE_DELTA_ALL_OTHER_ROWS",
    "EXACT_SYNTHETIC_OUT",
    "EXPIRED_ACKNOWLEDGE",
    "EXPIRED_ACK_RETAINED",
    "EXPIRED_PRIORITY_READ_ONLY",
    "EXPIRY_CLOSE",
    "EXPIRY_OPEN",
    "FRESH_RESELECT_READ_ONLY",
    "FUNCTIONAL_LANGUAGE",
    "FUNCTIONAL_PATH_ID",
    "FUNCTIONAL_READ_ONLY",
    "GLOBAL_COUNTS",
    "HELD_ENTERED_ONCE",
    "HELD_KNOWN_PREWRITE",
    "HELD_NO_RECORDS",
    "HELD_OPEN",
    "HELD_RELEASED_SUCCESS",
    "HELD_RELEASE_ONCE",
    "HELD_SAME_VM_SNAPSHOT",
    "HELD_STILL_ACTIVE_UNRELEASED",
    "HELD_STOCK_SEQ_ABSENT",
    "HISTORICAL_RAW_PATH",
    "HISTORY_CLOSE",
    "HISTORY_OPEN",
    "IDENTITY_VIRGIN_PROFILE",
    "IME_SAME_ACTIVITY",
    "IME_SETTLED",
    "INBOUND_TOOLBAR_BACK",
    "INVENTORY_TAB",
    "LANGUAGE_SWITCH",
    "LIFECYCLE_READ_ONLY",
    "LONG_BACK_TO_LIST",
    "LONG_CHOOSE",
    "LONG_CHUNK_POSITIVE",
    "LONG_CLOSE_NO_CHANGE",
    "LONG_EMPTY_START",
    "LONG_EXACT_VM_PATH",
    "LONG_HISTORICAL_REOPEN",
    "LONG_HISTORICAL_VIEW",
    "LONG_PERSISTENT_BACK",
    "LONG_PERSISTENT_CLOSE",
    "LONG_RAW_CHUNK_SAMPLE",
    "LONG_READ_ONLY",
    "LONG_SEED_EXACT",
    "LONG_VIEW",
    "MAIN_ERROR_CLEAR",
    "OLD_ADD",
    "OLD_EXPIRY",
    "OLD_RESTOCK",
    "OLD_USED_COUNT",
    "OLD_USED_HISTORY",
    "ONE_SYNTHETIC_MINUS",
    "PASSIVE_REFUSAL_READ_ONLY",
    "PATH_SEGMENT",
    "PAUSE_NO_APPLY",
    "PICKER_CHOOSE",
    "PICKER_CLEAR",
    "PICKER_CLOSE",
    "PICKER_DURING_AUTHORIZED_ZERO",
    "PICKER_OPEN",
    "PRE_CLEAR",
    "PRE_ZERO_READ_ONLY",
    "RAPID_BARCODE_INPUT",
    "RAPID_LITERAL_INPUT",
    "RAPID_READ_ONLY",
    "RENAME_CONTROL_CHANGED_ONLY",
    "RESTOCK_CLOSE",
    "RESTOCK_OPEN",
    "SAME_ACTIVITY_VM",
    "SEARCH_CLEAR",
    "SEARCH_CLEAR_FINAL",
    "SEARCH_FOCUS",
    "SEARCH_REFOCUS",
    "SHOW_MORE",
    "STALE_GRAPH_UNCHANGED_VM",
    "STALE_PICK",
    "STALE_PICK_AGAIN",
    "STALE_READ_ONLY",
    "STARTUP_EXPIRED_EXACT",
    "STARTUP_USED_UP",
    "STATS_TAB",
    "STOCK_SEQ_ABSENT",
    "STOCK_SEQ_INTEGER",
    "STOCK_SEQ_UNIQUE",
    "TYPED_REFUSAL",
    "USED_UP_EXPAND",
    "VIRGIN_LANGUAGE",
    "ZERO_KEEP_ONLY",
    "ZERO_ONLY_PATH",
}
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
        require(
            (identity == FONT and method == PROBE and phase in ("baseline", "effective", "final")
             and ((phase == "baseline" and expected == "") or
                  (phase == "effective" and expected == "CANONICAL") or
                  (phase == "final" and expected in FONT_CLASSES)))
            or (identity == UI and method in MODES.values() and phase is None and expected == ""),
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
            require(self.state in ("before_start", "started", "font_observed"), "status_order")
            key, sep, value = line.removeprefix(STATUS).partition("=")
            require(sep and key not in self.bundle and key in {
                "class", "test", "current", "numtests", "id", "stream", "stack",
                "qa_font_phase", "qa_font_raw_class", "qa_font_effective_bits"}, "malformed_status_key")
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
        if self.state in ("started", "font_observed") and "stack" in self.bundle and self.last_key in ("stack", "stream"):
            if self.identity == UI and self.last_key == "stack" and len(self.frames) < 5:
                frame = re.fullmatch(r"\s*at cn\.levanll\.inventory\.HierarchyPickerActivityTest[^\r\n]*\(HierarchyPickerActivityTest\.kt:(\d{1,3})\)", line)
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
            require(self.state == ("font_observed" if self.phase is not None else "started") and
                    valid and set(self.bundle) == method_keys and self.bundle["stream"] == ".", "pass_bundle_or_order")
            self.state = "passed"
            if self.phase is None:
                self.emit(f"QA_TEST_STATUS={self.identity}#{self.method}:0")
        else:
            if (code == "-2" and self.identity == UI and self.state == "started" and valid and
                    "stack" in self.bundle and set(self.bundle) == method_keys | {"stack"}):
                value = self.bundle["stack"]
                prefix = re.fullmatch(r"(?:java\.lang\.AssertionError|junit\.framework\.AssertionFailedError): QA_HIERARCHY_UI_([A-Z_]+)", value)
                if prefix and prefix.group(1) in ASSERTION_STAGES:
                    self.emit("QA_HIERARCHY_UI_ASSERTION_STAGE=" + prefix.group(1))
                if self.frames:
                    self.emit("QA_HIERARCHY_UI_ASSERTION_LINES=" + ",".join(map(str, self.frames)))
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
        return f"QA_PASSED_CLASS={self.identity}:methods=1:exit0"


def run(command, parser):
    is_font = parser.phase is not None
    total_deadline = time.monotonic() + (90 if is_font else 420)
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
        else:
            require(not args and mode in MODES, "cli")
            parser = Singleton(UI, MODES[mode], emit=lambda msg: print(msg, flush=True))
            extra = ["-e", "responsiveGeometryMode", "compact" if mode in ("compact", "long") else "normal"]
            print(f"QA_BEGIN_CLASS={UI}:expected=1", flush=True)
        command = [adb, "-s", serial, "shell", "am", "instrument", "--user", "0", "-w", "-r",
                   "-e", "class", parser.identity + "#" + parser.method,
                   "-e", "disposableEmulator", "true"] + extra + [RUNNER]
        print(run(command, parser), flush=True)
    except Refused as refused:
        prefix = ("QA_FONT_PROBE_FAIL=" + phase + ":") if phase in ("baseline", "effective", "final") else "QA_HIERARCHY_UI_FAIL="
        print(prefix + str(refused), file=sys.stderr, flush=True)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
