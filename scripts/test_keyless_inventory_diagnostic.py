"""Synthetic-only tests for diagnostic scanner; no real APK or SDK access."""
import io
from pathlib import Path
import struct
import tempfile
import unittest
import warnings
import zipfile
from keyless_inventory_diagnostic import Invalid, inspect_unsigned, check_metadata

BADGING = b"package: name='cn.levanll.inventory' versionCode='6' versionName='1.4.0' compileSdkVersion='34'\nsdkVersion:'24'\ntargetSdkVersion:'34'\n"
XML = b'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="cn.levanll.inventory" android:versionName="1.4.0" android:versionCode="6"><uses-sdk android:minSdkVersion="24" android:targetSdkVersion="34"/><application android:debuggable="false"/></manifest>'''
BASE = [("AndroidManifest.xml", b"synthetic manifest"), ("classes.dex", b"dex synthetic"),
        ("resources.arsc", b"resource synthetic"), ("META-INF/service.txt", b"preserve me")]


def archive(entries=BASE, *, compression=zipfile.ZIP_DEFLATED, descriptor=False):
    class Unseekable(io.BytesIO):
        def seekable(self):
            return False

        def seek(self, *args):
            raise OSError("synthetic not seekable")
    buf = Unseekable() if descriptor else io.BytesIO()
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", UserWarning)
        with zipfile.ZipFile(buf, "w", compression=compression) as z:
            for name, value in entries:
                z.writestr(name, value)
    return buf.getvalue()


class DiagnosticTests(unittest.TestCase):
    def inspect(self, raw):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "synthetic.apk"
            p.write_bytes(raw)
            return inspect_unsigned(p)

    def rejects(self, raw, code):
        with self.assertRaisesRegex(Invalid, "^" + code + "$"):
            self.inspect(raw)

    def test_valid_contiguous_and_order_independent_payload_not_apk_hash(self):
        first = self.inspect(archive())
        second = self.inspect(archive(list(reversed(BASE))))
        self.assertEqual(first["entries"], 4)
        self.assertEqual(first["payload_sha256"], second["payload_sha256"])
        self.assertNotEqual(first["apk_sha256"], second["apk_sha256"])
        changed = self.inspect(archive(BASE[:-1] + [(BASE[-1][0], b"changed")]))
        self.assertNotEqual(first["payload_sha256"], changed["payload_sha256"])

    def test_stored_and_data_descriptor_supported_but_method_fingerprint_distinct(self):
        stored = self.inspect(archive(compression=zipfile.ZIP_STORED))
        compressed = self.inspect(archive())
        streamed = self.inspect(archive(descriptor=True))
        self.assertNotEqual(stored["payload_sha256"], compressed["payload_sha256"])
        self.assertEqual(streamed["payload_sha256"], compressed["payload_sha256"])

    def test_signature_entries_and_signing_block_rejected(self):
        for name in ["META-INF/MANIFEST.MF", "meta-inf/signer.sf", "META-INF/TEST.RSA",
                     "META-INF/TEST.DSA", "META-INF/TEST.EC", "META-INF/SIG-TEST"]:
            self.rejects(archive(BASE + [(name, b"synthetic")]), "zip_signature_entry")
        raw = archive()
        cd = struct.unpack_from("<L", raw, len(raw) - 6)[0]
        block = b"x" * 16 + b"APK Sig Block 42"
        altered = bytearray(raw[:cd] + block + raw[cd:])
        struct.pack_into("<L", altered, len(altered) - 6, cd + len(block))
        self.rejects(bytes(altered), "apk_signing_block")

    def test_duplicate_and_unsafe_names_rejected(self):
        for name in ["classes.dex", "CLASSES.dex"]:
            self.rejects(archive(BASE + [(name, b"synthetic")]), "zip_duplicate")
        for name in ["/abs", "../escape", "a/../escape", "a//b"]:
            self.rejects(archive(BASE + [(name, b"synthetic")]), "zip_name_path")
        for name in ["a\\b", "c:drive"]:
            self.rejects(archive(BASE + [(name, b"synthetic")]), "zip_name_chars")

    def test_local_name_gap_corruption_and_trailing_data_rejected(self):
        raw = archive()
        bad = bytearray(raw)
        bad[30] = ord("Z")
        self.rejects(bytes(bad), "zip_local_name")
        self.rejects(raw + b"x", "zip_eocd")
        cd = struct.unpack_from("<L", raw, len(raw) - 6)[0]
        gap = bytearray(raw[:cd] + b"x" + raw[cd:])
        struct.pack_into("<L", gap, len(gap) - 6, cd + 1)
        self.rejects(bytes(gap), "zip_gap_or_overlap")
        bad = bytearray(archive(compression=zipfile.ZIP_STORED))
        name_len, extra = struct.unpack_from("<2H", bad, 26)
        bad[30 + name_len + extra] ^= 1
        self.rejects(bytes(bad), "zip_decoded_size_crc")

    def test_native_and_missing_required_rejected(self):
        self.rejects(archive(BASE + [("lib/x86/test.so", b"synthetic")]), "native_alignment_hold")
        self.rejects(archive(BASE[1:]), "apk_required_entries")

    def test_badging_and_manifest_must_agree_and_not_debug_test_or_split(self):
        self.assertEqual(check_metadata(BADGING, XML)["version_code"], 6)
        for badging in [BADGING.replace(b"versionCode='6'", b"versionCode='7'"),
                        BADGING + b"application-debuggable\n",
                        BADGING.replace(b"targetSdkVersion:'34'", b"targetSdkVersion:'35'"),
                        BADGING.replace(b"compileSdkVersion='34'", b"split='feature'")]:
            with self.assertRaises(Invalid):
                check_metadata(badging, XML)
        for xml in [XML.replace(b'android:debuggable="false"', b'android:debuggable="true"'),
                    XML.replace(b'android:debuggable="false"', b'android:testOnly="true"'),
                    XML.replace(b'android:versionName="1.4.0"', b'android:versionName="9.0.0"'),
                    XML.replace(b'package="cn.levanll.inventory"', b'package="other"'),
                    XML.replace(b'<application ', b'<application android:testOnly="true" '),
                    b"<!DOCTYPE manifest>" + XML]:
            with self.assertRaises(Invalid):
                check_metadata(BADGING, xml)


if __name__ == "__main__":
    unittest.main()
