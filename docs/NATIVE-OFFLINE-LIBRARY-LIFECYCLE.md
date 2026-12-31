# Native offline add-on lifecycle

## Stage 5E.5a source findings

These findings apply to MapTool 1.18.9 at RPTools revision
`0016acbddd8958a588caa0c8faaee862420251e9`. The investigation used pinned
source and verified the standalone JAR identity and class inventory
without running native registration. The starting production boundary
is [offline preparation and inspection](PROTOCOL.md#offline-library-authorization-and-preparation).

### Registration, initialization and completion

`LibraryManager` owns static built-in, add-on, and token managers.
`LibraryManager.init()` initializes token-library listeners, loads built-ins
and subscribes `AddOnSlashCommandManager` to the global `MapToolEventBus`.
`AddOnLibraryManager` owns an instance-level concurrent namespace map.
`registerLibrary()` lowercases the namespace and inserts the object.
Another object with the same namespace is rejected. The same object can
run initialization and post another event. The method calls
`AddOnLibrary.initialize()` and posts `AddOnsAddedEvent`. A failure after
insertion can leave the registry entry present. The public registry API
offers no insertion-only path.

`AddOnLibraryImporter.importFromFile()` parses `events.json`. The library
constructor builds separate JavaScript, MTScript and legacy event maps.
`initialize()` registers sheets, initializes `addon:` data, reads
`internal:needsInit` and creates a trusted JavaScript context. On first
initialization it dispatches `onFirstInit` JavaScript, then MTScript, then
clears the flag. Ordinary `onInit` JavaScript and MTScript follow.
Imported code can execute when `runJS()` evaluates the resource or
`callMTSFunction()` enters the parser. A library with no callbacks still
takes the native initialization path.

The stock initializer joins an outer continuation while leaving nested
futures unobserved. Namespace creation also leaves a future unobserved.
Off the EDT, `callMTSFunction()` queues the parser call and immediately
returns a completed future. Callback execution and failures can outlast
registration return or the added event. Neither namespace visibility nor
the event is a completion signal. Stock `runJS()` uses `evalScript()`,
which selects the ordinary JavaScript context map. Add-on cleanup removes
the entry in the separate add-on context map. The controlled overlay uses
`evalAddOnScript()` and composes its native continuation and EDT phases.

### Offline dependencies and existing boundaries

`LibraryManager.registerAddOnLibrary()` advertises through
`MapTool.serverCommand()` when hosting. Independently, `AddOnLibraryData`
uses `DataStoreManager.getDefaultDataStore()`. Its
`DataStoreUpdateClientsProxy` can write locally before attempting
`MapTool.serverCommand()` to notify peers. Skipping advertisement leaves
that datastore dependency intact. `MemoryDataStore` holds native values
without transport. The existing raw-store accessor bypasses notification
but returns the same static store used by connected code.

Stock `MapTool` creates a personal client and server with `DirectConnection`
and a separate campaign path. Headless offline bootstrap owns a native
campaign directly. Its prepared library and resources are owned by the
session and served through scoped lookup. A future offline activation
must explicitly bind native lookup, datastore access and any script
context to that actual campaign. A private `AddOnLibraryManager`
constructor is available, but stock namespace, URL and MTScript lookup
through `LibraryManager` still resolves through its static manager.

The [controlled overlay](../src/MapTool.Headless.Java/native-stage-one.patch)
reuses the native registry and orders and awaits its initialization phases.
Its Headless coordinator `NativeExecution` and the restricted PF2e
rehearsal have client, GM, selected-map and fixture-specific grants.
The phase checks and regression designs are reusable. An offline grant
needs its own campaign and library binding and cannot inherit those
fixture authorities.

### Teardown and authority

`deregisterLibrary()` removes the namespace, invokes `AddOnLibrary.cleanup()`
and posts `AddOnsRemovedEvent`. Bulk removal posts before cleanup and
clearing entries. `LibraryManager.removeAddOnLibrary()` additionally marks
the native flag for future first initialization. It does not roll back
initialization effects. Add-on cleanup drops its JavaScript map entry
without closing the Graal context. It does not release assets, remove
datastore namespaces or clear sheets. Slash-command event handlers queue
EDT alias changes. `StatSheetManager.removeNamespace()` exists separately.
`MemoryDataStore.clearNamespace()` removes the value map while retaining
the type-to-namespace index. Pending futures and queued EDT callbacks have
no native cancel-and-drain contract.

Keep prepared, registered, initialized and execution-ready as distinct
states. A future explicit activation grant must bind to the session,
campaign and reviewed archive. Track phase and failure, and prove callback
completion through awaited native work. Revoke new work at shutdown,
fence queued work, and allow a bounded drain away from the EDT. On a
verified quiet path, release registry entries, contexts, namespaces,
sheets, assets, subscriptions, queued work and pending callbacks owned by
the session. Report incomplete or uncertain effects on a timeout. Use a
supervised disposable JVM as the final boundary for process-global state.
Filesystem and network effects require independent controls. MapTool's
JavaScript trust setting is a permission choice, not a containment boundary.

The proposed sequence begins with guarded inert offline prerequisites.
Separate approval is required for registration and initialization, marker
callback ordering and datastore assertions, and teardown validation before
controlled macro execution. Deterministic inputs and framework-specific
assertions follow under consumer ownership. Preserve connected behavior
and prepared-only IPC throughout. Substantial native overlay work remains
subject to the repository's upstream compatibility review.

## Stage 5E.5b guarded prerequisites

Two overlapping Java 21 processes used the accepted Stage 5E.4c.1 production
classes, the verified MapTool 1.18.9 standalone JAR, and a separate disposable
test-support class directory. The probe used the existing native offline
bootstrap and preparation service. It reused the reviewed archive in
[production validation](PRODUCTION-VALIDATION.md#guarded-offline-library-preparation).
Each process owned a distinct native campaign and Grasslands map.

Each probe explicitly selected a fresh `MemoryDataStore`. Its constructor
is package-private in 1.18.9. A test-only factory in the native datastore
package supplied the fresh store. The global `DataStoreManager` and its
connected proxy stayed uninitialized. The store was owned alongside the
campaign and prepared library by the test session. Production
`AddOnLibraryData` access remains unchanged and was outside the probe.

Each process created the same `addon:` namespace independently and
verified initial absence, typed reads and writes, same-key replacement,
and separation from a second namespace. With both JVMs alive, Alpha and
Beta retained different values under the same key and each observed the
other's private key as undefined. Both could read the same prepared
macro's stored text through scoped lookup. The fixture archive and macro
assets were absent from the global cache. Campaign DTOs, map objects,
map IDs and empty token inventories were preserved. After Alpha exited
and its disposable stage was removed, Beta passed the same checks again.
Both processes exited successfully. Prepared state and scoped macro
lookup were released on close, staged archives were absent, and the
supervisor removed both session directories and test support.

The traces showed native campaign, importer and datastore initialization.
They showed no `MapTool` initialization, server command implementation,
client, server, renderer, desktop frame, registry or script engine.
Each process reported zero guarded network checks and zero protected
writes. This evidence applies to the two guarded JVMs. No callbacks or
macros ran, and no active registry entries were inserted.

Run the focused probe through
[Test-NativeOfflineLibraryPreparation.py](../src/MapTool.Headless.Java/Test-NativeOfflineLibraryPreparation.py)
with `--prerequisites-fixture` pointing to the accepted reviewed archive.
The run used `artifacts/stage-5e5b/guarded` for its classpath, output and
class initialization evidence. The initial compile diagnostic remains
under `artifacts/stage-5e5b`.

### Implementation decisions still open

Use one process per offline session. A separate instance of the native
`AddOnLibraryManager` could hold a private registry, but existing
`LibraryManager` namespace and URI lookups and native MTScript dispatch
would still use the process-static registry. Sharing a JVM between
independent sessions would also require scoping the event bus, script
contexts, sheets and other native state. Prefer deliberate use of the
native registry in one owned JVM after explicit authorization. If
separate registry selection is required, use a narrow native lookup
extension instead of duplicating registry behavior.

To activate a prepared library later, add a narrow datastore selection
point and pass the offline-owned native store through initialization,
flag reads and writes, admitted callback accesses, and cleanup.
The default connected proxy remains the connected path. Bind the
coordinator to the existing offline campaign, selected map and scoped
assets, and authorize the exact library before it enters the active
registry. Adapt the controlled continuation and EDT gates to the offline
lifetime. Require verified callback completion and bounded teardown.
Test context closure, listener and alias cleanup, sheet removal, actual
namespace removal, and cancellation while the EDT or a continuation is
pending. A stalled session needs an externally enforced exit deadline.
The inert probe leaves production binding, callback behavior, and
activation resource cleanup to those later increments.

## Stage 5E.5c.2 fresh guarded activation

A constructor-only diagnostic reproduced the native exception without
registering a library or running callbacks. `MapToolMacroContext` reads
the roll-tooltip setting in its field initializer. `MapTool` tries to
read the server policy from its absent client. The scoped compatibility
branch uses the native personal-session preference
`AppPreferences.useToolTipForInlineRoll` while an authorized offline
callback is active. Offline bootstrap stores preferences in memory.
Connected and desktop policy selection follow the existing path.

A single fresh guarded JVM registered and initialized the reviewed
`org.headless.activation` version `1.0.0` marker fixture. The native
datastore recorded `first-js|first-mts|init-js|init-mts`. The
`internal:needsInit` flag was true in first-init JavaScript and false in
ordinary init JavaScript and at completion. Incorrect authorization and
duplicate activation during and after initialization were rejected.
Campaign DTO, map identity, empty tokens and the unrelated datastore
sentinel were preserved. Class traces showed no client, server, connected
datastore proxy or renderer initialization. The guard reported zero
network checks and zero protected writes. The deliberate exception and
preexisting-flag scenarios were outside the single fresh run. The
evidence is under `artifacts/stage-5e5c/mts-prerequisite`.

The fresh fixture left the following resources for the teardown design.

| Resource | Fresh-run evidence and teardown requirement |
| --- | --- |
| Native registry | The process-static registry resolved the exact prepared library under `org.headless.activation`. Remove the owned entry and verify native lookup and the removal event. |
| JavaScript | The add-on context `addon:org.headless.activation` held the fixture marker binding. The ordinary context map had no entry with that name. After quiescence, close the Graal context, remove the binding and registry entry, and verify it is unusable. |
| Native store | The session store held `addon:` namespace `org.headless.activation` with `internal:needsInit`, `order` and `session`. The unrelated namespace belonged to the session before activation. Verify both values and the namespace index when disposing owned data. |
| Sheets and listeners | The fixture had no sheet definitions and no fixture sheet for `Basic` was found. The added event was emitted. Listener subscriptions were not enumerated. Check removal and alias/listener ownership with a separately approved fixture before claiming cleanup for those resources. |
| Assets | The native registry retained the prepared object, which used scoped archive and callback assets. The archive was absent from the global cache and the staged file was absent. Verify that teardown removes access to scoped resources and preserves the campaign's unrelated assets. |
| Queued work | All four reviewed callbacks and their awaited marker operations completed. The completion result does not audit other queued EDT work. Fence late phases and validate bounded shutdown during callbacks. |

The harness closed the existing preparation scope and exited the
disposable process. Full native teardown remains a separate increment.

## Stage 5E.5d guarded native disposal

The offline coordinator tracks activation separately from disposal.
Activation records prepared, native registry insertion and initialization
outcome independently. An atomic lifecycle fence moves the session to
cancelling before awaiting the native initialization chain. Native
continuations check the fence at phase boundaries. Callback admission
checks it again on the EDT. The supervisor waits off the EDT. An
already-running callback is allowed to return, and its later writes
must still pass the activation fence. Successful drain queues disposal
on the EDT. Failure to drain within the deadline yields `UNCERTAIN` and
requires the owned JVM to exit under supervision. Late work cannot
publish a disposed result after that deadline.

Disposal verifies the exact native registry object and JavaScript
context before deregistering. It uses native deregistration and observes
the removal event. Native removal drops the add-on map entry. The
offline owner then removes its marker binding and explicitly closes the
captured Graal context. The native offline datastore helper removes the
value map and namespace index once work has drained. Existing
`clearNamespace()` semantics and connected datastore selection are
unchanged. Disposal closes the preparation scope, clears its asset map
and owned model references, and prevents a retained library object
from falling back to the connected datastore. Global assets are left
alone. Repeated disposal returns the same result and a spent process
cannot admit another activation.

The unchanged reviewed marker fixture exercised these paths.

| Case | Observed result |
| --- | --- |
| Shutdown before callback entry | The registry entry was removed. No callback marker or added event occurred. Disposal completed. |
| Shutdown during first-init JavaScript | The running callback reached its controlled pause. Disposal waited off the EDT, the next attempted write was rejected, and the first marker remained the only marker. Cancellation completed and native resources were disposed. |
| Shutdown after success | All four markers were verified. The added and removed events occurred once each. The owned Graal context rejected access after close and the unrelated ordinary context remained usable. |
| Shutdown after failure | A deliberate `PolyglotException` at `onInit JavaScript` left the earlier markers and a partial registration. Disposal removed the owned registry, context, namespace and scoped assets. Repeated disposal did not post a second removal. |
| Deadline while blocked | The controlled callback did not return inside the requested drain window. The result was `UNCERTAIN` and the supervisor terminated the owned JVM at its deadline. Native cleanup was not observed in this case. |
| Overlapping JVMs | Both activated the same namespace with distinct campaign and map IDs, local values, contexts and scoped assets. Beta passed those checks again after Alpha disposed and exited. |

Successful disposal preserved the unrelated datastore namespace, native
campaign DTO, current map, and empty token inventory. Native registry
and context lookups no longer found the owned entries. Datastore
namespace and value lookups were empty, and the retained prepared
object could no longer retrieve its scoped macro. The reviewed profile
has no sheet definitions, slash commands, or activation-owned event
subscriptions. The probe used its own event subscriber and removed it
in test cleanup. It did not establish teardown for optional resources
outside this profile.

The seven guarded JVMs reported zero network checks and protected
writes. In the timeout case the last counters were recorded while the
controlled callback was blocked, before the supervisor termination.
Traces showed no native client, server, renderer or connected datastore
proxy initialization. Disposable directories were removed. The nine
guarded preparation and inspection IPC cases also passed on the new
development artifact. Production activation has no IPC entry point and
`executionReady` remains false. Connected registration and cleanup
methods retain their existing behavior. No connected session was run.

The standalone-only build `production-e923991285f24ab2ba51cad8ed3c7be0`
compiled 89 units into 277 classes. Class-tree SHA-256 is
`E76CEC9D2BECEFD4AEA972FF04ABCB8D674F7AA403E8D9649CE026FE8836EE63`.
Local evidence is under `artifacts/stage-5e5d`. The accepted activation
build, both dependency locks and installed dev.1 and dev.2 were preserved.

## Stage 5E.5e production activation IPC

The [offline IPC contract](PROTOCOL.md#offline-library-activation-approval-and-lifecycle)
adds an exact, one-use activation approval. The launcher supplies its
asset key and token separately from preparation. IPC admission checks
the actual campaign ID and prepared identity. Only the reviewed inert
marker archive is admitted. The installed launchers and packages are
outside this increment.

The real production adapter passed four guarded cases. It prepared the
reviewed archive without granting execution, rejected missing and wrong
approval, rejected wrong campaign, version, asset and added path
fields, and rejected the offline configuration in connected mode before
native startup. The authorized case reported `activating` before its
terminal result, then `registered: true` and `initialized: true` after
the native datastore recorded `first-js|first-mts|init-js|init-mts`.
The campaign, map and tokens were unchanged. Duplicate activation and
ordinary macro execution were rejected. `executionReady` remained
`false`. Shutdown reported `disposed` after initialized teardown and
after a pipelined shutdown cancelled activation before callback entry.
All guarded cases had zero network checks and protected writes.

The nine existing guarded preparation IPC cases passed on the same
artifact. In-callback shutdown, deliberate callback failure and
uncertain drain remain covered by the accepted Stage 5E.5d coordinator
cases. The production IPC run did not inject those outcomes. Connected
validation was limited to configuration rejection before startup.
Optional sheet and listener cleanup and broader library compatibility
remain partially validated.

The standalone-only development artifact
`production-0a447d3108084f5186c45a972d7b988d` contains 282 classes from
90 source units. Class-tree SHA-256 is
`5FBA1C680A2CFEF29DFD5489632F43338A32080C5EA99C32D247C465B9CB56DF`.
Evidence is under `artifacts/stage-5e5e`. Installed dev.1 and dev.2,
both dependency locks and the previous production artifact were
preserved. A clean development build and proposed dev.3 package should
follow owner acceptance. Controlled macro execution requires a separate
authority and validation increment.

## Stage 5E.7b reviewed calculation

The separate calculation library has no initialization scripts and reuses the
native registration and disposal coordinator. Its grant is independent of
activation. The EDT compares native campaign DTOs, local datastore values and
asset keys, scoped library asset keys, and activation state around the parser
call. The campaign DTO includes map and token inventory, properties and
initiative. No campaign is serialized to disk. Shutdown revokes queued work.
An unverified invocation fences execution and requires owned JVM disposal.

See [reviewed offline MTScript invocation](PROTOCOL.md#reviewed-offline-mtscript-invocation)
for the wire contract and fixture identity.

## Stage 5E.7b.1 offline macro preferences

A guarded constructor-only reproduction against the previous classes
confirmed a null MapTool client at getServerPolicy, reached through
useToolTipsForUnformatedRolls during MapToolMacroContext construction.
It exercised no macro script. The reviewed dispatcher now scopes the
existing native offline roll-tooltip preference to the parser call on the
EDT and removes the scope in a finally block. Initialization callbacks keep
their local preference, and connected calls keep native policy selection.

One fresh guarded session returned the native number 14 for input 7,
rejected replay, verified native state preservation, and reported graceful
library disposal. The prior preparation and activation success scenario
also passed with the four native callback markers. Both JVMs exited
successfully with zero guarded network checks and zero protected writes.
This qualifies the reviewed calculation on the development build.
General execution, asynchronous side effects and datastore mutation
remain outside that evidence.

## Stage 5E.7c reviewed datastore write attempt

The digest-pinned SetTestValue fixture has one public MTScript macro.
It calls native setLibProperty for regression.test.value with arg(0)
and returns written. The add-on data path resolves the existing
session-owned MemoryDataStore. The execution scope captures the native
write future and requires direct readback and a native state comparison
before success.

The first guarded invocation reached TokenPropertyFunctions and was
rejected by OfflineReviewedMacro.capture with ParserException before
the write supplier ran. The IPC input was a string. The pinned variable
resolver coerces numeric-looking values to BigDecimal when arg(0) reads
them, which conflicts with the fixture's string-only grant. No direct
post-write readback was obtained. The failure path verified unchanged
native snapshots. The supervisor ended the disposable stage on that first
unexpected result. The run was not replayed and later cases were not
executed.

See [pending datastore fixture contract](PROTOCOL.md#reviewed-datastore-fixture-pending-qualification).

## Stage 5E.7c.1 native string conversion

The corrected archive keeps org.headless.datastore version 1.0.0. A new
archive digest and native asset key replace the old admission pins. The
approved JSON string 42 still enters the native resolver and arg(0) reads
it as BigDecimal. SetTestValue passes the result of native
strformat("%s", arg(0)) directly to setLibProperty for regression.test.value.
StringFunctions.compatFormat returns a Java String, which is the only
admitted representation at the write boundary. The grant, exact address,
value, and completion checks are unchanged. The datastore result must be
verified as type STRING through direct readback after the native write
future completes.

See [fixture identity and wire contract](PROTOCOL.md#reviewed-datastore-fixture).

The fresh guarded mutation completed once. Direct MemoryDataStore readback
confirmed the property changed from UNDEFINED to STRING 42. The native
campaign, map, tokens, initiative, asset inventory, unrelated datastore
values and library lifecycle matched their pre-dispatch snapshots.
Expiry, parser failure, queued cancellation, replay, and the prior
argument and identity rejection cases passed. The reviewed calculation
and prior preparation and activation regression passed. All six JVMs
reported zero guarded network checks, zero protected writes and orderly
disposal.

## Stage 5E.7d native character and inventory

The reviewed AddItem library seeds one native PC token in its owned offline
campaign on the EDT. The fixture scopes the campaign during native Token
construction and scopes the exact campaign and map during the parser call.
The parser and resolver receive the same native token, with no selected
token or renderer. The local setProperty route uses Token.updateProperty
on the owning Zone for the exact authorized append. Connected dispatch
retains the native server-command route.

The fixture stores Inventory as a JSON array in an ordinary native string
token property. Existing framework inventory code uses framework-owned
state and UI assumptions. This fixture introduces a small project-owned
schema, without asserting PF2e inventory parity. A successful result requires
direct native token readback, equality of the campaign DTO after excluding
only that property on the target token, and unchanged owning datastore,
asset keys and library state.

See [reviewed character inventory fixture](PROTOCOL.md#reviewed-character-inventory-fixture).

The guarded run read back one Healing Potion with quantity one and
unchanged HP 25 and AC 18. The initial inventory was empty. The comparison
verified unchanged campaign and map identity, initiative, datastore,
assets and all other native token data. Grant mismatch, replay, real
expiry and cancellation before dispatch passed. The reviewed calculation,
single-property datastore write and preparation/activation success also
passed. All six disposable JVMs exited and reported zero guarded network
checks and protected writes. This evidence qualifies the project-owned
inventory fixture for the tested offline path. Framework-specific
creature setup and inventory behavior remain separate validation.

## Stage 5E.7f PF2e blank campaign boundary

The exact reviewed PF2e archive has 390 ZIP entries, 13,860,270 compressed
bytes and 60,353,001 expanded bytes. The campaign property archive has
SHA-256 5257A7A96CF21C4F5CAB64D62BBDF9C0F4E21C97FC36290729603CBA04B51DD8.
It supplies Basic, PZ2E_Character, PZ2E_Item and PZ2E_Hazard, including
Normal, Darkvision, Greater Darkvision and Low-light sight definitions.
The existing initialized campaign remains comparison evidence. The
desktop property loader can send assets via server command. The guarded
probe uses native packed-model and asset readers with no server upload.

The archive declares MTScript onFirstInit and onInit. It declares no
standalone JavaScript initialization callbacks. Both MTScript callbacks
load bundled JavaScript through lib://, populate library data and install
campaign and GM macros. First initialization also seeds custom content,
selects the theme, renames Grasslands or creates Player Characters, and
calls Welcome. Welcome builds the HTML frame. Both callbacks schedule
updateUI, which routes loadOverlays through execLink to all clients.
That separate route invokes the party overlay.

The existing offline marker-write gate and static-data rejection block
the framework's initialization path. Qualifying it requires a separate
grant bound to the session, campaign and archive, scoped local JavaScript
and static-data resolution, authorized library writes and model changes,
and a bounded disposition for deferred work. Do not silently discard
Welcome or the all-client overlay route.

Spawn_NPC and Spawn_Item use getViewCenter(0) for native cell coordinates.
A future offline placement context needs a fixed map and zone-pixel
center, with native grid conversion and no renderer. For inventory, run
the stored Inventory macro to invoke view_inventory, capture the native
form, and verify its action, hidden tokenID, and pickup_<ground GUID>
submit field. Dispatch Inventory_Form_To_JS under separate authority.
Verify direct inventory readback, ground-token removal and refreshed HTML.
The package's inline items contain id but lack _id, while pickup writes
under itemData._id. The framework owns that unresolved identity contract.

The first callback-free blank preparation probe timed out after 65 seconds.
Its disposable stage was removed. The launcher did not retain the captured
process streams or class trace on that timeout path. No PF2e callback was
admitted. Eleven independent inert preparation, authorization, calculation
and activation cases passed with zero guarded network checks and protected
writes.

Stage 5E.7f.1 isolated a Java 21 reflective-access failure in
PackedFile.getContent() while XStream initialized its TreeMap converter.
Stage 5E.7f.2 used the supported launcher settings for UTF-8 and the
existing java.util and java.awt module openings. The callback-free probe
completed in 28.4 seconds with exit code 0. It verified the native blank
Grasslands campaign, required property types and sights, preparation of
the exact PF2e archive, 57 stored public macros, and native text, JavaScript
and PNG resource readback. Activation was rejected. The probe observed
zero guarded network checks and protected writes and removed its session.
The original timeout cause remains unconfirmed. The accepted preparation
checkpoint is 8dabe0e7cda073a0e5e6a466fb523593f7d012c3.

## Stage 5E.7f.3 PF2e initialization preflight

This source review uses the exact archive and properties from the
[preparation profile](PROTOCOL.md#reviewed-framework-preparation) and
the pinned MapTool revision named above. Both local input hashes and the
native archive asset key were reverified. The qualification stopped
before callback dispatch. The preparation-only admission remains in
force.

### Native order and expected effects

The [controlled lifecycle overlay](../src/MapTool.Headless.Java/native-stage-one.patch)
registers the add-on, handles its sheets, initializes the session-owned
addon datastore, reads its first-init flag, and creates the native add-on
JavaScript context. On an empty store it awaits onFirstInit MTScript,
sets internal:needsInit to false, then awaits onInit MTScript. The
archive lists no direct JavaScript events for those phases. Its
initiative, token-move and mouse-over legacy events are excluded.
The cleared flag marks first-init progress and cannot by itself prove
that onInit or deferred work completed.

| Source within the reviewed archive | Expected blank-campaign effect |
| --- | --- |
| onFirstInit.mts and onInit.mts | Each uses js.createNS for ca.pz2e, enumerates the add-on, defines MTScript functions, evaluates bundled JavaScript via lib://, and writes image_dict. The macro and JS function bodies become available for invocation, which does not grant permission to invoke gameplay bodies. |
| onFirstInit.mts | Reads system.txt as pf2e, sets gameSystem and selectedTheme to pf2e and Argrinyxia respectively, and seeds customContent with empty category objects and an empty source list. Renames the existing Grasslands zone to Player Characters, retaining its ID. The createMap alternative applies only without Grasslands and is outside this blank-campaign branch. DateTime theme integration is conditional on a separately installed library, which should be absent in the disposable campaign. |
| Load_Addon_JSON.mts, load_glossary.js and setup_themes.js | Writes the 19 data JSON entries by filename, including pz2e_enabledSources, using native value conversion and library-scoped properties. Builds pz2e_glossary from four packaged language files and pz2e_themes from four local theme files. onInit preserves the previously loaded enabled-source list across its import. |
| macro_panels.js | The fresh PF2e path creates one campaign button and 50 GM buttons from 16 fixed definitions and 34 conditions. The second callback updates matching tagged buttons and preserves their indices and groups. Button installation stores commands without running them. |
| Welcome.mts | Builds an inline frame5 HTML document and a packaged stylesheet reference. This path is presentation-only. Capture the generated HTML and resource reference in the authorized presentation scope. |
| updateUI.mts, loadOverlays.mts and party_overlay.js | Each initialization callback defers updateUI to the default self target. updateUI sends a non-deferred execLink to all. Its recipient macro reads the Player Characters map to build the Party Characters overlay. On this empty campaign the reviewed path has no required campaign write. |

Native state verification still needs to prove registration, both
callback completions, the final flag, representative registered
functions and datastore values, macro inventories and stable indices,
and the same map ID with the new name. It must also compare campaign
properties, sights, token and initiative inventories, and unrelated
native state against the baseline taken after property installation.

### Dispatch blockers and required boundaries

- OfflineLibraryPreparation rejects activation for this identity.
  OfflineLibraryActivation and OfflineLibraryIpc provide reusable
  one-use admission, campaign and zone binding, and lifecycle fencing.
  Their admitted fixture path only permits the order marker through
  NativeExecution.completeScriptDataWrite. A separate single-use
  initialization grant must bind the prepared library, session,
  campaign, exact initialization operation, effect policy and an
  absolute execution deadline. The deadline must fence both callbacks
  and deferred work. Waiting on completion with a timeout alone cannot
  bound those effects.
- The DataFunctions overlay rejects its entire operation family in
  offline script context, including data.getStaticData. A scoped
  branch can reuse native static resource conversion from the owning
  prepared library without opening the global datastore. The
  MacroJavaScriptBridge URI path also needs to restrict lookups to the
  admitted library and reviewed assets during this lifecycle.
- Both callbacks call js.createNS. JSScriptEngine.registerContext uses
  the ordinary context map and can replace an existing trusted
  context. The controlled lifecycle and its disposal track the
  separate add-on context. Own and release any named contexts,
  JavaScript macro bindings and parser function registrations, including
  replacements during onInit. An admitted library identity alone does
  not fence the reachable macro functions.
- MapFunctions already enumerates native maps, but setMapName still
  resolves via a renderer and calls the native server command and
  desktop refresh. The safe model path needs an authorization check
  before resolving and mutating the exact zone on the model thread,
  then uses Zone.setName. The campaign and GM macro paths already use
  native Campaign storage with Headless panel-refresh guards. Their
  create and update effects still need a scoped write boundary before
  reaching the model.
- NativePresentation can capture HTML in a library-bound scope. The
  offline activation callback currently does not open that scope.
  NativeDispatch's special dispatch policy applies to the existing
  connected initialization coordinator. The offline activation
  path has no owned self queue or explicit all-client presentation
  disposition and can fall through to native dispatch.
  ServerCommandClientImpl.execLink delivers to the origin locally
  before broadcasting to peers. A future offline grant must fence
  the exact deferred self call, authorize the exact local overlay
  recipient and capture its output, and record that the peer broadcast
  had no connected recipients. Track queued local work until it runs or
  is fenced. A fenced or unresolved local callback precludes a full
  initialization result.

The recommended next increment is an inert qualification of scoped
resource reads, named script ownership, and deferred dispatch fencing
under a one-use deadline-bound grant. Before using PF2e, also qualify
the native zone rename and campaign and GM macro writes with exact
target checks and representative inert cases. Reuse the native
registry, datastore, parser, model and HTML capture where indicated.
Do not inherit connected fixture authority.

No initialization JVM was launched in this increment. There are no
new callback results, guard counts, model deltas or teardown results.
The accepted preparation and inert regression evidence remain the
runtime baseline. Gameplay, deterministic placement, inventory pickup
and MCP migration remain subsequent increments.


## Stage 5E.7f.4 Scoped initialization resources and registrations

The offline activation coordinator accepts an internal, one-use grant
for an exact prepared fixture. It reuses campaign, zone, preparation
and library binding, the existing callback scope, and the activation
completion and disposal states. An absolute monotonic deadline fences
phase transitions, resource reads and registration effects. The inert
probe uses a 20-second grant and a 35-second JVM deadline with an
eight-second thread-dump grace period. This grant is reached by the
guarded development probe. The existing launcher and IPC activation
admission are unchanged.

- The pinned DataFunctions and MacroJavaScriptBridge overlays route only
  authorized static paths and exact same-library lib:// script locations
  to the prepared add-on's native static resource reader. The resource
  map is owned by that prepared session. Static values use native
  MTScript conversion. The scope leaves archive URI metadata and the
  global datastore gate intact and uses neither URL connection nor a
  general filesystem reader. The fixture declares allowsUriAccess false.
- The lifecycle JavaScript context is registered in the native add-on
  context map. js.createNS registers a separate ordinary native context.
  For the grant, the bridge checks that the name is explicitly allowed,
  vacant and still owned at evaluation. Fresh contexts and fresh
  registrations are supported here. Replacing an existing context or
  registration across stages remains a separate qualification.
- UserDefinedMacroFunctions and JSMacro retain MapTool's registrations
  and parser lookup. The grant checks allowed names, exact MTScript
  destinations, JavaScript context ownership and collisions before
  insertion. It retains exact native removal handles. Disposal removes
  those registrations, closes both owned Graal contexts, and then
  disposes native library, datastore and prepared assets. Native
  context maps and macro registries are JVM-global. The existing
  one-JVM-per-session boundary remains necessary. Unrelated entries
  were verified in the same JVM after disposal.
- These operations use the native parser and asset and registry APIs
  without a desktop frame, renderer, server command or connected player.
  Script registration grants apply to reviewed immutable fixture bytes.
  This qualification does not establish a general sandbox for arbitrary
  scripts or authorize additional native effect families.

The fixture org.headless.scoped 1.0.0 has SHA-256
92A6AECB56FDD1551E6B693AB9E67312DB48C9C6E11C624E8DDC27A4A0B0E1E4
and native asset key 0bea5dc13f7a49822fb4b0f2b3014fc7.
The native callback verified exact static text, the named-context
resource result 42, the registered MTScript result 7 and the registered
JavaScript result 11. Both native initialization phases completed and
internal:needsInit was false. Native parser lookups no longer found
the disposed definitions. Both owned contexts rejected access after
close, the unrelated context and function were preserved, and the
campaign snapshot remained equal.

Wrong session, campaign and library, a deadline expired before
admission, replay and access after disposal were rejected. Distinct
native negative cases rejected an external URI, an unapproved packaged
resource, an unapproved function and a marker write outside this
grant. The missing-grant case also stopped at the expected JavaScript
registration gate and disposed. The initial test assertion expected
the underlying exception instead of Graal's PolyglotException and
exited 1. The original evidence was retained. The one focused rerun
in Stage 5E.7f.5 verified the exact registration gate in the wrapped
stack and the absence of unauthorized registrations. It exited 0 and
disposed the native session. The existing fresh marker case and
reviewed inert calculation passed.

Qualification used a fresh production class build, the verified
MapTool 1.18.9 standalone JAR, separate non-overriding probe classes,
and the supported Java 21 module openings. All launched fixture JVMs
exited within their deadlines, reported zero network checks and
protected writes within the Java guard's scope, and had their
disposable stages removed. Incremental output, phase markers, class
initialization traces, fixture digests and process results are in the
ignored artifacts/stage-5e7f4 evidence directory.

Deferred local execution, native map rename, campaign and GM macro
installation, presentation and overlay disposition, and PF2e
initialization remain open. Qualify the owned deferred self queue and
its replay and shutdown boundaries with an inert fixture next.


## Stage 5E.7f.5 Owned deferred self execution

The checkpoint for scoped initialization scripts is
fe6c7cd01d5fa779a3de51136d8b5c3d43ada480. Its focused missing-grant rerun
verified the Graal wrapper and the native registration-gate frames and
completed native disposal. The original failed assertion remains in the
Stage 5E.7f.4 diagnostics.

### Native call chain and supported boundary

MapTool 1.18.9 ExecFunction validates a trusted macro, resolves the
function, decodes its arguments, and defaults the destination to self.
For deferred calls it schedules the sender on the EDT after the parent
returns. ServerCommandClientImpl delivers locally first, then forwards
global targets. Local execution resolves the function again with
MapToolExpressionParser, enters a trusted exec-function location, and
uses a fresh MapToolVariableResolver with no executing token. Neither
the parent's token nor its variables are propagated. Native connected
delivery retains its exception logging behavior.

The Headless ExecFunction overlay shares that native local evaluator
and its trusted context and resolver. For an authorized offline self
call, NativeDispatch bypasses the sender and player-target lookup. The
evaluator returns the actual function result and propagates parser
failures to the owning activation. It exits the parser context in a
finally block. No client, server, player identity or renderer is
created for local delivery.

ExecLink is a separate path. Its recipient parses the link's output
routing and targeting and uses the zone renderer, command-panel
impersonation or selection to resolve tokens. It converts aborts and
parser failures to desktop behavior or presentation. The offline
initialization branch rejects links before reaching the native
sender. An exact local overlay-recipient disposition remains open.

### Ownership and outcomes

OfflineDeferredExecution holds only the required calls for its
existing activation. A grant binds the owning prepared object, exact
campaign and zone, and reviewed library through the activation
coordinator. A call must match the original callback phase, an owned
registered function, immutable reviewed scalar arguments, and the
single self destination. The existing callback is checked again
before entering the same session's native parser. Work uses the
original monotonic deadline and script-effect policy.

The queue accepts each reviewed call once. It records queueing,
parent return, invocation and terminal disposition separately.
Activation waits for the native lifecycle and all required call
completions. A missing required call is a failure. A duplicate fences
previously queued work when the parent fails. A running deferred
function cannot enqueue a nested call under this grant. Revocation or
expiry before invocation fences the queued work. A parser failure is
retained by the activation. A post-dispatch deadline miss, fatal
execution error or supervisor timeout can leave the activation
uncertain. The supervisor bounds a stalled JVM and retains the last
observed phase. These controls do not preempt a native call already
executing on the EDT. No uncertain execution was induced in this
qualification.

### Guarded validation

The positive fixture org.headless.deferred 1.0.0 has SHA-256
6B59057640804BB6C02CE8197B2056D8370C4ECF16FCE211030A1E3C209B2963
and native asset key b694cacd5f26c1ec8c12cb2344bd32f3.
The trace observed one queued call, parent return, one native
invocation and result 42 before initialization completed. The
disposable campaign snapshot remained equal and native function,
library and datastore lookup confirmed disposal.

Nine distinct negative cases covered missing deferred authority,
remote target, wrong arguments, duplicate request, deadline before
invocation, shutdown while queued, a native assertion failure after
invocation, nested scheduling, and missing required work. The deadline
case used an eight-second original grant and a test-owned EDT delay
ahead of invocation. The shutdown case revoked the session ahead of
invocation. Both verified no deferred execution. Every case checked
replay and fenced work after disposal.

The [guard supervisor](../src/MapTool.Headless.Java/Test-NativeOfflineDeferredExecution.py)
retained exact fixture and per-entry digests, timestamps, incremental
output, class initialization traces, exit and cleanup evidence under
the ignored artifacts/stage-5e7f5 directory. The ten lifecycle
scenarios exited 0 and disposed natively. The supervised stages were
removed. No JVM required forced termination or a thread dump. The
Java guard reported zero network checks and protected writes. The
class trace checks excluded the connected client, server, server
command, renderer, desktop frame and connected datastore proxy.
These observations apply to the guarded JVM and its observation
scope. The final build used the pinned standalone JAR and Java 21.
The scoped-resource positive and fresh marker activation regressions
also passed.

Registration replacement, native map rename, campaign and GM macro
writes, HTML presentation and local overlay delivery, and real PF2e
initialization remain pending. The deferred grant is internal to the
guarded qualification path and adds no IPC operation.


## Stage 5E.7f.6 Native offline map rename

The accepted deferred-execution checkpoint is
856ae2aed6443d66c3cf9a53952a31ae1d176d48.

### Native call chain and authority

In pinned MapTool 1.18.9, MapFunctions checks macro trust and two
arguments, converts both to strings, and resolves the target through
FunctionUtil.getZoneRenderer. Resolution tries a GUID before exact,
case-sensitive name matching. A missing map reports the native
unknown-map parser error. The stock mutation calls Zone.setName,
sends RenameZoneMsg through ServerCommandClientImpl, and refreshes
the renderer when renaming the active zone. Server and peer handlers
resolve the zone by GUID and apply the same setter on the EDT.
The peer handler also refreshes the title. The macro returns the
resulting native name.

Zone.setName assigns the field without validation, normalization,
collision detection, or a model notification. The campaign stores
zones by GUID and enumerates current names. The stock renderer lookup
returns the first exact-name match. Desktop active-renderer refresh
has separate loading, activation and deactivation events, asset and
renderer cache work, and UI updates. These events belong to renderer
selection and refresh.

The MapFunctions overlay retains the native trust and argument checks.
An offline initialization resolves the zone via the existing Headless
GUID/name resolver against the callback's owned campaign. The same
campaign backs the existing map enumeration and GUID lookups and the
offline getMapIDs branch. A grant permits one setMapName call for the
activation's exact zone object and GUID and an exact destination.
The existing callback fence supplies the session, campaign, prepared
library identity and original deadline checks. The code calls the
native Zone setter on the EDT and returns its name. It neither changes
renderer selection nor emits renderer events or a server command.
The connected and desktop branches retain their existing call chain.

### Guarded qualification

The project-owned library org.headless.maprename 1.0.0 uses the native
MTScript call in its inert initialization callback. The primary
fixture SHA-256 is
06CFC4AEEAD0019EC359BD31EF4609DA9A50C1D07A9E8B4DD8BB70D1C07713B5
and its native asset key is c131e8a7d5a7c05f6beb1bc8e0464d49.
In the name-based run, campaign 52F616C82C60493FB0CFA030F690D601
retained zone 97FA3500490E416995C8C723C841E16B when Grasslands became
Headless Rename Fixture. The callback asserted the native return
value, new-name resolution to the original GUID, old-name lookup
returning an empty result, and GUID lookup returning the new name.
The in-memory native campaign snapshot differed only in the zone name.
Grid, background and initiative object references were also preserved.

Three positive cases qualified name and GUID lookup and an explicitly
approved empty name. The latter preserves the setter's native
behavior. Duplicate-destination behavior was traced in source. The
fixture has one zone and did not exercise a duplicate-name collision.
Seven negative cases covered missing rename grant, wrong campaign,
wrong zone, unapproved destination, unknown case-sensitive target,
expired activation before admission, and rename replay. Replay
retained the first authorized change and rejected the second call.
The other rejected cases left the full campaign snapshot equal.
Replay after disposal was also rejected.

Java 21 compiled against the pinned standalone JAR. All ten guarded
qualification JVMs exited 0, completed native disposal, and removed
their disposable stages. Java guard observations were zero network
checks and zero protected writes. The class trace checks excluded
renderer, desktop frame, connected client, server, server command
and connected datastore proxy initialization. The existing deferred
and scoped-resource positives passed on the same build. The
[qualification supervisor](../src/MapTool.Headless.Java/Test-NativeOfflineMapRename.py)
retained fixture identities, in-memory snapshot text, native traces,
and process and cleanup evidence under the ignored
artifacts/stage-5e7f6 directory. No campaign files were saved.

Registration replacement, campaign and GM macro writes, HTML
presentation capture, native macro-link delivery, local overlay
handling, and actual PF2e initialization remain open.


## Stage 5E.7f.7 Native campaign and GM macro tables

The accepted map-rename checkpoint is
b95e6b37ff7eec6e9de900e779da12504a3feaf4. Its native duplicate-name
behavior remains source-only evidence.

### Native installation and storage

The exact reviewed PF2e archive calls js.ca.pz2e.createGMMacros and
js.ca.pz2e.createCampaignMacros from both MTScript initialization
callbacks. The JavaScript macro_panels.js helpers select existing
framework buttons by label and the marker in their tooltip.
metaMacros.js uses MTScript.evalMacro to call getMacros, getMacroIndexes
and getMacroProps against the campaign or GM table. It sends JSON
objects to createMacro for new buttons. For updates it includes the
existing native index and retains the existing group before calling
setMacroProps with that index and the JSON payload.

In pinned MapTool 1.18.9 both lists belong to Campaign, each with a
separate last-index counter. Both are serialized in CampaignDto.
MacroButtonProperties carries the native UUID. Native panel creation
allocates a preliminary index and then appends through
Campaign.addMacroButtonPropertiesAtNextIndex, which assigns the final
index from the same table. Reusing both steps matters when stating the
observed index. Native update resolves the existing button by index
or label, applies the JSON properties, then saves through
Campaign.saveMacroButtonProperty. That method copies into the live
button with the matching index. A normal native update leaves its UUID
intact. Native label enumeration can contain duplicates.

Campaign and GM panel refresh is desktop presentation. Campaign panel
visibility uses the campaign-macro server policy, and the GM panel
uses the player role. Desktop editor updates can send distinct
UpdateCampaignMacrosMsg and UpdateGmMacrosMsg lists through the server
relay. Those paths are separate from the panel-storage calls exercised
by the native MTScript functions. The persistent global macro panel uses
MacroButtonPrefs and is a different store from the campaign GM list.
The qualified offline calls neither initialize that preference store
nor save a campaign or a desktop macro file.

### Scoped offline path

The existing activation fence binds the grant to the exact prepared
library, session, campaign, callback phase and original deadline.
Each table rule matches an exact reviewed JSON definition for one
creation and an exact reviewed update for the button created under
that rule. Campaign and GM selection is checked separately. Update
uses the native resolved object, with the supplied JSON index checked
against the object's current index. It cannot reassign an index, edit
an unrelated object, replay a consumed effect or delete a button.

The native overlay looks up the tables on the owned Campaign. It
checks creation before advancing the allocator. Updates are authorized
and parsed on an identity-preserving copy before native save mutates
the original button. The existing headless Campaign overlay omits
desktop panel refresh. No new registry, IPC operation, network
acknowledgment or standalone macro file is involved.

### Guarded qualification

The named-context fixture org.headless.macrotable 1.0.0 has SHA-256
F56B079054034DD39339EF298476B5E101AA387BD0B4DD39EDB38C71F229EA05
and native asset key b5d290e651ae5387a175a945ce8a5603. Its native
registration callbacks reach the MTScript panel operations through
JSAPIMTScript.evalMacro. The first phase created one reviewed button
per table, alongside a pre-existing unrelated control in each.
Campaign index 6 and GM index 9 were preserved in onInit, along with
UUID, group, label, command and unrelated properties. Native lookup
resolved the same buttons before and after their reviewed tooltip and
font-size changes. Each table had exactly two buttons. The in-memory
campaign snapshots established preservation outside the approved
macro tables and allocator counters. Library disposal left both
campaign-owned tables intact while removing owned library and context
state.

The first inert fixture entered a registered JavaScript macro without
any native js.* resolver setup and failed in onFirstInit before
recording a macro effect. Pinned MacroJavaScriptBridge binds the
resolver at its js.* entry, and the registered JSMacro call does not
itself install that resolver. The distinct qualifying fixture used
the already-reviewed js.createNS path before the first installation
and the read-only js.listNS entry to bind the subsequent callback's
resolver. It did not replay the failed fixture or implement
registration replacement. The failed process and native disposal
record remain under artifacts/stage-5e7f7/positive.

Fifteen negative cases passed in separate guarded JVMs. They covered
missing grant, wrong campaign, library and session, pre-admission
expiry, wrong table, global table, altered definition, repeated
creation, wrong update phase, altered update, unrelated target,
index reassignment, repeated update, and deletion. The model
snapshots prove the rejected effects left only the authorized
operations that had already succeeded. No installed button command
was executed.

The [guarded supervisor](../src/MapTool.Headless.Java/Test-NativeOfflineMacroTables.py)
retained fixture and entry identities, native phase traces, snapshots
and process status under the ignored artifacts/stage-5e7f7 directory.
The distinct positive and all negative JVMs exited 0, disposed
natively, and removed their disposable stages. Java guard observations
were zero network checks and protected writes within its scope.
The production build compiled against the pinned standalone JAR with
Java 21. Scoped-resource and map-rename positive regressions passed.

Registration replacement, HTML capture, macro-link delivery, local
overlay handling and actual PF2e initialization remain pending.


## Stage 5E.7f.8 Native script registration replacement

The accepted macro-table checkpoint is
56b938a9300725963a08a8c26677489e4b7ef2ab. The earlier unbound-resolver
failure and distinct named-bridge qualification remain recorded under
artifacts/stage-5e7f7.

### Native requirements and scoped behavior

Source review used pinned MapTool 1.18.9 and the exact reviewed PF2e
archive. Both PF2e initialization phases call js.createNS for ca.pz2e,
enumerate the same bundled scripts, repeat the MTScript aliases for the
same targets, and reload the JavaScript resources via js.evalURI. The
archive contains 172 JavaScript files and 134 distinct literal
MTScript.registerMacro names. The counts describe archive source.
No PF2e callbacks were dispatched.

- Native DefineMacroFunction forwards to UserDefinedMacroFunctions.
  A repeated name and identical target takes the native early return
  and keeps the original definition. A different target can create a
  redefined_ alias for oldFunction. The reviewed offline repeat checks
  the original owned definition, exact target and flags, and approved
  phase. It preserves the original native object and its removal
  handle. Changed-target redefinition and alias history remain outside
  the qualified path.
- JSAPIMTScript.registerMacro creates a binding for the current
  JSContext, and JSMacro.registerMacro uses a native name-to-binding
  map replacement. The offline gate requires the original owned
  native binding and the exact approved phase, named context and
  bundled resource path in the already verified archive. The native
  parser resolves the same name to the new binding. Each approved
  replacement is usable once.
- Trusted js.createNS uses JSScriptEngine.registerContext, which
  creates a fresh ordinary context and replaces the name mapping.
  Following native semantics, the approved offline replacement
  installs a new context at the same name and preserves its trust
  level. The displaced context leaves native name lookup but is
  retained by the session until disposal. Existing JavaScript
  bindings can still refer to it before their own replacement.
  JavaScript aliases can also be replaced within a retained context.
  The native add-on lifecycle context is a separate registry entry.
- MacroJavaScriptBridge binds the current resolver on entry to
  js.createNS and js.evalURI. Native registered JavaScript calls alone
  do not establish that resolver. The guarded fixture uses the native
  bridge again in onInit and checks a different resolver-dependent
  result. The overlay scopes the actual named-resource evaluation to
  record its context and path for registration checks. It follows the
  existing activation object's session, campaign, prepared-library
  identity, callback phase, and original deadline.

Disposal removes the latest owned JavaScript bindings and the
original owned MTScript definitions with native identity checks. It
removes current named contexts from the native map, closes the current
and retired contexts, and leaves unrelated entries available. The
existing one-JVM-per-session model remains the lifetime boundary for
native global state, including the bridge resolver. No hot-import
path or new IPC operation was added.

### Guarded qualification

The project-owned org.headless.replace 1.0.0 context-replacement
fixture has SHA-256
1139255C03497604AC592B24240C59D646E53C52FCD175591AD5A9A2EA3B0D84
and native asset key b119e7cb9d6a8a9c0a7dd374c47e5af9. The retained-context
variant has SHA-256
38BB97B9197C9982CF91A1527AE418A09716CB8ACE9D19C449FE70391227E920
and asset key 540ee8275f907b79a13b256e54d676c4.

Native assertions returned 7 through the same MTScript alias in both
phases and 11 then 22 through the JavaScript alias. The replacement
case observed one displaced context and a different current native
context. The retained-context case observed no displaced context.
Disposal removed the owned aliases and closed the owned named
contexts. The unrelated context and MTScript alias stayed registered
and the unrelated JavaScript implementation still returned 99.
The native campaign snapshot was unchanged.

Fourteen distinct negative cases covered missing authority for each
registration type, wrong library or preparation session, a changed
MTScript target, wrong phase, wrong JavaScript resource, unauthorized
context, overwrite of unrelated context or either unrelated function
type, expiry, and replay. Each test verified the applicable native
rejection and successful disposal, including absence of extra
MTScript aliases and access rejection after disposal.

The [guarded supervisor](../src/MapTool.Headless.Java/Test-NativeOfflineScriptReplacement.py)
retained fixture identities, native phase and class traces, guard
observations, process exits, and cleanup under the ignored
artifacts/stage-5e7f8 directory. All 16 qualification JVMs exited 0,
completed native disposal and removed their stages. The Java guard
reported zero network checks and protected writes within its scope.
The pinned standalone Java 21 production build and the isolated
scoped-resource and macro-table regressions passed.

HTML presentation capture, native macro-link delivery, local overlay
handling, and actual PF2e initialization remain pending.

## Stage 5E.7f.9 Native Headless presentation capture

### Pinned rendering and interaction paths

| Native entry point | Preparation and graphical delivery |
| --- | --- |
| MTScript dialog, dialog5, frame, frame5 and overlay blocks | MapToolLineParser evaluates the block into HTML, creates HTMLContent and passes it and the options to HTMLFrameFactory.show. HTMLContent.htmlFromString applies native fixHTML and jsoup document preparation. JavaScript MTScript.evalMacro reaches the same parser via JSAPIMTScript using the resolver and token from MacroJavaScriptBridge. |
| MTScript html.frame, html.dialog, html.frame5, html.dialog5 and html.overlay | MacroDialogFunctions uses LibraryManager to verify the URL and hands HTMLContent.fromURL to the same factory in desktop mode. The pinned showURL method passes true as the HTML5 flag even for the legacy URL spellings. The existing controlled Headless URL adapter applies its own library scope. The new activation capture rejects URL content before fetching it. |
| Legacy HTML and HTML5 | HTMLFrameFactory parses options and passes the request to HTMLFrame or HTMLDialog. Legacy containers use HTMLPane and a Swing HTMLDocument. HTML5 uses HTMLJFXPanel, HTMLWebViewManager and JavaFX WebEngine. HTMLWebViewManager injects the Java bridge before loading HTML. The graphical paths handle live DOM, resource resolution and callbacks. |
| Overlay presentation | HTMLFrameFactory obtains the desktop overlay panel from MapTool.getFrame. HTMLOverlayPanel and HTMLOverlayManager own the overlay identity, ordering, lock, visibility and WebView presentation. Capturing an inline overlay request would still be separate from invoking the callback that produces it. |
| Updates and closes | HTMLFrame.showFrame and HTMLDialog.showDialog use their desktop name registries to create or update containers. Overlay updates use the overlay panel. MacroDialogFunctions routes frame and dialog closes through HTMLFrameFactory.close, and overlay removal through the overlay panel. The shared show boundary precedes the desktop create/update decision. |
| Macro links and forms | MacroLinkFunction creates native macro URLs. Legacy Swing HTMLPaneFormView and HTML5 HTMLWebViewManager serialize form state and send native action events, with dispatch to MacroLinkFunction on the EDT. Browser-side scripts can change the live DOM and interact with the bridge. None of those operations is implied by capture. |
| MTScript input | InputFunction parses native input specs, builds a Swing InputPanel and shows a modal dialog. Its answer/cancel and resolver-variable semantics are separate from HTML presentation. |

For the reviewed PF2e 0.16.1 archive, onFirstInit calls Welcome, which
emits inline frame5 HTML with a bundled stylesheet reference. Both
initialization phases defer updateUI via execFunction. That macro uses
execLink to deliver loadOverlays to all clients, including local delivery.
loadOverlays calls the JavaScript party_overlay function, which uses
MTScript.evalMacro to emit the Party Characters overlay. The creature
Inventory macro reaches view_inventory, which generates an inline frame5
with native Inventory_Form_To_JS actions, a hidden tokenID and pickup
submit controls when ground items exist. The callback invokes view_inventory
with the submitted args, applies the selected native action and emits the
inventory frame again. Only the shared inline frame5 presentation path
was qualified in this increment, with inert input.

### Scoped capture contract

The existing Headless hook in HTMLFrameFactory.show receives the native
HTMLContent and normalized frame options before graphical delivery. During
offline activation it now routes to an opt-in journal owned by that
activation. The existing stage-one observation path retains its separate
behavior. The capture admits a reviewed phase, macro and frame name once
under the current exact prepared library, campaign, session and deadline.
Only the owning library's inline, non-input frame5 path is admitted.
The journal is bounded to eight reviewed entries with 256 Ki UTF-16 code
units per HTML value and bounds on retained frame names and option text.
Shutdown revokes capture and clears its journal. The existing uncertainty
and disposal policy controls the activation.

A package-internal consumer receives an immutable snapshot. Each show
record contains the native frame name, type, HTML5 flag, parsed frame options,
prepared HTML, sequence, opaque capture-session ID, campaign ID, library
namespace and version, parser macro and source, callback phase and the
executing token ID if present. The request is recorded as show, since the
native desktop registry decides creation or update downstream. Two shows
of the same name remain ordered records. The adapter supplies no desktop
visibility, size-state or close semantics. It neither loads embedded
resources nor injects a browser bridge. URL content, legacy/dialog
adapters, overlays and close are outside this qualification.

### Guarded evidence

The deterministic project-owned org.headless.presentation 1.0.0 inert
archive has SHA-256
7E6A4721835D4FBA45EB57024EF3FF869C916E8A964D4B52C2E68A02BA1BA5A5
and native asset key 471858d51a9d47029618673bc9b16885.
Test-NativeOfflinePresentation.py runs the normal offline initializer
and exports the exact prepared HTML and separate JSON metadata after
reading the programmatic journal. The two callbacks produced ordered
frames containing 42 and 44, an expected heading and table, and a native
macro action with an inert payload and form controls. The harness
asserted native options, macro and campaign context, unchanged campaign
DTO, empty unrelated capture, native disposal and cleared ownership.
The executing-token field was empty in this blank-campaign fixture.

Twelve negative cases covered missing authority, wrong campaign, wrong
library, wrong name, wrong callback phase, legacy content, unapproved URL
content, input frames, excessive content, replay, expiry and shutdown.
A repeated request within the same phase preserved the one authorized
output and failed the activation. The 13 JVMs exited with no forced
termination, disposed native state and removed their disposable stages.
AWT window enumeration and class initialization traces showed no desktop
frame, renderer or browser initialization. The guard recorded zero Java
network checks and protected writes in its observation scope. These are
in-process observations, with no claim of comprehensive OS containment.

Evidence is under the ignored artifacts/stage-5e7f9/presentation directory.
The positive case has presentation-1.html, presentation-2.html and
presentation.json with process, class trace, invocation and phase logs.
HTML artifacts contain raw MapTool presentation data. Inspect them as
untrusted text or parse them in an authorized consumer.

Pending work includes additional legacy and HTML5 adapters, native
macro-link delivery, form callback dispatch, local overlays, deterministic
input and PF2e initialization. Generic getViewCenter and the creature and
inventory acceptance scenario remain separate increments. MCP migration
remains deferred.

## Stage 5E.7f.10 Native local macro-link dispatch

### Reuse assessment and native call chain

The pinned 1.18.9 implementation supplies both the native link decoder
and the local macro evaluator. The small overlay in MacroLinkFunction
reuses its link pattern and argument conversion, and extracts the same
context and evaluator used by the graphical path. The existing
NativeDispatch boundary selects the offline activation and its owned
OfflineDeferredExecution queue. This keeps the existing AGPL overlay
provenance and introduces no external source or dependency.
See [pinned MacroLinkFunction](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/MacroLinkFunction.java)
and [overlay provenance](../third_party/maptool/1.18.9/provenance.md).

An upstream spot check found desktop impersonation identity decoupling in
the 1.19 development line, browser bridge work and an older report
distinguishing execLink from a direct macro call. None established an
equivalent session-owned, renderer-free initialization path on 1.18.9.
The existing dedicated-server fork is a synchronization test reference
and skips headless initialization callbacks. The Burguer MCP fork
requires the desktop client and frame for its tool service. Existing
connected Headless execution uses native server commands within its
controlled callback contract, and the MCP wrapper has no equivalent
offline dispatch authority. The chosen change stays on the pin.
See [upstream releases](https://github.com/RPTools/maptool/releases),
[identity change #6177](https://github.com/RPTools/maptool/pull/6177),
[browser bridge issue #1734](https://github.com/RPTools/maptool/issues/1734),
[token-context issue #4025](https://github.com/RPTools/maptool/issues/4025),
[dedicated-server comparison](REUSE-HEADLESS.md), and
[Burguer comparison](REUSE-BURGUER.md).

1. MacroLinkFunction.macroLink and macroLinkText emit
   macro://name/output/token?arguments. Native generation uses UTF-8 URL
   encoding. The parser preserves bare numeric strings and otherwise
   decodes the native property-list argument form. Message recipient is
   supplied separately to execLink. The URL output field governs chat,
   and the URL token field governs the execution token.
2. execLink requires a trusted macro and processes the native recipient
   list before the offline gate. In desktop or connected execution, the
   sender obtains the current player and can invoke immediately or queue
   on the EDT. ServerCommandClientImpl.execLink calls receiveExecLink
   first. ExecFunction.isMessageForMe tests the local recipient. Only
   afterward does isMessageGlobal permit a server command. The server
   relays the message, and ClientMessageHandler hands receiving clients
   to the EDT.
3. Native runMacroLink uses the current renderer for selected tokens and
   the command panel for impersonation. The selected offline operation
   is the no-token case, with the native Impersonated URL field and no
   offline impersonation. The shared evaluator establishes the native
   macro-link trust context, creates the token-aware resolver and calls
   MapToolLineParser.runMacro. Native library lookup and macro.args apply.
   Desktop presentation, chat, abort handling and parser-error display
   stay on the native desktop path. Offline evaluation failures propagate
   to the owning initialization result.

The reviewed PF2e 0.16.1 archive has both initialization callbacks queue
updateUI through deferred execFunction. updateUI uses a native link to
loadOverlays in the same add-on, with no chat, blank arguments, the
default Impersonated token field, and an immediate execLink to all.
The local recipient runs before the connected broadcast leg.
loadOverlays calls party_overlay to generate overlay presentation.
The inert qualification covers that dispatch structure. The actual
overlay output and PF2e initialization remain pending.

### Authority, ordering and connected compatibility

The existing activation verifies the exact campaign, prepared library,
current callback, registration ownership and original deadline. A
reviewed link rule also binds the phase, exact native target, decoded
arguments, recipient and deferred flag. The native target must resolve
to a stored public macro of that same library. The approved request can
be spent once. The offline link subset requires no chat, the Impersonated
field in a no-token session, and one explicitly approved self or all
recipient. Malformed links and alternate recipients or token targets
are denied before dispatch.

The queue runs deferred calls after the parent returns and prevents
initialization from completing with required work outstanding.
An immediate link inside an approved deferred function runs inline
under the original scope. Link recursion and newly nested queue work
are denied. On successful local evaluation, the queue records the
decoded arguments and delivery disposition. The approved all case
records connected-client delivery as unavailable only after the local
target has completed. Shutdown and expiry fence queued work. A failed
callback fails initialization. Expiry or fatal failure during dispatched
work retains the existing uncertain-outcome handling.

Connected and desktop execution still use the existing native receiver,
token resolution and server order. The decoder and local evaluator are
shared, and the offline branch is entered only inside a controlled
offline callback. A future connected qualification should verify
single local delivery before the broadcast, peer receipt without sender
replay, token context and library synchronization on a disposable host.
Connected library synchronization and initialization qualification follow
offline PF2e initialization. MCP migration remains deferred.

Native macro-link evaluation is distinct from HTML form submission.
Form serialization, additional presentation adapters, presentation
update and close lifecycle, local overlay handling and deterministic
input remain pending, along with actual PF2e initialization.

### Guarded macro-link evidence

The project-owned org.headless.macrolink 1.0.0 fixture used the existing
activation archive layout. The all-local archive SHA-256 is
33CBFF14010F8CE4A6F64BA784F96597FC6DF7C7337F337DCA9612DC72F25633,
with native asset key 2374d81bb8a06ed2f26bc84073a854c0.
The deferred-self archive SHA-256 is
6036A1AD7965B1FC74D5D3476E87CF8D05D6CD24451BB151E0511F82A17AA489,
with native asset key e38baf3af21ffd70d2b12daea9a970cf.

Both variants generated the native link
macro://first@lib:org.headless.macrolink/none/Impersonated?reviewed+%2B%26+%2F+two.
The native evaluator delivered the decoded string reviewed +& / two to
the linked macro exactly once per case. It ran under the owned campaign
and library, on the EDT in the first MTScript initialization phase,
with no executing token. The frame5 snapshot displayed 42 and the
decoded payload. The all-local case ran inside a deferred execFunction
after its parent returned. In both cases initialization completed only
after the owned dispatch completed. The campaign DTO was preserved.

Thirteen negative cases covered missing authority, wrong target,
arguments, phase or library, malformed encoding, unsupported token,
unapproved recipient, duplicate dispatch, expiry, queued shutdown,
native evaluation failure and omitted required work. The five focused
deferred and presentation regressions also passed. The 20 qualifying
JVMs exited normally, disposed owned state, and removed their session
directories. The in-process guard reported zero observed network checks
and protected writes. Class traces and window checks covered graphical
initialization within the fixture.

Evidence is under artifacts/stage-5e7f10. macro-link-qualified retains
both positive variants and their raw HTML and structured metadata.
macro-link-final contains focused negatives and macro-link-required
contains the completion-fence case. The initial archive-admission
failure remains under macro-link. No callback ran in that attempt. The
retained malformed-link trace first lacked the rejection origin, so the
gate now preserves it as a checked native parser error. The native
callback-failure assertion was verified against retained evidence for
the actual evaluation exception without replaying the target.

## Stage 5E.7f.11 Native local overlay capture

### Native boundary and reuse

The reviewed PF2e 0.16.1 archive SHA-256 is
F6D391CADA8DF0EAC9FD99DA907C8902089F5E60E958614DB0FE2AFC3C65BE86.
Its deferred updateUI function uses execLink to deliver loadOverlays locally
before the connected broadcast leg. loadOverlays calls the registered
JavaScript party_overlay function, which reads party tokens, writes an HTML
string to the MTScript resolver, and calls MTScript.evalMacro with an inline
overlay block named Party Characters and no explicit native options.

JSAPIMTScript.evalMacro passes the bridge's resolver and executing token
to MapToolLineParser. The parser evaluates the overlay body, checks the
reserved-name prefix, and calls HTMLContent.htmlFromString and
HTMLFrameFactory.show. The factory parses native z-order, locked state
and value before it hands off to the desktop HTMLOverlayPanel. The
panel maintains named managers, creates or updates WebViews on JavaFX,
sorts them by z-order and manages visibility, lock state and removal.
HTMLOverlayManager and HTMLWebViewManager handle HTML content, the browser
bridge and desktop input behavior. The pinned panel has an empty-content
removal branch that compares a String to an HTMLContent object. Capture
does not assign removal semantics to an empty prepared request.
Native closeOverlay and visibility commands operate on that registry.
The show request has no native map-coordinate positioning or confirmed
view visibility. CSS positioning in the prepared HTML is preserved as
content. The panel is a desktop presentation object, and the reviewed
empty-map overlay needs a model read without a campaign write.

The existing Headless stage-one observation path already sees native HTML
at the same factory boundary. The offline activation journal now also
accepts the reviewed inline overlay shape there, using the existing phase
and library checks, size and record limits, and disposal. A rule binds the
overlay name and exact effective z-order, locked state and optional
value, as well as the callback phase and native parser context. Matching
rules are spent once. URL, input and other unsupported paths remain
outside the journal. Each immutable show record carries the activation's
owned zone ID alongside its existing session, campaign, library and
macro context. The zone is execution context, not graphical placement.
The existing frame5 record retains its own typed options.

The offline test reuses the same native macro-link evaluator, native
deferred queue and capture boundary already qualified for frame5. The
desktop delivery branch and connected authority are unchanged. A future
controlled connected capture can share the normalized overlay metadata
after resolving an authorized execution zone and qualifying connected
delivery and library synchronization. The earlier upstream, dedicated
server and MCP comparisons remain applicable. No external source was
incorporated. See [pinned HTMLFrameFactory](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/htmlframe/HTMLFrameFactory.java),
[pinned HTMLOverlayPanel](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/htmlframe/HTMLOverlayPanel.java),
[overlay provenance](../third_party/maptool/1.18.9/provenance.md) and
[reuse assessment](REUSE-ASSESSMENT.md).

### PF2e initialization readiness

| Reviewed requirement | Existing evidence and remaining qualification |
| --- | --- |
| Campaign and archive preparation | The exact blank-campaign property set and archive have preparation evidence. The actual archive remains preparation-only. OfflineLibraryPreparation rejects activation, and the existing launch approval admits the marker and reviewed inert fixtures. |
| Bundled resources and script registration | Scoped bundled reads, JavaScript contexts, MTScript and JavaScript registration and replacement have inert evidence. The full archive's exact read and registration inventories, both phases and combined grant are still unqualified. |
| Scoped datastore population | NativeExecution.completeScriptDataWrite routes offline callback writes to requireMarkerAccess. That gate allows only the owning library's order marker in marker mode and denies all writes with scoped scripts. The independent single-value datastore fixture authorizes a separate reviewed macro operation and confers no initialization authority. PF2e uses setLibProperty directly and through the JS write_data helper. Its 19 data JSON files total 55,660,059 uncompressed bytes per import, with pz2e_npc.json alone at 32,526,057 bytes. Initialization also writes gameSystem, image_dict, selectedTheme, customContent, a merged glossary and themes, and restores the enabled-source configuration in onInit. A separate increment must review exact keys, value conversion and size limits, phased writes and readback, deadlines, partial failure and disposal. |
| Map and macro tables | Exact native rename and campaign/GM creation and updates have inert evidence. Current fixture entry points install separate rules. A composed, bounded grant for the real reviewed map, macro tables and other effects remains pending. |
| Deferred execution, frame and local overlay | The native deferred queue, frame5 capture and no-token/no-chat macro-link path have inert evidence. Both PF2e initialization phases schedule work. Qualification still needs a composed contract with both required local recipients and the reviewed Welcome and Party Characters records. The remote leg is unavailable offline. |
| Local overlay prerequisites | The native JavaScript bridge needs the linked callback's resolver. Its registered JSMacro entry does not bind that resolver, and PF2e loadOverlays directly invokes party_overlay. Also, find_pc_libs calls MapTool.tokens.getMapTokens for Player Characters. The headless patch resolves the native Zone, but JSAPITokens still unconditionally dereferences MapTool.getPlayer().getName(), which requires a client even for an empty zone. Both prerequisites need a reviewed offline path. |

The next bounded qualification should address bulk initialization datastore
authority and native conversion with synthetic inputs, then cover owned
blank-map token inspection and resolver binding for linked JS callbacks.
Actual PF2e initialization remains pending. Connected library
synchronization and initialization qualification follow offline
initialization. MCP migration, form submission, deterministic input and
graphical overlay lifecycle remain separate.

### Guarded overlay evidence

The project-owned org.headless.overlay 1.0.0 fixture used native
js.listNS inside the linked macro to bind its resolver before invoking
the registered JS macro. The first fixture had omitted that operation.
It reached local dispatch but threw before HTML preparation, consistent
with the retained undefined-variable path and the known native bridge
behavior. Its evidence remains in artifacts/stage-5e7f11/overlay.
The qualifying fixture is distinct and its evidence is under
artifacts/stage-5e7f11/overlay-bound-resolver.

| Qualified fixture | SHA-256 | Native asset key |
| --- | --- | --- |
| Explicit options | B3929536F18334EF2748B88C3BBD96B22A2480E407511A824B0982D33A226F91 | 3e8e3cc22ff72b83f8980897ceaf67ef |
| Omitted options | E36236F8FD72A09D9EEF696D8110FC0B7245F679DF6426CB9251AE656237C3A7 | aae392fe14a8948b2274e905fd6cf8ee |

Both variants queued the native self-targeted function, returned from
the parent, then used native execLink to deliver the linked macro once.
The decoded argument was overlay probe. Its registered JS macro used
MTScript.evalMacro to emit Inert Party, with heading Inert party,
deterministic value 42 and the original CSS placement declaration.
The explicit options were z-order 7, locked true and value reviewed.
Native defaults were z-order 0, locked false and no value. The capture
identified the owned Grasslands zone and the native JavaScript parser
context. The overlay was captured before the all-recipient link's
unavailable remote disposition, and initialization completed after
both owned operations. The native campaign DTO and zero-token baseline
were preserved. Each positive case exported exact overlay.html and
structured overlay.json from the programmatic capture.

Nine guarded negatives covered missing authority, mismatched name,
z-order, lock, value and macro, unsupported URL content, replay and
oversize. Replay retained the first authorized show and rejected the
second. Four focused regressions covered inline frame capture and
name rejection, and local-first link delivery and queued shutdown.
All 15 qualification and regression JVMs exited normally, disposed
native state and removed their disposable stages. The capture journal
was cleared at disposal. Guard counters reported zero observed
network checks and protected writes. Class initialization and window
observations cover the guarded JVM, with no comprehensive OS network
containment claim.

## Stage 5E.7f.12 Bulk native datastore initialization

### Native reuse and authority

DataFunctions routes data.getStaticData through the existing scoped
resource reader. It uses AddOnLibraryData.getStaticData and the bundled
asset, then MTScriptDataConversion.convertToMTScriptDereferenceType.
Native MTScript json.get and json.merge parse the bundled text and merge
the glossary and theme objects. Native JavaScript calls would enter the
same conversion via MacroJavaScriptBridge.JavaScriptToMTScriptType and
MTScript.evalMacro. The bulk fixture executes the MTScript conversion
path. Linked JavaScript resolver behavior remains a separate qualification.

The pinned TokenPropertyFunctions resolves getLibProperty and
setLibProperty through LibraryManager. The scoped bulk path checks the
exact owned AddOnLibrary, phase and read or write contract before
touching the owned native MemoryDataStore. It uses
MTScriptDataConversion.parseMTScriptString and the resolved library's
LibraryData.setData, which delegates to MemoryDataStore.setProperty.
Explicit per-property futures preserve native update behavior and reflect
the sequential setLibProperty calls made by framework initialization.
Namespace creation and the internal first-init flag remain owned by the
native lifecycle. The grant admits no direct global writes. No external
source was incorporated.

The plan specifies each required resource by phase, path, exact size
and SHA-256, and each required write by phase, property, create or update
category, and native type. Byte and count limits apply before native
conversion or dispatch. The owning callback already binds the prepared
identity, campaign, zone, and original deadline. Reading a property is
limited to the approved phase and address. The lifecycle checks all
required resources and completed writes before reporting success.
Partial writes are observable before disposal. Disposal removes the
owned namespace and prepared assets, while an uncertain operation
continues to require fencing and the existing owned-JVM cleanup policy.
These are sequential writes with no transactional rollback.

### Workload and bounds

The activation archive allowlist and size ceilings remain unchanged.
The synthetic archive uses the existing two allowed bundled script
entries to carry valid JSON array text. Native static resource loading
reads 207 bytes across those entries. The native MTScript fixture then
materializes approximately 55.7 MB of JSON input across three synthetic
properties using deterministic strings. That matches the reviewed PF2e
import's byte scale, with a simpler shape and smaller object graph.
Archive admission of a 55.7 MB uncompressed activation fixture and
the real PF2e allocation profile remain unqualified.

The positive plan was set before execution to 11 writes, 207 resource
bytes, 34,000,000 bytes per property input and 57,000,000 total property
input bytes. The activation deadline was 23 seconds and the existing
guard supervisor used a 35-second process deadline. The probe used a
fixed 512 MiB JVM heap cap and a 1 GiB process working-set acceptance
limit. Windows peak working-set samples include native memory and JVM
overhead. Retained size measures UTF-8 serialized user properties,
excluding native object overhead and lifecycle bookkeeping. The
process deadline also bounds synchronous interpretation and conversion
that cannot be preempted by the per-effect deadline.

Native string input containing an object becomes JSON_OBJECT, with
nested arrays, strings, numerics, booleans, null and Unicode preserved.
The pinned converter handles a top-level array string differently.
Its string branch calls getAsJsonObject before testing for an array
and falls back to STRING for a top-level array. The policy rejects a
conversion result that fails the reviewed native type. The nested
array assertions qualify the object path, and arbitrary top-level
array conversion remains outside this increment.

### Guarded results

The project-owned fixture namespace is org.headless.bulk, version 1.0.0.

| Scenario | Archive SHA-256 | Native asset key |
| --- | --- | --- |
| Positive | 26F719078D6933A274F4B3B4A8F3F624A72F1474BE440C1947751871713023C5 | c37edde3a50b31500f2932afe11ca4b3 |
| Partial failure | D295523179C7924AFB3DD6BAA978E999852B7F82BD862356DAF36E8AE2AC18AA | ae5d490210c592d0c06f5addbd1a790e |

Both phases in the positive case completed. Direct datastore readback
verified the merged glossary and themes, original starter/homebrew
selection, native long and double values, all three exact synthetic
payloads and the completion marker. The first-init flag was false.
The unrelated namespace and native campaign DTO were preserved.

| Measurement | Positive | Partial failure |
| --- | ---: | ---: |
| Archive uncompressed bytes | 1,913 | 1,943 |
| Bundled resources read | 2 | 2 |
| Bundled resource bytes verified | 207 | 207 |
| Completed property writes | 11 | 7 |
| UTF-8 property input bytes | 55,660,291 | 329 |
| Retained serialized user bytes | 55,660,213 | 276 |
| Activation and completion observation | 1.733 s | 1.334 s |
| Peak process working set | 438,943,744 bytes | 257,216,512 bytes |

The partial case failed deliberately in onInit MTScript after updating
the glossary. Native readback showed the updated glossary, first-phase
themes and original selected sources. The completion marker was absent.
No automatic replay occurred. Safe disposal cleared the namespace and
asset scope while preserving unrelated state.

Sixteen focused negative cases covered missing authority, foreign
campaign, session and library identity, wrong resource or digest,
resource and input byte limits, unapproved property, write count,
expiry, replay, unrelated mutation, missing required work and the native
top-level array conversion mismatch. The bulk JVMs also verified
rejection after disposal. All 18 qualifying runs completed owned
cleanup. Class traces and guard counters observed no client or renderer
initialization, network checks or protected writes within the guarded
scope. This evidence does not establish OS-wide containment.

Evidence is under artifacts/stage-5e7f12/bulk-qualified. The initial
support compile error and first-run disposal assertion are retained in
the sibling evidence directories. The first positive activation and
native readback succeeded, and the probe's asset accessor assertion was
corrected to recognize the existing disposal exception. The partial
case ran once.

The next increment can qualify the native linked JavaScript resolver
and blank-map read. The bulk evidence is synthetic and phase-scoped.
PF2e initialization still requires a composed reviewed grant, actual
resource workload qualification and owner authorization.

### Shared scenario contract

The same OfflineLibraryActivation can now hold a single Scenario for
the exact prepared archive and owned zone. The internal contract
combines scoped script permissions with reviewed bulk datastore, map
rename, macro-table, presentation and deferred rules. Effect gates
remain in their native paths. All declared datastore, rename,
macro-table, presentation and deferred effects must complete. Scripts
do not receive or expand the scenario grant.

After a known failure the scenario moves to cancelling and revokes
further effects before a trusted harness can read partial state.
The existing native disposal path is scheduled automatically and
bounded by the approved cleanup limit. Timeout or uncertain work
preserves the fencing policy and leaves owned-process termination to
the supervisor. Native disposal removes the owned datastore scope.
It does not reverse a model mutation or verify rollback.

Five guarded cases composed the bulk effects with a frame5 rule. They
qualified both families under one grant, automatic cleanup after a
deliberate partial failure, rejection of an out-of-scope frame,
rejection of missing required presentation before completion and
rejection of an incorrect target zone before activation. The combined
positive fixture SHA-256 was
4A366F83FA5EAEC95A7372FDE18D384E2E743C3836C7BF596654CD168A37B1CA,
with native asset key 62079c30278fe64b490aaefebf39691d. Evidence is under
artifacts/stage-5e7f12/scenario-qualification. This does not qualify
every effect family executing together or expose a public scenario
submission operation.

## Stage 5E.7f.13 Native linked JavaScript resolver

### Pinned reuse and resolver ownership

The pinned MacroJavaScriptBridge enters with the current
MapToolVariableResolver and sets a JVM-global field. js.createNS
registers a named native context, js.listNS enumerates native contexts,
and both use that same bridge entry. js.evalURI normally resolves the
URL through LibraryManager and reads it before the native Graal engine
evaluates it. The existing scoped offline path instead resolves only
the approved lib:// namespace through the prepared native AddOnLibrary
and LibraryData.getStaticData. It runs the returned asset in the
owned native context. The linked qualification adds per-phase identity
checks at that existing boundary and introduces no new loader.

MTScript.registerMacro creates a native JSAPIRegisteredMacro in the
current JSScriptEngine context and stores it in JSMacro. Pinned
JSMacro.childEvaluate receives the invocation's native resolver but
calls JSScriptEngine.applyFunction without binding that resolver.
The engine establishes the JavaScript context and preserves native
argument/result conversion, while JSAPIMTScript.getVariable and
evalMacro use the bridge resolver. A prior js.listNS inside a
different native MTScript resolver can therefore leave the wrong
binding for a direct registered invocation.

The scoped direct invocation now binds the native caller's resolver
around the unchanged native evaluator and restores the prior binding
in all exit paths. A nested bridge evaluation also restores its caller.
Authorized linked callback entry and exit fence the singleton binding
so it does not survive in the owned offline execution. This remains
an EDT, one-JVM-per-session result. It establishes no multithreaded
resolver behavior, desktop change or connected authorization. The
native context registry and prior replacement/disposal mechanisms
remain authoritative. See [the pinned bridge](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/MacroJavaScriptBridge.java),
[registered evaluator](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/script/javascript/JSMacro.java)
and [MTScript API](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/script/javascript/api/JSAPIMTScript.java).

The upstream spot check covered the merged JavaScript context-map
concurrency and error reporting changes, plus the browser bridge
discussion. These address different boundaries. The prior dedicated
server and MCP alternative assessments did not identify an equivalent
offline linked resolver. The change reuses pinned AGPL MapTool
mechanisms and includes no external source or new dependency. See
[context registry PR #6354](https://github.com/RPTools/maptool/pull/6354),
[error reporting PR #6088](https://github.com/RPTools/maptool/pull/6088),
[browser bridge issue #1734](https://github.com/RPTools/maptool/issues/1734),
[reuse assessment](REUSE-ASSESSMENT.md) and
[overlay provenance](../third_party/maptool/1.18.9/provenance.md).

### Scenario enforcement and guarded trace

One reviewed scenario binds the exact prepared archive, offline
session, campaign and zone. Its linked plan specifies named contexts,
phase-specific resource loads, SHA-256 and byte count for each
resource, a cumulative resource-byte limit, and one use per required
context, registration, direct invocation, listing or nested bridge
action. An approved nested evalMacro source stays subject to existing
effect gates. Completion requires every expected linked step. A
failed policy check retains the original denial separately from the
native parser result, fences subsequent work and initiates safe
scenario cleanup. The existing timeout and uncertain-outcome rules
apply. No public JavaScript execution entry point was added.

The fixture's first phase produced 37 through a native registered
macro and native MTScript UDF. The second phase first ran native
js.listNS in a different resolver, then called the registered macro
directly with no additional bridge call in its caller. That invocation
observed the correct resolver, loaded the second bundled JS resource
through nested native evalMacro and js.evalURI, and called the native
MTScript UDF again. Direct Graal binding readback proved the second
result, 77, and the helper-resource marker. Both retaining and
replacing the named context passed. Native disposal removed owned
registrations, closed current and retired Graal contexts, and preserved
the unrelated context and its callable result of 99. No campaign
change occurred.

The inert org.headless.linked 1.0.0 archive identities are:

| Variant | SHA-256 | Native asset key |
| --- | --- | --- |
| Retained named context | 8D50983F9AA926015EE5B61631B5C254A304C1BB5563FA9B871E6DA5D8BCBAD0 | a4b8c31b0dc72fac529c314965c7a1c0 |
| Replaced named context | EC6A165E54469D0CCC2F7E374607091533AD62F9FFAA5D9D4E2A3468E84A7C10 | 2bb6b9d92d9e1b39e9ce9b609aa322a4 |

The approved first.js is 724 bytes with SHA-256
09BAF790CCBCD80B161BD2700BB6341AB05F1875CC3D3E7A31D635CE309B42AA.
The approved init.js is 260 bytes with SHA-256
E89DD4B7D6C02C4DB8E44AD1A31707E6A422E3BF70F275CC34471063ED96F731.
The positive plan used a 4 KiB cumulative linked-byte limit, 20-second
activation and five-second native cleanup, with the existing 35-second
guard supervisor. The guard observations cover the disposable JVM scope
and do not establish OS-wide containment or a hostile-script sandbox.
Fifteen negative cases covered missing authority and missing scenario
envelope, campaign/session/library identity, resource digest and byte
budget, unapproved and external resources, context and registration,
phase, expiry, replay and nested evaluation. Post-disposal invocation
was rejected and the unrelated callable remained usable. The resource
budget case retained the original policy exception, linked-source and
native bridge stack frames alongside the parser failure. All 18
qualification JVMs, including the final-build positive check, completed
native disposal and session cleanup. Six focused regressions passed
across scoped resources, registration replacement, scenario failure
cleanup, deferred execution, local macro-link and frame5 capture.

Native diagnostics and step traces are under artifacts/stage-5e7f13.
Adding JSAPIMTScript to the checked overlay changed the pinned source
closure digest to E57EB78C8486A6F9EB28F509049AB70AE2DE9E9CB9CF9C3119608A82E6BD2357.
The production and isolated-host build checks pin the same closure.
Upstream source and the official MapTool 1.18.9 JAR remain unchanged.

### Remaining PF2e dependency

Static comparison of the reviewed archive confirms both initialization
callbacks create a named namespace and load lib:// JavaScript.
loadOverlays calls its registered party_overlay macro directly.
The qualified resolver boundary addresses that calling structure.
The real blank-map dependency remains: find_pc_libs calls
MapTool.tokens.getMapTokens for Player Characters, and the pinned path
still calls MapTool.getPlayer() even when the zone has no tokens.
Qualify that read without a client in the next increment. No PF2e
callback, rendering, blank-map read or gameplay operation ran here.

## Stage 5E.7f.14 Native offline map and token reads

### Native boundary and reuse

The pinned MapTool 1.18.9 source paths below are relative to
`src/main/java/net/rptools/maptool`.

| Native entry point | Model operation and dependency |
| --- | --- |
| `client/functions/MapFunctions.java` | `getMapName` resolves a GUID through `Campaign.getZone` or matches the display name exactly. Enumeration uses campaign zone order. The approved offline listing exposes only approved zones, retaining native ordering and output formatting. |
| `headless/NativeContext.java` (Headless project) | The linked JavaScript named-map entry uses exact `Zone.getName()` lookup. The no-argument entry uses the explicit owned zone. Both operate on the active offline campaign, independent of desktop selection. |
| `client/script/javascript/api/JSAPITokens.java` | `getMapTokens` normally resolves the zone via the renderer and obtains the current player for token ownership checks, including the empty case. The scoped offline branch verifies trusted script context and approved zone identity, then uses `Zone.getAllTokens()` in native order. |
| `client/script/javascript/api/JSAPIToken.java` and `model/Token.java` | Several inherited getters eagerly obtain player identity. Scoped handles read approved native identity, display name, map, position, PC status and property values. Raw properties keep native null semantics. Default-aware reads use the owning campaign's native token type and defaults, without evaluating property expressions. |
| `model/Campaign.java` and `model/Zone.java` | Native GUID membership, zone ordering and token membership remain authoritative. Position reads are native model coordinates. Grid, footprint, geometry and initiative remain in the model. Renderer-dependent footprint and viewport operations are outside this qualification. |

These model reads need no connected datastore proxy, renderer, player, desktop
selection or server command. Unrelated token getters and mutation paths can
require them and are outside the read plan. Connected IPC already inspects the
synchronized campaign under server authority. The desktop and connected macro
paths still use their existing player and token visibility mechanisms when
there is no offline callback. This was checked in source. A future connected
test should verify GM and player visibility and token ownership behaviour on an
owned server, alongside connected library synchronization.

Reuse was preferred over importing code. The prior Dustin Headless
comparison is recorded in [the reuse assessment](REUSE-HEADLESS.md).
Upstream has moved some Zone operations away from renderers and consolidated
token macro lookups. Neither change was adopted for the scoped pinned path.
See [upstream #6054](https://github.com/RPTools/maptool/pull/6054) and
[the MapTool release notes](https://github.com/RPTools/maptool/releases).

### Scenario contract and guarded results

The reviewed scenario binds the existing activation grant to the exact offline
session, campaign, archive and prepared library. Its read plan checks the
callback phase, zone GUID and object identity, native token membership, permitted
operation kinds and exact property names. It inherits the one-use grant, original
deadline and failure/disposal policy. Required operation kinds are completion
criteria. They add no authority. Unsupported reads and mutation attempts through
scoped handles are rejected, and retained handles cannot be used after disposal.

The project-owned `org.headless.mapreads` 1.0.0 positive archive SHA-256 is
`839E97D179D743324F1A97B934E949714388B0D469D883DF12AB89F9CA86BE23`.
Native asset key is `8aa856633763a3878192e1cb856139ec`. The fixture campaign
GUID is `1234567890ABCDEF1234567890ABCDEF`. The baseline is constructed prior
to dispatch with native models. Token construction temporarily uses the
existing owned campaign context for native defaults. No synthetic player,
client or renderer is installed.

The linked JavaScript macro invoked actual native Graal token access and
native MTScript map functions. Exact name and GUID resolved Populated Floor
(`22222222222222222222222222222222`). Empty Hall
(`11111111111111111111111111111111`) returned an empty collection by both
name and the explicit current zone. The approved map listing omitted Unrelated
Room and its token. Populated Floor returned Amber and Cobalt in native order,
with exact GUIDs, positions (17, 43) and (91, -7), and native PC/NPC status.
Amber returned stored Signal U+03B1. Cobalt returned null for the raw property
and the native default `default-signal` for the default-aware read.

The positive read used 23 operations, six collection items and 271 UTF-16
result units within limits of 30, eight and 1,024. Java 21 used the supported
module opens, the fresh production class output, the official standalone
MapTool JAR and a separate guarded fixture classpath entry. The activation
deadline was 20 seconds, native cleanup five seconds, and the outer JVM
supervisor 35 seconds.

The positive and 11 denial cases passed. The denials covered missing grant,
wrong session and campaign, unknown GUID and name, wrong case, unapproved map
and property, result limit, expiry and a rejected token mutation attempt.
Post-disposal access and replay were checked inside the probe. The focused
linked resolver reuse and scenario target rejection regressions passed.

Native campaign DTOs matched byte for byte, covering map and token identity,
names, properties, initiative, grid and geometry. The read added no datastore
values. The expected activation marker, owned library registration and scoped
assets followed the existing activation/disposal lifecycle. Unrelated datastore
state and the baseline registry were preserved. All twelve qualifying JVMs
exited normally and their session directories were removed. The separate final
evidence-export run also exited and cleaned up. Guards observed zero network
checks and protected writes within the disposable observation scope. This is
limited process-level evidence and does not establish OS-wide containment.

Evidence is under `artifacts/stage-5e7f14`. The `reads-final` directory
contains the qualification matrix. `reads-evidence/positive` contains the
exact protobuf snapshots, native read report, reviewed fixture, class trace,
and process and cleanup records. Earlier fixture setup and reporting
diagnostics are retained.

### Remaining qualification

The inert read covers the calling shape of PF2e's `find_pc_libs` blank-map
lookup. The next qualification requires a separately reviewed combined
scenario binding the exact PF2e archive and campaign, both initialization
phases, scoped datastore and registration effects, model changes, presentation,
deferred work and cleanup. Actual PF2e initialization and connected
synchronization remain pending. Viewport and `getViewCenter()` are separate.


## Stage 5E.7f.15 PF2e combined initialization preflight

The accepted linked resolver and map-read changes were checkpointed as
`2316095480544e6b23ed0ed0356162fcedd656ad` and
`e11604e61fdd0e70db2ceb5aca01360bebfd8344`, respectively. The map-read
checkpoint includes the native fixture construction helper.

The input audit verified PF2e namespace `ca.pz2e`, version `0.16.1`, and
source revision `bb2cb62037d6d06507343e50d1787f8d744f0192` on
`development/test-infrastructure`. The exact archive SHA-256, native
asset key, campaign-properties SHA-256 and historical campaign SHA-256
matched the reviewed identities. The historical campaign was verified
by hash only. Static resource identities and shapes are recorded in
`artifacts/stage-5e7f15/static-preflight.json`.

The archive's `Load_Addon_JSON.mts` reads every matching data JSON with
`data.getStaticData` and passes its result directly to `setLibProperty`.
Both callbacks call this loader. The 19 direct-import resources total
55,660,059 bytes per phase before conversion or glossary and theme
merging. Seventeen have object roots. `pz2e_enabledSources.json` and
`pz2e_publications.json` have array roots.

The scoped static read uses native `MTScriptDataConversion` to dereference
JSON assets. That path can yield a Gson JsonArray. The current
`OfflineBulkInitialization.write` admits String, Number, Boolean and
JsonObject inputs and would reject a Gson JsonArray before calling the
converter. The pinned converter has no effective JsonArray object branch,
and the previously qualified array-string rejection shows that coercion
to text does not establish native JSON_ARRAY storage. The array properties
are required inputs to the reviewed initialization, so the combined run
stopped before dispatch.

There is a second definite policy dependency. During onInit, PF2e reads
and saves the current `pz2e_enabledSources`, imports the archive default
through the loader, then restores the saved value. The current bulk plan
allows one write per phase and property and rejects a second use of the
same rule. The scenario needs an ordered, bounded pair of updates with
readback of the restored value. The archive profile also still admits
the exact reviewed PF2e identity for preparation only. Any future
activation must require a complete reviewed scenario for that identity.

The next qualification should exercise native array conversion and
the ordered restore with an inert library before finishing the exact
PF2e effect plan. Retain resource hashes, the existing operation limits,
and strict target, phase and deadline checks. The targeted upstream
review did not establish a compatible correction to adopt.
See the [MapTool release notes](https://github.com/RPTools/maptool/releases)
and [native library function documentation](https://docs.rptools.info/docs/add-ons/mtscript-lib-functions/).

No scenario grant was issued, no JVM started, and the single real PF2e
initialization attempt remains unused. Native blank-campaign preparation
evidence is reused from Stage 5E.7f.2. Live callback, memory, guard,
presentation and cleanup results remain pending for the combined run.
Connected library synchronization qualification still follows successful
offline initialization.


## Stage 5E.7f.15.1 Native JSON arrays and ordered datastore effects

The pinned static asset dereference path can produce a Gson JsonArray
for JSON assets. The scoped writer now sends typed arrays to
DataValueFactory.fromJsonArray. MapTool deep-copies the input into
JsonArrayDataValue, writes it via the owned LibraryData and MemoryDataStore,
and returns JSON_ARRAY on direct native readback. The pinned MemoryDataStore
serialization also distinguishes undefined arrays and serializes defined
arrays as JSON. This increment observed in-memory readback. The existing
string conversion, archive admission and connected paths were preserved.

The inert fixture uses the two already admitted bundled resource paths.
The real static-resource function reads their JSON text and native MTScript
json.get extracts typed arrays. Those values retain their native type from
the write boundary through native readback. The test covers a string array,
an ordered object array, nested and empty arrays, numbers, numeric-looking
strings, booleans, null, and Unicode. Direct loading of the real PF2e .json
entries remains part of combined qualification.

A scenario can supply an immutable ordered write list instead of the
existing unordered single-write rules. Each position identifies the exact
phase, property, create or update category, native type and SHA-256 of
the reviewed input representation. The byte count and optional digest
check use the UTF-8 form of the input. Native array storage uses the
typed object. The cursor advances only after the native write settles.
An out-of-order, mismatched or extra operation fails the scenario.
Completion still requires every resource and write plus native lifecycle
completion. A failed script revokes authority before bounded host-side
readback and owned namespace disposal.

The positive synthetic org.headless.ordered 1.0.0 fixture has SHA-256
0C89B518E24D88E6DA6075357BA634A46C1A62E9291AA499410A72E326563E78
and native asset key ea80993bc015ff0302896745157a9b0f.
The distinct partial-failure fixture has SHA-256
A7CD1BDDD413D5A41C206384D51204D1662B7F3E39CE290A54D6964A409B3520
and native asset key 167ffcbbcec919d45f7b37237bb664e7.

The first phase seeded the typed arrays, the initial selection, glossary
and themes. The second phase wrote the default and restored the original
selection, merged glossary and themes, and wrote the completion marker.
The separate partial-failure fixture stopped at a deliberate native
assertion after the default write. Direct readback after revocation found
the default still present, the restore and merges absent, and no completion
marker. Automatic disposal removed the owned library, namespace and assets.
The unrelated namespace and campaign snapshot were preserved in both cases.

| Measurement | Positive | Partial failure |
| --- | ---: | ---: |
| Bundled resource bytes | 228 | 228 |
| Native write input bytes | 301 | 185 |
| Completed native writes | 11 | 7 |
| Retained serialized user property bytes before disposal | 209 | 162 |
| Owned namespace bytes after disposal | 0 | 0 |
| Activation time | 1,272 ms | 1,288 ms |
| Peak process working set | 247,226,368 bytes | 248,836,096 bytes |

The focused original workload rerun wrote 55,660,291 bytes and retained
55,660,213 serialized bytes. It used 444,121,088 bytes peak working set
and 1,845 ms activation time. The synthetic scenarios kept the 23-second
execution, five-second cleanup, 35-second process, 512 MiB heap and
1 GiB sampled working-set bounds.

All 18 qualification JVMs passed and cleaned up, including 16 negative
cases for missing authority, incorrect identity, phase, resource, type,
default and restore input, ordering, extra writes, completion, expiry and
replay. The probe also rejected access after completion and disposal.
Guards recorded zero network checks and protected writes in the
disposable JVM observation scope. Evidence, including the earlier
synthetic fixture admission diagnostic, is in artifacts/stage-5e7f15-1.
The initial fixture was rejected before callback dispatch because its
event inventory omitted the existing required JavaScript phases. The
qualifying fixture restored those event entries within the existing
archive guard.

Focused regressions passed for the original bulk workload, array-text
rejection, scenario partial cleanup, scoped resources and out-of-scope
resource rejection, deferred execution, and the legacy native activation
marker. The reviewed single-property IPC fixture also passed its write,
parser failure, cancellation and real expiry cases, along with its
offline startup and shutdown controls.

The isolated PF2e archive profile still permits preparation only.
The two datastore prerequisites are qualified on inert inputs. The
combined PF2e scenario still requires a reviewed exact-identity
activation profile and a complete effect plan before callback dispatch.


## Stage 5E.7f.15.2 Actual PF2e initialization preflight

Stage 5E.7f.15.1 was checkpointed at
`21c66cc1cf5578599e4a73d041aad1e31f4fd4e6`. The archive, source revision,
native asset identity, campaign properties and supporting historical
campaign matched the previously reviewed values. All 19 direct-import
resource digests matched F15. The historical campaign was verified by
hash only.

The owner approved the PF2e-only datastore bounds of 55 identified static
reads, 114,334,336 resource bytes, 48 identified property writes and an
aggregate write-input ceiling of 120,000,000 bytes to be tightened to the
derived contract. The 19 direct data files alone total 105,576,674 compact
UTF-8 bytes over both imports when measured with the pinned standalone
JAR's Gson implementation. The largest individual compact value was
30,737,982 bytes. These are static input sizes and exclude merged and
lifecycle values. The existing per-value, heap, working-set, deadline,
archive and single-attempt limits were preserved.

The archive declares two MTScript event handlers, onFirstInit and onInit.
Each handler enumerates the bundled JavaScript and loads it through
js.evalURI. Static inspection found 134 literal JavaScript registration
names. The single name outside ca.pz2e is mt.rest_call, registered at the
top level of library/public/script/Helper/rest_call.js. Its exact resource
SHA-256 is 9EFC8798F280BC692922C26F77C6F57E2F562974586F35E2E2BCAE1BA530622B.
The controlled overlay checks registration against the approved names
before insertion into the native JVM-wide JSMacro registry. The helper
can invoke REST.get if called. No such invocation was observed because
the callbacks were left undispatched.

The reviewed initialization scope did not include registering and
replacing this REST-backed name outside the prepared library namespace.
The additional datastore approval did not add that effect. A scoped
continuation would require express owner review of this single
registration and onInit replacement from the exact reviewed resource and
owned context. The grant would exclude invocation of that name and
retain the existing network guard. The linked script contract also still
needs exact bounded counts for repeated evaluations of the same parser
source in the resource and macro-table loops.

The exact review records are in `artifacts/stage-5e7f15-2`. No native
campaign or activation JVM was started in this increment. No execution
grant was issued, consumed or revoked. The single authorized attempt
remains unused. The callback-free native preparation evidence from F7f.2
was reused. Combined runtime state, resource conversion, measurements,
presentation and cleanup remain unverified. Connected qualification
still depends on successful offline initialization.


## Stage 5E.7f.15.3 Registration-only helper and effect inventory

The [PF2e initialization effect inventory](PF2E-0.16.1-INITIALIZATION-EFFECTS.md)
reconciles both phases with the reviewed scenario, including resource identities,
datastore, native model, deferred work and external-effect boundaries. Its
ignored archive index contains per-entry digests and source locations from
static parsing. No archive JavaScript was evaluated to produce that index.

The exact rest_call.js resource is 456 bytes with SHA-256
9EFC8798F280BC692922C26F77C6F57E2F562974586F35E2E2BCAE1BA530622B.
The scenario policy reserves parser key js.mt.rest_call for the reviewed
archive, native asset key, owned ca.pz2e context and exact resource.
It allows only initial registration and replacement during the designated
MTScript phases. The existing native registry retains the name for lookup.
The registration replaces both the native callable and the reviewed script's
guest binding with denial handlers. Native parser and deferred ownership
checks give the helper no execution authority. An independent native REST
entry fence rejects REST operations within offline initialization callbacks
before request construction. Guards remain unchanged.

The inert positive fixture SHA-256 is
655817B79FA7284595F3CB34CEAC916CDDB1F93AB5E0AD0B3A5A2839F2F3AB89
and its asset key is ea51f77400a5c74184715edba89a081c.
It used a different registration and guest function in a synthetic namespace.
Native lookup observed the definition in both phases and cleanup removed the
owned entry and contexts while preserving an unrelated registry entry.
Seven denials covered resource digest, foreign identity, unrelated
registration, parser invocation, nested bridge invocation, guest alias and
native REST entry. The REST check used a non-address sentinel and stopped
before executing the native request path. No fixture executed the real
PF2e helper. All eight JVMs exited and removed their disposable sessions.
Guard observations were zero network checks and protected writes within
the measured JVM scope.

The pinned Java 21 production build and four focused regressions passed.
They cover linked resolver reuse and replacement, and ordered datastore
completion and partial cleanup. The source closure digest is
2A6E4C6B895D27B6C1127F13EFFB5FFB97869BFEA05D1BA2CEBA516794E83094
after adding the pinned native REST source to both overlay build checks.
Early patch diagnostics are retained under artifacts/stage-5e7f15-3.
No PF2e campaign was created and the single real initialization attempt
remains unused. Archive activation, counted repeated linked steps, and
the composed grant still require the work described in the inventory.

## Stage 5E.7f.15.4 Final preflight and native memory boundary

Stage 5E.7f.15.3 was checkpointed locally as
`472617869c4d97e012d349864604215cea792dc3`. The framework revision, exact
archive SHA-256 and native asset key, campaign properties and historical
campaign hash matched the previously reviewed identities.

The source-grounded occurrence record is
`artifacts/stage-5e7f15-4/linked-occurrence-preflight.json`. In each phase
the reviewed root handler schedules one named-context evaluation of each
of 172 linked JavaScript resources, totaling 680,985 bytes per phase.
The 57 stored public MTScript macro definitions and the 134 literal
JavaScript registrations are separate from invocation.
`mt.rest_call` remains registration-only. The traced bridge count is 70
in First and 121 in Later, including repeated exact datastore and
macro-table expressions. The two phases require 55 static reads and
114,334,336 read bytes, and 25 plus 23 identified property writes. The
19 direct imports account for 105,576,674 compact write-input bytes
before merges and other values. No revised aggregate write allowance
was issued.

The internal linked plan now supports an explicit occurrence count for
a reviewed per-phase EVAL step. Each occurrence is consumed before the
parser runs. All other steps retain their one-use rules. Completion
rejects unconsumed occurrences and the first excess call is denied.
The counted positive, overrun and incomplete cases passed. Unchanged
linked reuse, replacement and replay cases and the approved helper's
positive registration, indirect denial and REST entry denial passed.

Native preparation confirmed a fresh Grasslands campaign and installed
the approved property and sight definitions. The baseline assertions
verified empty campaign and GM macro tables, initiative
inventory, and add-on registry. The checked archive was then passed to
the existing native preparation-only importer at the approved 512 MiB
heap cap, with unchanged archive and JVM guards.

The JVM failed at 32.769 seconds while Gson parsed the native JSON
asset pz2e_npc.json (32,526,057 bytes). The retained
`JsonParseException` has an underlying `OutOfMemoryError: Java heap space`
from `JsonElementTypeAdapter` during `Asset.createJsonAsset`.
This is a callback-free preparation failure. The F7f.2 preparation
invocation had no explicit 512 MiB heap cap, and the inert 55.7 MB case
did not exercise this archive materialization path. The failure
occurred before native preparation could return the library or its
traversal order. Native `getAllFiles()` takes its order from
`Map.copyOf` keys, so ZIP order is not substituted for the actual order
in a prospective per-property grant.

The owned JVM exited with code 1, the temporary session was removed, and
no staged archive remained. The guards observed zero network checks and
protected writes within their JVM observation scope. No activation grant
was issued, no callbacks ran, and the one initialization attempt
remains unused. The exact archive remains preparation-only. Full
activation admission and the tightened complete grant were not installed.
Retained native logs and process evidence are under
`artifacts/stage-5e7f15-4/native-preparation`.

Continuing requires a memory decision: review a separately bounded
callback-free sizing run with a different heap budget, or approve
a lower-retention native preparation design under the existing cap.
Both options retain exact resource verification and the original
archive and execution restrictions. Connected synchronization remains
pending offline initialization.

## Stage F15.4a Callback-free native preparation memory qualification

The verified F15.4 production class tree ran with the standalone MapTool
1.18.9 JAR and Temurin 21.0.13.1. The disposable sizing probe used the
supported module opens and `-Xmx8g` without an explicit `-Xms`. The 65-second
preparation deadline, eight-second diagnostic grace, guards and archive
bounds remained in force. The archive, native asset key, campaign properties
and framework revision matched the inventory. The production class tree
remained unchanged. The one previously authorized framework initialization
attempt was not used.

Native archive validation, import and AddOnLibrary construction took
31.475 seconds. The owned JVM exited successfully after 33.961 seconds,
including bootstrap, readback, a single controlled collection while the
prepared graph was live, and native cleanup. All 19 direct-import data
resources were available from the prepared LibraryData, totaling
55,660,059 exact source bytes. Each native asset was checked for size,
SHA-256 and parsed JSON root. Two resources were arrays. The scoped library
retained all 57 stored public macros and the expected system text,
inventory script and NPC PNG.

| Measurement | MiB |
| --- | ---: |
| Configured maximum Java heap | 8,192 |
| Heap used before import | 56.5 |
| Peak heap observed in a sample with Gson on the importer stack | 603.6 |
| Peak sampled heap used | 783.6 |
| Heap used immediately after import | 744.0 |
| Heap used after one controlled collection of the still-live preparation | 575.9 |
| Peak committed heap | 1,440.0 |
| Peak sampled JVM non-heap used | 46.3 |
| Peak direct buffer bytes | 13.2 |
| Peak Windows process working set | 1,072.8 |
| Last observed working set | 192.4 |
| Peak sampled Windows private commit | 1,726.4 |

Mapped buffers reported zero bytes. Native Memory Tracking was not enabled.
Windows private commit includes JVM and other private allocations. It is
not an isolated native-memory total. The machine reported 31.91 GiB of
physical memory and 13.60 GiB available before the run.

The 32,526,057-byte pz2e_npc.json resource that failed earlier at 512 MiB
imported successfully and retained its native object root. Cached lookup
after import took 0.050 ms and native shape and byte verification took
117.668 ms. The heap samples bracketing verification were unchanged.
The nearest Windows working-set samples rose by 1,142,784 bytes. Those
samples include concurrent process activity. The native importer does
not report a per-entry parse timer. Cached readback times and sample
deltas are not attributed to parsing or graph allocation.

The complete effective arguments, incremental logs, memory sample series,
per-resource timings, class trace and process evidence are under
`artifacts/stage-f15.4a/native-preparation`. The initial launcher setup
encountered a missing evidence parent directory and stopped before a
JVM was launched. The actual sizing launch executed once. It verified
native Grasslands state and the empty datastore and registry, retained
preparation-only activation rejection, and did not initialize a desktop
client, server, renderer, browser or JavaScript engine in the class
trace. Guard counts were zero for network checks and protected writes
within their observed JVM scope. The owned JVM exited normally, the
staged archive was released, and the disposable session was removed.

The 512 MiB cap failed previously. The 575.9 MiB post-collection live
heap and 783.6 MiB sampled peak describe the measured 8 GiB run. They
do not establish the smallest successful cap. The working set also
exceeded the historical 1 GiB acceptance reference. A 2 GiB heap cap
and 2 GiB working-set budget are reasonable starting limits for a
separately authorized PF2e preparation qualification. The user's
normal 8 GB configuration provides more headroom than this preparation
used. Combined initialization memory and time remain unmeasured,
and permanent defaults are unchanged.

## Stage F15.4b Predispatch memory reconciliation

The accepted F15.4 and F15.4a implementation, fixtures and evidence were
checkpointed as b7e590e8c50d828f8ba095f792ad812b57561242. The exact PF2e
archive, native asset key, source revision, campaign properties and
historical campaign hashes were reverified without running MapTool.

The static occurrence audit confirmed 172 linked JavaScript evaluations
and 134 JavaScript registration identities per phase, together with 57
stored MTScript definitions. The audited callback and helper trace has
70 First and 121 Later bridge evaluations. It includes 55 static reads of
114,334,336 bytes, and 25 First plus 23 Later property writes. Native
file iteration determines the order within resource groups. Exact
ordering for the grant must be derived in the same prepared JVM; archive
directory order is not a substitute. The approved registration-only
resource still resolves to the exact js.mt.rest_call identity. Invocation,
REST and external network access remain denied.

The approved initialization limits are a 512 MiB maximum heap and a
1 GiB process working set. The callback-free 512 MiB preparation failed
while parsing pz2e_npc.json. Under the separate sizing authorization,
preparation needed 575.9 MiB of live heap after one controlled collection,
reached 783.6 MiB of sampled heap use and 1,440 MiB of committed heap, and
reached 1,072.8 MiB of Windows working set and 1,726.4 MiB of private
commit. The one-time 8 GiB diagnostic maximum did not establish a minimum
successful production cap and is not approval to raise the initialization
budget.

A proposed limit for the single bounded PF2e attempt is a 2 GiB maximum
heap and a 2 GiB process working-set ceiling, with an ergonomic initial
heap and no new tuning options. Those values are approximately 2.6 times
the measured heap-use peak and 1.9 times the measured working-set peak.
The import data and initialization phases may have different memory
requirements. The proposed limits require owner authorization and leave
the existing resource, write, deadline, archive and I/O bounds in force.

The memory gate stopped dispatch. Exact archive activation admission
remains preparation-only. No combined grant was issued, no new JVM
started, and the single initialization attempt remains unused. The
static category inventory remains authoritative for reviewed effect scope.
The final runtime order and input digests, active model changes and
presentation completion remain unverified. The reconciliation is in
`artifacts/stage-f15.4b/predispatch-reconciliation.json`.

## Stage F15.4c First combined offline initialization attempt

The exact reviewed PF2e 0.16.1 archive and campaign properties passed
native preparation in a fresh offline campaign. The same JVM derived
the phase-specific contract in native file order. The contract recorded
55 static reads totaling 114,334,336 bytes and 48 ordered property
writes (25 First and 23 Later) totaling 107,865,237 compact JSON bytes.
These counts describe the planned contract. A separate first preflight
failed before dispatch on the case of the registration digest and exited
cleanly. The digest comparison now uses the canonical uppercase form.

Grant c9eee095-0e30-4334-8191-27de2148385c was issued for the exact
prepared library and campaign. It preserved registration-only authority
for js.mt.rest_call, with dispatch, REST and external network activity
outside scope. The existing preparation route still rejects activation.
The run used a 2 GiB maximum heap, ergonomic initial heap and 2 GiB
Windows working-set ceiling, with 65 seconds to prepare, 23 seconds to
execute and five seconds for cleanup. It exited with code 1 in 38.794
seconds. Peak sampled heap use was 1,489,624,576 bytes, peak committed
heap was 2,139,095,040 bytes, kernel peak working set was 2,073,432,064
bytes and sampled private commit peaked at 2,503,254,016 bytes. This was
a partial run and does not establish the memory needed for completion.

The native library registered and entered onFirstInit. The first owned
deferred updateUI invocation failed in the native parser. onFirstInit
did not complete successfully and onInit did not run. The retained
parser stack did not contain the original exception message. A separate
Instant serialization failure prevented export of the partial native
snapshot. Full datastore, macro-table, map, resolver and presentation
postconditions are unverified. The supervisor recorded native disposal
as DISPOSED, verified the owned JVM had exited and removed its session.
The guard reported zero monitored network checks and protected writes.
These counters describe the guarded run and do not establish general
OS-level containment or transactional rollback.

The reviewed MTScript registrations use @Lib:. MapTool preserves that
spelling through getMacroLocation() and macroLinkText(), while the
attempted grant expected @lib:. A focused inert regression reproduced
rejection before local dispatch with the lowercase grant and verified
successful local execution and overlay capture with the exact uppercase
grant. The qualification planner now pins @Lib: in both phases and
keeps exact matching. The snapshot exporter now writes Instant values
as ISO-8601 strings. The corrected qualification harness compiled.
All eight focused inert cases passed across overlay delivery, ordered
datastore and registration-only enforcement. The single PF2e dispatch
was consumed. No replay or connected qualification was performed.

Retained diagnostic evidence is under
`artifacts/stage-f15.4c/verified-qualification`. The initial preflight,
corrected compilation and inert regressions have separate directories
under `artifacts/stage-f15.4c`.

## Stage F15.4d Corrected PF2e offline initialization

The corrected grant was exercised once against the same reviewed PF2e
0.16.1 archive and campaign properties, using the verified standalone
MapTool 1.18.9 JAR and the existing production class tree
6AA7E2ED167EDA08D1671E2D91CD882B741FBF1BFD6C98DEEBC83A15031E12C1.
Both phases pinned the native target loadOverlays@Lib:ca.pz2e. Before
dispatch, a separate guarded JVM verified ISO-8601 timestamp and
representative partial datastore export, independent reporting of
native and exporter errors, and evidence retention after cleanup.
It did not start a campaign or dispatch initialization. The eight
focused F15.4c inert regression results were reused.

Grant 4b4d8341-f25b-4c32-82f4-89789d33bc2e covered the exact prepared
library in campaign 845B8C0BFDC148139F3B244315A49C41. On a fresh
Grasslands campaign with the reviewed PF2e property and sight
definitions, native onFirstInit and onInit completed in order.
The writer and reader counters matched the exact contract: 55 static
reads totaling 114,334,336 bytes and 48 ordered writes totaling
107,865,237 bytes. This included all 19 packaged JSON resources.
All 25 final property names, types and digests matched direct native
readback, including enabled sources, glossary and themes. The native
internal:needsInit marker was false.

The linked trace recorded 172 resource evaluations, 134 JavaScript
registrations and 57 MTScript registrations in each phase, together
with the reviewed resolver evaluation and invocation sequence. The
probe verified the exact registration-only REST entry and preservation
of an unrelated sentinel. It exercised the required resolver calls
without individually invoking or looking up every registered function.
REST invocation remained outside the grant.

Grasslands became Player Characters with zone
3A56DC52553F4877973647305F4288C1 preserved. The expected campaign button
and all 50 GM buttons matched the reviewed table checks. Remaining
campaign state matched the baseline after normalizing the authorized
changes, with no tokens, initiative entries or desktop windows. In
both phases the parent returned before deferred execution. Each
loadOverlays link completed locally before its remote-unavailable
disposition. Native capture exported the Welcome HTML5 frame and one
Party Characters overlay per phase. All three files matched the
captured HTML byte for byte. The empty overlay body matches the
blank campaign. No browser or graphical rendering was needed.

The one-run limits were 4 GiB of Java heap and 4 GiB of Windows working
set with no explicit initial heap. Peak sampled heap was 2,253,389,824
bytes used and 2,271,215,616 bytes committed. Peak sampled non-heap and
direct buffer use were 104,382,784 and 13,868,464 bytes. Peak Windows
working set was 2,484,654,080 bytes and peak sampled private commit was
2,598,785,024 bytes. The JVM exited with code 0 in 41.355 seconds.
The guard reported zero monitored network checks and protected writes
within its observation scope. Native disposal, owned JVM exit and
disposable session removal were verified. No permanent memory
defaults changed.

Evidence is under `artifacts/stage-f15.4d`. F15.4c remains separately
recorded as partial. Its 55-read and 48-write figures describe its
planned two-phase grant. F15.4d records the executed totals.
The offline qualification is ready to inform connected qualification.
The generic connected production smoke and historical PF2e rehearsal
are distinct baselines. The connected increment needs an owned server
and a reviewed production-client scenario for exact library asset
transfer, registration, callback authority, remote delivery and cleanup.
No connection was made in this increment.

## Stage F15.5 Connected library synchronization preflight

The accepted offline PF2e work was checkpointed as
5675a8abc3b9ca189444e0bebea010bc7b8c2143. The production classes from
F15.4d and official MapTool 1.18.9 JAR passed digest verification.
The original C# host remains separate and owns credentials and the
Java child. Its existing JSON-lines bridge already exposes add-on
advertisement, archive retrieval and script inspection. The Java
NativeAdapter, MapToolClient and ClientHandshake own native TCP and
authentication. NativeEvents installs SetCampaignMsg through
Campaign.fromDto and NativeGameData imports ConnectionSuccessfulMsg
game data through the remote-update datastore. NativeAddOns keeps the
server-advertised namespace, version and asset key. NativeLibraryAssets
requests that key, verifies assembled bytes and prepares a library
with the native importer before any registration. These are separate
readiness conditions.

Stage 5D.2b.4 remains the real TCP baseline for pinned-JAR native GM
admission, campaign synchronization, heartbeat-only passive operation,
graceful disconnect, authoritative snapshot preservation and independent
TCP and process cleanup. The host's production-lifecycle mode forbids
asset requests. The historical passive PF2e harness permits its exact
0.16.0 archive transfer through IsolatedPf2eClient, which has a different
launch contract from the production adapter. The ordinary rehearsal
includes an initialization capability; its authority does not apply here.
The original C# protocol's 64 MiB compressed and 128 MiB decompressed
limits govern that separate transport. The Java adapter consumes native
MapTool frames and imports the handshake payload itself. No approximately
55.5 MB production game-data handshake was measured in this increment.

Guarded socket-free checks passed for asynchronous native handshake,
incorrect password, player-role rejection, handshake interruption,
duplicate add-on advertisement, wrong asset key and datastore drift.
The generic connected archive parser accepted the exact reviewed
PF2e 0.16.1 file and rejected a mismatched version. This was local file
admission, with the resource fingerprints derived from the reviewed
archive, so asset transfer and connected resource readback remain open.
An earlier 25-second static preflight timed out during archive checking.
The completed static preflight used a 65-second bound. Initial transport
preflight exposed the JDK ZipFS writability check against a guarded
external JAR and then the guard's exact working-directory requirement.
The final tests used hash-verified disposable JAR copies inside their
guard roots. All diagnostic stages were removed and evidence is under
`artifacts/stage-f15.5`.

The qualification stopped at connected execution authority. Production
IPC can inspect and prepare an add-on; the available connected execution
grant is fixture-only and enters registration and initialization. Using
the stock LibraryManager reregistration path would also invoke callbacks.
Neither route qualifies a callback-free read-only macro. NativePresentation
is already at the native HTML delivery boundary, but the accepted bounded
captures are offline. Its connected controlled-callback observations do
not establish programmatic capture for this read-only scenario. No native
server was started and no read-only framework macro or HTML capture ran.

The next bounded connection should reuse the native protocol and C#
supervisor with a separate callback-free loopback fixture profile. Bind
the exact disposable endpoint, campaign identity, expected game-data and
campaign digests, one PF2e namespace/version/asset key and archive SHA-256,
one bounded transfer, permitted inspection operations and forced cleanup
deadline. Require native GM readiness, full campaign and datastore
installation, exact server-side snapshots, representative native resource
readback, plus missing-asset and stale-advertisement rejection before
introducing execution. A subsequent one-use read-only execution profile
needs a reviewed native way to bind the prepared library and its local
resolver without callbacks or server writes. Guard native effects before
execution, allow only the reviewed macro and resources, and attach bounded
local HTML capture to that scope. Connected initialization then needs
separate authority for callback ownership, shared datastore and campaign
effects, native link broadcast, recipient verification and disposal.

## Stage F15.5.1 Connected PF2e transfer and authoritative snapshot

The exact reviewed disposable campaign copy was hosted by the existing
isolated native MapTool 1.18.9 server on IPv4 loopback. The separate
transfer profile loads the packed campaign and saved datastore without
the desktop campaign loader or add-on registration. It binds the
deserialized initiative lists to their owning zones before the server
copies the campaign. The profile admits one named GM peer and permits
heartbeat frames and one canonical request for the reviewed add-on
asset. It retains distinct disposable GM and player credentials in the
C# supervisor and passes them through the owned server stdin and Java
child environment. The supervisor uses the original MCP
NativeAdapterProcess for JSON-lines IPC and runs the production
NativeAdapter main with the existing native loopback guard and
non-overriding verification support.

The production client's native challenge-response handshake and GM
admission completed. It installed the actual SetCampaignMsg with
campaign ID 334CA76EFFC4438180C4CD63A08E3DBA and returned four maps.
The authoritative wire campaign had 1,185,149 protobuf bytes, and the
received datastore matched the live server's 55,547,966-byte native
datastore, one namespace and 26 values. The verification compared zone
identities, initiative and all 116 tokens' identities, names, positions,
layers and properties. Campaign properties matched except for the raw
stat-sheet map distinction described below. The previous connected
baseline provides separate heartbeat evidence. The F15.5.1 report
does not retain an independent heartbeat frame count.

The raw campaign DTO hashes differ. The pinned native reconstruction
reproduced optional empty token note, GM note and GM name fields,
exposed-area metadata and path segment representations, and the dropped
stat-sheet map entries. A separate socket-free round-trip reproduced
those field paths and preserved zone IDs and initiative. Three raw
stat-sheet mappings referred to unconfigured token types and were
omitted by CampaignProperties.fromDto. Configured stat-sheet mappings
matched. The client matched the full campaign reconstructed from the
server DTO with the pinned converter. The archive request was withheld
until both that check and the authoritative datastore and inspection
checks passed. The captured raw difference report remains separate
from the reconstruction comparison.

One actual native GetAsset request transferred all 13,860,270 bytes.
The client verified ca.pz2e version 0.16.1, native key
5df93c52ce671e878631834e08521f2e and SHA-256
F6D391CADA8DF0EAC9FD99DA907C8902089F5E60E958614DB0FE2AFC3C65BE86.
The prepared native library returned matching bytes for all 19 direct
JSON imports, the Party Characters stylesheet and the stored
loadOverlays macro source. The macro was inspected without dispatch.
The library remained unregistered on both server and client.
The live session rejected a wrong asset key before transmission, and
the C# host blocked mutation submission. Native host policy tests
passed for the exact transfer identity and preserved existing policy
assertions. The explicit standalone-only resolver and the original
297-companion resolver both passed, and the default resolver still
rejects the standalone artifact without opt-in. The accepted wrong
version and transport negative evidence from F15.5 was reused. A
separate missing or incomplete asset transfer was not induced.

The C# supervisor acknowledged native shutdown, observed disconnect
with transportAlive false, verified server observer release, and
independently observed the TCP pair close while the listener was still
available. Server shutdown then closed the listener. Both owned Java
processes exited with code 0. The C# host completed, disposable
stages were removed, and the authoritative campaign and datastore
matched their pre-admission baselines with zero accepted writes.
The original campaign, framework archive and standalone JAR hashes
were reverified. Earlier diagnostics for initiative binding, report
sharing and the raw snapshot comparison remain under
`artifacts/stage-f15.5.1`. Positive evidence is under
`artifacts/stage-f15.5.1/native-projection-verified`.

This establishes a callback-free connected transfer and native
readback baseline. A separate reviewed one-use scope is still needed
to invoke a selected read-only macro from the prepared library,
bind its resolver and capture any local presentation without
initialization or server-authoritative effects.

## Increment 1 offline library macro

The optional `--credits` mode of
[the initialization supervisor](../src/MapTool.Headless.Java/Test-NativeOfflinePf2eInitialization.py)
extends the F15.4d disposable scenario. Use the same reviewed production
inputs and occurrence inventory, a fresh evidence directory and
`--memory-gib 4`. It allows ten additional seconds for discovery, one
read-only call and verification, including a five-second EDT task limit.
No server, credential, saved campaign, C# host or MCP tool is involved.

After both callbacks and their deferred work, the probe resolves public
files through AddOnLibrary.getMTScriptMacroInfo and checks the registered
functions in UserDefinedMacroFunctions. The inventory retains source,
description, trust, auto-execution flag, name, path and callable identity.
MTScriptMacroInfo provides no formal argument schema. Inspect macro.args
usage in the definition and button labels and commands in complete.json.

The reviewed archive and Credits source digest constrain the call to
`Credits@Lib:ca.pz2e` with empty arguments and no token. MapToolLineParser.runMacro
uses the registered library and its native trust. The existing linked
resolver binding supplies the JS bridge and restores its prior resolver.
The frame5 body calls build_credits.js, whose two read_data calls in
Helper/addon_data.js use getLibProperty for pz2e_themes and selectedTheme.
Only resolver variables and local presentation are expected to change.
This source review applies only to the pinned fixture. State comparisons
cannot establish safety for arbitrary scripts.

The first JVM failed before the body. MapToolMacroContext construction
called MapTool.useToolTipsForUnformatedRolls and then getServerPolicy
without a client. The existing AppPreferences fallback now also applies
on the EDT during INITIALIZED when the client is absent. The probe checks
its boundary off the EDT and after disposal. Upstream could make the
tooltip preference independent of the client singleton. No permission
or server policy is synthesized.

The second JVM captured the frame but the verifier used URI.toURL without
a global lib handler. Reading the exact referenced public CSS through
the initialized library's getStaticData avoids installing a handler.
NativePresentation now retains parsed options and callback metadata in
scoped HTML observations. No renderer or interaction is needed.

The third fresh run on local main 537d4a3 with working changes used
MapTool 1.18.9 and production class tree
`85A2EFE823497FC63B24486B87BE859E07CA08C46A3CE3A9E9C486FDA3C552AA`.
Local evidence is in `artifacts/increment-1/credits-3`. All 57 public
definitions resolved. Both parser output and macro.return were empty.
The single non-input Credits HTML5 frame measured 300 by 600 with
temporary and scroll reset false. The 783 UTF-8 bytes in credits.html
matched credits.json exactly (HTML SHA-256
`62BB567958752C4102ADFD9A0741988E2818C150876F917D0C0FEAEB2761602B`).
The 5,575-byte Argrinyxia stylesheet matched its reviewed digest.
The campaign DTO was unchanged. Complete and after snapshots differed
only in phase, including identical 25 property digests, 51 buttons and
deferred trace. The initialization marker stayed false. Disposal completed,
the guard counted zero network checks and protected writes, the JVM
exited successfully and the disposable directory was removed.

The next useful consumer capability is read-only enumeration and
inspection of registered definitions with on-demand retrieval of prepared
HTML and linked asset metadata. Credits supplied no interactive controls
to justify form submission or callback execution.

## Native lifecycle boundary after offline discovery

In pinned MapTool 1.18.9 the desktop handshake imports game data and
resolves advertised asset keys via AssetManager. AddOnLibraryImporter
constructs the native archive model, and LibraryManager.reregisterAddOnLibrary
hands it to AddOnLibraryManager. The native manager inserts the namespace
and starts AddOnLibrary.initialize before posting the library-added event.
LibraryTokenManager supplies a separate fallback for Lib: token lookups.
AddOnLibraryData resolves static assets and initializes the namespace.
DataValueFactory preserves native JSON object, array and scalar types.

Initialization creates a native add-on JavaScript context and dispatches
first-init when the datastore flag requires it, followed by init. The
reviewed archive uses MTScript handlers to load linked resources, register
JavaScript functions and define MTScript aliases. The existing controlled
offline path binds the linked resolver and waits for both native callbacks
and admitted deferred work. Stock callMTSFunction returns a completed
future after queuing an off-EDT invocation, which makes the library-added
event and initialization flag insufficient as completion signals.
The offline overlay supplies model context for map and macro table access
and captures prepared frame and overlay HTML before graphical rendering.

The passive connected handshake records advertisements and supports
verified archive retrieval. It leaves local registration and callback
dispatch deferred. The F15 checkpoint's
`docs/PF2E-0.16.1-CONNECTED-INITIALIZATION-EFFECTS.md` traces the
remaining boundary. Connected datastore writes can change the sender
before relay, map rename uses separate server ordering, macro table edits
are local until explicitly published, and all-recipient links can invoke
other clients. The connected lifecycle needs an explicit decision on the
initializer and authoritative effect targets. Restore neither automatic
join initialization nor replay on reconnect to expose local registries.
Upstream candidates include completing the lifecycle future after EDT
execution and separating model updates from renderer refresh.

The fresh offline discovery run under
`artifacts/increment-5/offline-discovery-verified` reused the reviewed
callbacks and production artifact. It checked all 19 direct-import JSON
resources, 48 ordered writes and 25 final datastore properties, and
observed 57 public MTScript macros, 57 user-defined aliases and 134
framework JavaScript registrations plus the control sentinel. It captured
one Welcome frame and two Party Characters overlays. The process exited
successfully with zero guarded network checks or protected writes, and
the temporary session was removed. This run did not exercise connected
initialization.

### Connected initialization ownership and first datastore effect

In the pinned desktop client, non-host remote handshake and
`ClientMessageHandler.handle(AddAddOnLibraryMsg)` each retrieve the asset,
import it and call `LibraryManager.reregisterAddOnLibrary` on the receiving
client. These registration branches do not elect a GM initializer. The
client imports the host's datastore before processing the handshake's
advertisements. The per-namespace Boolean `internal:needsInit` determines
whether native initialization runs First before Later. Re-registering a
library can run Later again. The flag is shared application state, with no
atomic election or claim in the pinned lifecycle. Native role and command
rules still apply to individual effects.

Three boundaries must be kept distinct for the reviewed archive.

| Starting state | First relevant effect |
| --- | --- |
| Absent `addon:/ca.pz2e` namespace | Native setup invokes `createNamespace` and sends `UpdateDataNamespaceMsg`. It then seeds `internal:needsInit` as Boolean true through `UpdateDataMsg`. The controlled offline path awaits namespace creation before seeding the flag. These are setup effects before the script. |
| First callback, after native setup | `onFirstInit.mts` calls `setLibProperty` for `addon:/ca.pz2e/gameSystem`, native string `pf2e`, after reading the packaged system resource. |
| Already initialized namespace, Boolean false | `onInit.mts` first sets `addon:/ca.pz2e/image_dict`, a native JSON object. This is the historical ordinary-initialization baseline. |

The script setter resolves the native library, converts the MTScript value
through `MTScriptDataConversion`, then calls `LibraryData.setData`. The
connected `DataStoreUpdateClientsProxy` applies the local mutation before
the native notification. The stock 1.18.9 server relays datastore frames
to other clients. It neither applies them to a separate authoritative
store in that handler nor acknowledges the write. The preserved F15.5.5
probe demonstrated a separate local host client receiving a synthetic typed
property through its DirectConnection. It verified the host JVM's native
datastore and the value exported to a fresh remote client. That evidence
covers the synthetic property relay, while the later instrumented isolated
rehearsal documents the ordinary callback path on its own baseline. Neither
qualifies the production client's fresh PF2e 0.16.1 setup frames.

The normal production adapter stays passive. The controlled connected
entry points in `NativeExecution` are bound to isolated fixture client
types, and ordinary initialization requires a present Boolean false flag.
The offline activation owns a separate datastore and deferred queue.
Reusing either entry point unchanged cannot qualify a first effect
through the production connected client. A production-compatible probe
needs a bounded stop at a native completion boundary, alongside the
existing host receiver and independent readback. The test must distinguish
namespace and flag setup from the first framework write and prevent later
writes and peer callbacks from slipping past the stop. No connected
initialization was attempted for this trace.

### Connected registration divergence

Stage One introduced the deferral in commit `70660a5`. Its
`ClientHandshake.handle(ConnectionSuccessfulMsg)` branch returns after
setting native handshake success. Later commits added passive game-data
import and advertisement recording before that return. The branch
bypasses the desktop toolbar and asset-panel updates and the desktop
loop that submits advertised keys to `AssetManager.getAssetAsynchronously`.
The later production `ADD_ADD_ON_LIBRARY_MSG` handler also records
metadata only, whereas the desktop handler retrieves and re-registers
each add-on. The selected production class tree contains both branches.

The desktop archive callback is asynchronous relative to handshake
completion. On a cache hit it runs on the asset loader worker. For a
received asset, `AssetManager.putAsset` calls listeners inline on the
calling thread. Neither path guarantees the EDT. The server sends
`SetCampaignMsg` separately after installing the remote connection.
Desktop campaign replacement and its glass-pane update are queued on
the EDT. The desktop add-on loop does not wait for that task. Headless
already applies campaign messages on the EDT and exposes a separate
synchronization state. Use that state to bind any activation to the
current campaign generation before starting the callbacks.

Connected `get_add_on_archive` already sends the native asset request.
`NativeLibraryAssets.verify` checks and imports the assembled archive
on a worker into a private asset map, then publishes the prepared
`AddOnLibrary` on the EDT. The `ready` transfer state ends at
preparation. It makes no call to `LibraryManager`. Keep this transfer and
the prepared asset scope. The smallest proposed resume point is an
explicit continuation from that verified prepared object to the
existing `LibraryManager.registerControlledAddOnLibrary` on the EDT.
Plain `registerLibrary` is not an insert-only alternative. It inserts
into the same registry and immediately starts initialization.

The controlled API already shares native namespace insertion, datastore
setup, JavaScript context creation, callback dispatch and the added
event. It checks registration before inserting the object. Its current
callers supply either offline activation authority or connected fixture
authority. A production continuation must bind its existing lifecycle
context to the connected client, verified archive and synchronized
campaign. It must retain the connected datastore proxy and explicit
native map context. Reusing the offline activation object unchanged
would route writes into its isolated datastore.

The first connected check should use an empty namespace on one
disposable client. Gate the existing phase callback at `needs
initialization`, after the awaited namespace and flag operations and
before JavaScript context creation or framework dispatch. Record native
namespace insertion separately from completed initialization. Verify
the namespace and Boolean true flag at the sender and in the host JVM
through its native receiving client. Treat this as a deliberately
stopped run, with its own disposal checks. Then qualify the first
framework property on a fresh baseline. A peer relay receipt or
successful local future cannot substitute for host native readback.

### Namespace-only continuation

Increment 6B adds `NativeLibraryAssets.setupNamespace` as a package-private
qualification entry point for the isolated connected-client mode. It
does not add an IPC operation. It reuses the prepared native object,
binds the requested campaign ID to the client, campaign object and
generation recorded at transfer, and checks the archive SHA-256 against
the digest computed during preparation. It rechecks the native
connection, GM role, synchronization, game data and advertised identity
at the phase boundaries. Passive startup remains unchanged.

The continuation uses the existing controlled native registration and
connected datastore proxy. It requires an absent namespace. Its first
socket-free run reached the native sheet callback guard before namespace
setup. The namespace-only continuation now accepts sheet-free add-ons
through that phase without changing the sheet registry. An add-on with
sheet declarations is rejected. After native namespace creation and the
awaited Boolean marker write, the continuation stops at the existing
`needs initialization` boundary, before context creation. It reads the
local marker through the native store. It records completed sender phases
and retains the first native failure. Cleanup deregisters the owned
library, leaving any datastore effects for authoritative reconciliation.

The existing loopback transfer profile requires the saved initialized
datastore and accepts only one reviewed asset request and heartbeats.
The preserved relay profile qualifies a property update on an existing
namespace. A connected acceptance run for 6B needs a fresh properties
fixture and a host profile admitting exactly the namespace creation and
marker frames from the synchronized connection. Use the existing native
receiver and independent host readback rather than changing server data
in the harness. Socket-free message capture establishes sender behavior
only.

### Connected namespace setup accepted on a disposable host

Increment 6C extends the isolated transfer profile for just the two
namespace setup messages. It extracts and verifies the reviewed archive
from the original packed campaign carrier. The host uses a fresh
VanillaFixture campaign and an unrelated datastore sentinel, so no saved
PF2E namespace or callback state is imported. The client uses the 6B
production artifact and the existing registration continuation.

The recorded campaign was
`A0000000000000000000000000000001`. The advertised `ca.pz2e` version
`0.16.1` archive had native asset key
`5df93c52ce671e878631834e08521f2e` and SHA-256
`F6D391CADA8DF0EAC9FD99DA907C8902089F5E60E958614DB0FE2AFC3C65BE86`.
The selected artifact was `production-c870f8ca3535486dad56c68f3bf8109d`
with class-tree SHA-256
`38ACFF9DD8E98FEF8B7C2101CD3674F66B9D4483142D71A07A07DFAB8373E97B`.

The host admitted the exact `UpdateDataNamespaceMsg` and `UpdateDataMsg`
frames, then the native host receiver independently recorded completed
imports. Both receipt records preceded the first application record.
The receiver verified the empty namespace after the first import and
the exact native Boolean `internal:needsInit = true` after the second.
After observer departure, a separate host datastore snapshot confirmed
the marker and preserved all unrelated values. Sender and host campaign
comparisons passed. The sender retained native registration until
cleanup and stopped at `needs initialization`, before a PF2E JavaScript
context, callback, link or presentation.

Evidence is in `artifacts/increment-6c/first`. The native disconnect,
observer release, TCP closure and both Java process exits were verified.
The C# supervisor returned success, the disposable stages were removed,
and the original carrier hash was rechecked. The 6B offline regression
that ran both callbacks was outside that increment's intended scope.
It was not repeated in 6C. The first framework datastore write still
requires a separate bounded callback run.

### First connected framework property accepted

Increment 6D used the same fresh one-map host fixture,
`A0000000000000000000000000000001`, and the exact 0.16.1 archive
from 6C. In the explicit first-write mode the controlled native
lifecycle continues past namespace setup, creates the native add-on
context and starts the actual `onFirstInit` MTScript callback. The
native resolver binding is restored after the linked JavaScript calls.
The sender recorded 172 linked evaluations.

The existing datastore setter invokes the connected native proxy for
the exact first property. After that future completes, the scoped
qualification unwinds the MTScript interpreter before the next
instruction. The ordinary production path and the namespace-only path
retain their previous behavior. A failure preserves the native cause
and completed sender phases. Host cleanup checks an independently
observed prefix where receipt and application can both be established.

The host received and applied exactly three native messages in order:
namespace creation, the Boolean setup marker, and the STRING
`addon:/ca.pz2e/gameSystem = "pf2e"`. After observer departure a separate
native host snapshot retained both `gameSystem` and the Boolean true
marker. Unrelated datastore values and the campaign matched their
baselines. Later writes, the flag reset, `onInit`, peer dispatch and
presentation were outside the executed prefix.

The production artifact was `production-591622f908434ae79115c9238c3664d9`
with class-tree SHA-256
`4C3CCAE70194B04EC3EB0B8838B9D47571034211690F623EE19352D95C19BDE2`.
The focused socket-free prefix and connected acceptance passed. Both
Java processes and the C# supervisor exited, and the TCP endpoints and
disposable stages closed. Evidence is under
`artifacts/increment-6d/connected`. The accepted prefix does not
qualify subsequent onFirstInit effects.

### Connected image dictionary accepted

Increment 6E extended the explicit qualification on the fresh one-map
fixture `A0000000000000000000000000000001` with the same reviewed PF2E
0.16.1 archive. The native `onFirstInit.mts` callback evaluated 172 linked
JavaScript resources and restored the resolver. The connected proxy
completed the STRING `gameSystem` write, then the callback built
`image_dict` and passed a native JSON object to `setLibProperty`. After
that proxy future completed, the qualification unwound the interpreter
before the next instruction.

The native host received and applied exactly four datastore messages.
The fourth was an `UpdateDataMsg` for `addon:/ca.pz2e/image_dict` with
native type `JSON_OBJECT`. The serialized message was 4,002 bytes with
SHA-256 `2C2EA5D86F3DFE76778D1F51B1C6A164EC69A7E413CD11AA53F6EB1BEE7024D9`.
After disconnect, an independent native datastore snapshot matched the
sender JSON and the 83 image references from the reviewed archive. This
dictionary was a flat object of string values. The snapshot retained
`gameSystem` as STRING `pf2e` and `internal:needsInit` as BOOLEAN
`true`. The campaign and unrelated datastore values matched the
baseline. The callback stopped before later writes, the marker reset,
`onInit`, peer dispatch, gameplay macros and presentation.

The focused socket-free boundary check and the production connected run
passed with artifact `production-fff8425689f84413a1a08c0fc45f0b5a` and
class-tree SHA-256
`755A34B543D52F58DFE3B648D9EFB97F3E7A30863D17D83EDA98AAFB186364DC`.
Native disconnect, observer release, TCP closure, both JVM exits,
C# supervisor completion and disposable-stage removal passed. The
sender, host and supervisor records are under
`artifacts/increment-6e/connected`.

### Native GM button command input boundary

Increment 7A used two fresh offline campaigns with the reviewed PF2E
0.16.1 archive. The probe discovered and inspected the actual Compendium
GM button in each campaign by its native index and UUID. It invoked
`MacroButtonProperties.executeMacro()` once per campaign on the EDT.
In the baseline build, `executeCommand` failed at the command-panel
lookup because `MapTool.getFrame()` returned null.

For an auto-execute button with no label submission and no desktop frame,
the client overlay removes the unused input-field read and focus request.
`CommandPanel.commitCommand(String, MapToolMacroContext)` now delegates
to the shared native submission method. That method retains trimming,
forged-roll and markup checks, default slash-command selection and
dispatch to `MacroManager`. The submitted-command overload never wrote
command history. History, input clearing and the typing indicator belong
to the parameterless command-field action. Normal button clicks enter
on the EDT. The native manager handles subsequent parser execution and
errors.

On the adapted build the same operation advanced to
`MapTool.getFrame().getCurrentZoneRenderer()` and stopped there with a
null frame. It stopped before GM trust construction, command submission
or parser execution. The offline probe observed no native client and the
overlay adds no player or role. The next bounded check is native zone
access, followed by observation of the native player lookup if reached.

Both attempts preserved the initialized campaign, datastore, deferred
trace and presentations. Native context disposal, JVM exit and temporary
session removal passed. The network and protected-write guard counters
were zero. Evidence is under `artifacts/increment-7a`. The adapted
standalone-only artifact was `production-b7e0c59433694b6c856e0a9b2cb10cb0`
with class-tree SHA-256
`50EC086B1C9E2AE3A0C2FB5DCAEAEE1C0A59C1E2E81F53C3C225745ADA319392`.

### Native GM button current-zone boundary

Increment 7B reproduced the null-frame renderer lookup in the 7A
artifact with a fresh PF2E 0.16.1 campaign. In
`MacroButtonProperties.executeCommand()`, the renderer supplies only
the active native `Zone`. The following native token lookup uses the
zone and button token ID to determine token macro location. The desktop
selection path in `MacroButton.mouseReleased()` still obtains selected
tokens from the renderer before calling the selected-token overload.
Downstream, `MacroManager` separately uses the renderer and command
panel to resolve impersonation before parsing. That path was outside
this qualification.

Windowless immediate activation now obtains the zone from
`NativeContext.currentZone()`. The offline probe supplies the exact
fixture zone through the existing EDT-scoped native model binding and
checks restoration afterward. For a desktop button, the original
renderer-to-zone lookup and null handling are retained. The native
token lookup, trust assignment, and command submission are retained.

The adapted button advanced to `MapTool.getPlayer()` during GM trust
construction. The offline fixture had no native `MapToolClient`, so
`MapTool.getPlayer()` raised a null-pointer exception when dereferencing
that client. Command submission, `MacroManager` and
`MapToolLineParser.runMacro()` were not reached. Both runs preserved
campaign and datastore state, produced no additional presentation or
deferred event, disposed the native session, and exited the JVM before
temporary-stage removal. The isolation guard recorded zero network
checks and protected writes.

The standalone artifact was `production-11361bc7993640ee979bbfdfed38e083`
with class-tree SHA-256
`CDFEDCE45C6FB07113BC847A1C247FAB44F64C8AF3EAAEE4E24A16DF6A01A3CB`.
Evidence is under `artifacts/increment-7b`.

### Native personal session and Compendium capture

Increment 7C traced native offline startup to `MapTool.initialize()` and
`startPersonalServer(Campaign)`. The latter constructs MapTool's default
local player and personal player database, and `startServer` constructs
and starts the native server and client, then adopts both sides of a
`DirectConnection`. With no server configuration, the personal server
uses `NilServer` and opens no listening port. On desktop, a separate UI
setup resets impersonation, attaches activity and panel listeners, and
schedules campaign installation. Remote GM and Player clients instead
use the native connection factory and determine the role from the
authenticated handshake. The existing Headless connected policy still
requires GM admission.

The passive Headless offline fixture built a native campaign without
starting a client. The opt-in button probe now calls the native personal
startup on the EDT with the existing initialized campaign. Its headless
branch bypasses the desktop setup and campaign-load dispatch, which is
already controlled by the fixture. The native client reached
`Connected`, with the same native player object in the client and
personal database, both declared and effective role GM, and port `-1`.
The native button passed its existing GM trust check and reached command
submission. The native personal transport and client then shut down
through their existing close and stop methods.

The first run with the personal session exposed `MacroManager`'s
renderer lookup. For the windowless personal session it now resolves
context through the current native zone and MapTool's default
`TokenIdentity`. A subsequent attempt reached the MTScript parser
and `Compendium_Home`, then exposed a missing registered JavaScript
resolver. The personal session now uses the existing native resolver
binding around the JavaScript callback and restores the previous binding
at return.

The final run discovered GM button index 2, UUID
`779cc9bb-6c4e-42d4-9826-441a0fc5db79`, and invoked
`MacroButtonProperties.executeMacro()` once. Native evaluation prepared
the HTML5 Compendium frame at 300 × 600. F capture recorded the frame
options, macro context, and 2,065 UTF-8 bytes, including the native
Argrinyxia CSS and Compendium icon references. The exported HTML matched
the capture byte for byte. The later `SayMacro` chat formatting failed
at `AbstractMacro.processText` while requesting a desktop command
panel. Native frame preparation passed and full command completion
remains open at that separate chat dependency.

Campaign and datastore state, initialization presentation records, and
the deferred trace matched the baseline. No deferred interaction or
captured controls were exercised. Native personal-session shutdown,
library and JavaScript disposal, JVM exit and temporary-stage removal
passed. The guard recorded zero network checks and protected writes.
The final standalone artifact was
`production-3f2f355259c146ffb679c8c1b1cae14b` with class-tree SHA-256
`9CC0F62E8BF208FB289A8F872D408CFEFD3E0EC1F35A7038F48ABB48FD9AE34D`.
Evidence is under `artifacts/increment-7c`, with the final result and
HTML in `resolver`.

### Windowless application startup and native chat

Increment 8 moved shared windowless setup ahead of campaign creation.
Desktop MapTool initializes its parser as global state and registers
the `cp`, `asset` and `lib` schemes during application startup.
`MapTool.initialize()` installs application resources, initializes
libraries and asset transfer, and builds the frame, whose command panel
prepares chat rules and the smiley menu. The EDT then starts the
personal session. A native player, database and direct connection
belong to that session. A remote client instead receives its role
through native authentication. Native zones belong to a campaign,
the macro manager initializes on demand, and add-on JavaScript
contexts are created during library activation. The desktop event
queue, window and chat autosave attach separately.

Headless now initializes application services once after offline
preferences and logging, or before attaching the connected client.
It shares native URL registration and the `ChatProcessor` setup with
desktop, loads built-in resources through the native passive library
manager, and uses the default native identity for windowless chat.
The smiley menu and desktop chat avatar selection stay with the GUI.
`AbstractMacro` accesses the application processor, and native
`MessageUtil` continues formatting speech. Native message routing,
GM filtering, diagnostics and F capture retain their existing paths.

The first guarded boot stopped before any campaign or PF2E dispatch
when ZIP filesystem discovery requested write permission on the
protected standalone JAR. Passive discovery now lists entries through
a read-only JAR connection and still uses the native importer and
registration. The same guard passed afterward with zero network
checks and zero protected writes. The application-only check observed
three built-in libraries, native smiley translation and the same
processor across repeated initialization, with no window, campaign,
client, server or PF2E state.

Campaign operations remain separate. `CampaignFactory` creates native
campaigns and `PersistenceUtil` loads and saves them. Desktop Save As
selects a destination before the same save path. The desktop campaign
repository export is a separate GM action that collects native assets
and writes an archive. Add-resource entry uses the desktop resource
dialog, while add-on archives use `AddOnLibraryImporter` and
`LibraryManager` for import, registration and initialization.
Personal start, hosted start, connection and disconnect use the
existing MapTool lifecycle. Connection information comes from the
native client, player data from its database, and recent campaigns
from `AppStatePersisted`. Desktop chat-log saving consumes command
panel message history. This increment qualifies the application
foundation and exposes no new commands for these operations.

After the startup check, the disposable fixture created its campaign,
initialized the reviewed PF2E 0.16.1 archive, and started the native
personal session. The discovered GM Compendium button at index 2,
UUID `ef189ddb-815a-4c1e-9f66-9a8d01b8baad`, ran through its stored
command, native dispatch, MTScript and registered JavaScript. F capture
recorded the 300 × 600 HTML5 frame. Native `SayMacro` then completed
and emitted one `SAY` message without a command error. The 2,065-byte
export matched both the capture and the 7C frame. Existing campaign
and datastore state, deferred trace, resolver and initialization
presentations were preserved. The personal connection, client, server,
library, JVM and disposable stage all cleaned up.

The standalone artifact was `production-9cd45b188f7940e58cdc340e3765773c`.
The existing socket-free production smoke passed with companion-backed
`production-f4f0a4d6ca814522951c28bc2e8b7a87`. Both had class-tree
SHA-256 `F4B6C4BD13BD60386E05EB8C7E768B3A8C51FF95054B2D6A5ECB5E84603B4347`.
Evidence is under `artifacts/increment-8`.
