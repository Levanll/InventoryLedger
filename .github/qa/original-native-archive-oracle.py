#!/usr/bin/env python3
"""QA-only exact debug APK positive/tamper oracle; no device or keys."""
import hashlib
import io
import json
import re
import struct
import subprocess
import sys
import zipfile
import zlib
from pathlib import Path

CAP = 64 * 1024 * 1024

def check(condition):
    if not condition:
        raise RuntimeError("D4 fixture preflight failed")

def sha(data):
    return hashlib.sha256(data).hexdigest()

def verify(apksigner, path):
    result = subprocess.run(
        [apksigner, "verify", "--min-sdk-version", "24", "--verbose", "--print-certs", str(path)],
        capture_output=True, timeout=60, check=False,
    )
    check(len(result.stdout) <= 1024 * 1024 and len(result.stderr) <= 1024 * 1024)
    return result.returncode, (result.stdout + result.stderr).decode("utf-8", "strict")

def build(apk, mutated, apksigner):
    check(apk.is_file() and not mutated.exists() and apk.resolve() != mutated.resolve())
    check(1 <= apk.stat().st_size <= CAP)
    original = apk.read_bytes()
    check(len(original) == apk.stat().st_size and len(original) <= CAP)
    good, output = verify(apksigner, apk)
    lines = output.splitlines()
    certs = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", output, re.M)
    check(good == 0 and lines.count("Verifies") == 1 and lines.count("Number of signers: 1") == 1)
    check(lines.count("Verified using v2 scheme (APK Signature Scheme v2): true") == 1 and len(certs) == 1)
    check(certs[0] != "8a15bedb28f4b45fec8151a8a017c2a4ae91fee42b04d15b2d3c4a8226251fbd")
    with zipfile.ZipFile(io.BytesIO(original)) as z:
        infos = z.infolist()
        check(1 <= len(infos) <= 20000 and sum(i.file_size for i in infos) <= 512 * 1024 * 1024)
        check(len({i.filename for i in infos}) == len(infos))
        choices = sorted((i for i in infos if i.compress_type == zipfile.ZIP_STORED
                          and i.flag_bits & 0x09 == 0 and 32 <= i.file_size <= 1024 * 1024
                          and i.file_size == i.compress_size
                          and i.filename.startswith(("res/", "assets/"))
                          and not i.is_dir()), key=lambda i: i.filename)
        check(bool(choices))
        info = choices[0]
        payload = z.read(info)
        check(len(payload) == info.file_size and zlib.crc32(payload) == info.CRC)
        local = info.header_offset
        check(0 <= local <= len(original) - 30 and original[local:local+4] == b"PK\x03\x04")
        local_flags, local_method = struct.unpack_from("<HH", original, local + 6)
        crc, compressed, size = struct.unpack_from("<III", original, local + 14)
        name_len, extra_len = struct.unpack_from("<HH", original, local + 26)
        data = local + 30 + name_len + extra_len
        check(local_flags == info.flag_bits and local_method == 0 and crc == info.CRC
              and compressed == size == info.file_size and data + size <= z.start_dir)
        check(original[data:data+size] == payload)
        # Locate the exact central-directory header by its local header offset.
        central = z.start_dir
        matches = []
        for _ in infos:
            check(0 <= central <= len(original) - 46 and original[central:central+4] == b"PK\x01\x02")
            nlen, elen, clen = struct.unpack_from("<HHH", original, central + 28)
            offset, = struct.unpack_from("<I", original, central + 42)
            if offset == local:
                cflags, method = struct.unpack_from("<HH", original, central + 8)
                ccrc, ccompressed, csize = struct.unpack_from("<III", original, central + 16)
                check(cflags == local_flags and method == 0 and ccrc == crc
                      and ccompressed == csize == size)
                check(original[central+46:central+46+nlen] ==
                      original[local+30:local+30+name_len])
                matches.append(central)
            central += 46 + nlen + elen + clen
            check(central <= len(original))
        check(len(matches) == 1)
        central = matches[0]
    changed_payload = bytearray(payload)
    position = len(payload) // 2
    changed_payload[position] ^= 1
    new_crc = zlib.crc32(changed_payload)
    check(new_crc != crc)
    changed = bytearray(original)
    changed[data + position] = changed_payload[position]
    struct.pack_into("<I", changed, local + 14, new_crc)
    struct.pack_into("<I", changed, central + 16, new_crc)
    offsets = [data + position, *range(local + 14, local + 18), *range(central + 16, central + 20)]
    patch = [(p, original[p], changed[p]) for p in sorted(set(offsets)) if original[p] != changed[p]]
    check(2 <= len(patch) <= 9 and len(changed) == len(original))
    with zipfile.ZipFile(io.BytesIO(changed)) as z:
        check(z.read(info.filename) == bytes(changed_payload))
        # Exact unchanged manifest entry remains readable with same CRC.
        with zipfile.ZipFile(io.BytesIO(original)) as old:
            check(z.read("AndroidManifest.xml") == old.read("AndroidManifest.xml"))
        check(z.testzip() is None)
    with mutated.open("xb") as out:
        out.write(changed)
    bad, result = verify(apksigner, mutated)
    # Require signing-content digest evidence, not generic ZIP/manifest failure.
    check(bad != 0 and re.search(
        r"(?i)(?:digest of contents did not verify|(?:content|contents) digest mismatch|"
        r"APK integrity check failed[^\n]*digest)", result))
    return {
        "appBytes": str(len(original)), "appSha256": sha(original), "debugCert": certs[0],
        "tamperedSha256": sha(changed),
        "tamperPatch": ",".join(f"{p}:{a}:{b}" for p, a, b in patch),
        "oracle": "ZIP_STORED_CRC_VALID_APKSIGNER_DIGEST_REJECTED",
    }

if __name__ == "__main__":
    check(len(sys.argv) == 4)
    print(json.dumps(build(Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3]),
                     sort_keys=True, separators=(",", ":")))
