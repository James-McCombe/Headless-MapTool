# SPDX-License-Identifier: AGPL-3.0-or-later
"""Stage or publish the admitted HM-06 development UAT package."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import uuid

HEADLESS = Path(__file__).resolve().parents[1]
MCP = HEADLESS.with_name("Maptool MCP")
VERSION = "0.1.0-dev.5"
JAVA_SHA = "74549C851F54BDD05F3BA3CD63BCB17B474F3520C8DE9E56DE42D1CE0DE1F7D8"
ENGINE_SHA = "23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9"
CONSOLE_SHA = "7B299F4255DAA5B58851D9968FE5E705F5715E45A7DAF879F2AE9937814AF50A"
OWNER_SHA = "BB7E6A4DD0377446B6F7D1C1824FBD8C5656C0B264AB09AF29CE6D317E4FDDE9"
LOCK = "1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest().upper()


def plain(path):
    if path.is_symlink() or path.lstat().st_file_attributes & 0x400:
        raise ValueError(f"Reparse point is not a package input: {path}")


def git_state(repo):
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=repo, text=True, encoding="utf-8").strip()
    return {"revision": git("rev-parse", "HEAD"),
            "workingTree": git("status", "--porcelain", "--untracked-files=normal").splitlines()}


def stage(engine):
    jar = HEADLESS / "build/libs/headless-production.jar"
    report = HEADLESS / "build/reports/compatibility.json"
    profile = HEADLESS / "gradle/maptool/1.18.9.json"
    if digest(jar) != JAVA_SHA or digest(engine) != ENGINE_SHA:
        raise ValueError("Accepted Java or MapTool JAR identity differs from the selected HM-06.9 build")
    report_data = json.loads(report.read_text(encoding="utf-8"))
    profile_data = json.loads(profile.read_text(encoding="utf-8"))
    if (report_data["runtime"]["sha256"] != JAVA_SHA or report_data["standalone"]["sha256"] != ENGINE_SHA
            or report_data["lockId"] != LOCK or profile_data["lockId"] != LOCK
            or report_data["overlaySha256"] != profile_data["overlaySha256"]):
        raise ValueError("Gradle production report and pinned profile do not describe the accepted build")
    module = HEADLESS / "src/MapTool.Headless.Java"
    for key, source in {
        "patchSha256": module / "native-stage-one.patch",
        "walkerSha256": module / "src/isolatedPathfinding/walker.patch",
        "buildSha256": HEADLESS / "build.gradle",
        "inputsSha256": HEADLESS / "gradle/MapToolInputs.ps1",
    }.items():
        if digest(source) != report_data[key]:
            raise ValueError(f"Accepted build input differs: {source.name}")
    console = MCP / "src/MapTool.Console/bin/Release/net10.0"
    owner = MCP / "src/MapTool.RuntimeOwner/bin/Release/net10.0"
    if digest(console / "MapTool.Console.dll") != CONSOLE_SHA or digest(owner / "MapTool.RuntimeOwner.dll") != OWNER_SHA:
        raise ValueError("Accepted Release .NET artifact identity differs from the selected UAT build")

    root = HEADLESS / "artifacts/distribution"
    root.mkdir(parents=True, exist_ok=True)
    output = root / ("uat-" + VERSION + "-" + uuid.uuid4().hex)
    output.mkdir()
    files = {}

    def copy(source, target):
        plain(source)
        if not source.is_file():
            raise ValueError(f"Missing package input: {source}")
        destination = output / target
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, destination)
        files[target.as_posix()] = digest(destination)

    copy(jar, Path("headless-production.jar"))
    copy(HEADLESS / "scripts/launch-uat.py", Path("launch-uat.py"))
    copy(HEADLESS / f"src/MapTool.Headless.Java/distribution/locks/{LOCK}.json", Path(f"{LOCK}.json"))
    support = HEADLESS / "build/classes/java/compatibility"
    for source in sorted(support.rglob("*.class")):
        copy(source, Path("compatibility") / source.relative_to(support))
    for source in sorted(console.iterdir()):
        if source.is_file() and source.suffix.lower() != ".pdb":
            copy(source, Path("console") / source.name)
    for source in sorted(owner.iterdir()):
        if source.is_file() and source.suffix.lower() != ".pdb":
            copy(source, Path("runtime-owner") / source.name)
    metadata = {
        "schemaVersion": 1, "headlessVersion": VERSION, "status": "development UAT candidate",
        "source": {"headless": git_state(HEADLESS), "mcp": git_state(MCP)},
        "headlessJar": {"name": "headless-production.jar", "sha256": JAVA_SHA},
        "maptool": {"version": "1.18.9", "upstreamRevision": "0016acbddd8958a588caa0c8faaee862420251e9",
                    "dependencyLockId": LOCK, "sha256": ENGINE_SHA},
        "build": {"gradleReportSha256": digest(report), "profileSha256": digest(profile),
                  "overlaySha256": report_data["overlaySha256"], "nativePatchSha256": report_data["patchSha256"],
                  "javaMajor": 21, "dotnetTarget": "net10.0", "classpathOrder": ["headless-production.jar",
                  "shared MapTool-1.18.9.jar", "compatibility classes"]},
        "qualification": "HM-06.9 integrated automation and independent Desktop GM acceptance",
        "ownerAcceptanceSession": "96e632bebf3a43a49a56d7268faba24f",
        "limitations": ["Public fog-enabled controlled routes restricted",
                        "Authenticated Player, LAN discovery and general peer execution deferred",
                        "General asynchronous callback effects and initiative writes unqualified",
                        "Ordinary archive save and overwrite remain deferred"],
        "files": dict(sorted(files.items())),
    }
    (output / "package.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    verify(output, engine)
    return output


def verify(package, engine):
    plain(package)
    metadata = json.loads((package / "package.json").read_text(encoding="utf-8"))
    if (metadata["headlessVersion"] != VERSION or metadata["status"] != "development UAT candidate"
            or metadata["headlessJar"]["sha256"] != JAVA_SHA or metadata["maptool"]["sha256"] != ENGINE_SHA
            or metadata["files"]["console/MapTool.Console.dll"] != CONSOLE_SHA
            or metadata["files"]["runtime-owner/MapTool.RuntimeOwner.dll"] != OWNER_SHA):
        raise ValueError("Package manifest identity differs from the admitted development candidate")
    listed = set(metadata["files"]) | {"package.json"}
    actual = {path.relative_to(package).as_posix() for path in package.rglob("*") if path.is_file()}
    if actual != listed:
        raise ValueError("Package inventory differs from the manifest")
    for name, expected in metadata["files"].items():
        path = package / name
        plain(path)
        if digest(path) != expected:
            raise ValueError(f"Package artifact identity differs: {name}")
    if digest(engine) != ENGINE_SHA:
        raise ValueError("Shared immutable engine identity differs")
    return metadata


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--installation-root", type=Path, default=Path(r"F:\Headless-Runtimes"))
    parser.add_argument("--publish-stage", type=Path, help="publish an already reviewed staged package")
    args = parser.parse_args()
    root = args.installation_root
    engine = root / "maptool/1.18.9/assets" / ENGINE_SHA / "MapTool-1.18.9.jar"
    if args.publish_stage is None:
        output = stage(engine)
        print(f"Staged {VERSION}: {output}")
        print(f"Manifest SHA-256: {digest(output / 'package.json')}")
        return
    package = args.publish_stage.resolve(strict=True)
    metadata = verify(package, engine)
    version = root / "headless" / VERSION
    destination = version / JAVA_SHA
    if destination.exists() or destination.is_symlink():
        raise ValueError(f"Existing package will not be replaced: {destination}")
    version.mkdir(parents=True, exist_ok=True)
    plain(version)
    if os.path.splitdrive(str(package))[0].lower() != os.path.splitdrive(str(version))[0].lower():
        raise ValueError("Stage and destination must share a volume for atomic publication")
    package.rename(destination)
    verify(destination, engine)
    print(f"Published {metadata['headlessVersion']}: {destination}")
    print(f"Manifest SHA-256: {digest(destination / 'package.json')}")


if __name__ == "__main__":
    main()
