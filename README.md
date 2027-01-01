# Headless MapTool

> **Early development.** Headless MapTool is an unstable native runtime and is
> not recommended for production gameplay. Individual native capabilities
> have passed focused validation. Complete framework compatibility is still
> unqualified.

Headless MapTool runs the native MapTool Java client without the desktop frame. The standalone production launcher exposes the native session through JSON lines over standard input and output. The supported baseline is MapTool **1.18.9** on Windows with Java 21, PowerShell and Git. The standalone Java workflow requires no .NET build.

## Build and launch

For development use the [Gradle build and focused tests](docs/GRADLE.md).
The verified runtime cache and a source ZIP or sparse source directory
suffice. See [desktop and Headless startup](docs/STARTUP-RECONCILIATION.md)
for the lifecycle comparison and proposed next increment.

### Independent interactive UAT on Windows

Use Windows PowerShell, Python 3.11 or later, the Java 21 JDK in
`JAVA_HOME`, and the .NET 10 RuntimeOwner and console Release builds
from the sibling Maptool MCP checkout. From the Headless checkout, the
launcher uses the verified Gradle JAR, matching compatibility report and
guard classes. Existing checkpoint outputs can be reused. For a fresh
checkout with the pinned cache and source already provisioned, prepare
the outputs as follows. The paths shown are the local checkpoint paths.

```powershell
Set-Location 'F:\GitHub\Headless MapTool'
$inputs = @(
    '-PmaptoolVersion=1.18.9'
    '-PmaptoolCache=F:\Headless-Runtimes'
    '-PmaptoolSource=F:\GitHub\maptool-upstream-0016acbddd8958a588caa0c8faaee862420251e9'
)
.\gradlew.bat --offline --no-daemon @inputs jar compileCompatibilityJava startupCompatibility
dotnet build '..\Maptool MCP\src\MapTool.RuntimeOwner\MapTool.RuntimeOwner.csproj' -c Release
dotnet build '..\Maptool MCP\src\MapTool.Console\MapTool.Console.csproj' -c Release
```

Use the [Gradle input setup](docs/GRADLE.md#inputs) for first-time cache
and wrapper preparation. Launch one scenario at a time from the Headless checkout.

```powershell
$engineJar = 'F:\Headless-Runtimes\maptool\1.18.9\assets\23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9\MapTool-1.18.9.jar'
py -3 .\scripts\launch-uat.py --help
py -3 .\scripts\launch-uat.py --scenario blank-campaign --java-home $env:JAVA_HOME --engine-jar $engineJar
py -3 .\scripts\launch-uat.py --scenario services-only --java-home $env:JAVA_HOME --engine-jar $engineJar
$campaign = 'F:\GitHub\Maptool MCP\TestCampaign.cmpgn'
py -3 .\scripts\launch-uat.py --scenario campaign-archive --campaign $campaign --java-home $env:JAVA_HOME --engine-jar $engineJar
```

Use the path options in
`--help` for a different checkout or build location. The launcher uses
trusted local build outputs and checks the JARs against the pinned engine
lock and the matching Gradle report.

An attached terminal starts with concise output. Enter `verbose on` to show
runtime-event and lifecycle diagnostic JSON immediately, `verbose off` to
return to concise output, or `verbose` to inspect the setting. Pass
`--verbose` to the launcher to show diagnostics from startup. Redirected
console output retains the existing machine-readable format by default;
`--normal-output` explicitly selects concise output when capturing a session.
These settings affect only that console's presentation. Full diagnostics
remain in the session logs, and native MTScript results remain unchanged.

In the blank campaign, wait for Java's `ApplicationReady`. Then enter the
following commands one at a time. Expect ready status, campaign `Default`
with map `Grasslands`, the empty token array `[]`, a native function error
for the malformed JSON, and finally a shutdown confirmation.

```text
get_status
get_campaign_info
[r: getTokens('json')]
expr getTokens('json', '{invalid')
detach
```

In a disposable blank-campaign personal GM session, the console also supports
`file_new`, `file_open "<absolute-path-to-campaign.cmpgn>"`, and
interactive `file_connect_to_server` with no command arguments.
Application console commands use snake_case; native MTScript function names
retain MapTool's registered spelling. The older space-separated File forms
are rejected with usage guidance.
File Open accepts quoted Windows paths with spaces. It opens a clean campaign
without a discard prompt and asks `Continue? [y/N]` when MapTool reports the
current campaign dirty. Enter or `n` cancels without replacement. Ordinary
authorized File Open uses MapTool's native archive and embedded-library
validation without a Headless reviewed-hash gate. Use `get_campaign_info`,
`list_maps`, `get_current_map`, and `[r: getTokens('json')]` after Open, then
`detach`. Same-GUID reopening passed focused validation. The command does
not authorize saving or overwriting archives. See [HM-06.5 evidence](docs/HM-06.md#hm-065--general-native-file-open-owner-review).

In services-only, wait for `ApplicationReady`, enter `get_status` and
check for application mode with no established campaign or connection.
Enter `detach` to finish. An explicitly requested campaign query during
startup can show `state_unavailable` until Java is ready; the console hides
its own routine initial query in concise mode.

For campaign archives, wait for the startup progress and Java's
`ApplicationReady`. Enter these commands one at a time.

```text
get_status
get_campaign_info
list_maps
get_current_map
[r: getTokens('json')]
detach
```

Expect campaign `TestCampaign`, two maps, saved selection on `Map2` and
three token IDs from `getTokens('json')`. In `get_current_map`, the
`tokenIds` array holds the current selection, so a newly opened map can
have an empty selection. Use `list_tokens <mapId>` for map inventory. The reviewed HM-04.3 save is also supported
at `artifacts\hm04-3-save-validation\session\output\hm04-3-validation.cmpgn`.
Pass its path as `--campaign` to test the saved version, where Map2's
player alias is `HM-04.3 saved witness`. Ordinary `campaign-archive` startup
uses the same native loader as `file_open`. Startup errors leave the
application unavailable. Campaign sources are opened read-only.
Use `--scenario reviewed-campaign-archive --offline` to opt into the
historical two-hash fixture explicitly.

Each run prints its own `artifacts/interactive-uat/<session-id>/` directory.
Look in `logs/` for Java application logs, `owner.stderr.log` for owner
diagnostics, `artifacts/native-headless/lifecycle/` within the session for
structured lifecycle logs, and `inputs.json` for artifact identities.
The terminal displays console results and errors. On detach, the launcher
requests shutdown through RuntimeOwner and waits for its Java cleanup
result. Ctrl+C requests the same owner stop. A failure or incomplete
shutdown returns a nonzero exit and points to the logs.

The launcher uses disposable session data and allows native application
networking by default. Use `--offline` for explicitly offline testing.
Both modes retain session filesystem protections.
Archive startup establishes a personal GM session. A focused disposable loopback test
qualified a direct remote GM connection and readback through
`file_connect_to_server`; connected MTScript, LAN discovery, authenticated
Player, full remote framework compatibility, and archive save or overwrite through the
launcher remain deferred. The owner independently accepted all three
launcher scenarios. [Owner UAT and status semantics](docs/HM-04.md#hm-045a-owner-uat-and-status-consistency)

### Existing production artifact workflow

Use a Java 21 JDK, the pinned upstream source checkout, the official standalone MapTool JAR at the repository root as `MapTool-1.18.9.jar`, and the installed MapTool app directory for companion JARs. The standalone JAR and the installed application's `MapTool.jar` have different roles. Do not substitute one for the other. See the [dependency provenance](third_party/maptool/1.18.9/provenance.md) and [build instructions](src/MapTool.Headless.Java/README.md#build-and-test).

Run from the repository root in Windows PowerShell:

```powershell
$native = @{
    JavaHome = 'C:\path\to\jdk-21'
    MapToolApp = 'C:\path\to\installed-maptool-app'
    UpstreamSource = 'C:\path\to\pinned-maptool-source'
}
.\src\MapTool.Headless.Java\Invoke-NativeClient.ps1 @native -Action BuildProduction
```

For an authorized read-only session, provide `MAPTOOL_HOST`, `MAPTOOL_PORT`, `MAPTOOL_USERNAME` and `MAPTOOL_GM_PASSWORD` in the launching process environment. Supply the credential through the owner-approved secure mechanism. Select the directory printed by the build:

```powershell
.\src\MapTool.Headless.Java\Start-NativeProduction.ps1 -ProductionArtifact 'C:\path\to\production-artifact' -JavaHome $native.JavaHome -MapToolApp $native.MapToolApp
```

The launcher verifies the artifact before starting Java. Wait for native readiness before querying campaign state. See the [process interface](docs/PROTOCOL.md) for request and shutdown semantics and the [testing guide](docs/TESTING.md) before connecting to a test server.

## Framework regression objective

Automated MapTool framework regression is a first-class Headless objective.
The intended workflow builds an updated .mtlib, starts a disposable native
Headless runtime, loads a known campaign fixture, and loads and initializes
the newly built library. The runner then executes actual native MapTool
macros with deterministic inputs, checks expected gameplay and state changes,
reports results, and disposes of the runtime. The workflow is intended to
run without a desktop MapTool server, an MCP host, or repeated manual imports.

PF2e is a qualification target. Standalone builds and read-only launches do
not require it. A historical, restricted rehearsal demonstrated native
initialization and stored Use Action with its pinned fixture. The current
blank-campaign qualification has verified archive and campaign preparation
and exercised individual initialization capabilities with inert fixtures.
Actual offline PF2e initialization and connected library synchronization
requalification remain pending. Framework consumers own scenario fixtures
and gameplay assertions. [Historical rehearsal](docs/TESTING.md#supported-validation-paths),
[current qualification](docs/NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#pf2e-initialization-readiness),
[architecture boundary](docs/ARCHITECTURE.md#framework-regression-objective).

## Repository guide

- [Governance](AGENTS.md), [development workflow](docs/DEVELOPMENT.md), and [product direction](docs/DEVELOPMENT-DIRECTION-2026-12.md)
- [Dependency lock and version resolution](docs/DISTRIBUTION.md)
- [Architecture](docs/ARCHITECTURE.md) and [JSON-lines process interface](docs/PROTOCOL.md)
- [Build and testing guide](docs/TESTING.md), [Java launcher reference](src/MapTool.Headless.Java/README.md), and [accepted production validation](docs/PRODUCTION-VALIDATION.md)
- [Related MapTool headless projects](docs/RELATED-PROJECTS.md)
- [Native technical records](docs/ARCHITECTURE.md#technical-records), [backlog](BACKLOG.md), and [milestones and provenance](CHANGELOG.md)

Headless owns the native session and its in-memory model. MapTool remains authoritative for campaign state. MCP consumers own human approval, tool publication, and consumer orchestration. Some historical tests still depend on the MCP checkout, and the reviewed PF2e campaign is a separate, owner-supplied input. Neither is required for a standalone production build or read-only launch.
