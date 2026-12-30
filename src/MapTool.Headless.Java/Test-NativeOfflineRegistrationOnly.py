# SPDX-License-Identifier: AGPL-3.0-or-later
"""Guarded inert qualification of a native registration-only macro."""
import io
import json
from pathlib import Path
import runpy
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.regonly"
CASES = ("positive", "digest", "foreign-profile", "unrelated", "direct", "bridge", "guest-alias", "rest")
BRIDGE = "[h: js.mt.inert_helper()]"
REST = '[h: REST.get("not-a-network-address")]'


def fixture(case):
    alias = "mt.unreviewed" if case == "unrelated" else "mt.inert_helper"
    first_js = f'''
if (MTScript.getMTScriptCallingArgs()[0] === "install") {{
  globalThis.inert_helper = function () {{ MTScript.raiseError("ORIGINAL BODY ENTERED"); }};
  MTScript.registerMacro("{alias}", inert_helper);
}}
'''
    nested = {
        "bridge": f"MTScript.evalMacro({json.dumps(BRIDGE)});",
        "guest-alias": "const alias = globalThis.inert_helper; alias();",
    }.get(case, "")
    later_js = f'''
if (MTScript.getMTScriptCallingArgs()[0] === "test") {{
  MTScript.registerMacro("{NS}.verify", () => {{ {nested} return 42; }});
}}
'''
    install = (f'[h: js.createNS("{NS}")]\n'
               f'[h: js.evalURI("{NS}", "lib://{NS}/first.js", "install")]\n'
               '[h: assert(isFunctionDefined("js.mt.inert_helper"), "registry entry missing", 0)]\n')
    later = install + f'[h: js.evalURI("{NS}", "lib://{NS}/init.js", "test")]\n'
    if case == "direct":
        later += BRIDGE
    elif case == "rest":
        later += REST
    else:
        later += f'[h: assert(js.{NS}.verify() == 42, "control failed", 0)]\n'
    files = {
        "library.json": json.dumps(dict(name="Headless registration-only fixture", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)),
        "events.json": json.dumps({"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                                              {"name": "onInit", "js": "public/init.js", "mts": "init"}]}),
        "library/public/first.js": first_js,
        "library/public/init.js": later_js,
        "library/mtscript/public/first.mts": install,
        "library/mtscript/public/init.mts": later,
    }
    result = io.BytesIO()
    with zipfile.ZipFile(result, "w", allowZip64=False) as z:
        for name, data in sorted(files.items()):
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            z.writestr(entry, data.encode("utf-8"))
    return result.getvalue()


def inspect(case, run):
    stderr = (run / "stderr.log").read_text(encoding="utf-8")
    assert "ORIGINAL BODY ENTERED" not in stderr
    assert "native disposal DISPOSED" in stderr
    denied = {
        "digest": "linked resource identity", "foreign-profile": "registration-only JavaScript effect",
        "unrelated": "JavaScript registration", "rest": "REST during offline initialization",
        "direct": "registration-only JavaScript invocation", "bridge": "registration-only JavaScript invocation",
        "guest-alias": "registration-only JavaScript invocation",
    }
    if case in denied:
        assert "Unapproved offline initialization effect: " + denied[case] in stderr
    if case == "rest":
        assert "RESTfulFunctions.childEvaluate(" in stderr
    if case in {"direct", "bridge"}:
        assert "ScopedInitializationScripts.checkInvocation(" in stderr


if __name__ == "__main__":
    SUPERVISOR["main"](CASES, fixture, "OfflineRegistrationOnlyProbe", __doc__, namespace=NS, inspect=inspect)
