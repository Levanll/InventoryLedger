#!/usr/bin/env python3
"""Read-only exact class-definition ownership; all raw dexdump stays in-process."""
import collections
import os
import re
import selectors
import signal
import stat
import struct
import subprocess
import sys
import time
import zipfile

TARGETS = (
    b"Landroidx/compose/foundation/text/modifiers/ParagraphLayoutCache;",
    b"Landroidx/compose/foundation/text/modifiers/TextStringSimpleNode;",
    b"Landroidx/compose/ui/text/TextLayoutResult;",
    b"Landroidx/compose/ui/text/TextLayoutInput;",
    b"Landroidx/compose/ui/text/MultiParagraph;",
    b"Landroidx/compose/ui/text/TextMeasurer;",
)
HEADER = re.compile(rb"Class #(0|[1-9][0-9]{0,6}) -")
DESCRIPTOR = re.compile(rb"[ \t]+Class descriptor[ \t]+:[ \t]+'(L[^;'\x00-\x20\x7f]+;)'")
DEX_NAME = re.compile(r"classes(?:([2-9]|[1-9][0-9]+))?\.dex")
OUT_LIMIT = 256 * 1024 * 1024
ERR_LIMIT = 64 * 1024
LINE_LIMIT = 1024 * 1024
DEX_LIMIT = 64 * 1024 * 1024
MAX_DEX = 32
MAX_CLASSES = 200000
TIMEOUT = 180

class Hold(Exception):
    pass

def need(value, label):
    if not value:
        raise Hold(label)

def dex_counts(path):
    """Independent exact class_defs_size from each standard Android DEX header."""
    st = os.lstat(path)
    need(stat.S_ISREG(st.st_mode) and 112 < st.st_size <= OUT_LIMIT, "APK_FILE")
    with zipfile.ZipFile(path) as z:
        entries = z.infolist()
        names = [e.filename for e in entries]
        need(0 < len(names) <= 20000 and len(names) == len(set(names)), "APK_DUPLICATE_ENTRY_OR_COUNT")
        dex = {}
        for e in entries:
            if not e.filename.lower().endswith(".dex"):
                continue
            m = DEX_NAME.fullmatch(e.filename)
            need(m is not None, "APK_NONCANONICAL_DEX")
            index = int(m.group(1) or "1")
            need(index <= MAX_DEX and index not in dex and 112 < e.file_size <= DEX_LIMIT,
                 "APK_DEX_COUNT_OR_SIZE")
            with z.open(e) as stream:
                h = stream.read(112)
            need(len(h) == 112 and h[:8] in (
                b"dex\n035\x00", b"dex\n037\x00", b"dex\n038\x00", b"dex\n039\x00",
                b"dex\n040\x00"), "DEX_HEADER")
            file_size, header_size, endian = struct.unpack_from("<III", h, 32)
            count, offset = struct.unpack_from("<II", h, 96)
            need(file_size == e.file_size and header_size == 112 and endian == 0x12345678,
                 "DEX_HEADER_LAYOUT")
            need(0 < count <= MAX_CLASSES and 112 <= offset and offset % 4 == 0 and
                 offset + 32 * count <= file_size, "DEX_CLASS_DEFS")
            dex[index] = count
        need(dex and sorted(dex) == list(range(1, len(dex) + 1)) and sum(dex.values()) <= MAX_CLASSES,
             "APK_DEX_SET")
        return tuple(dex[i] for i in sorted(dex))

class DefinitionParser:
    """Recognize only dexdump's ClassDef index plus next descriptor line.
    Correlate every complete sequential group to independent DEX header counts.
    Field/method/supertype/other class references never count as definitions.
    """
    def __init__(self, expected):
        self.expected = expected
        self.groups = []
        self.index = 0
        self.pending = False
        self.targets = collections.Counter()
        self.definitions = 0

    def feed(self, line):
        need(len(line) <= LINE_LIMIT and not line.endswith(b"\r"), "DEXDUMP_LINE")
        if self.pending:
            match = DESCRIPTOR.fullmatch(line)
            need(match is not None, "DEXDUMP_DESCRIPTOR")
            self.pending = False
            self.index += 1
            self.definitions += 1
            need(self.definitions <= sum(self.expected), "DEXDUMP_DEF_COUNT")
            desc = match.group(1)
            if desc in TARGETS:
                self.targets[desc] += 1
            return
        header = HEADER.fullmatch(line)
        if header:
            index = int(header.group(1))
            if index == 0 and self.index:
                self.groups.append(self.index)
                need(len(self.groups) < len(self.expected), "DEXDUMP_DEX_GROUPS")
                self.index = 0
            need(index == self.index, "DEXDUMP_INDEX")
            self.pending = True
            return
        # Unexpected class header/descriptor syntax cannot silently disappear.
        stripped = line.lstrip(b" \t")
        need(not stripped.startswith((b"Class #", b"Class descriptor")), "DEXDUMP_GRAMMAR")

    def finish(self):
        need(not self.pending and self.index > 0, "DEXDUMP_INCOMPLETE")
        self.groups.append(self.index)
        need(sorted(self.groups) == sorted(self.expected) and self.definitions == sum(self.expected),
             "DEXDUMP_DEX_GROUPS")
        return tuple(self.targets[t] for t in TARGETS)

def group_gone(pid):
    try:
        os.killpg(pid, 0)
    except ProcessLookupError:
        return True
    except OSError:
        return False
    return False

def inspect(path, binary):
    expected = dex_counts(path)
    parser = DefinitionParser(expected)
    proc = None
    selector = None
    pending = bytearray()
    total = {"out": 0, "err": 0}
    settled = False
    try:
        proc = subprocess.Popen([binary, path], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, start_new_session=True)
        selector = selectors.DefaultSelector()
        for stream, key in ((proc.stdout, "out"), (proc.stderr, "err")):
            os.set_blocking(stream.fileno(), False)
            selector.register(stream, selectors.EVENT_READ, key)
        deadline = time.monotonic() + TIMEOUT
        while selector.get_map():
            left = deadline - time.monotonic()
            need(left > 0, "DEXDUMP_TIMEOUT")
            events = selector.select(left)
            need(bool(events), "DEXDUMP_TIMEOUT")
            for key, _ in events:
                try:
                    data = os.read(key.fd, 65536)
                except BlockingIOError:
                    continue
                if not data:
                    selector.unregister(key.fileobj)
                    continue
                total[key.data] += len(data)
                need(total[key.data] <= (OUT_LIMIT if key.data == "out" else ERR_LIMIT), "DEXDUMP_OUTPUT_CAP")
                if key.data == "err":
                    continue
                # Split bounded chunks; retain at most one incomplete line.
                parts = data.split(b"\n")
                pending.extend(parts[0])
                need(len(pending) <= LINE_LIMIT, "DEXDUMP_LINE_CAP")
                if len(parts) > 1:
                    parser.feed(bytes(pending))
                    for line in parts[1:-1]:
                        parser.feed(line)
                    pending = bytearray(parts[-1])
        remaining = deadline - time.monotonic()
        need(remaining > 0, "DEXDUMP_TIMEOUT")
        rc = proc.wait(timeout=remaining)
        settled = group_gone(proc.pid)
        need(settled and rc == 0 and total["out"] > 0 and total["err"] == 0 and not pending,
             "DEXDUMP_TERMINAL")
        return parser.finish()
    finally:
        if proc is not None:
            if not settled:
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                except OSError:
                    pass
                try:
                    proc.wait(timeout=5)
                except (OSError, subprocess.TimeoutExpired):
                    pass
                need(group_gone(proc.pid), "DEXDUMP_DRAIN")
            for stream in (proc.stdout, proc.stderr):
                if stream is not None:
                    stream.close()
        if selector is not None:
            selector.close()

def main(argv):
    need(len(argv) == 3, "ARGUMENTS")
    binary, app, test = argv
    need(os.path.isfile(binary) and os.access(binary, os.X_OK) and
         binary.endswith("/build-tools/34.0.0/dexdump"), "TOOL")
    app_counts = inspect(app, binary)
    need(app_counts == (1,) * len(TARGETS), "APP_CLASS_OWNERSHIP")
    print("QA_ACTIVE_STOCK_VISUAL_APP_ORACLE_CLASSES_DEFINED_ONCE=PASS", flush=True)
    test_counts = inspect(test, binary)
    need(test_counts == (0,) * len(TARGETS), "TEST_CLASS_OWNERSHIP")
    print("QA_ACTIVE_STOCK_VISUAL_TEST_ORACLE_CLASSES_ABSENT=PASS", flush=True)
    print("QA_ACTIVE_STOCK_VISUAL_ORACLE_DEX_OWNERSHIP=PASS", flush=True)

if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except Hold as e:
        print("QA_ACTIVE_STOCK_VISUAL_ORACLE_DEX_OWNERSHIP=HOLD_" + str(e), flush=True)
        raise SystemExit(2) from None
    except Exception:
        print("QA_ACTIVE_STOCK_VISUAL_ORACLE_DEX_OWNERSHIP=HOLD_UNEXPECTED", flush=True)
        raise SystemExit(2) from None
