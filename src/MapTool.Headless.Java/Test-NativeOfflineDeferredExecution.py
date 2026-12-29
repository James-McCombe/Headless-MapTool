# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify deferred self execution through the native parser in guarded offline JVMs."""
import io
import json
from pathlib import Path
import runpy
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.deferred"
CALL = '[h: execFunction("org.headless.deferred.work", \'["reviewed"]\', 1, "self")]'
DEFINE = '[h: defineFunction("org.headless.deferred.work", "init@lib:org.headless.deferred")]'
RETURNED = '[h: defineFunction("org.headless.deferred.returned", "init@lib:org.headless.deferred")]'
CASES = {
    "positive": CALL,
    "missing-deferred-grant": CALL,
    "target": CALL.replace('"self"', '"all"'),
    "arguments": CALL.replace('"reviewed"', '"different"'),
    "duplicate": CALL + "\n" + CALL,
    "deadline": CALL,
    "shutdown": CALL,
    "failure": CALL,
    "nested": CALL,
    "missing-required": "",
}


def fixture(case):
    body = {
        "failure": '[h: assert(0, "reviewed deferred failure")]',
        "nested": CALL,
    }.get(case, "[r: 42]")
    worker = '[if(macro.args != ""), code:{\n' + body + "\n};{}]\n"
    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                          {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    entries = {
        "library.json": (json.dumps(dict(name="Headless deferred qualification", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)) + "\n").encode(),
        "events.json": (json.dumps(events, separators=(",", ":")) + "\n").encode(),
        "library/public/first.js": b"1;\n",
        "library/public/init.js": b"1;\n",
        "library/mtscript/public/first.mts": (DEFINE + "\n" + CASES[case] + "\n" + RETURNED + "\n").encode(),
        "library/mtscript/public/init.mts": worker.encode(),
    }
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", allowZip64=False) as archive:
        for name, data in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data)
    return output.getvalue()


if __name__ == "__main__":
    SUPERVISOR["main"](CASES, fixture, "OfflineDeferredExecutionProbe", __doc__)
