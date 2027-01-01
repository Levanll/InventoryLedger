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
CLASS = "cn.levanll.inventory.ActiveStockResponsiveActivityTest"
TEST = "activeStockRowsAndScopedOperation"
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

def capture(argv, seconds=600, out_cap=OUT_CAP, err_cap=ERR_CAP):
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

EXPECTED = ("TEST_ENTRY", "DEVICE_ADMITTED", "FIXTURE_COMMITTED", "ACTIVITY_ATTACHED", "INITIAL_READY", "FIXTURE_MINUS_CONTRACT", "P1_ZH_VIEWPORT", "P1_ZH_ROW_SHORT", "D_NAME_LIST_LOOKUP", "D_NAME_LIST_ANCHOR_SCROLL", "D_NAME_TARGET_LOOKUP", "D_NAME_TARGET_SCROLL", "D_NAME_TARGET_DISPLAY", "D_NAME_VISUAL_BOUNDS", "D_NAME_TEXT_LAYOUT_ACTION", "D_NAME_TEXT_LAYOUT_SINGLE", "D_NAME_TEXT_EXACT", "D_NAME_TEXT_OVERFLOW", "D_NAME_TEXT_HEIGHT", "D_NAME_TEXT_WIDTH_MODE", "D_NAME_TEXT_WIDTH_SOURCE", "D_NAME_TEXT_NATIVE_SIZE", "D_NAME_TEXT_REMEASURE", "D_NAME_TEXT_REMEASURE_OVERFLOW", "D_NAME_TEXT_LINE_RANGES", "D_NAME_TEXT_LINE_BOUNDS", "D_NAME_TEXT_GLYPH_BOUNDS", "D_NAME_TEXT_SIZE", "D_SPEC_LIST_LOOKUP", "D_SPEC_LIST_ANCHOR_SCROLL", "D_SPEC_TARGET_LOOKUP", "D_SPEC_TARGET_SCROLL", "D_SPEC_TARGET_DISPLAY", "D_SPEC_VISUAL_BOUNDS", "D_SPEC_TEXT_LAYOUT_ACTION", "D_SPEC_TEXT_LAYOUT_SINGLE", "D_SPEC_TEXT_EXACT", "D_SPEC_TEXT_OVERFLOW", "D_SPEC_TEXT_HEIGHT", "D_SPEC_TEXT_WIDTH_MODE", "D_SPEC_TEXT_WIDTH_SOURCE", "D_SPEC_TEXT_NATIVE_SIZE", "D_SPEC_TEXT_REMEASURE", "D_SPEC_TEXT_REMEASURE_OVERFLOW", "D_SPEC_TEXT_LINE_RANGES", "D_SPEC_TEXT_LINE_BOUNDS", "D_SPEC_TEXT_GLYPH_BOUNDS", "D_SPEC_TEXT_SIZE", "D_MINUS_ANCHOR_LIST_LOOKUP", "D_MINUS_ANCHOR_LIST_ANCHOR_SCROLL", "D_MINUS_ANCHOR_TARGET_LOOKUP", "D_MINUS_ANCHOR_TARGET_SCROLL", "D_MINUS_ANCHOR_TARGET_DISPLAY", "D_CONTROLS_PEER_BOUNDS", "D_CONTROLS_PEER_NONOVERLAP", "D_CONTROLS_DENSITY", "D_MINUS_LIST_LOOKUP", "D_MINUS_LIST_ANCHOR_SCROLL", "D_MINUS_TARGET_LOOKUP", "D_MINUS_TARGET_SCROLL", "D_MINUS_TARGET_DISPLAY", "D_MINUS_ENABLED", "D_MINUS_CLICK_ACTION", "D_MINUS_BUTTON_ROLE", "D_MINUS_EXACT_DESCRIPTION", "D_MINUS_VISUAL_WITNESSES", "D_MINUS_VISUAL_FIT", "D_MINUS_MINIMUM_48DP", "D_MINUS_TOUCH_FIT", "D_MINUS_LABEL_MEASURE", "D_COUNT_LIST_LOOKUP", "D_COUNT_LIST_ANCHOR_SCROLL", "D_COUNT_TARGET_LOOKUP", "D_COUNT_TARGET_SCROLL", "D_COUNT_TARGET_DISPLAY", "D_COUNT_ENABLED", "D_COUNT_CLICK_ACTION", "D_COUNT_BUTTON_ROLE", "D_COUNT_EXACT_DESCRIPTION", "D_COUNT_VISUAL_WITNESSES", "D_COUNT_VISUAL_FIT", "D_COUNT_MINIMUM_48DP", "D_COUNT_TOUCH_FIT", "D_PLUS_LIST_LOOKUP", "D_PLUS_LIST_ANCHOR_SCROLL", "D_PLUS_TARGET_LOOKUP", "D_PLUS_TARGET_SCROLL", "D_PLUS_TARGET_DISPLAY", "D_PLUS_ENABLED", "D_PLUS_CLICK_ACTION", "D_PLUS_BUTTON_ROLE", "D_PLUS_EXACT_DESCRIPTION", "D_PLUS_VISUAL_WITNESSES", "D_PLUS_VISUAL_FIT", "D_PLUS_MINIMUM_48DP", "D_PLUS_TOUCH_FIT", "D_PLUS_LABEL_MEASURE", "D_AMOUNT_LIST_LOOKUP", "D_AMOUNT_LIST_ANCHOR_SCROLL", "D_AMOUNT_TARGET_LOOKUP", "D_AMOUNT_TARGET_SCROLL", "D_AMOUNT_TARGET_DISPLAY", "D_AMOUNT_VISUAL_BOUNDS", "D_AMOUNT_TEXT_MEASURE", "D_COUNT_LABEL_LIST_LOOKUP", "D_COUNT_LABEL_LIST_ANCHOR_SCROLL", "D_COUNT_LABEL_TARGET_LOOKUP", "D_COUNT_LABEL_TARGET_SCROLL", "D_COUNT_LABEL_TARGET_DISPLAY", "D_COUNT_LABEL_VISUAL_BOUNDS", "D_COUNT_LABEL_TEXT_MEASURE", "D_IDENTITY_LIST_LOOKUP", "D_IDENTITY_LIST_ANCHOR_SCROLL", "D_IDENTITY_TARGET_LOOKUP", "D_IDENTITY_TARGET_SCROLL", "D_IDENTITY_TARGET_DISPLAY", "D_CONTROLS_IDENTITY_PEER_BOUNDS", "D_CONTROLS_IDENTITY_NONOVERLAP", "D_CONTROLS_NORMAL_IDENTITY_LEFT", "D_CONTROLS_NORMAL_CONTROL_ORDER", "P1_ZH_ROW_LONGA", "D_LONGA_NAME_LIST_ANCHOR_SCROLL", "D_LONGA_NAME_TARGET_LOOKUP", "D_LONGA_NAME_TARGET_SCROLL", "D_LONGA_NAME_TARGET_DISPLAY", "D_LONGA_NAME_VISUAL_BOUNDS", "D_LONGA_NAME_TEXT_LAYOUT_ACTION", "D_LONGA_NAME_TEXT_LAYOUT_SINGLE", "D_LONGA_NAME_TEXT_EXACT", "D_LONGA_NAME_TEXT_OVERFLOW", "D_LONGA_NAME_TEXT_HEIGHT", "D_LONGA_NAME_TEXT_WIDTH_MODE", "D_LONGA_NAME_TEXT_WIDTH_SOURCE", "D_LONGA_NAME_TEXT_NATIVE_SIZE", "D_LONGA_NAME_TEXT_REMEASURE", "D_LONGA_NAME_TEXT_REMEASURE_OVERFLOW", "D_LONGA_NAME_TEXT_LINE_RANGES", "D_LONGA_NAME_TEXT_LINE_BOUNDS", "D_LONGA_NAME_TEXT_GLYPH_BOUNDS", "D_LONGA_NAME_TEXT_SIZE", "D_LONGA_SPEC_LIST_ANCHOR_SCROLL", "D_LONGA_SPEC_TARGET_LOOKUP", "D_LONGA_SPEC_TARGET_SCROLL", "D_LONGA_SPEC_TARGET_DISPLAY", "D_LONGA_SPEC_VISUAL_BOUNDS", "D_LONGA_SPEC_TEXT_LAYOUT_ACTION", "D_LONGA_SPEC_TEXT_LAYOUT_SINGLE", "D_LONGA_SPEC_TEXT_EXACT", "D_LONGA_SPEC_TEXT_OVERFLOW", "D_LONGA_SPEC_TEXT_HEIGHT", "D_LONGA_SPEC_TEXT_WIDTH_MODE", "D_LONGA_SPEC_TEXT_WIDTH_SOURCE", "D_LONGA_SPEC_TEXT_NATIVE_SIZE", "D_LONGA_SPEC_TEXT_REMEASURE", "D_LONGA_SPEC_TEXT_REMEASURE_OVERFLOW", "D_LONGA_SPEC_TEXT_LINE_RANGES", "D_LONGA_SPEC_TEXT_LINE_BOUNDS", "D_LONGA_SPEC_TEXT_GLYPH_BOUNDS", "D_LONGA_SPEC_TEXT_SIZE", "D_LONGA_CATEGORY_LIST_ANCHOR_SCROLL", "D_LONGA_CATEGORY_TARGET_LOOKUP", "D_LONGA_CATEGORY_TARGET_SCROLL", "D_LONGA_CATEGORY_TARGET_DISPLAY", "D_LONGA_CATEGORY_VISUAL_BOUNDS", "D_LONGA_CATEGORY_TEXT_LAYOUT_ACTION", "D_LONGA_CATEGORY_TEXT_LAYOUT_SINGLE", "D_LONGA_CATEGORY_TEXT_EXACT", "D_LONGA_CATEGORY_TEXT_OVERFLOW", "D_LONGA_CATEGORY_TEXT_HEIGHT", "D_LONGA_CATEGORY_TEXT_WIDTH_MODE", "D_LONGA_CATEGORY_TEXT_WIDTH_SOURCE", "D_LONGA_CATEGORY_TEXT_NATIVE_SIZE", "D_LONGA_CATEGORY_TEXT_REMEASURE", "D_LONGA_CATEGORY_TEXT_REMEASURE_OVERFLOW", "D_LONGA_CATEGORY_TEXT_LINE_RANGES", "D_LONGA_CATEGORY_TEXT_LINE_BOUNDS", "D_LONGA_CATEGORY_TEXT_GLYPH_BOUNDS", "D_LONGA_CATEGORY_TEXT_SIZE", "D_LONGA_EXPIRY_LIST_ANCHOR_SCROLL", "D_LONGA_EXPIRY_TARGET_LOOKUP", "D_LONGA_EXPIRY_TARGET_SCROLL", "D_LONGA_EXPIRY_TARGET_DISPLAY", "D_LONGA_EXPIRY_VISUAL_BOUNDS", "D_LONGA_EXPIRY_TEXT_LAYOUT_ACTION", "D_LONGA_EXPIRY_TEXT_LAYOUT_SINGLE", "D_LONGA_EXPIRY_TEXT_EXACT", "D_LONGA_EXPIRY_TEXT_OVERFLOW", "D_LONGA_EXPIRY_TEXT_HEIGHT", "D_LONGA_EXPIRY_TEXT_WIDTH_MODE", "D_LONGA_EXPIRY_TEXT_WIDTH_SOURCE", "D_LONGA_EXPIRY_TEXT_NATIVE_SIZE", "D_LONGA_EXPIRY_TEXT_REMEASURE", "D_LONGA_EXPIRY_TEXT_REMEASURE_OVERFLOW", "D_LONGA_EXPIRY_TEXT_LINE_RANGES", "D_LONGA_EXPIRY_TEXT_LINE_BOUNDS", "D_LONGA_EXPIRY_TEXT_GLYPH_BOUNDS", "D_LONGA_EXPIRY_TEXT_SIZE", "D_LONGA_LOW_LIST_ANCHOR_SCROLL", "D_LONGA_LOW_TARGET_LOOKUP", "D_LONGA_LOW_TARGET_SCROLL", "D_LONGA_LOW_TARGET_DISPLAY", "D_LONGA_LOW_VISUAL_BOUNDS", "D_LONGA_LOW_TEXT_LAYOUT_ACTION", "D_LONGA_LOW_TEXT_LAYOUT_SINGLE", "D_LONGA_LOW_TEXT_EXACT", "D_LONGA_LOW_TEXT_OVERFLOW", "D_LONGA_LOW_TEXT_HEIGHT", "D_LONGA_LOW_TEXT_WIDTH_MODE", "D_LONGA_LOW_TEXT_WIDTH_SOURCE", "D_LONGA_LOW_TEXT_NATIVE_SIZE", "D_LONGA_LOW_TEXT_REMEASURE", "D_LONGA_LOW_TEXT_REMEASURE_OVERFLOW", "D_LONGA_LOW_TEXT_LINE_RANGES", "D_LONGA_LOW_TEXT_LINE_BOUNDS", "D_LONGA_LOW_TEXT_GLYPH_BOUNDS", "D_LONGA_LOW_TEXT_SIZE", "D_LONGA_MINUS_ANCHOR_LIST_ANCHOR_SCROLL", "D_LONGA_MINUS_ANCHOR_TARGET_LOOKUP", "D_LONGA_MINUS_ANCHOR_TARGET_SCROLL", "D_LONGA_MINUS_ANCHOR_TARGET_DISPLAY", "D_LONGA_CONTROLS_PEER_BOUNDS", "D_LONGA_CONTROLS_PEER_NONOVERLAP", "D_LONGA_CONTROLS_DENSITY", "D_LONGA_MINUS_LIST_ANCHOR_SCROLL", "D_LONGA_MINUS_TARGET_LOOKUP", "D_LONGA_MINUS_TARGET_SCROLL", "D_LONGA_MINUS_TARGET_DISPLAY", "D_LONGA_MINUS_DISABLED", "D_LONGA_MINUS_CLICK_ACTION", "D_LONGA_MINUS_BUTTON_ROLE", "D_LONGA_MINUS_EXACT_DESCRIPTION", "D_LONGA_MINUS_VISUAL_WITNESSES", "D_LONGA_MINUS_VISUAL_FIT", "D_LONGA_MINUS_MINIMUM_48DP", "D_LONGA_MINUS_TOUCH_FIT", "D_LONGA_MINUS_LABEL_MEASURE", "D_LONGA_COUNT_LIST_ANCHOR_SCROLL", "D_LONGA_COUNT_TARGET_LOOKUP", "D_LONGA_COUNT_TARGET_SCROLL", "D_LONGA_COUNT_TARGET_DISPLAY", "D_LONGA_COUNT_ENABLED", "D_LONGA_COUNT_CLICK_ACTION", "D_LONGA_COUNT_BUTTON_ROLE", "D_LONGA_COUNT_EXACT_DESCRIPTION", "D_LONGA_COUNT_VISUAL_WITNESSES", "D_LONGA_COUNT_VISUAL_FIT", "D_LONGA_COUNT_MINIMUM_48DP", "D_LONGA_COUNT_TOUCH_FIT", "D_LONGA_PLUS_LIST_ANCHOR_SCROLL", "D_LONGA_PLUS_TARGET_LOOKUP", "D_LONGA_PLUS_TARGET_SCROLL", "D_LONGA_PLUS_TARGET_DISPLAY", "D_LONGA_PLUS_ENABLED", "D_LONGA_PLUS_CLICK_ACTION", "D_LONGA_PLUS_BUTTON_ROLE", "D_LONGA_PLUS_EXACT_DESCRIPTION", "D_LONGA_PLUS_VISUAL_WITNESSES", "D_LONGA_PLUS_VISUAL_FIT", "D_LONGA_PLUS_MINIMUM_48DP", "D_LONGA_PLUS_TOUCH_FIT", "D_LONGA_PLUS_LABEL_MEASURE", "D_LONGA_AMOUNT_LIST_ANCHOR_SCROLL", "D_LONGA_AMOUNT_TARGET_LOOKUP", "D_LONGA_AMOUNT_TARGET_SCROLL", "D_LONGA_AMOUNT_TARGET_DISPLAY", "D_LONGA_AMOUNT_VISUAL_BOUNDS", "D_LONGA_AMOUNT_TEXT_MEASURE", "D_LONGA_COUNT_LABEL_LIST_ANCHOR_SCROLL", "D_LONGA_COUNT_LABEL_TARGET_LOOKUP", "D_LONGA_COUNT_LABEL_TARGET_SCROLL", "D_LONGA_COUNT_LABEL_TARGET_DISPLAY", "D_LONGA_COUNT_LABEL_VISUAL_BOUNDS", "D_LONGA_COUNT_LABEL_TEXT_MEASURE", "D_LONGA_IDENTITY_LIST_ANCHOR_SCROLL", "D_LONGA_IDENTITY_TARGET_LOOKUP", "D_LONGA_IDENTITY_TARGET_SCROLL", "D_LONGA_IDENTITY_TARGET_DISPLAY", "D_LONGA_CONTROLS_IDENTITY_PEER_BOUNDS", "D_LONGA_CONTROLS_IDENTITY_NONOVERLAP", "P1_ZH_ROW_LONGB", "P1_ZH_ROW_PARTIAL", "P1_ZH_DONE", "P1_EN_VIEWPORT", "P1_EN_ROW_SHORT", "P1_EN_ROW_LONGA", "P1_EN_ROW_LONGB", "P1_EN_ROW_PARTIAL", "P1_EN_DONE", "P2_ZH_VIEWPORT", "P2_ZH_ROW_SHORT", "P2_ZH_ROW_LONGA", "P2_ZH_ROW_LONGB", "P2_ZH_ROW_PARTIAL", "P2_ZH_DONE", "P2_EN_VIEWPORT", "P2_EN_ROW_SHORT", "P2_EN_ROW_LONGA", "P2_EN_ROW_LONGB", "P2_EN_ROW_PARTIAL", "P2_EN_DONE", "P3_ZH_VIEWPORT", "P3_ZH_ROW_SHORT", "P3_ZH_ROW_LONGA", "P3_ZH_ROW_LONGB", "P3_ZH_ROW_PARTIAL", "P3_ZH_DONE", "P3_EN_VIEWPORT", "P3_EN_ROW_SHORT", "P3_EN_ROW_LONGA", "P3_EN_ROW_LONGB", "P3_EN_ROW_PARTIAL", "P3_EN_DONE", "P4_ZH_VIEWPORT", "P4_ZH_COMPACT_CHROME", "P4_ZH_COMPACT_CHROME_REGIONS", "P4_ZH_COMPACT_CHROME_LANGUAGE", "P4_ZH_COMPACT_CHROME_SEARCH", "P4_ZH_COMPACT_CHROME_PICKER", "P4_ZH_COMPACT_CHROME_HINT", "P4_ZH_COMPACT_CHROME_RECENT_REGION", "P4_ZH_COMPACT_CHROME_RECENT_IDS", "P4_ZH_COMPACT_CHROME_RECENT_1", "P4_ZH_COMPACT_CHROME_RECENT_2", "P4_ZH_COMPACT_CHROME_RECENT_3", "P4_ZH_COMPACT_CHROME_RESTOCK", "P4_ZH_COMPACT_CHROME_EXPIRY", "P4_ZH_COMPACT_CHROME_ADD", "P4_ZH_ROW_SHORT", "D_P4_SHORT_NAME_LIST_ANCHOR_SCROLL", "D_P4_SHORT_NAME_TARGET_LOOKUP", "D_P4_SHORT_NAME_TARGET_SCROLL", "D_P4_SHORT_NAME_TARGET_DISPLAY", "D_P4_SHORT_NAME_VISUAL_BOUNDS", "D_P4_SHORT_NAME_TEXT_LAYOUT_ACTION", "D_P4_SHORT_NAME_TEXT_LAYOUT_SINGLE", "D_P4_SHORT_NAME_TEXT_EXACT", "D_P4_SHORT_NAME_TEXT_OVERFLOW", "D_P4_SHORT_NAME_TEXT_HEIGHT", "D_P4_SHORT_NAME_TEXT_WIDTH_MODE", "D_P4_SHORT_NAME_TEXT_WIDTH_SOURCE", "D_P4_SHORT_NAME_TEXT_NATIVE_SIZE", "D_P4_SHORT_NAME_TEXT_REMEASURE", "D_P4_SHORT_NAME_TEXT_REMEASURE_OVERFLOW", "D_P4_SHORT_NAME_TEXT_LINE_RANGES", "D_P4_SHORT_NAME_TEXT_LINE_BOUNDS", "D_P4_SHORT_NAME_TEXT_GLYPH_BOUNDS", "D_P4_SHORT_NAME_TEXT_SIZE", "D_P4_SHORT_SPEC_LIST_ANCHOR_SCROLL", "D_P4_SHORT_SPEC_TARGET_LOOKUP", "D_P4_SHORT_SPEC_TARGET_SCROLL", "D_P4_SHORT_SPEC_TARGET_DISPLAY", "D_P4_SHORT_SPEC_VISUAL_BOUNDS", "D_P4_SHORT_SPEC_TEXT_LAYOUT_ACTION", "D_P4_SHORT_SPEC_TEXT_LAYOUT_SINGLE", "D_P4_SHORT_SPEC_TEXT_EXACT", "D_P4_SHORT_SPEC_TEXT_OVERFLOW", "D_P4_SHORT_SPEC_TEXT_HEIGHT", "D_P4_SHORT_SPEC_TEXT_WIDTH_MODE", "D_P4_SHORT_SPEC_TEXT_WIDTH_SOURCE", "D_P4_SHORT_SPEC_TEXT_NATIVE_SIZE", "D_P4_SHORT_SPEC_TEXT_REMEASURE", "D_P4_SHORT_SPEC_TEXT_REMEASURE_OVERFLOW", "D_P4_SHORT_SPEC_TEXT_LINE_RANGES", "D_P4_SHORT_SPEC_TEXT_LINE_BOUNDS", "D_P4_SHORT_SPEC_TEXT_GLYPH_BOUNDS", "D_P4_SHORT_SPEC_TEXT_SIZE", "D_P4_SHORT_MINUS_ANCHOR_LIST_ANCHOR_SCROLL", "D_P4_SHORT_MINUS_ANCHOR_TARGET_LOOKUP", "D_P4_SHORT_MINUS_ANCHOR_TARGET_SCROLL", "D_P4_SHORT_MINUS_ANCHOR_TARGET_DISPLAY", "D_P4_SHORT_CONTROLS_PEER_BOUNDS", "D_P4_SHORT_CONTROLS_PEER_NONOVERLAP", "D_P4_SHORT_CONTROLS_DENSITY", "D_P4_SHORT_MINUS_LIST_ANCHOR_SCROLL", "D_P4_SHORT_MINUS_TARGET_LOOKUP", "D_P4_SHORT_MINUS_TARGET_SCROLL", "D_P4_SHORT_MINUS_TARGET_DISPLAY", "D_P4_SHORT_MINUS_ENABLED", "D_P4_SHORT_MINUS_CLICK_ACTION", "D_P4_SHORT_MINUS_BUTTON_ROLE", "D_P4_SHORT_MINUS_EXACT_DESCRIPTION", "D_P4_SHORT_MINUS_VISUAL_WITNESSES", "D_P4_SHORT_MINUS_VISUAL_FIT", "D_P4_SHORT_MINUS_VISUAL_UNCLIPPED", "D_P4_SHORT_MINUS_VISUAL_LIST_FIT", "D_P4_SHORT_MINUS_VISUAL_VIEWPORT_FIT", "D_P4_SHORT_MINUS_MINIMUM_48DP", "D_P4_SHORT_MINUS_TOUCH_FIT", "D_P4_SHORT_MINUS_LABEL_MEASURE", "D_P4_SHORT_COUNT_LIST_ANCHOR_SCROLL", "D_P4_SHORT_COUNT_TARGET_LOOKUP", "D_P4_SHORT_COUNT_TARGET_SCROLL", "D_P4_SHORT_COUNT_TARGET_DISPLAY", "D_P4_SHORT_COUNT_ENABLED", "D_P4_SHORT_COUNT_CLICK_ACTION", "D_P4_SHORT_COUNT_BUTTON_ROLE", "D_P4_SHORT_COUNT_EXACT_DESCRIPTION", "D_P4_SHORT_COUNT_VISUAL_WITNESSES", "D_P4_SHORT_COUNT_VISUAL_FIT", "D_P4_SHORT_COUNT_MINIMUM_48DP", "D_P4_SHORT_COUNT_TOUCH_FIT", "D_P4_SHORT_PLUS_LIST_ANCHOR_SCROLL", "D_P4_SHORT_PLUS_TARGET_LOOKUP", "D_P4_SHORT_PLUS_TARGET_SCROLL", "D_P4_SHORT_PLUS_TARGET_DISPLAY", "D_P4_SHORT_PLUS_ENABLED", "D_P4_SHORT_PLUS_CLICK_ACTION", "D_P4_SHORT_PLUS_BUTTON_ROLE", "D_P4_SHORT_PLUS_EXACT_DESCRIPTION", "D_P4_SHORT_PLUS_VISUAL_WITNESSES", "D_P4_SHORT_PLUS_VISUAL_FIT", "D_P4_SHORT_PLUS_MINIMUM_48DP", "D_P4_SHORT_PLUS_TOUCH_FIT", "D_P4_SHORT_PLUS_LABEL_MEASURE", "D_P4_SHORT_AMOUNT_LIST_ANCHOR_SCROLL", "D_P4_SHORT_AMOUNT_TARGET_LOOKUP", "D_P4_SHORT_AMOUNT_TARGET_SCROLL", "D_P4_SHORT_AMOUNT_TARGET_DISPLAY", "D_P4_SHORT_AMOUNT_VISUAL_BOUNDS", "D_P4_SHORT_AMOUNT_TEXT_MEASURE", "D_P4_SHORT_COUNT_LABEL_LIST_ANCHOR_SCROLL", "D_P4_SHORT_COUNT_LABEL_TARGET_LOOKUP", "D_P4_SHORT_COUNT_LABEL_TARGET_SCROLL", "D_P4_SHORT_COUNT_LABEL_TARGET_DISPLAY", "D_P4_SHORT_COUNT_LABEL_VISUAL_BOUNDS", "D_P4_SHORT_COUNT_LABEL_TEXT_MEASURE", "D_P4_SHORT_IDENTITY_LIST_ANCHOR_SCROLL", "D_P4_SHORT_IDENTITY_TARGET_LOOKUP", "D_P4_SHORT_IDENTITY_TARGET_SCROLL", "D_P4_SHORT_IDENTITY_TARGET_DISPLAY", "D_P4_SHORT_CONTROLS_IDENTITY_PEER_BOUNDS", "D_P4_SHORT_CONTROLS_IDENTITY_NONOVERLAP", "P4_ZH_ROW_LONGA", "P4_ZH_ROW_LONGB", "P4_ZH_ROW_PARTIAL", "P4_ZH_DONE", "P4_EN_VIEWPORT", "P4_EN_COMPACT_CHROME", "P4_EN_COMPACT_CHROME_REGIONS", "P4_EN_COMPACT_CHROME_LANGUAGE", "P4_EN_COMPACT_CHROME_SEARCH", "P4_EN_COMPACT_CHROME_PICKER", "P4_EN_COMPACT_CHROME_HINT", "P4_EN_COMPACT_CHROME_RECENT_REGION", "P4_EN_COMPACT_CHROME_RECENT_IDS", "P4_EN_COMPACT_CHROME_RECENT_1", "P4_EN_COMPACT_CHROME_RECENT_2", "P4_EN_COMPACT_CHROME_RECENT_3", "P4_EN_COMPACT_CHROME_RESTOCK", "P4_EN_COMPACT_CHROME_EXPIRY", "P4_EN_COMPACT_CHROME_ADD", "P4_EN_ROW_SHORT", "P4_EN_ROW_LONGA", "P4_EN_ROW_LONGB", "P4_EN_ROW_PARTIAL", "P4_EN_DONE", "P5_ZH_VIEWPORT", "P5_ZH_COMPACT_CHROME", "P5_ZH_COMPACT_CHROME_REGIONS", "P5_ZH_COMPACT_CHROME_LANGUAGE", "P5_ZH_COMPACT_CHROME_SEARCH", "P5_ZH_COMPACT_CHROME_SEARCH_LOOKUP", "P5_ZH_COMPACT_CHROME_SEARCH_SCROLL", "P5_ZH_COMPACT_CHROME_SEARCH_DISPLAY", "P5_ZH_COMPACT_CHROME_SEARCH_VISUAL", "P5_ZH_COMPACT_CHROME_SEARCH_UNCLIPPED", "P5_ZH_COMPACT_CHROME_SEARCH_AXIS_MODE", "P5_ZH_COMPACT_CHROME_SEARCH_CAP_MODE", "P5_ZH_COMPACT_CHROME_SEARCH_HEADER_FIT", "P5_ZH_COMPACT_CHROME_SEARCH_MIN_WIDTH", "P5_ZH_COMPACT_CHROME_SEARCH_MIN_HEIGHT", "P5_ZH_COMPACT_CHROME_PICKER", "P5_ZH_COMPACT_CHROME_HINT", "P5_ZH_COMPACT_CHROME_RECENT_REGION", "P5_ZH_COMPACT_CHROME_RECENT_IDS", "P5_ZH_COMPACT_CHROME_RECENT_1", "P5_ZH_COMPACT_CHROME_RECENT_2", "P5_ZH_COMPACT_CHROME_RECENT_3", "P5_ZH_COMPACT_CHROME_RESTOCK", "P5_ZH_COMPACT_CHROME_EXPIRY", "P5_ZH_COMPACT_CHROME_ADD", "P5_ZH_ROW_SHORT", "P5_ZH_ROW_LONGA", "P5_ZH_ROW_LONGB", "P5_ZH_ROW_PARTIAL", "P5_ZH_DONE", "P5_EN_VIEWPORT", "P5_EN_COMPACT_CHROME", "P5_EN_COMPACT_CHROME_REGIONS", "P5_EN_COMPACT_CHROME_LANGUAGE", "P5_EN_COMPACT_CHROME_SEARCH", "P5_EN_COMPACT_CHROME_PICKER", "P5_EN_COMPACT_CHROME_HINT", "P5_EN_COMPACT_CHROME_RECENT_REGION", "P5_EN_COMPACT_CHROME_RECENT_IDS", "P5_EN_COMPACT_CHROME_RECENT_1", "P5_EN_COMPACT_CHROME_RECENT_2", "P5_EN_COMPACT_CHROME_RECENT_3", "P5_EN_COMPACT_CHROME_RESTOCK", "P5_EN_COMPACT_CHROME_EXPIRY", "P5_EN_COMPACT_CHROME_ADD", "P5_EN_ROW_SHORT", "P5_EN_ROW_LONGA", "P5_EN_ROW_LONGB", "P5_EN_ROW_PARTIAL", "P5_EN_DONE", "FOCUS_PROBE_ENTER", "FOCUS_PROBE_ORDINARY", "FOCUS_PROBE_CLICK", "FOCUS_PROBE_FILTER", "FOCUS_PROBE_SELECTION", "FOCUS_PROBE_COMPACT", "FOCUS_PROBE_RETURN", "FOCUS_PROBE_CLEAR", "FOCUS_PROBE_EXIT", "PRESERVATION", "ACTION_PLUS", "ACTION_DELTA", "COUNT_PREVIEW", "COUNT_CANCEL", "FINAL_TYPED", "TEST_COMPLETE")
WIDTH_KEYS = {
    "D_NAME_TEXT_WIDTH_MODE": "name_width",
    "D_SPEC_TEXT_WIDTH_MODE": "spec_width",
    "D_LONGA_NAME_TEXT_WIDTH_MODE": "longa_name_width",
    "D_LONGA_SPEC_TEXT_WIDTH_MODE": "longa_spec_width",
    "D_LONGA_CATEGORY_TEXT_WIDTH_MODE": "longa_category_width",
    "D_LONGA_EXPIRY_TEXT_WIDTH_MODE": "longa_expiry_width",
    "D_LONGA_LOW_TEXT_WIDTH_MODE": "longa_low_width",
    "D_P4_SHORT_NAME_TEXT_WIDTH_MODE": "p4_short_name_width",
    "D_P4_SHORT_SPEC_TEXT_WIDTH_MODE": "p4_short_spec_width"
}
WIDTH_SLOTS = {slot: (slot.removesuffix("_MODE")+"_DIRECT", slot.removesuffix("_MODE")+"_RECONSTRUCTED")
               for slot in WIDTH_KEYS}
GEOMETRY_SLOTS = {
    "P5_ZH_COMPACT_CHROME_SEARCH_AXIS_MODE": ("search_axis", ("NONE","X","Y","BOTH","INVALID")),
    "P5_ZH_COMPACT_CHROME_SEARCH_CAP_MODE": ("search_cap", ("NOT_PROVEN_SHORT","WIDTH_SHORT","HEIGHT_SHORT","BOTH_SHORT","INVALID")),
}
GEOMETRY_KEYS = tuple(key for key,_ in GEOMETRY_SLOTS.values())
STATUS_PREFIX = "INSTRUMENTATION_STATUS_CODE: "
STAGE_PREFIX = "INSTRUMENTATION_STATUS: qa_active_stock_stage="
CLASS_PREFIX = "INSTRUMENTATION_STATUS: class="
TEST_PREFIX = "INSTRUMENTATION_STATUS: test="

def summarize(raw):
    result = dict(format="INVALID", stage_count=0, last_stage="NONE",
                  runner="UNKNOWN", passed=False, known_failure=False,
                  **{key:"NOT_REACHED" for key in (*WIDTH_KEYS.values(),*GEOMETRY_KEYS)})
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
    width_modes={key:"NOT_REACHED" for key in WIDTH_KEYS.values()}
    geometry_modes={key:"NOT_REACHED" for key in GEOMETRY_KEYS}
    last_actual="NONE"
    for i,line in enumerate(lines):
        if line.startswith("INSTRUMENTATION_STATUS: qa_active_stock_"):
            if not line.startswith(STAGE_PREFIX):
                return result
            if i+1>=len(lines) or lines[i+1]!=STATUS_PREFIX+"2" or groups.get(i+1)!=[line]:
                return result
            stage=line[len(STAGE_PREFIX):]
            if len(stages)>=len(EXPECTED):
                return result
            slot=EXPECTED[len(stages)]
            if slot in WIDTH_SLOTS:
                allowed=WIDTH_SLOTS[slot]
                if stage not in allowed:
                    return result
                mode="DIRECT" if stage==allowed[0] else "RECONSTRUCTED"
                width_modes[WIDTH_KEYS[slot]]=mode
            elif slot in GEOMETRY_SLOTS:
                key,allowed=GEOMETRY_SLOTS[slot]
                prefix=slot.removesuffix("_MODE")+"_"
                if not stage.startswith(prefix) or stage[len(prefix):] not in allowed:
                    return result
                geometry_modes[key]=stage[len(prefix):]
                if key=="search_cap" and ((geometry_modes["search_axis"]=="INVALID")!=(geometry_modes["search_cap"]=="INVALID")):
                    return result
            elif stage!=slot:
                return result
            # A nonzero clipped-axis witness makes the immediately following
            # strict same(visual,full) assertion false. Never admit later progress.
            if slot=="P5_ZH_COMPACT_CHROME_SEARCH_HEADER_FIT" and geometry_modes["search_axis"] in ("X","Y","BOTH"):
                return result
            last_actual=stage
            stages.append(slot)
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
            and geometry_modes["search_axis"]=="NONE" and geometry_modes["search_cap"]!="INVALID"
            and terminal_ok and not bad and not stacks and not failure_lines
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
                  last_stage=last_actual, runner=runner,
                  passed=passed, known_failure=known_failure, **width_modes, **geometry_modes)
    return result

def verdict(kind, rc, out, err):
    command=kind
    if kind=="SETTLED":
        command=("ZERO" if rc==0 else "NONZERO_1" if rc==1 else
                 "NONZERO_2" if rc==2 else "SIGNAL" if type(rc) is int and rc<0
                 else "OTHER_NONZERO")
    r=summarize(out)
    print("QA_ACTIVE_STOCK_VISUAL_COMMAND="+command,flush=True)
    print("QA_ACTIVE_STOCK_VISUAL_STDERR="+("PRESENT" if err else "EMPTY"),flush=True)
    for key in ("format","stage_count","last_stage","runner",*WIDTH_KEYS.values(),*GEOMETRY_KEYS):
        print("QA_ACTIVE_STOCK_VISUAL_RESULT_"+key.upper()+"="+str(r[key]),flush=True)
    settled=kind=="SETTLED" and rc==0 and not err
    ok=settled and r["passed"]
    known=settled and r["known_failure"]
    print("QA_ACTIVE_STOCK_VISUAL_INSTRUMENTATION="+("ONE_EXACT_TEST_SUCCESS" if ok else
          "KNOWN_TEST_FAILURE" if known else "HOLD"),flush=True)
    return 0 if ok else 2 if known else 3

if __name__=="__main__":
    raise SystemExit(verdict(*capture(ARGV)))
