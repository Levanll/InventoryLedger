"""Static proof of the diagnostic-only signing overlay; no Android/key/path access."""
import hashlib
from pathlib import Path
import unittest

BASE = "2d5259e7fe390eaac9cc2886b998e51ed1c11038"
OVERLAY = "9e37e3fe2286d1e255a20f30ecdf7654916b7bea"
OLD = b'            signingConfig = signingConfigs.getByName("release")'
NEW = b'            signingConfig = if (keystorePropsFile.exists()) signingConfigs.getByName("release") else null'
ROOT = Path(__file__).resolve().parent.parent


def git_blob(data):
    return hashlib.sha1(b"blob " + str(len(data)).encode("ascii") + b"\0" + data).hexdigest()


class SigningOverlaySourceTests(unittest.TestCase):
    def test_exact_only_one_assignment_changes_and_no_signing_fallback(self):
        source = (ROOT / "app/build.gradle.kts").read_bytes()
        self.assertEqual(git_blob(source), OVERLAY)
        self.assertEqual(source.count(NEW), 1)
        prior = source.replace(NEW, OLD, 1)
        self.assertEqual(git_blob(prior), BASE)
        self.assertIn(b'isMinifyEnabled = true', source)
        self.assertIn(b'isShrinkResources = true', source)
        self.assertIn(b'versionCode = 6', source)
        self.assertIn(b'versionName = "1.4.0"', source)
        self.assertNotIn(b'signingConfigs.getByName("debug")', source)

    def test_workflow_only_current_version_diagnostic_and_no_publication(self):
        source = (ROOT / ".github/workflows/hosted-inventory-keyless-release-diagnostic.yml").read_text(encoding="utf-8")
        self.assertIn("branches: [qa/inventory-keyless-release-diagnostic-20261223-r2]", source)
        self.assertIn("permissions:\n  contents: read", source)
        self.assertIn('result["publishable"] is False', source)
        self.assertIn("INVENTORY_KEYLESS_RELEASE_PATH_DIAGNOSTIC=passed_not_publishable", source)
        for forbidden in ("contents: write", "secrets.", "upload-artifact", "gh release",
                          "create_release.py", "build-release.yml", "apksigner sign", "workflow_dispatch"):
            self.assertNotIn(forbidden, source)


if __name__ == "__main__":
    unittest.main()
