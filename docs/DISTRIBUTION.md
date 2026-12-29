# Dependency lock and version resolution

Stage 5D.2a supplies a read-only resolver and the first MapTool dependency
lock. Headless `0.1.0-dev.1` is a proposed development version. A local class-only prototype exists.
No packaged runtime combination has been validated. The current production launcher
and accepted loose-class artifact are unchanged.

## Baseline and acquisition metadata

The [standalone-only lock](../src/MapTool.Headless.Java/distribution/locks/1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F.json)
is the preferred production dependency baseline. It pins the official MapTool
1.18.9 standalone JAR, upstream revision, and Java 21, with an explicitly empty
companion inventory. Windows x64 is the validated environment. The
[accepted standalone-only checks](PRODUCTION-VALIDATION.md#standalone-jar-only-validation)
cover the loose-class artifact. Packaging equivalence remains untested.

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
. .\src\MapTool.Headless.Java\distribution\MapToolDependencies.ps1
$lockId = '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F'
Resolve-MapToolDependencies -TargetKind release -Target 1.18.9 -LockId $lockId -CacheRoot 'C:\Headless-Runtimes'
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
with Temurin preferred. This increment verifies archive integrity and
reproducibility. It has not executed the package or qualified packaged IPC,
connected behavior or reviewed restricted PF2e support.

## Portable installation boundary

Use one configurable, user-selected installation root for runtime assets.
`F:\Headless-Runtimes` is the owner's current selection. By default the
versioned Headless packages, official MapTool JARs, optional dependencies,
test support, configuration, logs and sessions must all reside under that
root. Keep the existing versioned directory and dependency identities so
multiple compatible versions can coexist and share a verified asset. Prefer
relative internal paths for relocation. Keep installed release payloads
immutable and session storage writable and separate within the root.

An installation should require no registry entries, administrator rights,
system-wide environment changes or desktop MapTool installation. Java
remains external. The launcher and setup increments will implement
installation and runtime promotion. The development packager does not
install, relocate or copy existing verified runtime assets.

## Compatibility index foundation

The [compatibility schema](../src/MapTool.Headless.Java/distribution/compatibility-index.schema.json)
describes actual combinations with immutable release and dependency references,
exact target, environment and IPC contract. Release manifests own payload
and source identity, dependency locks own dependency identity, and consumer
pins belong to their respective consumers. Headless owns the index. Its
capability records distinguish evidence scopes and statuses, including
automated checks and owner UAT. Future index readers must check reference
containment, identities and unique combination IDs in addition to schema
shape. No packaged compatibility record is emitted in this increment.

## Focused check

`Test-MapToolDependencies.ps1` uses disposable synthetic inputs.
`-VerifyStage5ABaseline` also copies the accepted standalone JAR and companions
into a disposable external cache, verifies the exact Stage 5A inventory, and
resolves both lock identities against the same standalone file.
It does not download or execute MapTool or populate a permanent cache.
