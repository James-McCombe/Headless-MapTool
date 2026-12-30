# Headless testing and validation

Choose tests based on the changed behavior, evidence gap and risk. For documentation, check examples, links, anchors and `git diff --check`. For implementation, compile affected components and run the smallest meaningful tests including failure, cancellation, preservation and authorization where applicable. Broaden coverage for shared boundaries, uncertain impact and release readiness.

Reuse accepted evidence if source, dependencies, test input, environment and relevant configuration are equivalent. Record the identity, scope and whether evidence was reused. For a failure, retain the command or scope, exit status, relevant environment and diagnostics without secrets. Classify the failure when evidence permits. Investigate before retrying and stop on authorization or outcome uncertainty. Never automatically replay an uncertain write.

## Scenario qualification

Use the approved [Scenario-Level Authorization contract](ARCHITECTURE.md#scenario-level-authorization)
for bounded tests. Record permitted effects and separately define how to
verify completion. Give a deliberate partial-failure scenario its own
expected failure, partial-state and cleanup assertions. Report native
outcomes and verified cleanup separately, and retain the evidence when
either is uncertain.

## Confidence and owner UAT

Automated tests establish the assertions they exercise. Owner UAT checks real application behavior and helps verify that automated tests measure the intended behavior. Use targeted UAT for materially affected or uncertain native behavior. Investigate differences between automated and manual results and turn confirmed defects into faithful regression tests. Feature readiness needs proportionate final regression and representative UAT, with separate approval for actions beyond the current scope.

## Supported validation paths

Use Java 21 and the pinned MapTool 1.18.9 inputs in the [build guide](../README.md#build-and-launch). Run the Windows launchers with the verified Windows PowerShell 5.1 environment where needed. Run native tests from the Headless checkout. See the [accepted evidence](PRODUCTION-VALIDATION.md) and [milestones](../CHANGELOG.md) before choosing what to repeat.

| Path | Inputs and entry point | Assertion and coverage limit |
|---|---|---|
| Clean production build | `Invoke-NativeClient.ps1 @native -Action BuildProduction`. JDK, standalone JAR, ordered companions and pinned upstream source. | Fresh production classes and manifest. Does not exercise a live session. |
| Explicit production launch | `Start-NativeProduction.ps1 -ProductionArtifact <directory> -JavaHome <jdk> -MapToolApp <app>`. Verified artifact and runtime JARs. | Resolver verifies manifest shape, class tree and dependencies before Java startup. Connection limits and IPC are in [Protocol](PROTOCOL.md). |
| Socket-free production | `Test-NativeProductionSmoke.ps1` with explicit artifact, JDK and app directory. | Actual process IPC, NPC list/details, class origins, shutdown and artifact preservation. No live TCP or PC, explicit-null or malformed classification proof. |
| Synthetic connected production | `Test-NativeProductionConnectedSmoke.ps1` with explicit artifact, JDK, app, upstream source and authorized credential. | Owned ephemeral loopback host, GM admission, readiness, local `list_maps`, shutdown, independent TCP observation and preservation. No campaign archive, mutation, comprehensive client egress containment or gameplay coverage. |
| Focused initiative | `Invoke-NativeClient.ps1 @native -Action TestInitiativeAdvance`. Fresh test classes and the [shared parity fixture](../tests/fixtures/native-initiative-1.18.9.txt), blob `b6a1e731de924ba3db1da02cc34a1709e760657a`. | Runs `advance` and `disconnect` in separate test JVMs. Checks native transitions, wire parity, approval and reconciliation behavior. Transport is synthetic, and this suite does not prove offline insertion or sorting. |
| Reviewed offline PF2e | [Restricted input inventory and command](../src/MapTool.Headless.Java/RESTRICTED-INPUTS.md). Explicit verified production artifact, JAR, JDK, app directory, upstream and the exact admitted local archive/profile. | Preflight, restricted support build, reviewed initialization and stored Use Action, negative control and isolation probes. Results apply to the pinned fixture only. |
| Desktop owner UAT | Verified standalone launcher, designated MapTool test endpoint and explicit owner authorization. | Owner corroborates roster, selected read-only observations and cleanup. Accepted UAT was read-only without MCP. It does not qualify connected mutation, macro execution or general gameplay. |

The Java README retains historical test recipes, including transitional MCP dependencies. Check scope before selecting an action. Full or mixed suites may invoke .NET or require companion projects.

## Windows PowerShell child environment

A PowerShell 7 parent can inject a module path that prevents Windows PowerShell 5.1 from resolving `Get-FileHash`. When launching 5.1 as a child, omit inherited keys matching `PSModulePath` case-insensitively in the **child only**. For a Python subprocess, form the environment with `{k: os.environ[k] for k in os.environ if k.casefold() != "psmodulepath"}` and pass it as `env=`. Keep unrelated required settings as appropriate to the approved test. Preflight with `Get-Command Get-FileHash` and verify the pinned standalone JAR before compiling or connecting. Do not change global settings or execution policy. Do not inject launcher-only diagnostics through `JAVA_TOOL_OPTIONS`.

## Credentials, live authorization and cleanup

Supply credentials via the approved process environment mechanism. Keep them out of command-line arguments, logs, evidence, manifests and source control. The owner can run the connected smoke test from an authenticated Windows PowerShell 5.1 desktop session. Agent execution requires explicit owner approval and an owner-provisioned credential in the intended child environment. Verify only what is required, and stop if unavailable. Never bypass credential filtering.

Production lifecycle accepts a non-empty GM credential without CR, LF or NUL. The supervisor passes it to the isolated host over private stdin and to the production client through its child environment. Other mutation and PF2e fixtures retain stricter disposable-credential rules. The generated player credential remains distinct from the GM credential.

Before any live check, verify the designated endpoint, client identity, scope, credentials and artifact. Use bounded observation, a distinct username, and process ownership checks. Routine live validation uses the hosting GM. Claim player behavior only from explicitly authorized and directly observed player validation. Read-only approval does not cover saves, exports, macro execution or mutation. Live mutation requires exact authorization and authoritative before/after checks. Stop on unexpected results and preserve evidence without retry or unapproved restoration.

Check native shutdown events, actual TCP state and process exits separately. A synthetic transport flag or an exit code alone cannot prove TCP closure. Keep stages while still in use or when safe cleanup cannot be established. The synthetic connected smoke samples owned loopback endpoints and fails on unexpected observations. It does not enforce OS-level client egress containment.
