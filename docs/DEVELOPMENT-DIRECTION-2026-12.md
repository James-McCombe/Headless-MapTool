# Headless MapTool development direction

This direction carries forward the December 2026 F15 checkpoint. Use
[AGENTS.md](../AGENTS.md) for session rules, the [development guide](DEVELOPMENT.md)
for engineering workflow, and the [testing guide](TESTING.md) for validation.

## Product objective

### Authoritative startup objective and MVP

Desktop MapTool and Headless MapTool must reach equivalent native
application states when startup completes. Desktop MapTool 1.18.9 is the
initial reference. The ownerâ€™s screenshot of [Default]-Grasslands with
Anonymous User (GM) illustrates the target. Acceptance compares the
underlying native state and behavior.

A fresh local Headless launch must automatically reach a usable blank
campaign. The MVP requires all of the following.

- Native application services, the parser and applicable commands are
  available. Required built-in libraries and asset services are initialized.
- The native basic campaign exists. Default Grasslands is installed,
  selected and loaded with its correct bundled asset.
- The native personal client and server are operational. The native local
  GM is adopted, the roster is established and player-zone state reflects
  the selected, loaded map.
- Required campaign and map callback phases have settled. A blank
  campaign can legitimately have zero eligible handlers.
- In-scope native operations are usable through Headless interfaces.
  One authoritative overall Ready signal confirms that these conditions
  hold. ApplicationReady and detached map-load status are intermediate
  milestones. Acceptance requires no graphical windows or Swing
  presentation dependencies.

Outside the initial MVP, unless a demonstrated native dependency requires
them, are Swing windows, panels and menus, rendering, full audio,
preference-management UI, recovery and recent-campaign dialogs, arbitrary
saved-campaign loading, full asset transfer, optional desktop services,
wholesale replacement of graphical subsystems, and advanced monitoring
or additional controller infrastructure.

The [startup reconciliation](STARTUP-RECONCILIATION.md) is the cumulative
desktop-versus-Headless startup map. The [development guide](DEVELOPMENT.md)
governs goal alignment and scope changes.

### Broader product direction

> We don't need to teach Headless how PF2E works. We need to make Headless
> capable of running PF2E, and let the AI discover how PF2E works.

The primary goal is **native MapTool compatibility without a graphical
client**. Headless should make the same underlying commands, macro
interactions and framework operations available to other consumers. The
[architecture record](ARCHITECTURE.md) describes the current implementation.

| Component | Responsibility |
| --- | --- |
| MapTool | Owns native game execution, authentication, roles, User Access Level, permissions, server routing, authoritative campaign state, datastores, macros, libraries and framework execution. |
| Headless | Discovers native capabilities and invokes native operations with the context they need. Supplies windowless interaction, presentation capture and input support where required. |
| MCP | Exposes generic Headless capabilities to AI consumers. |
| AI | Discovers framework capabilities and rules, chooses workflows, and orchestrates operations within the applicable authority. |

Headless discovery should cover GM, campaign, token and library macros,
JavaScript and MTScript functions, native MapTool functions, maps, tokens,
and campaign and datastore information. Keep the connected Java model
transient and independently maintained from incoming events and
authoritative refreshes. Send compact observations and let consumers
request details under their permissions.

PF2E is a real-world acceptance framework. Keep PF2E workflows and
assertions with framework consumers so vanilla MapTool, other frameworks
and custom campaigns use the same generic interfaces.

## Priorities

HM-02.4 establishes the native personal-session prerequisites. HM-02.5
exposes native readiness through the owner. The next decision is MVP
acceptance for the agreed caller-facing operations. The Gradle foundation
and Compendium qualification are reusable evidence. Button exposure and broader framework work remain
deferred unless they close a demonstrated MVP dependency.

1. Exercise real workflows early and remove demonstrated graphical
   dependencies at their native seams. Candidates include command input,
   Swing and JavaFX, frame and renderer lookups, modal input, focus, and
   UI-coupled player, campaign and callback context.
2. Preserve native preparation of dialogs, frames and overlays. Capture
   the resulting output and metadata. Add faithful input, form and
   callback support where a workflow requires it.
3. Expose qualified generic discovery, execution and presentation through
   MCP. Keep rules, workflow decisions and AI conveniences at the
   consumer boundary.
4. Use multiple framework and vanilla cases as support expands. Identify
   shared native compatibility improvements suitable for upstream.

These are development objectives. Each result is limited to the operation,
artifact and environment actually validated.

## Increment status

| Increment | Status | Result or next decision |
| --- | --- | --- |
| 1 | Accepted | Native offline PF2E Credits through the parser and frame5 capture, committed at `3afd3a0761d646a9b48ad47675c083225c2f2ea7`. [Evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#increment-1-offline-library-macro) |
| 2 | Accepted | Generic Java macro and function discovery. [Native interface](PROTOCOL.md#macro-and-function-discovery) |
| 3 | Accepted | Four generic MCP discovery tools exercised through the SDK consumer. The MCP checkout retains the consumer guide and `artifacts/increment-3` evidence. |
| 4 | Completed | Explicit production artifact selection is implemented in the MCP consumer. Consult the MCP consumer evidence before claiming connected qualification. |
| 5 | Accepted | Reviewed native offline PF2E initialization and discovery. [Offline evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#native-lifecycle-boundary-after-offline-discovery) |
| 6B | Completed | Native connected registration continuation and socket-free namespace setup. [Sender evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#namespace-only-continuation) |
| 6C | Accepted | Disposable host applied namespace creation and the Boolean marker. [Host evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#connected-namespace-setup-accepted-on-a-disposable-host) |
| 6D | Accepted | Disposable host retained the first native `onFirstInit` write, STRING `gameSystem = pf2e`. [Host evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#first-connected-framework-property-accepted) |
| 6E | Accepted | Disposable host retained `image_dict` as a native JSON object. The callback stopped at that effect. [Host evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#connected-image-dictionary-accepted) |
| 7 | Completed | Traced native GM button activation to desktop dependencies. No activation was attempted in this investigation. |
| 7A | Accepted | Actual native Compendium button advanced past command input lookup and stopped at current-zone renderer lookup. [Boundary evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#native-gm-button-command-input-boundary) |
| 7B | Accepted | Actual native button advanced past the renderer lookup and stopped at the native player lookup. This qualifies the zone adaptation through that boundary. [Boundary evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#native-gm-button-current-zone-boundary) |
| 7C | Completed | The native personal session supplied GM context. The button reached command submission and the parser, and captured the Compendium frame. Subsequent native chat formatting still requires a desktop command panel. [Evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#native-personal-session-and-compendium-capture) |
| 8 | Completed | Windowless application services initialized independently. The actual Compendium button completed native chat output and F capture. [Evidence](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#windowless-application-startup-and-native-chat) |
| Startup and Gradle | Completed | Reconciled the desktop and Headless paths and established the 1.18.9 development build. |
| 9 | Completed | Shared application startup precedes production session creation. Application mode reports readiness and supports status and shutdown over IPC. [Startup record](STARTUP-RECONCILIATION.md#increment-9-shared-application-startup) |
| 10 | Completed | Detached native campaign installation and replacement use the shared application runtime and passive token reconciliation. [Lifecycle record](STARTUP-RECONCILIATION.md#increment-10-detached-campaign-installation) |
| 11 | Completed | Passive native archive preparation is bound to the installed campaign and fenced across replacement. [Lifecycle record](STARTUP-RECONCILIATION.md#increment-11-campaign-bound-library-preparation) |
| 12 | Completed | Explicit native registration and disposal of a reviewed callback-free prepared library in a detached campaign. [Registration record](STARTUP-RECONCILIATION.md#increment-12-native-registration-and-disposal) |
| 13 | Completed | Qualified a reviewed native `onFirstInit` callback, linked JavaScript, verified datastore output and failure cleanup under one campaign owner. [Callback record](STARTUP-RECONCILIATION.md#increment-13-native-initialization-callback-and-linked-resource) |
| 14 | Completed | Qualified reviewed MTScript `onFirstInit` and `onInit`, native re-registration with retained data and a new context, guest failure and campaign replacement. [Lifecycle record](STARTUP-RECONCILIATION.md#increment-14-native-oninit-and-repeated-initialization) |
| 15 | Completed | Qualified a reviewed direct JavaScript `onInit`, mixed-language order, trusted context and resolver binding, re-registration, replacement and guest failure. [Lifecycle record](STARTUP-RECONCILIATION.md#increment-15-native-javascript-initialization-events) |
| 16 | Completed | Qualified native JavaScript and MTScript first and ordinary initialization, flag timing, first-handler failure, disposal, and fresh preparation. [Lifecycle record](STARTUP-RECONCILIATION.md#increment-16-native-javascript-onfirstinit-and-failure-semantics) |
| 17 | Completed | Qualified a late native MTScript failure after confirmed writes, distinguished partial state from owner disposal, and recovered through fresh preparation in the same JVM. [Lifecycle record](STARTUP-RECONCILIATION.md#increment-17-partial-native-initialization-and-recovery) |
| 18 | Completed | Qualified a partial failure while `needsInit` remained true, ordinary callback suppression, fresh recovery, and the EDT ownership and pending-operation boundaries. [Lifecycle record](STARTUP-RECONCILIATION.md#increment-18-partial-first-initialization-failure) |
| 19 | Completed | Qualified shutdown during native resource loading, callback drain, lookup failure, settlement, and owner cleanup before process exit. [Shutdown record](STARTUP-RECONCILIATION.md#increment-19-shutdown-during-native-resource-loading) |
| 20 | Recommended | Qualify the drain-deadline path when a native resource never settles, including ownership protection, diagnostics and process exit status. |
| 8 follow-up | Deferred | Qualify a generic Headless command for native button activation before exposing it through MCP. |
| Connected expansion | Deferred | Select remaining initialization effects, peer execution, remote presentation and wider connected regressions when the affected workflow calls for them. |

## Independent interactive UAT launcher

Implementation complete. Automated validation passed. Interactive UAT was initially deferred and later passed for all three scenarios in HM-04.5A. This is supporting infrastructure for the accepted HM-03 checkpoint. The gap is repeatable access to the existing application, rather than a difference in native state. The reviewed `main` baselines were Headless `9cfad01934087f1876895ad815a59be3dd80d9c6`, MCP `ed4e12f9024f532f0224318c76600260cf9da373` and Standalone `e37818c2f484721c0bba508540fe6e0de890ad0b`. Headless and MCP matched the published `origin/main` tips. Standalone has no upstream. All three were clean before this documentation update.

### Reuse and scope

- The ignored `artifacts/console-uat-myc16hsl/launch.py` already provides an interactive Windows terminal with a real console, a one-time operate grant and a private owner shutdown handle. The HM-03 owner `launch.py` copies reuse that sequence for scripted phase checks, fixtures and evidence. In particular, the two HM-03.6 copies are identical and drive a scripted console session. The scripts hardcode workstation paths, use their own directory as a one-shot session root, and assemble the classpath locally. Some use test inputs or capture console output. They wait until readiness before launching the console. Reuse the interactive pattern as the basis for a maintained entry point.
- Headless owns the launcher, scenario selection, verified native artifacts and the existing Java 21 offline guard. MCP owns RuntimeOwner, its Java child supervision and readiness notifications, the owner pipe and the interactive console. The launcher starts the two executables and keeps the private owner input open. Standalone has no role in this workflow. The detached startup, blank personal startup, Java command parser, access checks and shutdown remain with their existing owners. [Headless run procedure](GRADLE.md#run-the-application) Â· [RuntimeOwner contract](../../Maptool%20MCP/src/MapTool.RuntimeOwner/README.md)
- Prefer the accepted Gradle package and external standalone engine for this launcher. Reuse the pinned Gradle input identities and compatibility report to check the explicitly selected, trusted output and its matching compatibility build. Verify the production JAR SHA-256 against the selected report, verify the engine against the existing 1.18.9 pin, and record the compatibility guard build identity. Use the verified classpath in its existing order. For the published checkpoint, the accepted JAR SHA-256 is `4938C78C011F3C9A3FE9E9D5FC02EB402778D9DE6C5BE448D0A54EE017329689`. The separate legacy `ProductionArtifact.ps1` resolver verifies a `BuildProduction` class tree and companion manifest. `Start-NativeProduction.ps1` starts a Java JSON-lines endpoint directly, so it is not the interactive owner entry point. The first launcher should use one verified packaging path.
- The current fixture profiles under `src/MapTool.Headless.Java/src/isolatedHost/fixture-profiles` authorize archive preflight. Scripted console fixtures inject test data and sometimes override role or authority. Neither supplies a reusable interactive campaign preset. Existing native DTO installation and reviewed library preparation have narrower contracts than `.cmpgn` startup. Arbitrary archives, persistence, framework initialization and fixture authority overrides stay out of the first launcher. [Reviewed fixture archive preflight](../src/MapTool.Headless.Java/README.md#reviewed-fixture-archive-preflight)
- Connected GM startup exists through the separate native client and MCP path. RuntimeOwner currently requires `--mode application`, which rejects connected startup settings. The direct native console requires `MAPTOOL_GM_PASSWORD`; the existing masked Windows prompt belongs to the MCP host's connected workflow and the legacy console has its own masked input. Keep credential acquisition in those existing entry points. The proposed offline launcher accepts no credentials and gives its children a clean environment, excluding inherited connection, grant, approval and JVM override settings. Connected GM and authenticated Player are unsupported launcher scenarios.

### Implemented Windows workflow

The [permanent Python entry point](../scripts/launch-uat.py) uses command-line presets and path options for the existing blank personal startup and services-only startup. It creates an isolated session, checks the trusted native JAR and engine against the compatibility report and the pinned lock, records the offline guard identity, and starts RuntimeOwner with its original native lifecycle. The console attaches with the existing one-time operate grant and native runtime notifications. The launcher uses the existing owner shutdown handle when the console exits or the launcher is interrupted. RuntimeOwner's exit status reports whether native cleanup was confirmed. [Prerequisites and copyable owner UAT](../README.md#independent-interactive-uat-on-windows)

### Launcher validation

- The permanent entry point passed help, missing and invalid arguments, missing or mismatched production artifact, and wrong engine identity checks. These rejected inputs stopped before startup.
- Two blank-campaign launches and one services-only launch passed via the real RuntimeOwner and console. The blank runs observed startup progress, the expected early campaign rejection, native Ready, Default / Grasslands, an empty JSON token array, and a native error from malformed JSON. The services-only run reached application readiness with no personal connection. All runs used distinct session roots and pipes. Detach produced native shutdown acknowledgment, Java exit code 0, and adapter cleanup evidence. A process check found no remaining console, owner or Java process from the three sessions.
- The existing held-startup RuntimeOwner fixture passed success, classified startup failure, abrupt JVM exit, startup cancellation and services-only cases. This fixture exercises early admission and owner cancellation with a controlled native startup hold. Interactive Ctrl+C remains an available owner check.
- Local evidence is under `artifacts/interactive-uat/` and `artifacts/uat-startup-validation-97740dbeb4b9482a9caaca7ad96ab06f/`. The qualified Gradle JAR was reused. No unrelated HM-03 suites were run. The later [HM-04.5A owner UAT](HM-04.md#hm-045a-owner-uat-and-status-consistency) accepted all three scenarios.

## HM-04 native campaign archive lifecycle

Desktop-first investigation complete. HM-04.1 inspection, HM-04.2 callback-free personal GM replacement and HM-04.3 authorized new-file save supplied the accepted baseline. HM-04.4 passed fresh-runtime reopening, asset and datastore restoration, and fog persistence using the unchanged production JAR. HM-04.5 passed automated archive startup through the independent launcher and RuntimeOwner for both reviewed callback-free archives, with existing preset regressions, early command admission checks and verified shutdown. HM-04.5A accepted independent owner UAT for all three scenarios and reproduced both status observations. Both fields match their native contracts. The owner accepted HM-04 within its demonstrated callback-free personal GM scope, and its [checkpoint](HM-04.md#milestone-closure-and-checkpoint) is published. [Fresh-runtime evidence](HM-04.md#hm-044-fresh-runtime-save-and-reopen-results) Â· [Launcher integration evidence](HM-04.md#hm-045-launcher-campaign-archive-integration)

## HM-05 native movement exposure and subsequent milestones

The [HM-05.3 final exposure record](HM-05.md#hm-053-native-final-movement-exposure) covers Desktop's final reveal in both native exposure modes and the isolated personal GM qualification. The owner approved the persistent effects for [HM-05.4 bounded fog-enabled movement](HM-05.md#hm-054-bounded-fog-enabled-route) in the disposable personal GM qualification. The existing grant owns waypoint effects, movement and final exposure through ordered terminal verification. Public fog-enabled routes remain restricted. The [owner Desktop UAT](HM-05.md#owner-desktop-uat-results) passed the required personal GM comparisons. HM-05 is owner-accepted within its demonstrated bounded personal GM scope and its [two-commit checkpoint](HM-05.md#milestone-closure-and-checkpoint) is published. Independently authenticated Player movement and broader native callback compatibility remain unqualified.

The owner-approved roadmap after HM-05 is:

- HM-06 accounts for every actual File menu entry in pinned Desktop MapTool 1.18.9. Equivalent console commands invoke the same native operation and preserve application mode, permissions, confirmations and unsaved campaign changes. The [completed inventory](HM-06.md) found 16 fixed non-macOS action leaves, 15 on macOS, plus up to nine recent-campaign entries. HM-06.1 passed [owner interactive UAT](HM-06.md#hm-061-owner-interactive-uat) using the historical `file new` spelling. HM-06.2 qualified restricted Open for two reviewed callback-free archives in a personal GM session. HM-06.2B changes the current console spelling to `file_new` and `file_open`; [combined owner UAT](HM-06.md#hm-062b-combined-owner-interactive-uat-results) confirmed the functional steps and recorded one verbose terminal output finding. The HM-06 milestone remains open.
- HM-07 adds hierarchical help and wildcard discovery for application commands and native MTScript functions, including `list file_*`, `list a*`, `list *token*`, `help file_new`, and `help file_open`. Use the existing native registry and canonical function index for signatures, documentation and compatibility information.

HM-06.2A console presentation is implemented and focused automation passed. Human terminal sessions default to concise output; `verbose on/off`, `verbose`, and launcher `--verbose` control diagnostic presentation without changing native results or RuntimeOwner event delivery. Redirected automation retains the prior JSON contract. [Automated evidence](HM-06.md#hm-062a-console-presentation-and-validation) and [combined owner UAT](HM-06.md#hm-062b-combined-owner-interactive-uat-results) confirm the requested behavior. The owner UAT also observed one interleaved verbose terminal JSON line; retained JSONL records are intact. Record `verbose` as a console presentation command for HM-07 discovery, not as an MTScript function.

HM-06.2B adopts snake_case for Headless application console commands. The current `file_new` and `file_open` syntax routes to the same native operations; the unpublished space-separated spellings are rejected with usage guidance. Future `file_save` and `file_save_as` are naming examples only. The [combined owner UAT](HM-06.md#hm-062b-combined-owner-interactive-uat-results) confirmed reviewed Open, dirty cancellation, concise and verbose switching, native JSON output, representative New cancellation, logs and shutdown. Historical acceptance records retain their originally tested syntax. No native failure was observed.

HM-06.2C corrected the owner-observed verbose terminal interleaving at the Console-local stdout/stderr presentation boundary. A shared record writer applies only when both streams attach to an interactive terminal; redirected machine-readable streams, RuntimeOwner, Java and retained JSONL are unchanged. The concurrent writer test passed 200/200 records; repeated real-terminal runs produced 97/97, 61/61 and 77/77 parseable displayed JSON records with graceful shutdown. The [targeted owner terminal UAT](HM-06.md#targeted-owner-terminal-uat) passed: three verbose status calls had complete records, concise status remained readable after `verbose off`, and shutdown was confirmed. HM-06.2 through HM-06.2C are owner-accepted within their demonstrated scopes. Predictive autocomplete and advanced line editing remain deferred.

## HM-06 native File menu parity

**HM-06.1 owner UAT passed; HM-06.2 through HM-06.2C are owner-accepted within their demonstrated scopes.** The pinned 1.18.9 `AppMenuBar` and `AppActions` inventory accounts for every fixed action, both submenus, dynamic recent-file entries, separators, and macOS Exit relocation. Of 16 fixed non-macOS action leaves, ten remain partially supported across all modes, two need a console interaction over non-viewport functionality, two are genuinely renderer-based screenshots, one native repository export is not exposed, and Player Database remains unverified. Current `file_new` and reviewed `file_open` use the live personal GM campaign replacement boundary. See the [complete action mapping and evidence](HM-06.md). Same-GUID reopening, other modes and File menu operations remain open; no general archive write is authorized.

**HM-06.3 investigation completed; its design was implemented in HM-06.3A.** Pinned Desktop File Open has no same-GUID restriction. The historical Headless guard rejected a decoded campaign with the active GUID because its accepted replacement settlement previously used a changed GUID as part of the proof. [The investigation](HM-06.md#hm-063-same-guid-file-open-investigation) identified existing campaign-object identity, native server adoption, loaded-status ordering, map/image completion and GM roster as the reusable completion evidence. The investigation itself made no production change or archive write.

**HM-06.3A implemented and focused validation passed; owner UAT pending.** The shared live replacement accepts a new Campaign object with the same GUID and requires fresh personal-server Campaign object adoption after native loaded-status ordering. Reviewed File Open preserves native filename/recent state and classifies failures after possible publication as uncertain even when the GUID is unchanged. [Focused native, RuntimeOwner and regression evidence and owner UAT instructions](HM-06.md#hm-063a-same-guid-replacement-implementation-and-focused-acceptance) use JAR SHA-256 `5F89DCCBE7C3216A557E8CD7DA8F348DBF11383A768C698DF5FC690CF956FBE8`. HM-06 remains open for owner review and the remaining menu actions.

**HM-06.P1 installed development UAT candidate.** Version `0.1.0-dev.4`
packages the qualified Headless Java runtime with matching Console and
RuntimeOwner Release outputs under `F:\Headless-Runtimes\headless\`. Its
independent blank-campaign smoke passed native readiness, personal GM,
MTScript JSON, command recognition, verbosity and shutdown checks. See the
[package provenance and commands](DISTRIBUTION.md#hm-06p1-interactive-development-runtime).
The package is available for owner experimentation while repository builds
continue; HM-06.3A owner UAT remains pending. Next priority: native Connect
to Server and Disconnect, then connected MTScript visual testing. Predictive
autocomplete remains deferred.

**HM-06.4A direct native connection implemented; owner review pending.**
HM-06.4B has focused connected native `getTokens('json')` and `getProperty` reads plus one server-verified native property update and one direct `moveToken` against an exact disposable GM fixture. The mutation rejection was confined to the fixture's earlier heartbeat-only admission policy. Interactive Direct entry and attached MCP observation remain pending qualification. See [HM-06.4B](HM-06.md#hm-064b--connected-native-execution-qualification-in-progress).
Pinned Desktop Connect/Disconnect transitions, earlier native GM connectivity,
and the current application/RuntimeOwner boundary are reconciled in
[HM-06.4](HM-06.md#hm-064-native-connect-and-disconnect-investigation).
The first focused implementation provides interactive `file_connect_to_server`
without command arguments or persisted credentials. A disposable native
loopback GM connection and console cancellation passed; native map images,
player status and clean shutdown were observed. Native LAN discovery remains
pending because its asynchronous scan and selection lifecycle requires a
separate focused qualification. Connected MTScript and File Disconnect
follow in focused increments. The installed
`0.1.0-dev.4` candidate remains unchanged. Publish a subsequent version
only after connected qualification and owner acceptance. HM-07 help,
predictive autocomplete, newer-version research, combined fork integration,
shared upstream PRs and Dustin server-package collaboration remain deferred.

## HM-02 desktop startup parity

| Increment | Status | Scope |
| --- | --- | --- |
| HM-02.1 | Completed | Pinned desktop startup trace identified the temporary-session bypass and the missing automatic basic-campaign continuation. |
| HM-02.2 | Completed | The opt-in application profile automatically installs and selects native Grasslands. Eleven guarded startup cases cover success, faults and cancellation. Existing application and campaign lifecycle checks passed, and RuntimeOwner accepted both profiles. [Protocol](PROTOCOL.md#automatic-blank-campaign-startup) Â· [Gradle validation](GRADLE.md#validation) |
| HM-02.3 | Completed | Windowless native activation and full asset-load completion for the detached virgin campaign. The legacy phases prove zero eligible targets. Fourteen guarded startup/activation cases, seven Java lifecycle regressions and both RuntimeOwner profile checks passed. [Activation and dependencies](STARTUP-RECONCILIATION.md#hm-023-windowless-blank-campaign-activation) |
| HM-02.4 | Implemented, owner review pending | Production blank startup reuses the native local personal session and verifies GM adoption, roster and player-zone settlement. [Session and lifecycle](STARTUP-RECONCILIATION.md#hm-024-native-personal-session) |
| HM-02.5 | Implemented, owner review pending | RuntimeOwner admits controllers during startup, projects its phase and classified outcomes, and gates native commands on Java's existing `ready` event. [Readiness boundary](STARTUP-RECONCILIATION.md#hm-025-overall-readiness-and-controller-attachment) |
| HM-02.6 | Acceptance incomplete | The production startup fixture passed through MCP, and MCP read back the native Default campaign, Grasslands and its empty token inventory. The owner-mode catalog exposes the load and personal-session milestones but lacks readback for the active map, local GM, roster, player-zone and initiative details. The existing token inventory read is qualified. Gameplay mutation through this profile remains unverified. |
| Native console `getTokens()` | Implemented, owner review pending | The local application console evaluates the fixed zero-argument native expression in MapTool's typed-chat context. The guarded production-path fixture compares the console result with the native chat expression on a disposable map. |
| Native console line execution | Focused validation passed, owner review pending | The windowless blank profile exercised both input modes, all three `getTokens` arities, hidden effects, native errors, context cleanup, and graceful shutdown. [IPC contract](PROTOCOL.md#automatic-blank-campaign-startup), [validation](STARTUP-RECONCILIATION.md#native-console-line-execution) |
| Native console `setProperty()` | Focused validation passed, owner review pending | Native MTScript uses exact owning-zone validation, native model application and the existing GUID-addressed sender. The guarded fixture confirmed the update on the separate personal-server model and verified rejected writes preserved state. [Validation](STARTUP-RECONCILIATION.md#native-console-token-property-updates) |
| Native model access for token dimensions | Focused validation passed, owner review pending | `getTokenWidth()` and `getTokenHeight()` use exact owning-zone resolution in Headless and retain the pinned native image-bounds calculation. Active- and inactive-map tests passed without renderer or frame initialization. [Validation](STARTUP-RECONCILIATION.md#native-token-width-and-height) |
| Explicit map access for drawing getters | Focused validation passed, owner review pending | All nine native drawing getters use the existing explicit map resolver in Headless. Name and GUID lookup, native return parity, absent targets, and renderer-free operation passed. [Validation](STARTUP-RECONCILIATION.md#explicit-map-access-for-drawing-getters) |
| Native token coordinates, footprints, and initiative reads | Focused validation passed, owner review pending | Console coordinate and size getters use the exact owning map and pinned geometry. Initiative list, size, and holding reads reuse the native model, with no change to initiative drivers. [Validation](STARTUP-RECONCILIATION.md#native-coordinates-footprints-and-initiative-reads) |
| Native distance, range, and area | Focused validation passed, owner review pending | Native MTScript reuses exact token ownership, the pinned distance calculation, and occupied-cell or image-bound overlap. Console tests cover inactive maps, execution-context sources, and gridless and `NO_GRID` behavior. [Validation](STARTUP-RECONCILIATION.md#native-distance-range-and-area) |
| Native A* reuse and coordinate measurement | Historical leg comparison passed | Pinned unrestricted legs and restricted Headless preview agreed on clear square-grid metrics and diverged on walls, masks, terrain and footprint origin. Existing route regressions passed. The gridded guard was retained at that checkpoint. [Comparison and integration boundary](NATIVE-PATHFINDING.md#gridded-coordinate-measurement-qualification) |
| Unrestricted coordinate measurement | Implemented, owner review pending | The native console uses bounded unrestricted legs from the occupied footprint on square, isometric and both hex grids. Cell-unit output uses the active map scale. Headless console and pinned leg comparisons passed. [Integration and validation](NATIVE-PATHFINDING.md#unrestricted-coordinate-measurement-integration) |
| Shared native token update transmission | Implemented, owner review pending | The native sender resolves the exact owning map once for ordinary Headless console writes. Property, speech name, GM name, and state updates passed on separate client and personal-server models. Sight and light-cache dependencies remain bounded. [Shared sender and validation](STARTUP-RECONCILIATION.md#shared-native-token-update-transmission) |
| Shared native token sizing | Focused validation passed, owner review pending | `setSize()` and `resetSize()` use the token's owning grid and the existing native update sender. Inactive-map client/server changes and owned-player wire payloads passed. [Caller inventory and sizing compatibility](STARTUP-RECONCILIATION.md#native-size-update-compatibility) |
| Shared native draw order | Focused validation passed, owner review pending | `bringToFront()`, `sendToBack()`, and `setTokenDrawOrder()` share the existing native `setZOrder` path and owning-map sort. Inactive-map client/server, native wire and trust checks passed. [Draw-order compatibility](STARTUP-RECONCILIATION.md#native-draw-order-updates) |
| Shared native token bars | Focused validation passed, owner review pending | `setBar()` and `setBarVisible()` reuse the existing numeric and Boolean `setState` overloads. Inactive-map client/server state, trust checks and exact wire payloads passed. [Bar compatibility and remaining groups](STARTUP-RECONCILIATION.md#native-token-bar-updates) |
| Shared native bulk token states | Focused validation passed, owner review pending | Both entry points reuse the shared Boolean update. Inactive-map client/server agreement, unchanged bar data, and owned-Player wire payloads passed. [Bulk-state compatibility](STARTUP-RECONCILIATION.md#native-bulk-token-states) |
| Shared native token flips | Focused validation passed, owner review pending | X, Y and isometric flips use the existing no-value token update overload. Inactive-map client/server flag changes and owned-Player wire payloads passed. [Flip compatibility](STARTUP-RECONCILIATION.md#native-token-flip-updates) |
| Native token width and height updates | Focused validation passed, owner review pending | The shared scale XY handler preserves the companion dimension from the exact owning map. Inactive-map client/server agreement and owned-Player wire checks passed. [Dimension write compatibility](STARTUP-RECONCILIATION.md#native-token-width-and-height-updates) |
| Shared native property type and reset | Focused validation passed, owner review pending | Property type selection preserves overrides. Reset exposes the native default. Inactive-map client/server agreement and owned-Player wire checks passed. [Property compatibility](STARTUP-RECONCILIATION.md#native-token-property-type-and-reset) |
| Shared native token layout | Focused validation passed, owner review pending | Shape, layout properties and snap-to-grid reuse the native sender. Inactive-map client/server agreement, partial layout updates and owned-Player wire payloads passed. [Layout compatibility](STARTUP-RECONCILIATION.md#native-token-layout-updates) |
| Shared native drawing dependencies | Focused validation passed, owner review pending | Nine getters passed regression and 15 aliases were enabled by shared native map resolution and separation of drawing presentation. Inactive-map client/server evidence, trust checks, and graceful shutdown passed. [Drawing compatibility](STARTUP-RECONCILIATION.md#shared-native-drawing-dependencies) |
| Native function index and documentation | Inventory validation passed, owner review pending | Pinned registry reconciled 698 effective names, including the 583 MapTool aliases. The Wiki capture, native registration, and runtime evidence remain separate. [Index foundation](native-function-index/README.md) |
| Shared native map metadata | Focused validation passed, owner review pending | Four native map setters share model lookup and desktop presentation boundaries. Seven read and selection aliases, the graphical rejection, and the scoped offline rename regression were checked. [Map metadata evidence](STARTUP-RECONCILIATION.md#shared-native-map-metadata) |
| Native zone creation and registration | Source and pinned bytecode investigation complete, implementation deferred | Traced registration, default Grasslands replacement, activation, and native wire events. Identified renderer access in map copy exposure and explicit asset lookup, and the additional copy send. [Investigation and validation plan](NATIVE-ZONE-REGISTRATION.md) |
| Native zone registration, creation and copying | Focused production validation passed, owner review pending | Shared Java registration preserves the Grasslands replacement, inactive creation, native fog history, and copy's two sends. The existing owner slot held through native load completion. [Production evidence](NATIVE-ZONE-REGISTRATION.md#implemented-windowless-registration) |
| Shared native movement history | Focused production validation passed, owner review pending | Four native history aliases use the recorded path and exact owning map. Inactive-map reads, native trust checks, client and server state preservation, and graceful shutdown passed. [Production evidence](STARTUP-RECONCILIATION.md#shared-native-movement-history) |
| Native shape publication and label state | Focused production validation passed, owner review pending | Shared map lookup and repaint separation enable shape publication and both label toggles. Inactive-map client and server readback, drawing regression, and graceful shutdown passed. [Production evidence](STARTUP-RECONCILIATION.md#native-shape-publication-and-label-state) |
| Native token creation, copying, and removal | Focused production validation passed, owner review pending | Four native functions reuse active destination, exact ownership, and native coordinate conversion. Client and server settlement, trust rejection, bulk partial application, and graceful shutdown passed. [Production evidence](STARTUP-RECONCILIATION.md#native-token-creation-copying-and-removal) |
| Native MTScript token position updates | Focused production validation passed, owner review pending | Cell and pixel `moveToken()` use exact owning-zone conversion and the native position sender. Client, personal server and an in-memory peer agreed. Prior paths were preserved and the separate route veto regression passed. [Production evidence](STARTUP-RECONCILIATION.md#native-mtscript-token-position-updates) |
| Native application and overlay readbacks | Focused production validation passed, owner review pending | Native map/client metadata and four read-only overlay aliases reuse model and presentation queries. Player and hidden-map boundaries, existing controls, and shutdown passed. [Production evidence and HM-03 preparation](STARTUP-RECONCILIATION.md#native-application-and-overlay-readbacks) |
| HM-03 native vision and lighting | Owner accepted the demonstrated native, non-viewport scope | [Milestone closure](HM-03.md#owner-acceptance-and-checkpoint) records the accepted evidence and package. [HM-04.4](HM-04.md#hm-044-fresh-runtime-save-and-reopen-results) closes the native archive fog round trip in its demonstrated scope. Full viewport membership, authenticated Player acceptance and automatic route exposure remain open. |
| HM-03.1 native perspective and fog exposure | Implemented and validated in an isolated production JAR fixture | [HM-03.1](HM-03.md#hm-031-native-perspective-and-exposure-readback) reuses native selection and exposure for the two exposed-token aliases and fog-dependent selection. |
| HM-03.2 native ZoneView calculations | Implemented and validated | [Native calculation access](HM-03.md#hm-032-native-zoneview-calculation-access) qualifies three existing functions with calculation-scoped views. The packaged parser and RuntimeOwner passed focused tests. Fresh results after native model changes were validated in HM-03.3. |
| HM-03.3 native vision and lighting refresh | Implemented and validated | [Native cache invalidation](HM-03.md#hm-033-native-cache-invalidation) qualifies native sight and light updates and lit movement without a persistent Headless cache. |
| HM-03.4 native viewport and impersonation context | MTScript identity implemented and validated | [Native viewport and identity](HM-03.md#hm-034-native-viewport-and-impersonation-context) qualifies global token impersonation and related filters. Real viewport membership and temporary Desktop chat identities remain open. |
| HM-03.5 native fog mutations and automatic exposure | Explicit fog functions implemented and validated. Positive gesture-driven exposure remains open in Headless. | [Native fog writes](HM-03.md#hm-035-native-fog-writes-and-exposure) preserve both histories, verify personal-server settlement, and reuse native model serialization and copying. |
| HM-03.5A exposure policy and archive acceptance | Focused policy validation passed. Automatic gestures and archive round trip remain open. | [Policy and persistence evidence](HM-03.md#hm-035a-native-server-exposure-policy-and-campaign-persistence) records native defaults, owner Desktop UAT, personal-server results and the policy-update toolbox defect later corrected in HM-03.5B. |
| HM-03.5B native policy handler and fog route disposition | Policy correction implemented and validated. Fog-enabled routes and archives remain gated. | [Native policy correction and regression results](HM-03.md#hm-035b-native-policy-handler-and-fog-route-disposition) record the existing movement gate, ordered native gesture dependency and exact proposed disposable archive. |
| HM-03.6 native getTokens integration | Owner accepted the non-viewport contract and explicit viewport limitation | [Acceptance and compatibility matrix](HM-03.md#hm-036-native-gettokens-integration-acceptance) records all 15 conditions, native quirks, RuntimeOwner evidence and the near-term backlog. |

## Historical evidence

The F15 branch `checkpoint/f15-connected-harness` and tag
`f15-complete-preservation-2026-12-30` identify
`373a1b0c0feb0123188e6cf26c783ff4c73494b1`. That commit retains its
original direction and evidence index, connected effect inventory, and
qualification and security records. Inspect branch-only records without
switching the working tree:

```text
git show checkpoint/f15-connected-harness:docs/DEVELOPMENT-DIRECTION-2026-12.md
git show checkpoint/f15-connected-harness:docs/PF2E-0.16.1-CONNECTED-INITIALIZATION-EFFECTS.md
```

The [milestones](../CHANGELOG.md), [production checks](PRODUCTION-VALIDATION.md),
[native lifecycle record](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md), and
[technical record index](ARCHITECTURE.md#technical-records) retain their
source references and observed outcomes. F15 synchronization, GM and
Player admission, datastore relay and rejoin, map and token mutations,
macro publication, and peer admission are reusable downstream evidence
or test cases at their recorded scope. Peer admission alone never
established remote execution. Existing [scenario enforcement](ARCHITECTURE.md#scenario-level-authorization)
remains part of the reviewed harnesses and applicable runtime paths.
Local archives, raw logs and binaries referenced by historical results
remain in their existing evidence locations.

**HM-06.5 general File Open is implemented and in owner review.** The ordinary application command uses native `PersistenceUtil.loadCampaign`, native library registration and the existing personal GM replacement boundary without a reviewed-archive hash gate. The shared `EventMacroUtil` Headless branch reads campaign zones for legacy callback discovery; Desktop retains renderer traversal. A disposable PF2e 0.16.1 campaign opened with four maps, embedded add-on inventory and one onInit-registered read-only function. Attached MCP `list_maps` observed the same RuntimeOwner campaign. Malformed rejection, cancellation, source integrity and graceful shutdown passed focused validation. See [HM-06.5](HM-06.md#hm-065--general-native-file-open-owner-review). Broader callback settlement remains unverified; installed dev.5 is not yet published. Ordinary File-menu commands must follow [native Desktop file-operation policy](DEVELOPMENT.md) without Headless fixture hashes or allowlists; assess the other file operations within their respective increments.

**HM-06.6 implemented and ready for owner review.** The ordinary launcher passed Direct GM and attached MCP readback with the application network policy. Explicit offline and disposable fixture modes retain their own isolation rules. See [HM-06.6](HM-06.md#hm-066--interactive-application-networking) and the [independent audit](PRE-DEV5-RESTRICTION-AUDIT.md) for the accepted sequence and deferred dependencies. Follow with HM-06.6A readiness reconciliation and HM-06.7 remote add-on initialization before connected acceptance and dev.5 packaging.

**HM-06.6A implemented.** Native event failure and transport loss use the existing application readiness boundary and RuntimeOwner publishes the unavailable state to attached controllers. The [HM-06.6A record](HM-06.md#hm-066a--native-failure-and-readiness) covers the transition and focused validation. Remote add-on settlement remains HM-06.7.

**HM-06.7 implements native remote add-on settlement.** Remote application readiness now awaits the advertised native libraries and their required initialization callbacks. See [HM-06.7](HM-06.md#hm-067--native-remote-add-on-settlement) for the ordinary-launcher qualification and HM-06.7A context limitations.

**HM-06.7A implements shared remote macro context.** The native windowless impersonation lookup and JavaScript resolver binding now apply in authenticated remote GM execution. See [HM-06.7A](HM-06.md#hm-067a--shared-remote-macro-context) for validation and remaining boundaries.

**HM-06.8 implements general native campaign archive startup.** Ordinary startup and File Open share the native archive loader and await the native add-ons. The reviewed startup path is an explicit offline fixture. See [HM-06.8](HM-06.md#hm-068--general-native-archive-startup) for the ordinary launcher, Pathfinder and failure evidence.

**HM-06.9 integrated automated acceptance passed.** The ordinary launcher passed blank-to-Direct remote GM operation with native add-on initialization, server-verified property and movement writes, shared MCP observation and clean shutdown. Startup of the disposable Pathfinder campaign passed separately. The [restriction audit](PRE-DEV5-RESTRICTION-AUDIT.md#hm-069-release-disposition) has no remaining release blocker within this scope. See [HM-06.9](HM-06.md#hm-069--integrated-dev5-application-acceptance) for evidence and pending Desktop owner confirmation. HM-06.P2 packaging remains separate and unstarted. Dev.4 remains installed.

**HM-06.P2 installed dev.5.** The owner accepted HM-06.9 against a Desktop-hosted Pathfinder campaign. The versioned package uses the accepted artifacts. See [HM-06.P2](HM-06.md#hm-06p2--installed-dev5) for provenance and [distribution](DISTRIBUTION.md#hm-06p2-installed-dev5) for launch commands. Dev.4 remains installed.
