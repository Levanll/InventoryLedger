"""InventoryLedger 1.4.0/code6 unsigned diagnostic only; never a release gate."""
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import struct
import sys
import unicodedata
import xml.etree.ElementTree as ET
import zipfile
import zlib

PACKAGE = "cn.levanll.inventory"
VERSION = "1.4.0"
CODE = "6"
MAX_APK = 128 * 1024 * 1024
MAX_ENTRY = 128 * 1024 * 1024
MAX_EXPANDED = 512 * 1024 * 1024
MAX_ENTRIES = 20_000
MAX_REPORT = 1024 * 1024
APK_MAGIC = b"APK Sig Block 42"
ANDROID = "{http://schemas.android.com/apk/res/android}"
SIG_NAME = re.compile(r"^META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)$", re.ASCII | re.IGNORECASE)


class Invalid(ValueError):
    pass


def need(ok, code):
    if not ok:
        raise Invalid(code)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def canonical(value):
    return json.dumps(value, ensure_ascii=True, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("ascii")


def read_at(f, offset, n, end):
    need(offset >= 0 and n >= 0 and offset + n <= end, "zip_bounds")
    f.seek(offset)
    data = f.read(n)
    need(len(data) == n, "zip_short")
    return data


def valid_name(raw, flags):
    need(0 < len(raw) <= 4096, "zip_name_length")
    try:
        s = raw.decode("utf-8" if flags & 0x800 else "ascii", errors="strict")
    except UnicodeError:
        raise Invalid("zip_name_encoding") from None
    need(not any(unicodedata.category(c) == "Cc" or c in "\\:" for c in s), "zip_name_chars")
    parts = (s[:-1] if s.endswith("/") else s).split("/")
    need(all(part not in ("", ".", "..") for part in parts), "zip_name_path")
    need(not SIG_NAME.fullmatch(s), "zip_signature_entry")
    return s


def inspect_unsigned(path):
    """Strict bounded diagnostic for normal contiguous ZIP32 APKs, no extraction."""
    path = Path(path)
    need(not path.is_symlink() and path.is_file(), "apk_file")
    with path.open("rb") as f:
        size = os.fstat(f.fileno()).st_size
        need(22 <= size <= MAX_APK, "apk_size")
        end = size - 22
        sig, disk, cd_disk, disk_count, count, cd_size, cd, comment = struct.unpack("<4s4H2LH", read_at(f, end, 22, size))
        need(sig == b"PK\x05\x06" and disk == cd_disk == comment == 0 and disk_count == count, "zip_eocd")
        need(0 < count <= MAX_ENTRIES and cd > 0 and cd + cd_size == end, "zip_directory_bounds")
        need(cd < 16 or read_at(f, cd - 16, 16, cd) != APK_MAGIC, "apk_signing_block")
        p = cd
        items = []
        seen = set()
        total = 0
        for _ in range(count):
            header = struct.unpack("<4s6H3L5H2L", read_at(f, p, 46, end))
            (magic, made, ver, flags, method, mtime, mdate, crc, comp, uncomp,
             namelen, extra, commentlen, disk, internal, external, offset) = header
            need(magic == b"PK\x01\x02" and disk == 0 and commentlen == 0 and ver <= 20, "zip_central_header")
            need(flags & ~0x80E == 0 and method in (0, 8), "zip_flags_method")
            need(method == 8 or flags & 6 == 0, "zip_stored_flags")
            need(comp <= MAX_APK and uncomp <= MAX_ENTRY and offset < cd, "zip_entry_size")
            raw = read_at(f, p + 46, namelen, end)
            name = valid_name(raw, flags)
            # Conservative case alias rejection avoids divergent signature/ZIP path interpretations.
            key = name.casefold()
            need(key not in seen, "zip_duplicate")
            seen.add(key)
            mode = stat.S_IFMT(external >> 16) if made >> 8 == 3 else 0
            directory = name.endswith("/")
            need(mode in ((0, stat.S_IFDIR) if directory else (0, stat.S_IFREG)), "zip_nonfile")
            need(not directory or (uncomp == comp == 0 and method == 0), "zip_directory_payload")
            need(method != 0 or comp == uncomp, "zip_stored_size")
            total += uncomp
            need(total <= MAX_EXPANDED, "zip_total_size")
            p += 46 + namelen + extra
            need(p <= end, "zip_central_bounds")
            items.append((offset, raw, name, flags, method, crc, comp, uncomp, directory))
        need(p == end, "zip_central_size")
        # Require all local entries contiguous from byte zero to central directory.
        # Valid apk signing blocks and hidden/prefixed/trailing bytes cannot pass.
        current = 0
        bodies = {}
        for offset, raw, name, flags, method, crc, comp, uncomp, directory in sorted(items):
            need(offset == current, "zip_gap_or_overlap")
            local = struct.unpack("<4s5H3L2H", read_at(f, offset, 30, cd))
            magic, ver, lflags, lmethod, mt, md, lcrc, lcomp, luncomp, namelen, extra = local
            need(magic == b"PK\x03\x04" and ver <= 20 and lflags == flags and lmethod == method, "zip_local_header")
            need(read_at(f, offset + 30, namelen, cd) == raw, "zip_local_name")
            body = offset + 30 + namelen + extra
            current = body + comp
            bodies[name] = body
            need(current <= cd, "zip_local_payload")
            if flags & 8:
                need((lcrc, lcomp, luncomp) in ((0, 0, 0), (crc, comp, uncomp)), "zip_local_descriptor")
                first = read_at(f, current, 4, cd)
                if first == b"PK\x07\x08":
                    current += 4
                need(struct.unpack("<3L", read_at(f, current, 12, cd)) == (crc, comp, uncomp), "zip_descriptor")
                current += 12
            else:
                need((lcrc, lcomp, luncomp) == (crc, comp, uncomp), "zip_local_size")
        need(current == cd, "zip_gap_or_overlap")
        expected = {x[2]: x for x in items}
        need({"AndroidManifest.xml", "classes.dex", "resources.arsc"} <= expected.keys(), "apk_required_entries")
        manifest = []
        with zipfile.ZipFile(f) as z:
            infos = z.infolist()
            need(len(infos) == count, "zip_parser_count")
            for info in infos:
                item = expected.get(info.filename)
                need(item is not None, "zip_parser_name")
                offset, raw, name, flags, method, crc, comp, uncomp, directory = item
                need((info.header_offset, info.flag_bits, info.compress_type, info.CRC, info.compress_size, info.file_size, info.is_dir()) ==
                     (offset, flags, method, crc, comp, uncomp, directory), "zip_parser_metadata")
                h = hashlib.sha256()
                length = 0
                checksum = 0
                decoder = zlib.decompressobj(-15) if method == 8 else None

                def emit(b):
                    nonlocal length, checksum
                    length += len(b)
                    need(length <= uncomp, "zip_decoded_size")
                    checksum = zlib.crc32(b, checksum)
                    h.update(b)

                pos = bodies[name]
                remaining = comp
                while remaining:
                    n = min(64 * 1024, remaining)
                    chunk = read_at(f, pos, n, cd)
                    pos += n
                    remaining -= n
                    if decoder is None:
                        emit(chunk)
                    else:
                        while chunk:
                            need(not decoder.eof, "zip_deflate_trailing")
                            out = decoder.decompress(chunk, min(64 * 1024, uncomp - length + 1))
                            tail = decoder.unconsumed_tail
                            need(not decoder.unused_data, "zip_deflate_trailing")
                            need(len(tail) < len(chunk) or bool(out), "zip_deflate_progress")
                            emit(out)
                            chunk = tail
                need(decoder is None or (decoder.eof and not decoder.unused_data and not decoder.unconsumed_tail), "zip_deflate_end")
                need(length == uncomp and checksum == crc, "zip_decoded_size_crc")
                manifest.append({"name": name, "directory": directory, "method": method,
                                 "size": length, "sha256": h.hexdigest()})
        # Reject native-library APK for this first Build Tools 34 diagnostic;
        # future explicit 16KiB-capable alignment/toolchain review is separate.
        need(not any(e["name"].endswith(".so") for e in manifest), "native_alignment_hold")
        manifest.sort(key=lambda entry: entry["name"].encode("utf-8"))
        f.seek(0)
        h = hashlib.sha256()
        length = 0
        while True:
            b = f.read(64 * 1024)
            if not b:
                break
            length += len(b)
            need(length <= size, "apk_changed")
            h.update(b)
        need(length == size, "apk_changed")
        return {"apk_sha256": h.hexdigest(), "apk_bytes": size, "entries": count,
                "expanded_bytes": total, "payload_sha256": sha(canonical(manifest)),
                "format": "unsigned_apk_zip_payload_v1"}


def check_metadata(badging, xml):
    need(len(badging) <= MAX_REPORT and len(xml) <= MAX_REPORT, "metadata_size")
    text = badging.decode("utf-8", errors="strict")
    lines = text.splitlines()
    package = [l for l in lines if l.startswith("package:")]
    prefix = f"package: name='{PACKAGE}' versionCode='{CODE}' versionName='{VERSION}'"
    need(len(package) == 1 and (package[0] == prefix or package[0].startswith(prefix + " ")), "apk_package")
    need(not re.search(r"(?:^|\s)(?:split|versionCodeMajor)=", package[0]), "apk_split_or_major")
    need([l for l in lines if l.startswith("sdkVersion:")] == ["sdkVersion:'24'"], "apk_min_sdk")
    need([l for l in lines if l.startswith("targetSdkVersion:")] == ["targetSdkVersion:'34'"], "apk_target_sdk")
    need(not any(l.startswith(("application-debuggable", "application-testOnly")) for l in lines), "apk_debug_test")
    need(b"<!DOCTYPE" not in xml.upper() and b"<!ENTITY" not in xml.upper(), "manifest_dtd")
    root = ET.fromstring(xml)
    need(root.tag == "manifest" and root.get("package") == PACKAGE, "manifest_package")
    need(root.get(ANDROID + "versionCode") == CODE and root.get(ANDROID + "versionName") == VERSION, "manifest_version")
    need(root.get("split") in (None, "") and root.get(ANDROID + "versionCodeMajor") in (None, "0"), "manifest_split_or_major")
    apps = root.findall("application")
    sdk = root.findall("uses-sdk")
    need(len(apps) == len(sdk) == 1, "manifest_shape")
    need(sdk[0].get(ANDROID + "minSdkVersion") == "24" and sdk[0].get(ANDROID + "targetSdkVersion") == "34", "manifest_sdk")
    need(all(apps[0].get(ANDROID + flag) in (None, "false", "0") for flag in ("debuggable", "testOnly")), "manifest_debug_test")
    return {"package": PACKAGE, "version_name": VERSION, "version_code": int(CODE), "min_sdk": 24, "target_sdk": 34,
            "debuggable": False, "test_only": False}


def report(path):
    with open(path, "rb") as f:
        data = f.read(MAX_REPORT + 1)
    need(len(data) <= MAX_REPORT, "metadata_size")
    return data


def main(args):
    need(len(args) == 3, "usage")
    result = inspect_unsigned(args[0])
    result.update(check_metadata(report(args[1]), report(args[2])))
    result.update({"classification": "DIAGNOSTIC_CURRENT_PUBLIC_VERSION_NOT_FOR_RELEASE",
                   "publishable": False})
    print(canonical(result).decode("ascii"))


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except (Invalid, OSError, ValueError, UnicodeError, ET.ParseError, zipfile.BadZipFile, struct.error, RuntimeError, NotImplementedError, zlib.error) as exc:
        print("UNSIGNED_DIAGNOSTIC_REJECT=" + (str(exc) if type(exc) is Invalid else "invalid_input"), file=sys.stderr)
        raise SystemExit(1)
