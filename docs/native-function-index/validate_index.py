# SPDX-License-Identifier: AGPL-3.0-or-later
"""Validate a built index, including its independently exported JAR registry and all views."""
import argparse
from collections import Counter
import csv
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory

from jsonschema import Draft202012Validator

from capture_wiki import load_registry, page_url
from native_index import read, render

HERE = Path(__file__).parent


def validate(package):
    data = read(package / "native-functions.json")
    schema = read(HERE / "schema.json")
    Draft202012Validator.check_schema(schema)
    Draft202012Validator(schema).validate(data)
    registry = load_registry(package / "jar-registry.json")
    functions = {r["name"]: r for r in data["functions"]}
    assert len(functions) == len(data["functions"])
    declared = {name for row in registry["registrations"] for name in row["aliases"]}
    effective = {name: row["class"] for row in registry["registrations"] for name in row["effective"]}
    assert functions.keys() == declared
    assert len(effective) == registry["lookupKeys"] == data["counts"]["effectiveLookupNames"]
    actual = {}
    registrations = data["registrations"]
    for row in registry["registrations"]:
        key = f"{row['mechanism']}:{row['class']}:{row['aliases'][0]}"
        saved = registrations[key]
        assert saved["registeredAliases"] == row["aliases"] and saved["effectiveAliases"] == row["effective"], key
        assert saved["argumentPolicy"]["rawMaximum"] == row["max"], key
    tests = data["testFixtures"]
    for name, record in functions.items():
        source = record["effectiveRegistrationId"]
        if source:
            actual[name] = registrations[source]["javaClass"]
            assert source in record["registrationIds"]
        if record["headless"]["classification"] in {"qualified_headless", "enabled_by_shared_fix"}:
            assert any(t["result"] == "passed" and t["evidenceKind"] != "source_only"
                       for t in record["validationHistory"]), name
        for result in record["validationHistory"]:
            assert result["test"] in tests
        assert record["canonicalName"] in functions
        doc = record["documentation"]
        assert doc["url"] == page_url(name), name
        if doc["status"] == "captured":
            assert doc["revisionUrl"] and doc["capturedAt"] and doc["snapshot"] and doc["sha256"], name
            raw = (package / doc["snapshot"]).read_bytes()
            assert sha256(raw).hexdigest() == doc["sha256"], name
        else:
            assert doc["snapshot"] is None and doc["parsingStatus"] == "unavailable", name
    assert actual == effective
    assert read(package / "function-to-java.json") == actual
    assert len({r["javaClass"] for r in registrations.values()}) == data["counts"]["implementationClasses"]
    assert functions["getTokens"]["canonicalName"] == "getTokens"
    assert len(functions["getTokens"]["nativeSignatures"]) == 3
    assert functions["abs"]["canonicalName"] == functions["absolutevalue"]["canonicalName"]
    documented = functions["setPropertyType"]["documentation"]
    if documented["status"] == "captured":
        assert "1.3b51" in documented["versionChanges"] and "1.5.4" in documented["versionChanges"]
        assert documented["introducedVersionClaim"] == "1.3b48"
    batches = read(package / "alphabetical-batches.json")
    assert Counter(row["name"] for batch in batches.values() for row in batch) == Counter(functions.keys())
    with (package / "registry.csv").open(encoding="utf-8", newline="") as stream:
        assert {r["name"]: r["java_class"] for r in csv.DictReader(stream)} == actual
    with TemporaryDirectory(dir=package) as scratch:
        output = Path(scratch)
        render(data, output)
        for file in output.iterdir():
            assert file.read_bytes() == (package / file.name).read_bytes(), file.name
    print(f"Validated schema, {len(functions)} exact registry names, snapshot hashes and six generated views")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("package", type=Path)
    validate(parser.parse_args().package)
