# Dependency lock and version resolution

Stage 5D.2a supplies a read-only resolver and the first MapTool dependency
lock. The local Headless `0.1.0-dev.1` prototype passed packaged socket-free
IPC validation. Stage 5E.3a produced a separate, archive-verified
`0.1.0-dev.2` development package with the native offline lifecycle.
Stage 5E.6a produced the local `0.1.0-dev.3` development package with native
offline preparation, approved activation, and teardown IPC.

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

### Headless 0.1.0-dev.2 development package

Stage 5E.3a compiled checkpoint `d4d52925ffd16dc5700452f7580943259663f601`
against the verified MapTool 1.18.9 standalone asset using Temurin
`javac 21.0.13.1`. All 262 class paths and hashes matched the accepted
Stage 5E.2b development build. New development versions require an
explicit version and the reviewed clean production manifest digest.
The existing Stage 5A packaging invocation retains its original pin.

```powershell
python -B .\src\MapTool.Headless.Java\distribution\Build-HeadlessProductionJar.py `
    --production-artifact .\artifacts\native-headless\production-33c3a2c66adc4af9b6ede52aa012a96c `
    --version 0.1.0-dev.2 `
    --manifest-sha256 C019764CD8E97E802B9E03BA8D6582EE04FBD7DF6213F4F8495D6E033670F6E9 `
    --dependency-lock 1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F
```

The two archives produced identical SHA-256
`967AA1F0562C5131F6C2616CC1C81CEEDFF400E9B73FB6F02D8E4D2E19AC7385`.
The retained development JAR and its metadata reside under the ignored
`artifacts/distribution/` tree. Each class matches the clean class tree,
and the classpath remains the Headless JAR followed by the official
standalone MapTool JAR. The existing standalone lock and Java 21
requirement apply. The package records the
`native-adapter-json-lines-v1` profile.

The package is partially validated for archive integrity and
reproducibility. The [validation record](PRODUCTION-VALIDATION.md#clean-offline-development-package)
distinguishes accepted development-build offline IPC and connected
fixture evidence from pending installed offline execution, packaged live
connected lifecycle, and packaged macro execution. Stage 5E.3b promoted
`0.1.0-dev.2` alongside the immutable `0.1.0-dev.1` prototype and validated
offline launcher selection with a process double. Actual installed
offline execution remains pending.

### Headless `0.1.0-dev.3` development package

The deterministic packager produced the local prototype under
`artifacts/distribution/`. Select the following identities together.

| Field | Value |
| --- | --- |
| Headless version | `0.1.0-dev.3` |
| Clean Headless revision | `865ec24826659a69d10bfb68608d8472b7c9af76` |
| Package SHA-256 | `79E9B926752BF5FCB0F2CE5F18B13676DE93E700B7579705AD1BFF76029EBE44` |
| Production class-tree SHA-256 | `5FBA1C680A2CFEF29DFD5489632F43338A32080C5EA99C32D247C465B9CB56DF` |
| MapTool version and lock | `1.18.9`, `1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F` |
| Java requirement | External Java 21. Reference Eclipse Temurin `21.0.13.1+2-LTS` on Windows x64. |

The 282-class JAR uses the separate official standalone MapTool JAR.
Its native adapter implements connected and explicit offline startup,
offline library preparation and inspection, and approved activation of
the reviewed marker fixture with bounded teardown. General macro execution
remains unsupported and offline `executionReady` stays `false`.

Overall compatibility is **partially validated**. The package has verified
class equivalence, archive integrity and reproducibility. Installed
`dev.3` startup and activation and packaged live connected lifecycle are
pending. Accepted installed default-campaign startup belongs to
`dev.2`. The installed tools admit the exact dev.3 tuple and expose its
implementation capabilities separately from validation evidence. Launcher
process doubles cover library startup arguments and private approval
forwarding. Dev.3 is installed alongside dev.1 and dev.2, and each remains
selectable by its own identity. See [dev.3 validation](PRODUCTION-VALIDATION.md#headless-dev3-package-validation)
and the [offline activation contract](PROTOCOL.md#offline-library-activation-approval-and-lifecycle).

## Portable installation boundary

### HM-06.P1 interactive development runtime

`0.1.0-dev.4` is an installed **development UAT candidate**. The earlier
`dev.1`–`dev.3` entries are native Java packages; the interactive candidate
adds the qualified RuntimeOwner and Console Release outputs and compatibility
classes. It uses the same immutable version/JAR-digest directory convention,
the standalone-only MapTool 1.18.9 lock and shared hash-verified engine asset.
The older `Install-HeadlessPackage.ps1` admits only its reviewed Java tuples;
`scripts/package-uat.py` stages and verifies the additional interactive
payload before an atomic new-directory publication. Neither tool overwrites
an existing version.

| Identity | SHA-256 |
| --- | --- |
| Headless production JAR | `5F89DCCBE7C3216A557E8CD7DA8F348DBF11383A768C698DF5FC690CF956FBE8` |
| RuntimeOwner Release DLL | `2DCFED1D487DB4F66BF42FD64B01A71297BA8940847B2012051F267BCFC84700` |
| Console Release DLL | `8AF6CD06772928DDF9E3D46AEDA35A60B22BE77101743C3B35B674B58801ED11` |
| Shared MapTool 1.18.9 engine | `23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9` |
| Installed `package.json` | `F056C07B04D9A81B3996B8116ED5D4605F4D1484B1307960F90B12893214A434` |
| Version-level `start-uat.py` | `D1035A6B3659D3E70F3981C47912821A2621ACE2DF31BF61434305D48E45E9E5` |

The installed directory is
`F:\Headless-Runtimes\headless\0.1.0-dev.4\5F89DCCBE7C3216A557E8CD7DA8F348DBF11383A768C698DF5FC690CF956FBE8`.
Its `package.json` records the Headless and MCP Git revisions, uncommitted
working-tree file inventory at packaging time, Gradle report and profile
hashes, and SHA-256 for every copied file. The Headless revision was
`2bb003e66b83b6f2d41e99275fa81f883c7ab8fc`; MCP was
`cd8bdb644d5ca23c85c75f3ed7871f277006461b`. The package includes
uncommitted HM-06 implementation and console changes. Those bytes must not
be attributed solely to the published revisions. No credentials or local
configuration were copied.

The version-level `start-uat.py` pins the exact package manifest before
delegating to the packaged launcher. From any PowerShell directory, with
Python 3 and a Java 21 JDK:

```powershell
$version = 'F:\Headless-Runtimes\headless\0.1.0-dev.4'
py -3 "$version\start-uat.py" --scenario blank-campaign --java-home $env:JAVA_HOME
# Or start application services without a campaign:
py -3 "$version\start-uat.py" --scenario services-only --java-home $env:JAVA_HOME
# Optional detailed diagnostics:
py -3 "$version\start-uat.py" --scenario blank-campaign --java-home $env:JAVA_HOME --verbose
# Reviewed archive input, if available:
py -3 "$version\start-uat.py" --scenario campaign-archive --campaign 'F:\GitHub\Maptool MCP\TestCampaign.cmpgn' --java-home $env:JAVA_HOME
```

`campaign-archive` also remains available with `--campaign` naming an
existing reviewed callback-free archive. This archive is an input supplied
by the owner, not a dependency on a repository build output. The installed
launcher verifies every packaged payload and the shared engine at each
start. It launches from package paths, attaches the existing console, and
uses `F:\Headless-Runtimes\sessions\0.1.0-dev.4\<session-id>` for isolated
data, temporary files, logs and process IPC. Type `detach` to request
RuntimeOwner shutdown and verify Java exit. Python, Java 21 and the .NET 10
runtime remain external prerequisites. Package-mode artifact override
arguments are rejected; the package's `--help` still lists the development
launcher's repository-only override options.

The final version-level-launcher smoke session
`F:\Headless-Runtimes\sessions\0.1.0-dev.4\e22ef778830b4e97b17bd40566d07cfa`
observed Java `ApplicationReady`, personal GM `Established`, native
`getTokens('json')` returning `[]`, immediate verbose switching,
`file_new` confirmation/cancellation, `file_open` usage recognition, and
confirmed RuntimeOwner/Java exit. Process inspection observed the Console
and RuntimeOwner executables under the installed digest directory and Java
21 from the external JDK. `inputs.json` names installed artifacts;
the session contains independent lifecycle logs. The first piped smoke
attempt reached the console before readiness, so its command rejections
are not feature failures or acceptance evidence. An unsigned PowerShell
wrapper was blocked by the machine's execution policy; the final Python
entry point requires no policy change. HM-06.3A's focused
automated qualification is reused; owner same-GUID UAT remains pending.

For later development versions: validate the matching Java and .NET
artifacts, review the source/working-tree provenance, stage with the
version-specific packaging script, inspect its manifest and payload, publish
to a new immutable version directory, place a version-level Python entry
point pinned to that manifest, and smoke-test that installed directory.
Retain previous versions. No automatic update service is used.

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
remains external. The installed launcher uses writable session storage
beneath the selected root. Polished setup remains a separate increment.

### Promote and resolve a reviewed development version

Use Windows PowerShell 5.1 from the Headless checkout. Select an existing
installation root with the verified standalone baseline already in place.

```powershell
$tools = '.\src\MapTool.Headless.Java\distribution'
$root = 'F:\Headless-Runtimes'
$pin = @{
    Version = '0.1.0-dev.2'
    PackageSha256 = '967AA1F0562C5131F6C2616CC1C81CEEDFF400E9B73FB6F02D8E4D2E19AC7385'
    LockId = '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F'
}
$developmentPackage = '<directory containing the verified development JAR and package.json>'
& "$tools\Install-HeadlessPackage.ps1" @pin -InstallationRoot $root -PackageDirectory $developmentPackage
& "$tools\Install-HeadlessPackage.ps1" @pin -InstallationRoot $root
```

The installer admits only reviewed version, package digest, and lock tuples.
The first command verifies both package and metadata digests, verifies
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
the shared standalone asset. Both development versions use the same
`maptool/1.18.9/assets/<standalone-sha256>/MapTool-1.18.9.jar` and the same
standalone-only lock. Selecting a version never updates the other
installation. Neither command launches Java.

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

Both versions use `native-adapter-json-lines-v1`, Java 21 and Windows x64.
Both indexes are `partially-validated`. The unchanged `0.1.0-dev.1` index
predates `startupModes` and resolves as connected-only. The
`0.1.0-dev.2` index explicitly admits `connected` and `offline`.
Its evidence records deterministic package verification and both the
guarded offline IPC and socket-free connected fixture results from the
equivalent development class tree. Installed native offline execution,
packaged connected lifecycle and packaged macro execution are untested.
The reference development environment is Eclipse Adoptium Temurin
21.0.13.1+2-LTS on Windows x64.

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

## Start the installed prototype

For a source-independent launch, copy the following four PowerShell files
from the distribution directory into `<installation-root>/tools/`.

- `Start-Headless.ps1`
- `Install-HeadlessPackage.ps1`
- `MapToolDependencies.ps1`
- `StandaloneAcquisition.ps1`

Use the same revision of all four tools for every selected package.
The launcher uses the installed package's lock and index. Launch tooling
does not need the development package, source checkout or desktop MapTool.
From any working directory, start Windows PowerShell 5.1 with the
absolute script path and an exact selection. This example assumes that
the caller has already configured and authorized a native server session.

```powershell
$root = 'F:\Headless-Runtimes'
$script = Join-Path $root 'tools\Start-Headless.ps1'
$powershell = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
& $powershell -NoProfile -NonInteractive -File $script `
    -InstallationRoot $root -Version '0.1.0-dev.1' -MapToolVersion '1.18.9' `
    -PackageSha256 'E724DC195C03E4ACCB553C44F78BA6969891A90CB46D9BECC3D7AFB02ED51072' `
    -LockId '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F' `
    -JavaHome 'C:\path\to\jdk-21' -AllowExperimental -ForwardGmCredential
```

Use `-JavaExecutable` for a direct executable path, or omit both Java
options to discover candidates via `JAVA_HOME` and `PATH`. Discovery
prefers a compatible Adoptium or Temurin candidate, then uses the first
compatible candidate. Explicit selections fail if incompatible. The
launcher requires Windows x64 Java 21 and records the reported vendor,
runtime version and architecture. It accepts compatible patch versions
without qualifying them as tested. The only runtime classpath is the
verified installed Headless JAR followed by the locked standalone JAR.

### Select offline mode

Connected remains the default. Use `-Mode Connected` to select it
explicitly. Use `-Mode Offline` with the exact reviewed `dev.2` or `dev.3`
selection to forward the native `--mode offline` argument. The example
uses the accepted installed `dev.2` pin. Select the [dev.3 tuple](#headless-010-dev3-development-package)
only after owner-authorized promotion.

```powershell
& $powershell -NoProfile -NonInteractive -File $script `
    -InstallationRoot $root -Version '0.1.0-dev.2' -MapToolVersion '1.18.9' `
    -PackageSha256 '967AA1F0562C5131F6C2616CC1C81CEEDFF400E9B73FB6F02D8E4D2E19AC7385' `
    -LockId '1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F' `
    -JavaHome 'C:\path\to\jdk-21' -AllowExperimental -Mode Offline
```

Offline mode excludes inherited host, port, username, GM credential and
mutation settings. Combining offline mode with `-ForwardGmCredential`
fails before a session is created. The launcher prepares a fresh, empty
native data directory and keeps launcher diagnostics and Java temporary
files in separate session locations. See the
[offline IPC contract](PROTOCOL.md#explicit-offline-mode).

### Dev.3 capability metadata

Resolution returns `StartupModes` and, for dev.3,
`ImplementedCapabilities`, `Capabilities`, and `ValidationStatus`. The
installed compatibility index distinguishes native default-campaign
creation, library preparation and inspection, explicit activation,
initialization reporting, and teardown from their validation status.
The guarded development cases supply the activation and teardown
evidence. Installed dev.3 startup and library lifecycle and packaged
live connected lifecycle remain pending. General-purpose macro
execution is unsupported. The launcher checks the exact admitted index
before starting Java, so edited capability claims cannot grant authority.

The independently copied launcher tools still use the same two-JAR
classpath beneath the selected root. Offline mode excludes inherited
connection settings and the GM credential.

### Offline library authorization

For the exact admitted dev.3 package, append these options to the installed
launch command in explicit `-Mode Offline`:

| Launcher parameter | Value |
| --- | --- |
| `-LibraryInput` | Absolute local drive path to the reviewed `.mtlib` |
| `-LibrarySha256` | Expected archive SHA-256 as 64 hexadecimal characters |
| `-LibraryNamespace` | Exact native library namespace |
| `-LibraryVersion` | Exact native library version |

Supply all four options together. The launcher verifies the file digest
before creating a session, and Java independently verifies the staged
bytes and native identity. Offline startup can also omit the entire set.
Preparation alone grants no activation authority.

For the [reviewed activation fixture](PROTOCOL.md#offline-library-activation-approval-and-lifecycle),
an authorized supervisor supplies a fresh 64-hex-character token as a
PowerShell `SecureString` using `-ActivationApproval`. For an interactive
invocation, capture it with `Read-Host -AsSecureString` and splat the
secure object into the script from the same PowerShell process. The
supervisor must retain access to the same token for the private activation
IPC request. Keep the token out of command lines, shell history, transcripts,
logs and IPC traces. The launcher supplies the fixture's pinned startup
asset key and forwards the token only in the owned Java runtime environment.
Native preparation derives the actual key; the request must use the prepared
identity. Java expires the approval after two minutes and consumes it on
the first accepted request. Installed activation qualification remains
pending.

### Process and session contract

Consumers start a dedicated launcher process with operating-system
stdin, stdout and stderr pipes. Write UTF-8 JSON lines without a BOM to
stdin and drain stdout and stderr concurrently. Native stdout and stderr
inherit the corresponding pipes directly. Stdout carries native IPC
without a launcher banner, and stderr carries launcher and Java
diagnostics. The launcher sends input bytes in order and flushes chunks
while keeping the native stdin pipe open.

Send the existing JSON-lines `shutdown` request and wait for the native
acknowledgment and launcher exit. On consumer stdin EOF, the launcher
closes native stdin and allows ten seconds for exit. An overdue owned
process is terminated with a further five-second exit-verification
deadline. A shutdown timeout returns 124 after confirmed termination.
Ordinary child exits propagate the native status. The launcher owns
its Java process. Consumers own the launcher and should use shutdown
and close stdin for cancellation. Forced termination of the launcher
itself can interrupt cleanup and does not guarantee child exit.

Each session has a unique `sessions/<id>/` directory beneath the
installation root, containing `home/`, `tmp/`, `data/`, `logs/` and
`java.txt`. The home includes session-specific roaming and local
application data. Successful sessions are removed after process exit.
Failed sessions are retained and their paths appear on stderr.

The Java child receives a fresh environment with basic Windows paths
and session storage. `CLASSPATH` and JVM injection variables are
excluded. Native `MAPTOOL_HOST`, `MAPTOOL_PORT` and `MAPTOOL_USERNAME`
are forwarded from the launcher's environment when present.
`-ForwardGmCredential` explicitly forwards `MAPTOOL_GM_PASSWORD` in
the runtime child's environment only. The Java version probe receives
neither credentials nor connection settings. The launcher supplies no
native mutation-control argument.

Stage 5D.4b used a process double for supervision. Stage 5D.4c verified
native entry-point execution with a controlled missing-configuration
rejection. Stage 5E.3b used a process double for explicit offline
selection, then independently resolved both installed prototypes.
Stage 5E.3c accepted installed offline startup for `dev.2`.
Installed `dev.3` startup and activation and packaged live connected
lifecycle remain pending. General macro execution is unsupported.

### HM-06.P2 installed dev.5

Run from PowerShell with Java 21 selected in JAVA_HOME.

```powershell
$launch = 'F:\Headless-Runtimes\headless\0.1.0-dev.5\start-uat.py'
py -3 $launch --scenario blank-campaign --java-home $env:JAVA_HOME
py -3 $launch --scenario campaign-archive --java-home $env:JAVA_HOME --campaign 'F:\GitHub\Maptool MCP\pf2eTestCampaign.cmpgn'
```

Run one command per session. The launcher verifies the manifest, packaged files and shared MapTool engine. It prints an isolated log and state directory under `F:\Headless-Runtimes\sessions\0.1.0-dev.5`. Enter `detach` for graceful shutdown. Application networking is the default. Use `--offline` for isolation and `--scenario reviewed-campaign-archive --offline` with a reviewed archive to exercise the explicit fixture path.

After ApplicationReady, enter `file_connect_to_server`, enter your username and use the masked password dialog. Select Direct with `2`. Enter the host by itself, then enter the port separately. The default port is 51234.
