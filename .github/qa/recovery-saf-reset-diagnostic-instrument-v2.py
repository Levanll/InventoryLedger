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
CLASS = "cn.levanll.inventory.qa.RecoverySafProviderResetDiagnosticTest"
TEST = "actualProviderResetDiagnostic"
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

def capture(argv, seconds=120, out_cap=OUT_CAP, err_cap=ERR_CAP):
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

EXPECTED = ("ADMISSION", "TARGET_IDENTITY", "PROVIDER_UID", "PROVIDER_RESOLVE",
            "PROVIDER_PROCESS", "CALL_BEGIN", "CALL_RETURN", "RESULT_PRESENT", "RESULT_KEYS",
            "RESULT_UID", "RESULT_GENERATION", "RESULT_WRITES", "RESULT_READS", "RESULT_LENGTH",
            "RESULT_DRAINED", "RESULT_ENTERED", "NO_DATA", "DIAGNOSTIC_DONE")
CALL_FAILURES = frozenset(("QA_RESET_CONTEXT", "QA_RESET_CONTEXT_PACKAGE", "QA_RESET_DISTINCT_UID",
    "QA_RESET_CALLER_UID", "QA_RESET_TARGET_DEBUG", "QA_RESET_EXTRAS", "QA_RESET_SCENARIO",
    "QA_RESET_DRAINED", "QA_RESET_PARTIAL", "QA_RESET_FILE_DELETE", "CALL_STATE_OTHER",
    "CALL_SECURITY", "CALL_ARGUMENT", "CALL_ASSERTION", "CALL_OTHER"))
GENERAL_FAILURES = frozenset(("ASSERTION", "SECURITY", "ARGUMENT", "STATE_OTHER", "OTHER"))
STATUS_PREFIX = "INSTRUMENTATION_STATUS_CODE: "
STAGE_PREFIX = "INSTRUMENTATION_STATUS: qa_recovery_reset_stage="
FAILURE_PREFIX = "INSTRUMENTATION_STATUS: qa_recovery_reset_failure="
CLASS_PREFIX = "INSTRUMENTATION_STATUS: class="
TEST_PREFIX = "INSTRUMENTATION_STATUS: test="

def summarize(raw):
    result = dict(format="INVALID", stage_count=0, last_stage="NONE",
                  runner="UNKNOWN", failure="UNAVAILABLE", passed=False, known_failure=False)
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
    stages,progress,failures=[],set(),[]
    for i,line in enumerate(lines):
        if line.startswith("INSTRUMENTATION_STATUS: qa_recovery_reset_"):
            if not line.startswith((STAGE_PREFIX, FAILURE_PREFIX)):
                return result
            if i+1>=len(lines) or lines[i+1]!=STATUS_PREFIX+"2" or groups.get(i+1)!=[line]:
                return result
            if failures:
                return result
            if line.startswith(STAGE_PREFIX):
                stage=line[len(STAGE_PREFIX):]
                if len(stages)>=len(EXPECTED) or stage!=EXPECTED[len(stages)]:
                    return result
                stages.append(stage)
            else:
                failure=line[len(FAILURE_PREFIX):]
                last=stages[-1] if stages else "NONE"
                if not (failure in GENERAL_FAILURES or
                        (failure in CALL_FAILURES and last=="CALL_BEGIN") or
                        (failure=="RESULT_NULL" and last=="RESULT_PRESENT")):
                    return result
                failures.append(failure)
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
            and terminal_ok and not bad and not stacks and not failure_lines and not failures
            and len(oks)==1 and oks[0][1]=="OK (1 test)"
            and records[-1][0]<oks[0][0]<terminal[0][0])
    # Exact settled runner assertion/error plus its standard one-failure
    # summary is the only known non-PASS. All other output is unknown HOLD.
    known_failure=(runner in ("TEST_FAILURE","TEST_ERROR") and identity
        and terminal_ok and not bad and not oks and len(stacks)==1 and len(failures)==1
        and stacks[0] in groups[records[-1][0]]
        and len(failure_lines)==2
        and failure_lines[0][1]=="FAILURES!!!"
        and failure_lines[1][1]=="Tests run: 1,  Failures: 1"
        and records[-1][0]<failure_lines[0][0]<failure_lines[1][0]<terminal[0][0])
    result.update(format="VALID_PREFIX", stage_count=len(stages),
                  last_stage=stages[-1] if stages else "NONE", runner=runner,
                  failure=failures[0] if failures else "NONE",
                  passed=passed, known_failure=known_failure)
    return result

def verdict(kind, rc, out, err):
    command=kind
    if kind=="SETTLED":
        command=("ZERO" if rc==0 else "NONZERO_1" if rc==1 else
                 "NONZERO_2" if rc==2 else "SIGNAL" if type(rc) is int and rc<0
                 else "OTHER_NONZERO")
    r=summarize(out)
    print("QA_RECOVERY_RESET_DIAGNOSTIC_COMMAND="+command,flush=True)
    print("QA_RECOVERY_RESET_DIAGNOSTIC_STDERR="+("PRESENT" if err else "EMPTY"),flush=True)
    for key in ("format","stage_count","last_stage","runner","failure"):
        print("QA_RECOVERY_RESET_DIAGNOSTIC_RESULT_"+key.upper()+"="+str(r[key]),flush=True)
    settled=kind=="SETTLED" and rc==0 and not err
    ok=settled and r["passed"]
    known=settled and r["known_failure"]
    print("QA_RECOVERY_RESET_DIAGNOSTIC_INSTRUMENTATION="+("ONE_EXACT_TEST_SUCCESS" if ok else
          "KNOWN_TEST_FAILURE" if known else "HOLD"),flush=True)
    return 0 if ok else 2 if known else 3

if __name__=="__main__":
    raise SystemExit(verdict(*capture(ARGV)))
