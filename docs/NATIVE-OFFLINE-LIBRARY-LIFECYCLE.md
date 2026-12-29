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
calls Welcome. Welcome renders HTML and invokes the party overlay.
Both callbacks schedule updateUI, which routes loadOverlays through
execLink to all clients. Neither scheduling nor rendering proves the
required native model work completed.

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
process streams or class trace on the timeout path, so the native property,
resource and guard postconditions remain unverified. No PF2e callback was
admitted. A diagnostic retry needs owner approval. Eleven independent inert preparation, authorization, calculation and
activation cases passed with zero guarded network checks and protected
writes.
