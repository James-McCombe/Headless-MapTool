# Headless testing and validation

Choose validation by the changed behavior, evidence gap and possible
consequences. The [development guide](DEVELOPMENT.md#execution-first-increments)
describes how runtime evidence drives implementation.

## Validation and evidence

| Validation | Use |
| --- | --- |
| Documentation | Check links, heading anchors, examples and consistency. Runtime builds and tests are outside documentation-only validation. |
| Implementation | Compile affected components and check the changed path. Cover failure, cancellation, preservation and permissions when the change affects them. |
| Focused regression | Reproduce a demonstrated defect or changed contract through the normal entry point. Reuse evidence for unchanged behavior. |
| Real framework acceptance | Exercise the intended native workflow in a disposable fixture. Record native results, the actual stopping point, and cleanup. Use targeted owner UAT where desktop behavior or release acceptance requires it. |
| Connected integration | Use a disposable host when the change affects authentication, propagation, server authority, peers, or reconnect. Verify sender, server and observers as appropriate to the claim. |
| Resource or performance investigation | Measure when symptoms, an affected boundary, or a workload justify it. Set reasonable JVM and process budgets from observed demand and available capacity. |

Reuse accepted evidence when the relevant source, dependencies, input,
environment and configuration still support the claim. Select historical
F15 connected cases only for behavior the change affects. Ordinary
windowless macro development can use offline fixtures and targeted tests.

Record the revision or artifact, fixture identity where material, test
scope, outcomes, and evidence location. Separate newly observed results
from reused evidence. Keep original exceptions, relevant diagnostics and
exit status without secrets. Separate sender completion, receipt, and
authoritative application when the operation crosses a connection.
Report observed effects and cleanup separately. Investigate failures before
retrying. Stop when authority or mutation outcome is uncertain, and never
automatically replay an uncertain write.

## Proportionate safeguards

| Risk | Procedure |
| --- | --- |
| Low | Proceed with ordinary inspection, implementation, docs, unit tests, disposable read-only fixtures and native discovery within the assigned scope. |
| Moderate | Use dedicated local fixtures or owned disposable hosts for macro execution, mutations and broader integration. Choose isolation, deadlines, evidence and cleanup to match actual effects. Resource increases should stay within reasonable measured capacity. Existing owner or task authorization covers routine steps within its scope. |
| High | Obtain owner review where needed for production campaign changes, destructive filesystem actions, irreversible data changes, material credential exposure risk, or work outside established permissions. Scope the actual targets and permitted effects before proceeding. |

Use [Scenario-Level Authorization](ARCHITECTURE.md#scenario-level-authorization)
when exact operation enforcement, deferred-work fencing, or independently
verified isolation is part of the required guarantee, and whenever the
selected runtime or fixture already requires it. For a scoped
partial-failure test, define the expected partial state and cleanup.
Routine disposable tests can rely on the assigned task scope, the native
permissions and appropriate isolation.

## Scenario qualification

Run `campaignRegistration` with the [Gradle inputs](GRADLE.md#validation)
for native setup and disposal of a callback-free archive. The test
observes native add/remove events, datastore flag and context ownership,
checks the existing resolver and unrelated data, inspects the native
stored definition and holds registration completion across a replacement
attempt. The separate context-conflict fixture preserves the foreign
context and checks that the active campaign remains usable.

Run `campaignLinkedInitialization` with the [Gradle inputs](GRADLE.md#validation)
for the exact reviewed `onFirstInit` variants. The guarded cases verify
native callback entry and completion, linked asset identity, access to the
native resolver, a confirmed LONG `result = 42` in the owning datastore,
resolver and context restoration, guest failure cleanup and rejection of
an unreviewed source despite a matching launch digest. The supervisor
holds native completion while the controller checks status and attempts
replacement, then installs the new campaign and checks scope cleanup.

Run `campaignRepeatedInitialization` with the [Gradle inputs](GRADLE.md#validation)
for the reviewed `onFirstInit` and `onInit` pair. Check callback order,
the native flag, readback of both LONG properties, idempotent duplicate
requests and explicit re-registration with a new Graal context. The same
JVM replaces the campaign and verifies fresh initialization. The failure
variant confirms that the first write completed, `onInit` made no write,
and native cleanup preserved the unrelated application services.

Run `campaignJavaScriptInitialization` with the [Gradle inputs](GRADLE.md#validation)
for one direct JavaScript `onInit` declaration. The guarded cases verify
native handler asset identity, trusted context and resolver binding,
MTScript and JavaScript order, confirmed LONG writes, and guest failure
before the following MTScript handler. The persistent case checks explicit
re-registration, a blocked replacement while completion is pending,
context closure, and independent event execution in the new campaign.

Run `campaignJavaScriptFirstInitialization` with the [Gradle inputs](GRADLE.md#validation)
for native JavaScript and MTScript first and ordinary handlers. Verify
that the native flag stays true through both first callbacks and is
false for both ordinary callbacks. The failure variant stops before any
property write or later handler, preserves the original guest error,
and checks exact context closure and fresh preparation in the same and
replacement campaigns.

Run `campaignPartialInitialization` with the [Gradle inputs](GRADLE.md#validation)
for a native final MTScript assertion after three confirmed JavaScript
and MTScript writes. Verify the pre-disposal readback, native flag,
failed completion, pending replacement fence and successful fresh
preparation of the same archive. Check remade context and datastore
identities, and compare the replacement campaign's independent effects.
The predicate that selects the single failing attempt is installed only
by the guarded supervisor.

Run `campaignPartialFirstInitialization` with the [Gradle inputs](GRADLE.md#validation)
for the assertion between the two first callbacks and the flag update.
Verify native readback of LONG `jsFirst = 11`, an unchanged true flag,
absence of the three later writes, and that neither ordinary handler
entered. The held settlement also verifies register, re-register, dispose
and campaign replacement all remain fenced before native cleanup. Verify
a fresh preparation completes both first callbacks and both ordinary
callbacks in the same JVM.

Run `campaignResourceShutdown` with the [Gradle inputs](GRADLE.md#validation)
for shutdown while native `readFile` is resolving a reviewed resource.
The guarded supervisor releases the first lookup after IPC admission
closes on the EDT. Check callback entry while the owner is alive,
no callback after disposal, no pending registration reply, one native
removal, context closure, scoped data and asset release, and process
exit. Separate cases exercise controlled lookup failure, stdin EOF,
duplicate shutdown, outstanding settlement after callbacks, and a
registration that already completed.

Run `campaignLibraries` with the [Gradle inputs](GRADLE.md#validation) for
the detached library workflow. The disposable synthetic archive serves
both campaigns in one process. Separate cases hold the verified worker
at the native EDT publication boundary during replacement and shutdown.
Check campaign ownership, artifact identity, status preservation,
guard counters, and removal of owned stages. The fixture requires no
framework archive or registration grant.

The following recipes retain their original fixture and runtime
requirements. Select them when their assertions match the current change.

For macro discovery, the `macros` scenario of `StageOneTests` checks
synthetic campaign, GM, token and Lib: token buttons, stale identities,
selection preservation and native function lookup. The offline PF2e
initialization supervisor's `--discovery` mode verifies the registered
tables and representative definitions after the reviewed callbacks.
It uses the same pinned inputs as the
[offline lifecycle qualification](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#stage-f154d-corrected-pf2e-offline-initialization)
and takes a fresh evidence directory. The discovery phase makes no macro
calls and compares the initialized campaign and datastore before and
after inspection.

For the namespace-only continuation, compile
`ConnectedNamespaceSetupTests.java` with the selected production
classpath and the existing `IsolatedPreferencesFactory`. Run it in a
fresh headless Stage One JVM with isolated data and log directories,
the in-memory preferences factory, `-Disolated.mode=client` and
`-Xmx4g`. Supply the reviewed PF2e 0.16.1 archive and one of `setup`,
`replaced` or `disconnected`. The synthetic connection captures native
outbound protobuf messages without opening a socket. This test does not
make claims about server receipt or host datastore application.

For connected namespace setup use
`Test-NativeConnectedLibraryTransfer.ps1 -NamespaceSetup` with the
verified 6B production artifact, reviewed packed campaign as the archive
carrier, pinned JDK and source, installed app companion directory, and
local MCP host assembly. The profile starts a fresh native test campaign
with a separate sentinel datastore namespace. It verifies the embedded
archive before advertising it. The supervisor generates disposable
credentials and owns the ephemeral IPv4 loopback connection. The test
admits the exact archive request and two setup frames alongside ordinary
heartbeats. It records receipt and completed native imports separately,
then reads the host datastore again after observer departure. Choose a
fresh evidence directory.

The 6B offline compatibility regression reached both PF2E callbacks,
which exceeded the scope of that increment. The 6C namespace-only
qualification used a separate profile and did not repeat that run.

The first connected framework write uses
`Test-NativeConnectedLibraryTransfer.ps1 -FirstWrite` with the matching
production artifact and the same reviewed carrier and local build inputs.
The fixture
admits native namespace creation, the Boolean setup marker and one
additional datastore message for the exact reviewed `gameSystem`
property. The existing native receiver records each import before an
independent readback after observer departure. The socket-free
`ConnectedNamespaceSetupTests` scenario `first-write` checks the
same message prefix, resolver restoration and context disposal.

For the following JSON object boundary use
`Test-NativeConnectedLibraryTransfer.ps1 -ImageDictionary` and the
`image-dict` socket-free scenario. The host admits the native JSON frame
only for the reviewed archive's 83 image references. It captures the
protobuf message, checks the native import and independently reads the
datastore after observer departure. The supervisor compares the sender
and host JSON structures without using object member order as identity.

For the offline native GM button boundary, run
`Test-NativeOfflinePf2eInitialization.py --button-boundary` with the
reviewed PF2E inputs, a standalone-only production artifact and a fresh
evidence directory. Use the test-support source from the matching
increment when replaying a historical artifact. Pass `getCommandPanel` for the original artifact,
`getCurrentZoneRenderer` for the 7A artifact, or `getPlayer` for the
7B artifact. The probe binds the owned offline zone on the EDT and
checks that the binding is restored. It resolves Compendium by native discovery,
invokes its native no-argument activation once on the EDT, and records
the original exception and call stack. It also compares campaign and
datastore state against the initialized baseline and verifies native
disposal, JVM exit and temporary-session removal.

For the application startup and native personal-session button probe,
use the offline supervisor with `--personal-button`, the matching
standalone artifact and a fresh evidence directory. The probe first
checks native chat translation and bundled libraries before any
campaign, server or PF2E state. It starts the native personal session,
verifies the effective GM role and chat processor reuse, then activates
the discovered GM button once. It verifies the Compendium frame,
byte-exact HTML export and native `SAY` output. The probe checks state
preservation, resolver restoration, personal-session and native library
shutdown, JVM exit and cleanup. The existing companion-backed
socket-free production smoke checks shared startup on the connected
adapter entry point.

## Confidence and owner UAT

Automated tests establish the assertions they exercise. Use representative
owner UAT when the acceptance decision depends on real desktop behavior or
release readiness. Investigate discrepancies between automated and manual
results and turn confirmed defects into faithful regression tests.

## Supported validation paths

Use the [Gradle development checks](GRADLE.md#validation) for isolated
startup, discovery, chat, selection and packaged offline IPC. Use
`campaignCompatibility` with native disposable DTOs and `campaignLifecycle`
with the packaged adapter for detached installation and replacement.
The guarded supervisor checks no network or protected writes and verifies
temporary session cleanup. Run
`applicationLifecycle` for a fresh application-mode process. The existing
supervisor records JSON lines, exit codes, guard observations and native
class initialization order. The test requires no campaign fixture. These tasks
do not replace the explicit production artifact, connected or restricted
fixture checks below.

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

Send credentials through the launcher-supported private input or child
environment. Keep them out of arguments, logs, evidence, manifests and
source control. For owner-authorized live GM checks, use the provisioned
`MAPTOOL_GM_PASSWORD` in the intended environment and stop if it is
unavailable. Owned disposable profiles can use their built-in credential
generation. Preserve credential filtering.

Production lifecycle accepts a non-empty GM credential without CR, LF or NUL. The supervisor passes it to the isolated host over private stdin and to the production client through its child environment. Other mutation and PF2e fixtures retain stricter disposable-credential rules. The generated player credential remains distinct from the GM credential.

For live checks, verify endpoint, client identity, scope, credentials and
artifact. Use bounded observation and confirm process ownership. Claim
Player behavior only from directly observed authorized Player validation.
Keep saves, exports, execution and mutations within the exact authorized
scope. For live mutation, compare authoritative state before and after
and preserve unrelated values. Stop on unexpected results and preserve
evidence before any recovery decision.

Check native shutdown events, actual TCP state and process exits separately. A synthetic transport flag or an exit code alone cannot prove TCP closure. Keep stages while still in use or when safe cleanup cannot be established. The synthetic connected smoke samples owned loopback endpoints and fails on unexpected observations. It does not enforce OS-level client egress containment.
