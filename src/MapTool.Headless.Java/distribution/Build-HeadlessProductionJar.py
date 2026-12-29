"""Package the reviewed Stage 5A classes without recompiling or bundling MapTool."""

# SPDX-License-Identifier: AGPL-3.0-or-later

import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import stat
import tempfile
import zipfile

ARTIFACT = "production-3f7d1b175d3a41769350ea5bb8d5eb5f"
MANIFEST_SHA = "7AD6F7A5A10E2A785FE4722FD49A45400A63B102F44A9851627EBAE23E026EFC"
TREE_SHA = "241254BDF02DCB1DF87B3A67A0787E0429837F8BDDCF9013477EC73CDE873017"
MAPTOOL_SHA = "23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9"
LOCK_ID = "1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F"
SOURCE_REVISION = "8ba109ad099dc515fd68a1d29ed2ab94bc5de138"
VERSION = "0.1.0-dev.1"
JAR_NAME = "headless-production.jar"
CLASS_PATH = re.compile(r"(?:[A-Za-z0-9_$]+/)*[A-Za-z0-9_$]+\.class")
TIMESTAMP = (1980, 1, 1, 0, 0, 0)
REPO = Path(__file__).resolve().parents[3]


def sha256(data):
    return hashlib.sha256(data).hexdigest().upper()


def tree_digest(hashes):
    entries = (f"{name} {hashes[name]}" for name in sorted(hashes))
    return sha256("\n".join(entries).encode("utf-8"))


def assert_plain(path):
    info = path.lstat()
    if path.is_symlink() or getattr(info, "st_file_attributes", 0) & 0x400:
        raise ValueError(f"Reparse points are not permitted: {path}")


def check_class(name, data):
    if not CLASS_PATH.fullmatch(name) or not data.startswith(b"\xca\xfe\xba\xbe"):
        raise ValueError(f"Unexpected production payload entry: {name}")
    if b"OfflineGameplayScope" in data:
        raise ValueError(f"Restricted gameplay hook in class: {name}")
    # Reject common build-machine paths without rejecting JVM internal package names.
    if re.search(rb"[A-Za-z]:[\\/](?:Users|GitHub|Headless-Runtimes)[\\/]", data, re.I):
        raise ValueError(f"Machine-specific path in class: {name}")


def load_accepted_classes(artifact):
    assert_plain(artifact)
    manifest_path = artifact / "production.json"
    assert_plain(manifest_path)
    manifest_bytes = manifest_path.read_bytes()
    if artifact.name != ARTIFACT or sha256(manifest_bytes) != MANIFEST_SHA:
        raise ValueError("Expected the exact accepted Stage 5A production manifest")
    root = artifact / "classes"
    assert_plain(root)
    payload = {}
    for path in root.rglob("*"):
        assert_plain(path)
        if path.is_dir():
            continue
        name = path.relative_to(root).as_posix()
        data = path.read_bytes()
        check_class(name, data)
        payload[name] = data
    hashes = {name: sha256(data) for name, data in payload.items()}
    if len(payload) != 259 or tree_digest(hashes) != TREE_SHA:
        raise ValueError("Class inventory or bytes differ from the accepted Stage 5A tree")
    return payload, hashes


def verify_dependency_lock(lock_id):
    if lock_id != LOCK_ID:
        raise ValueError("Select the approved standalone-only dependency lock")
    path = Path(__file__).with_name("locks") / f"{lock_id}.json"
    lock = json.loads(path.read_bytes())
    target = lock["target"]
    standalone = lock["standalone"]
    java = lock["requirements"]["javaMajor"]
    if (
        lock["schemaVersion"] != 1
        or lock["lockId"] != LOCK_ID
        or target["kind"] != "release"
        or target["version"] != "1.18.9"
        or target["upstreamRevision"] != "0016acbddd8958a588caa0c8faaee862420251e9"
        or standalone != {"name": "MapTool-1.18.9.jar", "sha256": MAPTOOL_SHA, "manifestClassPath": []}
        or lock["companions"] != []
        or type(java) is not int
        or java != 21
    ):
        raise ValueError("Standalone lock content does not match the approved dependency identity")
    records = (
        "headless-maptool-dependency-lock-v1",
        f"target {target['kind']} {target['version']} {target['upstreamRevision']}",
        f"java {java}",
        f"jar 0 {standalone['name']} {standalone['sha256']}",
    )
    if sha256("\n".join(records).encode("utf-8")) != lock_id:
        raise ValueError("Standalone lock digest mismatch")
    return lock


def entry_info(name):
    entry = zipfile.ZipInfo(name, date_time=TIMESTAMP)
    entry.create_system = 3
    entry.external_attr = (stat.S_IFREG | 0o644) << 16
    entry.compress_type = zipfile.ZIP_STORED
    return entry


def write_jar(destination, payload):
    with zipfile.ZipFile(destination, "x", allowZip64=False) as archive:
        for name in sorted(payload):
            archive.writestr(entry_info(name), payload[name])


def verify_jar(path, expected):
    with zipfile.ZipFile(path) as archive:
        entries = archive.infolist()
        if [item.filename for item in entries] != sorted(expected) or archive.comment:
            raise ValueError("Archive inventory or order differs from the accepted class tree")
        for entry in entries:
            canonical = entry_info(entry.filename)
            if (
                entry.date_time != canonical.date_time
                or entry.create_system != canonical.create_system
                or entry.external_attr != canonical.external_attr
                or entry.compress_type != canonical.compress_type
                or entry.create_version != canonical.create_version
                or entry.extract_version != canonical.extract_version
                or entry.internal_attr != 0
                or entry.extra
                or entry.comment
                or entry.flag_bits
            ):
                raise ValueError(f"Unexpected archive metadata: {entry.filename}")
            data = archive.read(entry)
            check_class(entry.filename, data)
            if sha256(data) != expected[entry.filename]:
                raise ValueError(f"Archived class differs: {entry.filename}")
    return sha256(path.read_bytes())


def package(artifact, lock_id):
    lock = verify_dependency_lock(lock_id)
    payload, hashes = load_accepted_classes(artifact)
    artifacts = REPO / "artifacts"
    assert_plain(artifacts)
    base = artifacts / "distribution"
    base.mkdir(exist_ok=True)
    assert_plain(base)
    # Owned staging stays on the same volume as the retained package.
    with tempfile.TemporaryDirectory(prefix="headless-package-", dir=base) as scratch:
        root = Path(scratch)
        first = root / "first"
        second = root / "second"
        first.mkdir()
        second.mkdir()
        for directory in (first, second):
            write_jar(directory / JAR_NAME, payload)
        first_sha = verify_jar(first / JAR_NAME, hashes)
        if verify_jar(second / JAR_NAME, hashes) != first_sha:
            raise ValueError("Repeated package builds differ")
        package_dir = first / "review"
        package_dir.mkdir()
        shutil.move(first / JAR_NAME, package_dir / JAR_NAME)
        metadata = {
            "schemaVersion": 1,
            "headlessVersion": VERSION,
            "status": "prototype",
            "source": {"revision": SOURCE_REVISION, "dirty": False},
            "acceptedProductionArtifact": ARTIFACT,
            "acceptedProductionManifestSha256": MANIFEST_SHA,
            "productionClassCount": 259,
            "productionClassTreeSha256": TREE_SHA,
            "headlessJar": {"name": JAR_NAME, "sha256": first_sha},
            "maptool": {
                "version": lock["target"]["version"],
                "upstreamRevision": lock["target"]["upstreamRevision"],
                "dependencyLockId": lock_id,
                "standalone": lock["standalone"]["name"],
                "sha256": MAPTOOL_SHA,
            },
            "javaMajor": lock["requirements"]["javaMajor"],
            "classpathOrder": [JAR_NAME, lock["standalone"]["name"]],
            "mainClass": "net.rptools.maptool.headless.NativeAdapter",
        }
        java_policy = json.loads(Path(__file__).with_name("java-compatibility.json").read_bytes())
        evidence = {
            "builds": [{"name": "first", "sha256": first_sha}, {"name": "second", "sha256": first_sha}],
            "classHashes": hashes,
            "archiveProfile": "ZIP_STORED, sorted ASCII class paths, DOS epoch, Unix 0644, no manifest",
            "referenceValidatedEnvironment": java_policy["referenceValidatedEnvironment"],
            "packagedRuntimeExecuted": False,
        }
        for name, contents in (("package.json", metadata), ("verification.json", evidence)):
            (package_dir / name).write_bytes((json.dumps(contents, indent=2) + "\n").encode("utf-8"))
        # Never overwrite an earlier review. The parent is uniquely owned.
        output = Path(tempfile.mkdtemp(prefix=f"headless-{VERSION}-", dir=base)) / first_sha
        package_dir.rename(output)
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--production-artifact", required=True, type=Path)
    parser.add_argument("--dependency-lock", required=True)
    args = parser.parse_args()
    try:
        output = package(args.production_artifact.absolute(), args.dependency_lock)
    except (OSError, ValueError, KeyError, zipfile.BadZipFile) as error:
        parser.exit(1, f"Packaging failed: {error}\n")
    print(output)


if __name__ == "__main__":
    main()
