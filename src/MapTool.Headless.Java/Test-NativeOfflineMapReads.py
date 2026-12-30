# SPDX-License-Identifier: AGPL-3.0-or-later

"""Qualify native scenario-scoped zone and token reads with an inert library."""

import base64
from hashlib import sha256
import io
import json
from pathlib import Path
import runpy
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.mapreads"
EMPTY = "Empty Hall"
FULL = "Populated Floor"
OUTSIDE = "Unrelated Room"
CAMPAIGN = "1234567890ABCDEF1234567890ABCDEF"
EMPTY_ID = "11111111111111111111111111111111"
FULL_ID = "22222222222222222222222222222222"
OUTSIDE_ID = "33333333333333333333333333333333"
CASES = ("positive", "missing", "wrong-session", "wrong-campaign", "unknown-guid", "unknown-name",
         "wrong-case", "unapproved-map", "unapproved-property", "result-limit", "expired", "mutation")


def fixture(case):
    bad_lookup = json.dumps('[r: getMapName("44444444444444444444444444444444")]')
    full_name = json.dumps(f'[r: getMapName("{FULL}")]')
    full_id = json.dumps(f'[r: getMapName("{FULL_ID}")]')
    operations = {
        "missing": f'MapTool.tokens.getMapTokens("{EMPTY}");',
        "unknown-guid": f'MTScript.evalMacro({bad_lookup});',
        "unknown-name": 'MapTool.tokens.getMapTokens("Unknown Hall");',
        "wrong-case": 'MapTool.tokens.getMapTokens("empty hall");',
        "unapproved-map": f'MapTool.tokens.getMapTokens("{OUTSIDE}");',
        "unapproved-property": f'MapTool.tokens.getMapTokens("{FULL}")[0].getProperty("Private");',
        "result-limit": f'MapTool.tokens.getMapTokens("{FULL}");',
        "mutation": f'MapTool.tokens.getMapTokens("{FULL}")[0].setProperty("Signal", "unexpected");',
    }
    body = operations.get(case, f'''
    const names = JSON.parse(MTScript.evalMacro('[r: getAllMapNames("json")]'));
    const ids = JSON.parse(MTScript.evalMacro('[r: getAllMapIDs("json")]'));
    const byName = MTScript.evalMacro({full_name});
    const byId = MTScript.evalMacro({full_id});
    const empty = Array.from(MapTool.tokens.getMapTokens("{EMPTY}"));
    const currentEmpty = Array.from(MapTool.tokens.getMapTokens());
    const full = Array.from(MapTool.tokens.getMapTokens("{FULL}"));
    globalThis.held = full[0];
    const tokens = full.map(token => ({{
      id: token.getId(), name: token.getName(), map: token.getMapName(),
      x: token.getX(), y: token.getY(), pc: token.isPC(),
      signal: token.getProperty("Signal"), raw: token.getRawProperty("Signal")
    }}));
    globalThis.observation = JSON.stringify({{names, ids, byName, byId, empty, currentEmpty, tokens}});
''')
    source = f'''
if (MTScript.getMTScriptCallingArgs()[0] === "install") {{
  MTScript.registerMacro("{NS}.inspect", () => {{
    {body}
    return 1;
  }});
}}
'''
    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                         {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    files = {
        "library.json": json.dumps(dict(name="Headless map read qualification", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)),
        "events.json": json.dumps(events, separators=(",", ":")),
        "library/public/first.js": source,
        "library/public/init.js": "1;\n",
        "library/mtscript/public/first.mts": f'[h: js.createNS("{NS}")]\n[h: js.evalURI("{NS}", "lib://{NS}/first.js", "install")]\n',
        "library/mtscript/public/init.mts": f'[h: assert(js.{NS}.inspect() == 1, "native map read failed", 0)]\n',
    }
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", allowZip64=False) as archive:
        for name, data in sorted(files.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data.encode("utf-8"))
    return out.getvalue()


def inspect(case, directory):
    stdout = (directory / "stdout.log").read_text(encoding="utf-8")
    stderr = (directory / "stderr.log").read_text(encoding="utf-8")
    assert "native disposal DISPOSED" in stderr
    denials = {
        "missing": "Offline map reads require reviewed scenario authority",
        "unknown-guid": "MapFunctions.childEvaluate(",
        "unknown-name": "unknown campaign map",
        "wrong-case": "unknown campaign map",
        "unapproved-map": "unapproved map or operation",
        "unapproved-property": "unapproved token property",
        "result-limit": "collection result-size limit",
        "mutation": "unsupported token handle operation",
    }
    # Native parser and scoped policy diagnostics use different reporting paths.
    if case in denials and case != "missing":
        assert denials[case] in stderr
    rows = [json.loads(line[9:]) for line in stdout.splitlines() if line.startswith("MAP_READ ")]
    assert len(rows) == 1 and rows[0]["case"] == case
    if case == "positive":
        snapshots = {}
        for phase in ("before", "after"):
            prefix = f"CAMPAIGN_{phase.upper()} "
            encoded = [line[len(prefix):] for line in stdout.splitlines() if line.startswith(prefix)]
            assert len(encoded) == 1
            snapshot = base64.b64decode(encoded[0], validate=True)
            assert sha256(snapshot).hexdigest().upper() == rows[0][f"campaign{phase.title()}"].upper()
            snapshots[phase] = snapshot
        assert snapshots["before"] == snapshots["after"]
        for phase, snapshot in snapshots.items():
            (directory / f"campaign-{phase}.pb").write_bytes(snapshot)
    (directory / "map-read.json").write_text(json.dumps(rows[0], indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    SUPERVISOR["main"](CASES, fixture, "OfflineMapReadProbe", __doc__, namespace=NS, inspect=inspect)
