# SPDX-License-Identifier: AGPL-3.0-or-later
"""Exercise native bulk datastore initialization with a bounded synthetic workload."""
import ctypes
from ctypes import wintypes
import io
import json
from pathlib import Path
import runpy
import threading
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.bulk"
CASES = ("positive", "partial", "missing", "wrong-campaign", "wrong-session", "wrong-library",
         "resource", "resource-identity", "resource-limit", "property", "write-limit", "aggregate",
         "oversize", "expired", "replay", "unrelated", "incomplete", "top-level-array",
         "scenario-success", "scenario-partial", "scenario-outside", "scenario-incomplete", "scenario-target")
LIBRARY = f'"Lib:{NS}"'
FIRST = [{"base": "雪", "nested": {"items": [1, "002", True, None]}},
         {"dark": {"accent": "紫"}}, {"enabled": ["starter", "homebrew"]}, "x"]
LATER = [{"added": "élan"}, {"light": {"accent": "blue"}},
         {"enabled": ["replacement-default"]}, "y"]


def statement(key, expression):
    return f'[h: setLibProperty("{key}", {expression}, {LIBRARY})]\n'


def seed(path):
    return f'[h: seed = data.getStaticData("{NS}", "public/{path}.js")]\n'


def bulk(key, size):
    return statement(key, "'{\"payload\":\"' + substring(filler, 0, " + str(size) + ") + '\"}'")


def fixture(case):
    first = seed("init" if case == "resource" else "first")
    source = 'json.get(seed, 0)'
    if case == "top-level-array":
        source = '\'[1,2]\''
    first += statement("unapproved" if case == "property" else "glossary", source)
    if case == "replay":
        first += statement("glossary", source)
    if case == "unrelated":
        first += '[h: data.setData("addon:", "org.headless.unrelated", "sentinel", "changed")]\n'
    first += statement("themes", "json.get(seed, 1)")
    first += statement("enabledSources", "json.get(seed, 2)")
    first += statement("count", "42")
    first += statement("ratio", "1.25")
    first += '[h: filler = json.get(seed, 3)]\n'
    first += f'[h, count({25 if case == "positive" else 7}): filler = filler + filler]\n'
    first += bulk("bulkA", 32_526_000 if case == "positive" else 128)

    later = seed("init")
    later += statement("glossary", f'json.merge(getLibProperty("glossary", {LIBRARY}), json.get(seed, 0))')
    if case in {"partial", "scenario-partial"}:
        later += '[h: bulkFixtureIntentionallyMissingFunction()]\n'
    later += statement("themes", f'json.merge(getLibProperty("themes", {LIBRARY}), json.get(seed, 1))')
    later += f'[h: assert(json.contains(json.get(getLibProperty("enabledSources", {LIBRARY}), "enabled"), "homebrew"), "selection lost", 0)]\n'
    later += '[h: filler = json.get(seed, 3)]\n'
    later += f'[h, count({24 if case == "positive" else 7}): filler = filler + filler]\n'
    later += bulk("bulkB", 11_567_000 if case == "positive" else 128)
    later += bulk("bulkC", 11_567_000 if case == "positive" else 128)
    if case != "incomplete":
        later += statement("completion", '"both-phases"')
    if case in {"scenario-success", "scenario-outside"}:
        name = "Outside scenario" if case == "scenario-outside" else "Reviewed scenario"
        later += f'[frame5("{name}"), code:{{<p>Scenario complete</p>}}]\n'


    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                         {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    entries = {
        "library.json": json.dumps({"name": "Headless bulk datastore qualification", "namespace": NS,
                                    "version": "1.0.0", "allowsUriAccess": False}, separators=(",", ":")),
        "events.json": json.dumps(events, separators=(",", ":")),
        "library/public/first.js": json.dumps(FIRST, ensure_ascii=False, separators=(",", ":")),
        "library/public/init.js": json.dumps(LATER, ensure_ascii=False, separators=(",", ":")),
        "library/mtscript/public/first.mts": first,
        "library/mtscript/public/init.mts": later,
    }
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", allowZip64=False) as archive:
        for name, content in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, content.encode("utf-8"))
    return out.getvalue()


class MemoryCounters(ctypes.Structure):
    _fields_ = [("cb", wintypes.DWORD), ("page_faults", wintypes.DWORD)] + [
        (name, ctypes.c_size_t) for name in ("peak_working_set", "working_set", "peak_paged_pool", "paged_pool",
                                             "peak_nonpaged_pool", "nonpaged_pool", "pagefile", "peak_pagefile")]


def monitor(process):
    get_info = ctypes.WinDLL("psapi", use_last_error=True).GetProcessMemoryInfo
    get_info.argtypes = (wintypes.HANDLE, ctypes.POINTER(MemoryCounters), wintypes.DWORD)
    get_info.restype = wintypes.BOOL
    stop = threading.Event()
    peaks = []

    def observe():
        while not stop.is_set():
            values = MemoryCounters()
            values.cb = ctypes.sizeof(values)
            if get_info(int(process._handle), ctypes.byref(values), values.cb):
                peaks.append(values.peak_working_set)
            stop.wait(0.05)

    tracker = threading.Thread(target=observe, daemon=True)
    tracker.start()

    def collect():
        stop.set()
        tracker.join()
        return {"peakWorkingSetBytes": max(peaks, default=0), "workingSetSamples": len(peaks)}

    return collect


def inspect(case, run):
    status = json.loads((run / "process.json").read_text(encoding="utf-8"))
    assert 0 < status["peakWorkingSetBytes"] <= 1024 ** 3
    lines = (run / "stdout.log").read_text(encoding="utf-8").splitlines()
    result = next(json.loads(line.removeprefix("BULK ")) for line in lines if line.startswith("BULK "))
    if case == "positive":
        assert result["writeBytes"] >= 55_660_000
        assert result["retainedBytes"] >= 55_660_000
        assert result["writes"] == 11
    result["peakWorkingSetBytes"] = status["peakWorkingSetBytes"]
    with zipfile.ZipFile(run / "reviewed.mtlib") as archive:
        result["archiveUncompressedBytes"] = sum(entry.file_size for entry in archive.infolist())
    (run / "datastore.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    SUPERVISOR["main"](CASES, fixture, "OfflineBulkDatastoreProbe", __doc__, namespace=NS, inspect=inspect,
                       jvm_options=("-Xmx512m",), monitor=monitor)
