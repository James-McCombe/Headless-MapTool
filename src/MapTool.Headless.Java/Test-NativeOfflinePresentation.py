# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify native inline frame5 capture with a reviewed inert add-on."""
import io
import json
from html.parser import HTMLParser
from pathlib import Path
import runpy
from urllib.parse import unquote_plus
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.presentation"
NAME = "Headless Welcome"
CASES = ("capture", "missing", "wrong-campaign", "wrong-library", "wrong-name", "wrong-phase", "legacy",
         "url", "input", "oversize", "replay", "expired", "shutdown")


def frame(value, name=NAME, kind="frame5", extras=""):
    return f"""[h: displayValue = {value} * 2]
[h: action = macroLinkText("inert@lib:{NS}", "self", "reviewed")]
[{kind}("{name}", "title=Fixture Title;tabtitle=Fixture Tab;width=640;height=320;temporary=1;scrollreset=1;value=fixture{extras}"), code: {{
<h1>Offline welcome</h1>
<table><tr><th>Native result</th><td>[r: displayValue]</td></tr></table>
<form method="post" action="[r: action]">
<input type="hidden" name="fixture" value="reviewed">
<button type="submit">Inert control</button>
</form>
}}]
[h: assert(displayValue > 0, "Native callback did not complete")]
"""


def fixture(case):
    first, later = frame(21), frame(22)
    if case == "wrong-name":
        first = frame(21, name="Other frame")
    if case == "legacy":
        first = frame(21, kind="frame")
    if case == "input":
        first = frame(21, extras=";input=1")
    if case == "url":
        first = f'[h: html.frame5("{NAME}", "https://example.invalid/unapproved.html")]\n'
    if case == "replay":
        first += frame(21)
    if case == "oversize":
        first = f"""[h: payload = ""]
[h, count(285): payload = payload + "{'x' * 980}"]
[frame5("{NAME}"), code: {{<p>[r: payload]</p>}}]
"""
    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                          {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    entries = {
        "library.json": json.dumps(dict(name="Headless inline presentation qualification", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)) + "\n",
        "events.json": json.dumps(events, separators=(",", ":")),
        "library/public/first.js": "1;\n",
        "library/public/init.js": "1;\n",
        "library/mtscript/public/first.mts": first,
        "library/mtscript/public/init.mts": later,
    }
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", allowZip64=False) as archive:
        for name, data in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data.encode("utf-8"))
    return output.getvalue()


class FixtureHtml(HTMLParser):
    def __init__(self):
        super().__init__()
        self.attributes = {}
        self.contents = {}
        self.current = None

    def handle_starttag(self, tag, attrs):
        if tag in {"form", "input", "button"}:
            self.attributes[tag] = dict(attrs)
        if tag in {"h1", "th", "td", "button"}:
            self.current = tag

    def handle_data(self, data):
        if self.current:
            self.contents[self.current] = self.contents.get(self.current, "") + data

    def handle_endtag(self, tag):
        if self.current == tag:
            self.current = None


def inspect(case, run):
    trace = (run / "class-init.log").read_text(encoding="utf-8").splitlines()
    graphical = ("HTMLFrame", "HTMLDialog", "HTMLOverlayPanel", "HTMLOverlayManager",
                 "HTMLFrameFactory$Listener", "HTMLJFXPanel", "HTMLPane", "WebView", "WebEngine", "JFXPanel")
    assert not any("Initializing " in line and any(f"/{name}'" in line for name in graphical)
                   for line in trace), "Graphical presentation class initialized"
    records = [json.loads(line.removeprefix("CAPTURE "))
               for line in (run / "stdout.log").read_text(encoding="utf-8").splitlines()
               if line.startswith("CAPTURE ")]
    assert len(records) == (2 if case == "capture" else 1 if case == "replay" else 0)
    if case in {"wrong-name", "wrong-phase", "oversize", "replay"}:
        assert "at net.rptools.maptool.headless.NativePresentation$Capture.show(" in (
            run / "stderr.log").read_text(encoding="utf-8")
    if case in {"missing", "legacy", "url", "input"}:
        assert "at net.rptools.maptool.headless.OfflineLibraryActivation.capturePresentation(" in (
            run / "stderr.log").read_text(encoding="utf-8")
    for record, expected in zip(records, ("42", "44")):
        html = record.pop("html")
        sequence = record["sequence"]
        artifact = f"presentation-{sequence}.html"
        (run / artifact).write_bytes(html.encode("utf-8"))
        record["artifact"] = artifact
        parsed = FixtureHtml()
        parsed.feed(html)
        parsed.close()
        assert parsed.contents == {"h1": "Offline welcome", "th": "Native result",
                                   "td": expected, "button": "Inert control"}
        form = parsed.attributes["form"]
        assert form["method"] == "post"
        assert unquote_plus(form["action"]) == f"macro://inert@lib:{NS}/self/Impersonated?reviewed"
        assert parsed.attributes["input"] == {"type": "hidden", "name": "fixture", "value": "reviewed"}
        assert parsed.attributes["button"] == {"type": "submit"}
    if records:
        (run / "presentation.json").write_text(json.dumps(records, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    SUPERVISOR["main"](CASES, fixture, "OfflinePresentationProbe", __doc__, namespace=NS, inspect=inspect)
