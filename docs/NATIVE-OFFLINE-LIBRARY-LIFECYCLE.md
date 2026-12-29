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
