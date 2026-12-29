#!/usr/bin/env python3
"""Check fixed Android/RN analytics action IDs against the API. Run from the app repo."""
import re
import sys
from pathlib import Path

app = Path(__file__).resolve().parents[1]
api = Path(sys.argv[1]) if len(sys.argv) == 2 else None
if api is None or not api.is_file():
    raise SystemExit('usage: python3 tools/check-ui-event-contract.py <api client-ui-events.ts>')


def ids(path, pattern):
    return set(re.findall(pattern, path.read_text(encoding='utf-8')))


def check(label, expected, actual):
    for name in sorted(expected - actual):
        print(f'{label}: missing {name}')
    for name in sorted(actual - expected):
        print(f'{label}: not allowlisted in Android: {name}')
    return bool(expected) and expected == actual


rn_pattern = r"['\"](action\.rn\.[a-z0-9_]+)['\"]"
# Explicit Compose action IDs only; generated action.tab/system IDs are independent.
compose_pattern = r"['\"](action\.(?!rn\.|tab\.|system\.)[a-z0-9_]+\.[a-z0-9_]+)['\"]"
kt = app / 'app/src/main/java/ai/xianhuang/agent/account/ClientTelemetry.kt'
native = ids(kt, rn_pattern)
compose = ids(kt, compose_pattern)
types = ids(app / 'rn/src/bridge/host.ts', rn_pattern)
call_sites = set().union(*(ids(p, rn_pattern) for p in (app / 'rn/src').rglob('*.tsx')))
checks = [
    check('RN type', native, types),
    check('RN API', native, ids(api, rn_pattern)),
    check('RN call sites', native, call_sites),
    check('Compose API', compose, ids(api, compose_pattern)),
]
if not all(checks):
    raise SystemExit(1)
print(f'{len(native)} RN and {len(compose)} explicit Compose action IDs match the API contract (not a coverage check).')
