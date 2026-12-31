#!/usr/bin/env python3
"""Bounded read-only exact APK ClassDef ownership plus independent DEX verification."""
import collections
import hashlib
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
import zlib

TARGETS = (
    b"Landroidx/compose/foundation/text/modifiers/ParagraphLayoutCache;",
    b"Landroidx/compose/foundation/text/modifiers/TextStringSimpleNode;",
    b"Landroidx/compose/ui/text/TextLayoutResult;",
    b"Landroidx/compose/ui/text/TextLayoutInput;",
    b"Landroidx/compose/ui/text/MultiParagraph;",
    b"Landroidx/compose/ui/text/TextMeasurer;",
)
DEX_NAME = re.compile(r"classes(?:([2-9]|[1-9][0-9]+))?\.dex")
APK_LIMIT = 256 * 1024 * 1024
DEX_LIMIT = 64 * 1024 * 1024
MAX_DEX = 32
MAX_CLASSES = 200000
MAX_STRINGS = 500000
MAX_DESCRIPTOR_UNITS = 1000000
MAX_MAP = 32
TIMEOUT = 180
OUT_LIMIT = 4096
ERR_LIMIT = 65536
DEX_MAGIC = (b"dex\n035\x00", b"dex\n037\x00", b"dex\n038\x00",
             b"dex\n039\x00", b"dex\n040\x00")
# Standard pre-v041 header/map item types; fixed widths and alignments.
# Non-ownership variable bodies are validated by SDK's independent verifier.
FIXED = {0x0000: 112, 0x0001: 4, 0x0002: 4, 0x0003: 12,
         0x0004: 8, 0x0005: 8, 0x0006: 32, 0x0007: 4, 0x0008: 8}
VARIABLE = {0x1000, 0x1001, 0x1002, 0x1003, 0x2000, 0x2001,
            0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0xf000}
ALIGNED = set(FIXED) | {0x1000, 0x1001, 0x1002, 0x1003, 0x2001, 0x2006, 0xf000}

class Hold(Exception):
    pass

def need(value, label):
    if not value:
        raise Hold(label)

def u32(data, offset):
    need(0 <= offset <= len(data) - 4, "DEX_U32_BOUNDS")
    return struct.unpack_from("<I", data, offset)[0]

def uleb(data, pos, limit):
    """Canonical unsigned 32-bit LEB128, no padding or overlong values."""
    value = 0
    for i in range(5):
        need(pos < limit, "DEX_DESCRIPTOR_ULEB_TRUNCATED")
        byte = data[pos]
        pos += 1
        need(i < 4 or byte < 16, "DEX_DESCRIPTOR_ULEB_OVERFLOW")
        value |= (byte & 127) << (7 * i)
        if byte < 128:
            need(i == 0 or byte != 0, "DEX_DESCRIPTOR_ULEB_NONCANONICAL")
            return value, pos
    raise Hold("DEX_DESCRIPTOR_ULEB_OVERFLOW")

def descriptor_data(data, start, limit, deadline):
    """Canonical DEX MUTF-8 for actual ClassDef descriptors only.
    The independent SDK verifier has already validated all string_id item
    starts and arbitrary string bodies. Never scan unrelated string text.
    """
    units, pos = uleb(data, start, limit)
    need(0 < units <= MAX_DESCRIPTOR_UNITS, "DEX_DESCRIPTOR_UNIT_CAP")
    need(units < limit - pos, "DEX_DESCRIPTOR_DECLARED_EXTENT")
    raw_start = pos
    out = bytearray()
    for i in range(units):
        if i % 4096 == 0:
            need(time.monotonic() < deadline, "DEX_PARSE_TIMEOUT")
        need(pos < limit, "DEX_DESCRIPTOR_TRUNCATED")
        a = data[pos]
        pos += 1
        if 1 <= a <= 0x7f:
            code = a
        elif 0xc0 <= a <= 0xdf:
            need(pos < limit and (data[pos] & 0xc0) == 0x80, "DEX_DESCRIPTOR_MUTF8_CONT")
            b = data[pos]
            pos += 1
            code = ((a & 31) << 6) | (b & 63)
            need(code >= 0x80 or (a == 0xc0 and b == 0x80), "DEX_DESCRIPTOR_MUTF8_OVERLONG")
        elif 0xe0 <= a <= 0xef:
            need(pos + 1 < limit and (data[pos] & 0xc0) == 0x80 and
                 (data[pos + 1] & 0xc0) == 0x80, "DEX_DESCRIPTOR_MUTF8_CONT")
            code = ((a & 15) << 12) | ((data[pos] & 63) << 6) | (data[pos + 1] & 63)
            pos += 2
            need(code >= 0x800, "DEX_DESCRIPTOR_MUTF8_OVERLONG")
        else:
            raise Hold("DEX_DESCRIPTOR_MUTF8_LEAD")
        out.extend((code & 255, code >> 8))
    need(pos < limit and data[pos] == 0, "DEX_DESCRIPTOR_TERMINATOR")
    return pos + 1, data[raw_start:pos], bytes(out)

def checked_maps(data, data_off, map_off, header):
    """Require exact fixed-header/map identity and nonoverlapping sections."""
    need(data_off <= map_off <= len(data) - 4 and map_off % 4 == 0, "DEX_MAP_OFFSET")
    count = u32(data, map_off)
    need(1 <= count <= MAX_MAP and map_off + 4 + 12 * count <= len(data), "DEX_MAP_SIZE")
    ordered = []
    for i in range(count):
        kind, unused, size, off = struct.unpack_from("<HHII", data, map_off + 4 + 12 * i)
        need(unused == 0 and kind in (set(FIXED) | VARIABLE) and
             kind not in {item[0] for item in ordered} and 0 < size <= MAX_STRINGS and
             0 <= off < len(data) and (not ordered or off > ordered[-1][2]),
             "DEX_MAP_ITEM")
        need(kind not in ALIGNED or off % 4 == 0, "DEX_MAP_ALIGNMENT")
        need(kind in FIXED or off >= data_off, "DEX_MAP_DATA_SECTION")
        ordered.append((kind, size, off))
    need(ordered[0] == (0, 1, 0), "DEX_MAP_HEADER")
    result = {}
    for i, (kind, size, off) in enumerate(ordered):
        end = ordered[i + 1][2] if i + 1 < len(ordered) else len(data)
        if kind in FIXED:
            need(off + FIXED[kind] * size <= end, "DEX_MAP_FIXED_EXTENT")
            if kind <= 0x0006:
                need(off + FIXED[kind] * size <= data_off, "DEX_MAP_FIXED_SECTION")
        else:
            need(size <= end - off, "DEX_MAP_VARIABLE_EXTENT")
        result[kind] = (size, off, end)
    for kind, (size, off) in header.items():
        if size:
            need(kind in result and result[kind][:2] == (size, off), "DEX_MAP_HEADER_MISMATCH")
        else:
            need(off == 0 and kind not in result, "DEX_MAP_HEADER_MISMATCH")
    need(0x1000 in result and result[0x1000][:2] == (1, map_off) and
         map_off + 4 + 12 * count <= result[0x1000][2], "DEX_MAP_SELF")
    return result

def dex_definitions(data, deadline):
    """Resolve every ClassDef through its own type and canonical string.
    This is an ownership parser, not a general bytecode verifier.
    """
    need(type(data) is bytes and 112 < len(data) <= DEX_LIMIT and
         data[:8] in DEX_MAGIC, "DEX_HEADER")
    file_size, header_size, endian, link_size, link_off, map_off = struct.unpack_from("<6I", data, 32)
    need(file_size == len(data) and header_size == 112 and endian == 0x12345678 and
         link_size == 0 and link_off == 0, "DEX_HEADER_LAYOUT")
    # The signature/checksum cover the spec-defined exact byte ranges.
    view = memoryview(data)
    need(hashlib.sha1(view[32:]).digest() == data[12:32], "DEX_SHA1")
    need(zlib.adler32(view[12:]) == u32(data, 8), "DEX_ADLER32")
    header = {0: (1, 0)}
    for kind in range(1, 7):
        size, off = struct.unpack_from("<II", data, 56 + 8 * (kind - 1))
        need((size == 0 and off == 0) or
             (0 < size <= MAX_STRINGS and 112 <= off < len(data) and off % 4 == 0),
             "DEX_HEADER_SECTION")
        header[kind] = (size, off)
    strings, strings_off = header[1]
    types, types_off = header[2]
    classes, classes_off = header[6]
    data_size, data_off = struct.unpack_from("<II", data, 104)
    need(0 < strings <= MAX_STRINGS and 0 < types <= 65535 and
         0 < classes <= min(types, MAX_CLASSES) and data_size > 0 and
         112 <= data_off < len(data) and data_off % 4 == 0 and
         data_off + data_size == len(data), "DEX_HEADER_COUNTS")
    maps = checked_maps(data, data_off, map_off, header)
    need(0x2002 in maps and maps[0x2002][0] == strings, "DEX_STRING_MAP")
    _, string_start, string_end = maps[0x2002]
    offsets = [u32(data, strings_off + 4 * i) for i in range(strings)]
    need(len(set(offsets)) == strings and
         all(string_start <= off < string_end for off in offsets), "DEX_STRING_OFFSETS")
    # Type IDs must be strictly increasing unique string indices.
    type_strings = [u32(data, types_off + 4 * i) for i in range(types)]
    need(all(idx < strings for idx in type_strings) and
         all(a < b for a, b in zip(type_strings, type_strings[1:])), "DEX_TYPE_INDEX")
    class_types = []
    for i in range(classes):
        idx = u32(data, classes_off + 32 * i)
        need(idx < types, "DEX_CLASS_INDEX")
        class_types.append(idx)
    need(len(set(class_types)) == classes, "DEX_DUPLICATE_CLASS_DEF")
    # SDK ART verification admits each string_id only if its offset maps
    # to the exact start of a checked string_data_item; a range check alone
    # would not establish that. Decode only actual ClassDef strings here.
    # A following indexed offset also bounds every descriptor read.
    ordered = sorted(offsets)
    next_offset = dict(zip(ordered, ordered[1:] + [string_end]))
    wanted = {offsets[type_strings[idx]] for idx in class_types}
    descriptors = {}
    for start in sorted(wanted):
        limit = next_offset[start]
        end, raw, utf16 = descriptor_data(data, start, limit, deadline)
        if start != ordered[-1]:
            need(end == limit, "DEX_DESCRIPTOR_ITEM_END")
        else:
            # SDK already proved section padding/structure; descriptor may
            # not consume the following section. Any trailing gap must be zero.
            need(0 <= limit - end <= 3 and not any(data[end:limit]),
                 "DEX_DESCRIPTOR_SECTION_END")
        try:
            name = utf16.decode("utf-16-le", "strict")
        except UnicodeError:
            raise Hold("DEX_CLASS_DESCRIPTOR") from None
        # No array/primitive definitions. Full version-specific SimpleName
        # validation, beyond these local guards, belongs to the SDK verifier.
        need(name.startswith("L") and name.endswith(";") and len(name) > 2 and
             all(name[1:-1].split("/")) and
             not any(c in name[1:-1] for c in ".;[\x00") and
             not any(ord(c) < 32 or ord(c) == 127 for c in name[1:-1]),
             "DEX_CLASS_DESCRIPTOR")
        descriptors[start] = raw
    need(set(descriptors) == wanted, "DEX_DESCRIPTOR_SET")
    values = tuple(descriptors[offsets[type_strings[idx]]] for idx in class_types)
    need(len(values) == classes and len(set(values)) == classes, "DEX_DUPLICATE_DESCRIPTOR")
    return values

def file_state(st):
    return (st.st_dev, st.st_ino, st.st_mode, st.st_size, st.st_mtime_ns, st.st_ctime_ns)

def apk_fingerprint(path):
    """Bind SDK, direct parser and later workflow hashes to stable APK bytes."""
    before = os.lstat(path)
    need(stat.S_ISREG(before.st_mode) and 112 < before.st_size <= APK_LIMIT, "APK_FILE")
    anchor = file_state(before)
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW)
    with os.fdopen(fd, "rb") as stream:
        need(file_state(os.fstat(stream.fileno())) == anchor, "APK_BYTE_IDENTITY")
        digest = hashlib.sha256()
        remaining = before.st_size
        deadline = time.monotonic() + TIMEOUT
        while remaining:
            need(time.monotonic() < deadline, "APK_HASH_TIMEOUT")
            data = stream.read(min(remaining, 1024 * 1024))
            need(bool(data), "APK_BYTE_IDENTITY")
            digest.update(data)
            remaining -= len(data)
        need(stream.read(1) == b"" and
             file_state(os.fstat(stream.fileno())) == anchor, "APK_BYTE_IDENTITY")
    need(file_state(os.lstat(path)) == anchor, "APK_BYTE_IDENTITY")
    return anchor, digest.digest()

def apk_layout(z, apk_size):
    """Metadata-only pre-verifier ZIP/Dex admission; no DEX decompression."""
    entries = z.infolist()
    names = [e.filename for e in entries]
    need(0 < len(names) <= 20000 and len(names) == len(set(names)) and
         all(e.orig_filename == e.filename and "\x00" not in e.filename for e in entries),
         "APK_DUPLICATE_ENTRY_OR_COUNT")
    dex = {}
    for e in entries:
        if not e.filename.lower().endswith(".dex"):
            continue
        m = DEX_NAME.fullmatch(e.filename)
        need(m is not None, "APK_NONCANONICAL_DEX")
        index = int(m.group(1) or "1")
        need(index <= MAX_DEX and index not in dex and 112 < e.file_size <= DEX_LIMIT and
             0 < e.compress_size <= apk_size and not (e.flag_bits & 1) and
             e.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED),
             "APK_DEX_COUNT_OR_SIZE")
        dex[index] = e
    need(dex and sorted(dex) == list(range(1, len(dex) + 1)) and
         sum(e.file_size for e in dex.values()) <= APK_LIMIT, "APK_DEX_SET")

    return dex

def apk_definitions(path):
    """Read one bounded ZIP DEX at a time after SDK verification."""
    st = os.lstat(path)
    need(stat.S_ISREG(st.st_mode) and 112 < st.st_size <= APK_LIMIT, "APK_FILE")
    deadline = time.monotonic() + TIMEOUT
    with zipfile.ZipFile(path) as z:
        dex = apk_layout(z, st.st_size)
        seen = set()
        counts = collections.Counter()
        for index in sorted(dex):
            need(time.monotonic() < deadline, "DEX_PARSE_TIMEOUT")
            e = dex[index]
            with z.open(e) as stream:
                data = stream.read(e.file_size + 1)
                need(len(data) == e.file_size and stream.read(1) == b"" and
                     zlib.crc32(data) == e.CRC, "APK_DEX_CRC_OR_SIZE")
            values = dex_definitions(data, deadline)
            need(len(seen) + len(values) <= MAX_CLASSES and not seen.intersection(values),
                 "APK_DUPLICATE_CLASS_DEF")
            seen.update(values)
            counts.update(value for value in values if value in TARGETS)
            del values, data
        need(time.monotonic() < deadline, "DEX_PARSE_TIMEOUT")
        return tuple(counts[t] for t in TARGETS)

def group_gone(pid):
    try:
        os.killpg(pid, 0)
    except ProcessLookupError:
        return True
    except OSError:
        return False
    return False

def verify_sdk(path, binary):
    """Independent SDK34 checksum and structural verifier.
    AOSP -l xml disables verbose filename output; with -c the checksum
    branch exits before any XML/class output. Exact fixed receipt only.
    No -i or -j verifier bypass. No raw output or extracted file.
    """
    proc = None
    selector = None
    out = bytearray()
    total_err = 0
    settled = False
    try:
        proc = subprocess.Popen([binary, "-c", "-l", "xml", path], stdin=subprocess.DEVNULL,
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                start_new_session=True)
        selector = selectors.DefaultSelector()
        for stream, key in ((proc.stdout, "out"), (proc.stderr, "err")):
            os.set_blocking(stream.fileno(), False)
            selector.register(stream, selectors.EVENT_READ, key)
        deadline = time.monotonic() + TIMEOUT
        while selector.get_map():
            left = deadline - time.monotonic()
            need(left > 0, "SDK_VERIFY_TIMEOUT")
            events = selector.select(left)
            need(bool(events), "SDK_VERIFY_TIMEOUT")
            for key, _ in events:
                try:
                    data = os.read(key.fd, 4096)
                except BlockingIOError:
                    continue
                if not data:
                    selector.unregister(key.fileobj)
                    continue
                if key.data == "err":
                    total_err += len(data)
                    need(total_err <= ERR_LIMIT, "SDK_VERIFY_OUTPUT_CAP")
                else:
                    out.extend(data)
                    need(len(out) <= OUT_LIMIT, "SDK_VERIFY_OUTPUT_CAP")
        remaining = deadline - time.monotonic()
        need(remaining > 0, "SDK_VERIFY_TIMEOUT")
        rc = proc.wait(timeout=remaining)
        settled = group_gone(proc.pid)
        need(settled and rc == 0 and total_err == 0 and out == b"Checksum verified\n",
             "SDK_VERIFY_TERMINAL")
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
                need(group_gone(proc.pid), "SDK_VERIFY_DRAIN")
            for stream in (proc.stdout, proc.stderr):
                if stream is not None:
                    stream.close()
        if selector is not None:
            selector.close()

def inspect(path, binary, role):
    need(role in ("APP", "TEST"), "APK_ROLE")
    try:
        anchor = apk_fingerprint(path)
        # Bound canonical consecutive root DEX inputs before SDK loads
        # or verifies anything; this checks ZIP metadata only.
        with zipfile.ZipFile(path) as z:
            apk_layout(z, anchor[0][3])
        need(file_state(os.lstat(path)) == anchor[0], "APK_BYTE_IDENTITY")
        # Full SDK verification FIRST. On any error, no ownership parser.
        verify_sdk(path, binary)
        need(apk_fingerprint(path) == anchor, "APK_BYTE_IDENTITY")
        print("QA_ACTIVE_STOCK_VISUAL_" + role + "_SDK_DEX_VERIFIER=PASS", flush=True)
        result = apk_definitions(path)
        need(apk_fingerprint(path) == anchor, "APK_BYTE_IDENTITY")
        return result
    except (zipfile.BadZipFile, zlib.error, RuntimeError):
        raise Hold("APK_ZIP_READ") from None

def main(argv):
    need(len(argv) == 3, "ARGUMENTS")
    binary, app, test = argv
    need(os.path.isfile(binary) and os.access(binary, os.X_OK) and
         binary.endswith("/build-tools/34.0.0/dexdump"), "TOOL")
    app_counts = inspect(app, binary, "APP")
    need(app_counts == (1,) * len(TARGETS), "APP_CLASS_OWNERSHIP")
    print("QA_ACTIVE_STOCK_VISUAL_APP_ORACLE_CLASSES_DEFINED_ONCE=PASS", flush=True)
    test_counts = inspect(test, binary, "TEST")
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
