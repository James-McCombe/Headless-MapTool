# SPDX-License-Identifier: AGPL-3.0-or-later
"""Qualify reviewed campaign and GM button creation and updates in guarded offline JVMs."""
import io
import json
from pathlib import Path
import runpy
import zipfile

MODULE = Path(__file__).resolve().parent
SUPERVISOR = runpy.run_path(str(MODULE / "Test-NativeOfflineInitializationScripts.py"))
NS = "org.headless.macrotable"
CASES = (
    "named-bridge", "missing-grant", "wrong-campaign", "wrong-library", "wrong-session", "expired",
    "table-mismatch", "global-table", "unapproved-definition", "repeat-create", "wrong-phase",
    "unapproved-update", "unrelated", "reindex", "repeat-update", "delete",
)

HELPERS = """
function createReviewedButton(table, props) {
    MTScript.setVariable("macroTable", table);
    MTScript.setVariable("buttonProps", props);
    MTScript.evalMacro("[h: installedIndex = createMacro(buttonProps, macroTable)]");
    if (Number(MTScript.getVariable("installedIndex")) <= 0) throw new Error("native create returned no index");
}
function findReviewedButton(table, label) {
    MTScript.setVariable("macroTable", table);
    MTScript.setVariable("buttonLabel", label);
    MTScript.evalMacro('[h: names = getMacros("json", macroTable)]');
    const names = JSON.parse(String(MTScript.getVariable("names")));
    if (names.filter(name => name === label).length !== 1) throw new Error("expected one native label");
    MTScript.evalMacro('[h: matches = getMacroIndexes(buttonLabel, "json", macroTable)]'
        + '[h: buttonIndex = json.get(matches, 0)]'
        + '[h: props = getMacroProps(buttonIndex, "json", macroTable)]');
    return JSON.parse(String(MTScript.getVariable("props")));
}
function updateReviewedButton(table, current, props, index = current.index) {
    MTScript.setVariable("macroTable", table);
    MTScript.setVariable("buttonIndex", current.index);
    MTScript.setVariable("buttonProps", { ...props, index });
    MTScript.evalMacro('[h: setMacroProps(buttonIndex, buttonProps, "json", macroTable)]');
}
"""


def definition(gm, updated):
    label = "GM" if gm else "Campaign"
    return dict(label=f"Reviewed {label}", group="Reviewed Offline", command="[r: 23]" if gm else "[r: 17]",
                tooltip=f"{label} {'updated' if updated else 'installed'}",
                fontSize="1.20em" if updated else "1.00em", color="blue", autoExecute=0, playerEditable=0)


def fixture(case):
    campaign = definition(False, False)
    gm = definition(True, False)
    campaign_update = definition(False, True)
    gm_update = definition(True, True)
    if case == "unapproved-definition":
        campaign["command"] = "[r: 99]"
    table = {"table-mismatch": "gm", "global-table": "global"}.get(case, "campaign")
    create_campaign = f'createReviewedButton("{table}", {json.dumps(campaign)});'
    create_gm = f'createReviewedButton("gm", {json.dumps(gm)});'
    if case == "repeat-create":
        create_campaign += "\n" + create_campaign
    if case == "wrong-phase":
        create_campaign += ('\nupdateReviewedButton("campaign", findReviewedButton("campaign", "Reviewed Campaign"), '
                            f'{json.dumps(campaign_update)});')
    first = HELPERS + f'\nMTScript.registerMacro("{NS}.install", () => {{\n{create_campaign}\n{create_gm}\n}});\n'

    if case == "unapproved-update":
        campaign_update["tooltip"] = "unapproved tooltip"
    label = "Campaign control" if case == "unrelated" else "Reviewed Campaign"
    index = ", 4" if case == "reindex" else ""
    update_campaign = f'updateReviewedButton("campaign", campaign, {json.dumps(campaign_update)}{index});'
    if case == "repeat-update":
        update_campaign += "\n" + update_campaign
    if case == "delete":
        update_campaign = '''MTScript.setVariable("buttonIndex", campaign.index);
MTScript.evalMacro('[h: removeMacro(buttonIndex, "campaign")]');'''
        label = "Campaign control"

    init = f"""
MTScript.registerMacro("{NS}.update", () => {{
    const campaign = findReviewedButton("campaign", "{label}");
    const gm = findReviewedButton("gm", "Reviewed GM");
    {update_campaign}
    updateReviewedButton("gm", gm, {json.dumps(gm_update)});
    const revised = findReviewedButton("campaign", "Reviewed Campaign");
    const revisedGM = findReviewedButton("gm", "Reviewed GM");
    if (revised.index !== campaign.index || revised.metadata.uuid !== campaign.metadata.uuid
            || revisedGM.index !== gm.index || revisedGM.metadata.uuid !== gm.metadata.uuid
            || revised.group !== campaign.group || revisedGM.group !== gm.group
            || revised.tooltip !== "Campaign updated" || revisedGM.tooltip !== "GM updated") {{
        throw new Error("native lookup did not preserve index, UUID or group across updates");
    }}
}});
"""

    events = {"events": [{"name": "onFirstInit", "js": "public/first.js", "mts": "first"},
                          {"name": "onInit", "js": "public/init.js", "mts": "init"}]}
    entries = {
        "library.json": (json.dumps(dict(name="Headless macro table qualification", namespace=NS,
                                        version="1.0.0", allowsUriAccess=False)) + "\n").encode(),
        "events.json": (json.dumps(events, separators=(",", ":")) + "\n").encode(),
        "library/public/first.js": first.encode(),
        "library/public/init.js": init.encode(),
        "library/mtscript/public/first.mts": (
            f'[h: js.createNS("{NS}.bridge")]\n[h: js.{NS}.install()]\n'
        ).encode(),
        "library/mtscript/public/init.mts": f"[h: js.listNS()]\n[h: js.{NS}.update()]\n".encode(),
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
    SUPERVISOR["main"](CASES, fixture, "OfflineMacroTablesProbe", __doc__)
