# SPDX-License-Identifier: AGPL-3.0-or-later
"""Build the canonical index offline, or render all views from an existing index."""
import argparse
from collections import Counter, defaultdict
import csv
from hashlib import sha256
import json
from pathlib import Path
import re
from zipfile import ZipFile

from capture_wiki import load_registry, page_url, save_json

PIN = {
    "mapToolVersion": "1.18.9",
    "sourceRevision": "0016acbddd8958a588caa0c8faaee862420251e9",
    "productionJarSha256": "23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9",
}
MECHANISMS = {
    "maptool": "net.rptools.maptool.client.MapToolExpressionParser#getMacroFunctions",
    "dicelib": "net.rptools.dicelib.expression.ExpressionParser#<init>",
    "parser_default": "net.rptools.parser.Parser#<init>",
}
DYNAMIC = [
    {"type": "user_defined_mtscript", "entryPoint": "DefineMacroFunction → UserDefinedMacroFunctions#defineFunction",
     "count": None, "context": "The current runtime's user-defined macros and their targets."},
    {"type": "javascript_registered_macro", "entryPoint": "JSAPIMTScript#registerMacro → JSMacro#registerMacro",
     "count": None, "context": "Runtime-defined js. and ujs. names, resolved before the built-in parser."},
    {"type": "campaign_and_addon_library", "entryPoint": "MapToolLineParser macro dispatch / defineFunction",
     "count": None, "context": "Campaign Lib: tokens and loaded add-on libraries can supply macro targets and register names."},
]
IDENTIFIER = re.compile(r"[A-Za-z_][A-Za-z0-9_.:]*\Z")
HERE = Path(__file__).parent


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def digest(content):
    return sha256(content).hexdigest().upper()


def wiki_text(text):
    """Extract fields of the common MacroFunction template and named sections.

    Drop comments before parsing and split the outer template only at top-level
    pipes so links, nested templates, and verbatim examples stay intact.
    """
    text = re.sub(r"<!--.*?-->", "", text, flags=re.S)
    block = re.search(r"\{\{\s*Macro[ _]?Function\b", text, re.I)
    fields = {}
    if block:
        start = block.end()
        parts = []
        depth = 0
        for token in re.finditer(r"<(syntaxhighlight|source|nowiki|pre)\b[^>]*>.*?</\1\s*>"
                                 r"|\{\{|\}\}|\[\[|\]\]|\{\||\|\}|\|", text[start:], re.I | re.S):
            value = token[0]
            begin, end = start + token.start(), start + token.end()
            if value in ("{{", "[[", "{|"):
                depth += 1
            elif depth and value in ("}}", "]]", "|}"):
                depth -= 1
            elif depth == 0 and value in ("|", "}}"):
                parts.append(text[block.end() if not parts else previous:begin])
                previous = end
                if value == "}}":
                    break
        for part in parts:
            name, separator, body = part.partition("=")
            if separator and re.fullmatch(r"\s*[a-z][a-z _-]*\s*", name, re.I):
                fields[name.strip().casefold()] = body.strip()

    headings = list(re.finditer(r"^={2,6}\s*([^=\n]+?)\s*={2,6}\s*$", text, re.M))
    sections = {heading[1].strip().casefold(): text[heading.end():(
        headings[i + 1].start() if i + 1 < len(headings) else len(text))].strip()
        for i, heading in enumerate(headings)}

    def select(*names):
        return next((fields.get(name) or sections[name] for name in names
                     if fields.get(name) or sections.get(name)), None)

    usage = select("syntax", "usage")
    parameters = select("parameters", "arguments", "params")
    returns = select("returns", "return", "return value")
    description = select("description")
    if usage:
        usage_text = re.sub(r"<(syntaxhighlight|source|pre)\b[^>]*>.*?</\1\s*>",
                            "", usage, flags=re.I | re.S)
        labels = list(re.finditer(
            r"(?im)^[ \t]*'{0,3}(parameters|arguments|returns?|return value)[:']*[ \t]*",
            usage_text))
        for i, label in enumerate(labels):
            end = labels[i + 1].start() if i + 1 < len(labels) else len(usage_text)
            section = usage_text[label.end():end].strip()
            if label[1].lower() in {"parameters", "arguments"}:
                parameters = parameters or section or None
            else:
                returns = returns or section or None
        blocks = re.findall(r"<(?:syntaxhighlight|source|pre)\b[^>]*>(.*?)</(?:syntaxhighlight|source|pre)\s*>",
                            usage, re.I | re.S)
        syntax = "\n".join(block.strip() for block in blocks) if blocks else usage
    else:
        syntax = None
    notes = select("notes", "note", "warnings", "warning")
    if fields.get("trusted") and fields["trusted"].casefold() not in {"no", "false", "0"}:
        notes = "\n".join(filter(None, ["The Wiki marks this function as trusted.", notes]))
    version = fields.get("version")
    if version and not re.fullmatch(r"\d+(?:\.\d+)+(?:[a-z]\d+)?", version, re.I):
        version = None
    if not returns and description:
        sentence = re.search(r"(?im)^((?:Returns?|Retrieves)\b[^\n]+)", description)
        if sentence:
            returns = sentence[1].strip()
    result = dict(description=description, syntax=syntax, parameters=parameters,
                  returns=returns, examples=select("example", "examples"), notesAndWarnings=notes,
                  versionChanges=select("changes", "version changes", "version history"),
                  introducedVersionClaim=version)
    result["parsingStatus"] = ("template" if fields else ("headings" if any(result.values()) else "raw_only"))
    return result


def metadata(evidence):
    definitions = {
        name: {"context": "Native token context and exact owning map. See scope and authorization in the test evidence.",
               "sideEffects": "Updates native token state."}
        for name in evidence["validation"]["token-layout-regression"]["aliases"]
    }
    for name in ("getTokens", "setPropertyType"):
        definitions.setdefault(name, {}).update(evidence[name])
    drawing = evidence["drawing"]
    for name, values in (drawing["reads"] | drawing["writes"]).items():
        arguments, returns, *effect = values
        alias = {"nativeSignatures": [
                     {"syntax": f"{name}(map, {arguments})",
                      "arguments": ["map", *arguments.replace("[", "").replace("]", "").split(", ")],
                      "return": returns}],
                 "context": drawing["context"], "sideEffects": effect[0] if effect else "Reads native drawing state.",
                 "knownGraphicalDependencies": ("Desktop draw-tree update and optional repaint. "
                                                 "The qualified Headless path has no view dependency."
                                                 if name in drawing["desktopPresentation"] else
                                                 "No renderer or frame initialized during the drawing batch.")}
        definitions[name] = alias
    definitions["findDrawings"]["nativeSignatures"] = [
        {"syntax": "findDrawings(map, drawingName)", "arguments": ["map", "drawingName"],
         "return": "Comma-delimited drawing IDs"},
        {"syntax": "findDrawings(map, drawingName, delimiter)", "arguments": ["map", "drawingName", "delimiter"],
         "return": "Delimited drawing IDs or JSON array"},
    ]
    definitions.update(evidence.get("functions", {}))
    return definitions


def expand_validation(evidence):
    tests = {}
    per_name = defaultdict(list)
    for key, case in evidence["validation"].items():
        provenance = {k: v for k, v in case.items() if k not in {"aliases", "forms", "evidenceKind"}}
        tests[key] = PIN | provenance
        if key == "drawing-batch":
            aliases = list(evidence["drawing"]["reads"] | evidence["drawing"]["writes"])
        else:
            aliases = case["aliases"]
        for alias in aliases:
            per_name[alias].append({"test": key, "case": alias,
                                    "forms": case.get("forms", {}).get(alias), "result": "passed",
                                    "evidenceKind": case.get("evidenceKind", "reused_runtime")})
    return tests, per_name


def build(registry, jar, wiki_cache, output, historical_csv):
    if digest(jar.read_bytes()) != PIN["productionJarSha256"]:
        raise ValueError("Production JAR hash differs from the configured pin")
    rows = load_registry(registry)
    evidence = read(HERE / f"evidence-{PIN['mapToolVersion']}.json")
    wiki = read(wiki_cache) if wiki_cache else {"pages": {}, "category": None}
    definitions = metadata(evidence)
    tests, per_name = expand_validation(evidence)
    classes = set()
    registrations = {}
    definitions_by_name = defaultdict(list)
    effective = {}
    with ZipFile(jar) as z:
        entries = set(z.namelist())
        for row in rows["registrations"]:
            java_class, mechanism = row["class"], row["mechanism"]
            class_file = java_class.replace(".", "/") + ".class"
            if class_file not in entries:
                raise ValueError(f"Missing JAR class {class_file}")
            classes.add(java_class)
            key = f"{mechanism}:{java_class}:{row['aliases'][0]}"
            if key in registrations:
                raise ValueError(f"Duplicate registration {key}")
            minimum, maximum = row["min"], row["max"]
            source = None
            if mechanism == "maptool":
                path = class_file.split("$", 1)[0].removesuffix(".class")
                source = f"https://github.com/RPTools/maptool/blob/{PIN['sourceRevision']}/src/main/java/{path}.java"
            registrations[key] = {
                "javaClass": java_class, "jarEntry": class_file, "source": source, "type": mechanism,
                "registrationEntryPoint": MECHANISMS[mechanism], "registeredAliases": row["aliases"],
                "effectiveAliases": row["effective"], "argumentPolicy": {
                    "minimum": minimum, "maximum": None if maximum == -1 else maximum,
                    "unboundedMaximum": maximum == -1, "scope": "registration_object", "rawMaximum": maximum,
                },
                "deterministic": row["deterministic"],
            }
            for name in row["aliases"]:
                definitions_by_name[name].append(key)
            for name in row["effective"]:
                if name.casefold() in effective:
                    raise ValueError(f"Multiple effective implementations: {name}")
                effective[name.casefold()] = key
    if len(effective) != rows["lookupKeys"]:
        raise ValueError("Effective name count disagrees with Java")
    maptool = {(name, row["javaClass"].split(".")[-1]) for row in registrations.values()
               if row["type"] == "maptool" for name in row["registeredAliases"]}
    if historical_csv:
        with historical_csv.open(encoding="utf-8-sig", newline="") as stream:
            earlier = {(row["Alias"], row["Registered class"]) for row in csv.DictReader(stream)}
        if maptool != earlier:
            raise ValueError(f"Historical cross-check differs: {maptool ^ earlier}")

    for name in set(definitions) | set(per_name):
        if name not in definitions_by_name:
            raise ValueError(f"Unknown native name in evidence: {name}")
    canonical = {alias: name for name, aliases in evidence["verifiedSynonyms"].items() for alias in aliases}
    functions = []
    for name in sorted(definitions_by_name, key=lambda value: (value.casefold(), value)):
        key = effective.get(name.casefold())
        registration = registrations[key] if key else None
        verified = definitions.get(name, {})
        record = wiki["pages"].get(name, {})
        doc = {"url": page_url(name), "title": None, "status": "not_requested", "capturedAt": None,
               "revision": None, "revisionTimestamp": None, "revisionUrl": None, "snapshot": None,
               "sha256": None, "mediaType": None, "redirectFrom": [], "categories": [], "error": None} | record
        if doc["snapshot"]:
            original = (wiki_cache.parent / doc["snapshot"]).read_bytes()
            if digest(original) != doc["sha256"].upper():
                raise ValueError(f"Modified Wiki snapshot: {name}")
            # Snapshot references are relative to the canonical package.
            local = output / doc["snapshot"]
            if local.resolve() != (wiki_cache.parent / doc["snapshot"]).resolve():
                local.parent.mkdir(parents=True, exist_ok=True)
                local.write_bytes(original)
            doc |= wiki_text(original.decode("utf-8"))
        else:
            doc |= dict.fromkeys(("description", "syntax", "parameters", "returns", "examples",
                                  "notesAndWarnings", "versionChanges", "introducedVersionClaim"))
            doc["parsingStatus"] = "unavailable"

        native_drawing = name in evidence["drawing"]["reads"] or name in evidence["drawing"]["writes"]
        tests_for_name = per_name[name]
        drawing_enabled = name in evidence["drawing"]["writes"] or name in {"findDrawings", "movedOverDrawing"}
        observed_classification = "enabled_by_shared_fix" if drawing_enabled else "qualified_headless"
        classification = verified.get("classification", observed_classification if tests_for_name else "unverified")
        versions = sorted({tests[test["test"]]["mapToolVersion"] for test in tests_for_name},
                          key=lambda version: tuple(int(part) for part in re.findall(r"\d+", version)))
        kind = "identifier" if IDENTIFIER.fullmatch(name) else "operator"
        functions.append({
            "name": name, "canonicalName": canonical.get(name, name),
            "verifiedSynonyms": ([canonical[name]] if name in canonical
                                 else evidence["verifiedSynonyms"].get(name, [])),
            "kind": kind, "batch": name[0].upper() if name[0].isascii() and name[0].isalpha() else "#",
            "registrationIds": definitions_by_name[name], "effectiveRegistrationId": key,
            "category": "Drawing" if native_drawing else ((registration["javaClass"].split(".")[-1]) if registration else None),
            "nativeSignatures": verified.get("nativeSignatures"), "documentation": doc,
            "introducedVersion": doc["introducedVersionClaim"],
            "introducedVersionEvidence": "wiki_claim" if doc["introducedVersionClaim"] else None,
            "firstValidatedVersion": versions[0] if versions else None,
            "lastValidatedVersion": versions[-1] if versions else None,
            "validationHistory": tests_for_name,
            "sharedDependencies": verified.get("sharedDependencies"),
            "headless": {"classification": classification,
                         "reason": verified.get("reason", "Qualified forms only. See the linked test cases."
                                                if tests_for_name else None),
                         "graphicalDependencies": verified.get("knownGraphicalDependencies"),
                         "executionContext": verified.get("context"), "potentialSideEffects": verified.get("sideEffects")},
        })
    counts = {kind: sum(row["kind"] == kind and row["effectiveRegistrationId"] is not None for row in functions)
              for kind in ("identifier", "operator")}
    comparisons = reconcile(functions, wiki["category"])
    return {"schemaVersion": 1, "release": PIN, "counts": {
                "effectiveLookupNames": len(effective), "identifierNames": counts["identifier"],
                "operatorNames": counts["operator"], "registrationObjects": len(registrations),
                "implementationClasses": len(classes), "semanticFunctionCount": None,
                "historicalMapToolAliases": 583, "historicalMapToolClasses": 80,
                "mapToolAliases": len(maptool), "historicalMapToolClassMatch": bool(historical_csv),
            }, "dynamicSources": DYNAMIC, "registrations": registrations, "functions": functions,
            "testFixtures": tests, "wikiComparison": comparisons}


def reconcile(functions, category):
    if not category:
        return None
    # MediaWiki treats underscores as spaces and normalizes the first letter only.
    def wiki_key(title):
        title = title.replace("_", " ")
        return title[:1].upper() + title[1:]

    native = {wiki_key(function["name"]) for function in functions}
    titles = {wiki_key(title): title for title in category["titles"]}
    common = native & titles.keys()
    redirected = {wiki_key(f["documentation"]["title"]) for f in functions
                  if f["documentation"]["status"] == "captured" and f["documentation"]["redirectFrom"]
                  and wiki_key(f["name"]) not in common and f["documentation"]["title"]}
    return {k: v for k, v in category.items() if k != "titles"} | {
        "categoryPages": len(titles), "directNameMatches": len(common),
        "additionalRedirectTargets": sorted(titles[key] for key in redirected.intersection(titles.keys() - common)),
        "categoryOnlyByName": sorted(titles[key] for key in titles.keys() - common),
        "registryOnlyByName": [f["name"] for f in functions if wiki_key(f["name"]) not in common],
    }


def csv_view(path, columns, rows):
    with path.open("w", newline="", encoding="utf-8") as stream:
        writer = csv.writer(stream)
        writer.writerow(columns)
        writer.writerows(rows)


def render(index, out):
    functions, registrations = index["functions"], index["registrations"]
    batch = defaultdict(list)
    flat = []
    wiki = []
    history = []
    classes_by_name = {}
    docs_by_name = {}
    for row in functions:
        name = row["name"]
        reg = registrations.get(row["effectiveRegistrationId"], {})
        doc = row["documentation"]
        docs_by_name[name] = (doc["status"], doc["url"])
        classification = row["headless"]["classification"]
        batch[row["batch"]].append({"name": name, "kind": row["kind"], "classification": classification})
        classes_by_name[name] = reg.get("javaClass")
        flat.append((name, row["canonicalName"], row["kind"], row["batch"], reg.get("javaClass"),
                     reg.get("type"), row["category"], classification, doc["status"], doc["url"]))
        wiki.append((name, doc["status"], doc["parsingStatus"], doc["title"], doc["url"], doc["capturedAt"], doc["revisionUrl"],
                     doc["sha256"], doc["snapshot"], doc["introducedVersionClaim"], bool(doc["versionChanges"])))
        for result in row["validationHistory"]:
            fixture = index["testFixtures"][result["test"]]
            history.append((name, result["case"], result["result"], fixture["mapToolVersion"],
                            fixture["sourceRevision"], fixture["productionJarSha256"], fixture["fixtureVersion"],
                            fixture["fixture"], fixture["headlessArtifactSha256"], fixture["evidence"]))
    csv_view(out / "registry.csv", ("name", "canonical_name", "kind", "batch", "java_class", "registration",
                                    "category", "headless", "wiki_status", "wiki_url"), flat)
    csv_view(out / "wiki-status.csv", ("name", "status", "parsing", "title", "url", "capture_date",
                                       "revision_url", "sha256", "snapshot", "introduced_claim", "has_changes"), wiki)
    csv_view(out / "validation.csv", ("name", "test_case", "result", "maptool_version", "source_revision",
                                       "production_jar_sha256", "fixture_version", "fixture",
                                       "headless_artifact_sha256", "evidence"), history)
    save_json(out / "function-to-java.json", classes_by_name)
    save_json(out / "alphabetical-batches.json", dict(sorted(batch.items())))
    sections = ["# Native function inventory", "", f"MapTool {index['release']['mapToolVersion']}", "",
                "Generated from the canonical JSON. The # batch contains symbolic parser operators.", ""]
    for key, names in sorted(batch.items()):
        sections.extend([f"## {key}", "", "| Name | Java class | Headless | Wiki |", "| --- | --- | --- | --- |"])
        for row in names:
            name = row["name"]
            java_class = classes_by_name[name] or "—"
            classification = row["classification"]
            status, url = docs_by_name[name]
            display = name.replace("|", r"\|")
            sections.append(f"| `{display}` | `{java_class}` | {classification} | [{status}]({url}) |")
        sections.append("")
    (out / "INVENTORY.md").write_text("\n".join(sections), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    create = commands.add_parser("build")
    create.add_argument("registry", type=Path)
    create.add_argument("jar", type=Path)
    create.add_argument("output", type=Path)
    create.add_argument("--wiki", type=Path)
    create.add_argument("--historical-csv", type=Path)
    views = commands.add_parser("render")
    views.add_argument("index", type=Path)
    args = parser.parse_args()
    if args.command == "build":
        args.output.mkdir(parents=True, exist_ok=True)
        result = build(args.registry, args.jar, args.wiki, args.output, args.historical_csv)
        save_json(args.output / "native-functions.json", result)
        render(result, args.output)
    else:
        render(read(args.index), args.index.parent)
