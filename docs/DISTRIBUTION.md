# Dependency lock and version resolution

Stage 5D.2a supplies a read-only resolver and the first MapTool dependency
lock. Headless `0.1.0-dev.1` is a proposed development version. A local class-only prototype exists.
The prototype has passed packaged socket-free IPC validation. The current
production launcher and accepted loose-class artifact are unchanged.

## Baseline and acquisition metadata

The [standalone-only lock](../src/MapTool.Headless.Java/distribution/locks/1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F.json)
is the preferred production dependency baseline. It pins the official MapTool
1.18.9 standalone JAR, upstream revision, and Java 21, with an explicitly empty
companion inventory. Windows x64 is the validated environment. The
[accepted standalone-only checks](PRODUCTION-VALIDATION.md#standalone-jar-only-validation)
cover the loose-class artifact. Stage 5D.3b.1 separately verified packaged
socket-free equivalence.

The [full companion lock](../src/MapTool.Headless.Java/distribution/locks/9A5FB5AE7D73965A0F20A208C215790260D42C03BF7089F100DC24D0D23E0314.json)
preserves the original 297 ordered companion identities from the Stage 5A
manifest for comparison and rollback. Both locks target MapTool 1.18.9 and
share the same standalone asset. MapTool version alone does not select a lock.

The explicit acquisition command below downloads only the official standalone
JAR from RPTools GitHub and verifies its exact SHA-256 before cache admission. The Windows ZIP candidate and published
hash remain in the historical full lock. Its extracted members were never
verified, and the ZIP is outside the preferred acquisition plan. Any additional
dependency requires demonstrated need, a pinned identity, and owner approval.
The intended distribution uses a separate Headless JAR, the official standalone
JAR with its embedded native libraries and resources, external Java, and
verification and launch metadata. Restricted test support remains optional
and separately selected. Acquisition metadata does not confer redistribution
clearance.

## Official standalone acquisition

From the Headless root in Windows PowerShell 5.1, with Windows curl available:

```powershell
.\src\MapTool.Headless.Java\distribution\Install-MapToolStandalone.ps1 `
    -Target 1.18.9 `
    -LockId '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F' `
    -CacheRoot 'F:\Headless-Runtimes'
```

Choose an external cache root outside source repositories. The example path
is a local choice. This command supports only the exact approved lock and
official GitHub standalone asset. It uses normal HTTPS verification, bounded
connection and transfer time, and HTTPS-only redirects. It verifies the
whole JAR in an owned staging directory before moving that directory into
the immutable SHA-256 location. Concurrent publication can reuse only a
fully verified winning entry. A corrupt existing entry is rejected without
replacement. Failed transfers are not retried, and the repository JAR is
never used as a fallback. Owned partial files are cleaned up.

Resolution stays read-only and does not initiate acquisition. The
standalone-only result contains exactly one JAR and no companion entries.
No desktop installation, installer, Windows ZIP, bundled executable, or
bundled Java runtime is required or acquired. Stage 5D.2d verifies acquisition
and resolution only. It does not qualify the packaged Headless runtime.

## Java compatibility

Java 21 is required. Eclipse Temurin is preferred. The reference validation
environment is Eclipse Adoptium Temurin 21.0.13.1+2 on Windows x64. Other
compatible Java 21 distributions are permitted and require their own
qualification when compatibility is claimed. The reference patch version
is not a runtime-selection requirement. Setup does not download, install,
or bundle Java. See the [Java compatibility policy](../src/MapTool.Headless.Java/distribution/java-compatibility.json).
Record the actual vendor, runtime version, OS and architecture in validation
evidence separately from immutable MapTool dependency identity.

Microsoft OpenJDK and Apache Ant previously encountered a compatibility issue
during an upstream MapTool Gradle build. This is a development toolchain
observation. The exact diagnostic was not available in the reviewed records.
It does not establish Microsoft OpenJDK incompatibility with Headless runtime
execution or explain desktop rendering issues.

## Identity and explicit selection

Schema 1 records `lockId`, `target` (kind, version or full commit, upstream
revision), `requirements`, `standalone`, `companions`, `acquisition` and
`provenance`. Each JAR has a filename, uppercase SHA-256 and an ordered
manifest reference array. Companions have consecutive one-based ordinals.

The lock ID is uppercase SHA-256 over UTF-8 records separated by LF with
no terminal LF. The first record is `headless-maptool-dependency-lock-v1`,
then `target <kind> <version> <upstreamRevision>` and `java 21`. Append
`jar <ordinal> <name> <sha256>` for the standalone at ordinal zero and each
companion in order. After each JAR record append its declared references as
`<expected> <name>` in manifest order. Expected states are `absent` and
`locked-companion`. Physical paths, JSON formatting, observed platform,
acquisition observations and provenance are excluded from this runtime
content identity. Acquisition must authenticate and validate its metadata
separately before using it for setup.

From the Headless root in Windows PowerShell 5.1:

```powershell
$lockId = '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F'
& {
    . .\src\MapTool.Headless.Java\distribution\MapToolDependencies.ps1
    Resolve-MapToolDependencies -TargetKind release -Target 1.18.9 -LockId $lockId -CacheRoot 'C:\Headless-Runtimes'
}
```

Resolution requires an existing external cache and a trusted lock catalog.
The default catalog is the adjacent `locks` directory. The optional
`LockDirectory` parameter selects a different trusted catalog. A release is
an exact numeric version. A development target uses `-TargetKind development`
and a full lowercase upstream commit in both the target and upstream
revision fields. No fallback or experimental version selection is implicit.

```text
<cache-root>/maptool/<release-version>/
  assets/<standalone-sha256>/<standalone-name>
  dependencies/<lock-id>/companions/<exact inventory>
<cache-root>/maptool/development/<full-commit>/
  assets/<standalone-sha256>/<standalone-name>
  dependencies/<lock-id>/companions/<exact inventory>
```

Use an external cache outside source repositories. Consumers can reuse the
same verified target and lock. This resolver only reads and verifies cache
contents. For the standalone-only lock, create the lock-specific
`companions` directory with no entries. The resolver checks that directory
and returns only the standalone JAR. It does not consult an installed app
directory or try the full lock. Session storage and acquisition are separate.

## Verification behavior

The resolver checks the selected target, lock identity and companion ordinals.
It rejects missing or extra files, duplicate names, incorrect order,
substituted bytes and reparse points. Manifest references are evaluated
against the actual declaring JAR directory. Schema 1 accepts simple sibling
JAR names only. It rejects URL, directory and traversal forms.

The original full lock includes nine manifests with thirteen distinct relative names.
Twelve are absent. `languagesupport-3.3.0.jar` references `rhino-1.7.14.jar`,
which already belongs to the accepted inventory and must resolve to that
verified companion. Other aliases must remain absent. The returned explicit
classpath is standalone followed by the locked companions. The resolver
preserves the original JAR manifests and their lookup behavior.

## Reproducible development package

From the Headless root, use Python to package the accepted Stage 5A classes:

```powershell
python -B .\src\MapTool.Headless.Java\distribution\Build-HeadlessProductionJar.py `
    --production-artifact .\artifacts\native-headless\production-3f7d1b175d3a41769350ea5bb8d5eb5f `
    --dependency-lock 1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F
```

The packager verifies the accepted manifest and class tree before building
twice in distinct scratch locations. It retains one verified result and
its metadata in a unique, Git-ignored `artifacts/distribution/` review
directory. All 259 class paths and bytes are preserved. Entries are sorted
by path with the DOS epoch timestamp, fixed regular-file permissions and
ZIP Stored encoding. There are no additional archive entries, including no
manifest, service descriptors, nested JAR, or native libraries.

`package.json` binds the JAR digest to the Stage 5A source revision and
clean provenance, class tree, standalone lock, MapTool identity and Java 21.
`verification.json` records both build digests, every class hash, and the
reference Temurin environment separately. This is a local integrity record.
The package is a development prototype, without a public release version
or published URL. Generated JARs stay out of Git. GitHub Releases is the
intended later channel for compiled Headless JARs.

For eventual runtime use, launch `net.rptools.maptool.headless.NativeAdapter`
with an explicit classpath ordered as `headless-production.jar`, then the
verified official `MapTool-1.18.9.jar`. The latter remains a separate asset.
The existing JSON-lines contract is unchanged. Java 21 remains required,
with Temurin preferred. Stage 5D.3a verifies archive integrity and
reproducibility. Stage 5D.3b.1 matched all nine parsed JSON-lines messages
from the accepted loose-class smoke, including passive readiness,
NPC inspection and shutdown. Packaged connected operation and macro execution
remain untested.

## Portable installation boundary

Use one configurable, user-selected installation root for runtime assets.
`F:\Headless-Runtimes` is the owner's current selection. By default the
versioned Headless packages, official MapTool JARs, optional dependencies,
test support, configuration, logs and sessions must all reside under that
root. Keep the existing versioned directory and dependency identities so
multiple compatible versions can coexist and share a verified asset. Prefer
relative internal paths for relocation. Keep installed release payloads
immutable and session storage writable and separate within the root.

The installation requires no registry entries, administrator rights,
system-wide environment changes or desktop MapTool installation. Java
remains external. Launcher, session management and polished setup remain
separate increments. Future configuration, logs and sessions default to
writable locations beneath the selected root.

### Promote and resolve the prototype

Use Windows PowerShell 5.1 from the Headless checkout. Select an existing
installation root with the verified standalone baseline already in place.

```powershell
$tools = '.\src\MapTool.Headless.Java\distribution'
$root = 'F:\Headless-Runtimes'
$pin = @{
    Version = '0.1.0-dev.1'
    PackageSha256 = 'E724DC195C03E4ACCB553C44F78BA6969891A90CB46D9BECC3D7AFB02ED51072'
    LockId = '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F'
}
$developmentPackage = '<directory containing the verified development JAR and package.json>'
& "$tools\Install-HeadlessPackage.ps1" @pin -InstallationRoot $root -PackageDirectory $developmentPackage
& "$tools\Install-HeadlessPackage.ps1" @pin -InstallationRoot $root
```

The first command verifies the admitted package and metadata digests, verifies
the existing standalone asset, and publishes the package in one directory
rename. It leaves the development package in place and reuses the installed
MapTool JAR. A concurrent installer can reuse a verified winner. The installer
rejects an invalid immutable entry without replacement. Recoverable failures
clean up the owned staging directory. An abrupt process termination can leave
a hidden `.promote-*` stage for review. Exact selection ignores staging
directories.

```text
<installation-root>/
  headless/<headless-version>/<headless-jar-sha256>/
    headless-production.jar
    package.json
    <lock-id>.json
    compatibility-index.json
  maptool/<maptool-version>/
    assets/<standalone-sha256>/MapTool-1.18.9.jar
    dependencies/<lock-id>/companions/
```

The second command resolves and verifies an installed combination without
writes. The three PowerShell files (`Install-HeadlessPackage.ps1`,
`MapToolDependencies.ps1`, and `StandaloneAcquisition.ps1`) can run from
a separate tools directory, including one beneath the installation root.
Only promotion needs the development package and the adjacent trusted lock
catalog. Installed resolution uses the lock shipped with the package.
Invoke the entry point with `&` so strict mode stays in the script scope.
The resolved classpath contains the installed Headless JAR followed by
the shared standalone asset. Neither command launches Java.

### Compatibility selection and evidence

Each immutable package has one index conforming to the
[compatibility schema](../src/MapTool.Headless.Java/distribution/compatibility-index.schema.json).
Per-package indexes allow future versions to coexist without shared index
updates. Select by exact Headless version, JAR SHA-256 and dependency lock.
Resolution checks the admitted index including its installation-relative
package and lock references. The lock pins the MapTool 1.18.9 asset. The
combination ID hashes the `headless-compatibility-v1` prefix, Headless
version and digest, target kind and version, lock ID, IPC profile, OS,
architecture and Java major as UTF-8 LF-separated records with no
terminal LF. Capability observations are excluded from that ID.

The current combination uses `native-adapter-json-lines-v1`, Java 21 and
Windows x64. Its overall status is `partially-validated`. The accepted
socket-free evidence used Eclipse Adoptium Temurin 21.0.13.1+2-LTS.
Packaged connected lifecycle and macro execution are each `untested`.
Other compatible Java 21 distributions are permitted and need separate
qualification for compatibility claims.

## Focused check

`Test-MapToolDependencies.ps1` uses disposable synthetic inputs.
`-VerifyStage5ABaseline` also copies the accepted standalone JAR and companions
into a disposable external cache, verifies the exact Stage 5A inventory, and
resolves both lock identities against the same standalone file.
It does not download or execute MapTool or populate a permanent cache.

`Test-HeadlessPackageInstallation.ps1` uses disposable, same-volume roots
and temporary hard links to the verified MapTool asset. Use Windows
PowerShell 5.1 for the installation checks and supply a PowerShell 7
executable with `-SchemaPowerShell` for the compatibility schema check.
The test performs no Java or MapTool work.
