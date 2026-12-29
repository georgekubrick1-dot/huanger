#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Original copyright attribution is preserved in the repository NOTICE.
"""Collect the corresponding source for every copyleft package in the bundled runtime (for the GPL source pack).

Usage:
  runtime-sources.py OUT_DIR [--only ORIGIN ...] [--cache DIR]

Reads app/src/main/assets/runtime/packages.json (written by build-runtime.py). For each package whose license names
GPL, LGPL or MPL, takes its Alpine build recipe at the exact aports commit recorded in the package
(APKBUILD and local patches), plus every upstream source file listed in the recipe's sha512sums, and checks each
file against that SHA-512. Writes OUT_DIR/<origin>-<version>/ and OUT_DIR/SOURCES.txt (file, SHA-512, where from).

The recipe comes from the aports mirror on GitHub; upstream files come from Alpine's distfiles mirror.
--cache DIR keeps what was downloaded for the next release: recipes by aports commit (immutable), upstream files by
their SHA-512 (re-checked on every use, a damaged file is fetched again).
"""

import argparse
import hashlib
import json
import os
import re
import sys
import urllib.error
import urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
MANIFEST = os.path.join(ROOT, "app", "src", "main", "assets", "runtime", "packages.json")
RECIPES = "https://raw.githubusercontent.com/alpinelinux/aports"
COPYLEFT = re.compile(r"\b(L?GPL|MPL)")


def get(url):
    with urllib.request.urlopen(url, timeout=300) as r:
        return r.read()


def _save(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + ".part"
    open(tmp, "wb").write(data)
    os.replace(tmp, path)


def recipe(url, key, cache=None, fetch=None):
    """APKBUILD at a pinned aports commit; [key] is commit/repo/origin, so a cached copy never goes stale."""
    f = os.path.join(cache, "aports", key, "APKBUILD") if cache else None
    if f and os.path.exists(f):
        return open(f, "rb").read()
    data = (fetch or get)(url)
    if f:
        _save(f, data)
    return data


def source(want, urls, cache=None, fetch=None):
    """(data, url) of the first url whose content has SHA-512 [want]; (None, None) if none. Cached by SHA-512."""
    f = os.path.join(cache, "sha512", want) if cache else None
    if f and os.path.exists(f) and os.path.exists(f + ".src"):
        data = open(f, "rb").read()
        if hashlib.sha512(data).hexdigest() == want:
            return data, open(f + ".src", encoding="utf-8").read().strip()
    for url in urls:
        try:
            data = (fetch or get)(url)
        except urllib.error.HTTPError:
            continue
        if hashlib.sha512(data).hexdigest() == want:
            if f:
                _save(f, data)
                _save(f + ".src", url.encode("utf-8"))
            return data, url
    return None, None


def sha512sums(apkbuild):
    m = re.search(r'^sha512sums="(.*?)"', apkbuild, re.S | re.M)
    if not m:
        sys.exit(f"runtime-sources: no sha512sums in APKBUILD")
    out = []
    for line in m.group(1).strip().splitlines():
        parts = line.split()
        if len(parts) == 2:
            out.append((parts[1], parts[0]))
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("out")
    ap.add_argument("--only", nargs="*")
    ap.add_argument("--cache")
    a = ap.parse_args()
    m = json.load(open(MANIFEST, encoding="utf-8"))
    branch = "v" + ".".join(m["alpine"].split(".")[:2])
    distfiles = f"https://distfiles.alpinelinux.org/distfiles/{branch}"
    recipes = {}
    for p in m["packages"]:
        if COPYLEFT.search(p["license"]):
            recipes.setdefault((p["repo"], p["origin"], p["commit"]), []).append(p)
    index = []
    for (repo, origin, commit), pkgs in sorted(recipes.items(), key=lambda kv: kv[0][1]):
        if a.only and origin not in a.only:
            continue
        version = pkgs[0]["version"]
        d = os.path.join(a.out, f"{origin}-{version}")
        os.makedirs(d, exist_ok=True)
        base = f"{RECIPES}/{commit}/{repo}/{origin}"
        apkbuild = recipe(f"{base}/APKBUILD", f"{commit}/{repo}/{origin}", a.cache)
        open(os.path.join(d, "APKBUILD"), "wb").write(apkbuild)
        index.append(f"{origin}-{version}/APKBUILD  {hashlib.sha512(apkbuild).hexdigest()}  {base}/APKBUILD")
        for name, want in sha512sums(apkbuild.decode()):
            data, src = source(want, (f"{base}/{name}", f"{distfiles}/{name}"), a.cache)
            if data is None:
                sys.exit(f"runtime-sources: {origin}: {name} not found with SHA-512 {want}")
            open(os.path.join(d, name), "wb").write(data)
            index.append(f"{origin}-{version}/{name}  {want}  {src}")
        names = ", ".join(sorted(f"{p['name']} {p['version']} ({p['license']})" for p in pkgs))
        index.append(f"# {origin}: aports {repo}/{origin} at {commit}; built packages: {names}")
        print(f"{origin}-{version}: ok")
    open(os.path.join(a.out, "SOURCES.txt"), "w", encoding="utf-8").write("\n".join(index) + "\n")


if __name__ == "__main__":
    main()
