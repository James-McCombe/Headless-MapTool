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

## HM-02.5 overall readiness and controller attachment

HM-02.4 qualifies the usable native blank campaign. HM-02.5 exposes that
boundary to controllers. The Java worker still publishes the existing
`ready` frame after native map and personal-session settlement. The
blank profile reports `ApplicationStarting` during pending work and
`ApplicationFailed` on failure or cancellation. Services-only startup
keeps its application-services boundary.

RuntimeOwner starts its existing pipe listeners as soon as its Java
child is available. Before Java readiness, it answers status from the
latest safe startup phase and rejects campaign operations before they
enter the native slot. It forwards startup hints through existing
subscriptions and preserves a classified failure, a cancellation or
an unexpected pre-ready exit separately from the JVM exit code. The
owner's existing `owner_ready` output and normal command admission
follow Java's valid `ready` frame.

Qualification reused the native state evidence from HM-02.4 and ran the
21 guarded blank-profile cases, six application lifecycle cases and the
guarded in-memory connected observer. The production owner, MCP and
console passed five startup cases, including held startup with both
controllers attached, no pre-ready Java requests, classified roster
failure, abrupt JVM exit, cancellation and services-only startup. The
existing concurrent controller and notification regressions passed.

This closes the startup interface gap without changing the desktop
state comparison. MVP acceptance still identifies the caller-facing
operations required for the blank GM session and verifies them through
the selected interface.

## Native console line execution

The existing application EDT calls `MapToolLineParser.parseLine` with
the native typed-chat frame and the windowless personal-session chat
identity lookup. The Java parser owns resolver initialization, deferred
actions and cleanup. The owner admits general execution through its
existing operate permission, while the fixed zero-argument query remains
available to observe sessions.

The MCP supervisor fixture `startup.py --get-tokens` passed against
`headless-production.jar` SHA-256
`67B413F0E0D638452D2D8B68E00B31AB8C12132E63F0625A030E33DC67D285F9`
and the local Release console and owner builds. Ten populated-map
console outputs matched direct native line execution. A separate
native `/s` dispatch emitted the same custom-delimiter result through
the existing windowless presentation route. The fixture checked blank
results, NPC and PC filters, default layers, JSON and delimiters. It
observed a hidden active-map change and explicit local assertion message,
silent abort and return, parser errors, an empty context stack between
requests, shutdown acknowledgment, Java exit code 0, and cleanup of
the native personal session.

The disposable `setProperty` probe reached
`ServerCommandClientImpl.updateTokenProperty`, which resolves the token's
zone through `Token.getZoneRenderer()`. This renderer dependency surfaced
as a native parser error, and the fixture confirmed the property stayed
unchanged. The follow-up would resolve the token's owning native zone
before invoking the existing server-command path. The line-execution
increment leaves that token operation outside its implementation scope.

## Native console token property updates

The console still enters `TokenPropertyFunctions.setProperty` through
`MapToolLineParser.parseLine`. Native MTScript retains argument conversion,
target lookup, and trust checks. The console path uses the model lookup
pattern from Increment 7B and shares exact-token attachment validation
and property delta encoding with the 2H.8 fixture. It applies
`Token.updateProperty(Zone, ...)` and sends the existing native
GUID-addressed command. Desktop calls continue through the stock
server-command overload for token arguments. The 2H.8 scoped JS effect
authorization and the reviewed offline MTScript capture retain their
existing entry points.

The guarded `startup.py --get-tokens` fixture passed against
`headless-production.jar` SHA-256
`84BE7E30B14E4150C562946366A8F56FCDE4ADA8878D03246A03E5A5192B4A1C`.
An operate console targeted the disposable NPC on Grasslands while the
other map was active. Native conversion stored the number as `"42"`
and case-insensitive replacement left the unrelated property intact.
The client and the separate personal-server model each recorded one
token change. An observe session, invalid arity, unknown token, duplicate
GUID, stale token instance, missing owning map, and disconnected session
were all checked for rejection. The snapshots and event counts after
the negative cases matched the settled positive result. The console
line regression and existing socket-free 2H.8
`SyntheticTokenDeltaTests` passed. Owner shutdown was acknowledged
and Java exited with code 0.

## Shared native token update transmission

The architectural caller inventory identified 60 direct update calls
in 29 methods across 15 registered MTScript families. The native typed
overloads encode their arguments into protobuf values and converge on
`ServerCommandClientImpl.updateTokenProperty(Token, Update, ...)`.
The pinned method fetched a renderer solely to obtain the token's
owning zone. The prior console `setProperty()` adaptation resolved
that zone and sent the addressed command itself. It did not cover
other token-argument callers at that checkpoint.

The shared method now gets the zone through the existing
`NativeContext.requireTokenZone` during an ordinary Headless console
line on the EDT. It requires the live current client and rejects an
unavailable or synchronizing session, an absent owner, a stale object
or a duplicate GUID before applying the update. It has no active-map
fallback. The common native code applies `Token.updateProperty(Zone, ...)`
once and sends the original GUID-addressed command. Desktop and calls
outside the ordinary console retain the previous delegation. The
reviewed offline MTScript capture and 2H.8 scoped JS effect checks
retain their existing entry points and grants.

| Native entry | Caller groups | Coverage in this increment |
| --- | --- | --- |
| Typed token overloads to the common sender | `TokenPropertyFunctions`, `TokenGMNameFunction`, `TokenSpeechNameFunction`, `TokenStateFunction` | Console `setProperty`, `setGMName`, `setSpeechName`, `setState` |
| Other typed token overloads to the same sender | `MacroFunctions`, `TokenBarFunction`, `TokenHaloFunction`, `TokenImage`, `TokenLabelFunction`, `TokenLocationFunctions`, `TokenNameFunction`, `TokenTerrainModifierFunctions`, `TokenVisibleFunction` | Potential compatibility where upstream token lookup, authorization, mutation and effects are windowless. Callers can have separate dependencies, such as token-name validation or coordinate and grid lookup. |
| Token overload with additional light, sight or topology effects | `TokenLightFunctions`, `TokenSightFunctions`, and the sender's indirect light and mask helpers | Sight writes and updates that require native light-cache invalidation are rejected before model application. Topology mutation and player-view effects are unqualified. |
| GUID-addressed overload | Existing addressed sender in the ordinary path and guarded 2H.8 fixtures | Encodes and transmits the native delta. Local application belongs to its caller. |
| `Token.updateProperty(Zone, ...)` | Local sender, server handler, receiving client and scoped fixtures | Native field changes and model events. Personal-server readback and the socket-free fixture verify application at their respective boundaries. |

The shared light predicate preserves the pinned conditions. Adding a
light always triggers invalidation. Clearing or removing lights,
changing facing or position, setting snap-to-grid with position,
and updating sight or sight type trigger it when the token has lights.
Desktop flushes the native `ZoneView` cache and schedules repaint.
Headless ordinary execution rejects an update requiring that missing
cache invalidation, and rejects sight writes pending qualification of
derived view state. The native model still emits token, macro, panel
and topology events where applicable. The panel event is preserved
even when there is no panel to refresh.

The controller operate grant and the native parser's trust and
ownership rules still govern entry. The original addressed command
and authenticated server handler have the same wire format and
behavior. The pinned server handler applies the addressed delta and
relays it to peers. There is no separate per-field ownership check in
that handler. Preflight rejection leaves state untouched. Once native
application begins, an event or transport failure can leave a local
change, and the server outcome may be unknown. The sender supplies
no rollback, retry or separate acknowledgment.

The production console fixture instrumented the native sender on
the client and read back the separate personal-server token. It
confirmed three new function families, exactly one token change per
function on each model, and one panel event per model for the GM name.
Grasslands was inactive. Unrelated token DTO fields were preserved.
The existing observe-only, stale or duplicate GUID, missing-owner,
and disconnected checks passed. The fixture also exercised native
untrusted-player denial and controlled rejections for sight and lit
token facing. Class initialization excluded the frame and renderer.
Java acknowledged shutdown and exited with code 0. The socket-free
2H.8 regression also passed. Its shared-sender case used an owned
token in native Player context, checked the addressed protobuf bytes,
and distinguished disconnected rejection from a transport error after
the local application and send attempt. The local change remained
after the injected error and there was one attempt. A separately
authenticated remote player and Desktop UI remain unverified.

The console used Headless JAR SHA-256
`616FB390BB64FDDB98BB0A08AE4A7A2596F976E25765E711476B430CBAB61D65`.
Local evidence is in
`artifacts/native-shared-token-update-efebf7902e06411ab1de3feb56d39f0c`
and `artifacts/shared-token-2h8-iuwfaf3v`.

## Native size update compatibility

The original caller inventory contains 60 direct calls into the typed
token update overloads across 15 registered MTScript families. Those
overloads preserve native argument encoding and converge on the same
token sender. Under an ordinary Headless console line, the shared
sender uses the live client and exact token ownership, applies the
native change, and emits `UpdateTokenPropertyMsg` with the owner map
GUID, token GUID, update enum and encoded values. The server applies
the same native operation. The table accounts for the inventoried
calls by their actual update path, including distinct calls for
branches of a single macro.

| Caller and sites | Native operation and typed payload | Additional dependency, effects, and qualification |
| --- | --- | --- |
| `TokenPropertyFunctions.childEvaluate`, property write (1) | `setProperty`, two strings | Uses the shared sender. Case-insensitive property replacement, native trust and separate client/server models were qualified earlier. |
| `TokenPropertyFunctions.setSize` and `resetSize` (3) | `setSnapToScale`, boolean. `setFootprint`, grid and footprint DTOs. | The footprint catalog, default footprint, and result name require the owning grid. This increment qualifies both macros. |
| `TokenPropertyFunctions.childEvaluate`, property type, PC/NPC, reset property, notes and GM notes (6) | `setPropertyType`, `resetProperty`, `setNotes`, `setGMNotes` take strings. `setPC` and `setNPC` take no values. | [Property type and reset](#native-token-property-type-and-reset) are qualified. Notes and GM notes remain potential sender reuse. Setting PC also enables sight in the native model and needs separate qualification. |
| `TokenPropertyFunctions.childEvaluate` and `TokenLocationFunctions.childEvaluate`, drawing order (3) | `setZOrder`, int, followed by owning-zone sort | All three qualified in the [draw-order increment](#native-draw-order-updates). |
| `TokenPropertyFunctions.childEvaluate`, facing (2) | `setFacing`, int. `removeFacing`, no values. | Setting facing on a lit token requires native light invalidation. The previous fixture qualified that rejection. Unlit application and removal remain unqualified. |
| `TokenPropertyFunctions.childEvaluate`, ownership (6) | `clearAllOwners`, no values, then up to several `addOwner` string deltas. `setOwnedByAll`, boolean. | `setOwner` still resolves a renderer before clearing owners and retains the caller as an owner on its untrusted path. Clear and add operations are separate sends. `setOwnedByAll` retains its native trust gate. Ownership effects, including panel updates for clear/owned-by-all, need separate verification. |
| `TokenPropertyFunctions.childEvaluate`, transforms (7) | Shape string, scale XY pair, snap-to-grid boolean, three no-value flip updates, and layout double/int/int | Qualified in the [flip](#native-token-flip-updates), [scale XY](#native-token-width-and-height-updates), and [layout](#native-token-layout-updates) increments. Native XY scaling disables snap-to-scale. |
| `TokenPropertyFunctions.setLayer` (2) | Layer string or layer and shape strings | The helper sets the layer locally before sending and can derive the shape first. This needs its own preflight and partial-failure qualification. |
| `TokenGMNameFunction.setGMName`, `TokenSpeechNameFunction.setSpeechName`, `TokenLabelFunction.setLabel` (3) | String deltas for the corresponding fields | GM name requires trust and emits a panel event. GM and speech names were qualified earlier. Label reaches the same sender and remains unqualified. |
| `TokenStateFunction.childEvaluate` / `setState`, `TokenBarFunction.setValue` / `setVisible` (5) | Boolean for `setAllStates`, name and boolean for a single state or bar visibility, name and numeric value for a bar | Single-state mutation, both [token bar updates](#native-token-bar-updates), and both entries to [bulk token states](#native-bulk-token-states) are qualified. |
| `TokenHaloFunction.setHalo` (2) | ARGB int or no value for clearing | Native color conversion and token event. Uses the shared sender and remains unqualified. |
| `TokenImage.childEvaluate`, `setImage`, `setPortrait`, `setHandout` (4) | Opacity string, nullable image name and asset key, or portrait/handout asset key | Opacity is model-only. Asset resolution has its own trust, asset and token-image search paths. Name lookup can enumerate desktop renderers. Image assignment emits a native panel event. The four calls remain unqualified. |
| `MacroFunctions.createMacro`, `setMacroProps`, `setMacroCommand`, `removeMacro` (5) | Macro DTO, list plus boolean, or integer index | Native macro editability/trust checks and macro change events still apply. Removal also calls the frame's keyboard shortcut refresh after the update, so it may already have applied and sent when presentation fails. Separate macro qualification remains pending. |
| `TokenLocationFunctions.moveToken` (1) | X/Y int pair | Uses renderer-dependent offset and current-grid preparation. Lit movement requires light invalidation. The controlled movement pipeline has separate historical coverage and does not qualify this macro. |
| `TokenNameFunction.setName` (1) | Name string | Native `Token.validateName` still has a renderer-dependent untrusted-player uniqueness branch. Sender can carry the delta after the validation succeeds. Rename remains unqualified. |
| `TokenTerrainModifierFunctions.setTerrainModifier` (3) | Enum-name string, list of ignored operation names, and numeric modifier | Argument-dependent multi-send sequence, with native validation and movement effects. Existing sender carries each delta. Partial outcomes and terrain mutation remain unqualified. |
| `TokenVisibleFunction` visibility setters (3) | Boolean visible, owner-only, or always-visible flag | Native trust rules apply. Flags are model data and update notifications can affect derived views. Player-view behavior remains unqualified. |
| `TokenLightFunctions.childEvaluate`, `TokenSightFunctions.childEvaluate` (3) | No-value clear lights, Boolean sight, or string sight type | Clearing an attached light requires native light invalidation. Sight writes are blocked. Indirect light and topology helpers were outside the direct-call count and remain separate. |

Sizing was the next coherent group because both operations depend on
the same native footprint catalog and each branch sends one native
update. The existing getter and both sizing helpers now use
`NativeContext.tokenZone` for the grid. Desktop continues resolving
that zone through its renderer. Named sizing retains native
case-insensitive lookup. Reset uses the owning grid's default.
`free` and `native` disable snap-to-scale and preserve the stored
footprint. Snapped sizing sets it via the pinned grid-and-footprint
overload. Native parsing, trust checks, exact sender preflight and
model events remain authoritative. The selected updates do not use
the pinned lighting invalidation path or request fog changes.
Desktop subscribers can refresh presentation from the existing
`TokensChanged` event.

The production console fixture targeted inactive square-grid Grasslands
with an isometric map selected. Named sizing applied Huge with nine
occupied cells. Both free-size spellings kept that footprint and
disabled snap-to-scale. Reset applied Medium, the owning grid's default,
and restored snap-to-scale with one occupied cell. Each call went
through the shared sender and generated one token change on the
client and one on the separate personal server. Each model retained
its own baseline for all unrelated token fields. Invalid size,
untrusted explicit targets, unknown tokens, duplicate GUID, stale
instance, absent owning map and disconnected session were rejected
without a sizing change. The frame and renderer were absent from
the class initialization trace. The adapter shut down gracefully with
exit code 0.

The socket-free 2H.8 fixture also passed. Its owned-player-context
sizing cases asserted the exact addressed protobuf for named, free and
reset sizing, including the native grid and footprint payloads and one
transmission per operation. The earlier sender's post-apply transport
failure test passed again. A separately authenticated remote player
and a running Desktop UI remain unverified.

The console used Headless JAR SHA-256
`2155BE10AD933EF61FC5E92EA7DB5CF32FF791E63EEBC546EA85C35FA8F2D11A`.
Local evidence is in `artifacts/native-token-sizing-228fd8cb20ba4f42bbea410547d2ccd0`
and `artifacts/shared-token-2h8-c_14doo0`.

## Native draw-order updates

`bringToFront()` and `sendToBack()` now obtain the exact owning
zone through `NativeContext.tokenZone()`, as sizing already does.
MapTool still computes one above the owning zone's largest z-order
or one below its smallest. `setTokenDrawOrder()` already supplied
an integer to the same typed native sender and required no change.
All three send one `UpdateTokenPropertyMsg` with the owning zone GUID,
token GUID, `setZOrder`, and one integer value. `Token.updateProperty`
sets the value, sorts the owning zone and emits `TokensChanged`.

The shared console sender uses the existing live-session and
exact-owner checks. The parser retains its trust rules for explicit
token targets. `TokenLocationFunctions` also requires a trusted macro
for `setTokenDrawOrder()` with an implicit target. The native typed
overload retains local application before transmission. The operation
has no explicit lighting, sight
or fog action. Any desktop view, tree or repaint refresh remains a
subscriber effect of the native token event. The prior transport
failure qualification still applies to the shared sender.

This group closes two renderer lookups and qualifies all three
callers using a single update enum and ordering rule. The original
60-site inventory remains the coverage reference. Ownership batches,
layer changes with early local application, macro hotkey refresh,
movement preparation, and light and sight dependencies still require
their own qualification. The other direct sender callers remain
potential compatibility.

The production console fixture used inactive Grasslands with peer
orders of −120 and 120 while an isometric map was active. The client
and personal server both settled at 121, −121 and 17, with matching
target order and one native model event per update on each side.
Peer tokens, active-map ordering and unrelated token fields were
preserved. Invalid integer, unauthorized explicit targets, unknown
tokens, duplicate GUIDs, stale instances, missing owners and
disconnected requests left the models unchanged. The class
initialization trace excluded the frame and renderer, and the adapter
shut down gracefully with exit code 0.

The socket-free 2H.8 fixture verified each exact addressed integer
frame. An owned token in Player context could move to front or back
using the implicit target. The same untrusted context was denied
direct draw-order setting before an application or send. Trusted
direct setting passed. All six previously qualified functions
passed the console regression. Desktop UI and a separately
authenticated remote player remain unverified.

The console used Headless JAR SHA-256
`6D33FEAAB188C460E9C5AA9E9AE6B0C098CEDD49AD05F70F8838BB70F6BE33AE`.
Local evidence is in `artifacts/native-draw-order-6cc1c19c6af746429b0ba5fbaadb5aad`
and `artifacts/shared-token-2h8-v3qa2784`.

## Native token bar updates

`setBar()` and `setBarVisible()` already use the shared Headless
sender. Both select a bar from the native campaign catalog, resolve
the token through the native parser, and send one
`UpdateTokenPropertyMsg` with the exact owning map GUID, token GUID,
bar name and the `setState` opcode. `setBar()` uses the decimal
overload, which encodes a double. `setBarVisible()` uses the Boolean
overload. The shared native setter stores a numeric value or Boolean
true and removes the entry for false. Showing a bar replaces a
previous numeric value with true. Nonnumeric bar values follow the
pinned zero conversion.

The production sender and model required no change. The native
events, live-session and exact-owner checks, and trust rules for
explicit targets also cover these two callers. The update has no
direct lighting, vision or fog action. Desktop subscribers still
receive `TokensChanged` for any derived view refresh or repaint.
Local model application precedes the send. The separate personal
server was read back to verify application rather than inferring it
from console completion.

The production console fixture targeted inactive Grasslands while the
isometric map was active. The client and personal server agreed on
the numeric value 0.375, native fallback to zero for a nonnumeric
value, Boolean true after showing the bar, and an absent entry after
hiding it. Each command generated one token change on each model.
Unrelated token data and the selected map were preserved. Unknown
bars, untrusted explicit targets, unknown or stale tokens, duplicate
GUIDs, missing owners and disconnected sessions left the models
unchanged. The frame and renderer did not initialize. The adapter
shut down gracefully with exit code 0.

The socket-free 2H.8 test verified the exact addressed numeric and
Boolean payloads for an implicitly targeted, owned token in Player
context. All nine prior console functions passed again. A separately
authenticated remote Player and Desktop bar presentation remain
unverified. The console reused Headless JAR SHA-256
`6D33FEAAB188C460E9C5AA9E9AE6B0C098CEDD49AD05F70F8838BB70F6BE33AE`.
Local evidence is in `artifacts/native-token-bars-7dcf8e6c701c46f48d0e412524dfbace`
and `artifacts/shared-token-2h8-3w82m1f5`.

| Remaining group | Native path and boundary |
| --- | --- |
| Token naming | `TokenNameFunction.setName` calls `Token.validateName` before the shared string update. Untrusted Player uniqueness checking still looks up the owning zone through the renderer and reports a duplicate through the desktop error path. `JSAPIToken.setName` has its own trust/ownership check and applies a local rename before calling the sender. |
| Ownership | `TokenPropertyFunctions.childEvaluate` handles `setOwner` and `setOwnedByAll`. The former still obtains a renderer before clearing and adding owners in separate messages, keeping the caller on the untrusted path. The latter uses the Boolean sender with a native trust gate. Ownership and panel effects need separate qualification. |
| Coordinates | `TokenLocationFunctions.moveToken` uses the native pixel offset and grid conversion before `setXY`. Its renderer dependencies and lit-token invalidation remain. `NativeTokenMovement` provides a separate controlled route with movement-history semantics and does not qualify this MTScript caller. |
| Properties and bulk states | Property type, reset, notes and related typed updates are covered by the inventory as potential sender reuse. `TokenStateFunction` bulk updates use the distinct `setAllStates` opcode, qualified in the [bulk-state increment](#native-bulk-token-states). |
| Visibility and flags | `TokenVisibleFunction` sends Boolean flags after native trust and token resolution. The flag data and derived player-view results need separate qualification. The token bar test checks the presence of the bar's state entry. |
| Initiative associations | `TokenRemoveFromInitiativeFunction.childEvaluate` resolves the token's list through the renderer, checks untrusted ownership through the initiative panel, and removes list entries inside a native unit of work. This is a list operation outside the token property sender. Existing initiative reads and `NativeInitiativeAdvance` do not qualify association writes. |
| Deletion and ordering | Trusted `TokenCopyDeleteFunctions.deleteToken` resolves a renderer for the owning zone before using the GUID-addressed `removeToken` method. It removes the local token and sends `RemoveTokenMsg`, with native removal events. This is distinct from the qualified `setZOrder` group and remains unqualified. |

The [60-site inventory](#native-size-update-compatibility) remains the
coverage reference for the other typed callers. The initiative and
deletion paths above are outside that direct update count.

## Native bulk token states

The next coherent group was `setAllStates()` and the uppercase
`setState('ALL', …)` branch. Both wrap the same native bulk operation
in `TokenStateFunction` and reuse the existing Headless sender.
Both send one `UpdateTokenPropertyMsg` with the owning map GUID,
token GUID, `setAllStates` opcode, and a single Boolean. Native
`Token.updateProperty` calls `Token.setAllStates`, which iterates the
campaign's state definitions. True sets those entries and false removes
them. Bars and any entries outside the state catalog are preserved.
The opcode applies one token change event, regardless of the number of
catalog entries. No production change was necessary.

The native parser retains its argument conversion and trust checks
for explicit tokens. The shared sender verifies the exact owning
zone and the live session before applying a change. Local application
still precedes transmission. The opcode has no direct lighting,
vision, or fog effect. The native token event remains available to
desktop presentation subscribers. The pinned implementation resolves
the state catalog through `MapTool.getCampaign()`. This qualification
uses matching client and personal-server catalogs. It does not
establish results for mismatched catalogs on a separate server.

The production console enabled and cleared all nine configured
states through each entry point on inactive Grasslands. The client
and personal-server models agreed after each command, each emitted
one target token event, and both retained a numeric Health bar of
0.625 and all unrelated token fields. Unknown states and tokens,
untrusted explicit targets, duplicate GUIDs, stale objects, missing
owning maps, and disconnected requests left model state unchanged.
Neither the frame nor the renderer initialized. The adapter exited
gracefully with code 0.

The socket-free 2H.8 fixture checked the exact addressed Boolean
frames from an implicitly targeted, owned token in Player context.
It also preserved a non-catalog token state and a numeric bar.
All eleven earlier console mutations passed again. A separately
authenticated remote Player and Desktop rendering remain unverified.
The console reused Headless JAR SHA-256
`6D33FEAAB188C460E9C5AA9E9AE6B0C098CEDD49AD05F70F8838BB70F6BE33AE`.
Local evidence is in
`artifacts/native-bulk-token-states-19a7b97e6a8e4468afa1d9efb0a7b97c`
and `artifacts/shared-token-2h8-869x7gfc`.

The [caller inventory](#native-size-update-compatibility) remains the
reference for remaining update paths. Scalar metadata and flags that
already reach the sender still need operation-specific validation.
Naming, ownership lists and coordinates have additional native
preparation or multi-message effects. Initiative association and
deletion use different operations. Callers that require light or
player-view support remain outside this increment.

## Native token flip updates

`flipTokenX()`, `flipTokenY()` and `flipTokenIso()` are a coherent
group of no-value updates from `TokenPropertyFunctions.childEvaluate`.
They already call the same native token-argument overload. The shared
Headless sender resolves the exact owner and issues one
`UpdateTokenPropertyMsg` with the map GUID, token GUID and
`flipX`, `flipY` or `flipIso` enum. The value list is empty. Native
`Token.updateProperty` toggles the corresponding flag and emits
`TokensChanged`. The dispatch keeps native macro parsing and trust
rules for explicit targets. No production change was necessary.

The model preserves stored size, coordinates, other flags and
unrelated token data. The isometric flag is consumed by the pinned
isometric geometry and rendering paths. X and Y flags are consumed
by image transforms. The updates do not call a direct lighting,
vision or fog operation. The native token event remains available
to Desktop cache invalidation and repaint subscribers. Rendered
appearance and derived view behavior are outside this qualification.

Native application still precedes transmission. Each delta is a
toggle, so replaying a request after an uncertain send could reverse
the intended change. The qualification observes the exact client
and personal-server state after each operation.

The production console toggled all three flags on and off on the
same token in inactive square-grid Grasslands while an isometric map
was selected. The client and personal server agreed after each of
the six updates and each emitted one token-change event per update.
Only the selected flag changed. Explicit Player targets, unknown
tokens, duplicate GUIDs, stale instances, missing owning maps and
disconnected requests failed without changes. Neither the frame nor
renderer initialized. The adapter shut down gracefully with exit
code 0.

The socket-free 2H.8 fixture verified the exact no-value wire
messages on an isometric owning map for an implicitly targeted,
owned token in Player context. All thirteen prior operation forms
passed again. Desktop rendering and a separately authenticated
remote Player remain unverified.

The console reused Headless JAR SHA-256
`6D33FEAAB188C460E9C5AA9E9AE6B0C098CEDD49AD05F70F8838BB70F6BE33AE`.
Local evidence is in `artifacts/native-token-flips-2cc8d44de6e0432c8321db9ae6568191`
and `artifacts/shared-token-2h8-y9hnf7w8`.

The [60-site inventory](#native-size-update-compatibility) remains
the reference for the other update groups. The remaining transform
calls send shape, scale, snap or layout values and have separate
native geometry semantics. Naming and ownership still have native
preparation or multi-message paths. Movement, initiative, deletion
and view-dependent operations retain their separate qualification
boundaries.

## Native token width and height updates

`setTokenWidth()` and `setTokenHeight()` share one native branch
in `TokenPropertyFunctions`. The branch previously used a renderer
just to obtain the owning zone. It now uses the exact native owner
lookup used by the width and height getters. Desktop continues to
resolve the zone through its renderer.

The existing branch reads `Token.getImageBounds(zone)`. It divides
the requested dimension and the current companion dimension by the
corresponding native image dimensions to obtain both scale factors.
The existing sender transmits one GUID-addressed
`UpdateTokenPropertyMsg` with `setScaleXY` and two double values.
MapTool applies both scales, disables snap-to-scale, and publishes one
`TokensChanged` event. Snap-to-grid, stored footprint, raw image size,
coordinates, and other token fields are preserved. Native rounding,
shape and grid rules continue to govern effective image bounds.

The shared sender retains the exact-session and owner checks, and
native parsing governs trust for explicit token targets. The update
does not make a direct lighting, vision or fog call. Normal native
subscribers retain responsibility for any view refresh and repaint.
The command still applies to the local model before sending. The
personal-server readback is independent of console completion.

This group removes one shared renderer dependency for two operations.
Unlike width and height, position mutation can involve native movement
history, grid conversion and lighting on a lit token. The existing
spatial reads and A* movement path cover their own boundaries. Name
validation and ownership lists still require separate native checks.
Deletion uses `RemoveTokenMsg`, and the three direct integer z-order
calls are already qualified. The [caller inventory](#native-size-update-compatibility)
records the remaining metadata, geometry and view-dependent groups.

The production console fixture used inactive Grasslands and an active
map with twice its grid scale. Both setters were exercised while
snapped and free. The separate client and personal-server models
agreed on bounds of 60 × 100, 60 × 36, 100 × 54 and 90 × 54 pixels.
For each write, the fixture observed one bounds read on the exact
inactive owner and one token change on each model. Bad dimensions,
untrusted explicit targets, unknown tokens, stale instances, duplicate
GUIDs, missing owners and disconnected sessions left state unchanged.
The frame and renderer did not initialize. The adapter shut down
gracefully with exit code 0.

The socket-free 2H.8 fixture verified exact numeric wire payloads for
both width and height on an implicitly targeted owned token in
Player context. All prior qualified operation forms passed again.
Desktop presentation and separately authenticated remote Player
execution remain unverified.

The console used Headless JAR SHA-256
`87F2748ED7FB36A961DDF095131A7AD1ECBADDF736F7A0A7266AF38CFE18E980`.
Local evidence is in
`artifacts/native-token-dimensions-write-a67b1c2e27fc453e9ce73c884811b7cb`
and `artifacts/shared-token-2h8-kd6ks3dc`.

## Native token property type and reset

`setPropertyType()` and `resetProperty()` are the remaining property
schema and override operations in `TokenPropertyFunctions.childEvaluate`.
Both already use the shared Java single-string update overload. The
existing Headless console path preserves native argument parsing and
trust checks, resolves the exact owning map, and sends one
`UpdateTokenPropertyMsg` with the map GUID, token GUID, opcode and
string. The opcode is `setPropertyType` for a type name or
`resetProperty` for an override key. No production change was necessary.

MapTool stores the type name without changing existing overrides.
The setter accepts a name outside the catalog, which leaves properties
without a configured fallback for that type. Reset removes only the
case-insensitive raw override. Subsequent native reads can return the
selected type's configured default. Each update emits `TokensChanged`.
Neither path calls lighting, vision, fog, or initiative processing
directly. View refresh and repaint remain native event subscriber
effects. The shared sender still applies the local update before
transmission. Server agreement is established by separate readback.

The production console targeted inactive Grasslands while a
different map was selected. Setting a configured type retained
the raw override of 42. Resetting that key in uppercase removed
the raw entry and exposed the configured default of 17. The client
and personal server agreed on both operations, accepted an unlisted
type name, and restored the configured type. Each update generated
one target-token event per model and preserved unrelated fields.
Untrusted explicit targets, unknown tokens, stale instances,
duplicate GUIDs, missing owners, and disconnected requests left
state unchanged. The frame and renderer did not initialize. Java
shut down gracefully with exit code 0.

The socket-free 2H.8 fixture verified the exact single-string
messages for an implicitly targeted, owned token in Player context.
All eighteen prior operation forms passed again. Desktop
presentation and separately authenticated remote Player execution
remain unverified.

The console reused Headless JAR SHA-256
`87F2748ED7FB36A961DDF095131A7AD1ECBADDF736F7A0A7266AF38CFE18E980`.
Local evidence is in
`artifacts/native-token-property-schema-73e738e5589f4cbbb2bb677c7be364da`
and `artifacts/shared-token-2h8-pwjlxgox`.

The current patched functions were spot-checked against the original
15 registered families. They retain 60 direct token-property update
sites across those families. This counts call sites, including
individual branches, and excludes separate lifecycle operations.
The [remaining caller inventory](#native-size-update-compatibility)
keeps position, naming, ownership, view-dependent and lifecycle
operations at their current qualification levels. The shared property
sender provides no additional qualification for those callers.

## Native token layout updates

`setTokenShape()`, `setTokenLayoutProps()`, and
`setTokenSnapToGrid()` are the remaining model-only layout branches
in `TokenPropertyFunctions.childEvaluate`. They already use the
shared Headless sender and need no production adaptation. Each sends
one `UpdateTokenPropertyMsg` addressed to the exact owning map and
token. Each uses its own native opcode and typed payload.

| Operation | Native payload and model effect |
| --- | --- |
| `setTokenShape()` | `setShape`, one enum string. Native parsing normalizes case, surrounding spaces, and spaces within the name. It updates the model shape. |
| `setTokenLayoutProps()` | `setLayout`, one double scale and two signed integer offsets. It updates size scale and the token anchor. An empty argument retains the native value for that field. |
| `setTokenSnapToGrid()` | `setSnapToGrid`, one Boolean. It changes the flag and preserves token coordinates. The separate position-changing `setSnapToGridAndXY` opcode is outside this qualification. |

Native trust checks for explicit targets and exact owner and session
validation remain in the parser and shared sender. Native model
application still precedes transmission. The layout opcodes leave
the token on the same map and layer and publish `TokensChanged`.
They do not directly recalculate lighting, vision, fog or initiative.
Shape and anchor values can affect rendered bounds and dependent
transforms. Desktop view and repaint subscribers retain their
existing token-change notification. The tests qualify the model
fields on disposable tokens and do not measure rendered appearance.

The [60-site inventory](#native-size-update-compatibility) remains
current because the production Java artifact did not change.
Location mutation still requires native renderer-backed coordinate
preparation and can affect lighting. Existing navigation and
controlled movement evidence does not qualify those MTScript calls.
Naming and ownership can require separate validation and multiple
sends. Deletion and initiative updates use distinct lifecycle or
list operations. Remaining metadata, macro, terrain and view
branches retain their prior qualification status.

The production console fixture targeted inactive Grasslands. The
client and personal server agreed on the normalized `TOP_DOWN`
shape, scale 1.25 and anchors −7 and 9. A partial layout update set
the Y anchor to −11 and preserved the other fields. Turning
snap-to-grid off and on preserved coordinates and unrelated token
data. Each of the five writes emitted one token-change event per
model. Invalid shapes and offsets, untrusted explicit targets,
missing or stale tokens, duplicate GUIDs, missing owners and
disconnected requests left state unchanged. Neither the frame nor
renderer initialized. The adapter shut down gracefully with exit
code 0.

All twenty prior operation forms passed again. The socket-free
2H.8 fixture checked the exact addressed payload for each opcode
on an implicitly targeted, owned token in Player context. Desktop
rendering and a separately authenticated remote Player remain
unverified. The console used the existing Headless JAR SHA-256
`87F2748ED7FB36A961DDF095131A7AD1ECBADDF736F7A0A7266AF38CFE18E980`.
Local evidence is in
`artifacts/native-token-layout-d9d73c64b46e41a9acbabdfdbcb0b0f0`
and `artifacts/shared-token-2h8-mt8ig9k9`.

## Native token width and height

The two MTScript getters keep native argument and token resolution and
share the existing `Token.getImageBounds(Zone)` calculation. The shared
`NativeContext.tokenZone` entry point uses `requireTokenZone` against
the active native campaign model in Headless. Desktop retains
`Token.getZoneRenderer().getZone()`. No dimension setters use the
new entry point in this increment.

The guarded `startup.py --get-tokens` fixture passed against
`headless-production.jar` SHA-256
`3B9542B77E93B589DCBEBF50883EA686622F4D527F7D5A77656BFB63C663F105`.
Both getters matched pinned native image bounds for a snapped
100 × 100 pixel token and a free-size 45 × 36 pixel token with each
token's map active and inactive. The snapped token's image bounds
would be 200 × 200 on the other map's grid. Instrumented tokens rejected
renderer access and verified the exact owning map passed to the
calculation. The JVM class trace showed neither `ZoneRenderer` nor
`MapToolFrame` initialized. The fixture rejected an unknown GUID,
a duplicate GUID, a stale token reference, a token without an owning
map, and an exact token instance retired from its map.

The prior Increment 7B active-zone binding evidence remains applicable
to that unchanged path. The final JAR passed the socket-free 2H.8
`SyntheticTokenDeltaTests`, the console line and `getTokens` regression,
and graceful shutdown. No new desktop GUI run was performed.

## Explicit map access for drawing getters

The pinned 1.18.9 `DrawingGetterFunctions` registry supplies nine getters
through one dispatcher. Every getter requires a map name or GUID and
a drawing GUID. The dispatcher now obtains the `Zone` through the existing
`FunctionUtil.getZoneFromParam` helper. Desktop still resolves through
the renderer, while Headless resolves from the campaign model. Native
trust checks, drawing lookup, pen reads, geometry, and serialization
are retained. This checkpoint covered only getters. The [drawing batch](#shared-native-drawing-dependencies)
qualifies the setters and miscellaneous operations.

The guarded `startup.py --get-tokens` fixture passed against
`headless-production.jar` SHA-256
`09FECC09369AC60643723B52C159F1A943250F91439A3A46F2061E658466F2F3`.
Two maps contained the same drawing GUID with different native pen
properties and bounds. All 36 results matched the pinned model getters
for explicit name and GUID on active and inactive maps. The test counted
nine native reads of the instrumented map while active and nine while
inactive. An explicit read also worked with no current map. Missing,
empty, wrong-case and unknown map inputs, malformed or unknown drawing
IDs, and a drawing ID supplied with the wrong map were rejected. The
pinned missing-drawing error retains its untranslated message key.
Neither `ZoneRenderer` nor `MapToolFrame` initialized. The console,
token-dimension, and property regressions passed through graceful
shutdown. Native `selectionCompatibility` and the socket-free 2H.8
ownership regression passed separately. The Increment 7B active-zone
evidence was reused.

## Shared native drawing dependencies

The batch used the existing Astra caller inventory and registry.
Signatures for the three function families and their shared
`DrawingFunctions` base were checked with `javap` against the pinned
1.18.9 JAR. Two changes cover the complete set of drawing aliases
affected by these dependencies.

| Shared dependency | Pinned path and authoritative replacement |
| --- | --- |
| Named or GUID-addressed map | Both write and miscellaneous dispatchers used `FunctionUtil.getZoneRenderer(...).getZone()` solely to obtain the native `Zone`. They now use the same `FunctionUtil.getZoneFromParam` as the getters. Headless resolves the explicit zone from the current native campaign through `NativeContext`. Desktop delegates to the original renderer lookup. Drawing membership is resolved inside that zone. |
| Post-operation drawing presentation | `DrawingFunctions.bringToFront`, `sendToBack`, `changeLayer`, `setDrawingOpacity`, `setDrawingName`, and the `refreshDrawing` branch access the desktop draw tree. They share a presentation method that retains desktop draw-tree refresh and the original repaint selection. Headless performs the Java model and server operations without a draw tree or repaint. |

All calls execute through the console and `MapToolLineParser.parseLine()`
on the native application event dispatch thread. The native trust check
runs before map resolution and mutation. Geometry, pen conversion, model
events, and GUID-addressed `ServerCommandClientImpl` messages remain
native. `NativeEvents` applies incoming drawing messages to the client
model. The fixture observed the distinct personal server model and its
`DrawableAdded` and `DrawableRemoved` events.

| Classification | Registered aliases | Observed result |
| --- | --- | --- |
| Works without modification | `getDrawingLayer`, `getDrawingOpacity`, `getDrawingProperties`, `getPenColor`, `getFillColor`, `getDrawingEraser`, `getPenWidth`, `getLineCap`, `getDrawingInfo` | Native values from the addressed drawing. The active and inactive maps contained the same drawing GUID with different data. The returned native `Pen` was passed through a nested expression. |
| Enabled by the shared lookup | `findDrawings`, `movedOverDrawing` | Wildcard and exact-name search and the native intersection result for crossing and non-crossing paths. |
| Enabled by the shared lookup | `setDrawingProperties`, `setPenColor`, `setFillColor`, `setDrawingEraser`, `setPenWidth`, `setLineCap` | Local state changed. Copying required the actual native `Pen`. Later updates preserved the donor pen. The server retained its previous state until explicit refresh. |
| Enabled by lookup and presentation separation | `setDrawingName`, `refreshDrawing`, `setDrawingOpacity` | Name was searchable locally. Refresh sent the edited pen and opacity sent its update immediately. In pinned Java the server handles `UPDATE_DRAWING_MSG` through `Zone.updateDrawable`, which replaces the pen. It kept the old name until the drawing was redrawn by the subsequent native reorder. |
| Enabled by lookup and presentation separation | `bringDrawingToFront`, `sendDrawingToBack`, `setDrawingLayer` | Native Undo/Draw messages yielded the requested order and layer on both client and server. |
| Enabled by the shared lookup | `removeDrawing` | Native Undo removed only the addressed drawing on client and server. |

The guarded, disposable `startup.py --drawing-batch` run passed all 24
aliases against `headless-production.jar` SHA-256
`BFB5D4F2FD879592AE37214F88FFE2857E90873C004E3B1D668A838821A54A10`.
Evidence is under `artifacts/native-drawing-batch-51f0192665fc4c908a045efb116796de`.
The native parser rejected an unknown map and rejected setter and refresh
calls from an untrusted local player. State and server event counters
stayed unchanged across the rejections. The active map's same-GUID
drawing and the inactive map's peer were preserved. The JVM class
initialization trace showed no `ZoneRenderer` or `MapToolFrame`.
RuntimeOwner reported graceful shutdown and Java exit code 0. The
combined offline Gradle `jar compileCompatibilityJava` build passed.

The earlier getter checkpoint remains the evidence for explicit reads
with no current map and the wider invalid-input matrix. This batch
covers simple shapes and one personal session. Grouped drawings,
remote peers, and desktop UI execution were outside the batch. Desktop
delegation was verified in the pinned source. Draw-tree selection and
repainting require desktop presentation. Fog, illumination, and
camera operations have separate view requirements and were outside
the selected dependencies.

## Native shape publication and label state

This batch extends the existing native drawing path through the console.
The previous production artifact reached the native functions, then
`shape.draw()` failed at the frame's map lookup and `hideTextLabels()`
failed at the renderer lookup after setting the native flag. The
[caller assessment](native-function-index/README.md) groups dependencies
by implementation class. The pinned method bodies narrow the actual
affected branches to the callers below.

| Shared dependency | Native callers and adaptation |
| --- | --- |
| Explicit map resolution | `ShapeFunctions.drawShape()` uses the existing `FunctionUtil.getZoneFromParam()` and its `NativeContext` lookup for the required map name or GUID. Desktop still resolves through its renderer. Other cached shape functions do not use this map lookup. |
| Active-map repaint | `shape.draw()`, `showTextLabels()`, and `hideTextLabels()` share `NativePresentation.refreshCurrentMap()`. The existing `DrawingFunctions.updateDrawingPresentation()` also uses it for the repaint requested by `setDrawingLayer()`, `setDrawingName()`, `setDrawingOpacity()`, `bringDrawingToFront()`, and `sendDrawingToBack()`. Desktop still updates its drawing tree in the established order and repaints the active map. |
| Experimental notice formatting | `FunctionUtil.experimentalWarning()` has one pinned caller, `shape.draw()`. Headless submits the same localized, once-per-name notice to the existing native local message path without querying Swing theme colors. Desktop retains its styled notice. |

`shape.draw()` still sends the native `DRAW_MSG` with the explicit map,
pen, and drawable. The server broadcasts and then applies that message, and
the Headless client consumes the echo through `NativeEvents`. The
returned drawing GUID identifies the submission. Client and server
settlement remains asynchronous. The parser runs on the existing Java
EDT under RuntimeOwner's command slot. This batch adds no readiness
transition or synchronization. The text-label commands set the
application-wide `AppState` flag, which the console can read through
`getTextLabelStatus()`. Rendering the labels still requires a viewport.

The production console fixture published a rectangle by inactive map name
and an ellipse by map GUID. The drawing GUIDs, native geometry, layers,
and pen properties matched between client and server. Two server add
events were observed. The active map and existing drawings were
preserved. Unknown shape and map requests left the fixture unchanged.
The local GM and fixture Player contexts exercised the label flag, and
the fixture restored its original setting. Native `shape.create()`,
`shape.list()`, `getTextLabelStatus()`, and `getDrawingLayer()` served as
controls. The existing drawing batch and Gradle native-chat compatibility
test passed. The pinned upstream test tree has no dedicated shape
publication or text-label test.

The fixture initialized neither `MapToolFrame`, `ZoneRenderer`, nor
`ThemeSupport`. Java acknowledged shutdown and exited with code 0.
The production Headless JAR SHA-256 was
`30E23886810AE0F129BC431993E0F19A23AC3915BB50B0739D9591FF343B681B`.
The [function index](native-function-index/README.md) links both fixture
results. Desktop rendering, remote player drawing, and visual delivery
of the experimental notice were outside this validation. Native custom
pen delimiters retain their pinned regular-expression behavior.

## Shared native map metadata

The Astra caller and capability inventories identified map lookups
and desktop refresh calls in the pinned `MapFunctions` dispatcher.
This increment addresses four writes to existing zones. The native
application thread, authenticated macro context, and existing client
and server model remain the execution boundary.

| Shared dependency | Java correction | Registered callers |
| --- | --- | --- |
| Model resolution via a renderer | Reuse `FunctionUtil.getZoneFromParam()` for exact explicit names and GUIDs, and its authoritative current-zone path when the command uses the current map. Desktop lookup still goes through the existing renderer. | `setMapName`, `setMapDisplayName`, `setMapVisible`, `setMapVision` |
| Desktop chrome refresh | Route post-write presentation through `MapFunctions.updateMapPresentation()`. Desktop visibility changes still flush the minimap and repaint the frame. A desktop rename still refreshes the current renderer only if it owns the renamed zone. | `setMapName`, `setMapDisplayName`, `setMapVisible` |
| Connected update sender | `MapFunctions.mapUpdateSender()` checks for a connected Headless session before a write or send. Removing the renderer lookup otherwise lets a detached callback reach a local mutation before the native send fails. Native macro trust still gates each setter. | `setMapName`, `setMapDisplayName`, `setMapVisible`, `setMapVision` |

The Java paths preserve the native zone setters and
`ServerCommandClientImpl.renameZone`, `changeZoneDispName`,
`setZoneVisibility`, and `setVisionType` messages. The first three write
the local zone after the sender check and before sending. An
interrupted native send can still leave a local change. Vision mode changes through the existing
server message and the client's `NativeEvents` receiver. This qualifies
the native mode enum and message path. Lighting calculations, fog and
player views were outside the batch. The scoped
`OfflineLibraryActivation.renameScopedMap` branch remains in use for
reviewed offline grants.

| Classification | Batch result |
| --- | --- |
| Newly enabled | `setMapName` renamed an inactive zone addressed by name. `setMapDisplayName` set the player-facing alias by GUID and repeated the same value without another update. `setMapVisible` changed an inactive zone by GUID and used the current-zone form after an explicit switch. `setMapVision` round-tripped Night, Off, and Day on the current zone. |
| Already worked | `getMapName`, `getMapDisplayName`, `getMapVisible`, `getMapVision`, `getVisibleMapIDs`, `getCurrentMapID`, and `setCurrentMap` verified native readback, filtering, and explicit selection. |
| Genuine graphical requirement | `setMapSelectButton` changes desktop selector widgets. The existing Headless path returned its unsupported-interaction error. |
| Requires a separate shared change | `copyMap` and `createMap` call `MapTool.addZone`, which registers and activates renderers. These paths were inspected in source and remain outside this existing-zone batch. |

The production console fixture `startup.py --map-metadata` checked
separate client and personal server models after each operation. It
observed seven Java `map_updated` events with the addressed zone ID.
Grasslands retained its baseline metadata. The parser rejected an
unknown map, an invalid vision mode, and all four setters under the
fixture's untrusted Player role. The JVM trace showed no initialization
of `ZoneRenderer` or `MapToolFrame`, and Java exited gracefully with
code 0. Desktop behavior was verified in source. A remote player
session and desktop GUI execution were outside the batch.

The combined offline Gradle `jar compileCompatibilityJava` build passed.
The Headless artifact SHA-256 was
`DF3E3EC6FCA1888CB555F4A7BE390288D17AD6FE7B7F1AD90615A5D533A309DA`.
Console evidence is in
`artifacts/native-map-metadata-3c0fe11a051b490aa0cbeab30ac52a15`.
The guarded offline fixture passed its by-GUID authorization and
missing-grant rejection cases on the same artifact. Separate
visibility, display-name, and vision callback attempts were rejected
with the entire native campaign DTO unchanged. Offline evidence is in
`artifacts/native-map-rename-regression-0ba7c2a33ddc4216a1641f10b5b35cb2`.
The historical drawing batch and its limitations remain recorded in
[Shared native drawing dependencies](#shared-native-drawing-dependencies).

The [native function index](native-function-index/README.md) records
all eleven successful console aliases, the graphical rejection, and the
two deferred map-creation aliases with their source dependencies. It
reuses the captured Wiki revisions and version metadata. The Wiki has
no page at the generated `getVisibleMapIDs` URL in that capture.

The [native zone registration implementation and evidence](NATIVE-ZONE-REGISTRATION.md#implemented-windowless-registration)
qualifies `createMap` and `copyMap` through the shared `MapTool.addZone`
boundary. The guarded console fixture covers the sole-empty-Grasslands
replacement, ordinary inactive creation and copying, native fog history,
ordered player-status transmission, the existing owner admission slot,
and a detected partial registration.

## Native coordinates, footprints, and initiative reads

`getTokenX()`, `getTokenY()`, and `getSize()` use the shared owning-zone
lookup and the existing image bounds, grid conversion, and footprint
catalog. `getTokenMap()` and `getTokenMapIDs()` enumerate the running
campaign's maps and keep the native identifier matching, ordering, and
delimited result. `getInitiativeList()` and `initiativeSize()` reuse the
current native map's initiative list. The native initiative-entry filter
takes the existing GM permission as an explicit input on the Headless
path. `getInitiativeHold()` reuses the exact-token initiative reader
and retains the native first-match result.

The guarded `startup.py --get-tokens` fixture passed against
`headless-production.jar` SHA-256
`70A51544F7CF885EDA1BF09572EA2822309096BDE5B13FDD4FC8EE3E04D6D5A0`.
It compared active and inactive console coordinates with native image
bounds and grid conversion. It confirmed four occupied cells for the
large square-grid token, one for the medium token, and gridless status
with available bounds for the free-size token. The initiative fixture
verified empty, single-entry, and ordered three-entry lists, duplicate
token entries, current index, round, holding and raw or null state.
Model snapshots before and after the reads matched. The guarded JVM
trace showed no initialization of `ZoneRenderer` or `MapToolFrame`.

Existing spatial inspection, selection compatibility, and the socket-free
initiative `read-next` regression passed separately. The spatial test
covers unsupported and unsnapped geometry and truncation. The existing
initiative driver, movement, distance and area calculations retain their
previous paths. Desktop delegation was verified in source.

## Shared native movement history

The pinned `TokenMoveFunctions` registers `getLastPath()`, `movedOverToken()`,
`movedOverPoints()`, and `getMoveCount()`. Its dispatcher and path encoder
previously fetched the active renderer to obtain a zone. The dispatcher now
passes the exact owning zone from `NativeContext.tokenZone()` in Headless mode.
Desktop continues to use its active zone. `Token.getLastPath()`, the zone's
grid and units, and `Zone.resolveToken()` supply the native data for path
encoding, intersections, and target lookup. The existing desktop movement-veto
callback still uses the active zone and the same native path encoder.

For snapped `getMoveCount()`, desktop also constructs a navigation walker and
calls `replaceLastWaypoint()`. In the pinned implementation the walker has no
initial waypoint, and its result is unused. Headless skips this walker and
reads distance from the recorded path with the existing
`TokenMoveFunctions.calculateGridDistance()`. Terrain mode still uses
`CellPoint.getDistanceTraveled()`, and free movement retains native distance
calculation and formatting. These are synchronous reads on the existing Java
console execution path under RuntimeOwner's execution slot. They require no
readiness transition and send no campaign updates.

The production console fixture verified all four registered names. It checked
pixel and cell coordinates, cancellation flags, empty paths, snapped and
unsnapped distance, terrain and fraction flags, and recorded and explicit
intersection paths. It used the native `switchToken()` and `setCurrentMap()`
in the same line to query an inactive map with a same-name target on Grasslands.
The native parser rejected untrusted crossing calls, missing token context,
an unknown target, invalid input, and an ambiguous token GUID. Client and server
zone snapshots matched their respective baselines after the test.

The Gradle production build and existing `selectionCompatibility` and
`chatCompatibility` tests passed. The console trace showed no initialization of
`ZoneRenderer`, `MapToolFrame`, or `AStarSquareEuclideanWalker`. Java
acknowledged shutdown and exited with code 0. The production Headless JAR SHA-256
was `B455279567565E2F5BED5AAA52D4905EFCFD1A569E807154FB6DD453F0488CE8`.
The [function index](native-function-index/README.md) links the fixture results.
Desktop movement-veto dispatch and live movement, lighting, and viewport
behavior were outside this readback validation. Prior map-registration and
route-validation evidence remains in its original records.

Final gesture exposure is recorded separately from the movement-history reads.
The [HM-05.3 native final exposure record](HM-05.md#hm-053-native-final-movement-exposure)
traces the post-commit Desktop caller and the shared windowless calculation.
The [HM-05.4 private integration](HM-05.md#hm-054-bounded-fog-enabled-route) combines the native stages using one owner grant and ordered readback. General fog-enabled admission remains restricted.

## Native token creation, copying, and removal

The prior production artifact reached `TokenCopyDeleteFunctions` through
the native console. A disposable `createToken()` call then failed while
fetching the active renderer for the destination map. The pinned caller
inventory and method bodies identified three model dependencies.

| Shared dependency | Affected native callers and reuse |
| --- | --- |
| Destination map lookup | `createToken()` and `createTokens()` share native creation, and `copyToken()` uses the same map resolution. All three resolve the active destination through `FunctionUtil.getZoneFromParam()`. Desktop still uses the active renderer. A copy can read from an explicitly named inactive source. |
| Exact token ownership | Headless `copyToken()` verifies source identity, and `removeToken()` resolves the exact owning map through `NativeContext.tokenZone()`. Duplicate GUIDs fail before publication or removal. Desktop removal still delegates to the pinned renderer lookup. |
| Cell-to-map conversion | The shared `setTokenValues()` uses the already resolved destination and the pinned `Grid.convert(CellPoint)` through the explicit-zone form of `TokenLocationFunctions.getZonePoint()`. Pixel coordinates still pass through directly. Desktop preserves its allocation and coordinate lookup order. |

Native token creation, naming, copying, property assignment, and exposed
area key collision handling still run in Java. The existing
`ServerCommandClientImpl.putToken()` and `removeToken()` apply local model
changes and use native `PutTokenMsg` and `RemoveTokenMsg` messages.
The pinned server queues its own updates on the EDT and assigns new
tokens authoritative Z order. The console runs on the existing Java
execution boundary and RuntimeOwner slot. Command completion and server
settlement retain their native timing. The four entry points keep their
native trusted-macro check. In a bulk create, a later malformed item can
fail after an earlier item was already published.

The production fixture verified cell and pixel placement, single and bulk
creation, single and multiple copies from an inactive map, and removal on
that map with a same-name token on the active map. Copies retained the
source asset and native property data and replaced colliding exposure
keys. The server emitted seven token additions and one removal, and
server and client snapshots agreed after settlement, including Z order.
The Player fixture was denied all four writes. Unknown token and
duplicate GUID cases preserved state. The malformed bulk create kept its
first token in both models. The production build and
`selectionCompatibility` passed, with no frame or renderer initialization.
Java acknowledged graceful shutdown and exited with code 0.

The requested newer source was available at `F:/GitHub/Maptool` at
`00b1565bae4b8e7cdd6594a1ecf5a2a3f725e686`. The 1.18.9 pin has no
equivalent of `ZoneCopyTest.copyThatKeepsIdsKeepsTheExposedAreaKey` or
`copyWithNewIdsKeepsTheExposedAreaKey`. Those newer whole-zone cases
informed the exposure-key assertions. The expected collision behavior
for copying an individual token came from the pinned
`TokenCopyDeleteFunctions.copyTokens()` and `Token(Token)`. The newer
removal path carries the zone from token lookup. This batch reuses the
existing Headless exact-owner check on 1.18.9.

The production Headless JAR SHA-256 was
`6C38E3FB7F2396CFE1D49525B4346269D16CAB926801B0B3A7BED65AC952B785`.
The [function index](native-function-index/README.md) links these results.
This artifact still reached the renderer in both `moveToken()` coordinate
modes. The [following increment](#native-mtscript-token-position-updates)
qualified both modes. Connected peer propagation, desktop UI behavior, and
vision or fog effects on tokens with active sight were outside this batch.
The subsequent [HM-03 closure](HM-03.md#owner-acceptance-and-checkpoint) records the accepted native sight and lighting scope and the remaining Player viewport comparison.

## Native MTScript token position updates

Pinned `TokenLocationFunctions.childEvaluate()` requires native macro trust
and accepts two through four arguments. `moveToken()` parses integer X and Y,
defaults to pixel coordinates, and resolves the explicit token or current
macro token through `FunctionUtil.getTokenFromParam()`. For a cell move,
desktop gets its active renderer's grid and calls `Grid.convert(CellPoint)`.
For pixel input, the token renderer supplies the zone for
`Token.getImageBounds(Zone)`. The function subtracts the difference between
the image-bounds origin and the model position, including the native
footprint and anchor rules.

Headless resolves the exact owning zone with `NativeContext.tokenZone()`
before either conversion. It passes that zone to the existing native
coordinate helper and pixel-offset calculation. This also supports a
token held in the macro resolver after the active map changes. Desktop
still uses its original sources for each mode.

Both modes call the existing `ServerCommandClientImpl.updateTokenProperty()`
with `Token.Update.setXY` and two integer values. The ordinary Headless
sender keeps its session, owning-zone and light-invalidation checks.
`Token.updateProperty()` sets X and Y, records the preceding model
coordinates and emits `TokensChanged`. The sender then sends
`UpdateTokenPropertyMsg` addressed by zone and token GUID. The already
admitted native server queues application on the EDT and forwards the
message to peers other than the sender. Its pinned property-message
handler adds no movement-rule evaluation. The empty string reports native
command completion. The server and peer settle asynchronously. Java console
execution and RuntimeOwner's existing slot retain their ordering.

### Pointer movement and preview

The direct MTScript update preserves the existing `lastPath`. Interactive
movement follows a separate path through `PointerTool` and
`ZoneRenderer.commitMoveSelectionSet()`. Pointer movement uses policy and
movement locks, path restrictions and the selected footprint. Commit
stops the drag, derives and stores paths, moves the drag anchor, and
publishes a full token before checking `onTokenMove` and, where applicable,
`onMultipleTokensMove`. The veto path can publish a restoration. Existing
Headless preview and measured or verified route movement continue to
use `NativePathSnapshot`, the bounded native A* walker and their own
movement policies. The macro's direct position update does not enter
those paths.

### Production verification

The production console fixture used a multi-cell square token, a horizontal
hex map, and an isometric map for cell moves, plus free gridless and
grid-aligned square pixel moves. All five emitted the expected native
GUID-addressed `setXY` payload, and client, personal server and a second
in-memory native connection agreed after settlement. The peer used the
pinned client property handler. All three models emitted their expected
token events and retained the original path and unrelated token property.
With MBL and VBL at the cell destinations and a discoverable native veto
macro, the direct position updates still completed. This matches the
pinned MTScript path. Separately, the existing guarded `no-handler` and
`veto` movement cases passed for route-based movement.

Duplicate ownership, a fixture Player's untrusted call, and invalid
coordinate input failed before mutation. An injected failure after local
application and before transmission left the client at its new position
and the server and peer at their prior position. The fixture closed the
peer connection and the runtime acknowledged graceful shutdown with
exit code 0. The class trace showed no frame, zone renderer, or A* walker
initialization during the production macro run.

The Gradle production build, selection compatibility, native token
lifecycle and movement-history regressions passed. The isolated
pathfinding rerun passed 64 route cases, 16 adaptive-window comparisons,
movement preview, safety and reachability. The historical Drann Quays
work remains read-only route evidence. Desktop interaction, an external
TCP peer, and failures after server receipt were outside this run.
The Headless JAR SHA-256 was
`B9A08FB8F84878DA95066909ADE5372C84353451E81E6226961CE3592420E8F0`.
The [function index](native-function-index/README.md) links the fixtures.

## Native application and overlay readbacks

The previous production artifact failed `getInfo('map')` at the active
renderer lookup, `getInfo('client')` at the full-screen query, and
`isOverlayRegistered()` at the Headless presentation guard. The pinned
source and existing caller inventory identify three reusable boundaries.

| Dependency | Native callers and correction |
| --- | --- |
| Active map lookup | `getInfoFunction.getMapInfo()` serves `getInfo('map')` and `getInfo('zone')`. It now uses `FunctionUtil.getZoneFromParam()` for the current `Zone`. Native visibility and trusted-only fields keep their existing checks. |
| Campaign map enumeration | `getInfoFunction.getInfoOnTokensOfType()` serves the two trusted inventory sections of `getInfo('client')`. It now uses `NativeContext.zones()`. The model supplies registered maps in Headless mode and desktop retains renderer order. Native prefix matching and version fields are preserved. |
| Desktop presentation readback | `NativePresentation.desktopOverlayPanel()` is shared by `getInfo('client')`, `isOverlayRegistered()`, `isOverlayVisible()`, `isOverlayLocked()` and `getOverlayProperties()`. Headless reports zero for full-screen and overlay flags, empty client presentation collections, an empty string for a missing named overlay, and an empty array for the wildcard query. Desktop uses its existing registries and name matching. The ordinary overlay queries keep native arity and internal-name checks. The controlled offline callback retains its existing restrictions. |

The queries run synchronously on the existing Java console EDT under
RuntimeOwner's execution slot. They publish no campaign messages or
readiness transitions. The fixture verified visible and hidden maps,
trusted and untrusted readback, inactive library and image tokens,
all four overlay reads, and reserved-name and visibility-write rejection.
An already working `isFrameVisible()` call was a control. The existing
`getInfo('campaign')`, `getInfo('server')`, `getInfo('functions')` and
`getInfo('debug')` branches also passed. Client and server zone snapshots
matched their respective baselines after the session.

The pinned and newer `GetInfoFunctionTest.debugInfo` tests have the same
substantive assertions. The console fixture reused their native diagnostic
field checks without recording machine-specific values. The injectable
provider test `setSysInfoJsonProvider` and the desktop preference and
theme behavior remain unchanged. The requested newer checkout was found at
`F:/GitHub/Maptool` at `00b1565ba`. It has no dedicated test for the
map/client forms or the overlay queries.

The production build, macro discovery, selection, map metadata, and the
existing closed-frame, rejected-dialog and reserved-name callback tests
passed. The frame, zone renderer and overlay panel did not initialize.
The `isFrameVisible()` control read the existing HTML frame registry
without opening a window. Java acknowledged graceful shutdown and exited
with code 0. The [function index](native-function-index/README.md) records
the evidence for Headless JAR SHA-256
`447EA0E8A2DA20ABF881526296D0325E65A1C9A57712E165D797DCB9C5C72626`.
Desktop panel behavior, `getInfo('theme')`, and actual overlay lifecycle
were outside the runtime test.

### Remaining dependency boundaries

Macro-link execution still couples native target lookup to the active map,
selection and chat identity in `MacroLinkFunction.runMacroLink()`. Its
existing dispatch and offline callback rules need separate treatment.
Initiative membership and navigation still depend on panel permissions
and list-event ordering. Interactive dialogs, overlay creation and
scripting, and viewport operations require real presentation or an
explicitly defined alternative interaction.

### HM-03 preparation

[HM-03 source review](HM-03.md) supersedes the initial condition mapping.
The pinned conditional dispatcher ignores `exposed`. Only the dedicated
exposure aliases enter that filter. Player viewport membership also
depends on current sight when vision is enabled.

| Native dependency | Registered callers and existing Headless evidence |
| --- | --- |
| Viewport membership | `FindTokenFunctions.getTokenList()` uses `ZoneRenderer.getVisibleTokens()` for the visible condition in `getTokens()` and `getTokenNames()` and the direct `getVisibleTokens()` and `getVisibleTokenNames()` aliases. The native renderer derives membership from the token layer and viewport bounds. Headless explicitly reports this renderer condition as unavailable. Full-condition acceptance needs to account for that viewport input separately from sight and fog. |
| Fog exposure | `FindTokenFunctions.ExposedFilter` calls `Zone.isTokenVisible()` for `getExposedTokens()` and `getExposedTokenNames()`. With fog enabled it reaches the renderer's player view and combines exposure history against the footprint. Reuse evidence from `NativeVisionTests` and `NativeGameplayFogTests` for stored global and token fog and its changes. Player-specific parity still needs the effective role, ownership, individual-FOW policy, and the sight-token selection for that zone. |
| Calculated sight and illumination | `canSeeToken()` and `isVisible()` access `ZoneView.getVisibleArea()`. `getIllumination()` reads disjoint light and darkness areas with the renderer's current `PlayerView`, or builds the explicit view from the supplied token list or JSON null. `NativeVision` and `NativeVisionTests` cover bounded topology point samples and stored sight and light facts. Full validation needs effective role, sight tokens, bounds, lighting style, lights, topology, fog, and the invalidation lifecycle for the target zone. |

The stored light-source filter and the qualified `setMapVision()` metadata
update provide no runtime evidence for the full visibility calculation.
These findings record the state before HM-03 implementation. The owner later accepted the demonstrated native, non-viewport scope. See [HM-03 closure](HM-03.md#owner-acceptance-and-checkpoint) for integrated sight and fog evidence, the viewport limit, and remaining connected and persistence work.

## Native distance, range, and area

The MTScript distance path uses `NativeContext.tokenZone` for exact
ownership, then the pinned `TokenLocationFunctions.getDistance` body.
The range filter uses its inclusive limits and source exclusion. The
area filter uses native cell conversion and `isTokenAtXY`, retaining
its existing source-relative offsets and unused `metric` field. An
explicit filter source is resolved on the selected filter map. The
Headless omitted-source path initially used the native variable resolver's
token context. [HM-03.4](HM-03.md#hm-034-native-viewport-and-impersonation-context) gives persistent native command identity precedence when present. Desktop retains command-panel impersonation.

The guarded console fixture passed on `headless-production.jar`
SHA-256 `45A579886F1978B7260899C6946A607D748C7640006872AB79CEE1257FF10B50`.
It checked both footprints in the distance calculation, the personal
server's default metric and explicit square metrics, unit scaling,
inclusive range limits, and inactive-map filters. Area checks covered
multiple offsets, overlap away from a multi-cell token's anchor, and
gridless image bounds. It also checked the native center-distance
branches, execution-context source selection, and missing, stale,
ambiguous, or wrong-map identities. Neither `ZoneRenderer` nor
`MapToolFrame` initialized. The Java build, native spatial and
distance regression scenarios, existing console regressions, and
graceful shutdown passed.

At this checkpoint the gridded `getDistanceToXY` branch was guarded.
The subsequent [unrestricted measurement increment](NATIVE-PATHFINDING.md#unrestricted-coordinate-measurement-integration)
qualified gridded native console execution separately.

## Connected File menu transition boundary

HM-02 acceptance covers blank and reviewed-archive personal GM startup, not
Desktop File Connect or Disconnect. The [HM-06.4 investigation](HM-06.md#hm-064-native-connect-and-disconnect-investigation)
traces pinned Desktop native session transitions and the historical connected
`StageOne` client. A connected adapter's initial authentication/campaign
event and a personal application's startup readiness are distinct completion
contracts. The proposed application transition must settle native campaign,
map, assets, player and roster before admitting MTScript; File Disconnect
must establish the subsequent native personal session. No connected
application transition was implemented or validated in this increment.

## Build and compatibility direction

Use one Gradle Java project, the upstream 8.5 wrapper convention, Java 21,
the existing dependency resolver and generated sources for the current
version-pinned overlay plus the renamed walker sources. Keep version, trusted dependency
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

**Historical branch plan.** At the time of that review, Headless main at `3afd3a0` was ten commits ahead of its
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

**HM-06.4A connected application transition.** The application-owned
`file_connect_to_server` request closes the settled personal session inside
the existing RuntimeOwner operation slot, then uses MapTool's native remote
client and handshake. Campaign/roster events are applied on the EDT before
map selection. The native `ZoneLoading` and `ZoneLoaded` listener sends two
player-status frames; Desktop's server handler applies them without a reply,
so local loaded state is the client completion boundary. Map images use
MapTool's native asset transfer manager and handler with frame refresh guarded
by frame presence. The focused disposable server observed both status frames
and the asset request. The command reports an unavailable application on
failure after personal teardown; it does not claim rollback. RuntimeOwner
projects connection events to attached controllers without a second native
connection. [HM-06.4A evidence](HM-06.md#hm-064a--interactive-direct-native-connection-owner-review)
distinguishes implemented transitions from still pending MCP end-to-end and
owner Desktop acceptance.
