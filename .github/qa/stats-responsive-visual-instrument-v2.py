#!/usr/bin/env python3
"""One bounded owned-emulator instrumentation command; finite receipts only.
Host wrapper admits exact owned synthetic emulator before this helper. No
credentials, raw output logging, remote data, retry, or alternate command.
"""
import os
import selectors
import signal
import subprocess
import time

OUT_CAP = 1024 * 1024
ERR_CAP = 64 * 1024
CLASS = "cn.levanll.inventory.StatsResponsiveActivityTest"
TEST = "responsiveStatsGeometryAndRealCallbacks"
FAILURES = frozenset(("ASSERTION", "COMPOSE_TIMEOUT", "CHECK_OR_STATE", "ARGUMENT",
                      "SECURITY", "TIMEOUT", "OTHER"))
ARGV = ("adb", "-s", "emulator-5562", "shell", "am", "instrument", "-w", "-r",
        "-e", "disposableEmulator", "true", "-e", "class", CLASS + "#" + TEST,
        "cn.levanll.inventory.test/androidx.test.runner.AndroidJUnitRunner")

def group_gone(pid):
    try:
        os.killpg(pid, 0)
    except ProcessLookupError:
        return True
    except OSError:
        return False
    return False

def capture(argv, seconds=240, out_cap=OUT_CAP, err_cap=ERR_CAP):
    """Bound retained data before append; on unknown terminal fail closed."""
    streams = {"stdout": bytearray(), "stderr": bytearray()}
    caps = {"stdout": out_cap, "stderr": err_cap}
    proc = None
    selector = None
    kind, rc = "SPAWN_OR_IO", None
    deadline = time.monotonic() + seconds
    try:
        proc = subprocess.Popen(argv, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, start_new_session=True)
        selector = selectors.DefaultSelector()
        for stream, key in ((proc.stdout, "stdout"), (proc.stderr, "stderr")):
            os.set_blocking(stream.fileno(), False)
            selector.register(stream, selectors.EVENT_READ, key)
        kind = "READING"
        while selector.get_map():
            left = deadline - time.monotonic()
            if left <= 0:
                kind = "TIMEOUT"
                break
            events = selector.select(left)
            if not events:
                kind = "TIMEOUT"
                break
            over = False
            for key, _ in events:
                data = streams[key.data]
                allowance = caps[key.data] - len(data)
                try:
                    chunk = os.read(key.fd, min(65536, allowance + 1))
                except BlockingIOError:
                    continue
                if not chunk:
                    selector.unregister(key.fileobj)
                    continue
                if len(chunk) > allowance:
                    kind = "OUTPUT_LIMIT"
                    over = True
                    break
                data.extend(chunk)
            if over:
                break
        if kind == "READING":
            left = deadline - time.monotonic()
            if left <= 0:
                kind = "TIMEOUT"
            else:
                try:
                    rc = proc.wait(timeout=left)
                    kind = "SETTLED" if group_gone(proc.pid) else "DRAIN_UNCONFIRMED"
                except subprocess.TimeoutExpired:
                    kind = "TIMEOUT"
    except (OSError, ValueError):
        kind = "SPAWN_OR_IO"
    finally:
        if proc is not None:
            if kind != "SETTLED":
                # This is precisely this new subprocess's own process group.
                # No unrelated PID, device, command or serial is addressed.
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                except OSError:
                    kind = "DRAIN_UNCONFIRMED"
                try:
                    proc.wait(timeout=5)
                except (OSError, subprocess.TimeoutExpired):
                    kind = "DRAIN_UNCONFIRMED"
                if not group_gone(proc.pid):
                    kind = "DRAIN_UNCONFIRMED"
            for stream in (proc.stdout, proc.stderr):
                if stream is not None:
                    stream.close()
        if selector is not None:
            selector.close()
    return kind, rc, bytes(streams["stdout"]), bytes(streams["stderr"])

def expected_stages():
    stages = ["TEST_ENTRY", "DEVICE_ADMITTED", "FIXTURE_COMMITTED", "ACTIVITY_LAUNCHED",
              "COMPOSE_ATTACHED", "INITIAL_ROWS_READY"]
    for index in range(1, 6):
        stages.extend((f"P{index}_VIEWPORT_ENTRY", f"P{index}_VIEWPORT_OK"))
        for lang in ("ZH", "EN"):
            prefix = f"P{index}_{lang}_"
            stages.extend(prefix + suffix for suffix in
                          ("ENTRY", "GEOMETRY", "STOCK_LIST", "OUTBOUND_LIST", "MONTH_NAV"))
            if index == 1:
                stages.append(prefix + "ROUTES")
            stages.append(prefix + "LANGUAGE_SWITCH")
    stages.extend(("MATRIX_COMPLETE", "TEST_COMPLETE"))
    return tuple(stages)

EXPECTED = expected_stages()
TEXT_IDS = ("TITLE", "LANGUAGE", "CATEGORY", "STOCK", "OUTBOUND", "MONTH")
CONTROL_IDS = ("LANGUAGE", "CATEGORY", "SETTINGS", "PREV", "MONTH", "NEXT", "STOCK", "OUTBOUND")
GEOM_POINTS = (
    "GEOM_LANGUAGE_STATE",
    *(f"TEXT_{name}_{check}" for name in TEXT_IDS
      for check in ("DISPLAY", "LAYOUT", "COUNT", "OVERFLOW_WIDTH", "OVERFLOW_HEIGHT", "OVERFLOW")),
    *(f"CONTROL_{name}_DISPLAY" for name in CONTROL_IDS),
    *(f"CONTROL_{name}_{check}" for name in CONTROL_IDS
      for check in ("VISUAL_FULL", "FIT", "WIDTH", "HEIGHT")),
    *(f"PAIR_{a}_{b}" for i, a in enumerate(CONTROL_IDS) for b in CONTROL_IDS[i+1:]),
    *(f"TOUCH_{name}_BOUNDS" for name in CONTROL_IDS),
    *(f"TOUCH_{name}_{check}" for name in CONTROL_IDS
      for check in ("FIT", "WIDTH", "HEIGHT")),
    *(f"TOUCH_PAIR_{a}_{b}" for i, a in enumerate(CONTROL_IDS) for b in CONTROL_IDS[i+1:]),
    "GEOM_NEXT_DISABLED",
)
VIEWPORT_POINTS = ("VIEWPORT_DISPLAY", "VIEWPORT_WIDTH", "VIEWPORT_HEIGHT")

def failure_receipt(value, stage):
    """Finite point names in actual assertion order; never return raw text."""
    category, sep, detail = value.partition(":")
    if not sep or category not in FAILURES:
        return None
    points = detail.split(",")
    if len(points) == 1 and points[0] == "PHASE_OTHER":
        return category, points[0]
    if stage in {f"P{i}_VIEWPORT_ENTRY" for i in range(1, 6)}:
        if len(points) == 1 and points[0] in VIEWPORT_POINTS:
            return category, points[0]
        return None
    if stage not in {f"P{i}_{lang}_ENTRY" for i in range(1, 6) for lang in ("ZH", "EN")}:
        return None
    if not points or len(points) > len(GEOM_POINTS):
        return None
    if points == ["GEOM_LANGUAGE_STATE"]:
        return category, points[0]
    if "GEOM_LANGUAGE_STATE" in points:
        return None
    if any(point not in GEOM_POINTS for point in points):
        return None
    order = [GEOM_POINTS.index(point) for point in points]
    if order != sorted(set(order)):
        return None
    return category, ",".join(points)
STATUS_PREFIX = "INSTRUMENTATION_STATUS_CODE: "
STAGE_PREFIX = "INSTRUMENTATION_STATUS: qa_stats_stage="
FAILURE_PREFIX = "INSTRUMENTATION_STATUS: qa_stats_failure="

def count_label(n):
    return ("ZERO", "ONE", "TWO")[n] if 0 <= n <= 2 else "OTHER"

def summarize(raw):
    """No user strings, raw traces, arbitrary values, or test logs returned."""
    result = dict(format="INVALID", stage_count=0, last_stage="NONE",
                  failure="UNAVAILABLE", failure_points="UNAVAILABLE", classes="ZERO", methods="ZERO",
                  runner="UNKNOWN", passed=False)
    if not raw or len(raw) > OUT_CAP:
        return result
    try:
        text = raw.decode("utf-8", errors="strict")
    except UnicodeError:
        return result
    if any(ord(c) < 32 and c not in "\t\r\n" for c in text):
        return result
    if "\r" in text:
        if "\r" in text.replace("\r\n", "") or "\n" in text.replace("\r\n", ""):
            return result
        text = text.replace("\r\n", "\n")
    if not text.endswith("\n"):
        return result
    lines = text.split("\n")
    result["classes"] = count_label(lines.count("INSTRUMENTATION_STATUS: class=" + CLASS))
    result["methods"] = count_label(lines.count("INSTRUMENTATION_STATUS: test=" + TEST))
    # Reserve the entire protocol status-code namespace and keep each bundle
    # through its terminal status code. Runner stream continuation text may
    # span lines, but an admitted custom bundle must contain one exact key.
    groups, pending = {}, []
    for i, line in enumerate(lines):
        if line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            if not line.startswith(STATUS_PREFIX):
                return result
            groups[i], pending = pending, []
        elif line.startswith("INSTRUMENTATION_STATUS:"):
            if not line.startswith("INSTRUMENTATION_STATUS: "):
                return result
            pending.append(line)
    if pending:
        return result
    stages, failures, progress = [], [], set()
    for i, line in enumerate(lines):
        if line.startswith(STAGE_PREFIX) or line.startswith(FAILURE_PREFIX):
            if (i+1 >= len(lines) or lines[i+1] != STATUS_PREFIX + "2"
                    or groups.get(i+1) != [line]):
                return result
            progress.add(i+1)
            if line.startswith(STAGE_PREFIX):
                stage = line[len(STAGE_PREFIX):]
                if failures or len(stages) >= len(EXPECTED) or stage != EXPECTED[len(stages)]:
                    return result
                stages.append(stage)
            else:
                receipt = failure_receipt(line[len(FAILURE_PREFIX):], stages[-1] if stages else "NONE")
                if failures or receipt is None:
                    return result
                failures.append(receipt)
    # Every custom progress code must have exactly one recognized adjacent
    # receipt. No extra status code can be silently removed.
    if {i for i, line in enumerate(lines) if line == STATUS_PREFIX+"2"} != progress:
        return result
    runner_records = [(i, line[len(STATUS_PREFIX):]) for i, line in enumerate(lines)
                      if line.startswith(STATUS_PREFIX) and i not in progress]
    runner_codes = [code for _, code in runner_records]
    # A receipt is part of the test only between its actual start and
    # terminal status. An aborted run may have no terminal status yet.
    if progress:
        if not runner_records or runner_codes[0] != "1" or min(progress) <= runner_records[0][0]:
            return result
        if len(runner_records) >= 2 and max(progress) >= runner_records[1][0]:
            return result
    if runner_codes == ["1", "0"]:
        runner = "EXACT_SUCCESS_PAIR"
    elif runner_codes == ["1", "-2"]:
        runner = "TEST_FAILURE"
    elif runner_codes == ["1", "-1"]:
        runner = "TEST_ERROR"
    elif runner_codes == ["1"]:
        runner = "START_ONLY"
    elif not runner_codes:
        runner = "NO_TEST_STATUS"
    else:
        runner = "OTHER_STATUS_SEQUENCE"
    # Bind identity to each actual runner bundle, not merely two total rows.
    runner_identity = len(runner_records)==2 and all(
        [f for f in groups[i] if f.startswith("INSTRUMENTATION_STATUS: class=")] ==
        ["INSTRUMENTATION_STATUS: class=" + CLASS] and
        [f for f in groups[i] if f.startswith("INSTRUMENTATION_STATUS: test=")] ==
        ["INSTRUMENTATION_STATUS: test=" + TEST] for i, _ in runner_records)
    # Preserve original strict single class/method/start/success/final gate.
    failure_lines = any(line.startswith(("INSTRUMENTATION_FAILED:",
        "INSTRUMENTATION_ABORTED:", "INSTRUMENTATION_RESULT: shortMsg=",
        "INSTRUMENTATION_STATUS: stack=")) for line in lines)
    passed = (stages == list(EXPECTED) and not failures and not failure_lines
              and runner == "EXACT_SUCCESS_PAIR" and runner_identity
              and [line for line in lines if line.startswith("INSTRUMENTATION_STATUS: class=")] ==
                  ["INSTRUMENTATION_STATUS: class=" + CLASS]*2
              and [line for line in lines if line.startswith("INSTRUMENTATION_STATUS: test=")] ==
                  ["INSTRUMENTATION_STATUS: test=" + TEST]*2
              and [line for line in lines if line.startswith("INSTRUMENTATION_CODE:")] ==
                  ["INSTRUMENTATION_CODE: -1"]
              and [line for line in lines if line.startswith("OK (")] == ["OK (1 test)"])
    # No raw text stored or printed by this summary.
    result.update(format="VALID_PREFIX", stage_count=len(stages),
                  last_stage=stages[-1] if stages else "NONE",
                  failure=failures[0][0] if failures else ("RUNNER_FAILURE" if failure_lines else "NONE"),
                  failure_points=failures[0][1] if failures else "NONE",
                  runner=runner, passed=passed)
    return result

def verdict(kind, rc, out, err):
    command = kind
    if kind == "SETTLED":
        command = ("ZERO" if rc == 0 else "NONZERO_1" if rc == 1 else
                   "NONZERO_2" if rc == 2 else "SIGNAL" if type(rc) is int and rc < 0
                   else "OTHER_NONZERO")
    r = summarize(out)
    print("QA_STATS_VISUAL_COMMAND="+command, flush=True)
    print("QA_STATS_VISUAL_STDERR="+("PRESENT" if err else "EMPTY"), flush=True)
    for key in ("format", "stage_count", "last_stage", "failure", "failure_points", "classes", "methods", "runner"):
        print("QA_STATS_VISUAL_RESULT_"+key.upper()+"="+str(r[key]), flush=True)
    ok = kind=="SETTLED" and rc==0 and not err and r["passed"]
    print("QA_STATS_VISUAL_INSTRUMENTATION="+("ONE_EXACT_TEST_SUCCESS" if ok else "HOLD"), flush=True)
    # All unsuccessful outcomes retain owned scratch via the existing
    # host's strict unresolved/unknown cleanup admission (exit 3).
    # Successful instrumentation alone still is not the final host gate.
    return 0 if ok else 3

if __name__ == "__main__":
    raise SystemExit(verdict(*capture(ARGV)))
