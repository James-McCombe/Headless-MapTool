# Desktop and Headless startup reconciliation

## Evidence and scope

This is a source and bytecode trace of [RPTools MapTool 1.18.9](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9)
at `0016acbddd8958a588caa0c8faaee862420251e9`. Class references below are
under `src/main/java/net/rptools/maptool` in that revision. Numbers are
source lines. The [production JAR](../third_party/maptool/1.18.9/provenance.md)
matched SHA-256 `23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9`.
Its manifest names LaunchInstructions and version 1.18.9. Inspection with
`javap -c -p` confirmed the launcher, static bootstrap, URL, JavaFX,
application and personal start calls. All seven embedded proto files
matched the pinned source byte for byte. No graphical session, real
campaign, server or framework was started for this trace. Order below
distinguishes queued work from synchronous calls. An enqueue does not
guarantee completion of unrelated worker or network events.

## Desktop startup in call order

1. **Launcher.** `build.gradle:51` and `client/LaunchInstructions:30–68`.
   Set inheritable Log4j thread context, default JUL bridge and OS context.
   Resolve AppUtil home and initialize logging before the first application
   logger, warn below 200 MiB, call MapTool.main, then check for releases
   after it returns. That check can overlap queued startup. The launcher
   catches Throwable, logs, shows a dialog and exits on synchronous failure.
2. **Before main.** `client/MapTool:130–195,481` is a static facade with a
   nonconstructible instance. Read or create a client ID in the application home
   (`AppUtil:411–429`), initialize preference-derived dimensions and
   version defaults, construct MapToolLineParser (static expression parser
   at line 1583). Create a local DirectConnection pair, PersonalServerPlayerDatabase
   around a default LocalPlayer (preference name, GM), empty campaign and
   policy. Construct MapToolServer with a campaign copy and MapToolClient
   with the original, database player and client half. Neither starts here.
   This supplies model and identity to frame construction.
3. **Main thread.** `MapTool:1488–1495,1513–1765`. Log startup, apply
   platform settings, read package version/vendor, configure Sentry, parse
   CLI, debugging, version override, display, campaign and remote intent.
   Optionally log sorted parser functions. Start JavaFX using a secondary event loop,
   disable implicit FX exit, show splash, load theme, register asset and lib
   plus preference-controlled Syrinscape handlers in the single JVM URL
   factory. Push MapToolEventQueue, whose dispatch handler logs failures,
   presents errors and reports to Sentry (`client/swing/MapToolEventQueue:53–90`).
   Construct AppMenuBar (file, edit, map,
   view, tools, window, help actions and MRU management), configure JIDE,
   fonts and dynamic layout, then enqueue initialize. Menu creation binds
   actions, it does not perform the selected operations.
4. **First Swing event dispatch thread (EDT) turn.** `MapTool:665–715`.
   AppSetup.install checks the default resource marker, installs default
   images when needed, editor themes and predefined properties. LibraryManager.init
   queues the Lib: token scan/listener, loads built-ins synchronously and
   registers the add-on slash command listener. Clean old temp data, disable
   ImageIO disk caching, configure sounds, create AssetTransferManager and
   attach AssetTransferHandler. AssetManager independently creates its
   loader, executors and persistent cache on class initialization
   (`model/AssetManager:69–100`). Backup, autosave and thumbnail managers
   are lazy accessors, not all prerequisites of a parser call.
5. **Frame inside initialize.** `client/ui/MapToolFrame:172–229,348–456`.
   Field initializers include campaign, GM, global, selection and impersonation
   panels. CampaignPanel and GmPanel read native macro arrays, with GM
   visibility in GmPanel. Construct initiative and overlay panels, renderer
   list, texture chooser, status, minimap, command and tool controls, docking
   and listeners. `ui/commandpanel/CommandPanel:77–110,748` owns identities,
   event subscription, smiley rules, popup and ChatProcessor. CommandPanel.commitCommand trims and validates input, balances divs,
   defaults ordinary text to /s and dispatches into MacroManager. Its static block registers slash commands
   on class initialization (`client/macro/MacroManager:85`). JSScriptEngine
   similarly owns static context maps, creating named contexts on demand.
   `events/MapToolEventBus:23` shares one static bus. These class initializers
   are demand-driven. A new panel is not required to construct each registry.
6. **Still inside initialize.** Publish the frame and taskbar flasher,
   setCampaign on the temporary client, construct PlayerZoneListener and
   ZoneLoadedListener, create a basic campaign, disconnect temporary client,
   stop temporary server and startPersonalServer. Update actions, tooltip
   delays and ChatAutoSave with preference listener. The token scan reads
   the campaign when its queued turn runs (`LibraryTokenManager:157–167`).
   Successful local start queues campaign installation before initialize
   returns to its caller.
7. **Queued turns.** `MapTool:1053–1060,1765–1776,1317–1381`.
   Local installation uses the current zone ID if available. The outer
   initializer queues frame visibility and splash disposal, which in turn
   queue postInitialize. Check autosave recovery first. Otherwise try the
   specified campaign or, absent that option, the MRU preference. Loading
   starts a worker. Start autosave, initialize the asset tree, register stat
   sheet and hover listeners, show developer warnings and handle pending
   remote connection intent. These are distinct from personal start.

### Campaign operations

- `model/CampaignFactory:17–30` creates either an empty campaign or one
  with initDefault and ZoneFactory.createZone. ZoneFactory:40–92 uses
  the Grasslands texture (gray fallback), black fog paint, visibility,
  fog, units, vision and grid preferences and zero grid offsets. New campaign action
  (`client/AppActions:1766–1779`) confirms, clears campaign data, creates,
  clears file identity, installs locally, sends setCampaign and flushes images.
- Open (`AppActions:2271–2368`) runs CampaignLoader. In
  `util/PersistenceUtil:523–583,818–838` open PackedFile, check versions,
  deserialize, load assets, optimize zones, clear prior campaign data,
  load game data then embedded add-ons. Import and registration can run
  callbacks **before** the loader's EDT completion. Completion updates images,
  file/MRU and name, sends server setCampaign, installs locally with saved
  zone, restores view, tidies autosave, clears identities and resets panels.
  This loader cannot safely be treated as passive file inspection.
- Install (`MapTool:907–974`) sets the client model, clears renderer,
  initiative and token views, tries requested zone, landing zone then first
  allowed zone, excluding invisible zones for non-GMs. For each zone create
  a renderer, add it to the frame, post ZoneAdded then TokensAdded.
  ZoneRendererFactory attaches pointer overlay. ZoneRenderer:154–181
  binds SelectionModel, ZoneView, view model, scale, painters and repaint
  scheduling. Set current renderer, initiative settings, repositories,
  campaign and GM panels, finally handleCampaignLoadMacroEvent. A model
  reference alone establishes none of those side effects.
- Zone activation has observable network and execution consequences.
  MapToolFrame:1659–1705 posts ZoneLoading for a non-null renderer, flushes
  images, swaps the renderer, and on activation posts ZoneDeactivated for
  a previous zone then ZoneActivated. ZoneViewModel:292–330 requests missing
  assets and waits for images before updating the token tree and posting
  ZoneLoaded. PlayerZoneListener:24–79 changes local and roster loaded flags
  and zone IDs, posts PlayerStatusChanged and sends updatePlayerStatus for
  loading and loaded events. ZoneLoadedListener:34–63 reads the renderer
  and invokes legacy onChangeMap handlers. Keep those effects out of passive
  model installation. A selected map alone does not prove asset readiness.
- Save/Save As (`AppActions:2429–2452`, `PersistenceUtil:363–490`) use
  CampaignSaver and the same native temporary packed file path. Read
  current renderer zone/view, collect and save assets, add-ons and game
  data, write content and versions, close and publish. Save As supplies
  the chosen destination. EXPORT_CAMPAIGN_REPO (`AppActions:237ff`) is
  a separate GM ZIP of zone assets with a compressed index. Neither
  operation belongs in startup or automated shutdown.

### Libraries and script execution

- Resource roots and executable libraries have different owners.
  ADD_RESOURCE_TO_LIBRARY opens AddResourceDialog. Directory roots and
  downloaded resources feed AppSetup.installLibrary and persisted asset
  roots. The add-on dialog imports a file via AddOnLibraryImporter
  (`ui/addon/AddOnLibrariesDialogView:261–270`). LibraryManager:78–81,124–137
  resolves a URL in built-in, add-on, then token order. BuiltInLibraryManager
  registers the MapTool built-in and walks bundled archives, imports,
  wraps, registers and initializes them (47,134–167). ClassPathAddOnLibrary:199
  registers sheets. This differs from full executable add-on initialization.
- Campaign add-ons are reconstructed from archive assets. On a remote
  handshake, import game data first, request advertised assets by MD5
  asynchronously, importFromAsset and reregister on availability.
  LibraryManager:167–178,197–210 publishes registration to the server
  command path when hosting. ClientMessageHandler:486–523 handles later library updates and transfer
  chunks. Desktop AssetTransferHandler verifies the recovered key, caches
  bytes, removes the temporary file and refreshes the frame. Advertisement,
  retrieval, registration and completed initialization are separate facts.
- `model/library/addon/AddOnLibraryManager:74–82` registers then initializes.
  AddOnLibrary:597–696 registers sheets, initializes data, reads the marker,
  replaces the named JS context, runs first-init JS then MTScript when
  needed, clears the marker and runs init JS then MTScript. AddOnLibraryData:196–235
  creates a missing namespace with marker true, or supplies false for an
  existing namespace missing its marker. JS evaluates trusted library
  assets. MTScript calls the native parser on the EDT or queues it off
  the EDT. Nested futures and the off-EDT immediate completed future make
  outer return insufficient evidence of callback completion.

### Sessions, authentication and exit

- Personal (`MapTool:1168–1179,992–1061`) creates a fresh default LocalPlayer
  and personal database via PlayerDatabaseFactory, default policy, null
  config and no UPnP. Hosted (`AppActions:1996–2068`) replaces the old
  session with password-file or default role database, configured policy,
  chosen local role, host config and optional UPnP. Both use startServer.
  Flush transfers, create local pair, server with copied campaign and
  client with original, attach frame activity/completion observers, start
  server then client, open server half, addLocalConnection and enqueue
  install. On client start I/O failure stop the server. Hosting also has
  listener and announcement paths (`server/MapToolServer:395–447`).
  MapToolServer:100–122 calls `net/rptools/clientserver/ConnectionFactory:57–68`.
  A null config selects NilServer for personal use. A configured host
  selects socket or WebRTC transport. The host's own client still uses
  the direct pair.
- `client/MapToolClient:83–144,189–215` uses the local server database
  and no handshake for direct connections. MapToolConnection:56–85
  opens that half and invokes completion callbacks synchronously. Remote
  start attaches a completion handler, opens transport and starts the
  handshake. Remote clients start with a
  local database, empty campaign, policy and ClientHandshake. On success
  transition Started to Connected, start server commands and attach
  ClientMessageHandler. `MapToolServer:246–283` installs routing,
  per-client transfer manager and roster announcements for both. Only
  addRemoteConnection additionally sends the campaign snapshot.
- Remote (`AppActions:2076–2128`, `MapTool:1196–1215`) disconnects,
  stops local server, clears campaign, creates a named LocalPlayer initially
  PLAYER and ConnectionFactory transport, attaches observers and starts
  the client. ServerHandshake:290–367 validates admission and assigns
  the authenticated role. ClientHandshake:333–381 applies role and policy
  then imports data and requests libraries. On the separate campaign
  snapshot ClientMessageHandler:658–666 queues campaign conversion,
  installation and progress overlay removal on the EDT. See ConnectionSuccessfulMsg
  in `src/main/proto/handshake.proto:52`. Use native permissions, broadcasts
  and authoritative readback. Neither a relayed name nor a local command
  completion proves remote authority or application.
- Disconnect action (`AppActions:2188–2211`) retains a hosted campaign,
  otherwise creates a fresh basic one and clears data, closes client,
  posts ServerDisconnected, stops server, returns to personal mode.
  Exit instead runs frame confirmation and optional save, disconnects,
  stops, persists layout, purges autosave, hides, queues disposal and
  exits on windowClosed (`MapToolFrame:2000–2071`).

## Headless paths before Increment 9

References are relative to [the Java module](../src/MapTool.Headless.Java/README.md).
Production puts the [native patch](../src/MapTool.Headless.Java/native-stage-one.patch)
and main classes ahead of the official JAR. The stageOne switch suppresses
the temporary static server/client pair. Native parser and preferences
still have static initialization effects. One process owns a session.

1. NativeAdapter.main reserves stdout for JSON lines, redirects ordinary
   output to stderr, validates mode, configuration and approvals. The
   launcher supplies an isolated data root, headless AWT and stageOne.
2. **Offline** (NativeAdapter:132–185, OfflineBootstrap:34–104) requires
   an empty root. Install in-memory Preferences, build stderr Log4j,
   disable ImageIO caching, then call MapTool.initializeHeadlessApplication.
   This synchronized method checks mode/frame, uses the chat processor as
   its completion check, sets version, registers asset/lib once, calls
   LibraryManager.initPassive, creates default TokenIdentity and installs
   native smiley rules without popup on one processor. Passive discovery
   uses a read-only JAR connection and skips sheet initialization and
   slash listener registration. Partial URL factory installation cannot
   safely be retried in-process.
3. A 30-second bounded worker verifies home and bundled Grass.png, writes
   it only into that root, disables persistent asset cache, seeds and reads
   the native asset, decodes it, calls createBasicCampaign and verifies
   the zone and texture. EDT checks no windows and emits campaign_initialized
   then ready. OfflineLibraryIpc owns explicitly admitted preparation,
   activation and disposal. No automatic personal start, campaign-load
   callbacks or connection. Shutdown or EOF closes owned work and logging.
4. **Personal qualification only.** OfflinePf2eInitializationProbe in
   personal-button mode checks service reuse first. Following reviewed
   campaign/library initialization it starts native personal service on
   the EDT. The patched startServer requires a fresh context, skips flush,
   frame observers and queued reinstall, preserves the native pair,
   identity, server, client and local admission. NativeContext scopes the
   zone. Native dispatch, parser, JS, chat and NativePresentation supply
   the observed output. closeHeadlessPersonalServer closes client then
   stops and clears references in finally blocks. This is distinct from
   ordinary offline IPC.
5. **Connected** (NativeAdapter:268–360) constructs named LocalPlayer,
   socket connection and MapToolClient **before** initializeStageOne.
   That method invokes shared startup before attaching the client,
   reconciles passive tokens and marks passive readiness. Install close
   hook and input reader, start client, apply handshake role/policy,
   NativeGameData and advertised library state. NativeEvents applies
   campaign DTOs on the EDT, clears old chat/activity, advances generation,
   invalidates stale execution, reconciles tokens and signals readiness.
   Verify GM, live connection, Connected state, own GM roster entry and
   zero windows on EDT. Library bytes and datastore readiness remain
   separate. NativeLibraryAssets accepts requested transfers and verifies
   archives. Stop input/authority, close preview and asset work, clear
   transient stores, await cleanup, close client, remove hook and report
   transport state. Actual socket closure requires independent observation.

## Comparison and test map before Increment 9

Types use the requested classification. **1** correct, **2** missing native
initialization, **3** order difference, **4** graphical dependency,
**5** narrow adaptation, **6** duplicate responsibility to review,
**7** reusable unchanged. Coverage denotes historical scope or an
explicit gap. I numbers refer to the [increment index](DEVELOPMENT-DIRECTION-2026-12.md#increment-status).

| Type | Desktop step and method | Headless path | Existing coverage | Missing or differently ordered | UI coupling | Proposed correction |
|---|---|---|---|---|---|---|
| 3 | LaunchInstructions.main, AppUtil.initLogging | OfflineBootstrap.initialize, connected launcher | I8 offline and socket-free smoke | Connected player/client precede shared services, no equivalent offline logging setup there | Startup dialogs | Probe earliest preferences, logging, version and data-root access before constructing remote objects |
| 4 | MapTool static temporary pair | Suppressed | I8 application-only | Intentional absence | Panels require temporary identity | Preserve empty app and explicit session choice |
| 1 | MapTool.main URL handlers | initializeHeadlessApplication | I8, StageOneTests resource stream | Optional audio protocols omitted | Sound controls | Keep shared URL setup and fail closed on partial boot |
| 2,3 | AppSetup.install, AssetManager | OfflineBootstrap.createCampaign | Offline lifecycle Grasslands | Other defaults absent, persistent cache disabled after passive init | Roots update asset tree | Measure first asset access and isolate cache before loading resources |
| 2,5 | AssetTransferManager and AssetTransferHandler | NativeLibraryAssets requested transfers | I6B–E | General client manager absent, personal flush skipped | Completion calls frame.refresh | Test isolated native completion first, preserve bounded request and verification rules |
| 5 | LibraryManager.init and token listener | initPassive and reconcilePassiveTokens | StageOneTests, I8 | Deliberate passive sheet and slash exclusions | Sheets and panel listeners | Keep passive by default, bind active listeners only for authorized lifecycle |
| 1,5 | CommandPanel, ChatProcessor, MessageUtil | TokenIdentity, shared processor, NativePresentation | I7C, I8 SAY and translation | No desktop history or interactive impersonation | Popup, widget, focus | Preserve native formatting and routing, supply interaction separately |
| 7 | MacroManager, MapToolLineParser, JSScriptEngine | Native registries, NativeMacroDiscovery | I1–3, I5, I8 | No general activation grant | Macro panels read arrays | Reuse registries and dispatch, defer new buttons |
| 4 | initJavaFX, AppMenuBar, MapToolFrame, postInitialize | No frame or GUI startup | I8 zero windows | No splash, MRU, autosave or update checks | Desktop only | Keep absent, expose approved native operations individually |
| 7 | CampaignFactory.createBasicCampaign | OfflineBootstrap worker | Offline lifecycle, I8 | Only default map qualified | None in factory with seeded asset | Reuse unchanged |
| 2,5 | setCampaign, event bus, ZoneRendererFactory | NativeEvents, scoped NativeContext and native selection | StageOneTests selection, I7B | No shared landing/visibility, repository and event-install sequence | Renderer, initiative panel | Isolate allowed zone resolution and event order, test hidden zones and replacement without callbacks |
| 4,5 | CampaignLoader, CampaignSaver, EXPORT_CAMPAIGN_REPO | Restricted fixtures only, no general IPC | No windowless round trip qualified | Loader has active imports, save reads frame | Chooser, current view, warnings | Separate explicit open/save/export scopes, preserve native persistence |
| 5 | AddOnLibraryImporter, registerLibrary, initialize | OfflineLibraryPreparation, controlled registration, ConnectedNamespaceSetup | I5, I6C–E | Partial connected effects only | Sheet registration, deferred EDT dispatch | Keep separate registration, callback and readback results |
| 6 | Asset transfer and registration progression | Private transfer tracking and controlled continuation | I6, accepted host readback | Potential overlap with native manager, no proven redundant checks | Frame refresh | Compare ownership and failure behavior before retiring any duplicate step |
| 5 | startPersonalServer, startServer | EDT personal probe only | I7C, I8 | No normal personal IPC or hosted startup | Status observers, reinstall | Keep fresh personal boundary, qualify separately from hosted mode |
| 7 | ConnectionFactory, ClientHandshake, MapToolClient | Native remote client plus NativeEvents | Socket-free smoke, F15 and connected fixtures | Production GM readiness only | Toolbar and roster panels | Keep authenticated role and independent reconciliation |
| 5 | disconnect, stopServer, frame.close | Adapter cleanup and personal finally | I8, production lifecycle | No desktop fallback session | Save and layout prompts | Preserve bounded disposal, independently verify exit and TCP when applicable |

## Reuse and next application boundary

Headless owns native operation and lifecycle. Keep the existing
[protocol](PROTOCOL.md) as the addressable interface. Bind a name to a
native operation with its required session, authority and target, report
observable completion separately from queued work. Keep model updates
independent of requests. Retain the C# host's discovery, validation,
approval and credential boundary in MapTool MCP (`NativeHeadlessArtifact`,
`NativeConsole`, `NativeMcpServer`, `NativeMcpMacroDiscovery`,
`NativeMcpMacroDiscoveryTests`, `Test-McpHeadlessDiscovery.py` and
`artifacts/increment-3`). Its legacy protocol library and in-tree Java
adapter are separate. The clean Standalone checkout at `e37818c` retains
the explicit production resolver, Start-NativeProduction, ReviewedTestSources
and checkout-independent test support. Headless already carries those
patterns. There is no dependency on either sibling for the Gradle build.

Preserve the [offline and connected evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md),
[production checks](PRODUCTION-VALIDATION.md) and [test recipes](TESTING.md).
In particular, I8's first protected-write stop is in
`artifacts/increment-8/compendium`. The successful rerun is in
`readonly-startup` with application_ready, button_result, exported
Compendium HTML, personal/native disposal and process records.
The 300 × 600 frame and SAY establish that specific workflow. I6E stopped
at the JSON object. F15 peer admission does not imply remote execution.

**Proposed lifecycle.** Isolate process and diagnostics → initialize common
services once → choose disconnected model, personal, hosted or remote
session → install or replace model with explicit zone and authority →
prepare libraries and separately authorize activation → serve requests and
events → drain and dispose. Preserve the native ordering inside each
operation, including the active imports in a desktop file load. Reconcile
remote state after authentication. Never silently create a personal session
when the consumer requested a disconnected model.

## Increment 9 shared application startup

1. Validate mode, options and launch settings. Application and offline
   startup require an empty caller-owned data root. Redirect ordinary
   output to stderr and keep stdout reserved for JSON lines.
2. Install the existing in-memory Preferences factory, configure native
   Log4j on stderr and disable ImageIO disk caching. The guard caught a
   cache permission check when this last step ran inside the MapTool
   initializer. MapTool's static AppPreferences had already loaded an
   AppStyle border through ImageIO. Set the policy before loading MapTool.
3. The native MapTool facade reads its client ID from its application
   home and initializes static preferences and the parser. The existing
   stageOne guard skips the desktop temporary GM, client, server and
   campaign. Native AppUtil continues to resolve directories.
4. Use MapTool.initializeHeadlessApplication to set the selected version
   and register native asset and library URL handlers. Use
   AssetManager.setUsePersistentCache(false) before LibraryManager.initPassive.
   The existing asset manager keeps native in-memory lookup and image
   loading. The native cache directory can exist without cached asset files.
5. Reuse passive bundled library discovery, the native TokenIdentity,
   ChatProcessor and the native smiley rule group without the Swing popup.
   MapTool retains one processor as the completion marker for the JVM.
   The pinned passive library implementation already avoids the built-in
   archive write-permission check and desktop sheet and slash listeners.
   The regression exercises the native parser, library lookup and chat
   behavior with the existing adaptation selected once. An alternate
   stock discovery trial would need a separate JVM because the current
   overlay and URL factory are process-wide. No fallback is retried.
6. The adapter selects the next lifecycle. Application mode sends ready
   and waits for status, shutdown or EOF. Offline mode starts its existing
   campaign worker only after initialization. Connected mode constructs the
   native player, transport and client only after initialization, then uses
   the existing native attach, start, handshake and cleanup. The historical
   StageOne observer uses the same startup order. Test fixtures that inject
   a prebuilt client keep their existing explicit boot path.

The application mode reuses the existing response envelopes and shutdown
acknowledgment. Native Log4j is closed after acknowledgment or EOF and
the adapter exits. The guarded packaged IPC test checks class order,
readiness, continued status responses, rejected session operations and
exit with no campaign, player, server, window, command panel or script
engine initialized. Separate checks cover native rendering prerequisites
through the default texture, bundled resource reads and existing
synthetic campaign handling. The guard also stops the connected adapter
before the socket opens. Its JVM trace checks that the chat processor is
initialized before the native player, transport factory, client and
campaign. The historical StageOne observer passed the same ordering check
in a separate guarded process. See the [validation tasks](GRADLE.md#validation).

A windowless preflight seam for preferences, image policy and resource
startup could be suitable upstream. The current Headless preference
factory, cache policy and IPC belong to the Headless runtime. General
asset-transfer initialization, resource installation beyond the default
fixture, active library and zone listeners, and desktop-compatible open,
install and save are separate parity gaps. JavaFX, menus, panels, popups,
MRU and autosave remain outside this boot. Native JavaScript contexts
remain demand-driven.

## Increment 10 detached campaign installation

On the Increment 9 runtime, an EDT call to MapTool.setCampaign with a
prepared native campaign failed at MapToolClient.setCampaign because no
client existed. The pinned desktop client setter stores the supplied
object. MapTool then resolves the initial map, constructs renderers,
posts ZoneAdded and TokensAdded, refreshes the frame, and dispatches
the campaign-load callback. The detached path attaches the same native
Campaign object directly to the MapTool facade on the EDT. It shares the
desktop requested map, landing map and first accessible map precedence.
With no player role to consult, the detached path uses the visible-map
rule. An entirely hidden or empty model can have no current zone.

The original scope in NativeContext still takes precedence for reviewed
offline macro invocation. Detached installation binds the existing
NativeSelection to the chosen native Zone. Replacement drops old
selection models and clears campaign datastore contents through the
native no-relay memory store. It reconciles Lib: token references from
the installed native model through LibraryManager and its existing passive
token path. Built-in registrations and application services stay in
place. Asset references remain data in the model. The operation imports
no archive, registers no add-on and fetches no missing resource. The
default texture is verified and shared across repeated default campaigns.
Decoded images referenced only by the previous campaign are dropped
from the active cache with ImageManager.flushImage. MapTool may still
reuse a softly referenced image. Shared source assets stay in the
application cache. The path leaves no per-campaign subscriptions.

After binding the model and passive references, the desktop ZoneAdded and
TokensAdded events announce its zones and token inventories on the native
bus. Renderer setup, frame refresh, zone loading, player status broadcasts
and onCampaignLoad dispatch are absent from this path. The native campaign
properties, macro tables, map data, tokens and initiative remain part of
the model. Application-only startup still waits for an explicit request.
The IPC lets a caller create a native default campaign, replace it using
the active campaign ID, and inspect its campaign and maps. Native DTO
installation is exercised in the compatibility fixture. Campaign-file
open, save and archive provisioning are separate operations.

Desktop New clears campaign resources through CampaignManager before
calling CampaignFactory.createBasicCampaign and installing. Desktop Open
uses PersistenceUtil.loadCampaign, whose packed-file loader restores
assets, optimizes zones, clears prior campaign data, restores the
datastore and actively registers add-ons before the EDT installation.
CampaignManager also clears overlays, script contexts, user functions and
aliases. Detached creation has no such active contexts. Reusing the full
desktop clear or load method here would introduce unrelated graphical and
activation effects. A shared, presentation-free installation seam is a
candidate for an upstream change. See the [IPC contract](PROTOCOL.md#explicit-application-mode)
and [Gradle validation tasks](GRADLE.md#validation).

## Increment 11 campaign-bound library preparation

Desktop packed-file open reads its persisted add-on list, extracts assets,
puts missing assets into AssetManager, then calls AddOnLibraryImporter.importFromAsset
and LibraryManager.registerAddOnLibrary. The remote handshake and later
library-update handler obtain advertised assets via
AssetManager.getAssetAsynchronously and reregister them upon arrival.
Missing or invalid data fail during retrieval or import. Registration
starts the library lifecycle, so replaying those desktop entry points
would couple preparation to activation.

The Increment 10 runtime successfully prepared a synthetic reviewed
archive in a disposable probe using OfflineLibraryPreparation directly.
This uses the existing bounded archive verification, native
AddOnLibraryImporter.importFromFile and campaign-owned native Asset
lookup. The MapTool importFromAsset convenience method stages another
temporary file until JVM exit. The existing Headless path verifies one
owned staging file and removes it immediately after native import.
It verifies native namespace, version and content key, checks the scoped
archive asset against the authorized SHA-256, and catalogs stored macro
names without dispatch. The detached IPC discovers native built-ins and
Lib: token references through LibraryManager and lists the launch-admitted
archive separately. No remote advertisement exists in a newly created
detached campaign.

The detached controller reuses one preparation worker. Replacement
invalidates the old preparation on the EDT at successful installation.
The preparation's existing EDT publication check rejects revoked work.
The IPC completion separately verifies that the same preparation object
still belongs to the active campaign. This also covers publication that
completed just before replacement but whose reply is still queued.
Successful replacement leaves shared built-ins and application services
available for a new explicit request. Both shutdown paths close the
private asset scope and drain pending work. The pinned native overlay and
56 upstream inputs are unchanged. See the [focused tests](GRADLE.md#validation).

## Increment 12 native registration and disposal

The pinned desktop LibraryManager.registerAddOnLibrary calls the native
AddOnLibraryManager.registerLibrary path. It inserts the namespace,
calls AddOnLibrary.initialize and posts AddOnsAdded. Native initialization
registers sheets, makes the add-on datastore namespace, inspects the
first-initialization flag, creates the named trusted Graal context, and
dispatches any declared onFirstInit and onInit scripts. Declared
MTScript callbacks use a native MapToolVariableResolver. Linked JavaScript
evaluation and registered functions belong to script execution and
are observable separately from the stored MTScript definitions indexed
at import. The native reregister path first deregisters the namespace.

A disposable callback-free probe called ordinary registration on the
Increment 11 adapter. It reported success and exposed the namespace.
Readback found no add-on context and a true internal:needsInit flag.
The pinned method leaves nested futures unawaited, and the standard
datastore proxy attempts to send namespace and property updates through
MapTool.serverCommand. A detached application has no native server command.

The new bounded path reuses LibraryManager.registerControlledAddOnLibrary,
the native namespace insertion and event, and the existing awaited
data and context sequence. It substitutes the existing native
OfflineMemoryDataStore for this exact prepared object. It verifies
there are no callback declarations, legacy handlers, sheets or slash
commands before insertion. In the qualified archive, native setup
created the scoped namespace, cleared the first-initialization flag and
created its add-on context. No script dispatch was inherent for this
fixture. Native discovery returned its stored public MTScript and
unchanged JavaScript function registrations. The existing resolver
binding remained in place because registration did not enter a callback.

Desktop deregistration removes the registry entry and calls
AddOnLibrary.cleanup, which removes the named context from MapTool's
registry. The detached owner also closes that exact Graal context and
releases its private data and prepared assets. Other runtime services
and datastore namespaces remain in place. The adapter rejects a
campaign replacement while the native future is unsettled, then
disposes the old registration before a later replacement installs.
Shutdown suppresses late replies and waits for bounded native completion
before disposing. The 56 pinned source inputs are unchanged.
See the [registration contract](PROTOCOL.md#explicit-native-registration-in-application-mode).

## Increment 13 native initialization callback and linked resource

In MapTool 1.18.9, `AddOnLibraryManager.registerLibrary` inserts the
`AddOnLibrary`, calls `initialize` and posts `AddOnsAdded`. Initialization
registers stat sheets, starts native datastore initialization, reads
`internal:needsInit` and creates the trusted add-on Graal context. When
first initialization is required it dispatches declared JavaScript and
then MTScript, clears the flag, and dispatches `onInit` in the same
language order. Stock registration leaves nested datastore futures
unobserved. Stock `callMTSFunction` runs inline on the EDT and otherwise
queues the work with `invokeLater` while returning an already-completed
future. Stock `runJS` joins its resource and evaluation chain.

The detached path uses the existing `registerControlledAddOnLibrary`
future to await initialization and publish `AddOnsAdded` after it
settles successfully. The callback runs on the EDT through native
`callMTSFunction`, which creates the `MapToolVariableResolver` and
calls the parser. The first detached attempt reached macro context
construction and failed reading tooltip preferences from the absent
client. The reviewed callback uses the existing offline tooltip
preference path for that presentation setting.

Both reviewed variants carry the namespace `org.headless.linkedinit`,
version `1.0.0`, an MTScript `onFirstInit` named `start` and one linked
`lib://org.headless.linkedinit/calculate.js` asset. Preparation checks the
whole launch digest and exact per-entry source identities. Native
`js.evalURI` resolves the URI through `LibraryManager` and the prepared
library's scoped resources. The adapter verifies the actual native asset
key and source, then selects the already-created add-on context.
Stock `evalScript` selects from general contexts, so this reviewed path
calls native `evalAddOnScript`. The native resolver binding surrounds
evaluation and restores the prior resolver and Graal context tracking.
The success variant reads seed 41 through the native resolver and
produces one verified native datastore property, LONG `result = 42`,
under the same registration and campaign. The internal initialization
flag is native lifecycle metadata outside this callback result.

The failure variant reads the same seed and then throws
`reviewed-linked-failure` in Graal. The native bridge retains the guest
exception as the parser failure's cause. Failure diagnostics record the
guest type and reviewed marker after resolver restoration. Native removal
and context disposal release the failed registration, its datastore and
its prepared assets. The successful registration uses the same disposal
when its campaign is replaced. The pending completion fence rejects
replacement while the callback lifecycle is unsettled. The test holds
completion at the EDT publication boundary and verifies status stays
available, then replaces the campaign after the old registration settles.

Increment 13 qualified these exact inert variants.
[Increment 14](#increment-14-native-oninit-and-repeated-initialization)
adds MTScript `onInit`. [Increment 15](#increment-15-native-javascript-initialization-events)
adds one direct JavaScript declaration. Deferred script effects and
framework callbacks remain separate work. See the
[protocol contract](PROTOCOL.md#explicit-native-registration-in-application-mode)
and [Gradle validation](GRADLE.md#increment-13-validation).

## Increment 14 native onInit and repeated initialization

The pinned `AddOnLibraryManager.registerLibrary` uses
`computeIfAbsent` for the namespace. It rejects a different object
already occupying that namespace. Calling it again with the same object
still invokes `AddOnLibrary.initialize` and posts `AddOnsAdded`.
`LibraryManager.reregisterAddOnLibrary` instead calls native
deregistration before registration. Native deregistration calls
`AddOnLibrary.cleanup` and removes its Graal context from the registry.
Neither the deregistration path nor cleanup clears the native datastore
namespace. Both paths and their bytecode were checked against the pinned
1.18.9 source and release JAR.

Native datastore initialization sets `internal:needsInit` to true for a
new namespace. An existing namespace with a missing flag receives false;
an existing flag keeps its value. Initialization reads that flag, removes
any existing add-on context, then creates a trusted context. When the
flag is true it dispatches the declared `onFirstInit` handlers
(JavaScript followed by MTScript) and clears the flag after first
initialization. It then dispatches the declared `onInit` handlers in the
same language order, whether or not first initialization was required.
Stock registration can return before the nested initialization futures
settle. The controlled path awaits each phase and invokes the original
MTScript dispatcher on the EDT, where it runs inline. Callback entry,
native return, resolver restoration and datastore readback are verified
before reporting registration completion.

The `org.headless.repeatedinit` 1.0.0 fixture uses two MTScript callbacks.
The native datastore receives LONG `first = 7` during `onFirstInit`.
After MapTool clears `internal:needsInit`, `onInit` reads `first` and
the previous `runs` through native library property lookup. The reviewed
linked `calculate.js` reads those parser variables in the registration's
trusted Graal context and returns the next count. The adapter confirms
the owning datastore contains LONG `runs = 1` on initial registration.

An explicit, identity-bound `reregister_prepared_library` uses the same
native remove and register sequence as desktop re-registration. It
closes the exact removed Graal context and reuses the admitted library,
its private assets and its datastore in the same campaign. Native
registration creates a distinct context. The existing false flag skips
`onFirstInit` and the new `onInit` stores LONG `runs = 2`. The ordinary
Headless `register_prepared_library` request remains idempotent and
returns the active registration result. Campaign replacement disposes
the old registration and datastore. In the same JVM, the second campaign
starts at `first = 7` and `runs = 1` after both callbacks complete.

The reviewed failure variant enters `onInit` with the first callback
complete and throws `reviewed-on-init-failure` from the linked resource
before storing a count. Diagnostics preserve the Graal guest exception
and report the confirmed LONG `first = 7` before teardown, with no
`runs` property. Resolver and Graal context state are restored. The
detached owner then removes the failed registration, closes its context
and releases its datastore and assets. This follows the existing
detached failure disposal contract. Desktop deregistration itself does
not clear desktop datastore state.

See the [registration contract](PROTOCOL.md#explicit-native-registration-in-application-mode)
and [Gradle validation](GRADLE.md#increment-14-validation).

## Increment 15 native JavaScript initialization events

The pinned `AddOnLibraryImporter` parses `events.json` into
`AddOnLibraryEventsDto`. Each event can declare `name`, `js` and `mts`.
`AddOnLibrary` builds separate JavaScript and MTScript handler maps
from the same declaration. Stock initialization looks up JavaScript
before MTScript for each event. It runs `onFirstInit` only while
`internal:needsInit` is true and then clears that flag before `onInit`.
These dispatch calls were checked against the pinned 1.18.9 source and
production JAR bytecode.

Stock `runJS` resolves a path relative to the library's content
directory with `AddOnLibrary.readFile` and awaits its evaluation. The
method itself uses a continuation without an explicit EDT executor.
It calls `JSScriptEngine.evalScript` with the add-on context name, but
that entry point looks in the general context registry. The existing
controlled dispatch awaits the resource, evaluates on the EDT through
`evalAddOnScript` in the already-registered trusted add-on context, and
waits for successful JavaScript return before dispatching MTScript.

The reviewed `org.headless.jsinit` 1.0.0 variants declare one JavaScript
event, `onInit` linked to `public/init.js`. This is an archive-relative
link in the native event declaration. The native read returns the
private prepared asset; the owner checks the path, source hash and
native asset key before execution. The fixture also declares MTScript
`onFirstInit` and `onInit`. Preparation and native registration check
the exact reviewed contents and event inventory.

The first guarded attempt reached Graal after the MTScript first
callback and resolved the event asset. Native `MTScript.evalMacro`
then failed because the direct JavaScript event had no active macro
resolver. The fixture uses the existing native resolver binding with
a fresh `MapToolVariableResolver` for that event. The bridge also needs
macro provenance for a parser call originating directly in JavaScript.
The scoped adapter supplies the native library location for the two
reviewed datastore expressions. Native parsing, datastore access,
and Graal execution remain in MapTool. Cleanup restores the previous
resolver, Graal context stack and parser context.

First registration records MTScript `onFirstInit`, JavaScript
`onInit`, then MTScript `onInit`. Their native LONG properties are
`first = 7`, `script = 1`, and `seen = 1`. JavaScript reads the
prior counter through the native parser and writes its increment.
The MTScript `onInit` reads that committed JavaScript value. An
idempotent duplicate leaves those results in place. Explicit
re-registration retains the scoped datastore, closes the old Graal
context and creates a new one. It runs only the JavaScript and MTScript
`onInit` handlers and advances `script` and `seen` to 2. The success
probe holds completion while a competing campaign replacement is
rejected. Campaign B subsequently gets a new registration, writes both
counts as 1 and never receives the old campaign's completion.

The reviewed failure variant throws `reviewed-js-init-failure` as a
native Graal guest exception after resolving through the same context
and resolver. The error reports the confirmed first-callback write.
The JavaScript event makes no datastore write, and its failure
prevents the following MTScript `onInit` from entering. The owner
restores the resolver and releases the native registration, context,
datastore and assets while preserving application services. The tests
check the general context registry and seeded resolver for leakage.

See the [registration contract](PROTOCOL.md#explicit-native-registration-in-application-mode)
and [Gradle validation](GRADLE.md#increment-15-validation).

## Increment 16 native JavaScript onFirstInit and failure semantics

The pinned desktop `AddOnLibrary.initialize` reads the
first-initialization condition from the native datastore. Its continuation
creates the trusted add-on context and dispatches JavaScript `onFirstInit` before
MTScript `onFirstInit`. After JavaScript evaluation returns and the
MTScript dispatch future completes, it writes and awaits
`internal:needsInit = false`. JavaScript `onInit` then precedes
MTScript `onInit`. Source and release JAR bytecode both place the flag
write between the dispatch groups. Stock registration does not await the
nested initialization continuations. Off the EDT, stock MTScript dispatch
queues its body and returns a completed future. Controlled detached
registration runs the handler on the EDT so the flag follows its actual
return. A JavaScript guest exception aborts the inner sequence at its
point of failure.

The reviewed `org.headless.jsfirstinit` 1.0.0 fixtures declare all four
handlers in `events.json`. Both JavaScript declarations reference the
same private native `public/init.js` asset linked by the event
inventory. The existing controlled registration resolves it through
native `readFile`, verifies its path and asset identity, and evaluates
on the EDT in MapTool's registered trusted Graal context with the
scoped native resolver. No dispatch or startup changes were needed.
The adapter observes the native flag at callback entry and again as
the callback scope exits, records native return and verifies
datastore effects through native readback.

On a fresh successful registration, JavaScript `onFirstInit` writes
LONG `jsFirst = 11` and MTScript `onFirstInit` reads it and writes
LONG `mtsFirst = 12`. The flag stays true through both first handlers.
Both ordinary handlers see it false. JavaScript `onInit` writes
LONG `jsInit = 1`, and the following MTScript handler reads it and
writes LONG `mtsInit = 1`. Explicit re-registration retains the
first properties, recreates the Graal context and runs only the two
ordinary callbacks, advancing both counts to 2.

The failure fixture throws `reviewed-js-first-init-failure` from
Graal before its first datastore write. At callback exit and before
teardown, the flag is still true and no fixture properties exist.
MTScript `onFirstInit` cannot precede this failure under the native
ordering. The failed future also prevents both `onInit` handlers
from entering. The detached adapter preserves the guest exception,
restores resolver and context state, and removes the failed
registration, closing its context and releasing its private
datastore and prepared assets.

On desktop, explicit re-registration removes the old namespace
entry and registers again, so initialization consults the native
datastore flag that survived removal. Desktop registry removal
does not clear that datastore. Headless already disposes the
failed fixture and its private datastore, so an explicit
re-registration after this failure has no prepared record. A
fresh authorized preparation and registration in the same campaign
runs first initialization again. It reproduces the deliberate
failure with a fresh context and empty fixture datastore. In the
failure scenario Campaign B independently reaches the same first
event with the same failing archive. In the success scenario B runs
all four handlers with its own datastore and counts of 1. Each
scenario remains in its original JVM and preserves shared services.

See the [registration contract](PROTOCOL.md#explicit-native-registration-in-application-mode)
and [Gradle validation](GRADLE.md#increment-16-validation).

## Increment 17 partial native initialization and recovery

The pinned source and MapTool 1.18.9 JAR dispatch JavaScript
`onFirstInit`, MTScript `onFirstInit`, the native flag update,
JavaScript `onInit`, and MTScript `onInit` in that order. Desktop
`AddOnLibraryData.setData` delegates each write to the datastore.
Its client-update proxy applies the local write before notifying
clients. The initialization chain has no transaction or compensating
write around the callbacks. Desktop native registration inserts
the namespace before initialization and does not await the nested
futures. Its deregistration cleans up native library and context
registration without clearing the desktop datastore namespace.

The controlled detached path uses the same native callback
dispatcher and the existing registration-owned `MemoryDataStore`.
It submits and awaits each approved callback write and reads back
the native value separately. The detached datastore has no outgoing
client-update message. IPC reports write submission, successful
future completion and the confirmed LONG readback separately for
this fixture. The final datastore snapshot is independently read
again from that same registration before failed-owner teardown.

The exact reviewed `org.headless.jspartialinit` 1.0.0 archive
declares all four handlers and uses the native `public/init.js`
asset for the two JavaScript handlers. A predicate installed only
by the guarded test supervisor makes the first final MTScript
`onInit` execute a failing native `assert` before its write.
The same archive and launch authorization are used on fresh
preparation after failure. The fixture's later assertion passes
because the guard consumes the failure once. The production
adapter neither supplies the predicate nor retries initialization.

| Native boundary | Observed state before teardown |
|---|---|
| JavaScript `onFirstInit` returns | LONG `jsFirst = 11`, flag true |
| MTScript `onFirstInit` returns | LONG `mtsFirst = 12`, flag true |
| JavaScript `onInit` returns | LONG `jsInit = 1`, flag false |
| MTScript `onInit` fails | Native `AssertFunctionException`, flag false, all three earlier properties still present and `mtsInit` absent |

The error reports `partially_initialized` and the exact campaign
and library identity. It records that MapTool still owned the
library and its context at readback, then separately reports
`registrationState: disposed` after verified cleanup. The failed
handler is last in the initialization chain. It submits no write
and the controlled path never posts successful `AddOnsAdded` for
the failed attempt. The original assertion type and reviewed marker
are preserved. While completion is pending, the preparation list
reports `registering` and a competing campaign replacement is
rejected.

The three writes survive the callback failure up to teardown.
Detached owner disposal uses native deregistration, closes its
Graal context, and releases its private datastore and prepared
assets. This releases owned memory independently of native write
semantics. Resolver, parser and Graal context state are restored,
and bundled libraries and shared services remain available.

Once disposal is confirmed, direct register and re-register
requests report `library_not_prepared`. A fresh preparation and
registration of the same archive in campaign A produces a different
native library, datastore and context. All callbacks then complete
and the native initialization result reports `initialized` with
the first three values and LONG `mtsInit = 1`. A successful
re-registration recreates the context and advances both ordinary
counts to 2. Campaign B installs in the same JVM and initializes
independently with both ordinary counts at 1. A request with A's
old campaign identity is rejected.

See the [registration contract](PROTOCOL.md#explicit-native-registration-in-application-mode)
and [Gradle validation](GRADLE.md#increment-17-validation).

## Increment 18 partial first-initialization failure

The pinned MapTool 1.18.9 source and release bytecode place the native
flag update after the JavaScript and MTScript `onFirstInit` dispatches.
In the controlled detached path both handlers execute on the EDT and
the chain waits for successful return from each. A native MTScript
error completes the first group exceptionally, so the flag update
and both `onInit` handlers stay unentered. Native datastore writes
completed before the error remain readable before detached teardown.

The reviewed `org.headless.jspartialfirstinit` 1.0.0 archive uses the
same native `public/init.js` resource for both JavaScript phases.
The guarded supervisor selects a single failing native `assert` in
MTScript `onFirstInit`. The production fixture admission and dispatcher
are shared with the existing reviewed first-init and partial-init
paths. The supervisor verifies that the assertion predicate runs on
the EDT and reads the native store before returning the failing value.

| Native boundary | Observed result |
|---|---|
| JavaScript `onFirstInit` | Enters and returns with `needsInit=true`. The submitted local write completes and native readback confirms LONG `jsFirst = 11`. |
| MTScript `onFirstInit` | Enters with `needsInit=true` and fails with native `AssertFunctionException` carrying `reviewed-partial-first-init-failure`. No `mtsFirst` write is submitted. |
| Flag update and both `onInit` handlers | No flag update and no callback entries. Native readback shows `needsInit=true` and no `jsInit` or `mtsInit` properties. |

Detached writes use the owned native memory store and emit no datastore
network message. The pre-teardown error snapshot identifies the campaign,
namespace, archive, callback completion states, confirmed LONG value and
native flag. It reports `partially_initialized` while the native library
and context are still owned. IPC reports `disposed` separately after
native deregistration, resolver and parser restoration, Graal context
closure, and release of the datastore and prepared assets. The guard
also checks that an unrelated native LONG sentinel is unchanged at
each disposal.

Fresh preparation of the same digest-pinned archive succeeds in
Campaign A after the one-shot assertion failure. A different native
library, datastore and context run both first handlers with the flag
true. MapTool clears the flag before both ordinary handlers, whose
LONG counts start at 1. Explicit re-registration retains the first
writes and advances both ordinary counts to 2. Campaign B initializes
independently in the same JVM and starts both ordinary counts at 1.
An old campaign identity cannot publish into B.

### Native EDT serialization and lifecycle ownership

**Which operations use the EDT.** Desktop `MapTool.setCampaign` changes
the client campaign and Swing renderers and panels. Swing new-campaign
actions, `CampaignLoader.done`, and the network `SetCampaignMsg` handler
publish on the EDT. Native `AddOnLibrary.callMTSFunction` runs inline
on the EDT or queues work there from a different thread. In the queued
case its returned future is already complete. Stock JavaScript
initialization chains directly from asynchronous `readFile` without
an EDT executor. Graal execution and ZIP or asset I/O have no intrinsic
Swing affinity. The controlled detached path confines the shared parser,
resolver binding and Graal context ownership to the EDT, where it can
observe actual callback return.

**What desktop protects.** The desktop Swing import flow and JavaFX
controller's Swing handoff order desktop dialog actions and confirm
namespace replacement. `AppState.backgroundTaskLock` coordinates
campaign file load, save and autosave. It does not cover general library
initialization. `CampaignLoader.doInBackground` calls
`PersistenceUtil.loadCampaign`, which clears old campaign data and
registers archive libraries on the worker before `done` publishes the
campaign. `ClientMessageHandler` and `ClientHandshake` can register
libraries from asset callbacks; a cache hit can invoke the callback
from the asset-loader pool. Native `AddOnLibraryManager` uses
`ConcurrentHashMap.computeIfAbsent` to prevent a different object
occupying the same namespace. Native removal, remove-and-register,
campaign clearing, and the initialization futures do not share a
lifecycle lock or campaign-generation check.

**Where Headless matches and adds protection.** `NativeAdapter` prepares
the default campaign on its command thread and installs it on the EDT.
Its library IPC requests execute on the same EDT. Archive preparation
and native resource I/O can run off-thread. Publication, namespace and
context acquisition, callbacks, settlement, disposal and campaign
replacement run on the EDT. The detached registration verifies the
exact campaign, library object and context as it advances. Shutdown
normally waits for registration settlement off the EDT before invoking
disposal on the EDT. Headless reuses the native namespace collision
check. Its pending registration guard covers the intervals between
EDT turns, when native insertion may already have happened but the
callback or settlement future is still outstanding. Its preparation
guard instead protects the worker slot and checks preparation ownership
when the worker result returns after a possible campaign replacement.

The guarded session holds settlement after the native assertion has
failed. Status and the `registering` snapshot remain readable. Competing
register, re-register, dispose and campaign replacement requests all
get `registration_in_progress`. After settlement, cleanup and fresh
preparation proceed on the EDT. The guards cover different resources
from the native namespace map and desktop file lock, so both remain.
This increment adds no production lock. The desktop comparison is
based on pinned source and bytecode; the contention probe exercises the
detached IPC path.

See the [registration contract](PROTOCOL.md#explicit-native-registration-in-application-mode)
and [Gradle validation](GRADLE.md#increment-18-validation).

## Increment 19 shutdown during native resource loading

### Pinned desktop paths

MapTool 1.18.9 desktop window closing can prompt for a save. The
`MapToolFrame.close` path disconnects the client, stops the server,
saves layout, purges autosave files and queues window disposal;
`windowClosed` exits the JVM. `MapToolClient.close` stops session
commands, closes the connection and cancels its heartbeat. The pinned
paths do not await add-on initialization futures or globally cancel
asset-loader work. This was inspected in pinned source and JAR
bytecode. Desktop window closing and network sessions were outside the
guarded test.

Native `AddOnLibrary.readFile` looks up the archive-relative path and
requests its asset inside a `CompletableFuture.supplyAsync`. Stock
`runJS` joins its resource and evaluation continuation. That join
does not make the outer desktop registration wait for the nested
initialization futures. Native deregistration removes the namespace,
calls `AddOnLibrary.cleanup` to remove the named add-on context from
the registry and publishes `AddOnsRemoved`. The detached owner also
closes the exact Graal context and clears the owned native memory store.

### Detached resource and ownership boundary

The guarded cases reuse the Increment 16 success archive for
`org.headless.jsfirstinit` 1.0.0. Both direct JavaScript callbacks
load the same reviewed `public/init.js` asset. The supervisor wraps
the scoped lookup for that asset after native namespace insertion
and before callback dispatch. It holds the first real `readFile`
lookup on its worker with a bounded latch. The original native lookup
and callback continuation are used on release. No test code invokes
the callbacks directly.

An explicit `shutdown` acknowledges admission and leaves the input
loop. EOF on the owned control stream also ends the loop, without
a shutdown acknowledgement. In both cases `CampaignLibraryIpc.close`
marks IPC closed in an EDT turn. The supervisor releases the lookup
after that turn. The command thread waits outside the EDT for the
owned registration future, with the existing 15-second deadline. Campaign, library, Graal context and
datastore ownership remain valid throughout that drain. The close
flag prevents sending pending registration replies. It does not
cancel a callback that the owning registration must still complete.

With a successful lookup, both JavaScript callbacks entered on the
EDT during the drain, followed by their existing MTScript handlers.
Native datastore readback at removal confirmed the reviewed effects
and a cleared first-init flag. MapTool posted its native
`AddOnsAdded` before removal, within the same owned lifetime. IPC sent
no registration reply after shutdown admission. With an injected
lookup exception, the callback chain never entered. The flag stayed
true, no fixture property was written, and `AddOnsAdded` was absent.
The shutdown path reports the native exception type to diagnostics
when the normally typed failure reply is suppressed and no callback
entered. Callback failures retain their existing bounded diagnostics.

### Settlement and disposal

The second shutdown request queued behind the first was left unread.
It produced no acknowledgement and did not repeat disposal. Separate
cases cover completed JavaScript callbacks with only registration
settlement held, and shutdown after the regular registration reply.

The owner survives until the pending native work settles. Native
deregistration then removes the namespace and context registry entry;
the Headless owner closes the Graal context, restores or verifies the
prior resolver state, and releases the private datastore and scoped
assets. The campaign is cleared on the EDT afterward. The preparation
worker is shut down and joined, and the application logging scope
closes on exit from the existing entry point. Guarded traces verify
one removal, closed context, absent scoped assets, cleared datastore,
campaign release, no preparation worker at exit, and process exit
code 0. No callback lookup used a disposed owner. JVM exit is through
the existing `System.exit`; these checks concern owned work and
resources before process exit.

The existing preparation and registration suites also exercise shutdown
with archive publication held, stale archive completion after campaign
replacement, and shutdown with registration completion held. Archive
preparation revocation and worker interruption are separate from the
native callback drain. The bounded qualification does not establish
cleanup guarantees when native work never settles or the existing
drain deadline expires.

See the [application-mode protocol](PROTOCOL.md#explicit-native-registration-in-application-mode)
and [Gradle validation](GRADLE.md#increment-19-validation).

## Increment 20A.1 shutdown deadline expiry

When the existing registration deadline expires, the adapter reports
incomplete shutdown and continues waiting on the same settlement future
with admission closed. Outstanding native work retains its campaign,
namespace, Graal context, resolver, datastore and scoped assets. The
adapter suppresses the registration reply. If work settles later,
native cleanup and preparation worker termination precede campaign
release. Shutdown still exits nonzero after missing the deadline.

A supervisor that needs a hard stop can terminate the whole owned JVM.
Record forced termination independently of the child exit code and
leave native disposal unconfirmed. The 15-second wait starts after
the first EDT barrier. A blocked EDT can delay this barrier, and a
timed-out wait leaves the native operation running. EOF continues to
represent closure of the owned control pipe.

See the [application-mode protocol](PROTOCOL.md#explicit-native-registration-in-application-mode)
and [resource shutdown validation task](GRADLE.md#validation).

## Increment 20A.2 C# supervisor coordination

The application-mode ready event identifies the mode to the C# child
supervisor. It allows up to 10 seconds for the shutdown request before
a successful acknowledgement starts the 25-second exit budget.
That budget allows Java's 15-second registration wait and the
existing 10-second supervisor allowance for release and exit. A
blocked EDT can delay the start of Java's deadline beyond the
available allowance. The supervisor can detect a missed exit deadline
and terminate the whole JVM. Java still owns the native resources at
that boundary.

A supervisor process that exits without disposal closes its owned
stdin writer. The live Java application receives EOF and follows the
same library drain. Application ownership independent of a controller
requires a durable process owner and a separate controller channel.

## Increment 20A.3 independent local runtime ownership

The separate C# owner retains Java's original control pipes and serves
local controllers on its own Windows named pipe. Controller EOF closes
only that session. Java sees no change to its stdin, command dispatcher,
campaign, library lifecycle or shutdown coordinator. The owner keeps
the already dispatched Java request correlated until settlement and
suppresses delivery to the retired session.

The initial implementation permits one controller and one outstanding
command at a time. A replacement controller can attach while a detached
operation settles. The Java process and campaign remain in memory.
Only the owner's private control path can request explicit shutdown.
Loss of the owner still produces EOF on Java's private command pipe.

## HM-02.3 windowless blank campaign activation

### Native order and reusable boundaries

In the pinned 1.18.9 source, `MapTool.setCampaign` assigns the active
client's model and resolves the requested, landing, or first permitted
zone. It attaches each renderer and posts the corresponding
`ZoneAdded` and `TokensAdded`. `MapToolFrame.setCurrentZoneRenderer`
posts `ZoneLoading` before the renderer swap, passes the incoming zone's
asset IDs to `ImageManager.flush` as exceptions to eviction, and posts
`ZoneActivated` after the swap. It posts `ZoneDeactivated` for an old
active renderer when present. For a fresh native blank there is no old
zone. `MapTool.setCampaign` then updates the asset repository list and
runs legacy `onCampaignLoad` after the campaign and GM panels reset.
Normal startup queues installation on Swing's EDT. The load check runs
as part of a later view-model update from Swing painting or the libGDX
render loop. It is distinct from that EDT installation. See
[the pinned startup trace](#desktop-startup-in-call-order).

`ZoneViewModel.updateIsLoading` reads `Zone.getAllAssetIds`, which
collects the zone's background, map and fog textures, token images and
painted drawing assets. It requests missing data through `AssetManager`
and asks `ImageManager` for each decoded image. An absent asset, null
image or transfer sentinel leaves the pass pending. The first completed
pass clears loading progress, refreshes the token tree and posts
`ZoneLoaded`. The native decoder updates its caches and notifies its
image observers. `ImageManager.getImageAndWait` exposes that completion
mechanism without a renderer. The desktop progress predicate counts its
broken-image sentinel as settled. The detached verified blank requires
a decoded image and fails closed on that sentinel. Remote or broken assets
in a general campaign have a wider policy than this startup profile.

`PlayerZoneListener` handles the two map events using the current native
player. It sets zone ID and loaded=false on `ZoneLoading`, and loaded=true
on `ZoneLoaded`. It mirrors the values to a matching roster entry when
present, posts `PlayerStatusChanged` and sends the native server command.
The server applies `UpdatePlayerStatusMsg` and sends it to peers,
excluding the sender. In the direct personal session the server and local
client can share the same local player object, so a test must observe
settlement of the loading command before driving the loaded event. The
production detached profile has no native player, roster or server
command. It publishes the actual zone transitions for model consumers
without registering the player listener or manufacturing identity state.

### Headless sequence and dependency matrix

The blank-startup adapter keeps its existing bootstrap worker, EDT
installation, control input and shutdown drain. One overload on the
already patched native facade lets the automatic profile defer selection
while the installer emits the zone and token inventory. The ordinary
explicit detached install keeps its previous selection timing. The
automatic path posts `ZoneLoading`, flushes the native image cache
with the zone asset set as exceptions, binds the selected native zone
and posts `ZoneActivated` on the EDT. It refreshes the empty native asset
repository list and verifies the campaign callback eligibility boundary.
The bootstrap worker checks every referenced asset against the local
native cache and waits on the stock decoder, then the EDT revalidates
the campaign, zone and asset set, posts `ZoneLoaded` and checks native
map callback targets. This uses the existing native event bus and one
startup completion signal. It does not create a renderer, loader pool,
polling loop or fallback after partial native effects.

| Operation | Prerequisite and native output | Downstream consumer and timing |
| --- | --- | --- |
| Application services | Isolated preferences and data, native parser, URL handlers, asset and image interfaces, chat processor, passive built-in namespaces. | Available before the blank startup worker. Native macro/function discovery uses the parser or passive libraries on demand. No new generic JS context or script is needed. |
| Prepare basic campaign | `OfflineBootstrap` verifies bundled bytes, provisions the native texture and decodes it. `CampaignFactory` supplies campaign/zone IDs, default properties, empty token and initiative model. | EDT installation owns the exact native campaign and zone objects. Their IDs feed selection and subsequent reads. Asset preparation alone leaves zone activation and load completion outstanding. |
| Install and publish inventory | EDT assigns the campaign, clears the prior detached datastore, reconciles passive Lib: references and announces zones and tokens once. | Map/token/macro discovery reads the model and namespaces. Blank IPC requests cannot see partial startup. The renderer and initiative widgets are unnecessary to retain native initiative state. |
| Load intent and activation | The resolved initial zone is known before `ZoneLoading`. Selection points to that same native zone by `ZoneActivated`. | `NativeContext.currentZone` supplies map-dependent selection, token and initiative callers after activation. Desktop player/roster updates consume these events through a real session; the detached profile has none. |
| Repository and campaign callback boundary | The virgin model has no remote repositories or tokens. Native repository refresh clears the old index. Zero tokens proves there is no eligible legacy campaign target. | Native asset lookups use the refreshed state. Any future nonempty campaign needs the stock Lib: eligibility and authenticated non-GM roster check before entering parser trust. |
| Decode and complete map | Native local asset set, decoder completion and unchanged active identities. `ZoneLoaded` is emitted once on the EDT, only after the last required image. | Downstream map-load consumers can use the activated native zone; the native map-handler lookup runs at this boundary. Public `ready` waits for successful completion. |
| Map callback boundary | Native `LibraryManager.getLegacyEventTargets` discovers zero handlers in the active registry. | Desktop dispatch would use the current zone ID, legacy resolver and parser. A nonempty result fails the detached blank profile rather than entering code without a native player context. |
| Session features and later execution | A real client, local GM/roster and native commands are session-owned. A reviewed add-on owns any namespace, first-init flag, resolver and Graal context it creates. | Player status and GM execution require the session. Add-on initialization remains on explicit authorized registration. Detached startup neither grants execution nor changes those ownership rules. |

The campaign and map callbacks use different discovery paths. Stock
`UserDefinedMacroFunctions.handleCampaignLoadMacroEvent` scans installed
renderer zones through `EventMacroUtil.getEventMacroTokens`, excludes
Lib: tokens owned by everyone or any non-GM and checks the macro label.
It enters a trusted parser context per approved target, suppresses
ordinary output and restores context in finally. Stock
`ZoneLoadedListener` reads the current renderer and waits for native
legacy library discovery, then supplies the current zone ID to the
native event dispatch. That lookup aggregates token and add-on handlers
and is not the same roster gate as campaign-load. Existing native
dispatch resolves handler metadata and reports parser and lookup errors;
there is no generic safe dispatch through those renderer/identity
dependencies in this detached profile. This increment adapts the virgin
case without synthetic macro execution, substituting a blank invariant
for a renderer walk and calling the real map target discovery. It
preserves the separation from add-on `onFirstInit` and `onInit`.

An unavailable cache entry, broken decode, stale activation or
unexpected map target fails the startup before IPC ready. An owner stop
can be admitted while the decoder or EDT is held. The existing startup
worker waits for native work to settle before campaign retirement. No
additional load-complete event or final readiness is emitted when stop
wins before the completion EDT turn. Native events already sent reflect
their actual prior phase; failed or aborted startup releases the
partially activated model through the existing drain. Successful
detached completion augments the existing status with
`mapLoadState: Loaded`. The profile still lacks the personal session,
roster readiness, network asset authorization and arbitrary legacy
handler execution.

This is a narrow change to an existing facade overlay and a Java
adapter using public native APIs. It adds no native overlay source file,
changes no baseline dependency and leaves desktop and connected entry
points on their existing paths. A broader extraction for nonempty
campaigns needs the separate upstream assessment of native zone
ownership, player/roster and callback contexts, including EDT and
render-thread completion, remote assets and late delivery. HM-02.4
should adopt the proven in-process personal-session seam, attach the
stock player listener before load events, and gate final readiness on
real local adoption, roster and native player-zone state. This is
separate from widening the authorized campaign callback scope.

Implementation is in
[BlankCampaignActivation.java](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/BlankCampaignActivation.java)
and the [native facade overlay](../src/MapTool.Headless.Java/native-stage-one.patch).
The [startup protocol](PROTOCOL.md#automatic-blank-campaign-startup) and
[focused Gradle tasks](GRADLE.md#validation) describe its external
contract and evidence.

### Qualification

The packaged Gradle runtime passed 14 guarded startup/activation cases in
`blankCampaignStartup`. The fixture forced a fresh decode through the
native image observer, held the observer while the control pipe answered
status, and verified that load completion and readiness waited. Removing
an additional zone asset prevented `ZoneLoaded` even with the real
Grasslands texture available. Shutdown during decode suppressed
completion and released the model after native settlement. The native
event trace verified the campaign/zone identity, zone and token event
counts, selection boundary, zero eligible handlers and absence of
renderer and Graal initialization. A separate guarded direct personal
session exercised the stock player listener and observed both status
messages at the native server before teardown. That fixture did not
enable a personal session in the production blank profile.

The six `applicationLifecycle` cases and explicit `campaignLifecycle`
case also passed. The existing RuntimeOwner executable accepted both
application profiles and observed clean JVM exits. No manual or live
campaign test was needed for this renderer-free change. HM-02.2 covers
original blank model and texture parity. The existing Increments 9–19
cover registration, datastore, resolver and shutdown ownership. Those
historical suites were not rerun.

## HM-02.4 native personal session

This increment directly advances desktop startup parity. HM-02.3 reached
the loaded Grasslands model. Desktop also has a native personal server,
a connected client, a local GM and a roster on the loaded map. Without
those dependencies, Headless operations that use the native player or
server command lack the desktop context.

### Pinned native sequence and Headless binding

| Boundary | Input, native output and downstream use |
| --- | --- |
| Identity and server construction | MapTool 1.18.9 `MapTool.startPersonalServer` takes the basic campaign, constructs the default GM `LocalPlayer` and its `PersonalServerPlayerDatabase`, and calls `startServer` with default policy, null server configuration and UPnP disabled. `ConnectionFactory` supplies `NilServer`. The server has its native campaign copy and the client has the original, with matching campaign and zone IDs. |
| Direct startup | `DirectConnection.create("local")` supplies two in-process queue endpoints. Native startup runs server then client. `MapToolConnection.start` opens the client end and completes synchronously for the null handshake. `MapToolClient` transitions to Connected, starts its server command queue, then installs `ClientMessageHandler`. |
| Admission and roster | `MapTool.startServer` opens the server end and calls `MapToolServer.addLocalConnection`. The server installs message handling, routes the GM connection and queues its native roster announcements. The Headless client uses the existing windowless `ClientMessageHandler` dispatch and `MapToolClient.addPlayer`. The roster check follows native application on the EDT and verifies the local GM entry and personal database sign-in. |
| Selection and player status | Headless installs the virgin model through the existing inventory path. Once the roster settles, the EDT publishes `ZoneLoading` and `ZoneActivated`. Native `PlayerZoneListener` assigns Grasslands, sets loaded=false, updates the roster and sends native `UpdatePlayerStatusMsg`. The native server handler processes the update before the startup worker proceeds to complete the load. |
| Map and command context | The worker checks the provisioned zone assets and awaits decoded images. The EDT publishes `ZoneLoaded` and verifies the zero-handler map phase. The listener updates the player and roster to loaded=true and sends the second native command. The worker observes server application, then the EDT verifies the local player and roster still match the selected map. Native code has a parser, slash-command registry and local server command channel. |

The pinned paths are `client/MapTool.java`, `client/MapToolClient.java`,
`client/MapToolConnection.java`, `server/MapToolServer.java`,
`server/ServerMessageHandler.java` and `model/player/PlayerZoneListener.java`.
Roster and status are defined by `src/main/proto/message_types.proto`.
The pinned executable and source are verified by the [Gradle build](GRADLE.md#inputs).
The existing [personal GM probe](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#native-personal-session-and-compendium-capture)
qualified the construction, GM-dependent command path and teardown.
HM-02.3 qualified the native player listener and the two direct status
messages separately. Direct reuse keeps the pinned production transport,
database, roster and status operations in one lifecycle. The windowless
facade exposes the native pair at the client-start/adoption boundary for
observation. Upgrading or backporting the native server adds no necessary
capability for this increment.

### Failure and ownership

The startup worker waits for the native roster and the two server
observations off the EDT. The two direct endpoints share a closure flag.
Construction or startup failure tears down any acquired client, server and
direct endpoints, including an endpoint that the server has yet to adopt.
A missing GM in the announced roster or a direct disconnect during startup
fails settlement. A startup stop or stdin EOF releases the observation waits
and fences new EDT turns. Queued work can finish while the existing
application drain retains the native model. The library drain runs before
unregistering the player listener, closing the client, stopping the personal
server and clearing the campaign. The supervisor owns the hard process
deadline if native code fails to return.

The legacy `ApplicationReady` event follows this verified startup boundary.
An explicit replacement keeps the existing detached application behavior and
retires the startup session only after the new campaign is prepared and the
old library ownership can be released. Desktop presents the selected map
and command UI and supports its broader callback and execution flows. This
increment covers the blank windowless startup path. The next milestone owns
one overall `Ready` contract for desktop-equivalent startup.

### Qualification

The verified 1.18.9 Gradle build passed 21 guarded blank-startup cases.
The production IPC traces show `Anonymous User (GM)`, matching native
campaign and map IDs, server port `-1`, a live direct client, the GM
roster, native command availability and matching player and roster
transitions from loading to loaded. The guard saw zero network checks
and zero protected writes. The class trace excluded remote handshake,
renderer and Graal initialization. Faults exercised the native server
campaign copy, roster application, direct loss and partial admission
after client and server startup. The checked native exception paths
inside client startup share the same cleanup; the tests did not force
an exception inside `client.start()`.

The six application lifecycle cases, detached campaign lifecycle and
startup, chat and selection compatibility checks passed. The in-memory
native connected observer passed its handshake, role, campaign and
roster checks and verified client teardown. Existing RuntimeOwner accepted
both application profiles and observed graceful Java exits. The seven
registration drain cases retained their expected results, including
supervisor-forced exit with incomplete native cleanup at the hard deadline.
Evidence is in `artifacts/hm-02.4`. The Compendium run, HM-02.3 map and
callback acceptance, and prior live connected evidence remain historical.

## Build and compatibility direction

Use one Gradle Java project, the upstream 8.5 wrapper convention, Java 21,
the existing dependency resolver and generated sources for the current
54-file patch plus two renamed walkers. Keep version, trusted dependency
lock and normalized source identity together. Use only selected files from
a release source archive or sparse tree. Keep the official JAR external.
Produce a thin development JAR and verify its actual classpath in tests.
Retain the clean-release and restricted package gates independently.
Gradle owns compile, package, focused JVM entry points and reporting.
Python and PowerShell retain external process boundaries, scenario grants,
timing, evidence, fixture staging and cleanup. Preserve socket-free and
loopback tests as distinct tiers. See the [Gradle workflow](GRADLE.md).

Keep existing production and generated Java in one compilation because
the overlays and Headless classes reference one another. Put new adapters
beside their caller under the Headless package, using the upstream package
only for required package access. Each adaptation needs a native source
reference, responsibility, prerequisites, observable failure, focused
positive and negative tests, and removal condition. Split existing hunks
only when touched and qualified. Reuse native behavior first. A local
guard at a demonstrated UI call is smaller than a copied class. Prefer
an upstream seam with its own MapTool Gradle tests and Spotless check.
An upgrade or backport requires the [isolated assessment](REUSE-UPSTREAM.md)
and an owner decision. Never infer a fix from a higher version.

**Registry design only.** One runtime owner holds immutable artifact
identity and a per-capability selection. Resolve startup services at boot,
others on first use under the owning thread or a single in-flight result.
Record native, adapter or unavailable with evidence and reason. Probe
native behavior with inert inputs in the correct lifecycle. A known
verified fix range can skip a redundant probe, but contradictory behavior
wins. Only a recognized presentation failure with a tested safe substitute
selects an adapter. Permission failure, missing context or uncertain
mutation cannot trigger a fallback replay. Keep authority and current
target checks per call. Invalidate on disposal or artifact change. Test
all three outcomes, repeated and concurrent callers, fresh sessions and
negative controls. A class shadowed by an overlay cannot be probed as
stock in that JVM. Use a separate stock-classpath comparison or omit the
overlay at build time after qualification. Runtime selection requires an
actual callable native seam. No speculative fix ranges or global switches.

**Branch plan.** Headless main at `3afd3a0` was ten commits ahead of its
local origin/main reference. Its common base with the F15 preservation
branch is `537d4a3`, with one unique commit on each side. The annotated
preservation tag peels to the checkpoint commit `373a1b0`. Preserve both.
After owner review, capture the pending source, tests, build and records in
reviewable commits on an authorized development line. Compare checkpoint
changes explicitly, without wholesale merge. Promote tested commits and
release configuration, installer, manifest and metadata to main together
so releases retain corresponding source. Use artifact profiles on develop
for version testing. No per-version branches, history rewrite or release
promotion is part of this work.
