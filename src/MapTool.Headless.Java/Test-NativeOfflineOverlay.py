# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify native JavaScript-to-MTScript overlay capture under the offline guard."""
from html.parser import HTMLParser
import io
import json
from pathlib import Path
import runpy
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.overlay"
NAME = "Inert Party"
CASES = ("overlay", "defaults", "missing", "wrong-name", "wrong-zorder", "wrong-lock", "wrong-value",
         "wrong-macro", "url", "replay", "oversize", "exact-location", "wrong-location")


def fixture(case):
    name = "Unapproved party" if case == "wrong-name" else NAME
    order = 8 if case == "wrong-zorder" else 7
    locked = 0 if case == "wrong-lock" else 1
    value = "other" if case == "wrong-value" else "reviewed"
    options = "" if case == "defaults" else f', "zorder={order};locked={locked};value={value}"'
    script = f'[overlay("{name}"{options}), code: {{[r: overlayHtml]}}]'
    if case == "url":
        script = f'[h: html.overlay("{NAME}", "https://example.invalid/overlay.html")]'
    html = ("'<section style=\"position: absolute; left: 12px\"><h2>Inert party</h2>'"
            " + '<p id=\"proof\">' + proof + '</p></section>'")
    if case == "oversize":
        html = "'<p>' + 'x'.repeat(270000) + '</p>'"
    js = [
        'if (MTScript.getMTScriptCallingArgs()[0] === "install") {',
        f'  MTScript.registerMacro("{NS}.capture", () => {{',
        '    const proof = Number(MTScript.getVariable("overlayProof"));',
        f'    MTScript.setVariable("overlayHtml", {html});',
        f'    MTScript.evalMacro({json.dumps(script)});',
    ]
    if case == "replay":
        js.append(f'    MTScript.evalMacro({json.dumps(script)});')
    js += ['  });', '}']
    location = "Lib" if case in {"exact-location", "wrong-location"} else "lib"
    init = f"""[if(macro.args != ""), code: {{
[h: link = macroLinkText("first@" + getMacroLocation(), "none", "overlay probe")]
[h: execLink(link, 0, "all")]
}};{{}}]
"""
    first = f"""[if(macro.args != ""), code: {{
[h: assert(macro.args == "overlay probe", "Native overlay link payload differs", 0)]
[h: js.listNS()]
[h: overlayProof = 6 * 7]
[h: js.{NS}.capture()]
}};{{
[h: js.createNS("{NS}")]
[h: js.evalURI("{NS}", "lib://{NS}/first.js", "install")]
[h: defineFunction("{NS}.update", "init@{location}:{NS}")]
[h: execFunction("{NS}.update", '["parent"]', 1, "self")]
}}]
"""
    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                          {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    entries = {
        "library.json": json.dumps(dict(name="Headless native overlay qualification", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)) + "\n",
        "events.json": json.dumps(events, separators=(",", ":")),
        "library/public/first.js": "\n".join(js) + "\n",
        "library/public/init.js": "1;\n",
        "library/mtscript/public/first.mts": first,
        "library/mtscript/public/init.mts": init,
    }
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", allowZip64=False) as zip_file:
        for name, data in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            zip_file.writestr(entry, data.encode("utf-8"))
    return out.getvalue()


class OverlayHtml(HTMLParser):
    def __init__(self):
        super().__init__()
        self.active = None
        self.text = {}
        self.attributes = {}

    def handle_starttag(self, tag, attrs):
        if tag in {"section", "p"}:
            self.attributes[tag] = dict(attrs)
        if tag in {"h2", "p"}:
            self.active = tag

    def handle_endtag(self, tag):
        if self.active == tag:
            self.active = None

    def handle_data(self, data):
        if self.active is not None:
            self.text[self.active] = self.text.get(self.active, "") + data


def inspect(case, run):
    trace = (run / "class-init.log").read_text(encoding="utf-8").splitlines()
    graphical = ("HTMLFrameFactory$Listener", "HTMLOverlayPanel", "HTMLOverlayManager", "HTMLFrame",
                 "HTMLDialog", "HTMLJFXPanel", "JFXPanel", "WebView", "WebEngine")
    assert not any("Initializing " in line and any(f"/{name}'" in line for name in graphical)
                   for line in trace), "Graphical overlay class initialized"
    if case == "wrong-location":
        assert not any("Initializing " in line and "/HTMLFrameFactory'" in line for line in trace)
        stderr = (run / "stderr.log").read_text(encoding="utf-8")
        assert "dispatch first@Lib:org.headless.overlay REJECTED" in stderr
    else:
        assert any("Initializing " in line and "/HTMLFrameFactory'" in line for line in trace), (
            "Native presentation preparation was not reached")
    lines = (run / "stdout.log").read_text(encoding="utf-8").splitlines()

    def records(prefix):
        return [json.loads(line.removeprefix(prefix)) for line in lines if line.startswith(prefix)]

    captures = records("CAPTURE ")
    deliveries = records("DELIVERY ")
    states = records("STATE ")
    positive = case in {"overlay", "defaults", "exact-location"}
    assert len(captures) == int(positive or case == "replay") and len(deliveries) == int(positive)
    assert len(states) == 1 and states[0]["wholeCampaignPreserved"]
    if captures:
        capture = captures[0]
        html = capture.pop("html")
        parsed = OverlayHtml()
        parsed.feed(html)
        parsed.close()
        assert parsed.text == {"h2": "Inert party", "p": "42"}
        assert parsed.attributes == {"section": {"style": "position: absolute; left: 12px"}, "p": {"id": "proof"}}
        artifact = run / "overlay.html"
        artifact.write_bytes(html.encode("utf-8"))
        assert artifact.read_bytes() == html.encode("utf-8")
    metadata = {"captures": captures, "deliveries": deliveries, "nativeState": states[0]}
    (run / "overlay.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    SUPERVISOR["main"](CASES, fixture, "OfflineOverlayProbe", __doc__, namespace=NS, inspect=inspect)
