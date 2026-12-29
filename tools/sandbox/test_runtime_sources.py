"""Tests for the download cache of runtime-sources.py (GPL source pack); downloads are faked, nothing goes online.

Run: python3 -m unittest discover -s tools/sandbox -p 'test_*.py'
"""

import hashlib
import importlib.util
import os
from pathlib import Path
import tempfile
import unittest
import urllib.error

SCRIPT = Path(__file__).with_name("runtime-sources.py")
spec = importlib.util.spec_from_file_location("runtime_sources", SCRIPT)
runtime_sources = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runtime_sources)

GOOD = b"upstream tarball"
WANT = hashlib.sha512(GOOD).hexdigest()


class FakeNet:
    def __init__(self, pages):
        self.pages, self.calls = pages, []

    def __call__(self, url):
        self.calls.append(url)
        if url not in self.pages:
            raise urllib.error.HTTPError(url, 404, "not found", None, None)
        return self.pages[url]


class SourceCacheTest(unittest.TestCase):
    """A release after the first reuses verified downloads; a wrong or damaged file is never used."""

    def test_second_run_reads_cache_and_keeps_origin(self):
        with tempfile.TemporaryDirectory() as cache:
            net = FakeNet({"https://aports/x.tar.gz": b"other", "https://distfiles/x.tar.gz": GOOD})
            urls = ("https://aports/x.tar.gz", "https://distfiles/x.tar.gz")
            self.assertEqual(runtime_sources.source(WANT, urls, cache, net), (GOOD, "https://distfiles/x.tar.gz"))
            self.assertEqual(len(net.calls), 2)
            again = FakeNet({})
            self.assertEqual(runtime_sources.source(WANT, urls, cache, again), (GOOD, "https://distfiles/x.tar.gz"))
            self.assertEqual(again.calls, [])

    def test_damaged_cache_is_fetched_again(self):
        with tempfile.TemporaryDirectory() as cache:
            os.makedirs(os.path.join(cache, "sha512"))
            open(os.path.join(cache, "sha512", WANT), "wb").write(b"truncated")
            open(os.path.join(cache, "sha512", WANT + ".src"), "w").write("https://old")
            net = FakeNet({"https://distfiles/x.tar.gz": GOOD})
            self.assertEqual(runtime_sources.source(WANT, ("https://distfiles/x.tar.gz",), cache, net), (GOOD, "https://distfiles/x.tar.gz"))
            self.assertEqual(open(os.path.join(cache, "sha512", WANT), "rb").read(), GOOD)

    def test_no_match_is_not_cached(self):
        with tempfile.TemporaryDirectory() as cache:
            net = FakeNet({"https://distfiles/x.tar.gz": b"tampered"})
            self.assertEqual(runtime_sources.source(WANT, ("https://distfiles/x.tar.gz",), cache, net), (None, None))
            self.assertFalse(os.path.exists(os.path.join(cache, "sha512", WANT)))

    def test_without_cache_fetches_every_time(self):
        net = FakeNet({"https://distfiles/x.tar.gz": GOOD})
        runtime_sources.source(WANT, ("https://distfiles/x.tar.gz",), None, net)
        runtime_sources.source(WANT, ("https://distfiles/x.tar.gz",), None, net)
        self.assertEqual(len(net.calls), 2)

    def test_recipe_cached_by_commit(self):
        with tempfile.TemporaryDirectory() as cache:
            net = FakeNet({"https://raw/abc/main/musl/APKBUILD": b"pkgname=musl"})
            key = "abc/main/musl"
            self.assertEqual(runtime_sources.recipe("https://raw/abc/main/musl/APKBUILD", key, cache, net), b"pkgname=musl")
            self.assertEqual(runtime_sources.recipe("https://raw/abc/main/musl/APKBUILD", key, cache, FakeNet({})), b"pkgname=musl")
            self.assertEqual(len(net.calls), 1)


if __name__ == "__main__":
    unittest.main()
