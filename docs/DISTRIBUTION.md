# Dependency lock and version resolution

Stage 5D.2a supplies a read-only resolver and the first MapTool dependency
lock. Headless `0.1.0-dev.1` is a proposed development version. No package
or validated packaged combination exists. The current production launcher
and accepted loose-class artifact are unchanged.

## Baseline and acquisition metadata

The [1.18.9 lock](../src/MapTool.Headless.Java/distribution/locks/9A5FB5AE7D73965A0F20A208C215790260D42C03BF7089F100DC24D0D23E0314.json)
is derived from the [accepted Stage 5A manifest](PRODUCTION-VALIDATION.md#selected-artifact).
It records the full upstream revision, official standalone JAR, all 297
ordered companion filenames and hashes, expected manifest lookups and Java
21. Windows x64 is the observed baseline. The layout does not presume that
dependency sets for different platforms must differ.

Official RPTools release metadata supplies the standalone JAR URL and hash.
The Windows ZIP URL and published archive hash describe the candidate.
ZIP bytes, extracted member paths and their match to the 297 files remain
unverified. Acquisition is not implemented here. Acquisition metadata does
not establish redistribution clearance.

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
$lockId = '9A5FB5AE7D73965A0F20A208C215790260D42C03BF7089F100DC24D0D23E0314'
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
contents. Session storage and acquisition are separate.

## Verification behavior

The resolver checks the selected target, lock identity and companion ordinals.
It rejects missing or extra files, duplicate names, incorrect order,
substituted bytes and reparse points. Manifest references are evaluated
against the actual declaring JAR directory. Schema 1 accepts simple sibling
JAR names only. It rejects URL, directory and traversal forms.

Nine accepted JAR manifests declare thirteen distinct relative names.
Twelve are absent. `languagesupport-3.3.0.jar` references `rhino-1.7.14.jar`,
which already belongs to the accepted inventory and must resolve to that
verified companion. Other aliases must remain absent. The returned explicit
classpath is standalone followed by the locked companions. The resolver
preserves the original JAR manifests and their lookup behavior.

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
into a disposable external cache and verifies the exact Stage 5A inventory.
It does not download or execute MapTool or populate a permanent cache.
