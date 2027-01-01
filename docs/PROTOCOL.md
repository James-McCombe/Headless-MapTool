# Native JSON-lines process interface

The standalone launcher selects and verifies production output before launching `NativeAdapter`. The adapter accepts a UTF-8 JSON object per line on stdin and emits UTF-8 JSON lines on stdout. Diagnostics use stderr. Responses and asynchronous events can interleave. This interface is process-local and does not publish MCP tools or a network listener.

## Configuration and connection

Supply host, port and a distinct username through `MAPTOOL_HOST`, `MAPTOOL_PORT` and `MAPTOOL_USERNAME`. The GM credential comes from `MAPTOOL_GM_PASSWORD` in the child environment. Standalone production launches with headless native runtime and observer mode enabled and no mutation scope. The lower-level adapter configuration also accepts host, port, username, timeout, observation and mutation-control options. The normal launcher does not forward arbitrary arguments.

The client uses native MapTool authentication and protocol negotiation. Initialization waits for the native campaign and verifies connected GM state before normal requests are processed. Connection establishment in the IPC event stream is reported after model readiness checks. It is not an OS socket trace.

### Explicit application mode

For the Gradle-built development runtime, start with `--mode application`.
The process optionally accepts the passive library launch options below. Use the isolated headless JVM settings and a fresh, owned
`MAPTOOL_DATADIR` as in offline mode. The process rejects remote connection
settings and offline macro approvals. When the native services are ready,
`ready` carries `mode: application`, `state: ApplicationReady`,
`connected: false`, `executionReady: false`, `windows: 0` and
`mapToolVersion`. It creates no campaign or session.

`get_status` returns the same data. `ApplicationReady` is the
application lifecycle state. The ordinary adapter keeps `executionReady`
false because the field describes internal controlled execution
authorization. Application commands use their own availability and
authorization checks. `shutdown` acknowledges with
`result.accepted: true` before application cleanup. EOF also shuts down
the process. Verify its exit separately from the acknowledgment.
The application can create and install the native basic campaign with
`create_campaign` and empty parameters. To replace the active campaign,
send `{"expectedCampaignId":"<active id>"}`. A missing or stale ID on
replacement returns `state_unavailable`. A preparation failure returns
`campaign_preparation_failed` and leaves the current campaign installed.
The adapter emits `campaign_initialized` for the first installation or
`campaign_changed` for replacement, before returning the campaign summary.

Once installed, `get_campaign_info`, `list_maps`, `list_tokens` with a
map ID and `get_current_map` provide read access. `get_current_map`
returns the current `mapId` and the sorted IDs of selected tokens in
`tokenIds`. Use `list_tokens` for map inventory. Application status
continues to describe the shared runtime. Requests outside the application
operations documented here return `unsupported_operation`. The installed campaign is transient. Explicit shutdown and EOF both start
cleanup of the installed campaign. The readiness event and
shutdown acknowledgment remain distinct from process exit. Use
[the Gradle adapter entry point](GRADLE.md#run-the-application).

The optional independent C# runtime owner keeps this Java control stream
private. Its controller pipe has separate connection lifetimes and
blocks controller shutdown requests. A controller disconnect therefore
does not generate Java stdin EOF. Java still treats closure of its
private owner pipe as shutdown.

### Automatic blank campaign startup

For a fresh owned application, launch with
`--mode application --startup blank-campaign`. Place the startup option
immediately after the application mode and before optional library
authorization pairs. The adapter uses the same native Grasslands factory,
bundled texture validation and EDT installation as `create_campaign`.

The opt-in profile emits `application_startup` events after native
services initialize. Their data includes `startupProfile: blank-campaign`
and `campaignState`. `Pending`, `Creating` and `Stopping` carry
`state: ApplicationStarting`. `Failed` and `Cancelled` carry
`state: ApplicationFailed`. On success the existing `campaign_initialized`
event precedes `ready` with
`campaignState: Installed`, `mapLoadState: Loaded` and
`personalSessionState: Established`. A `player_connected` event reports
the native local GM when its roster entry is applied. The final startup
notifications follow native local admission, roster application, zone
activation, local image decoding and both player-zone updates.
The `ready` event and subsequent `get_status` retain `state: ApplicationReady`,
`connected: false` (remote connection) and `executionReady: false`
(internal controlled execution authorization). The personal session uses
a native in-process connection with
no listening socket or remote login. The zone and token phases remain
internal to Java.

An explicit, successful `create_campaign` replacement retires the startup
personal session and installs the replacement through the existing detached
application path. Status then reports `personalSessionState: Ended` and
omits the startup `mapLoadState`. Stale IDs and failed preparations preserve
the existing campaign and its session.

While creation is pending, `get_status` reports `Creating` and campaign
operations return `state_unavailable`. If preparation or installation
fails, the profile emits `campaignState: Failed` with
`failureCode: campaign_preparation_failed` or
`campaign_installation_failed`, then reports a runtime error and exits
nonzero. An unavailable or undecodable map asset, stale activation or
unexpected map callback target fails with `map_load_failed`. This profile
has no remote asset transfer. The personal-session failure codes are
`personal_session_start_failed` for construction, startup or admission,
`personal_roster_failed` for roster settlement, and
`personal_player_zone_failed` for player-zone settlement. The blank campaign's
legacy callback phases have zero handlers. An interrupted startup control
wait reports `startup_interrupted`. These failures exit without publishing
the successful startup notifications.

Shutdown or stdin EOF admitted before startup completion emits
`campaignState: Stopping`. Explicit shutdown acknowledges acceptance
immediately. The adapter waits for native work and any posted EDT turn
to settle, suppresses successful startup notification and readiness, and emits
`campaignState: Cancelled` before normal cleanup. A stop fences any
installation that has yet to start. If an installation is already
running, cleanup releases it only after the EDT returns. The supervisor
still owns any hard process deadline. Read process exit separately from
the shutdown acknowledgement.

With `--mode application` alone the services-only protocol above applies.
[RuntimeOwner](../../Maptool%20MCP/src/MapTool.RuntimeOwner/README.md)
accepts controllers during startup and answers status from the latest
startup phase. It admits campaign commands after Java's existing `ready`
event, which establishes the appropriate readiness boundary for the
selected profile.

The application IPC operation `execute_native_line` accepts two string
parameters, `mode` and `text`, and requires a live local session. In
`expression` mode Java wraps the input in a native `[r: ...]`. In `line`
mode Java passes the text to MapTool's `parseLine` as supplied. The
application EDT runs the same native typed-chat parser used by desktop
chat. The reply's `value` is the processed string, including an empty
string for hidden-only output or an uncaught abort or return. Parser
failures return `native_function_failed` with the native message.
Explicit native messages and state effects still use their native paths.
The concurrent runtime owner requires an operate session for this IPC.
Within a native console line, the shared token update sender uses the
live authenticated MapTool client and resolves the unique owning map
of the exact token. The native sender applies the update locally and
sends the existing map- and token-addressed delta. Functions retain
their native argument, trust and permission checks. Updates that
require unavailable sight support or light-cache invalidation fail
before the model changes. A successful response reports local
execution. The protocol supplies no separate server acknowledgment.
[Shared update validation](STARTUP-RECONCILIATION.md#shared-native-token-update-transmission)

MTScript `getTokenWidth()` and `getTokenHeight()` return the width and
height, respectively, of the native token image bounds in zone pixels.
The functions use exact token membership to find the owning map in
Headless. For a token on an inactive map, supply the token and map
arguments, for example `getTokenWidth(tokenId, mapName)`.

`setTokenWidth()` and `setTokenHeight()` share MapTool's native XY
scaling. Each uses the owning map's current bounds for the dimension
the caller did not specify. The update disables snap-to-scale and
retains snap-to-grid. [Dimension write validation](STARTUP-RECONCILIATION.md#native-token-width-and-height-updates)

`getSize()`, `setSize()`, and `resetSize()` use the exact token's
owning grid. Named sizes use the native footprint catalog. `free` and
`native` disable snap-to-scale. Reset applies the owning grid's
default footprint. Writes use the shared native token sender.

`bringToFront()` and `sendToBack()` use the exact token's owning
map to determine the new draw order. `setTokenDrawOrder()` supplies
the native integer directly. All three apply the existing native
`setZOrder` update and re-sort the owning map.

`setBar()` and `setBarVisible()` use the native campaign bar catalog
and the shared token-state update. A numeric value is stored as the
bar's state. Showing the bar stores Boolean true. Hiding it removes
the entry. [Token bar validation](STARTUP-RECONCILIATION.md#native-token-bar-updates)

`setAllStates()` and `setState('ALL', …)` send one native bulk-state
update for the target token. They set or clear the campaign-defined
states while preserving bars and other entries outside that catalog.
[Bulk-state validation](STARTUP-RECONCILIATION.md#native-bulk-token-states)

`flipTokenX()`, `flipTokenY()`, and `flipTokenIso()` send one native
toggle for the corresponding flag on the target token. The result
reports the new flag value. [Flip validation](STARTUP-RECONCILIATION.md#native-token-flip-updates)

`setPropertyType()` changes the token's property type while preserving
raw overrides. `resetProperty()` removes the named raw override.
Native evaluated reads can then use the configured default.
[Property update validation](STARTUP-RECONCILIATION.md#native-token-property-type-and-reset)

`setTokenShape()`, `setTokenLayoutProps()`, and
`setTokenSnapToGrid()` use native token layout updates. Empty layout
arguments retain the stored field. Setting snap-to-grid preserves
the token's coordinates.
[Layout validation](STARTUP-RECONCILIATION.md#native-token-layout-updates)

`getTokenX()` and `getTokenY()` use the owning map's native image
bounds for pixel coordinates and its grid conversion for cell coordinates.
`getSize()` returns the owning grid's native footprint name or the
existing empty result for a free-size token. `getTokenMap()` and
`getTokenMapIDs()` enumerate the native maps containing the identifier.
Occupied-cell details remain available through the existing native
footprint query, with its existing limits and availability statuses.

`getInitiativeList()` and `initiativeSize()` read the current map.
The list retains native entry filtering, ordering, current index, and
round. `getInitiativeHold()` uses the token's exact owning map and
reads the first matching entry, as in desktop MapTool. The existing
readers for the current initiative and per-token state remain available.

The nine native drawing getters registered by `DrawingGetterFunctions`
require a map name or GUID and a drawing GUID. For example,
`getDrawingInfo(mapName, drawingId)` reads the drawing on that map
regardless of the current selection. An empty or missing map argument
does not select the active map. Native drawing lookup and return types
are preserved, including the `Pen` returned by `getDrawingProperties()`.
The setters and miscellaneous drawing functions use the same explicit
map lookup. They retain native macro trust checks and Java drawing
messages. Pen edits are local until `refreshDrawing(map, drawingId)`
transmits them. `setDrawingOpacity()` sends the update itself.
`setDrawingName()` updates the local drawing. The pinned server applies
only the pen on drawing updates, so a rename is carried to the server
when the drawing is redrawn by a native Undo/Draw operation.

Native MTScript `setMapName`, `setMapDisplayName`, `setMapVisible`, and
`setMapVision` use the existing Java map model and server messages.
The name and display name setters address a map by name or GUID.
Visibility accepts an explicit map and otherwise uses the current zone.
Vision mode always addresses the current zone and accepts Off, Day, or
Night. These settings retain native trust checks. Map selector button
visibility remains a desktop operation.
[Map metadata validation](STARTUP-RECONCILIATION.md#shared-native-map-metadata)

Native MTScript `createMap(name[, config])` and `copyMap(source, name)`
register maps through Java's `MapTool.addZone`. The source accepts an
explicit native map name or GUID. Both normally add an inactive map.
A sole empty Grasslands map is removed and the new map is activated
after being sent to the server. Forced activation uses locally available
assets and the native load events; the owner keeps the original request
outstanding through load completion. Copying retains the native second
send. A send failure can leave a local registration, which is reported
with its map GUID. [Zone registration evidence](NATIVE-ZONE-REGISTRATION.md#implemented-windowless-registration)

`get_tokens_function` remains a parameterless query for the fixed native
`[r: getTokens()]` line. The attached console presents it as
`getTokens()`, including for observe sessions. Native `getTokens`
range and area conditions use the owning map's native token geometry.
An explicit source token belongs to the filter map. When the source is
omitted, the console uses the token in the MTScript execution context
and reports the native missing-impersonation error if there is none.
Range limits are inclusive. Area offsets are relative to the source
anchor and use occupied cells on pathing grids and pixel bounds on
gridless maps. The area `metric` field has no effect in the pinned parser.
Renderer visibility and the separate impersonation filters retain
their existing Headless limits.

`getDistance()` measures two tokens on the same native map using the
pinned grid metric and footprint rules. For square, isometric, and hex
grids, `getDistanceToXY()` runs an unrestricted native A* leg from each
occupied cell of the source token. It uses the minimum native rounded
distance in the source map's units. A request for cell units divides by
the currently selected map's units per cell, as Desktop does. The
existing native center-distance branch applies on gridless maps and
with `NO_GRID`. The Headless search has a shared budget across all legs
and reports a native parser error if that budget is exceeded.
[Measurement details](NATIVE-PATHFINDING.md#unrestricted-coordinate-measurement-integration)

### Campaign library preparation in application mode

A trusted launcher can admit one reviewed local archive with
`--library-input <absolute .mtlib path>`, `--library-sha256 <64 hex digits>`,
`--library-namespace <namespace>` and `--library-version <version>`.
Supply all four together. Activation options and grants are rejected.
IPC cannot supply a path, URL or new archive authorization.

- `list_library_references` accepts empty parameters. With a campaign
  installed, it reports `campaignId`, the native `builtInNamespaces` and
  `tokenNamespaces`, and `authorizedArchives` for the installed campaign.
  The admitted reference is `authorized` until successful preparation.
  Discovery does not read the archive.
- `prepare_library` and `get_prepared_library` require exactly
  `campaignId`, `namespace`, `version` and `sha256`. Successful preparation
  reports the verified native `assetKey`, metadata and stored public
  MTScript names, with `registered` and `initialized` both false.
  `list_prepared_libraries` with empty parameters lists the current
  campaign's completed preparation.
- An unknown reference returns `library_not_authorized`. A lookup before
  preparation returns `library_not_prepared`. One preparation can be
  pending. A duplicate while work is pending returns
  `preparation_in_progress`, and a duplicate after success returns the
  same result. Responses to preparation may arrive after other replies.
- Replacement clears preparation for the prior campaign. A stale ID or
  a preparation invalidated before its reply returns `state_unavailable`.
  The same reviewed launch input can be explicitly prepared for the new
  campaign using its new ID. Retrieval and validation failures return
  `preparation_failed` with a Java `failureType`. Preparation itself has
  no registration or callback effects.

### Explicit native registration in application mode

`register_prepared_library`, `reregister_prepared_library` and
`dispose_library` require the prepared
record's exact `campaignId`, `namespace`, `version`, `sha256` and
`assetKey`. The reviewed launch input must already have been prepared.
The registration path admits callback-free archives and two reviewed
variants of `org.headless.linkedinit` version `1.0.0` with MTScript
`onFirstInit`, and reviewed variants of `org.headless.repeatedinit`
version `1.0.0` with MTScript `onFirstInit` and `onInit`. Reviewed
variants of `org.headless.jsinit` version `1.0.0` add a direct JavaScript
`onInit` linked to `public/init.js`. Reviewed `org.headless.jsfirstinit`
version `1.0.0` variants add JavaScript and MTScript `onFirstInit` and
`onInit` declarations. The reviewed `org.headless.jspartialinit`
1.0.0 fixture uses the same four-handler inventory to qualify partial
failure after the flag clears. The reviewed `org.headless.jspartialfirstinit`
1.0.0 fixture qualifies a failure before the flag clears. These paths
reject sheets and slash commands. The launch digest and explicit request
together authorize the operation. Preparation also verifies each entry of the callback fixture
against reviewed source hashes.

Registration completes asynchronously. A successful reply reports
`state: registered`, `registered: true` and
`nativeInitializationComplete: true` once MapTool owns the library
namespace and JavaScript context and the native completion future has
settled. `contextCreated` and `callbackEntered` report separate lifecycle
observations. For the linked fixture, `callback` includes the `onFirstInit`
identity, completion state, EDT and context observations, resolver
restoration, native linked asset key and verified datastore writes.
`initialized` stays false because
no framework initialization was performed. Use the existing
`list_macros` with scope `addon`, `inspect_macro`, `list_functions`
and `inspect_function` for read-only native discovery after registration.
A repeated `register_prepared_library` request for the active record
returns its current result. Use `reregister_prepared_library` to explicitly
repeat initialization for the reviewed repeated-initialization and direct
JavaScript fixtures. It requires that exact library to be registered and
otherwise returns
`reregistration_unavailable`. Re-registration preserves its datastore
and prepared assets, recreates the context and runs only `onInit` when
`internal:needsInit` is false. The `initialization` field reports ordered
callback entry and completion observations, the initialization flag each
callback saw, verified datastore writes, overall native datastore readback
and whether re-registration recreated the context. For the direct
JavaScript fixture, each callback also identifies its `language` and the
JavaScript event identifies its native handler `resource`. For
`org.headless.jsfirstinit` and both partial fixtures, `needsInitAfter`
records each callback's native flag at scope exit and
`initialization.needsInit` reports the flag after settlement or before
failure teardown. The partial fixtures also report `writeSubmitted` and
`writeCompleted` for each callback, with typed `writes` verified by
readback. Their `initialization.state` is
`initialized`, `partially_initialized` when the failed attempt applied
a write, or `failed`. The error carries the exact `library` identity and
reports `registrationState` separately. When disposal is confirmed,
`initialization.nativeRegistered` describes the native owner at
readback and `registrationState: disposed` describes the post-cleanup
state. The existing top-level `initialized` field describes framework
initialization.

While native completion is pending, status remains available. A competing
register, re-register, dispose or campaign replacement returns
`registration_in_progress`. Repeat a rejected replacement only after the
current registration settles. This keeps the native initialization
sequence within one campaign. Disposal releases the registry entry,
owned context, datastore and prepared assets. A later registration
requires a new preparation. Replacement applies the same disposal
before installing the new campaign. An explicit shutdown acknowledges
admission, then exits the command loop. EOF on the owned control
stream exits the loop without that acknowledgement. Both close IPC
admission on the EDT and drain in-flight registration before disposing
it. A callback with a still-owned context may complete during the
drain; late registration replies remain suppressed. Shutdown completion
is observed at process exit. A second shutdown already queued behind
the first is left unread. A load failure before callback entry is
recorded by native exception type in diagnostics if its reply is
suppressed.

If native registration is still pending after the existing 15-second wait,
the adapter emits `shutdown_incomplete` with
`reason: registration_deadline_expired` and records a diagnostic on stderr.
Admission stays closed and the process retains the campaign and registration
resources while it waits for settlement. If registration later settles,
the adapter finishes cleanup and exits with code 1, reporting
`runtime_error` with reason `TimeoutException`. A supervisor that needs
a hard stop can terminate the owned Java process and must record the
termination as abnormal with native cleanup incomplete or unconfirmed.

EOF here means the last writer to the owned process-control pipe closed.
A controller disconnect or crash can produce EOF if it closes that pipe.
A console detaching from a controller that retains the pipe does not signal
shutdown. A future independently owned service will need a separate
controller lifecycle.

An unavailable preparation returns `library_not_prepared`. An already
disposed library has no prepared record. A foreign or stale identity
returns `library_not_authorized` or `state_unavailable` respectively.
A native failure returns `registration_failed` and a Java
`failureType`. A failed linked callback returns the callback observations
and a bounded native diagnostic for the reviewed callback failure. For the
repeated and direct JavaScript fixtures this includes native readback
before teardown, so completed writes remain visible in the error. A
failed JavaScript first handler leaves `needsInit` true and prevents the
remaining first and ordinary handlers from entering. A failure in the
following MTScript first handler can report `partially_initialized`
with `needsInit` true and earlier confirmed data. Neither ordinary
handler enters. The
application disposes the failed registration and releases its preparation.
An unconfirmed cleanup returns
`registration_uncertain` and fences replacement and further registration.

### Explicit offline mode

Use `--mode offline` to select the offline adapter. The supervisor supplies
a fresh, owned `MAPTOOL_DATADIR` and the existing headless JVM settings.
Offline startup rejects connection options and the `MAPTOOL_HOST`,
`MAPTOOL_PORT`, `MAPTOOL_USERNAME` and `MAPTOOL_GM_PASSWORD` environment
variables before native connection setup. Invocations without
`--mode offline` require the existing connected configuration. Installed
`0.1.0-dev.1` predates offline mode. Installed `0.1.0-dev.2` accepts
`--mode offline` with no library options.

The native factory creates one unsaved `Default` campaign containing
Grasslands. The adapter publishes `campaign_initialized` on the EDT,
followed by `ready`. Offline `ready` and `get_status` return `mode: offline`,
`state: OfflineReady`, `connected: false`, `synchronizing: false`,
`executionReady: false`, and `windows: 0`. These status objects omit a
remote role. Offline sessions emit no `connection_established`,
`connection_lost` or `disconnected` events.

The offline campaign operations are `get_status`, `get_campaign_info`,
`list_maps`, `list_tokens` with an explicit `mapId`, and `shutdown`.
Missing or unknown map IDs return `invalid_request`. Requests outside the
offline allowlist return `unsupported_operation`. Shutdown acknowledges
with `result.accepted: true`. EOF also ends the session. Verify process
exit and let the supervisor clean up its owned session directory.

### Macro and function discovery

The same JSON-lines discovery operations are available to the connected
GM session and the explicit offline session. Results describe the local
native model and registry at request time. Discovery neither requests
server writes nor runs a macro or function.

| Operation | Parameters | Result |
|---|---|---|
| `list_macros` | `scope` of `campaign`, `gm`, `token`, `library`, `context` or `all` | Existing button inventory with label, group, UUID, index and owner context. `library` refers to Lib: token buttons. |
| `inspect_macro` | Button `category`, returned `index` and `id`, plus `mapId` and `tokenId` for token-backed buttons | Native button definition, command, owner and selection context, and lexical source hints. |
| `list_macros` | `scope: "addon"` and optional `namespace` | Public MTScript identities in locally registered add-ons. Each row includes namespace, version, native asset key, name, callable target and archive-relative resource path. |
| `inspect_macro` | `category: "addon"`, returned `namespace`, `version`, `assetKey` and `name` | Public MTScript definition from the native library, including source, description, trust and auto-execution metadata. |
| `list_functions` | `kind` of `native`, `user_defined` or `javascript` | Native MapTool expression function names, registered MTScript aliases with their macro targets, or registered JavaScript names with context when available. |
| `inspect_function` | Returned `kind` and `name` | One matching function record. A user-defined target can be used to locate its macro definition separately. |

The existing button `all` scope covers button tables. Use `addon` separately
to discover public MTScript. An advertised or prepared add-on may have no
local registrations. Private MTScript definitions are outside discovery.
Token buttons come from the owning token's native macro table. A
Lib: token can supply distinct callable macros, and shared buttons on
multiple tokens retain their individual owners. Selection is reported as
context. The connected GM gate applies regardless of selection. An offline
session has no connected selection.

Function registrations are observations, with no guarantee of
invocability or argument contract. The native function catalog comes from
MapTool's expression function list and excludes separate parser library
built-ins. JavaScript registrations supply a name and context. They do
not reliably identify the original source file or dependency list. A
script can register multiple functions, register closures or replace a
binding. The adapter does not evaluate the binding to discover source
or parameters. Consumers can inspect available definitions and decide
which capabilities warrant separate execution review.

### Offline library authorization and preparation

The Stage 5E.4c development adapter accepts four optional startup
arguments as a set alongside `--mode offline`.

| Startup option | Value |
| --- | --- |
| `--library-input` | One absolute local `.mtlib` path |
| `--library-sha256` | Expected archive SHA-256 as 64 hexadecimal characters |
| `--library-namespace` | Exact reviewed native namespace |
| `--library-version` | Exact reviewed native version |

The trusted caller chooses these arguments before launching the adapter.
The installed dev.3 launcher forwards them only with explicit library
configuration in offline mode. Missing, duplicate or
malformed options, URI inputs (including `file:`), and network share paths
are rejected before campaign initialization. Malformed authorization returns
the existing `runtime_error` event with `reason: IllegalArgumentException`.
Authorization records the reviewed input for one session. Preparation
later checks that the path identifies a regular file without links and
verifies the SHA-256 of the bounded staged copy. The ordinary preparation
profile accepts basic metadata and public MTScript files. The exact
reviewed Stage 5E.5e marker archive uses a separate digest-pinned profile
with its four initialization callbacks. It can be prepared without
granting activation.

| Offline operation | Parameters and successful result |
| --- | --- |
| `prepare_library` | Exactly `campaignId` from `campaign_initialized`, `sha256`, `namespace` and `version`. Returns the prepared record. The same identity reuses the session's prepared record. |
| `list_prepared_libraries` | Empty object. Returns an empty array or an array containing the prepared record. |
| `get_prepared_library` | Same identity fields as preparation. Returns the matching prepared record. |

The prepared record contains `state: prepared`, `prepared: true`,
`registered: false`, `initialized: false`, `campaignId`, `name`,
`namespace`, `version`, `sha256`, `assetKey` and `storedMacros`.
The display name is capped at 256 code points. The macro inventory
contains names only. Responses omit filesystem paths and source text.

Extra parameters, including paths and URLs, return `invalid_request`.
An absent authorization or mismatched identity returns
`library_not_authorized`. Inspection of the authorized identity before
preparation returns `library_not_prepared`. A concurrent preparation may
return `preparation_in_progress`. An archive or preparation failure returns
`preparation_failed` without a published record.

Preparation runs off the event dispatch thread. Publication and disposal
run on that thread. Shutdown or EOF cancels pending work and releases the
session's prepared assets. A preparation reply that has already completed
can precede the shutdown acknowledgment. Pending preparation has no reply
after that acknowledgment. The supervisor should still check process exit.

Prepared state stays private to the session and its native campaign.
See [validation](PRODUCTION-VALIDATION.md#offline-library-preparation-ipc).

### Reviewed framework preparation

The PF2e 0.16.1 preparation profile binds namespace `ca.pz2e`, SHA-256
`F6D391CADA8DF0EAC9FD99DA907C8902089F5E60E958614DB0FE2AFC3C65BE86` and
native asset key `5df93c52ce671e878631834e08521f2e`. It admits only the
exact staged bytes through the existing offline preparation operations.
It bounds compressed bytes at 14 MiB, expanded bytes at 58 MiB, entries
at 400, and any entry at 32 MiB. It verifies path boundaries, case
collisions, size, CRC, and the reviewed callback inventory.

The preparation profile grants no framework activation or script
execution. Local packaged resources use the owning native asset map.
The archive's URI metadata supplies no external network authority.
See [the blank campaign boundary](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#stage-5e7f-pf2e-blank-campaign-boundary).

### Offline library activation approval and lifecycle

The trusted supervisor must approve the exact prepared library before
exposing the activation capability to its consumer. At startup it
supplies `--library-activation-asset-key` and sets
`MAPTOOL_OFFLINE_ACTIVATION_APPROVAL` in the child's environment. The
approval value is a fresh 64-hex-character token selected by the
supervisor. Keep it out of command-line arguments and logs. Supply the
two settings together with the four preparation arguments. The approval
expires two minutes after the session's library controller starts.
The installed dev.3 launcher accepts a PowerShell `SecureString` via
`-ActivationApproval`. It sends the token only in the owned runtime
child's environment and supplies the expected asset key for the exact
reviewed archive below. Native preparation derives the actual asset key
from staged bytes and checks it against the prepared identity used for
activation. Callers do not supply a launcher asset-key override.
See [installed launcher usage](DISTRIBUTION.md#offline-library-authorization).

This increment admits one reviewed archive for activation.

| Field | Reviewed value |
| --- | --- |
| Namespace and version | `org.headless.activation`, `1.0.0` |
| Archive SHA-256 | `1408FACED784D39C56F14C331DF86577938283E2A0F5A5D1AB312447E6334F40` |
| Native asset key | `61c47033f8061a6507529515d5eeac7c` |

| Offline operation | Parameters |
| --- | --- |
| `activate_prepared_library` | `campaignId`, `sha256`, `namespace`, `version`, `assetKey` and the exact `approval` token |
| `get_library_status` | `campaignId`, `sha256`, `namespace`, `version` and `assetKey` |

Wrong identity returns `library_not_authorized`. A missing or incorrect
approval returns `activation_not_authorized` and expired approval returns
`activation_expired`. Reusing a consumed approval returns
`activation_consumed`. An approved request consumes the grant before
native registration is scheduled. A new attempt requires a new JVM and
a new approval. IPC takes no archive path or URL.

Status includes the prepared identity, native phase, and separate
`registered` and `initialized` flags. State can be `prepared`, `activating`,
`registered`, `initializing`, `initialized`, `failed`, `cancelling`,
`disposing`, `disposed`, or `uncertain`. Preparation inspection retains
its existing fields and reflects activation when one is present.
Read or correlate status and activation replies by request ID because
an inspection reply can arrive before activation completes.

The activation response is sent after native completion or the 15-second
activation deadline. Its result carries `activationOutcome` and a
sanitized `failureType` when applicable. Envelope `success: true` means
the request was admitted and the lifecycle outcome is being reported.
Use `initialized: true` to establish successful initialization.
Registry presence and the native added event alone are insufficient.
The successful marker fixture executes JavaScript and MTScript for
`onFirstInit`, then JavaScript and MTScript for `onInit`. The adapter
verifies the resulting native datastore marker order and flag.

The control reader handles status and shutdown while callbacks run on the
EDT. `shutdown` acknowledges acceptance, fences the session, and starts
a bounded drain. EOF also starts disposal. An activation reply completed
before shutdown can arrive before the acknowledgment. Pending activation
does not get a reply after the acknowledgment. After an activation
attempt, `library_disposal` reports the terminal cleanup state. Check the
event and process exit. An uncertain outcome requires termination and a
fresh JVM. If the process does not exit within the supervisor's own
deadline, the supervisor must terminate its owned JVM and verify exit.

Separate approval covers initialization callbacks for the pinned
fixture only. `executionReady` stays `false`. General macro or JavaScript
execution, gameplay mutation, campaign persistence, and connected
activation remain outside this interface. See the
[offline add-on lifecycle](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#stage-5e5e-production-activation-ipc).

### Reviewed offline MTScript invocation

The development runtime admits one public stored macro from the reviewed
`org.headless.calculate` version `1.0.0` archive. The archive SHA-256 is
`4802B73D1F065D24AD417A1E2C2789D1F6E9CAFD4B79F088BD9A2F001F06E0F7`
and the native asset key is `68e5270a56dab9e3dca2079d3ddb39d3`.
`CalculateDouble` runs `[h: return(0, arg(0) * 2)]` with no token context.

The supervisor privately provides a separate 64-hex-character
`MAPTOOL_OFFLINE_MACRO_APPROVAL` environment value at startup. Library
preparation and a separate activation approval still apply. The macro grant
expires two minutes after controller creation. Keep both approvals out of
command lines, logs and traces. Installed dev.3 lacks this operation.

| Offline operation | Parameters |
| --- | --- |
| `get_reviewed_macro_status` | Empty. Returns the session and campaign IDs and execution state. |
| `execute_reviewed_macro` | `sessionId`, `campaignId`, `sha256`, `assetKey`, `namespace`, `version`, `macro`, `argument`, `approval`. The argument is a JSON integer from -1000 to 1000. |

The runtime checks the exact registered object and public macro before
consuming the grant on the EDT. It invokes the native parser with a fresh
resolver and returns a numeric native `macro.return` after parser completion
and state comparison. During the reviewed parser call, macro context uses
the native local roll-tooltip preference already used by offline
initialization callbacks. The EDT scope ends when the call returns or
throws. Connected policy selection is unchanged. Parser completion does
not establish completion of asynchronous effects. The reviewed calculation
schedules none. The result includes execution, session, campaign,
library and macro identity and elapsed time. Status distinguishes queued,
executing, completed, failed, cancelled and uncertain states. Parser errors
omit script and exception text. The five-second deadline cancels queued work.
An in-flight timeout fences execution and requires owned JVM disposal.
Never retry an uncertain invocation. Shutdown revokes the grant.

The operation authorizes only the reviewed calculation. General macro,
connected, JavaScript, gameplay, file and URI execution remain unavailable.
`executionReady` remains false.

#### Reviewed datastore fixture

The development write scope admits `SetTestValue` only from
`org.headless.datastore` version `1.0.0`. The fixture SHA-256 is
`EEFD93CB89BDCC94EB857D059AD1D0EEA85C6C4FAE24CF929D779D61DBE4655B` and
the native asset key is `84cc8e36f0829eb6f469d6e33582cacf`. A fresh,
separate one-use macro grant binds the exact registered library, session,
campaign, operation and JSON string argument `"42"`. The only admitted
write address is `addon:` / `org.headless.datastore` / `regression.test.value`.
The request has no writable namespace or key fields.

The EDT invokes the native parser. The write gate checks the resolved
library object, exact property and value before starting the native
`setLibProperty` supplier. The owner observes its future off the EDT,
directly reads the owning MemoryDataStore, and checks that the only change
is the previously undefined property becoming string `"42"`. A parser
return alone is insufficient. Unverified completion is uncertain and
fences the session.

The JSON input is a string. The pinned resolver coerces the numeric-looking
`arg(0)` to a Java `BigDecimal`. The fixture passes
`strformat("%s", arg(0))` directly to `setLibProperty`. Native formatting
returns a Java `String`, which the existing gate requires and native
datastore conversion stores as type `STRING`. Assigning the formatted
value to a resolver variable before the call would expose it to coercion
again. See the [original rejected write](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#stage-5e7c-reviewed-datastore-write-attempt)
and [fixture correction](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#stage-5e7c1-native-string-conversion).

#### Reviewed character inventory fixture

The development runtime admits one public `AddItem` macro from
`org.headless.inventory` version `1.0.0`. Its archive SHA-256 is
`6D1ED36E427E40D07E916F54019254058F41366929E01D0E1B1949CC03FB6D63`
and its native asset key is `b52565d0d60b27a9e5f121dc67461058`.
Activation seeds one native Test Fighter on the disposable default map
with HP 25, AC 18, and an empty `Inventory` property.

Use `MAPTOOL_OFFLINE_INVENTORY_APPROVAL` for this fixture's separate
one-use 64-hex-character approval. The calculation or datastore approval
channel cannot authorize the inventory fixture. The usual offline activation
approval is still required. The session publishes the exact map and token
IDs in `get_reviewed_macro_status`. Add `mapId` and `tokenId` to the usual
`execute_reviewed_macro` identity, and supply exactly `"Healing Potion"`
as the JSON argument. No caller-selected property or target is accepted.

The dispatcher binds the actual campaign, map, and native token to the
parser on the EDT. The executing token is explicit and independent of any
desktop selection. Native `getRawProperty` reads the executing token.
The macro appends one item with quantity one to the JSON array stored as
a string in `Inventory` and returns `"added"`. The reviewed local
`setProperty` route checks the exact token object and the expected append
before applying the normal native model update. The synchronous model
setter completes before direct readback and the native snapshot comparison.
The response includes the character identity, inventory before and after,
HP and AC, and the unrelated-state comparison result.

Any unverified in-flight outcome fences the session. Shutdown revokes
queued execution. The route is scoped to this fixture and supplies no
general token mutation or general macro authority.

## Request, response and event envelopes

A request has a non-blank string `id`, a string `operation` and a `parameters` object, even when empty. Use unique IDs within a session and correlate responses by ID.

```json
{"id":"maps-1","operation":"list_maps","parameters":{}}
```

A successful response has `id`, `success: true` and operation-specific `result`. A rejected response has `id`, `success: false` and `error` with `code` and `message`. Typical envelope errors are `invalid_request` or `state_unavailable`. When parsing never establishes the ID, it may be empty. An event has `event`, `data` and `version: 1`. The event version labels this envelope, not a version-negotiation handshake.

Some observer results use explicit JSON nulls where other serializers omit null fields. Treat omitted and null fields according to the relevant operation. A missing value is not evidence of a token's classification. The current [actual IPC evidence](PRODUCTION-VALIDATION.md) confirms NPC behavior and leaves PC, explicit-null and malformed stored classification cases open.

### Reviewed offline scenario authorization

The offline scenario entry point is package-internal. Its native
deferred, map, macro-table, presentation and datastore gates enforce
their own addresses, arguments and effects under the approved contract.
A bounded trusted harness can observe partial state after revocation and
before disposal. See [Scenario-Level Authorization](ARCHITECTURE.md#scenario-level-authorization)
for the contract enforced by this path. The existing connected
mutation controls remain as documented below.

### Guarded bulk initialization

Bulk initialization is an internal capability for a reviewed offline
activation. The existing JSON-lines activation path does not admit bulk
plans. A one-use plan binds the prepared library and its owned session,
campaign and addon datastore namespace. It identifies each phase's
required bundled resources by path, byte count and SHA-256. It also
lists permitted property reads and required create or update effects
with their native data types. A reviewed scenario can supply an ordered
write list with exact input digests. Headless accepts only the next phase,
property, operation, type and input in that list. The same property may
appear at more than one position, and the position advances only after
the owned native write completes.

The runtime checks input byte limits and write count before the native
write. For a typed Gson JsonArray, it uses MapTool's native
DataValueFactory to create JSON_ARRAY in the owned LibraryData. Other
inputs follow the existing MTScript conversion. JSON array text keeps the
pinned converter's existing behavior. The write future must settle
within the original activation deadline. Initialization succeeds only after native lifecycle completion
and every required effect. Properties can be present after a failed
callback. Report that state as partial, fence further effects, and
dispose the owned namespace when safe. An uncertain dispatched write
has no automatic replay or verified rollback. See the
[guarded lifecycle evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#stage-5e7f151-native-json-arrays-and-ordered-datastore-effects).

### Registration-only JavaScript helpers

An internal reviewed scenario can permit a single native JavaScript
registration and its exact replacement without granting invocation.
The rule binds the prepared library and native asset identity to the
reviewed resource digest, named context, native registry key and two
initialization phases. The registry can report the definition. Native
parser dispatch and guest access to the reviewed binding reject calls.
Deferred ownership does not include the registration-only helper.
The native REST boundary rejects requests in offline initialization
callbacks. Ordinary connected JavaScript and REST behavior stays on its
native path.

See the [PF2e initialization effect inventory](PF2E-0.16.1-INITIALIZATION-EFFECTS.md)
for the exact approved rule and pending combined qualification.

## Read-only inspection

| Operation | Main input and result |
|---|---|
| `get_runtime_info`, `get_status`, `get_observer_status`, `get_campaign_info` | Empty parameters. Return runtime identity, session/readiness status or campaign summary. |
| `list_maps` | Empty parameters. Returns map IDs, names, counts, visibility and map metadata from the synchronized model. |
| `list_tokens` | `mapId`. Returns token IDs, names, coordinates, visibility, layer and classification. |
| `get_token_details` | `mapId`, `tokenId`, optionally `properties` as an array of up to 32 distinct, non-blank property names using their stored spelling. Returns scoped token details, property inventory and requested values or missing-property information. |
| `get_initiative` | `mapId`. Returns `round`, current occurrence index, and ordered entries with token ID, holding flag and state. |
| `get_encounter`, `get_recent_activity`, `get_recent_chat` | Current encounter or bounded recorded observations. Supply the applicable scope. These views do not provide exhaustive history. |
| Macro and add-on inventory and inspection | Read stored metadata or definitions. Archive retrieval is asynchronous and distinct from script execution. |

Use `connection_established`, `campaign_initialized`, `ready`, `campaign_changed` and applicable native state events to decide when to pull fresh data. `game_data_status` distinguishes passive game-data state from connection readiness. Observer clients can inspect `get_observer_status` for transport, synchronization and passive runtime status. Do not equate passive readiness with execution authority.

### Native pathfinding and reachable cells

Movement previews and reachable-cell queries run native-derived pathfinding with bounded work. They do not move a token. `preview_movement_path` takes `mapId`, `tokenId` and `to` with `x` and `y`. `get_reachable_cells` takes `mapId`, `tokenId` and `movementBudget`, with an optional `limit`. Both support optional `includeDetails` and can complete asynchronously. Correlate results by request ID. `cancel_movement_path` takes the pending `requestId`. Source-level operation validation and the [pathfinding record](NATIVE-PATHFINDING.md) describe the supported parameters and limits.

## Mutation and uncertain outcomes

The standalone launcher leaves mutation disabled. The lower-level supported coordinator requires an explicit loopback mutation scope in observer mode, native GM state and a matching campaign/map context. `prepare_mutation`, `approve_mutation`, and `cancel_mutation` are the native control operations. The adapter validates the exact parameter keys:

| Control operation | Parameters and result |
|---|---|
| `prepare_mutation` | `requestKey` (UUID), `operation` and `mapId`. For `move_token` also send `tokenId` and `to` with integer `x` and `y`. `advance_initiative` takes no additional keys. Preparation returns a scoped proposal with `id`, `sessionId`, target, expected and proposed payloads and expiry, or an unsent result. |
| `approve_mutation` | The same `requestKey` and the proposal's `id` and `sessionId`. Consumes the exact grant once. |
| `cancel_mutation` | Only `requestKey`. Requests cancellation and returns the settled outcome when available. |

[NativeMutationIpc](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeMutationIpc.java)
defines bounded snapshots, projected proposal fields and result reasons.

A trusted caller must obtain human authorization before granting a proposal. Native validation of the grant binds scope, proposal and expected state and prevents replay. It does not independently authenticate a human decision. Before and after a permitted dispatch, the coordinator uses authoritative reads and checks preservation. A native success envelope can still contain a mutation outcome of `UNSENT`, `VERIFIED` or `UNCERTAIN`. Cancellation, a timeout, disconnect or lost response cannot undo a possible dispatch. Do not replay an uncertain operation, infer rollback, or assume atomic protection against concurrent server updates. Scope loss invalidates the session's mutation authority. Historical behavior and caveats are in the [mutation assessment](NATIVE-MUTATION-ASSESSMENT.md).

## Lifecycle and shutdown

Wait for `ready` before normal requests. Keep stdin open for replies. An explicit `shutdown` returns `result.accepted: true` and starts native cleanup. EOF also signals the adapter to stop. The adapter closes the native client and emits `disconnected` with the observed `transportAlive` flag when cleanup reaches that point. Unexpected connection loss or runtime failure may emit `connection_lost` or `runtime_error`. Use bounded waits for termination. The standalone launcher returns the child's exit status and creates a per-session data directory under the artifact.

Shutdown acknowledgment, the native disconnect event, exit status and OS-level transport closure are distinct observations. A socket-free client's synthetic transport may still report alive after cleanup. For connected tests, verify the TCP pair separately and check server-side release where observable. A caller must handle uncertain termination and keep in-use diagnostics until cleanup can be confirmed.
