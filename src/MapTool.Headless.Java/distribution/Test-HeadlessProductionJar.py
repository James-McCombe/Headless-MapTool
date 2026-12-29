"""Focused packaging tests that never execute Java."""

# SPDX-License-Identifier: AGPL-3.0-or-later

import importlib.util
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location(
    "packager", Path(__file__).with_name("Build-HeadlessProductionJar.py")
)
packager = importlib.util.module_from_spec(spec)
spec.loader.exec_module(packager)


class ProductionJarTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="test-headless-package-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.original = packager.REPO / "artifacts" / "native-headless" / packager.ARTIFACT

    def copied_tree(self):
        return shutil.copytree(self.original, self.root / packager.ARTIFACT, ignore=shutil.ignore_patterns("preview-*", "upstream", "sources-*", "session-*"))

    def test_accepted_tree_and_lock(self):
        _, hashes, _ = packager.load_accepted_classes(self.original)
        self.assertEqual(len(hashes), 259)
        self.assertEqual(packager.verify_dependency_lock(packager.LOCK_ID)["companions"], [])

    def test_modified_missing_and_extra_input(self):
        artifact = self.copied_tree()
        sample = next((artifact / "classes").rglob("*.class"))
        accepted = sample.read_bytes()
        sample.write_bytes(accepted + b"x")
        with self.assertRaisesRegex(ValueError, "inventory or bytes differ"):
            packager.load_accepted_classes(artifact)
        sample.unlink()
        with self.assertRaisesRegex(ValueError, "inventory or bytes differ"):
            packager.load_accepted_classes(artifact)
        sample.write_bytes(accepted)
        (artifact / "classes" / "External.class").write_bytes(accepted)
        with self.assertRaisesRegex(ValueError, "inventory or bytes differ"):
            packager.load_accepted_classes(artifact)

    def test_new_version_requires_reviewed_clean_standalone_manifest(self):
        artifact = self.copied_tree()
        manifest_path = artifact / "production.json"
        manifest = json.loads(manifest_path.read_bytes())
        version = "0.2.0-dev.9"

        def write_manifest():
            data = json.dumps(manifest).encode("utf-8")
            manifest_path.write_bytes(data)
            return packager.sha256(data)

        with self.assertRaisesRegex(ValueError, "exact SHA-256"):
            packager.load_accepted_classes(artifact, version)
        with self.assertRaisesRegex(ValueError, "dependency baseline"):
            packager.load_accepted_classes(artifact, version, packager.MANIFEST_SHA)
        manifest["companions"] = []
        manifest["dirty"] = True
        with self.assertRaisesRegex(ValueError, "clean production manifest"):
            packager.load_accepted_classes(artifact, version, write_manifest())
        manifest["dirty"] = False
        approved = write_manifest()
        with self.assertRaisesRegex(ValueError, "differs from the selected identity"):
            packager.load_accepted_classes(artifact, version, packager.MANIFEST_SHA)
        with self.assertRaisesRegex(ValueError, "exact accepted Stage 5A"):
            packager.load_accepted_classes(artifact, packager.VERSION, approved)

        (self.root / "artifacts").mkdir()
        with patch.object(packager, "REPO", self.root):
            output = packager.package(artifact, packager.LOCK_ID, version, approved)
        package = json.loads((output / "package.json").read_bytes())
        verification = json.loads((output / "verification.json").read_bytes())
        self.assertEqual(package["headlessVersion"], version)
        self.assertEqual(package["acceptedProductionManifestSha256"], approved)
        self.assertEqual(package["maptool"]["dependencyLockId"], packager.LOCK_ID)
        self.assertEqual(package["headlessJar"]["sha256"], output.name)
        self.assertEqual(verification["compatibilityStatus"], "partially-validated")
        self.assertFalse(verification["packagedRuntimeExecuted"])

    def test_archive_determinism_and_extra_content_rejection(self):
        payload = {"org/example/Z.class": b"\xca\xfe\xba\xbe"}
        hashes = {k: packager.sha256(v) for k, v in payload.items()}
        paths = [self.root / name for name in ("a.jar", "b.jar")]
        for path in paths:
            packager.write_jar(path, payload)
        self.assertEqual(*(packager.verify_jar(path, hashes) for path in paths))
        for i, extra in enumerate(("OfflineGameplayScope.class", "External.class", "MapTool-1.18.9.jar", "META-INF/services/example")):
            with self.subTest(extra=extra):
                path = self.root / f"extra-{i}.jar"
                packager.write_jar(path, payload | {extra: b"\xca\xfe\xba\xbe"})
                with self.assertRaisesRegex(ValueError, "Archive inventory"):
                    packager.verify_jar(path, hashes)
        changed = self.root / "changed.jar"
        packager.write_jar(changed, {k: v + b"x" for k, v in payload.items()})
        with self.assertRaisesRegex(ValueError, "Archived class differs"):
            packager.verify_jar(changed, hashes)

    def test_invalid_lock_selection(self):
        with self.assertRaisesRegex(ValueError, "approved standalone-only"):
            packager.verify_dependency_lock("9A5FB5AE7D73965A0F20A208C215790260D42C03BF7089F100DC24D0D23E0314")


if __name__ == "__main__":
    unittest.main()
