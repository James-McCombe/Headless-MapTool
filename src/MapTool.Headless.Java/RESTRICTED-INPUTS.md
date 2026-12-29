# Reviewed offline test-support inputs

Use the directory containing the copied rehearsal script as the source-bundle
root. Preserve the paths below relative to that root. `ReviewedTestSources.txt`
is the builder's explicit list of Java sources for this configuration.

| Input | Ownership and use |
| --- | --- |
| `Build-IsolatedHost.ps1`, `Invoke-IsolatedRehearsal.ps1`, `Invoke-IsolatedCampaign.ps1`, `ProductionArtifact.ps1`, `IsolatedRehearsalReport.ps1` | Shared build, selection, disposable-stage, preflight, and report helpers. |
| `ReviewedTestSources.txt` and the files it lists | Generic preflight and isolation guards, shared fixture support including `NativeServerSnapshot`, and PF2e scenario code. Keep the PF2e scenarios here until the consumer migration is approved. |
| `native-stage-one.patch`, `src/isolatedHost/resource-order.patch` | Pinned native overlay and the restricted resource-order override for `AddOnLibrary`. |
| `src/main/java/net/rptools/maptool/headless/NativeTokenDeltas.java` | Source for the staged override used only by the stored Use Action regression. Preserve its file bytes so its digest matches `production.json`. The production class is left unchanged. |
| `src/isolatedHost/fixture-profiles/pf2e-custom-v0-16-1.profile` | Reviewed PF2e archive identity and preflight expectations. The native rehearsal independently pins the admitted campaign and operation. |
| Selected artifact directory with `production.json` and `classes/` | Java runtime including both production-referenced fixture client types. The production build uses `Invoke-NativeClient.ps1`, `PathPreviewBuild.ps1`, the stage-one and walker patches, `src/main/java`, and `src/isolatedPathfinding/java`. Generated production sources and compiler argument files are unnecessary for consuming the artifact. |
| Explicit Java 21 JDK, pinned RPTools source directory, official standalone 1.18.9 JAR and matching companion JAR directory | External build/runtime inputs. The source overlay digest, standalone JAR digest and ordered companion hashes are enforced. A local Git executable applies the patches. |
| Explicit reviewed campaign path | Owner-supplied local input. The launcher operates on a guarded disposable copy. Do not package or commit the campaign or its embedded library. |
| MCP host and integration tests | `src/MapTool.Console`, `tests/MapTool.Protocol.Tests`, `tests/MapTool.IsolatedEncounter`, and synthetic integration launchers remain MCP-owned. They are outside this offline source bundle. |
| License and provenance | Carry [LICENSE](../../LICENSE), [NOTICE](../../NOTICE), and the applicable [RPTools license and provenance](../../third_party/maptool/1.18.9/provenance.md) with source handoffs. The runtime also retains the pinned upstream source headers and overlay attribution. |

Run from the bundle root with Windows PowerShell 5.1:

```powershell
.\Invoke-IsolatedRehearsal.ps1 -JavaHome $javaHome -MapToolApp $mapToolApp `
    -UpstreamSource $upstreamSource -ProductionArtifact $artifactDirectory `
    -ReviewedCampaignPath $fixturePath -ReviewedRuntimeJar $standaloneJar `
    -OrdinaryInitialization -UseActionRegression
```

The selected artifact can be copied by preserving its directory name and
copying just its manifest and class tree. The build publishes its restricted
identity in the rehearsal log, compiles into the owned disposable stage,
and keeps the selected production artifact untouched. The standalone
production launcher requires a production manifest, so it rejects the
restricted output.

This procedure still requires locally accessible paths for the JDK, pinned
upstream sources, standalone JAR, companions and reviewed campaign. It does
not bundle dependencies or provide a cross-platform launcher. The unrelated
legacy host and connected test workflows retain their existing layouts.
Compare against the local Stage 1B and Stage 2C evidence under
`artifacts/stage-1b` and `artifacts/stage-2c` in the validation worktree.
