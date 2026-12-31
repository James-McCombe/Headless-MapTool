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
