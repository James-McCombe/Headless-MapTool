# Independent pre-dev.5 restriction audit

This records the read-only review of Headless `2bb003e` and MCP `cd8bdb6` with the HM-06 working changes. The audit inspected installed dev.4 and the pending packaging path. Its release recommendation was to hold dev.5. Test evidence below refers to the runs recorded in [HM-06](HM-06.md), [HM-05](HM-05.md), [HM-04](HM-04.md) and [HM-03](HM-03.md). See HM-06 for corrections made after this review.

## Release findings

| Finding | Reachability, Desktop comparison and evidence | Classification and smallest next step |
| --- | --- | --- |
| Offline network policy in ordinary launcher | [Launcher session construction](../scripts/launch-uat.py) set offline mode for repository and installed sessions. [Packaging](../scripts/package-uat.py) copies the same launcher and guard classes. [The guard](../src/MapTool.Headless.Java/src/isolatedHost/java/IsolatedNetworkGuard.java) initializes the client port to -1 outside client mode, and the native socket fails the connection check before authentication. Desktop opens a socket through ConnectionFactory and SocketConnection. The successful [fixture](../src/MapTool.Headless.Java/Test-FileConnect.ps1) starts in client mode and its [wrapper](../src/MapTool.Headless.Java/src/isolatedMutation/host/IsolatedApplicationConnect.java) arms one loopback connection. | Artificial in ordinary operation and deliberate in fixtures. HM-06.6 separates application policy from offline and fixture modes. A predictable guard rejection can occur after personal-session teardown. |
| Remote campaigns with advertised add-ons | [NativeRemoteSession settlement](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeRemoteSession.java:99) requires an empty advertisement. Desktop imports and registers advertised libraries. HM-06.5 demonstrated native embedded initialization from a local archive. | Artificial admission restriction over a genuine missing dependency. HM-06.7 must settle native remote asset acquisition, library registration and required callbacks before removing the empty-list condition. |
| Fatal native event versus application readiness | [NativeEvents](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeEvents.java:182) stops processing on stage failure, while the [application loop](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeAdapter.java:370) gates on projected application state. Disconnect projects a state change. The audit found no equivalent guarantee for every failure with transport still alive. | Infrastructure risk, identified in source. HM-06.6A should verify propagation through the existing readiness contract before connected acceptance. |

## Other findings

| Finding | Production reachability and evidence | Disposition |
| --- | --- | --- |
| Archive startup hashes and obsolete File Open expectation | [CampaignArchiveStartup](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/CampaignArchiveStartup.java:117) retains two hashes for startup. Ordinary File Open already passed general native loading. [Test-FileOpen](../src/MapTool.Headless.Java/Test-FileOpen.py:169) still expects the old denial. | Reuse the native loader for ordinary startup and distinguish explicit fixture startup. Update the regression against native outcomes. |
| Remote macro, JavaScript and callback context | [MacroManager and the JS bridge overlay](../src/MapTool.Headless.Java/native-stage-one.patch:4905) use personal-session conditions for windowless context. [NativeTokenDeltas](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeTokenDeltas.java:94) can fall back to the Desktop renderer outside the console or movement callback scope. HM-06.4B proved ordinary connected expressions. | Qualify the shared authenticated macro and asynchronous callback context. Preserve exact controlled-movement grants. |
| Peer execution | [NativeEvents](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeEvents.java:338) fails on targeted peer links or functions. Desktop invokes native receivers. Previous fixture evidence established peer admission only. | Qualify native targeting and trust separately. Review failure propagation first. |
| Initiative writes | [Initiative overlays](../src/MapTool.Headless.Java/native-stage-one.patch:4564) explicitly reject setters and add-to-initiative. Desktop reaches native model operations and panel-owned permission checks. Reads were qualified earlier. | Resolve the owning zone and native GM, owner and server policy checks before removing the rejections. |
| Map asset precondition | [NativeContext](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativeContext.java:89) rejects activated zone registration with missing local assets. Desktop can acquire assets before image settlement. | Investigate real connected missing-asset behavior before altering the precondition. |
| File write authorization, imports and exports | The [guard](../src/MapTool.Headless.Java/src/isolatedHost/java/IsolatedNetworkGuard.java) protects paths and has one test-only save grant. HM-04 proved the native writer in that scope. Several ordinary File operations have no console action yet. | Preserve filesystem boundaries. Introduce native destination handling and confirmations in corresponding File milestones. Never reuse the test-only destination as ordinary write admission. |
| Viewport, prompts, LAN and authenticated Player | Native viewport and modal UI have no complete Headless counterpart. LAN selection is deferred and the handshake has a temporary GM-only boundary. | Defer these capability gaps within their assigned scope. |

The ordinary console passes native expressions to MapToolLineParser without a function allowlist. Controller authentication, observe/operate and execution ownership apply at the operation boundary. Attached MCP has a narrower tool catalog and uses the same application session. Exact fixture network grants, offline script effect restrictions, reviewed library preparation, and approved controlled routes have separate entry points. Ordinary native moveToken has no controlled route grant requirement.

## Accepted sequence

HM-06.6 separates application networking. HM-06.6A reconciles native failures with readiness. HM-06.7 restores remote library initialization and settlement. Follow with shared remote macro context and ordinary archive startup, then qualify the intended connected application before packaging dev.5. The remaining capability increments retain their documented order and owner approval boundaries.

HM-06.6A addresses the fatal event and transport readiness finding. See [HM-06.6A](HM-06.md#hm-066a--native-failure-and-readiness) for the implemented Java and RuntimeOwner path, ordinary error recovery and disposable fixture evidence. Remote add-on settlement remains a separate release prerequisite.

HM-06.7 replaces the remote empty-advertisement gate with the native asset and library lifecycle. See [HM-06.7](HM-06.md#hm-067--native-remote-add-on-settlement) for evidence and the remaining shared execution-context work under HM-06.7A.

HM-06.7A removes the personal-session predicates on shared windowless MacroManager preprocessing and JSMacro resolver binding. See [HM-06.7A](HM-06.md#hm-067a--shared-remote-macro-context). General asynchronous callback transmission remains separate.

HM-06.8 removes the ordinary archive startup hash gate and reconciles the File Open negative regression. The previous reviewed-loader restrictions are confined to the explicit offline fixture. See [HM-06.8](HM-06.md#hm-068--general-native-archive-startup).

## HM-06.9 release disposition

The [integrated ordinary-launcher evidence](HM-06.md#hm-069--integrated-dev5-application-acceptance) supersedes the initial hold recommendation for the tested personal GM and Direct remote GM scope. Existing focused failure evidence remains applicable.

| Finding | Classification and disposition |
| --- | --- |
| Ordinary offline launch policy | Resolved release blocker. Native application networking uses normal MapTool authentication and a user-selected Direct endpoint. Explicit offline and controlled host/client modes retain endpoint and effect restrictions. |
| Unavailable native state projected as usable | Resolved release blocker. RuntimeOwner, console and MCP share the native unavailable transition. Ordinary parser errors remain recoverable. |
| Nonempty advertised add-on inventory | Resolved release blocker. Native acquisition, registration and required initialization settle before readiness. |
| Personal-session macro context predicates | Resolved release blocker. Authenticated remote GM execution shares native windowless impersonation and JavaScript resolver binding. |
| Ordinary archive identity restrictions | Resolved release blocker. General File Open and startup use native loading and validation. The reviewed archive identity gate applies to the explicit offline profile. |
| Async callback token writes, targeted peer execution, initiative writes, and registration with missing local assets | Genuine native compatibility gaps. The scoped candidate does not qualify these paths. Initiative retains a narrow explicit denial pending model and authorization integration. Viewport-dependent operations retain their native presentation dependency. |
| Player, LAN, remaining File menu commands and public fog-enabled controlled routes | Deferred capabilities. Preserve their existing role, write and experimental boundaries pending their own milestones. |
| Controller authentication, observe/operate, native role and trust, execution ownership, filesystem protections, exact fixture grants | Legitimate infrastructure or test safeguards. The ordinary parser has no per-function qualification list. The disposable remote fixture's exact write limits apply to the fixture server only. Attached MCP observes the owner session through its existing catalog. |
| Remaining release blockers | None found on the ordinary application path within the tested scope. The dev.4-specific packaging entry point and manifest require versioned packaging and installed-launch verification in HM-06.P2. |

Future increments follow the [Native Parity and Temporary Scaffolding Review](DEVELOPMENT.md#native-parity-and-temporary-scaffolding-review).
