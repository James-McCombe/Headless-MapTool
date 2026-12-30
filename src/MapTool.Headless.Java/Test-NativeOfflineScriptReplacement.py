# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify native offline registration repeats and replacements with reviewed inert bytes."""
import io
import json
from pathlib import Path
import runpy
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.replace"
FOREIGN = "org.headless.unrelated"
CASES = ("replace", "same-context", "missing-context", "missing-js", "missing-mt", "wrong-target",
         "wrong-phase", "wrong-source", "wrong-context", "unrelated-context", "unrelated-js",
         "unrelated-mt", "wrong-library", "wrong-session", "expired", "replay")


def definition(alias=NS, target="init"):
    return f'[h: defineFunction("{alias}.mtsvalue", "{target}@lib:{NS}")]\n'


def context(name=NS):
    return f'[h: js.createNS("{name}")]\n'


def evaluate(name=NS, source="init"):
    return f'[h: js.evalURI("{name}", "lib://{NS}/{source}.js", "named-install")]\n'


def javascript(alias, generation):
    return (f'if (MTScript.getMTScriptCallingArgs()[0] === "named-install") {{\n'
            f'  MTScript.registerMacro("{alias}.jsvalue", () => {generation * 10}'
            ' + Number(MTScript.getVariable("phaseProof")));\n'
            f'  globalThis.fixtureGeneration = {generation};\n'
            '}\n')


def fixture(case):
    first = (context() + evaluate(source="first") + definition()
             + '[h: phaseProof = 1]\n'
             + f'[h: assert({NS}.mtsvalue(1) == 7, "Initial native MTScript result differs")]\n'
             + f'[h: assert(js.{NS}.jsvalue() == 11, "Initial native JavaScript result differs")]\n')
    if case == "wrong-phase":
        first += definition()
    later = definition(FOREIGN if case == "unrelated-mt" else NS, "first" if case == "wrong-target" else "init")
    if case != "same-context":
        later += context(FOREIGN if case == "unrelated-context" else NS)
    if case == "wrong-context":
        later += context(NS + ".other")
    later += evaluate(NS + ".other" if case == "wrong-context" else NS,
                      "first" if case == "wrong-source" else "init")
    later += ('[h: phaseProof = 2]\n'
              + f'[h: assert({NS}.mtsvalue(2) == 7, "Repeated native MTScript result differs")]\n'
              + f'[h: assert(js.{NS}.jsvalue() == 22, "Replacement native JavaScript result differs")]\n')
    if case == "replay":
        later += evaluate()

    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                          {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    entries = {
        "library.json": (json.dumps(dict(name="Headless script replacement qualification", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)) + "\n").encode(),
        "events.json": (json.dumps(events, separators=(",", ":")) + "\n").encode(),
        "library/public/first.js": javascript(NS, 1).encode(),
        "library/public/init.js": javascript(FOREIGN if case == "unrelated-js" else NS, 2).encode(),
        "library/mtscript/public/first.mts": first.encode(),
        "library/mtscript/public/init.mts": ('[if(macro.args != ""), code:{ [r: 7] };{\n' + later + '}]\n').encode(),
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
    SUPERVISOR["main"](CASES, fixture, "OfflineScriptReplacementProbe", __doc__)
