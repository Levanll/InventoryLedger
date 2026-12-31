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
CLASS = "cn.levanll.inventory.qa.JournalFilterResponsiveActivityTest"
TEST = "actualJournalCurrentWindowFilter"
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

def capture(argv, seconds=900, out_cap=OUT_CAP, err_cap=ERR_CAP):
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

EXPECTED = (
    "ADMISSION", "FIXTURE", "SNAPSHOT", "P1_SETUP", "P1_CONFIG", "P1_ZH_ENTRY", 
    "P1_ZH_ALL", "P1_ZH_INBOUND", "P1_ZH_OUTBOUND", "P1_ZH_ADJUSTMENT", "P1_ZH_UNKNOWN", "P1_ZH_RESET", 
    "P1_ZH_STALE", "P1_ZH_STALE_CLOSE", "P1_ZH_STALE_CLOSE_OWNER", "P1_ZH_STALE_REREAD", "P1_ZH_STALE_REREAD_OWNER", "P1_ZH_STALE_ALL", 
    "P1_ZH_BACKGROUND", "P1_ZH_EMPTY", "P1_ZH_USEDUP", "P1_ZH_STABLE", "P1_EN_ENTRY", "P1_EN_ALL", 
    "P1_EN_INBOUND", "P1_EN_OUTBOUND", "P1_EN_ADJUSTMENT", "P1_EN_UNKNOWN", "P1_EN_RESET", "P1_EN_STALE", 
    "P1_EN_STALE_CLOSE", "P1_EN_STALE_CLOSE_OWNER", "P1_EN_STALE_REREAD", "P1_EN_STALE_REREAD_OWNER", "P1_EN_STALE_ALL", "P1_EN_BACKGROUND", 
    "P1_EN_EMPTY", "P1_EN_USEDUP", "P1_EN_STABLE", "P2_SETUP", "P2_CONFIG", "P2_ZH_ENTRY", 
    "P2_ZH_ALL", "P2_ZH_INBOUND", "P2_ZH_OUTBOUND", "P2_ZH_ADJUSTMENT", "P2_ZH_UNKNOWN", "P2_ZH_RESET", 
    "P2_ZH_EMPTY", "P2_ZH_USEDUP", "P2_ZH_STABLE", "P2_EN_ENTRY", "P2_EN_ALL", "P2_EN_INBOUND", 
    "P2_EN_OUTBOUND", "P2_EN_ADJUSTMENT", "P2_EN_UNKNOWN", "P2_EN_RESET", "P2_EN_EMPTY", "P2_EN_USEDUP", 
    "P2_EN_STABLE", "P3_SETUP", "P3_CONFIG", "P3_ZH_ENTRY", "P3_ZH_ALL", "P3_ZH_INBOUND", 
    "P3_ZH_OUTBOUND", "P3_ZH_ADJUSTMENT", "P3_ZH_UNKNOWN", "P3_ZH_RESET", "P3_ZH_EMPTY", "P3_ZH_USEDUP", 
    "P3_ZH_STABLE", "P3_EN_ENTRY", "P3_EN_ALL", "P3_EN_INBOUND", "P3_EN_OUTBOUND", "P3_EN_ADJUSTMENT", 
    "P3_EN_UNKNOWN", "P3_EN_RESET", "P3_EN_EMPTY", "P3_EN_USEDUP", "P3_EN_STABLE", "P4_SETUP", 
    "P4_CONFIG", "P4_ZH_ENTRY", "P4_ZH_ALL", "P4_ZH_INBOUND", "P4_ZH_OUTBOUND", "P4_ZH_ADJUSTMENT", 
    "P4_ZH_UNKNOWN", "P4_ZH_RESET", "P4_ZH_EMPTY", "P4_ZH_USEDUP", "P4_ZH_STABLE", "P4_EN_ENTRY", 
    "P4_EN_ALL", "P4_EN_INBOUND", "P4_EN_OUTBOUND", "P4_EN_ADJUSTMENT", "P4_EN_UNKNOWN", "P4_EN_RESET", 
    "P4_EN_EMPTY", "P4_EN_USEDUP", "P4_EN_STABLE", "P5_SETUP", "P5_CONFIG", "P5_ZH_ENTRY", 
    "P5_ZH_ALL", "P5_ZH_INBOUND", "P5_ZH_OUTBOUND", "P5_ZH_ADJUSTMENT", "P5_ZH_UNKNOWN", "P5_ZH_RESET", 
    "P5_ZH_EMPTY", "P5_ZH_USEDUP", "P5_ZH_STABLE", "P5_EN_ENTRY", "P5_EN_ALL", "P5_EN_INBOUND", 
    "P5_EN_OUTBOUND", "P5_EN_ADJUSTMENT", "P5_EN_UNKNOWN", "P5_EN_RESET", "P5_EN_EMPTY", "P5_EN_USEDUP", 
    "P5_EN_STABLE", "P6_SETUP", "P6_CONFIG", "P6_ZH_ENTRY", "P6_ZH_ALL", "P6_ZH_INBOUND", 
    "P6_ZH_OUTBOUND", "P6_ZH_ADJUSTMENT", "P6_ZH_UNKNOWN", "P6_ZH_RESET", "P6_ZH_EMPTY", "P6_ZH_USEDUP", 
    "P6_ZH_STABLE", "P6_EN_ENTRY", "P6_EN_ALL", "P6_EN_INBOUND", "P6_EN_OUTBOUND", "P6_EN_ADJUSTMENT", 
    "P6_EN_UNKNOWN", "P6_EN_RESET", "P6_EN_EMPTY", "P6_EN_USEDUP", "P6_EN_STABLE", "RESTORE_PROFILE", 
    "FINAL_TYPED", "DONE",
)
RESTORE_INDEX = EXPECTED.index("RESTORE_PROFILE")
STATUS_PREFIX = "INSTRUMENTATION_STATUS_CODE: "
STAGE_PREFIX = "INSTRUMENTATION_STATUS: qa_journal_filter_stage="
CLASS_PREFIX = "INSTRUMENTATION_STATUS: class="
TEST_PREFIX = "INSTRUMENTATION_STATUS: test="

def summarize(raw):
    result = dict(format="INVALID", stage_count=0, last_stage="NONE",
                  runner="UNKNOWN", restore="UNAVAILABLE", passed=False, known_failure=False)
    if not raw or len(raw)>OUT_CAP:
        return result
    try:
        text=raw.decode("utf-8", "strict")
    except UnicodeError:
        return result
    if any((ord(c)<32 and c not in "\t\r\n") or 127<=ord(c)<=159 or c in "\u2028\u2029" for c in text):
        return result
    if "\r" in text:
        rest=text.replace("\r\n","")
        if "\r" in rest or "\n" in rest:
            return result
        text=text.replace("\r\n","\n")
    if not text.endswith("\n"):
        return result
    lines=text.split("\n")
    # AOSP raw TextStatusReporter emits INSTRUMENTATION_RESULT rows as
    # one key=value record per Bundle key. Reserve the namespace without
    # treating ordinary stream continuation text as a result row.
    result_keys=set()
    for line in lines:
        if line.startswith("INSTRUMENTATION_RESULT:"):
            if not line.startswith("INSTRUMENTATION_RESULT: "):
                return result
            key,sep,_=line[len("INSTRUMENTATION_RESULT: "):].partition("=")
            if not sep or not key or any(c.isspace() for c in key) or key in result_keys:
                return result
            result_keys.add(key)
    groups,pending={},[]
    for i,line in enumerate(lines):
        if line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            if not line.startswith(STATUS_PREFIX):
                return result
            groups[i],pending=pending,[]
        elif line.startswith("INSTRUMENTATION_STATUS:"):
            if not line.startswith("INSTRUMENTATION_STATUS: "):
                return result
            pending.append(line)
    if pending:
        return result
    stages,progress=[],set()
    early_restore=False
    for i,line in enumerate(lines):
        if line.startswith("INSTRUMENTATION_STATUS: qa_journal_filter_"):
            if not line.startswith(STAGE_PREFIX):
                return result
            if i+1>=len(lines) or lines[i+1]!=STATUS_PREFIX+"2" or groups.get(i+1)!=[line]:
                return result
            if early_restore:
                return result
            stage=line[len(STAGE_PREFIX):]
            if len(stages)<len(EXPECTED) and stage==EXPECTED[len(stages)]:
                stages.append(stage)
            elif stage=="RESTORE_PROFILE" and 3<=len(stages)<RESTORE_INDEX:
                # The test's inner finally may enter restore after an earlier
                # assertion. This is a reached cleanup stage, never a PASS or
                # a successful profile witness. No later progress is accepted.
                early_restore=True
            else:
                return result
            progress.add(i+1)
    if {i for i,line in enumerate(lines) if line==STATUS_PREFIX+"2"}!=progress:
        return result
    records=[(i,line[len(STATUS_PREFIX):]) for i,line in enumerate(lines)
             if line.startswith(STATUS_PREFIX) and i not in progress]
    codes=[code for _,code in records]
    if progress and (not records or codes[0]!="1" or min(progress)<=records[0][0]
                     or (len(records)>=2 and max(progress)>=records[1][0])):
        return result
    runner=("EXACT_SUCCESS_PAIR" if codes==["1","0"] else
            "TEST_FAILURE" if codes==["1","-2"] else
            "TEST_ERROR" if codes==["1","-1"] else
            "START_ONLY" if codes==["1"] else
            "NO_TEST_STATUS" if not codes else "OTHER_STATUS_SEQUENCE")
    identity=(len(records)==2 and all(
        [f for f in groups[i] if f.startswith(CLASS_PREFIX)]==[CLASS_PREFIX+CLASS]
        and [f for f in groups[i] if f.startswith(TEST_PREFIX)]==[TEST_PREFIX+TEST]
        for i,_ in records)
        and [line for line in lines if line.startswith(CLASS_PREFIX)]==[CLASS_PREFIX+CLASS]*2
        and [line for line in lines if line.startswith(TEST_PREFIX)]==[TEST_PREFIX+TEST]*2)
    terminal=[(i,l) for i,l in enumerate(lines) if l.startswith("INSTRUMENTATION_CODE:")]
    terminal_ok=(len(terminal)==1 and terminal[0][1]=="INSTRUMENTATION_CODE: -1"
                 and records and terminal[0][0]>records[-1][0]
                 and all(not l for l in lines[terminal[0][0]+1:]))
    bad=any(l.startswith(("onError:", "INSTRUMENTATION_FAILED:", "INSTRUMENTATION_ABORTED:",
                          "INSTRUMENTATION_RESULT: shortMsg=",
                          "INSTRUMENTATION_RESULT: longMsg=")) for l in lines)
    stacks=[l for l in lines if l.startswith("INSTRUMENTATION_STATUS: stack=")]
    oks=[(i,l) for i,l in enumerate(lines) if l.startswith("OK (")]
    failure_lines=[(i,l) for i,l in enumerate(lines) if l.startswith("FAILURES!!!") or l.startswith("Tests run:")]
    passed=(stages==list(EXPECTED) and runner=="EXACT_SUCCESS_PAIR" and identity
            and terminal_ok and not bad and not stacks and not failure_lines and not early_restore
            and len(oks)==1 and oks[0][1]=="OK (1 test)"
            and records[-1][0]<oks[0][0]<terminal[0][0])
    # Exact settled runner assertion/error plus its standard one-failure
    # summary is the only known non-PASS. All other output is unknown HOLD.
    known_failure=(runner in ("TEST_FAILURE","TEST_ERROR") and identity
        and terminal_ok and not bad and not oks and len(stacks)==1
        and stacks[0] in groups[records[-1][0]]
        and len(failure_lines)==2
        and failure_lines[0][1]=="FAILURES!!!"
        and failure_lines[1][1]=="Tests run: 1,  Failures: 1"
        and records[-1][0]<failure_lines[0][0]<failure_lines[1][0]<terminal[0][0])
    result.update(format="VALID_PREFIX", stage_count=len(stages),
                  last_stage=stages[-1] if stages else "NONE", runner=runner,
                  restore=("EARLY_REACHED" if early_restore else "REACHED" if "RESTORE_PROFILE" in stages else "NOT_REACHED"),
                  passed=passed, known_failure=known_failure)
    return result

def verdict(kind, rc, out, err):
    command=kind
    if kind=="SETTLED":
        command=("ZERO" if rc==0 else "NONZERO_1" if rc==1 else
                 "NONZERO_2" if rc==2 else "SIGNAL" if type(rc) is int and rc<0
                 else "OTHER_NONZERO")
    r=summarize(out)
    print("QA_ITEM_JOURNAL_FILTER_UI_COMMAND="+command,flush=True)
    print("QA_ITEM_JOURNAL_FILTER_UI_STDERR="+("PRESENT" if err else "EMPTY"),flush=True)
    for key in ("format","stage_count","last_stage","runner","restore"):
        print("QA_ITEM_JOURNAL_FILTER_UI_RESULT_"+key.upper()+"="+str(r[key]),flush=True)
    settled=kind=="SETTLED" and rc==0 and not err
    ok=settled and r["passed"]
    known=settled and r["known_failure"]
    print("QA_ITEM_JOURNAL_FILTER_UI_INSTRUMENTATION="+("ONE_EXACT_TEST_SUCCESS" if ok else
          "KNOWN_TEST_FAILURE" if known else "HOLD"),flush=True)
    return 0 if ok else 2 if known else 3

if __name__=="__main__":
    raise SystemExit(verdict(*capture(ARGV)))
