#!/usr/bin/env python3
"""One bounded owned-emulator instrumentation command; finite receipts only.
Host wrapper admits exact owned synthetic emulator before this helper. No
credentials, raw output logging, remote data, retry, or alternate command.
"""
import os
import re
import selectors
import signal
import subprocess
import time

OUT_CAP = 1024 * 1024
ERR_CAP = 64 * 1024
CLASS = "cn.levanll.inventory.qa.CategoryManageResponsiveActivityTest"
TEST = "actualCategoryManagementResponsiveOffersCancelWithoutWrites"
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
    "ADMISSION", "FIXTURE", "SNAPSHOT", "P1_SETUP", "P1_ZH_LANGUAGE",
    "P1_ZH_HEADER", "P1_ZH_ROOT_REACH", "P1_ZH_KEYS", "P1_ZH_ROW_1_NAME", "P1_ZH_ROW_1_ACTIONS",
    "P1_ZH_ROW_1_MODE", "P1_ZH_ROW_2_NAME", "P1_ZH_ROW_2_ACTIONS", "P1_ZH_ROW_2_MODE", "P1_ZH_ROW_3_NAME",
    "P1_ZH_ROW_3_ACTIONS", "P1_ZH_ROW_3_MODE", "P1_ZH_ROW_4_NAME", "P1_ZH_ROW_4_ACTIONS", "P1_ZH_ROW_4_MODE",
    "P1_ZH_ROW_5_NAME", "P1_ZH_ROW_5_ACTIONS", "P1_ZH_ROW_5_MODE", "P1_ZH_ROW_6_NAME", "P1_ZH_ROW_6_ACTIONS",
    "P1_ZH_ROW_6_MODE", "P1_ZH_RENAME_A_OFFER", "P1_ZH_RENAME_A_CANCEL", "P1_ZH_RENAME_B_OFFER", "P1_ZH_RENAME_B_CANCEL",
    "P1_ZH_CHILD_OFFER", "P1_ZH_CHILD_CANCEL", "P1_ZH_ROOT_OFFER", "P1_ZH_ROOT_CANCEL", "P1_ZH_DELETE_OFFER",
    "P1_ZH_DELETE_CANCEL", "P1_ZH_TYPED", "P1_EN_LANGUAGE", "P1_EN_HEADER", "P1_EN_ROOT_REACH",
    "P1_EN_KEYS", "P1_EN_ROW_1_NAME", "P1_EN_ROW_1_ACTIONS", "P1_EN_ROW_1_MODE", "P1_EN_ROW_2_NAME",
    "P1_EN_ROW_2_ACTIONS", "P1_EN_ROW_2_MODE", "P1_EN_ROW_3_NAME", "P1_EN_ROW_3_ACTIONS", "P1_EN_ROW_3_MODE",
    "P1_EN_ROW_4_NAME", "P1_EN_ROW_4_ACTIONS", "P1_EN_ROW_4_MODE", "P1_EN_ROW_5_NAME", "P1_EN_ROW_5_ACTIONS",
    "P1_EN_ROW_5_MODE", "P1_EN_ROW_6_NAME", "P1_EN_ROW_6_ACTIONS", "P1_EN_ROW_6_MODE", "P1_EN_RENAME_A_OFFER",
    "P1_EN_RENAME_A_CANCEL", "P1_EN_RENAME_B_OFFER", "P1_EN_RENAME_B_CANCEL", "P1_EN_CHILD_OFFER", "P1_EN_CHILD_CANCEL",
    "P1_EN_ROOT_OFFER", "P1_EN_ROOT_CANCEL", "P1_EN_DELETE_OFFER", "P1_EN_DELETE_CANCEL", "P1_EN_TYPED",
    "P1_BACK", "P2_SETUP", "P2_ZH_LANGUAGE", "P2_ZH_HEADER", "P2_ZH_ROOT_REACH",
    "P2_ZH_KEYS", "P2_ZH_ROW_1_NAME", "P2_ZH_ROW_1_ACTIONS", "P2_ZH_ROW_1_MODE", "P2_ZH_ROW_2_NAME",
    "P2_ZH_ROW_2_ACTIONS", "P2_ZH_ROW_2_MODE", "P2_ZH_ROW_3_NAME", "P2_ZH_ROW_3_ACTIONS", "P2_ZH_ROW_3_MODE",
    "P2_ZH_ROW_4_NAME", "P2_ZH_ROW_4_ACTIONS", "P2_ZH_ROW_4_MODE", "P2_ZH_ROW_5_NAME", "P2_ZH_ROW_5_ACTIONS",
    "P2_ZH_ROW_5_MODE", "P2_ZH_ROW_6_NAME", "P2_ZH_ROW_6_ACTIONS", "P2_ZH_ROW_6_MODE", "P2_ZH_TYPED",
    "P2_EN_LANGUAGE", "P2_EN_HEADER", "P2_EN_ROOT_REACH", "P2_EN_KEYS", "P2_EN_ROW_1_NAME",
    "P2_EN_ROW_1_ACTIONS", "P2_EN_ROW_1_MODE", "P2_EN_ROW_2_NAME", "P2_EN_ROW_2_ACTIONS", "P2_EN_ROW_2_MODE",
    "P2_EN_ROW_3_NAME", "P2_EN_ROW_3_ACTIONS", "P2_EN_ROW_3_MODE", "P2_EN_ROW_4_NAME", "P2_EN_ROW_4_ACTIONS",
    "P2_EN_ROW_4_MODE", "P2_EN_ROW_5_NAME", "P2_EN_ROW_5_ACTIONS", "P2_EN_ROW_5_MODE", "P2_EN_ROW_6_NAME",
    "P2_EN_ROW_6_ACTIONS", "P2_EN_ROW_6_MODE", "P2_EN_TYPED", "P2_BACK", "P3_SETUP",
    "P3_ZH_LANGUAGE", "P3_ZH_HEADER", "P3_ZH_ROOT_REACH", "P3_ZH_KEYS", "P3_ZH_ROW_1_NAME",
    "P3_ZH_ROW_1_ACTIONS", "P3_ZH_ROW_1_MODE", "P3_ZH_ROW_2_NAME", "P3_ZH_ROW_2_ACTIONS", "P3_ZH_ROW_2_MODE",
    "P3_ZH_ROW_3_NAME", "P3_ZH_ROW_3_ACTIONS", "P3_ZH_ROW_3_MODE", "P3_ZH_ROW_4_NAME", "P3_ZH_ROW_4_ACTIONS",
    "P3_ZH_ROW_4_MODE", "P3_ZH_ROW_5_NAME", "P3_ZH_ROW_5_ACTIONS", "P3_ZH_ROW_5_MODE", "P3_ZH_ROW_6_NAME",
    "P3_ZH_ROW_6_ACTIONS", "P3_ZH_ROW_6_MODE", "P3_ZH_TYPED", "P3_EN_LANGUAGE", "P3_EN_HEADER",
    "P3_EN_ROOT_REACH", "P3_EN_KEYS", "P3_EN_ROW_1_NAME", "P3_EN_ROW_1_ACTIONS", "P3_EN_ROW_1_MODE",
    "P3_EN_ROW_2_NAME", "P3_EN_ROW_2_ACTIONS", "P3_EN_ROW_2_MODE", "P3_EN_ROW_3_NAME", "P3_EN_ROW_3_ACTIONS",
    "P3_EN_ROW_3_MODE", "P3_EN_ROW_4_NAME", "P3_EN_ROW_4_ACTIONS", "P3_EN_ROW_4_MODE", "P3_EN_ROW_5_NAME",
    "P3_EN_ROW_5_ACTIONS", "P3_EN_ROW_5_MODE", "P3_EN_ROW_6_NAME", "P3_EN_ROW_6_ACTIONS", "P3_EN_ROW_6_MODE",
    "P3_EN_TYPED", "P3_BACK", "P4_SETUP", "P4_ZH_LANGUAGE", "P4_ZH_HEADER",
    "P4_ZH_ROOT_REACH", "P4_ZH_KEYS", "P4_ZH_ROW_1_NAME", "P4_ZH_ROW_1_ACTIONS", "P4_ZH_ROW_1_MODE",
    "P4_ZH_ROW_2_NAME", "P4_ZH_ROW_2_ACTIONS", "P4_ZH_ROW_2_MODE", "P4_ZH_ROW_3_NAME", "P4_ZH_ROW_3_ACTIONS",
    "P4_ZH_ROW_3_MODE", "P4_ZH_ROW_4_NAME", "P4_ZH_ROW_4_ACTIONS", "P4_ZH_ROW_4_MODE", "P4_ZH_ROW_5_NAME",
    "P4_ZH_ROW_5_ACTIONS", "P4_ZH_ROW_5_MODE", "P4_ZH_ROW_6_NAME", "P4_ZH_ROW_6_ACTIONS", "P4_ZH_ROW_6_MODE",
    "P4_ZH_RENAME_A_OFFER", "P4_ZH_RENAME_A_CANCEL", "P4_ZH_RENAME_B_OFFER", "P4_ZH_RENAME_B_CANCEL", "P4_ZH_CHILD_OFFER",
    "P4_ZH_CHILD_CANCEL", "P4_ZH_ROOT_OFFER", "P4_ZH_ROOT_CANCEL", "P4_ZH_DELETE_OFFER", "P4_ZH_DELETE_CANCEL",
    "P4_ZH_TYPED", "P4_EN_LANGUAGE", "P4_EN_HEADER", "P4_EN_ROOT_REACH", "P4_EN_KEYS",
    "P4_EN_ROW_1_NAME", "P4_EN_ROW_1_ACTIONS", "P4_EN_ROW_1_MODE", "P4_EN_ROW_2_NAME", "P4_EN_ROW_2_ACTIONS",
    "P4_EN_ROW_2_MODE", "P4_EN_ROW_3_NAME", "P4_EN_ROW_3_ACTIONS", "P4_EN_ROW_3_MODE", "P4_EN_ROW_4_NAME",
    "P4_EN_ROW_4_ACTIONS", "P4_EN_ROW_4_MODE", "P4_EN_ROW_5_NAME", "P4_EN_ROW_5_ACTIONS", "P4_EN_ROW_5_MODE",
    "P4_EN_ROW_6_NAME", "P4_EN_ROW_6_ACTIONS", "P4_EN_ROW_6_MODE", "P4_EN_RENAME_A_OFFER", "P4_EN_RENAME_A_CANCEL",
    "P4_EN_RENAME_B_OFFER", "P4_EN_RENAME_B_CANCEL", "P4_EN_CHILD_OFFER", "P4_EN_CHILD_CANCEL", "P4_EN_ROOT_OFFER",
    "P4_EN_ROOT_CANCEL", "P4_EN_DELETE_OFFER", "P4_EN_DELETE_CANCEL", "P4_EN_TYPED", "P4_BACK",
    "P5_SETUP", "P5_ZH_LANGUAGE", "P5_ZH_HEADER", "P5_ZH_ROOT_REACH", "P5_ZH_KEYS",
    "P5_ZH_ROW_1_NAME", "P5_ZH_ROW_1_ACTIONS", "P5_ZH_ROW_1_MODE", "P5_ZH_ROW_2_NAME", "P5_ZH_ROW_2_ACTIONS",
    "P5_ZH_ROW_2_MODE", "P5_ZH_ROW_3_NAME", "P5_ZH_ROW_3_ACTIONS", "P5_ZH_ROW_3_MODE", "P5_ZH_ROW_4_NAME",
    "P5_ZH_ROW_4_ACTIONS", "P5_ZH_ROW_4_MODE", "P5_ZH_ROW_5_NAME", "P5_ZH_ROW_5_ACTIONS", "P5_ZH_ROW_5_MODE",
    "P5_ZH_ROW_6_NAME", "P5_ZH_ROW_6_ACTIONS", "P5_ZH_ROW_6_MODE", "P5_ZH_RENAME_A_OFFER", "P5_ZH_RENAME_A_CANCEL",
    "P5_ZH_RENAME_B_OFFER", "P5_ZH_RENAME_B_CANCEL", "P5_ZH_CHILD_OFFER", "P5_ZH_CHILD_CANCEL", "P5_ZH_ROOT_OFFER",
    "P5_ZH_ROOT_CANCEL", "P5_ZH_DELETE_OFFER", "P5_ZH_DELETE_CANCEL", "P5_ZH_TYPED", "P5_EN_LANGUAGE",
    "P5_EN_HEADER", "P5_EN_ROOT_REACH", "P5_EN_KEYS", "P5_EN_ROW_1_NAME", "P5_EN_ROW_1_ACTIONS",
    "P5_EN_ROW_1_MODE", "P5_EN_ROW_2_NAME", "P5_EN_ROW_2_ACTIONS", "P5_EN_ROW_2_MODE", "P5_EN_ROW_3_NAME",
    "P5_EN_ROW_3_ACTIONS", "P5_EN_ROW_3_MODE", "P5_EN_ROW_4_NAME", "P5_EN_ROW_4_ACTIONS", "P5_EN_ROW_4_MODE",
    "P5_EN_ROW_5_NAME", "P5_EN_ROW_5_ACTIONS", "P5_EN_ROW_5_MODE", "P5_EN_ROW_6_NAME", "P5_EN_ROW_6_ACTIONS",
    "P5_EN_ROW_6_MODE", "P5_EN_RENAME_A_OFFER", "P5_EN_RENAME_A_CANCEL", "P5_EN_RENAME_B_OFFER", "P5_EN_RENAME_B_CANCEL",
    "P5_EN_CHILD_OFFER", "P5_EN_CHILD_CANCEL", "P5_EN_ROOT_OFFER", "P5_EN_ROOT_CANCEL", "P5_EN_DELETE_OFFER",
    "P5_EN_DELETE_CANCEL", "P5_EN_TYPED", "P5_BACK", "MODE_COVERAGE", "RESTORE_PROFILE",
    "FINAL_TYPED", "DONE",
)
RESTORE_INDEX = EXPECTED.index("RESTORE_PROFILE")
STATUS_PREFIX = "INSTRUMENTATION_STATUS_CODE: "
STAGE_PREFIX = "INSTRUMENTATION_STATUS: qa_category_manage_stage="
CLASS_PREFIX = "INSTRUMENTATION_STATUS: class="
TEST_PREFIX = "INSTRUMENTATION_STATUS: test="
DIAGNOSTIC_FAILURE_PREFIX = "INSTRUMENTATION_STATUS: qa_category_manage_diagnostic_failure="
SETUP_STAGES = frozenset(x for x in EXPECTED if re.fullmatch(r"P[1-5]_SETUP",x))
LANGUAGE_STAGES = frozenset(x for x in EXPECTED if re.fullmatch(r"P[1-5]_(?:ZH|EN)_LANGUAGE",x))
SETUP_CATEGORIES = frozenset((
    "SCREEN_ENTER", "SCREEN_SIZE_COMMAND", "SCREEN_FONT_COMMAND", "SCREEN_DEADLINE",
    "SCREEN_CONFIG_READ", "SCREEN_CONFIG_WIDTH", "SCREEN_CONFIG_DENSITY", "SCREEN_CONFIG_FONT",
    "SCREEN_CONFIG_ORIENTATION", "SCREEN_PHYSICAL_DISPLAY_LOOKUP", "SCREEN_PHYSICAL_REAL_SIZE_READ", "SCREEN_PHYSICAL_WINDOW_CONTEXT",
    "SCREEN_PHYSICAL_MAXIMUM_READ", "SCREEN_PHYSICAL_BOUNDS_READ", "SCREEN_PHYSICAL_DISPLAY_ID", "SCREEN_PHYSICAL_REAL_WIDTH",
    "SCREEN_PHYSICAL_REAL_HEIGHT", "SCREEN_PHYSICAL_BOUNDS_WIDTH", "SCREEN_PHYSICAL_BOUNDS_HEIGHT", "SCREEN_PHYSICAL_MAX_DENSITY",
    "SCREEN_PHYSICAL_PORTRAIT_SIZE", "ACTIVITY_LAUNCH", "ACTIVITY_ON_ACTIVITY", "ACT_CONFIG_READ",
    "ACT_CONFIG_WIDTH", "ACT_CONFIG_DENSITY", "ACT_CONFIG_FONT", "ACT_CONFIG_ORIENTATION",
    "ACT_NOT_MULTI_WINDOW", "ACT_NOT_PIP", "ACT_DISPLAY_ID", "ACT_MAXIMUM_READ",
    "ACT_CURRENT_READ", "ACT_CURRENT_BOUNDS_READ", "ACT_MAXIMUM_EQUALS_CURRENT", "ACT_WINDOW_WIDTH",
    "ACT_WINDOW_HEIGHT", "ACT_WINDOW_PORTRAIT", "ACT_MAX_DENSITY", "ACT_CURRENT_DENSITY",
    "ACT_INSETS_READ", "ACT_INSET_LEFT", "ACT_INSET_TOP", "ACT_INSET_RIGHT",
    "ACT_INSET_BOTTOM", "ACT_INSET_AVAILABLE_WIDTH", "ACT_INSET_AVAILABLE_HEIGHT", "ACT_CONFIG_HEIGHT",
    "ACT_PHYSICAL_DISPLAY_LOOKUP", "ACT_PHYSICAL_REAL_SIZE_READ", "ACT_PHYSICAL_WINDOW_CONTEXT", "ACT_PHYSICAL_MAXIMUM_READ",
    "ACT_PHYSICAL_BOUNDS_READ", "ACT_PHYSICAL_DISPLAY_ID", "ACT_PHYSICAL_REAL_WIDTH", "ACT_PHYSICAL_REAL_HEIGHT",
    "ACT_PHYSICAL_BOUNDS_WIDTH", "ACT_PHYSICAL_BOUNDS_HEIGHT", "ACT_PHYSICAL_MAX_DENSITY", "ACT_PHYSICAL_PORTRAIT_SIZE",
    "ACTIVITY_VIEWMODEL", "ACTIVITY_SET_CONTENT", "ACTIVITY_BEFORE_LANGUAGE", "ACTIVITY_MOUNT_TOKEN",
    "ACT_CONFIG_HEIGHT_BELOW_CURRENT_INSET_LOWER_DISPLAY_SAME", "ACT_CONFIG_HEIGHT_BELOW_CURRENT_INSET_LOWER_DISPLAY_BELOW",
    "ACT_CONFIG_HEIGHT_BELOW_CURRENT_INSET_LOWER_DISPLAY_ABOVE", "ACT_CONFIG_HEIGHT_BELOW_CURRENT_INSET_LOWER_DISPLAY_UNAVAILABLE",
    "ACT_CONFIG_HEIGHT_ABOVE_FULL_WINDOW_UPPER_DISPLAY_ABOVE", "ACT_CONFIG_HEIGHT_ABOVE_FULL_WINDOW_UPPER_DISPLAY_UNAVAILABLE",
))
LANGUAGE_CATEGORIES = frozenset((
    "LANG_ENTER", "LANG_RUN_ON_IDLE", "LANG_SET", "LANG_WAIT_IDLE",
    "LANG_ON_ACTIVITY", "LANG_COMPARE_OWNER", "LANG_ACT_CONFIG_READ", "LANG_ACT_CONFIG_WIDTH",
    "LANG_ACT_CONFIG_DENSITY", "LANG_ACT_CONFIG_FONT", "LANG_ACT_CONFIG_ORIENTATION", "LANG_ACT_NOT_MULTI_WINDOW",
    "LANG_ACT_NOT_PIP", "LANG_ACT_DISPLAY_ID", "LANG_ACT_MAXIMUM_READ", "LANG_ACT_CURRENT_READ",
    "LANG_ACT_CURRENT_BOUNDS_READ", "LANG_ACT_MAXIMUM_EQUALS_CURRENT", "LANG_ACT_WINDOW_WIDTH", "LANG_ACT_WINDOW_HEIGHT",
    "LANG_ACT_WINDOW_PORTRAIT", "LANG_ACT_MAX_DENSITY", "LANG_ACT_CURRENT_DENSITY", "LANG_ACT_INSETS_READ",
    "LANG_ACT_INSET_LEFT", "LANG_ACT_INSET_TOP", "LANG_ACT_INSET_RIGHT", "LANG_ACT_INSET_BOTTOM",
    "LANG_ACT_INSET_AVAILABLE_WIDTH", "LANG_ACT_INSET_AVAILABLE_HEIGHT", "LANG_ACT_CONFIG_HEIGHT", "LANG_ACT_PHYSICAL_DISPLAY_LOOKUP",
    "LANG_ACT_PHYSICAL_REAL_SIZE_READ", "LANG_ACT_PHYSICAL_WINDOW_CONTEXT", "LANG_ACT_PHYSICAL_MAXIMUM_READ", "LANG_ACT_PHYSICAL_BOUNDS_READ",
    "LANG_ACT_PHYSICAL_DISPLAY_ID", "LANG_ACT_PHYSICAL_REAL_WIDTH", "LANG_ACT_PHYSICAL_REAL_HEIGHT", "LANG_ACT_PHYSICAL_BOUNDS_WIDTH",
    "LANG_ACT_PHYSICAL_BOUNDS_HEIGHT", "LANG_ACT_PHYSICAL_MAX_DENSITY", "LANG_ACT_PHYSICAL_PORTRAIT_SIZE", "LANG_READY_WAIT",
    "LANG_READY_INVENTORY_READ", "LANG_READY_CATEGORY_READ", "LANG_READY_SETTINGS_READ", "LANG_READY_CATS",
    "LANG_READY_NOT_EDITING", "LANG_READY_OWNS_VISIBLE_ROWS", "LANG_READY_NOT_LOADING", "LANG_READY_NO_FILTER_FAILURE",
    "LANG_READY_NO_EXPIRED_ROWS", "LANG_READY_EXPIRY_RESOLVED", "LANG_READY_ITEM_IDS", "LANG_READY_NO_USED_UP",
    "LANG_READY_CONSENT_LOADED", "LANG_READY_CHANNEL_UNAVAILABLE", "LANG_READY_NOT_CHECKING", "LANG_READY_IDLE",
    "LANG_READY_QUANTITY", "LANG_NO_DIALOG", "LANG_TYPED_SNAPSHOT", "LANG_PREFS",
    "LANG_UPDATE_PREFS", "LANG_UPDATE_FILE", "LANG_DATABASE_EXISTS", "LANG_CLOSE_RUN_ON_IDLE",
    "LANG_CLOSE_COUNT",
    "LANG_ACT_CONFIG_HEIGHT_BELOW_CURRENT_INSET_LOWER_DISPLAY_SAME", "LANG_ACT_CONFIG_HEIGHT_BELOW_CURRENT_INSET_LOWER_DISPLAY_BELOW",
    "LANG_ACT_CONFIG_HEIGHT_BELOW_CURRENT_INSET_LOWER_DISPLAY_ABOVE", "LANG_ACT_CONFIG_HEIGHT_BELOW_CURRENT_INSET_LOWER_DISPLAY_UNAVAILABLE",
    "LANG_ACT_CONFIG_HEIGHT_ABOVE_FULL_WINDOW_UPPER_DISPLAY_ABOVE", "LANG_ACT_CONFIG_HEIGHT_ABOVE_FULL_WINDOW_UPPER_DISPLAY_UNAVAILABLE",
))
OWNER_CATEGORIES = frozenset(("SAME","DIFFERENT","CLEARED","NOT_OBSERVED"))
LANG_PRE_OWNER = frozenset(("LANG_ENTER","LANG_RUN_ON_IDLE","LANG_SET","LANG_WAIT_IDLE","LANG_ON_ACTIVITY"))

def valid_diagnostic(stage,phase,owner):
    if stage in SETUP_STAGES:
        return phase in SETUP_CATEGORIES and owner=="NOT_OBSERVED"
    if stage in LANGUAGE_STAGES:
        return (phase in LANGUAGE_CATEGORIES and owner in OWNER_CATEGORIES
                and (phase not in LANG_PRE_OWNER or owner=="NOT_OBSERVED"))
    return False

def summarize(raw):
    result = dict(format="INVALID", stage_count=0, last_stage="NONE",
                  runner="UNKNOWN", restore="UNAVAILABLE", diagnostic_stage="UNAVAILABLE",
                  diagnostic_phase="UNAVAILABLE", diagnostic_owner="UNAVAILABLE", passed=False, known_failure=False)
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
        if line.startswith("INSTRUMENTATION_RESULT"):
            if not line.startswith("INSTRUMENTATION_RESULT: "):
                return result
            key,sep,_=line[len("INSTRUMENTATION_RESULT: "):].partition("=")
            if not sep or not key or any(c.isspace() for c in key) or key in result_keys:
                return result
            result_keys.add(key)
    groups,pending={},[]
    pending_keys=set()
    terminal_seen=False
    # Reserve the complete protocol stems (STATUS_CODE before STATUS).
    # A malformed delimiter or suffix is not ordinary stream continuation.
    # AOSP TextStatusReporter writes one key=value row per Bundle key, then
    # the status code; no status record can follow the terminal code.
    for i,line in enumerate(lines):
        if line.startswith("INSTRUMENTATION_STATUS_CODE"):
            if terminal_seen or not line.startswith(STATUS_PREFIX):
                return result
            code=line[len(STATUS_PREFIX):]
            if re.fullmatch(r"(?:0|-?[1-9][0-9]*)",code) is None:
                return result
            groups[i],pending=pending,[]
            pending_keys.clear()
        elif line.startswith("INSTRUMENTATION_STATUS"):
            if terminal_seen or not line.startswith("INSTRUMENTATION_STATUS: "):
                return result
            key,sep,_=line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            if not sep or not key or any(c.isspace() for c in key) or key in pending_keys:
                return result
            pending_keys.add(key)
            pending.append(line)
        elif line.startswith("INSTRUMENTATION_CODE"):
            if terminal_seen or pending or line!="INSTRUMENTATION_CODE: -1":
                return result
            terminal_seen=True
    if pending or not terminal_seen:
        return result
    stages,progress=[],set()
    early_restore=False
    diagnostic=None
    for i,line in enumerate(lines):
        if line.startswith("INSTRUMENTATION_STATUS: qa_category_manage_"):
            if i+1>=len(lines) or lines[i+1]!=STATUS_PREFIX+"2" or groups.get(i+1)!=[line]:
                return result
            if early_restore:
                return result
            if line.startswith(DIAGNOSTIC_FAILURE_PREFIX):
                pair=line[len(DIAGNOSTIC_FAILURE_PREFIX):].split("|")
                if diagnostic is not None or not stages or len(pair)!=2 or not valid_diagnostic(stages[-1],pair[0],pair[1]):
                    return result
                diagnostic=(stages[-1],pair[0],pair[1])
                progress.add(i+1)
                continue
            if not line.startswith(STAGE_PREFIX):
                return result
            stage=line[len(STAGE_PREFIX):]
            if diagnostic is not None and stage!="RESTORE_PROFILE":
                return result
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
    # Fatal protocol stems are reserved even with malformed delimiters.
    # Recognize summary-like headings narrowly: ordinary multiline stream
    # text such as "OK something" or "Tests running" is not a JUnit summary.
    bad=any(l.startswith(("onError", "INSTRUMENTATION_FAILED", "INSTRUMENTATION_ABORTED",
                          "INSTRUMENTATION_RESULT: shortMsg=",
                          "INSTRUMENTATION_RESULT: longMsg=")) for l in lines)
    stacks=[l for l in lines if l.startswith("INSTRUMENTATION_STATUS: stack=")]
    oks=[(i,l) for i,l in enumerate(lines) if re.match(r"^OK(?:[ \t]*\(|[ \t]*$)",l)]
    failure_lines=[(i,l) for i,l in enumerate(lines) if
        re.match(r"^FAILURES?(?:[ \t]*!|[ \t]*$)",l) or re.match(r"^Tests run(?:[: \t]|$)",l)]
    passed=(stages==list(EXPECTED) and runner=="EXACT_SUCCESS_PAIR" and identity
            and terminal_ok and not bad and not stacks and not failure_lines and not early_restore and diagnostic is None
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
        and records[-1][0]<failure_lines[0][0]<failure_lines[1][0]<terminal[0][0]
        and (diagnostic is None or early_restore))
    result.update(format="VALID_PREFIX", stage_count=len(stages),
                  last_stage=stages[-1] if stages else "NONE", runner=runner,
                  restore=("EARLY_REACHED" if early_restore else "REACHED" if "RESTORE_PROFILE" in stages else "NOT_REACHED"),
                  diagnostic_stage=("NONE" if diagnostic is None else diagnostic[0] if known_failure else "UNCONFIRMED"),
                  diagnostic_phase=("NONE" if diagnostic is None else diagnostic[1] if known_failure else "UNCONFIRMED"),
                  diagnostic_owner=("NONE" if diagnostic is None else diagnostic[2] if known_failure else "UNCONFIRMED"),
                  passed=passed, known_failure=known_failure)
    return result

def verdict(kind, rc, out, err):
    command=kind
    if kind=="SETTLED":
        command=("ZERO" if rc==0 else "NONZERO_1" if rc==1 else
                 "NONZERO_2" if rc==2 else "SIGNAL" if type(rc) is int and rc<0
                 else "OTHER_NONZERO")
    r=summarize(out)
    settled=kind=="SETTLED" and rc==0 and not err
    ok=settled and r["passed"]
    known=settled and r["known_failure"]
    print("QA_CATEGORY_MANAGE_RUNTIME_COMMAND="+command,flush=True)
    print("QA_CATEGORY_MANAGE_RUNTIME_STDERR="+("PRESENT" if err else "EMPTY"),flush=True)
    for key in ("format","stage_count","last_stage","runner","restore"):
        print("QA_CATEGORY_MANAGE_RUNTIME_RESULT_"+key.upper()+"="+str(r[key]),flush=True)
    # A clean known test failure with an exact early-restore receipt may
    # expose only a finite provisional category. Physical baseline restore
    # and owned cleanup occur later in the unchanged host; never mark this
    # candidate as confirmed here.
    diagnostic=(r["diagnostic_stage"],r["diagnostic_phase"],r["diagnostic_owner"])
    candidate=known and r["restore"]=="EARLY_REACHED" and valid_diagnostic(*diagnostic)
    if candidate:
        confirmation="UNCONFIRMED_PENDING_CLEANUP"
    elif (ok or known) and diagnostic==("NONE","NONE","NONE"):
        confirmation="NONE"
    else:
        diagnostic=("UNCONFIRMED","UNCONFIRMED","UNCONFIRMED")
        confirmation="UNCONFIRMED"
    for key,value in zip(("STAGE","PHASE","OWNER"),diagnostic):
        print("QA_CATEGORY_MANAGE_RUNTIME_RESULT_DIAGNOSTIC_"+key+"="+value,flush=True)
    print("QA_CATEGORY_MANAGE_RUNTIME_DIAGNOSTIC_CONFIRMATION="+confirmation,flush=True)
    print("QA_CATEGORY_MANAGE_RUNTIME_INSTRUMENTATION="+("ONE_EXACT_TEST_SUCCESS" if ok else
          "KNOWN_TEST_FAILURE" if known else "HOLD"),flush=True)
    return 0 if ok else 2 if known else 3

if __name__=="__main__":
    raise SystemExit(verdict(*capture(ARGV)))
