# Headless architecture

## Native runtime and ownership

The standalone launcher is a Windows PowerShell supervisor for one Java `NativeAdapter` process. In connected mode, the adapter uses MapTool's own connection factory, client, campaign, zones, tokens, initiative, policy and event handling. The server remains authoritative. The Java process owns a transient model of native state, independent of consumer activity. Incoming events update that model, and authoritative refreshes reconcile discrepancies. There is no durable mirror across process exit.

A consumer reads compact JSON-lines events and pulls details from the current model as needed. The process interface is described in [Protocol](PROTOCOL.md). Consumers own tool discovery, approval UI, process integration, delivery and policy. The MCP consumer historically supervises Java from C# and retains a separate legacy protocol implementation. Neither is part of the standalone Java session.

## Pinned runtime and compatibility overlays

MapTool 1.18.9 is pinned to RPTools revision `0016acbddd8958a588caa0c8faaee862420251e9`, with the canonical standalone JAR and ordered companion JAR identities in the production manifest. The build applies the version-pinned native overlay to selected upstream source files and generates preview walker variants. Production classpath precedence puts those classes and the adapter before the official JAR and companions. The stock walker classes remain in the upstream JAR. See [upstream provenance](../third_party/maptool/1.18.9/provenance.md) and [pathfinding](NATIVE-PATHFINDING.md).

`BuildProduction` uses a fresh output, compiling main sources, the patched upstream layer, preview walkers and isolated pathfinding support. The manifest records artifact and source identity, dirty state, compiler configuration and dependency hashes. The resolver verifies the explicit artifact name, class-tree digest, pinned JAR and companions and constructs the ordered classpath. Source and dependency metadata are local provenance, not publisher authentication. The manifest source digest currently includes generated paths and working-source bytes. See [build and selection](../src/MapTool.Headless.Java/README.md#select-and-launch-a-production-artifact).

## Application startup

The explicit `--startup blank-campaign` application profile continues
from passive services into the native basic campaign and its local personal
session. MapTool owns both direct connection ends, the server, client and
GM admission. The startup worker waits for native roster application before
the EDT activates Grasslands. It checks the full zone asset set and waits for
the native server to apply both player-zone updates. The control pipe
remains available while that work settles. The completed startup profile
includes the loaded map, local GM and zero-handler startup phases under
`ApplicationReady`. The [startup record](STARTUP-RECONCILIATION.md#hm-024-native-personal-session)
describes these dependencies. The default application profile still starts
the shared services and waits for a campaign request. The
[protocol](PROTOCOL.md#automatic-blank-campaign-startup) defines both
readiness and shutdown reporting.

The [startup reconciliation](STARTUP-RECONCILIATION.md) traces the pinned
launcher, temporary client and EDT turns and compares the separate offline,
personal and connected paths. The [Gradle development build](GRADLE.md)
compiles the same production sources and tests the packaged classpath.

The desktop entry point sets up native URL handlers before the EDT
initializer installs application resources and initializes libraries and
asset transfer. `MapToolFrame` constructs the command panel and display
services. Campaign installation creates the per-zone renderers. The
command panel constructs the chat translator and its optional smiley
popup. Desktop startup then enters a separate
personal-session lifecycle using a basic campaign. Saved-campaign
selection and autosave recovery run afterward in `postInitialize`.

`MapTool.initializeHeadlessApplication()` is the shared windowless
startup step. It registers the existing application URL handlers,
loads bundled libraries through the passive native path, and prepares
one native chat processor and the default unimpersonated identity. The
processor uses the same smiley translation rules as desktop. It uses the
current native player for the default sender identity once a session
exists. The GUI popup, command widget, frame, renderer, and desktop
chat history remain presentation concerns. Native logging and the
existing presentation capture continue to report errors and output.

Application, offline and production connected launches install in-memory
preferences and stderr Log4j before first use of the MapTool facade.
ImageIO is set to memory-only before static preferences can decode images.
MapTool reuses its native parser, registers the asset and lib URL handlers,
then disables persistent native asset caching before passive built-ins load.
A connected launch performs this sequence before constructing LocalPlayer,
ConnectionFactory transport or MapToolClient. Attaching the client
reconciles passive tokens and leaves the existing services in place.

Explicit application mode reports readiness and stays available for status
and shutdown. It has no campaign, active add-on, client or server.
Offline campaign creation and real session operations are subsequent
lifecycle steps. See the [Increment 9 startup record](STARTUP-RECONCILIATION.md#increment-9-shared-application-startup).

## Detached campaign lifecycle

The initialized application can install and replace a native in-memory
campaign on the EDT through MapTool.setCampaign. This path shares
desktop landing-zone resolution using visible maps, binds NativeSelection
to the selected Zone and reconciles passive library tokens. Replacement
releases prior selection models and old decoded images and clears the
local native datastore. The shared texture, bundled libraries, parser
and chat processor retain application scope. Explicit shutdown and EOF
each initiate cleanup of the detached campaign. Campaign release follows
library settlement, disposal and preparation worker termination. Only
explicit shutdown acknowledges
a controller request. See the [startup and installation trace](STARTUP-RECONCILIATION.md#increment-10-detached-campaign-installation).

## Detached library preparation

The detached application admits passive preparation only for the local,
digest-pinned archive selected by its trusted launcher. Native
LibraryManager lists built-ins and passive Lib: token references.
OfflineLibraryPreparation stages and validates the reviewed archive,
then uses the native AddOnLibraryImporter and private native assets.
Preparation keeps its native assets outside the shared AssetManager and
does not register the archive. An explicit, identity-bound request can
register the prepared object through MapTool's existing awaited
registration path. Application-mode registration admits callback-free
archives and exact reviewed synthetic callback fixtures. The linked
callbacks use native `js.evalURI`, the registration's trusted Graal
context and the native parser resolver. The owner verifies the linked
asset and native datastore effects. Direct JavaScript events resolve
through the native declaration's archive-relative resource and execute
in that same owned Graal context. The reviewed event binds a native
resolver for its parser calls and restores the previous binding. The
first-initialization fixture records the native flag at both callback
boundaries so failed first handlers and later callback gating are observable.
The repeated fixtures support explicit native re-registration. It keeps the
campaign-owned store and assets while replacing the owned Graal context.

The application gives one background preparation slot to the active
campaign. The EDT owns its preparation object and uses that object's
identity to fence completion, in addition to checking the IPC campaign
ID. Replacement revokes and clears the old owner before the IPC announces
the new campaign. Shutdown drains the worker and releases staged and
prepared resources. See the [campaign library protocol](PROTOCOL.md#campaign-library-preparation-in-application-mode).

The registration owner uses one native offline memory datastore and
retains the exact Graal context created by MapTool. Native registration
inserts and announces the original prepared AddOnLibrary. Completion
checks its registry and context identities. The application serializes
registration with replacement and disposal on the EDT and allows status
reads while it waits. The native namespace map guards collisions. An
EDT-owned pending registration guard covers the asynchronous interval
through native settlement and disposal. The preparation worker has
separate ownership checks to discard results after replacement.
See the [native EDT and lifecycle investigation](STARTUP-RECONCILIATION.md#native-edt-serialization-and-lifecycle-ownership).
Shutdown closes IPC admission on the EDT and waits off the EDT for
the owned registration to settle. Native resource lookups and callbacks
can finish while campaign and context ownership are still valid.
Owner teardown then uses LibraryManager deregistration and closes
the captured context and releases scoped data and assets. The adapter
joins the preparation worker before clearing the campaign. An expired
registration deadline keeps admission closed and leaves ownership in
place until settlement or whole-process termination. See the
[application-mode shutdown contract](PROTOCOL.md#explicit-native-registration-in-application-mode).
A failed callback can leave confirmed writes in the registration's
store before disposal. Failure reporting reads that state while the
owner is still available. Detached teardown then releases the owned
store and prepared assets. Unrelated services and namespaces remain
available. See the
[explicit registration contract](PROTOCOL.md#explicit-native-registration-in-application-mode).

## Connection and campaign lifecycle

Connected mode loads configuration with credentials from the process environment, opens the native connection and waits for the campaign. Native event application and request handling use the event dispatch thread. The standard launcher enables observer mode. Readiness checks include GM authority, native client state, a live transport, expected local roster membership and absence of application windows. Game data and add-on availability have separate status and authority boundaries. Native synchronization can temporarily invalidate reads.

A session owns its input, output, model and transient runtime data. EOF or `shutdown` initiates native cleanup. The caller supervises exit, handles timeouts, and verifies actual transport and roster state when needed. Cleanup and a disconnect event do not establish server receipt or successful mutation. See [lifecycle and shutdown](PROTOCOL.md#lifecycle-and-shutdown).

### Offline campaign lifecycle

The explicit offline path creates one native unsaved campaign using
`CampaignFactory.createBasicCampaign()`. The process configures in-memory
Java Preferences, session-local stderr logging, and memory-only ImageIO
before native initialization. A bounded bootstrap worker prepares the
verified bundled Grasslands texture under the session data root and seeds
the local native asset cache before invoking the factory. The event
dispatch thread publishes the completed campaign and handles read-only
inspection. The session owns the only campaign reference used by this
path and uses neither a native client nor a server. It invokes no desktop
activation or campaign-load callbacks.

The offline IPC allowlist and readiness fields are described in
[Protocol](PROTOCOL.md#explicit-offline-mode). The supervisor owns session
files and applies its existing process timeout and cleanup policy. The
guard used in validation is test support. See
[offline production validation](PRODUCTION-VALIDATION.md#read-only-native-offline-lifecycle).

The development adapter can prepare one explicitly reviewed library in
that session. The trusted supervisor supplies the local archive and its
expected identity at startup. IPC binds preparation and inspection to
that identity and the native campaign ID. A worker stages and prepares
the archive with the native importer. The event dispatch thread publishes
the prepared record and disposes of the scoped assets at shutdown.

A separately approved offline request can activate the digest-pinned
marker library. The approval binds the prepared archive, native asset
key and campaign to the owning process. The control reader stays
available for lifecycle inspection and shutdown while native
registration and callbacks run on the EDT. The awaited result reports
registration and initialization separately. The same session owns the
native datastore, context and prepared assets through bounded disposal.
Initialization leaves the macro-execution authority closed.
See [offline library activation](PROTOCOL.md#offline-library-activation-approval-and-lifecycle).

## Execution and mutation boundaries

Native presentation, callbacks, macros and movement follow the pinned model and checked overlays. Inspection of stored macro definitions is not macro execution. Socket-free and restricted fixtures can exercise controlled behavior under narrower, separately authorized conditions. Their assertions do not grant execution on a live server.

Production starts with mutation controls disabled. The native mutation coordinator supports explicitly scoped initiative advancement and token movement under its existing prerequisites. It binds proposals to scope and expected state, checks grants, prevents replay, and reconciles authoritative results. Human approval is established outside the native process by the trusted caller. The native check on an exact grant does not itself establish human approval, and a successful IPC response is not proof of a successful mutation. See [mutation and uncertain outcomes](PROTOCOL.md#mutation-and-uncertain-outcomes).

## Test layers and transitional ownership

- The socket-free smoke test launches the real production adapter with disposable support classes. Compile-time overlays are removed before runtime, and the test checks zero production overlap. The synthetic connected smoke uses a separate native server test build and an unmodified production client classpath.
- The reviewed PF2e rehearsal uses an explicit restricted build against the selected artifact. Its classpath is restricted output, production output, a verified private standalone JAR copy for the rehearsal, and manifest-ordered companions. The restricted layer intentionally overrides `AddOnLibrary` (including its nested `MTScript` class) for resource ordering. The stored Use Action variant also overrides `NativeTokenDeltas` and its nested classes. The production output excludes the restricted gameplay hook. See [restricted inputs](../src/MapTool.Headless.Java/RESTRICTED-INPUTS.md).
- `NativeFixtureClient` and `NativeConnectedFixtureClient` remain production source dependencies. Their package-private interactions and framework-specific compatibility logic are existing coupling. `NativeServerSnapshot` is test support. PF2e scenario code remains transitional pending an approved ownership move. Some historical Java harness scripts still orchestrate MCP and .NET tests. Consumer workflows remain cross-project responsibilities.

## Framework regression objective

This is a target use case of the
[native Headless compatibility direction](DEVELOPMENT-DIRECTION-2026-12.md).

Headless aims to provide the disposable native runtime and reusable execution
and reporting mechanisms for automated MapTool framework regression. The
target workflow builds a new .mtlib, loads a known campaign into a fresh
offline Headless runtime, loads and initializes that library, executes native
macros with deterministic inputs, asserts gameplay and state changes, emits
results, and cleans up. This design excludes a required desktop server, MCP
process or recurring manual library import.

Framework consumers own the library build, campaign fixtures, scenarios and
ruleset-specific expected results. Headless owns native behavior, isolation,
lifecycle and the evidence needed to distinguish execution from simulation.
The reviewed PF2e rehearsal establishes initialization and a stored Use
Action in its exact admitted configuration. It does not establish generic
library replacement, deterministic macro input or full framework regression.
Those remain [backlog work](../BACKLOG.md#framework-regression).

### Regression Session Management

Future framework consumers will build a specific .mtlib, select compatible
Headless and MapTool versions, and request a disposable session with known
campaign input. Headless will own native campaign and library lifecycle,
authorized execution, structured observation and disposal. Framework
projects will own their rules, scenarios, inputs and expected outcomes.
The same tested archive should load in desktop MapTool for visual acceptance.
See the proposed [progression](../BACKLOG.md#regression-session-management).

### Framework initialization and placement

Bind each reviewed archive and separate campaign property input by digest.
The approved scenario enumerates initialization registration, native model
effects, and deferred work. Record presentation and interactive work
separately from model completion.

A future deterministic viewport should bind a native map ID and center
in zone pixels. MapTool's grid conversion supplies cell coordinates
when the macro requests them. Keep placement, executing token, and
selection separate. The eventual inventory scenario should capture its
actual HTML and dispatch the native callback within its approved scenario
scope. Frameworks retain their rules and assertions. Headless owns runtime
enforcement, native state observation and disposal.

### Scenario-Level Authorization

**Approve the scenario once. Enforce its boundaries throughout execution.**

This contract governs the reviewed harnesses and runtime paths that
implement scenario grants. Select it when a test needs its isolation,
exact mutation constraints, or deferred-work guarantees. The
[testing guide](TESTING.md#proportionate-safeguards) governs routine
development and test selection.

Under this contract the owner authorizes the scenario before execution.
Each covered operation, including work scheduled by a macro, is checked
against the same grant at the point of use. Work within the existing
grant proceeds without another approval. Expanding the grant requires
owner review before the additional work can run.

#### Scenario contract

Choose fields proportionate to the operations and risks. A scenario can
specify:

- Scenario identity and version, exact Headless session, campaign and
  targets, and framework library identity and version.
- Exact reviewed archive and resource identities, permitted operation
  categories, authorized resources, and permitted state changes.
- Before-and-after state assertions and required effects.
- Execution duration, memory and other resource limits, input sizes,
  and maximum write counts.
- Deferred execution, presentation and interaction permissions.
- Failure handling, cancellation, diagnostics, and cleanup limits and
  requirements.

Expected effects are validation criteria. The permitted operations and
state changes define the grant. Approving a macro or discovering a link
does not confer authority over the work it can request. Approval alone
provides no evidence of successful execution.

#### Enforcement and lifecycle

Headless verifies the session, campaign, library and target identity,
rejects out-of-scope requests and unauthorized replay, and preserves
native MapTool behavior. Deferred work inherits the original scope and
deadline. Success requires observable completion of every required
operation. Report **successful**, **failed**, **cancelled** or **uncertain**
outcomes according to the observed evidence.

On failure or uncertainty, fence unstarted work and revoke remaining
authority. Drain or terminate owned execution within bounded limits.
Dispose of owned native resources when safe and report which effects
completed, which remain uncertain, and which cleanup steps were verified.
Preserve diagnostics for owner review. Claim rollback only when native
behavior establishes it. Never automatically replay an uncertain mutation.

#### Execution environments and progression

- **Offline disposable sessions.** Headless owns the native campaign
  model and enforces the approved scenario against that model.
- **Connected sessions.** The MapTool server remains authoritative.
  The scenario remains subject to separately authorized connected and
  live-game limits. Headless preserves server permissions and relies on
  native acknowledgements where available and authoritative reconciliation
  appropriate to the operation.
- **Future AI exploration.** Broader bounded authority depends on
  independently verified isolation in a disposable environment. Current
  Java guard observations establish only their measured scope.

The original F15 progression began with narrow scenario grants and planned
the first complete PF2e workflow under one bounded scenario. Reusable
disposable test sessions with session-level authority and controlled
reset, and broader AI experimentation, remain separate design work.
Headless owns native enforcement and execution. The runtime can run
independently of an MCP consumer.

The Stage 5E.7f.12 synthetic two-phase bulk fixture applies this policy.
Its combined case uses one grant for reviewed work across both phases.
The partial-failure case has a distinct expected outcome and cleanup
contract. The historical sequence then listed linked JavaScript resolver
and blank-map reads, combined PF2e initialization, connected library
synchronization and initialization, and creature and inventory acceptance.
Connected and offline evidence remains distinct. See the
[qualification record](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#stage-5e7f12-bulk-native-datastore-initialization)
and the [current increment index](DEVELOPMENT-DIRECTION-2026-12.md#increment-status).

### Bounded initialization data

A reviewed offline initialization can populate its session-owned add-on
datastore through native MapTool operations. The plan binds required
phase-specific resource identities, property reads, create and update
effects, data types, byte limits, write count, and the existing activation
deadline. It can use a list of ordered write effects inside the same
scenario. Each position authorizes an exact input digest, phase, property,
create or update category and native type. A repeated property has a
separate position for each reviewed write, such as loading a default and
then restoring an earlier selection. The list is consumed only after each
native write settles. A skipped, additional or mismatched write fails
the scenario.

Typed Gson JsonArray inputs go through MapTool's native array factory.
The store retains JSON_ARRAY with element order, nested JSON values and
empty arrays. The qualification uses native readback and preserves the
existing conversion path for the other native input types.

Completion covers required effects and native callback success. A failed
scenario revokes authority before bounded host-side partial-state readback.
Completed writes can stay observable until the owned namespace is disposed.
Consumers must distinguish disposal from rollback and ambiguous completion
from a verified failure. The guarded harness measures write input, retained
serialized data, elapsed time and process working set. The runtime does
not expose the qualification plan as a public IPC operation.
See the [bulk workload](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#stage-5e7f12-bulk-native-datastore-initialization)
and [ordered-write qualification](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#stage-5e7f151-native-json-arrays-and-ordered-datastore-effects).

### Presentation output and consumer interactions

An authorized native macro can produce prepared presentation content as an
intermediate result. The initial internal capture boundary supports inline
HTML5 frame requests during a reviewed offline initialization. It supplies
native frame metadata, execution context and HTML to the owning session.

A framework test, developer tool or future AI consumer can receive that
content, parse displayed values and controls, and select a subsequent
interaction. When an available native callback is within the approved
scenario, the consumer can dispatch it and inspect refreshed presentation
and native state. Framework projects own interpretation and assertions.
Headless owns native execution, authority and session disposal. Finding an
action in HTML confers no execution authority.

Future consumers may build version-specific interaction maps by exploring
authorized operations in disposable offline campaigns. Supported offline
operations use the native runtime without a dedicated server, desktop
MapTool instance or active campaign. Autonomous exploration, callback
dispatch from captured HTML, browser preview and MCP integration remain
separate capabilities. Raw MapTool HTML is untrusted and can refer to
resources and bridges unavailable in ordinary browsers.

## Technical records

- [Runtime investigation](HEADLESS-RUNTIME-INVESTIGATION.md) covers native state, add-ons, callbacks, lifecycle and historical regressions.
- [Pathfinding](NATIVE-PATHFINDING.md) explains preview walkers, topology, movement work limits and offline parity evidence.
- [Mutation assessment](NATIVE-MUTATION-ASSESSMENT.md) records movement, initiative, refresh guarantees and limitations.
- [Framework compatibility](NATIVE-FRAMEWORK-COMPATIBILITY.md) retains initialization, resource ordering, asset and presentation findings.
- [Offline add-on lifecycle](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md) records native registration, callback completion, datastore ownership and teardown.
- [Reuse assessment](REUSE-ASSESSMENT.md), [native Headless reuse](REUSE-HEADLESS.md), [upstream reuse](REUSE-UPSTREAM.md) and [Burguer assessment](REUSE-BURGUER.md) preserve evaluated options and upstream contribution opportunities.

These records include earlier experiments and known failures. Treat their historical claims as scoped to the stated revision and test. See [historical provenance](../CHANGELOG.md#historical-reference-index) for decisions and records that remain cross-project.
