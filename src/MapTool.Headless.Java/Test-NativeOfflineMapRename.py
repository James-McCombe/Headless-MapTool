# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify setMapName on one existing native zone in a guarded offline campaign."""
import io
import json
from pathlib import Path
import runpy
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.maprename"
DESTINATION = "Headless Rename Fixture"
UNGRANTED = {
    "offline-visibility": "setMapVisible(0, zoneId)",
    "offline-display-name": 'setMapDisplayName(zoneId, "Unapproved display")',
    "offline-vision": 'setMapVision("night")',
}
CASES = (*UNGRANTED, "positive", "by-guid", "blank", "missing-rename-grant", "wrong-campaign", "wrong-zone",
         "unapproved-name", "unknown-target", "expired", "replay")


def fixture(case):
    requested = {"blank": "", "unapproved-name": "Unapproved Rename"}.get(case, DESTINATION)
    target = {"by-guid": "zoneId", "unknown-target": '"grasslands"'}.get(case, '"Grasslands"')
    name = json.dumps(requested)
    first = (
        '[h: zoneId = getMapIDs("Grasslands")]\n'
        '[h: assert(zoneId != "", "Original native map missing")]\n'
        f'[h: actual = setMapName({target}, {name})]\n'
        f'[h: assert(actual == {name}, "setMapName returned a different name")]\n'
        f'[h: assert(getMapIDs({name}) == zoneId, "New name does not resolve to the original zone")]\n'
        '[h: assert(getMapIDs("Grasslands") == "", "Old name still resolves")]\n'
        f'[h: assert(getMapDisplayName(zoneId) == {name}, "GUID lookup returned the old name")]\n'
    )
    if case in UNGRANTED:
        first = '[h: zoneId = getMapIDs("Grasslands")]\n' + f'[h: {UNGRANTED[case]}]\n'
    if case == "replay":
        first += f'[h: setMapName(zoneId, {name})]\n'

    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                          {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    entries = {
        "library.json": (json.dumps(dict(name="Headless map rename qualification", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)) + "\n").encode(),
        "events.json": (json.dumps(events, separators=(",", ":")) + "\n").encode(),
        "library/public/first.js": b"1;\n",
        "library/public/init.js": b"1;\n",
        "library/mtscript/public/first.mts": first.encode(),
        "library/mtscript/public/init.mts": b"[h: 1]\n",
    }
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", allowZip64=False) as archive:
        for archive_name, data in sorted(entries.items()):
            entry = zipfile.ZipInfo(archive_name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data)
    return output.getvalue()


if __name__ == "__main__":
    SUPERVISOR["main"](CASES, fixture, "OfflineMapRenameProbe", __doc__)
