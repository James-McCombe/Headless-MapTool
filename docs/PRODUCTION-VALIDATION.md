# Headless production validation

These records describe accepted observations for the selected MapTool 1.18.9
production artifact. They do not extend the authorization for future live
checks. See the [Java build and smoke-test instructions](../src/MapTool.Headless.Java/README.md)
for the existing entry points.

## Selected artifact

- Production directory `artifacts/native-headless/production-3f7d1b175d3a41769350ea5bb8d5eb5f`
- Clean build revision `8ba109ad099dc515fd68a1d29ed2ab94bc5de138`
- Manifest SHA-256 `7AD6F7A5A10E2A785FE4722FD49A45400A63B102F44A9851627EBAE23E026EFC`
- Class-tree SHA-256 `241254BDF02DCB1DF87B3A67A0787E0429837F8BDDCF9013477EC73CDE873017`
- Production class count **259**

## Socket-free production regression

Stages 5B.1 and 5B.2 verified the selected artifact through the native
JSON-lines interface with a socket-free fixture. The token list and two
detail responses preserved NPC classifications. Class-load observations
verified the production adapter and patched MapTool classes. Shutdown was
acknowledged, the child exited successfully, and disposable fixture material
was removed. The production artifact was preserved. This regression makes no
claim about live TCP closure.

The repeatable entry point is
[Test-NativeProductionSmoke.ps1](../src/MapTool.Headless.Java/Test-NativeProductionSmoke.ps1).
Retained local Stage 5B.1 evidence is under `artifacts/stage-5b1`.

## Automated synthetic connected regression

Stage 5B.5c passed using the selected production adapter and an owned,
disposable IPv4 loopback host with an in-memory vanilla campaign. The host
confirmed GM admission, the client synchronized and returned the expected
map through `list_maps`, and JSON-lines shutdown was acknowledged. The
native disconnect event and server-side release were corroborated by Windows
TCP samples. The established pair disappeared while the host was still
listening, and then the listener closed after host shutdown. Both processes
exited successfully. The heartbeat-only wire policy, zero writes and remote
reads, unchanged campaign and datastore snapshots, stage cleanup, and
production artifact preservation all passed.

The entry point is
[Test-NativeProductionConnectedSmoke.ps1](../src/MapTool.Headless.Java/Test-NativeProductionConnectedSmoke.ps1).
The retained local run is
`artifacts/stage-5b5/lifecycle-372e9df805ab4ce09c7d476ce69b5039.jsonl`.
The test observes owned endpoints at sampled times and provides no
comprehensive OS-level client egress containment.

## Independent owner-observed desktop UAT

Stage 5B.5d is **accepted**. The owner's UAT checklist passed **8 of 8**.
The selected production artifact connected directly to a normal MapTool
1.18.9 desktop test server without the C# MCP host.

- Native GM authentication, campaign synchronization, and read-only readiness
  were verified. The owner confirmed that `headless-uat` appeared in the
  desktop server roster before inspection began.
- The native adapter returned four maps and 91 tokens on Drann Quays. The
  owner confirmed the returned Big Boss Goblin token details and observed
  no unexpected campaign changes.
- After owner approval, JSON-lines shutdown was acknowledged and the native
  `disconnected` event reported `transportAlive: false`. An independent
  Windows TCP observation showed no live connection for the owned client.
  Only a PID-less `TIME_WAIT` entry remained for the former TCP pair.
- The owned Headless process exited successfully and its session directory
  was removed. The owner confirmed that the client disappeared from the
  desktop roster and the desktop server remained operational.
- The production manifest and all 259 production classes were unchanged.

The desktop UAT covers read-only startup, inspection, and disconnect on the
owner-designated desktop test server. It does not establish mutation,
macro execution, comprehensive network containment, or full gameplay
acceptance. Its owner observations are separate from the automated
socket-free and synthetic connected results.


## Standalone JAR-only validation

The owner accepted four separate checks using the selected Stage 5A loose
production classes or their exact source inputs, the official MapTool 1.18.9
standalone JAR, and external Java 21 on Windows x64. No companion dependency
was demonstrated within the tested scopes. The
[standalone-only lock](DISTRIBUTION.md#baseline-and-acquisition-metadata)
records the preferred dependency baseline. The full lock remains comparison
and rollback evidence.

| Stage | Accepted evidence | Retained local evidence |
|---|---|---|
| 5D.2b.2 | Socket-free production IPC against the existing synthetic fixture. Disposable support remained separate from production. The list and both NPC details passed, origin observations came from the intended entries, and shutdown, exit, and cleanup passed. | `artifacts/stage-5d2b2/jar-only-smoke.log` |
| 5D.2b.3 | All 81 production units compiled with the standalone JAR as the only external compiler entry. All 259 output classes matched Stage 5A by path and bytes. | `artifacts/stage-5d2b3/comparison.json` |
| 5D.2b.4 | The production client used only Stage 5A classes and the standalone JAR. The owned synthetic host admitted the GM, synchronized the campaign, and the client returned the expected map. Native shutdown and independent TCP closure passed. The server retained its full dependency set. | `artifacts/stage-5d2b4/lifecycle-378d74dd0db54b6a9689aa8ea5990476.jsonl` |
| 5D.2b.5 | All 26 reviewed support units compiled against production classes and the standalone JAR. The restricted rehearsal retained only the approved overrides. Reviewed initialization, stored Use Action, negative control and preservation passed, matching the accepted Stage 5B.4 report field for field. | `artifacts/stage-5d2b5/comparison.json` |

These checks do not establish packaged Headless JAR equivalence, a reduced
synthetic server closure, connected mutation, normal default-campaign
startup, arbitrary external .mtlib import, generic framework regression,
cross-platform compatibility, or comprehensive network containment.

## Read-only native offline lifecycle

Stage 5E.2b built a separate production class tree with javac 21.0.13.1
and the verified official MapTool 1.18.9 standalone JAR as the sole
compiler classpath entry. The build used pinned upstream overlays and
generated preview walkers, with 83 Java units and 262 class files.
Its class-tree SHA-256 is
`5AAC42B9E4B87793B1A41FA14717866BB0299C02BE4A443AF9DAFBC386BDE6F5`.
Compared with Stage 5A, it adds three bootstrap and preferences classes
and changes the Configuration and NativeAdapter class bytes. No
production classes were removed. The development manifest records the
prerequisite checkpoint and a dirty source tree. The existing Stage 5A
and installed 0.1.0-dev.1 artifacts retain their accepted identities.

[Test-NativeOfflineLifecycle.py](../src/MapTool.Headless.Java/Test-NativeOfflineLifecycle.py)
exercised the real adapter in 11 disposable JVMs. The offline session
reported `OfflineReady`, returned the native Grasslands map and an empty
token list, and rejected operations outside the allowlist. Explicit
shutdown and EOF exited successfully. Eight configuration rejection
cases and a nonempty startup directory exited at preflight, without an
offline campaign or new asset files. The caller's sentinel file
survived the nonempty-directory case. The test monitor and guard stayed
outside production classes. They observed zero Java networking checks
and protected filesystem checks in these scenarios. This is guarded JVM
evidence. Production provides no general operating-system containment.

The accepted socket-free connected fixture reused the new production
classes and matched all ten structured baseline messages, including
connected GM readiness, NPC inventory and details, and shutdown. It used
a synthetic transport under the offline guard. Connected transport and
readiness code was preserved, and no live connection was exercised in
this increment.

Propose `0.1.0-dev.2` as a separate development package for this capability.
Packaging, installed offline startup, framework loading and macro
execution remain pending. The installed `0.1.0-dev.1` package remains
immutable.

## Clean offline development package

Stage 5E.3a rebuilt from clean Headless checkpoint
`d4d52925ffd16dc5700452f7580943259663f601`, with the same pinned upstream
source, javac 21.0.13.1, and the verified official MapTool 1.18.9
standalone JAR as the sole compiler classpath entry. All 83 production
units compiled. All 262 class paths and individual hashes matched the
accepted Stage 5E.2b development build. The class-tree SHA-256 is
`5AAC42B9E4B87793B1A41FA14717866BB0299C02BE4A443AF9DAFBC386BDE6F5`.

The new local `0.1.0-dev.2` development package has SHA-256
`967AA1F0562C5131F6C2616CC1C81CEEDFF400E9B73FB6F02D8E4D2E19AC7385`.
Both deterministic builds matched, and all archived class bytes were
independently compared with the clean production class tree. The archive
contains only production classes. The dependency lock and external Java
requirement remain unchanged. See [packaging and selection](DISTRIBUTION.md#headless-010-dev2-development-package).

The package remains partially validated. The accepted 11 guarded offline
scenarios and 10 matching socket-free connected fixture messages belong
to the equivalent development class tree. Stage 5E.3a establishes
clean-build equivalence and archive integrity. Installed offline execution,
packaged live connected lifecycle, and packaged macro execution are
pending. The installed `0.1.0-dev.1` package, its development baseline,
the Stage 5A artifact, the official standalone JAR, and both dependency
locks were preserved.

## Installed offline default-campaign acceptance

Stage 5E.3c accepted native offline startup and read-only IPC for installed
Headless `0.1.0-dev.2`, package SHA-256
`967AA1F0562C5131F6C2616CC1C81CEEDFF400E9B73FB6F02D8E4D2E19AC7385`,
under standalone lock
`1822ECE00BCEF1AB74AA2E2CA67EBB48C41688FE094F4367B8BD4DB836471D5F`.
The detached launcher used `-Mode Offline` and only the installed
Headless JAR and official MapTool 1.18.9 JAR. Native startup created an
unsaved default campaign with one Grasslands map and zero tokens. Read-only
IPC, unsupported-operation rejection, shutdown, and owned cleanup passed.
Four TCP samples contained no rows for the owned Java PID. The installed
process used no test guard, and the samples do not establish OS-level
network containment.

The local capability evidence is in `artifacts/stage-5e3c/result.json`
and its companion IPC and process logs. The immutable installed index
and payload remain unchanged. The package stays partially validated.
Packaged live connected lifecycle, native macro execution, and installed
external-library preparation remain pending.

## Guarded offline library preparation

Stage 5E.4b verified internal preparation of a reviewed external
`.mtlib` using the scoped native importer. The deterministic fixture
`Headless preparation fixture` uses namespace `org.headless.preparation`,
version `1.0.0`, and one inert stored MTScript macro named `probe`.
Its SHA-256 is
`7DAF9302401D02C50DB07EA5954570E043DDB7CECE0595F103C93DFF3981747A`;
its native archive asset key is `7e082385d9de6358d65128705e39244b`.
The fixture generator and guarded process driver are in
[Test-NativeOfflineLibraryPreparation.py](../src/MapTool.Headless.Java/Test-NativeOfflineLibraryPreparation.py).

The prepared model binds the exact staged archive to one owned session
and its native campaign. The initial local profile admits bounded public
MTScript files and basic metadata. It rejects lifecycle metadata, URI
access, path ambiguity and unapproved identity changes before native
preparation. Native assets stay in a scoped lookup. Preparation and
inspection leave the campaign, maps, tokens and datastore unchanged.
Guarded tests observed no registration, execution, client, server,
or desktop renderer initialization. Stage 5E.4b left the production
offline IPC allowlist unchanged. The test fixture and guard remain outside production output.

The separate development build compiled 84 units into 265 classes using
the verified standalone MapTool JAR. Three preparation classes were
added and only the shared archive reader changed relative to `dev.2`.
The change had no new runtime dependency or packaged identity.

## Offline library preparation IPC

Stage 5E.4c.1 completed the guarded development regression for
[offline library authorization and preparation](PROTOCOL.md#offline-library-authorization-and-preparation).
The rerun used the existing reviewed fixture and the real production
adapter. The isolated runtime classpath was the fresh production classes,
the official MapTool 1.18.9 standalone JAR, and a separate test guard and
monitor. Test support was excluded from production output.

Nine guarded JVM cases passed. Malformed local paths, HTTPS and file URIs,
incomplete authorization, and library options without offline mode were
rejected before campaign initialization. Offline startup without library
authorization remained ready and rejected preparation. Authorized
preparation returned the reviewed namespace, version, SHA-256, native
archive asset key and `probe` inventory from Stage 5E.4b. List, get and
an identical prepare returned the same record. Identity conflicts, IPC
path and URL inputs, and unsupported registration, execution, mutation
and save operations were rejected. The changed archive failed its
staged digest check and no prepared record was published.

Campaign and map IDs were stable, token inventory stayed empty, and
the native datastore was empty at shutdown in both the control and
prepared sessions. The fixture's archive and macro assets were absent
from global inventory at shutdown. The class-initialization trace showed
the native importer in the successful case and no active library
manager, client or server. Readiness retained `executionReady: false`.

The prepared session acknowledged shutdown and reported resource
release. A pipelined preparation and shutdown acknowledged shutdown
without a preparation reply. Staged archives and disposable directories
were removed. All nine processes exited as expected and reported zero
guarded network checks and protected writes. These are observations of
the guarded JVMs. The connected check was configuration rejection only.

The corrected development artifact
`production-ab18f4661c314a5d8fd0b01f59c2175a` compiled 85 units into 267
class files using Temurin `javac 21.0.13.1` and the verified standalone
JAR. Class-tree SHA-256 is
`33F51D7965796A0936C09D22E43AD6343BC386E05A1388735B7B1364FB7F0F58`.
The evidence is under `artifacts/stage-5e4c1`. Installed dev.1 and dev.2
remain unchanged. Study native registration and teardown under separate
authority before considering a dev.3 package or an initialization step.

## Headless dev.3 package validation

Stage 5E.6a rebuilt the clean Stage 5E.5e checkpoint
`865ec24826659a69d10bfb68608d8472b7c9af76` with the pinned MapTool
1.18.9 upstream revision and the official standalone JAR as the only
external compiler classpath entry. Eclipse Temurin `javac 21.0.13.1`
used `-proc:none -encoding UTF-8`. The 90 production units comprised
43 upstream overlay sources, two generated preview walkers, 42 main
sources and three isolated pathfinding production sources. All source
paths and hashes matched after normalizing the generated directory names.
All 282 individual class paths and hashes matched the accepted Stage 5E.5e
artifact. Class-tree SHA-256 is
`5FBA1C680A2CFEF29DFD5489632F43338A32080C5EA99C32D247C465B9CB56DF`.

Both independent staging builds of the local `0.1.0-dev.3` JAR yielded
`79E9B926752BF5FCB0F2CE5F18B13676DE93E700B7579705AD1BFF76029EBE44`.
Read-back verified sorted production class paths, fixed entry metadata,
and exact class bytes. The JAR contains production classes only. The
package binds to the existing standalone-only lock and external Java 21
runtime. The generated package and verification metadata are under
`artifacts/distribution/`. The source comparison and capability record
are under `artifacts/stage-5e6a/`. See [distribution identity](DISTRIBUTION.md#headless-010-dev3-development-package).

| Capability | Qualification |
| --- | --- |
| Installed offline default campaign startup | Accepted on dev.2 in Stage 5E.3c |
| Native library preparation | Accepted in guarded development runtime |
| Preparation IPC | Accepted in guarded development runtime |
| Native activation and activation IPC | Accepted in guarded development runtime for the reviewed marker archive |
| Initialization completion | Accepted in guarded development runtime with the four recorded native callbacks |
| Native teardown | Accepted in guarded development runtime. Callback timeout retains an uncertain outcome and uses supervised process termination. |
| Installed dev.3 startup and activation | Pending |
| General macro execution | Unsupported |
| Packaged live connected lifecycle | Pending |

The package remains partially validated. Stage 5E.6a performed compilation
and archive verification. Runtime evidence is reused from accepted prior
increments. Installed dev.1 and dev.2, previous development packages, the
official standalone JAR, and both dependency locks were preserved.
