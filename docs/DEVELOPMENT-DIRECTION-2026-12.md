# Headless MapTool development direction

This direction carries forward the December 2026 F15 checkpoint. Use
[AGENTS.md](../AGENTS.md) for session rules, the [development guide](DEVELOPMENT.md)
for engineering workflow, and the [testing guide](TESTING.md) for validation.

## Product objective

### Authoritative startup objective and MVP

Desktop MapTool and Headless MapTool must reach equivalent native
application states when startup completes. Desktop MapTool 1.18.9 is the
initial reference. The owner’s screenshot of [Default]-Grasslands with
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

HM-02.4 establishes the native personal-session prerequisites. The next
startup increment owns overall readiness. The Gradle foundation and Compendium qualification are
reusable evidence. Button exposure and broader framework work remain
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

## HM-02 desktop startup parity

| Increment | Status | Scope |
| --- | --- | --- |
| HM-02.1 | Completed | Pinned desktop startup trace identified the temporary-session bypass and the missing automatic basic-campaign continuation. |
| HM-02.2 | Completed | The opt-in application profile automatically installs and selects native Grasslands. Eleven guarded startup cases cover success, faults and cancellation. Existing application and campaign lifecycle checks passed, and RuntimeOwner accepted both profiles. [Protocol](PROTOCOL.md#automatic-blank-campaign-startup) · [Gradle validation](GRADLE.md#validation) |
| HM-02.3 | Completed | Windowless native activation and full asset-load completion for the detached virgin campaign. The legacy phases prove zero eligible targets. Fourteen guarded startup/activation cases, seven Java lifecycle regressions and both RuntimeOwner profile checks passed. [Activation and dependencies](STARTUP-RECONCILIATION.md#hm-023-windowless-blank-campaign-activation) |
| HM-02.4 | Implemented, owner review pending | Production blank startup reuses the native local personal session and verifies GM adoption, roster and player-zone settlement. [Session and lifecycle](STARTUP-RECONCILIATION.md#hm-024-native-personal-session) |
| HM-02.5 | Next | Define and verify the authoritative overall `Ready` contract across the native startup prerequisites against desktop MapTool 1.18.9. |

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
