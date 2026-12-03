"""Tests for the bundled-runtime build tool; the network and the build are faked, so no download runs.

Run: python3 -m unittest discover -s tools/sandbox -p 'test_*.py'
"""

import contextlib
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).with_name("build-runtime.py")
spec = importlib.util.spec_from_file_location("build_runtime", SCRIPT)
build_runtime = importlib.util.module_from_spec(spec)
spec.loader.exec_module(build_runtime)

ASSET_BYTES = b"pretend this is a 42 MB rootfs"
RESULT = {"alpine": "3.22.8", "sha256": hashlib.sha256(ASSET_BYTES).hexdigest(),
          "bytes": len(ASSET_BYTES), "fileBytes": 4096, "entries": 7,
          "packages": [{"name": "musl", "version": "1.2.5-r10", "license": "MIT"},
                       {"name": "font-wqy-zenhei", "version": "0.9.45-r3", "license": "GPL-2.0-or-later WITH Font-exception"}]}


class CheckTest(unittest.TestCase):
    """`--check` compares every committed artifact with a rebuild, so a stale or absent one cannot pass."""

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        base = Path(self.directory.name)
        self.asset, self.kotlin, self.manifest = base / "rootfs.tar.xz", base / "BundledRuntime.kt", base / "packages.json"
        for p in (patch.object(build_runtime, "ASSET", str(self.asset)),
                  patch.object(build_runtime, "KOTLIN", str(self.kotlin)),
                  patch.object(build_runtime, "MANIFEST", str(self.manifest)),
                  patch.object(build_runtime, "build", self.fake_build)):
            p.start()
            self.addCleanup(p.stop)

    @staticmethod
    def fake_build(out):
        Path(out).write_bytes(ASSET_BYTES)
        return RESULT

    def run_tool(self, *flags):
        """Run the tool's main(); return (exit code, stdout, stderr)."""
        out, err = io.StringIO(), io.StringIO()
        with patch.object(sys, "argv", ["build-runtime.py", *flags]), \
                contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            try:
                build_runtime.main()
            except SystemExit as stop:
                return stop.code, out.getvalue(), err.getvalue()
        return 0, out.getvalue(), err.getvalue()

    def check(self):
        return self.run_tool("--check")

    def commit(self, asset=True, kotlin=True, manifest=True):
        """Write the artifacts by running the tool's own build path, then drop the ones asked to be absent."""
        code, out, err = self.run_tool()
        self.assertEqual(0, code, out + err)
        for path, present in ((self.asset, asset), (self.kotlin, kotlin), (self.manifest, manifest)):
            if not present:
                path.unlink()

    def test_matching_artifacts_pass(self):
        self.commit()
        code, out, err = self.check()
        self.assertEqual(0, code, err)
        self.assertIn("ok 3.22.8-", out)

    def test_build_writes_the_manifest_check_compares(self):
        self.commit()
        written = self.manifest.read_text(encoding="utf-8")
        self.assertEqual(build_runtime.manifest(RESULT), written)
        self.assertTrue(written.endswith("}\n"))
        self.assertEqual(RESULT["packages"], json.loads(written)["packages"])

    def test_manifest_matches_the_committed_file_format(self):
        # The committed packages.json was written by the old inline json.dump + "\n"; manifest() keeps its bytes.
        repo_manifest = SCRIPT.parent.parent.parent / "app" / "src" / "main" / "assets" / "runtime" / "packages.json"
        text = repo_manifest.read_text(encoding="utf-8")
        data = json.loads(text)
        alpine, short = data["version"].split("-", 1)
        r = {"alpine": data["alpine"], "sha256": short + "0" * 52, "packages": data["packages"]}
        self.assertEqual(alpine, data["alpine"])
        self.assertEqual(text, build_runtime.manifest(r))

    def test_stale_manifest_fails_instead_of_passing(self):
        # packages.json is an artifact of the same build: the licenses page renders it and runtime-sources.py
        # decides from it which sources the GPL source pack must ship.
        self.commit()
        self.manifest.write_text('{\n "version": "3.21.9-deadbeef",\n "alpine": "3.21.9",\n "packages": []\n}\n',
                                 encoding="utf-8")
        code, out, err = self.check()
        self.assertEqual(1, code, out)
        self.assertIn("packages.json", err)
        self.assertIn("differs", err)
        self.assertNotIn("ok ", out)

    def test_manifest_with_one_package_missing_fails(self):
        self.commit()
        data = json.loads(self.manifest.read_text(encoding="utf-8"))
        data["packages"] = data["packages"][:1]
        self.manifest.write_text(json.dumps(data, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
        code, out, err = self.check()
        self.assertEqual(1, code, out)
        self.assertIn("packages.json", err)

    def test_absent_manifest_fails_instead_of_passing(self):
        self.commit(manifest=False)
        code, out, err = self.check()
        self.assertEqual(1, code, out)
        self.assertIn("packages.json", err)
        self.assertIn("missing", err)
        self.assertNotIn("ok ", out)

    def test_absent_runtime_asset_fails_instead_of_passing(self):
        # A partial or sparse checkout can lack the asset; skipping its comparison would print "ok" for it.
        self.commit(asset=False)
        code, out, err = self.check()
        self.assertEqual(1, code, out)
        self.assertIn("rootfs.tar.xz", err)
        self.assertIn("missing", err)
        self.assertNotIn("ok ", out)

    def test_absent_kotlin_names_the_file_rather_than_claiming_a_difference(self):
        self.commit(kotlin=False)
        code, _, err = self.check()
        self.assertEqual(1, code)
        self.assertIn("BundledRuntime.kt", err)
        self.assertIn("missing", err)
        self.assertNotIn("differs", err)

    def test_different_asset_fails(self):
        self.commit()
        self.asset.write_bytes(b"something else")
        code, out, err = self.check()
        self.assertEqual(1, code, out)
        self.assertIn("rootfs.tar.xz differs", err)


if __name__ == "__main__":
    unittest.main()
