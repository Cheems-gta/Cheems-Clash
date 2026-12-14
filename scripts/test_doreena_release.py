import hashlib
import pathlib
import tempfile
import unittest
from unittest.mock import patch
import doreena_release as release

CERT = "a" * 64
PACKAGE = "package: name='com.cheems.clash' versionCode='18' versionName='0.3.8'"

class ReleaseTest(unittest.TestCase):
    def test_manifest_matches_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = pathlib.Path(tmp) / "Doreena.apk"
            p.write_bytes(b"fixture")
            with patch.object(release, "output", side_effect=[
                f"Signer #1 certificate SHA-256 digest: {CERT}", PACKAGE
            ]):
                m = release.manifest(tmp, p, CERT)
            self.assertEqual(m["versionCode"], 18)
            self.assertEqual(m["sizeBytes"], 7)
            self.assertEqual(m["sha256"], hashlib.sha256(b"fixture").hexdigest())
            self.assertEqual(m["signerSha256"], CERT)
            self.assertEqual(m["channel"], "stable")

    def test_wrong_signer_rejected(self):
        with patch.object(release, "output", return_value="Signer #1 certificate SHA-256 digest: " + "b" * 64):
            with self.assertRaises(ValueError):
                release.manifest("/unused", "/unused.apk", CERT)

    def test_wrong_package_and_debug_rejected(self):
        for bad in [PACKAGE.replace("com.cheems.clash", "other.app"), PACKAGE + "\napplication-debuggable"]:
            with patch.object(release, "output", side_effect=[
                f"Signer #1 certificate SHA-256 digest: {CERT}", bad
            ]):
                with self.assertRaises(ValueError):
                    release.manifest("/unused", "/unused.apk", CERT)

    def test_release_requires_same_signer_and_increasing_version(self):
        old = {"channel": "stable", "packageName": "com.cheems.clash", "signerSha256": CERT, "versionCode": 18}
        release.compare(old, dict(old, versionCode=19))
        for new in [dict(old, versionCode=18), dict(old, versionCode=17),
                    dict(old, versionCode=19, signerSha256="b" * 64),
                    dict(old, versionCode=19, channel="preview")]:
            with self.assertRaises(ValueError):
                release.compare(old, new)

if __name__ == "__main__":
    unittest.main()
