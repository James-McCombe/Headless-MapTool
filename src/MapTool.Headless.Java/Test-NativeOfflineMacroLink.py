# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify reviewed native macro-link delivery in guarded offline initialization."""
import io
import json
from pathlib import Path
import runpy
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.macrolink"
CASES = ("all-local", "deferred-self", "missing", "wrong-target", "wrong-arguments",
         "wrong-phase", "wrong-library", "malformed", "token", "recipient", "duplicate",
         "deadline", "shutdown", "failure", "missing-required")


def fixture(case):
    args = "different" if case == "wrong-arguments" else "reviewed +& / two"
    macro = '"other@" + getMacroLocation()' if case == "wrong-target" else '"first@" + getMacroLocation()'
    token = "selected" if case == "token" else "Impersonated"
    link = f'macroLinkText({macro}, "none", "{args}", "{token}")'
    if case == "malformed":
        link = f'"macro://first@lib:{NS}/none/Impersonated?%ZZ"'
    recipient = "all" if case == "all-local" else "not-self" if case == "recipient" else "self"
    defer = 0 if case == "all-local" else 1
    dispatch = f'[h: link = {link}]\n[h: execLink(link, {defer}, "{recipient}")]\n'
    first = dispatch
    later = ""
    if case == "all-local":
        first = (f'[h: defineFunction("{NS}.work", "init@lib:{NS}")]\n'
                 f'[h: execFunction("{NS}.work", \'["parent"]\', 1, "self")]\n')
        later = '[if(macro.args != ""), code:{\n' + dispatch + '};{}]\n'
    if case == "duplicate":
        first += dispatch
    if case == "missing-required":
        first = "[h: inert = 1]\n"
    target = """[h: assert(macro.args == "reviewed +& / two", "Decoded link payload changed", 0)]
[h: proof = 21 * 2]
[frame5("Link result", "title=Native link result;width=400;height=240"), code:{
<h1>Native link result</h1><p>Result: [r: proof]</p><p>Payload: [r: macro.args]</p>
}]
"""
    if case == "failure":
        target = '[h: execLinkFixtureMissingFunction()]\n'
    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                          {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    entries = {
        "library.json": json.dumps(dict(name="Headless local macro-link qualification", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)) + "\n",
        "events.json": json.dumps(events, separators=(",", ":")),
        "library/public/first.js": "1;\n",
        "library/public/init.js": "1;\n",
        "library/mtscript/public/first.mts": '[if(macro.args != ""), code:{\n' + target + '};{\n' + first + '}]\n',
        "library/mtscript/public/init.mts": later or "[h: inert = 1]\n",
    }
    result = io.BytesIO()
    with zipfile.ZipFile(result, "w", allowZip64=False) as archive:
        for name, data in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data.encode("utf-8"))
    return result.getvalue()


def inspect(case, directory):
    out = (directory / "stdout.log").read_text(encoding="utf-8")
    err = (directory / "stderr.log").read_text(encoding="utf-8")
    trace = (directory / "class-init.log").read_text(encoding="utf-8").splitlines()
    graphical = ("HTMLFrame", "HTMLDialog", "HTMLFrameFactory$Listener", "HTMLJFXPanel",
                 "HTMLOverlayPanel", "WebView", "WebEngine")
    assert not any("Initializing " in line and any(f"/{name}'" in line for name in graphical)
                   for line in trace), "Graphical delivery class initialized"
    if case in ("malformed", "token"):
        assert "MacroLinkFunction.dispatchOfflineLink(" in err
    if case == "failure":
        assert ("net.rptools.parser.function.EvaluationException\n"
                "  at net.rptools.parser.EvaluationTreeParser.evaluate(") in err
        assert "at net.rptools.maptool.client.MapToolLineParser.runMacroBlock(" in err
    captures = [json.loads(line[8:]) for line in out.splitlines() if line.startswith("CAPTURE ")]
    deliveries = [json.loads(line[9:]) for line in out.splitlines() if line.startswith("DELIVERY ")]
    expected = int(case in {"all-local", "deferred-self"})
    assert len(captures) == len(deliveries) == expected
    if expected:
        capture = captures[0]
        html = capture.pop("html")
        assert "<h1>Native link result</h1>" in html and "<p>Result: 42</p>" in html
        assert "<p>Payload: reviewed +&amp; / two</p>" in html
        (directory / "presentation.html").write_bytes(html.encode("utf-8"))
        evidence = {"capture": capture, "delivery": deliveries[0]}
        (directory / "result.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    SUPERVISOR["main"](CASES, fixture, "OfflineMacroLinkProbe", __doc__, namespace=NS, inspect=inspect)
