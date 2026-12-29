"""Focused packaging tests that never execute Java."""

# SPDX-License-Identifier: AGPL-3.0-or-later

import importlib.util
from pathlib import Path
import shutil
import tempfile
import unittest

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
        _, hashes = packager.load_accepted_classes(self.original)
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
