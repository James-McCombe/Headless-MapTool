# Native zone creation and campaign registration

This is a source and bytecode investigation for Headless console compatibility.
It uses MapTool 1.18.9 source revision
`0016acbddd8958a588caa0c8faaee862420251e9` and the pinned production JAR
SHA-256 `23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9`.
The current Headless overlay JAR was
`DF3E3EC6FCA1888CB555F4A7BE390288D17AD6FE7B7F1AD90615A5D533A309DA`.
`javap` confirmed the registration calls, their order, and the extra send
from `copyMap` in the pinned and current Headless call paths. The
investigation does not exercise either mutating function.

## Native entry points

The existing Java expression parser registers `MapFunctions`. The native
console's admitted line execution reaches the same parser through
`MapToolLineParser.parseLine`. Both branches in `MapFunctions.childEvaluate`
apply `FunctionUtil.blockUntrustedMacro` and native argument-count checks.
RuntimeOwner's operate permission is an additional controller boundary.
The GUI map actions use their own GM availability checks.
[MapFunctions](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/MapFunctions.java#L170)

| Operation | Construction and return |
| --- | --- |
| `createMap(name)` or `createMap(name, config)` | Parse the optional JSON object and call `ZoneFactory.createZone`. Set the requested native name, apply configuration, call `MapTool.addZone(zone, false)`, and return the zone's `GUID` object. |
| `copyMap(sourceMap, newName)` | Resolve the explicit source name or GUID through `FunctionUtil.getZoneRenderer` and read its `Zone`. Call `new Zone(source)`, assign the new native name, and call `MapTool.addZone(zone, false)`. The branch then explicitly calls `MapTool.serverCommand().putZone(zone)` again and returns the new name string. |

### Creation and assets

The `Zone` initializes a fresh GUID, creation time, empty token, label and
drawing collections, an initiative list and per-zone undo state.
`ZoneFactory` sets defaults from `AppPreferences`: visibility, fog, vision,
vision distance, grid type, color, size and units, plus a zero grid offset.
It supplies black fog paint and tries the application resource
`resource/Default/Textures/Grass.png`. A missing or unreadable file yields the
native light-gray paint fallback. A resolved texture supplies an asset
reference and is warmed through `ImageManager`.
[Zone factory](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/ZoneFactory.java#L32)

The macro applies display name, player visibility, vision type and distance,
lighting style, fog and the pinned `ai rounding` key. It constructs the
configured or default grid and applies color, units, size and X/Y offsets.
`Zone.setGrid` binds the grid to its owning zone and emits `GridChanged`
while the new zone is still detached. This can occur both in the factory
and when the macro sets its final grid. `Zone.setLightingStyle` also posts a
native event when the option is supplied.

Background and fog paints use `FunctionUtil.getPaintFromString`. Native
texture handling calls `MapToolUtil.uploadTexture` and `uploadAsset`, which
cache available assets and send them to a non-hosting server when needed.
The optional board image uses `FunctionUtil.getAssetKeyFromString`; a
resolved key can remain on the zone even if the bytes are unavailable
locally. When bytes are present, the macro caches them and sends them to a
non-hosting server. The helper's `asset://`, bare ID and `lib://` branches
resolve native asset references. Its `image:` token lookup still enumerates
desktop renderers, so that input needs separate qualification.
[Asset parsing](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/util/FunctionUtil.java#L644) · [Upload path](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/MapToolUtil.java#L268)

### Copy semantics

`new Zone(source)` delegates to `Zone(Zone, false)`. In VB.NET terms,
this is an explicit `New(source)` constructor with field-by-field copy
rules. Some fields are independent objects and some are references.

| State | Pinned copy behavior |
| --- | --- |
| Map identity and metadata | Fresh map GUID and creation time. The macro sets the new native name. The source player alias remains, so the displayed name can differ from the returned name. Visibility, vision, lighting style, fog flag, units, grid color, vision distance, image scale and A* rounding carry over. |
| Grid, board and assets | Clones and rebinds the grid and clones board position. Board asset key and background/fog paint references are reused. Token image references and drawing texture references also carry over. The copy branch does not duplicate or re-upload image bytes. |
| Tokens and light | New token objects and fresh token GUIDs. Native token copy carries ownership, position, layers, properties, macros and sight fields according to `Token(Token, false)`. It copies the light attachment list and unique-light map entries. Campaign-level light definitions remain in the same campaign. It does not imply an independently copied runtime light cache. |
| Drawings and labels | Each top-level drawing gets a new GUID and each element gets a new pen. Group children are copied through `DrawablesGroup`. The top-level assignment leaves group child IDs as provided by each drawing copy constructor. Labels use their existing GUIDs within the new map. Drawings remain in their native layer lists. |
| Initiative, topology and fog | Rebuilds initiative entries with copied token IDs, hold/state, current entry mapping, round and Hide NPC. Clones global exposure, topology masks and walls. It generates new exposed-area keys for tokens with history, applying existing exposure logic before assigning the copied global area. |
| Defaults and presentation state | Fresh undo state and fresh presentation and selection context when the map is activated. Fields not assigned by the copy constructor include the zone token-selection policy, board flags, legacy height/width and the transient expose-at-waypoints flag. Their defaults are the source baseline for parity. |

Two details matter before sharing the registration path. The investigated
`copyMap` path reached Swing before constructing the copy.
`FunctionUtil.getZoneFromParam` already implements explicit native zone
resolution and delegates to the desktop lookup outside Headless. Also,
`Zone(Zone, false)` calls `Zone.exposeArea(Area, Token)` for existing token
histories. With nonempty history in a personal server, or qualifying
individual fog/ownership, that method updates exposure metadata and reaches
`MapTool.getFrame().getZoneRenderer` before token insertion and `FogChanged`.
The Headless artifact inspected during the investigation retained that branch. This can fail during
construction even after source map resolution is corrected. The shared
exposure-model operation and its view-cache flush need separate treatment
before claiming full copy parity. Constructors can emit per-token
`TokensAdded`, label notifications, and fog effects before registration.
[Zone copy](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Zone.java#L560) · [Exposure path](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Zone.java#L1148) · [Token copy](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Token.java) · [Grouped drawing copy](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/drawing/DrawablesGroup.java#L44)

## Registration, removal and activation order

`MapTool.addZone(zone)` delegates with `changeZone=true`. The two-argument
form performs the following in order.

1. Identify a replacement candidate only when the campaign has exactly one
   zone, its native name equals `Grasslands`, and `Zone.isEmpty()` reports no
   drawings of any layer, tokens or labels. That check does not include
   grid settings, metadata, fog, topology or board assets.
2. Put the exact new object in the campaign by GUID, then call native
   `ServerCommand.putZone`. `Campaign.putZone` is a synchronized
   GUID-keyed insertion or replacement in a linked map. It has no
   presentation, uniqueness validation or event emission of its own.
3. For the replacement case, call `MapTool.removeZone` on the old map and
   force `changeZone=true`. That removal sends `RemoveZoneMsg`, removes
   the renderer, removes the campaign entry, then emits `TokensRemoved`
   and `ZoneRemoved` in that order. The new map is sent before old-map
   removal so peers can receive a replacement first.
4. Post `ZoneAdded(newZone)`, then `TokensAdded(newZone, allTokens)` on
   the application event bus, even with an empty token list.
5. Construct a renderer. If changing the map, pass it to
   `MapToolFrame.setCurrentZoneRenderer`; otherwise append it directly
   to the renderer list, leaving the current map alone. On return,
   the MTScript `copyMap` branch sends its additional `PutZoneMsg`.

Consequently both macros normally add an inactive map. The first ordinary
call against the qualified fresh, empty Grasslands campaign forces
activation. An inactive-path Headless failure is possible after local
insertion, send and events, when the code tries to obtain the frame's
renderer list. The replacement path can fail earlier in the remove helper
after both messages have already been issued. These are source-derived
failure points, not observed executions.
[Registration and removal](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/MapTool.java#L1115) · [Campaign registry](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/Campaign.java#L350)

`ZoneRendererFactory.newRenderer` constructs a Swing renderer, a native
`SelectionModel`, a `ZoneView`, and a `ZoneViewModel`. It attaches rendering
layers, scale, input/drag handlers, a repaint scheduler and the desktop
pointer overlay. `ZoneView` seeds light tracking from existing tokens and
registers event subscriptions. That observer and its cache are distinct
from the persisted light definitions and attachments.

`MapToolFrame.setCurrentZoneRenderer` posts `ZoneLoading` for a non-null
target and flushes relevant image cache entries. It retires the old panel
and interaction state, mounts the new panel, updates initiative and tool
panes, and posts `ZoneDeactivated` for an old zone only when entering a
non-null renderer with an old zone still available, then `ZoneActivated`.
It updates focus, title, actions, repaint and zoom. Removing a current
renderer can first select an eligible existing renderer or set it to null.
`ZoneViewModel.updateIsLoading` drives desktop asset requests, decode
tracking and eventual `ZoneLoaded`. `PlayerZoneListener` handles loading and
loaded events, changing the player's zone ID and loaded flag, updating the
local roster and sending `UpdatePlayerStatusMsg`. `ZoneLoadedListener` can
dispatch legacy `onChangeMap` callbacks with the active map context. These
effects do not follow from assigning a current-zone reference alone.
[Renderer factory](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/renderer/ZoneRendererFactory.java#L27) · [Activation](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/MapToolFrame.java#L1619) · [Loading](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/zone/ZoneViewModel.java#L277) · [Player status listener](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/model/player/PlayerZoneListener.java) · [Legacy callback](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/events/ZoneLoadedListener.java)

## Native and graphical responsibilities

| Responsibility | Native contract to preserve | Desktop presentation |
| --- | --- | --- |
| Construction | Zone identity, grid ownership, metadata, image references, token/drawing/initiative associations, exposure and topology. | File dialogs, map properties editor, factory image warmup's display benefit. Native `UndoPerZone` uses a non-window Swing undo object. |
| Registration and removal | Exact campaign membership and order, default-map rules, model event order, passive token library reconciliation where Headless already performs it, one owner for each session's registration. | Renderer-list changes, minimap flush, retired panel/view state. |
| Activation | Current native zone and selection context by object identity. Player assignment, loading/loaded events, asset availability and possible map callbacks when activated. | Scale and viewport, pointer overlay, focus, tool/panel binding, title and repaint. |
| Derived views | Preserve live selection and the data needed by an existing view. Keep invalidation where a real view exists. | Frame-dependent viewport and overlays. `ZoneView` contains native sight/light calculations as well as listener-backed caches; a GUI instance is not a prerequisite for storing the underlying model. |
| Synchronization | Native DTO, sender, server campaign, observer handling, player status and authoritative readback. | Remote desktop creates its own renderer; receiving a native DTO in Headless need not initialize presentation. |

In the pinned MTScript registry, `createMap` and `copyMap` call this
add method. Desktop callers include `AppActions.COPY_ZONE`, `NEW_MAP`, the
quick-map asset action, the map-file loader, the frame's asset-to-map
action, and `DungeonDraftImporter`. The one-argument calls request
activation. Direct campaign puts in `CampaignFactory` and server/client
message handlers share the model primitive. Desktop map editing can send
remove/put to peers without invoking `addZone`. These are distinct
lifecycle paths. No JavaScript API caller of this method was found in the
pin.
[Desktop actions](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/AppActions.java) · [Importer](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/utilities/DungeonDraftImporter.java#L331)

## Server, observers and failure semantics

- `ServerCommandClientImpl.putZone` serializes a full `ZoneDto` into a
  `PutZoneMsg`. Image references travel in the DTO. Actual assets use their own native
  commands or asset transfer. The send helper returns void and
  only transmits for a Connected client. The sender provides no acknowledgment.
- The server queues deserialization and insertion on its EDT, creates a
  separate zone object with the same GUID, posts `ZoneAdded` then
  `TokensAdded`, and broadcasts the original packet to other clients,
  excluding the originator. The enqueue and broadcast are not an atomic
  transaction. A connected personal server still owns a separate campaign
  model. A late join receives the server campaign snapshot. Native
  `GetZoneMsg` can read back an existing zone by GUID; it expects the map to exist and has no create
  acknowledgment semantics. No separate
  map-create authorization check was found in these server message
  branches. Preserve the existing native macro and session checks and
  verify role behavior before accepting remote use.
- A desktop observer decodes the DTO, inserts it, installs a renderer and
  may select a visible map if it has none, then posts native model events.
  Removal switches an active renderer according to desktop eligibility.
  The extra copy send repeats the same GUID, so campaign storage replaces
  the instance. Server and desktop receivers may repeat addition
  notifications, and desktop can register another renderer. Headless
  classifies the second packet as `map_updated`. Treat the second send as
  an observed desktop contract to characterize before changing it.
- Validation and construction can fail before registration. Asset cache or
  upload, default-grid events and copy-time exposure/token events may
  already have occurred. Local insertion precedes any send or cleanup;
  serialization, disconnection, replacement failure, renderer creation
  and copy's second send can leave some effects applied. There is no
  transaction, compensating delete or automatic retry in this path.
  Removing the old zone only erases its GUID from campaign storage.
  It does not clear a landing-map ID that names it or globally remove shared
  assets. The pinned desktop checks candidate presence on later selection.
  Preserve exact object identity, reconcile once evidence is available,
  and surface an uncertain outcome rather than replaying the operation.
  No renderer/listener teardown contract for this method was established
  beyond the traced renderer-list and active-panel refresh paths.

[Native sender](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ServerCommandClientImpl.java#L133) · [Server handler](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/server/ServerMessageHandler.java#L550) · [Desktop receiver](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ClientMessageHandler.java#L754)

## Existing Headless reuse and remaining boundary

| Existing implementation | Reuse and limit |
| --- | --- |
| `OfflineBootstrap.createCampaign`, `CampaignFactory.createBasicCampaign` | Production startup and detached preparation verify and provision the bundled Grasslands bytes, then use the native factory and campaign insertion. This prepares a virgin campaign rather than adding to an active one. |
| `MapTool.setDetachedCampaign`, `BlankCampaignActivation`, `BlankPersonalSession` | Production code installs the exact detached map and emits native inventory events. Startup attaches the native local GM/server and reuses loading, activation, native asset decoding and loaded-event behavior. Its local-assets-only and virgin/no-library-callback invariants are startup-specific. Reuse the primitives and ordering. Whole-campaign install clears selection, datastore and retired images, so it is unsuitable for incremental insertion. |
| `NativeContext`, `FunctionUtil.getZoneFromParam`, `NativeSelection` | Production map identity and membership lookup, plus lazy native selection state keyed by exact zone. `switchTo` updates local selection context only. Receiver reconciliation drops stale identity and selections. Removing the current zone from the same campaign can leave current null. Switching alone does not assign the player or emit loading/loaded events. |
| `NativeEvents.enqueue/apply` | Existing production inbound `PutZoneMsg` / `RemoveZoneMsg` windowless path applies the DTO and emits adapter map events, then reconciles passive libraries, selection, stale execution and motion inputs. It preserves existing IDs from the DTO. Its adapter events are distinct from Guava zone events and the originator is excluded from normal broadcasts. Existing library asset-transfer handling does not establish general remote map-image load parity. |
| RuntimeOwner `create_campaign` and shutdown | C# checks controller admission and forwards the request. Java checks expected campaign identity, prepares the model, invalidates library registrations and closes the personal session before detached replacement. It does not add a map to the current live campaign. Shutdown unregisters the startup player listener, closes native client/server and detaches campaign state. |
| Disposable test fixtures | MCP's prior map metadata fixture puts zones directly into separate client/server models. Headless snapshot and mutation-refresh fixtures verify native receiver/readback primitives. They supply test oracles, not a registration authority or a tested `addZone` substitute. |

See the accepted [windowless startup and personal session evidence](STARTUP-RECONCILIATION.md#hm-023-windowless-blank-campaign-activation)
and [map metadata evidence](STARTUP-RECONCILIATION.md#shared-native-map-metadata).

The smallest common change is inside Java's existing `MapTool.addZone`
lifecycle. Reuse the existing campaign put/remove, native server sender and
event bus. Split presentation from registration and explicit activation,
including the renderer call inside default-map removal. Preserve
normal inactive registration and the exact replacement-and-activate rule.
Use the existing active-session/campaign-identity pattern before
constructor or asset side effects. Integrate Headless selection and
native player/load events only for the active path. The existing native
primitives cover most responsibilities, but there is no already-qualified
outbound Headless entry point that composes them.

## Implementation sequence and focused validation

1. Characterize the desktop add/remove/send order and exact copy output in
   disposable fixtures. Keep the desktop branch and its copy send behavior
   while comparing event and model consequences. Cover a retained
   nonempty Grasslands and the sole empty Grasslands replacement.
2. Qualify a shared Java registration/removal boundary with
   `createMap(name)` and the structured-grid overload on a known-local-asset
   fixture. Assert exact campaign identity, distinct client/server zone
   objects with equal DTOs, native event order, no frame or renderer, active
   selection rules, player zone/loading updates, and preservation of other
   maps. Explicitly test the fresh startup replacement case before exposing
   the shared boundary through the console. Verify ordinary inactive
   registration leaves the old selection and player assignment intact.
3. Route copy source resolution through the existing native zone lookup and
   qualify the shared exposure operation independently before full
   `copyMap` acceptance. Compare tokens/owners/light attachments, drawings
   including group children, labels, grid owner, topology, board references,
   fog and initiative token remapping against the desktop constructor and
   server DTO. Compare wire sends with a remote observer before considering a
   change to the duplicate send. Cover current and inactive source maps.
4. Verify trust/role, detached and retired sessions, malformed config,
   absent source, missing/remote assets, send failure after local insertion,
   receiver replacement/removal, stale references and graceful shutdown.
   Assert actual local and server outcomes at every failure point. For
   forced activation, verify asset readiness off the EDT and lifecycle
   publication on the EDT. Validate eligible native map callbacks
   separately from the startup fixture's zero-callback assumption.
   Qualify renderer-dependent `image:` assets separately from local colors
   and already-provisioned native textures. Reuse the accepted metadata and
   startup evidence for paths outside the new boundary.

At the investigation checkpoint both function records were `deferred` in the canonical index. The
existing Wiki revisions are retained, including the `createMap` version
changes section and `copyMap`'s documented introduction claim. Runtime
validation histories remain unchanged.
[createMap Wiki revision](https://wiki.rptools.info/index.php?oldid=36650) · [copyMap Wiki revision](https://wiki.rptools.info/index.php?oldid=34845)

## Implemented windowless registration

The investigation above records the original pin. The production overlay
now shares the campaign put, native put message, optional default-map
removal, and native model events in `MapTool.addZone`. The Headless path
uses `NativeSelection` for the active map and the native image observer
for load completion. The desktop path retains its renderer operations.
The removal path retains its native send, campaign removal, and events.
Headless reconciles selection and passive library state when membership
changes. It checks the connected session, zone GUID, and local asset
availability for forced activation before inserting the map.

`copyMap` uses the existing `FunctionUtil.getZoneFromParam` lookup with the
source's explicit name or GUID. `Zone.exposeArea(Area, Token)` retains the
native ownership policy, fog-history update, token insertion and fog
event. Only its renderer-cache flush is conditional on desktop
presentation. The native copy constructor still determines which fields
and identities carry over. In Headless the copy's initiative list stays
detached while the current entry, round, and Hide NPC setting are restored.
That preserves the complete copy in its zone DTO and prevents an initiative
update for a GUID the server has yet to register. Desktop construction
retains its original initiative ordering. The already-adapted asset lookup in the
Headless overlay uses native zone enumeration. This increment leaves
the desktop copy's second `PutZoneMsg` in place on both paths. The server
applies both DTOs under the same GUID and emits its native addition
events twice.

### Ordering and admission

Desktop chat commits through `CommandPanel.commitCommand` and
`MacroManager.executeMacro` into the native parser in the current EDT
turn. Direct map UI actions also call `MapTool.addZone` in that turn.
Insertion, send calls, the sole-empty-Grasslands rule and native event
posts happen before return. Those send calls enqueue protocol bytes.
The personal `DirectConnection` uses a separate receive thread, and
server-side zone insertion and removal are queued onto the EDT. The
desktop activation starts synchronously and sets player loading status.
Its image observation and `ZoneLoaded` completion run separately, so
returning from `addZone` does not establish server receipt or image
completion.

Headless runs the same registration in its existing Java EDT turn.
The forced-activation path posts `ZoneLoading`, selects the native
zone, and posts `ZoneActivated`. Native image callbacks return to the
EDT to publish `ZoneLoaded`, update the player and roster, and invoke
the existing map-loaded callback dispatch. Java defers the reply for
that activation while keeping the EDT free to process native events.
RuntimeOwner keeps its existing outstanding command slot until the
reply, so another controller cannot enter Java with a partial result.
The existing slot was sufficient to prevent admission. There is no
second readiness transition for startup or for ordinary inactive map
registration. This also preserves the distinction between native
player status sends and server acknowledgment.
[Desktop entry](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/ui/commandpanel/CommandPanel.java#L715) · [Headless selection](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeSelection.java) · [Java command boundary](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeAdapter.java)

### Production console evidence

| Case | Observed result |
| --- | --- |
| Sole empty Grasslands | `createMap(name)` returned a fresh GUID and replaced the original sole map. The new map inherited the native default background and grid. The personal server received put-new, remove-old, then player loaded=false and loaded=true for the new GUID. Client selection, player and roster settled to the new map. |
| Admission during activation | A test-only latch held the native loaded listener. A separate MCP controller's `list_maps` and `get_status` both returned `runtime_busy`. After release, the console returned the new GUID and the new map was ready. |
| Inactive creation | After populating the replacement Grasslands, `createMap(name, config)` appended a map without changing the current map or player assignment. The new map had the requested display name, grid size, units, offsets and solid background. The personal server received one put. |
| Copy an inactive map | `copyMap(sourceGuid, newName)` appended a new map while Grasslands stayed active. It preserved the source alias, grid, background, attached campaign light, remapped initiative entry and nonempty native exposure. New map, token, drawing and exposure GUIDs were observed. The source remained unchanged. Client and server agreed on the copied state. The personal server received two puts with the same new GUID and no early initiative update. |
| Rejections and partial registration | Missing source, missing local activation asset and untrusted calls left both models and the wire trace unchanged. A test-only DTO serialization failure left the new zone in the client campaign only. No put, addition event, activation, retry or rollback occurred for that zone. The failure included the exact GUID and the uncertainty of the server or activation outcome. |

The guarded `startup.py --zone-registration` run used Headless artifact
SHA-256 `8237ED93B03669FCB2AEF7838DBB47AE5DC5B2898829574D37DAA49A00E719A3`. Its class-init trace showed neither a frame nor
a zone renderer, and the runtime shut down gracefully with Java exit
code 0. See `artifacts/native-zone-registration-7ea8d83f71d944c0b26c0658674e13cb/zone-registration.json`.
The combined offline Gradle `jar compileCompatibilityJava` build passed.
The existing map metadata and drawing/lookup batches passed, along with
the five application lifecycle cases and two focused offline rename
cases. The final-artifact regressions are recorded under
`artifacts/native-map-metadata-0f874e41a2284da6bf98d59750320cbf`,
`artifacts/native-zone-drawing-regression-2a955b24a4334131a41649461d0fbc18`,
`artifacts/native-zone-lifecycle-regression-cf2b800f01074bfc883c9afa5d0329a2`
and `artifacts/native-zone-offline-rename-58fa077897b34aa0884dc1ad33bc914e`. The prior desktop evidence and current overlay delegate to the
original renderer path. Interactive desktop and remote-peer operation
were outside this run. Activation with unavailable remote images remains
outside the qualified local-asset path. An in-flight native send can still
fail after local registration, with no automatic replay.
