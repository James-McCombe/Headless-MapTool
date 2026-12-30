# SPDX-License-Identifier: AGPL-3.0-or-later
from pathlib import Path
import io
import json
import runpy
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.linked"
CASES = ("reuse", "replace", "missing", "wrong-campaign", "wrong-session", "wrong-library",
         "digest", "missing-resource", "external", "context", "registration", "wrong-phase",
         "expired", "replay", "nested", "budget", "missing-envelope",
         "counted-eval", "counted-overrun", "counted-incomplete")


def fixture(case):
    uri = {"external": "file:///unapproved-linked.js", "missing-resource": f"lib://{NS}/other.js"}.get(
        case, f"lib://{NS}/init.js")
    load = json.dumps(f'[h: js.evalURI("{NS}", "{uri}", "helper")]')
    times_first = json.dumps(f"[r: {NS}.times(3)]")
    times_later = json.dumps(f"[r: {NS}.{'forbidden' if case == 'nested' else 'times'}(7)]")
    alias = f"{NS}.{'unexpected' if case == 'registration' else 'entry'}"
    repeats = {"counted-eval": 2, "counted-overrun": 3, "counted-incomplete": 1}.get(case, 0)
    counted = f"""
    if (stage === 1) {{
      for (let i = 0; i < {repeats}; i++) {{
        const result = Number(MTScript.evalMacro("[r: 6 * 7]"));
        if (result !== 42) MTScript.raiseError("counted result differs");
      }}
    }}""" if repeats else ""
    first_js = f'''
if (MTScript.getMTScriptCallingArgs()[0] === "install") {{
  globalThis.linkedHelper = () => Number(MTScript.getVariable("phaseProof")) + Number(MTScript.evalMacro({times_first}));
  MTScript.registerMacro("{alias}", (stage, increment) => {{
    const before = Number(MTScript.getVariable("phaseProof"));{counted}
    if (stage === 2) MTScript.evalMacro({load});
    const result = before + Number(linkedHelper()) + increment;
    if (Number(MTScript.getVariable("phaseProof")) !== before) MTScript.raiseError("linked resolver changed");
    globalThis["proof" + stage] = result;
    return result;
  }});
}}
'''
    later_js = f'''
if (MTScript.getMTScriptCallingArgs()[0] === "helper") {{
  globalThis.linkedHelper = () => Number(MTScript.getVariable("phaseProof")) + Number(MTScript.evalMacro({times_later}));
  globalThis.nestedResource = "second-linked-resource";
}}
'''
    create = f'[h: js.createNS("{NS}")]\n'
    install = f'[h: js.evalURI("{NS}", "lib://{NS}/first.js", "install")]\n'
    first = (create.replace(NS, NS + ".unapproved") if case == "context" else create) + install
    first += f'''[h: defineFunction("{NS}.times", "init@lib:{NS}", 0, 1)]
[h: phaseProof = 13]
[h: firstProof = js.{NS}.entry(1, 5)]
[h: assert(firstProof == 37, "first resolver result differs", 0)]
'''
    if case == "replay":
        first += f'[h: firstProof = js.{NS}.entry(1, 5)]\n'
    later = (create + install if case == "replace" else "") + f'''[h: phaseProof = 29]
[h: defineFunction("{NS}.poison", "init@lib:{NS}", 0, 1)]
[h: {NS}.poison("poison")]
[h: laterProof = js.{NS}.entry(2, 5)]
[h: assert(laterProof == 77 && phaseProof == 29, "later resolver result differs", 0)]
'''
    init = '''[if(macro.args != ""), code:{
[h: argument = arg(0)]
[if(argument == "poison"), code:{
[h: phaseProof = -200]
[h: js.listNS()]
[r: 0]
};{
[r: argument * 2]
}]
};{
''' + later + '}]\n'
    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                         {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    files = {
        "library.json": json.dumps(dict(name="Headless linked resolver qualification", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)) + "\n",
        "events.json": json.dumps(events, separators=(",", ":")),
        "library/public/first.js": first_js,
        "library/public/init.js": later_js,
        "library/mtscript/public/first.mts": first,
        "library/mtscript/public/init.mts": init,
    }
    result = io.BytesIO()
    with zipfile.ZipFile(result, "w", allowZip64=False) as archive:
        for name, data in sorted(files.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data.encode("utf-8"))
    return result.getvalue()


def inspect(case, directory):
    stdout = (directory / "stdout.log").read_text(encoding="utf-8")
    stderr = (directory / "stderr.log").read_text(encoding="utf-8")
    assert "native disposal DISPOSED" in stderr
    if case == "budget":
        assert "java.lang.IllegalStateException: Unapproved offline initialization effect: linked resource byte budget" in stderr
        assert "ScopedInitializationScripts.linkedSource(" in stderr
        assert "MacroJavaScriptBridge.evaluateWithResolver(" in stderr
    output = [json.loads(line[7:]) for line in stdout.splitlines() if line.startswith("LINKED ")]
    assert len(output) == 1 and output[0]["case"] == case
    if case in {"counted-eval", "counted-overrun", "counted-incomplete"}:
        observed = sum(s == {"phase": "onFirstInit MTScript", "kind": "EVAL", "target": "[r: 6 * 7]"}
                       for s in output[0]["steps"])
        assert observed == (1 if case == "counted-incomplete" else 2)
        denial = {"counted-overrun": "linked EVAL step",
                  "counted-incomplete": "required linked script steps incomplete"}.get(case)
        if denial:
            assert f"Unapproved offline initialization effect: {denial}" in stderr
    (directory / "linked.json").write_text(json.dumps(output[0], indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    SUPERVISOR["main"](CASES, fixture, "OfflineLinkedResolverProbe", __doc__, namespace=NS, inspect=inspect)
