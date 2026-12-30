# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify native JSON arrays and ordered writes in bounded offline scenarios."""
import io
import json
from pathlib import Path
import runpy
import zipfile

MODULE = Path(__file__).resolve().parent
BULK = runpy.run_path(str(MODULE / "Test-NativeOfflineBulkDatastore.py"))
NS = "org.headless.ordered"
LIBRARY = f'"Lib:{NS}"'
CASES = ("positive", "partial", "missing", "wrong-campaign", "wrong-session", "wrong-library",
         "wrong-phase", "resource", "wrong-type", "wrong-default", "wrong-restore", "out-of-order",
         "extra", "after-sequence", "wrong-property", "expired", "replay", "incomplete")

FIRST = [["starter", "雪", "002"], [{"id": "é", "mix": [1, "1", 2.5, True, None], "empty": []},
                                    {"id": "second"}], [],
         {"a": {"items": [1, "1", []]}}, {"a": {"accent": "紫"}}]
LATER = [["framework-default"], {"b": "élan"}, {"b": {"accent": "blue"}}, ["wrong-selection"]]


def assign(key, expression):
    return f'[h: setLibProperty("{key}", {expression}, {LIBRARY})]\n'


def static(path):
    return f'[h: seed = data.getStaticData("{NS}", "public/{path}.js")]\n'


def fixture(case):
    first = static("init" if case == "resource" else "first")
    first += assign("strings", "json.get(seed, 3)" if case == "wrong-type" else "json.get(seed, 0)")
    for key, index in (("objects", 1), ("empty", 2), ("enabledSources", 0), ("glossary", 3), ("themes", 4)):
        first += assign(key, f"json.get(seed, {index})")
    later = static("init")
    later += f'[h: saved = getLibProperty("enabledSources", {LIBRARY})]\n'
    later += assign("other" if case == "wrong-property" else "enabledSources",
                    "saved" if case == "wrong-default" else "json.get(seed, 0)")
    if case == "partial":
        later += '[h: assert(0, "reviewed stop between ordered writes", 0)]\n'
    if case == "out-of-order":
        later += assign("completion", '"both-phases"')
    if case != "incomplete":
        restore = {"replay": "json.get(seed, 0)", "wrong-restore": "json.get(seed, 3)"}.get(case, "saved")
        later += assign("enabledSources", restore)
    if case == "extra":
        later += assign("enabledSources", "saved")
    if case != "incomplete":
        for key, index in (("glossary", 1), ("themes", 2)):
            later += assign(key, f'json.merge(getLibProperty("{key}", {LIBRARY}), json.get(seed, {index}))')
        later += assign("completion", '"both-phases"')
        if case == "after-sequence":
            later += assign("enabledSources", "saved")

    def compact(value):
        return json.dumps(value, ensure_ascii=False, separators=(",", ":"))

    entries = {
        "library.json": compact({"name": "Headless ordered datastore qualification", "namespace": NS,
                                 "version": "1.0.0", "allowsUriAccess": False}),
        "events.json": compact({"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                                           {"name": "onInit", "js": "public/init.js", "mts": "init"}]}),
        "library/public/first.js": compact(FIRST),
        "library/public/init.js": compact(LATER),
        "library/mtscript/public/first.mts": first,
        "library/mtscript/public/init.mts": later,
    }
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", allowZip64=False) as archive:
        for name, contents in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, contents.encode("utf-8"))
    return out.getvalue()


def inspect(case, run):
    process = json.loads((run / "process.json").read_text(encoding="utf-8"))
    assert 0 < process["peakWorkingSetBytes"] <= 1024 ** 3
    rows = [json.loads(line.removeprefix("ORDERED ")) for line in
            (run / "stdout.log").read_text(encoding="utf-8").splitlines() if line.startswith("ORDERED ")]
    assert len(rows) == 1 and rows[0]["case"] == case
    row = rows[0]
    assert row["finalNamespaceRemoved"]
    if case in {"positive", "partial"}:
        snapshot = row["snapshot"]
        assert snapshot["values"]["strings"] == FIRST[0]
        assert snapshot["values"]["objects"] == FIRST[1]
        assert snapshot["values"]["empty"] == FIRST[2]
        assert snapshot["types"]["strings"] == snapshot["types"]["objects"] == snapshot["types"]["empty"] == "JSON_ARRAY"
        assert snapshot["values"]["enabledSources"] == (FIRST[0] if case == "positive" else LATER[0])
        assert ("completion" in snapshot["values"]) == (case == "positive")
    denials = {
        "wrong-phase": "unexpected ordered property or phase",
        "resource": "unapproved resource",
        "wrong-type": "unexpected converted property type",
        "wrong-default": "ordered property input mismatch",
        "wrong-restore": "ordered property input mismatch",
        "out-of-order": "unexpected ordered property or phase",
        "extra": "unexpected ordered property or phase",
        "after-sequence": "ordered property writes already complete",
        "wrong-property": "unexpected ordered property or phase",
        "replay": "ordered property input mismatch",
        "incomplete": "required initialization effects are incomplete",
    }
    stderr = (run / "stderr.log").read_text(encoding="utf-8")
    if case in denials:
        assert "Offline bulk initialization: " + denials[case] in stderr
        assert "OfflineBulkInitialization.deny(" in stderr
    if case == "missing":
        assert "OfflineLibraryActivation.requireMarkerAccess(" in stderr
    if case == "partial":
        assert "AssertFunction.childEvaluate(" in stderr
    row["peakWorkingSetBytes"] = process["peakWorkingSetBytes"]
    (run / "datastore.json").write_text(json.dumps(row, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    BULK["SUPERVISOR"]["main"](CASES, fixture, "OfflineOrderedDatastoreProbe", __doc__, namespace=NS,
                               inspect=inspect, jvm_options=("-Xmx512m",), monitor=BULK["monitor"])
