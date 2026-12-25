"""Bounded compile-only class ownership gate; own local debug APK pair and fixed Compose families.

No APK execution, raw dependency/class output, external file or device access.
Classic DEX header/count witness is NOT a full DEX validator.
"""
import os
from pathlib import Path
import re
import selectors
import signal
import struct
import subprocess
import sys
import time
import zipfile
import zlib

FAMILIES = ("foundation", "foundation-layout", "ui", "ui-text", "material3")
CONFIGS = ("debugRuntimeClasspath", "debugAndroidTestRuntimeClasspath")
GRAPH_STATES = {"ANDROID_PINNED", "BASE_ONLY_PINNED", "ABSENT_KNOWN_OWNERS",
                "VERSION_MISMATCH", "UNEXPECTED_BRIDGE"}
R1_STATES = {"R1_PASS", "R1_REFUSE"}
RENDERERS = {
    "BASIC_TEXT": "androidx.compose.foundation.text.BasicTextKt",
    "SIMPLE_TEXT_NODE": "androidx.compose.foundation.text.modifiers.TextStringSimpleNode",
    "BOX_CONSTRAINTS": "androidx.compose.foundation.layout.BoxWithConstraintsKt",
    "ROW": "androidx.compose.foundation.layout.RowKt",
    "COLUMN": "androidx.compose.foundation.layout.ColumnKt",
    "LAZY_COLUMN": "androidx.compose.foundation.lazy.LazyDslKt",
    "CLICKABLE": "androidx.compose.foundation.ClickableKt",
    "SEMANTICS": "androidx.compose.ui.semantics.SemanticsProperties",
    "SEMANTICS_NODE": "androidx.compose.ui.semantics.SemanticsNode",
    "LAYOUT_INFO": "androidx.compose.ui.layout.LayoutInfo",
    "LAYOUT_RESULT": "androidx.compose.ui.text.TextLayoutResult",
    "MATERIAL_TEXT": "androidx.compose.material3.TextKt",
    "MATERIAL_BUTTON": "androidx.compose.material3.ButtonKt",
    "MATERIAL_ALERT": "androidx.compose.material3.AndroidAlertDialog_androidKt",
    "MAIN_SCREEN": "cn.levanll.inventory.ui.MainScreenKt",
    "INVENTORY_SCREEN": "cn.levanll.inventory.ui.InventoryScreenKt",
    "ACTIVE_POLICY": "cn.levanll.inventory.ui.ActiveStockResponsiveLayoutKt",
    "MAIN_VM": "cn.levanll.inventory.ui.MainViewModel",
    "COUNT_DIALOG": "cn.levanll.inventory.ui.PhysicalCountDialogKt",
    "JOURNAL_DIALOG": "cn.levanll.inventory.ui.ItemJournalDialogKt",
    "INBOUND_SCREEN": "cn.levanll.inventory.ui.InboundScreenKt",
    "I18N": "cn.levanll.inventory.i18n.I18n",
}
APP_CLASS = "cn.levanll.inventory.MainActivity"
TEST_CLASSES = {
    "ACTIVE_UI": "cn.levanll.inventory.ActiveStockResponsiveActivityTest",
    "ACTIVE_PROFILE": "cn.levanll.inventory.ActiveStockProfileProbeTest",
}
DEX_MAX = 64 * 1024 * 1024
DEX_TOTAL = 256 * 1024 * 1024
APK_MAX = 256 * 1024 * 1024
CLASS_OUTPUT_MAX = 32 * 1024 * 1024
CLASS_OUTPUT_TOTAL = 128 * 1024 * 1024
DEX_NAMES = re.compile(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex")
ROW = re.compile(r"([PCMF])[ \t]+([dxkr])[ \t]+([0-9]{1,12})[ \t]+"
                 r"([0-9]{1,12})[ \t]+([0-9]{1,12})[ \t]+([^ \t\r\n].*)")
GRAPH_LINE = re.compile(r"QA_COMPOSE_GRAPH=([^:]+):([^:]+):([^:]+):([^:]+)")
# AOSP DEX SimpleName permits ASCII letters, digits, dollar, hyphen and
# underscore (including generated names). SDK prints dot-qualified names.
# https://source.android.com/docs/core/runtime/dex-format#simplename
# Deliberately reject Unicode/space names, slash/descriptor/array spellings
# and ambiguous primitive descriptors; this is a fail-closed diagnostic subset.
DOT_CLASS = re.compile(r"[A-Za-z0-9_$-]+(?:\.[A-Za-z0-9_$-]+)*", re.ASCII)
PRIMITIVE_ALIASES = {"V", "Z", "B", "S", "C", "I", "J", "F", "D", "void", "boolean",
                     "byte", "short", "char", "int", "long", "float", "double"}


class Refused(Exception):
    """Fixed internal stage only."""


def require(ok, stage):
    if not ok:
        raise Refused(stage)


def lines(raw):
    try:
        text = raw.decode("utf-8", errors="strict")
    except UnicodeError:
        raise Refused("invalid_utf8") from None
    # No splitlines Unicode separators, hidden leading whitespace or CR.
    require(text.endswith("\n"), "terminal_lf")
    rows = text.split("\n")[:-1]
    require(rows and all(row and row[0] not in " \t" and row[0].isprintable()
                         and "\r" not in row for row in rows), "line_shape")
    return rows


def parse_graph(raw):
    rows = lines(raw)
    require(len(rows) == len(CONFIGS) * len(FAMILIES), "graph_count")
    result = {}
    for expected, row in zip(((c, f) for c in CONFIGS for f in FAMILIES), rows):
        m = GRAPH_LINE.fullmatch(row)
        require(m is not None, "graph_grammar")
        config, family, state, r1 = m.groups()
        require((config, family) == expected and (config, family) not in result
                and state in GRAPH_STATES and r1 in R1_STATES, "graph_order_or_enum")
        if state == "ANDROID_PINNED":
            require(r1 == "R1_PASS", "graph_predicate")
        elif state != "UNEXPECTED_BRIDGE":
            require(r1 == "R1_REFUSE", "graph_predicate")
        result[(config, family)] = (state, r1)
    return result


def checked_table(data_length, size, offset, stride, upper, stage):
    require(1 <= size <= upper and offset >= 112 and offset % 4 == 0
            and offset <= data_length and size <= (data_length - offset) // stride, stage)
    return offset, offset + size * stride


def classic_class_count(data):
    n = len(data)
    require(112 <= n <= DEX_MAX, "dex_size")
    require(re.fullmatch(rb"dex\n(?:035|037|038|039|040)\x00", data[:8]) is not None, "dex_magic")
    file_size, header_size, endian = struct.unpack_from("<III", data, 32)
    require(file_size == n and header_size == 112, "dex_header_size")
    require(endian == 0x12345678, "dex_endian")
    type_count, type_off = struct.unpack_from("<II", data, 64)
    class_count, class_off = struct.unpack_from("<II", data, 96)
    ta, tb = checked_table(n, type_count, type_off, 4, 65535, "dex_type_table")
    ca, cb = checked_table(n, class_count, class_off, 32, type_count, "dex_class_table")
    require(tb <= ca or cb <= ta, "dex_table_overlap")
    seen = set()
    for i in range(class_count):
        class_idx = struct.unpack_from("<I", data, class_off + 32 * i)[0]
        require(class_idx < type_count and class_idx not in seen, "dex_class_index")
        seen.add(class_idx)
    return class_count


def ordered_dex_names(names):
    require(1 <= len(names) <= 32 and len(set(names)) == len(names)
            and all(DEX_NAMES.fullmatch(n) is not None for n in names), "dex_names")
    expected = tuple(["classes.dex"] + [f"classes{i}.dex" for i in range(2, len(names) + 1)])
    require(set(names) == set(expected), "dex_sequence")
    return expected


def parse_dex_list(raw, expected):
    rows = lines(raw)
    # Exact documented file names only; no paths, display prefixes or hidden whitespace.
    require(len(rows) == len(expected) and len(set(rows)) == len(rows) and set(rows) == set(expected),
            "sdk_dex_list_match")


def parse_defined_rows(raw, expected_count):
    require(1 <= expected_count <= 65535, "class_count_bound")
    seen = set()
    for row in lines(raw):
        m = ROW.fullmatch(row)
        require(m is not None, "sdk_row_grammar")
        kind, state, _, _, _, name = m.groups()
        require(name.isprintable() and name[-1] not in " \t", "sdk_row_name")
        if kind == "C":
            require(state == "d", "sdk_class_definition")
            require(DOT_CLASS.fullmatch(name) is not None and name not in PRIMITIVE_ALIASES,
                    "sdk_class_name")
            require(name not in seen, "duplicate_class_in_dex")
            seen.add(name)
            require(len(seen) <= expected_count, "sdk_class_count")
    require(len(seen) == expected_count, "sdk_class_count")
    return seen


def add_dex_classes(all_names, dex_names):
    # All names are process-local. Refuse repeated definitions even within one APK.
    require(not all_names.intersection(dex_names), "duplicate_class_in_apk")
    all_names.update(dex_names)


def class_ownership(app, test, name):
    a, t = name in app, name in test
    if a and t:
        return "DUPLICATE"
    if a:
        return "APP_ONLY"
    if t:
        return "TEST_ONLY"
    return "NOT_FOUND"


def report_ownership(app, test):
    result = {alias: class_ownership(app, test, name) for alias, name in RENDERERS.items()}
    result["MAIN_ACTIVITY"] = class_ownership(app, test, APP_CLASS)
    result.update({alias: class_ownership(app, test, name) for alias, name in TEST_CLASSES.items()})
    overlap = any(name.startswith("androidx.compose.") for name in app.intersection(test))
    return result, overlap


def require_graph(result):
    require(all(result[(CONFIGS[0], f)] == ("ANDROID_PINNED", "R1_PASS") for f in FAMILIES),
            "app_graph_not_pinned")
    require(all(result[(CONFIGS[1], f)] in {
        ("ANDROID_PINNED", "R1_PASS"), ("BASE_ONLY_PINNED", "R1_REFUSE"),
        ("ABSENT_KNOWN_OWNERS", "R1_REFUSE")} for f in FAMILIES),
            "test_graph_unconfirmed")


def require_ownership(result, overlap):
    require(set(result) == set(RENDERERS) | {"MAIN_ACTIVITY"} | set(TEST_CLASSES),
            "ownership_alias_set")
    require(not overlap and all(result[k] == "APP_ONLY" for k in set(RENDERERS) | {"MAIN_ACTIVITY"}) and
            all(result[k] == "TEST_ONLY" for k in TEST_CLASSES), "ownership_unconfirmed")


def bounded_child(argv, *, cwd=None, timeout=90, stdout_cap=CLASS_OUTPUT_MAX, stderr_cap=65536):
    """Private capture. On refusal terminate ONLY the owned new process group.

    Keep the leader unreaped until any group signal; its PID cannot be recycled
    while zombie, including the case a descendant holds a pipe after leader exit.
    This does not prove cleanup of a descendant that deliberately leaves the group.
    """
    p = None
    owned_group = False
    reaped = False
    sel = selectors.DefaultSelector()
    captured = {"stdout": bytearray(), "stderr": bytearray()}
    deadline = time.monotonic() + timeout
    try:
        p = subprocess.Popen(argv, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                             start_new_session=True)
        owned_group = os.getpgid(p.pid) == p.pid and os.getsid(p.pid) == p.pid
        require(owned_group, "child_group_unconfirmed")
        sel.register(p.stdout, selectors.EVENT_READ, "stdout")
        sel.register(p.stderr, selectors.EVENT_READ, "stderr")
        while sel.get_map():
            remaining = deadline - time.monotonic()
            require(remaining > 0, "child_timeout")
            for key, _ in sel.select(min(remaining, 1.0)):
                channel = key.data
                b = os.read(key.fileobj.fileno(), 8192)
                if not b:
                    sel.unregister(key.fileobj)
                    continue
                maximum = stdout_cap if channel == "stdout" else stderr_cap
                require(len(captured[channel]) + len(b) <= maximum, "child_output_bound")
                captured[channel].extend(b)
        # Observe exit without reaping before refusal/cleanup. Never poll() the
        # leader early: inherited pipe can outlive an already-exited leader.
        while True:
            remaining = deadline - time.monotonic()
            require(remaining > 0, "child_timeout")
            status = os.waitid(os.P_PID, p.pid, os.WEXITED | os.WNOWAIT | os.WNOHANG)
            if status is not None:
                break
            time.sleep(min(remaining, 0.01))
        require(status.si_code == os.CLD_EXITED and status.si_status == 0, "child_exit")
        require(not captured["stderr"], "child_stderr")
        rc = p.wait(timeout=5)
        reaped = True
        require(rc == 0, "child_reap_status")
        return bytes(captured["stdout"])
    except (OSError, subprocess.TimeoutExpired):
        raise Refused("child_io_or_timeout") from None
    finally:
        sel.close()
        if p is not None:
            try:
                if not reaped:
                    # PID remains reserved by our unreaped child. Signal only
                    # the group created by this Popen, not an external group.
                    if owned_group:
                        try:
                            os.killpg(p.pid, signal.SIGKILL)
                        except ProcessLookupError:
                            pass
                    else:
                        # No group authority was proved; only our direct child.
                        p.kill()
                    p.wait(timeout=5)
            except (OSError, subprocess.TimeoutExpired):
                raise Refused("child_cleanup") from None
            finally:
                p.stdout.close()
                p.stderr.close()


def zip_dex_infos(z):
    infos = z.infolist()
    require(1 <= len(infos) <= 100000, "zip_entry_count")
    names = [i.filename for i in infos]
    require(len(set(names)) == len(names), "zip_duplicate")
    # No extra nested or noncanonical DEX path in these exact locally built APKs.
    dex = [i for i in infos if i.filename.lower().endswith(".dex")]
    expected = ordered_dex_names([i.filename for i in dex])
    by_name = {i.filename: i for i in dex}
    require(all(112 <= i.file_size <= DEX_MAX and not (i.flag_bits & 1) and not i.is_dir()
                for i in dex), "zip_dex_size_or_type")
    return expected, by_name


def read_exact_dex(z, info):
    require(112 <= info.file_size <= DEX_MAX, "zip_dex_bound")
    with z.open(info, "r") as reader:
        data = reader.read(info.file_size + 1)
        require(len(data) == info.file_size and not reader.read(1), "zip_dex_length")
    require(zlib.crc32(data) & 0xffffffff == info.CRC, "zip_dex_crc")
    return data


def validate_dex_aggregate(records):
    require(sum(info.file_size for _, _, _, by_name in records for info in by_name.values()) <= DEX_TOTAL,
            "dex_aggregate_bound")


def private_apk_scan(analyzer, app_path, test_path):
    app_path, test_path = Path(app_path), Path(test_path)
    require(app_path != test_path and all(p.is_file() and not p.is_symlink() and
            1 <= p.stat().st_size <= APK_MAX for p in (app_path, test_path)), "apk_local_bound")
    deadline = time.monotonic() + 420
    total_output = 0
    inventories = []
    # Both ZIP tables and declared aggregate checked before any DEX decompression.
    with zipfile.ZipFile(app_path) as app, zipfile.ZipFile(test_path) as test:
        records = [(app, app_path, *zip_dex_infos(app)), (test, test_path, *zip_dex_infos(test))]
        validate_dex_aggregate(records)
        for index, (z, path, expected, by_name) in enumerate(records):
            remaining = deadline - time.monotonic()
            require(remaining > 0, "scan_timeout")
            parse_dex_list(bounded_child([analyzer, "dex", "list", str(path)],
                                         timeout=min(90, remaining), stdout_cap=65536), expected)
            all_names = set()
            for name in expected:
                data = read_exact_dex(z, by_name[name])
                count = classic_class_count(data)
                del data
                remaining = deadline - time.monotonic()
                require(remaining > 0 and total_output < CLASS_OUTPUT_TOTAL, "scan_bound")
                out = bounded_child([analyzer, "dex", "packages", "--defined-only", "--files", name, str(path)],
                                   timeout=min(90, remaining),
                                   stdout_cap=min(CLASS_OUTPUT_MAX, CLASS_OUTPUT_TOTAL - total_output))
                total_output += len(out)
                add_dex_classes(all_names, parse_defined_rows(out, count))
                del out
                # Emit only fixed file ordinal and equality result, never names/lists/counts.
                print(f"QA_DEX_COUNT_PARITY={'APP' if index == 0 else 'TEST'}:{expected.index(name)+1}:MATCH", flush=True)
            require(bool(all_names), "apk_class_inventory_empty")
            inventories.append(all_names)
    return report_ownership(*inventories)


def main(argv):
    try:
        if len(argv) == 2 and argv[0] == "graph":
            init = Path(argv[1])
            require(init.is_file() and not init.is_symlink(), "init_file")
            raw = bounded_child(["gradle", "--offline", "--no-daemon", "--quiet", "-I", str(init.resolve()),
                                 ":app:qaObserveComposeResolution"], cwd="next", timeout=300, stdout_cap=65536)
            result = parse_graph(raw)
            for (config, family), (state, r1) in result.items():
                print(f"QA_COMPOSE_GRAPH={config}:{family}:{state}:{r1}", flush=True)
            require_graph(result)
            print("QA_ACTIVE_CARD_GRAPH=KNOWN_OWNERS_ONLY", flush=True)
        elif len(argv) == 4 and argv[0] == "apk":
            analyzer, app_path, test_path = argv[1:]
            result, overlap = private_apk_scan(analyzer, app_path, test_path)
            for alias, finding in result.items():
                print(f"QA_RENDERER_CLASS_OWNERSHIP={alias}:{finding}", flush=True)
            print("QA_COMPOSE_CROSS_APK=" + ("DUPLICATE" if overlap else "DISJOINT"), flush=True)
            require_ownership(result, overlap)
            print("QA_ACTIVE_CARD_CLASS_GATE=OWNED_DISJOINT_NOT_CLASSLOAD", flush=True)
        else:
            raise Refused("cli")
    except Refused as e:
        print("QA_ACTIVE_CARD_CLASS_REFUSED=" + str(e), file=sys.stderr, flush=True)
        return 1
    except (OSError, ValueError, zipfile.BadZipFile, RuntimeError, struct.error):
        print("QA_ACTIVE_CARD_CLASS_REFUSED=local_input_or_tool", file=sys.stderr, flush=True)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
