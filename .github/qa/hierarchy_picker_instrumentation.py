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

ROOM = "cn.levanll.inventory.ui.HierarchyPickerViewModelRoomTest"
RUNNER = "cn.levanll.inventory.next.test/androidx.test.runner.AndroidJUnitRunner"
METHODS = ["actualCanonicalGraphPickClearAndZeroOnlyScope","actualHeldGraphPauseResumeAndCompetingAdmissionNeverAdoptOldOwner","actualStaleGraphSelectionRefusesThenFreshReselectAndClear"]
ASSERTION_STAGES = ["VM_IDLE","IDENTITY_VIRGIN","STARTUP_READY","EXACT_VM_READY","OWNER_ATTACH_NO_READ","ACTUAL_GRAPH_READY","CANONICAL_MEMBER","OPEN_CURRENT_OWNER","DUPLICATE_PATH_ID","ZERO_ONLY_GRAPH_MEMBER","FORGED_EQUAL_REJECTED","NO_EARLY_SELECTION","CHOOSE_EXACT_ROW","CHOOSE_SINGLE_USE","SELECTED_ID_A","STALE_OTHER_GRAPH_ROW","CHOOSE_ZERO_ONLY","SELECTED_ZERO_ID","CLEAR_SINGLE_USE","RESELECT_AFTER_CLEAR","FRESH_WRAPPER_AFTER_CLEAR","CLOSE_NO_SELECTION","CANONICAL_PICK_CLEAR_READ_ONLY","OPEN_HELD_REAL_GRAPH","HELD_ACTUAL_GRAPH_RETURN","PAUSE_CLOSED","RESUME_NEW_EPOCH","OLD_EPOCH_REJECTED","NEW_OWNER_SAME_VM","ADAPTER_IDLE_AFTER_HELD","LATE_OLD_GRAPH_NO_REVIVAL","COMPETING_MAIN","COMPETING_ADMISSION_NO_VM","FRESH_ACTUAL_PICK","FRESH_OWNER_COUNTS","HELD_LIFECYCLE_READ_ONLY","GRAPH_READ_ONLY","CONTROLLED_RENAME_SAME_VM","ATTEMPT_STALE_GRAPH_SELECTION","STALE_PATH_TYPED_REFUSAL","TYPED_REFUSAL_READ_ONLY","FRESH_GRAPH_RAW_PATH","OLD_ROW_REFUSED","FRESH_EXPLICIT_RESELECT","FRESH_PATH_SELECTED","CLEAR_CURRENT_PATH","STALE_RECOVERY_COUNTS","STALE_RESELECT_CLEAR_READ_ONLY"]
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
    def __init__(self, identity, method, emit=lambda _: None):
        self.identity = identity
        self.method = method
        self.emit = emit
        require(identity == ROOM and method in METHODS, "configuration")
        self.state = "before_start"
        self.bundle = {}
        self.stream_class = False
        self.last_key = None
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
            require(self.state in ("before_start", "started"), "status_order")
            key, sep, value = line.removeprefix(STATUS).partition("=")
            require(sep and key not in self.bundle and key in {
                "class", "test", "current", "numtests", "id", "stream", "stack"}, "malformed_status_key")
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
        if self.state in ("started",) and "stack" in self.bundle and self.last_key in ("stack", "stream"):
            if self.identity == ROOM and self.last_key == "stack" and len(self.frames) < 5:
                frame = re.fullmatch(r"\s*at cn\.levanll\.inventory\.ui\.HierarchyPickerViewModelRoomTest[^\r\n]*\(HierarchyPickerViewModelRoomTest\.kt:(\d{1,3})\)", line)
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
            self.emit(f"QA_TEST_STATUS={self.identity}#{self.method}:1")
        elif code == "0":
            require(self.state == "started" and
                    valid and set(self.bundle) == method_keys and self.bundle["stream"] == ".", "pass_bundle_or_order")
            self.state = "passed"
            self.emit(f"QA_TEST_STATUS={self.identity}#{self.method}:0")
        else:
            if (code == "-2" and self.identity == ROOM and self.state == "started" and valid and
                    "stack" in self.bundle and set(self.bundle) == method_keys | {"stack"}):
                value = self.bundle["stack"]
                prefix = re.fullmatch(r"(?:java\.lang\.AssertionError|junit\.framework\.AssertionFailedError): QA_HIERARCHY_PICKER_([A-Z0-9_]+)", value)
                if prefix and prefix.group(1) in ASSERTION_STAGES:
                    self.emit("QA_HIERARCHY_PICKER_ROOM_ASSERTION_STAGE=" + prefix.group(1))
                if self.frames:
                    self.emit("QA_HIERARCHY_PICKER_ROOM_ASSERTION_LINES=" + ",".join(map(str, self.frames)))
            raise Refused("method_failed_skipped_or_malformed_code")
        self.bundle = {}
        self.last_key = None
        self.stream_class = False
        self.frames = []

    def complete(self, exit_code):
        require(exit_code == 0, "adb_exit")
        require(self.state == "done" and not self.bundle, "completion")
        return f"QA_PASSED_CLASS={self.identity}:methods=1:exit0"


def run(command, parser):
    total_deadline = time.monotonic() + 150
    deadline = min(total_deadline, time.monotonic() + 45)
    proc = None
    sel = selectors.DefaultSelector()
    pending = b""
    output_bytes = 0
    def handle(raw):
        nonlocal deadline
        previous = parser.state
        parser.handle(raw)
        if parser.state != previous:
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
            require(output_bytes <= 256 * 1024, "output_limit")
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
    try:
        require(len(argv) == 3, "cli")
        adb, serial, method = argv
        parser = Singleton(ROOM, method, emit=lambda msg: print(msg, flush=True))
        print(f"QA_BEGIN_CLASS={ROOM}:expected=1", flush=True)
        command = [adb, "-s", serial, "shell", "am", "instrument", "--user", "0", "-w", "-r",
                   "-e", "class", parser.identity + "#" + parser.method,
                   "-e", "disposableEmulator", "true", RUNNER]
        print(run(command, parser), flush=True)
    except Refused as refused:
        print("QA_HIERARCHY_PICKER_ROOM_FAIL=" + str(refused), file=sys.stderr, flush=True)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
