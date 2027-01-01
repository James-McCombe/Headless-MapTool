# Gradle development build

Build and test the Headless runtime from this repository alone. MapTool
**1.18.9** is the only qualified selection here. Use Windows x64, a Java
21 JDK, Git and Windows PowerShell 5.1. Python 3.11+ is needed only for
the optional offline IPC supervisor. The wrapper uses the pinned upstream
Gradle 8.5 distribution, with SHA-256 verification. Gradle 8.5 generated
the wrapper scripts and bootstrap JAR. Its [license](../gradle/wrapper/LICENSE)
and [notice](../gradle/wrapper/NOTICE) accompany them.

## Inputs

1. Use a trusted external cache. Follow [official standalone acquisition](DISTRIBUTION.md#official-standalone-acquisition)
   once if needed. That installer verifies and admits the published RPTools
   JAR. The cache root in that example is `F:\Headless-Runtimes`. The
   development build never silently downloads MapTool, scans an installed
   app directory, or falls back to a repository JAR.
2. Supply the [RPTools source ZIP at the pinned revision](https://github.com/RPTools/maptool/archive/0016acbddd8958a588caa0c8faaee862420251e9.zip)
   or a directory with `src/main/java` beneath it. A sparse tree or ZIP
   containing just the 84 original files named by the [overlay](../src/MapTool.Headless.Java/native-stage-one.patch)
   and the five pinned [walker sources](../src/MapTool.Headless.Java/src/isolatedPathfinding/walker.patch)
   is sufficient. ZIPs may have one enclosing directory. Neither upstream
   Gradle nor a MapTool checkout is required. Only selected entries are
   read. Normalized original source bytes are verified before patching.
3. From the Headless root, adjust the two external paths below. The wrapper
   downloads Gradle on first use. Subsequent normal builds can use
   `--offline`. No server, password, framework, .NET build or MCP checkout
   is involved.

```powershell
$inputs = @(
    '-PmaptoolVersion=1.18.9'
    '-PmaptoolCache=F:\Headless-Runtimes'
    '-PmaptoolSource=F:\Inputs\maptool-0016acbddd8958a588caa0c8faaee862420251e9.zip'
)
.\gradlew.bat --no-daemon @inputs build
```

## Build layout and version selection

[build.gradle](../build.gradle) selects an exact numeric release (default
1.18.9), then [its profile](../gradle/maptool/1.18.9.json). The profile
binds a dependency lock ID and normalized overlay SHA-256 in patch order.
`-PmaptoolProfile=<file>` and `-PmaptoolLocks=<directory>` select explicitly
trusted profiles and lock files for compatibility work. Treat these as
trusted executable inputs. A locally supplied hash alone does not
authenticate a publisher.

- `-PmaptoolCache` defaults to `Headless-Runtimes` under the user's home.
  The [existing resolver](../src/MapTool.Headless.Java/distribution/MapToolDependencies.ps1)
  checks target, canonical lock, inventory, manifest references and hashes.
  The cache under `maptool/<version>` holds `assets/<sha256>/<name>`
  and `dependencies/<lockId>/companions/` in lock order, including an
  empty companions directory for the standalone lock. See [dependency
  identity](DISTRIBUTION.md#identity-and-explicit-selection). The JAR
  contains runtime dependencies and resources. The Gradle build requires
  no extra companion on this pin. The historical 297-companion lock is
  preserved and was not qualified by this run.
- [MapToolInputs.ps1](../gradle/MapToolInputs.ps1) runs the resolver and
  applies the existing native patch in an isolated build directory.
  It reverse-checks the result and sets the generated Headless version
  assignment to the locked release. The existing preview helper verifies
  the two source hashes and generates uniquely named walkers. The original
  patch and historical production launcher keep their original pin.
- `main` compiles generated overlays and preview walkers together with
  the existing module's main and isolatedPathfinding Java sources. This
  preserves package access and mutual references. Gradle skips compilation
  for unchanged inputs. When inputs change, javac compiles the production
  source set together so it resolves sibling overlays ahead of stock
  classes in the MapTool JAR. `compatibility` compiles
  test sources and the isolated preferences and network fixtures against
  the packaged JAR and external engine. No test support is added to the
  runtime. Existing production fixture dependencies remain as documented
  in [architecture](ARCHITECTURE.md#test-layers-and-transitional-ownership).
- `build/libs/headless-production.jar` is the thin **development** package.
  At runtime use this JAR first, then the verified standalone JAR and
  any ordered companions. Use the existing isolated JVM settings and
  [protocol](PROTOCOL.md). The JAR does not embed MapTool or launch alone
  with `java -jar`. Existing production.json selection, approved package
  installation and release checks remain separate. Do not pass this
  development JAR to the installed launcher or the C# artifact resolver.
- For a new release, verify its origin, manifest, dependencies, matching
  upstream revision, normalized overlay and walker inputs. Create the
  matching profile and canonical lock, provision the verified external
  cache, and run the same build with that version and source. Unknown
  selections and mismatches fail closed. A changed walker or patch context
  needs an isolated compatibility review. Compilation alone neither proves
  behavior nor promotes the supported baseline. No second release or
  automatic fallback was assumed.

## Run the application

Use the thin development JAR followed by the verified external runtime on
the classpath. Run this in a child environment without MapTool connection
or macro-approval variables. Keep stdin open for JSON lines.

~~~powershell
$jar = 'F:\Headless-Runtimes\maptool\1.18.9\assets\23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9\MapTool-1.18.9.jar'
$session = New-Item -ItemType Directory -Path (Join-Path $PWD "build/application-$([guid]::NewGuid())")
& java '-Djava.awt.headless=true' '-Dmaptool.stageOne=true' "-DMAPTOOL_DATADIR=$($session.FullName)" `
    -cp "build/libs/headless-production.jar;$jar" net.rptools.maptool.headless.NativeAdapter --mode application
~~~

For automatic Grasslands startup, append `--startup blank-campaign`
after `--mode application`. Wait for `ready` with
`campaignState: Installed`, `mapLoadState: Loaded` and
`personalSessionState: Established`, then query the campaign and current map
without a creation request. See the
[automatic startup protocol](PROTOCOL.md#automatic-blank-campaign-startup).

After services-only `ready`, send one JSON object per line. Create a default campaign
with `{"id":"first","operation":"create_campaign","parameters":{}}`.
For a replacement, include the current campaign's returned `id` as
`parameters.expectedCampaignId`. Send
`{"id":"stop","operation":"shutdown","parameters":{}}` or close stdin to
exit. The caller owns the session directory. See the
[application protocol](PROTOCOL.md#explicit-application-mode).

## Validation

Use the same `$inputs` array. Select only the relevant task for a narrow
change. The five small JVM checks run under `test`, `check`, `build` or
`compatibilityReport`. Each uses a fresh process with a 90-second limit
and an isolated temporary working directory. Successful probes remove
their session files. Failed probes can leave diagnostic files in build/tmp.

| Task | Assertions |
|---|---|
| `movementFinalPathCompatibility`, `movementFinalWaypointsCompatibility` | Native final-exposure publication and ordered history readback for both modes, using allowed and vetoed terminal positions from the isolated personal GM fixture |
| `personalRouteFog*` | Private one-time grant across fog-enabled waypoint edit, movement, native veto or cancellation, final reveal and ordered readback. Includes disabled reveal, blind token, changed callback or mode, and disconnect controls. |
| `movementWaypointCompatibility` | Isolated personal GM reveal policy, reveal-before-toggle ordering, cancellation and removal, native veto preservation and ordered history readback |
| `jar` | Verified inputs, Java compilation, deterministic package without nested JARs or stock walker replacements |
| `startupCompatibility` | Actual JAR origins and version, passive built-ins, shared translator, native smileys, no implicit session, native Grasslands creation and guard counters |
| `macroDiscovery` | Existing StageOneTests macros scenario with synthetic model, identity and selection checks |
| `chatCompatibility` | Existing StageOneTests chat audience, routing and cursors |
| `selectionCompatibility` | Existing StageOneTests selection and lifecycle checks |
| `campaignCompatibility` | Detached native DTO installation, map selection and geometry, initiative, properties, macro tables, passive libraries and decoded image disposal |
| `campaignResourceShutdown` | Optional, standalone-only 1.18.9. Guarded native lookup during shutdown, EOF, lookup failure before callback entry, normal settlement, deadline expiry with ownership retained, late settlement, supervisor termination and exit status |
| `campaignPartialFirstInitialization` | Optional, standalone-only 1.18.9. Guarded early partial write, flag retention, later callback suppression, pending-operation fencing and fresh recovery |
| `campaignPartialInitialization` | Optional, standalone-only 1.18.9. Guarded native partial writes, late assertion failure, owner teardown, recovery and campaign isolation |
| `campaignJavaScriptFirstInitialization` | Optional, standalone-only 1.18.9. Guarded four-handler order, flag timing, early guest failure, cleanup, fresh preparation and campaign replacement |
| `campaignJavaScriptInitialization` | Optional, standalone-only 1.18.9. Guarded direct JavaScript event dispatch, asset identity, callback order, datastore effects, guest failure and replacement |
| `campaignRepeatedInitialization` | Optional, standalone-only 1.18.9. Guarded ordered callbacks, repeated initialization, retained native data, context recreation, campaign replacement and guest failure |
| `campaignLinkedInitialization` | Optional, standalone-only 1.18.9. Guarded native `onFirstInit`, linked JavaScript, datastore confirmation, pending replacement, guest failure and unreviewed-source denial |
| `campaignRegistration` | Optional, standalone-only 1.18.9. Guarded native registration, namespace and context verification, pending registration, identity and context failures, disposal and replacement |
| `campaignLibraries` | Optional, standalone-only 1.18.9. Guarded passive archive discovery, native import, duplicate requests, identity and archive failures, replacement during publication and shutdown cleanup |
| `blankCampaignStartup` | Optional, standalone-only 1.18.9. Guarded native personal startup, GM admission, roster and player-zone updates, Grasslands activation and asset checks, failure cleanup, shutdown, EOF and explicit detached replacement. |
| `campaignLifecycle` | Optional, standalone-only 1.18.9. Packaged IPC installation, replacement, stale-ID and resource-failure preservation, shutdown and cleanup |
| `applicationLifecycle` | Optional, standalone-only 1.18.9. Guarded packaged adapter readiness, status, external shutdown, EOF, invalid startup inputs and class order |
| `offlineLifecycle` | Optional, standalone-only 1.18.9. Existing Python supervisor exercises actual adapter IPC, EOF, shutdown, denial and preservation in 11 guarded sessions |
| `formatCheck` | Optional. Check only new compatibility Java with upstream Google Java Format 1.24.0. First use resolves the SHA-256-pinned formatter from Maven Central |

```powershell
.\gradlew.bat --no-daemon @inputs startupCompatibility
.\gradlew.bat --no-daemon @inputs build applicationLifecycle campaignLifecycle campaignLibraries campaignRegistration campaignLinkedInitialization campaignRepeatedInitialization campaignJavaScriptInitialization campaignJavaScriptFirstInitialization campaignPartialInitialization campaignPartialFirstInitialization campaignResourceShutdown offlineLifecycle formatCheck
```

The most recent probe invocation writes `build/reports/compatibility.json`
with selected release and dependency identities, build and patch hashes,
Java and Gradle versions, package and class-tree SHA-256 and per-task outcomes. Check the
Gradle exit status as well. A configuration or compilation failure before
a probe runs cannot produce a new probe report. Keep evidence separately
before cleaning build outputs. The optional supervisor creates a fresh
`build/reports/<task>-<id>` directory. Existing [connected and restricted
tests](TESTING.md#scenario-qualification) retain their own permissions,
inputs and evidence. No default task runs them.

### Increment 20A.1 validation

The `campaignResourceShutdown` task reran the five Increment 19 cases
with exit code 0 and added two tests against the real 15-second wait.
The probe held a native JavaScript resource lookup and checked the
campaign, library, Graal context, resolver, datastore and scoped assets
after the incomplete-shutdown event. The supervisor terminated one JVM
while the lookup was held. Windows returned exit code 1 and native
cleanup remained incomplete. In the other JVM, releasing the lookup
allowed exactly one disposal, preparation worker exit and campaign
release. That JVM suppressed the late IPC reply and returned exit code 1
because shutdown missed its deadline.

The reports are under `artifacts/i20a1/build/reports`.

### Increment 19 validation

The isolated `artifacts/i19` build uses pinned MapTool 1.18.9 and the
existing 56 source inputs. The resource shutdown cases use the
[Increment 16 success archive](#increment-16-validation) and its
native linked handler asset. The adapter JAR SHA-256 is
`FE7240B87235F1AC477A6B003C0AC0302C9E989A9DF5E03BD3DF424DD3750C37`.
The package, compatibility report and guarded traces are under
`artifacts/i19/build/libs` and `artifacts/i19/build/reports`.

| Guarded case | Boundary exercised |
|---|---|
| `resource-drain` | Explicit shutdown during the first native asset lookup; duplicate shutdown queued behind it |
| `resource-eof` | EOF on the owned control stream during the first lookup |
| `resource-failure` | Native lookup fails after the close-admission EDT turn and before callback entry |
| `resource-settlement` | Both callback phases finished; publication reply still pending |
| `resource-completed` | Normal registration result delivered before shutdown |

The existing `campaignLibraries` and `campaignRegistration` checks
retain coverage for archive preparation shutdown, stale preparation
publication and callback-free registration settlement. The Gradle build, formatter,
five JVM compatibility probes and 47 guarded IPC cases passed. All five
new cases recorded zero network checks and zero protected writes, and
the connected-startup-order negative control was denied as expected.
See the [native shutdown trace](STARTUP-RECONCILIATION.md#increment-19-shutdown-during-native-resource-loading).

### Increment 18 validation

The isolated `artifacts/i18` build uses the pinned MapTool 1.18.9
release and the existing 56 source inputs. The reviewed
`org.headless.jspartialfirstinit` 1.0.0 fixture archive SHA-256 is
`D653D3C8E793585FE9E585F6528CA1EA2776572166E469107A71FAA3B9FA945A`.
The native linked handler asset key is
`fe670c6ac8609cd02e0636dced52d2a4`.

The guarded case checks a single surviving first-handler write, the
native flag remaining true, both ordinary callbacks staying unentered,
restoration and teardown, fresh preparation and campaign isolation.
With settlement held, it tests four conflicting IPC requests against
the same pending operation. It recorded zero network checks and zero
protected writes. The Gradle build, formatter, five JVM compatibility
probes, and 42 guarded IPC cases passed. The connected-startup-order
negative control was denied by the guard as expected. The tested
adapter JAR SHA-256 is
`811AE7AE6C842C4552B94C3DD45EA34E866F653F5959CC4ABAE59F38401EA386`.
The package, compatibility report and guarded trace are under
`artifacts/i18/build/libs` and `artifacts/i18/build/reports`. See the
[native lifecycle and EDT investigation](STARTUP-RECONCILIATION.md#increment-18-partial-first-initialization-failure).

### Increment 17 validation

The isolated `artifacts/i17` build uses the pinned MapTool 1.18.9
release and the existing 56 source inputs. The reviewed
`org.headless.jspartialinit` 1.0.0 fixture archive SHA-256 is
`81CA18DB010C6C72CA13101FECE2D577C2A37C1A47DAE7E9737A1FE4C92EA507`.
The native linked handler asset key is
`f026fc104ecedea3f389cda21c1e46c6`. The tested adapter JAR SHA-256 is
`B44EB9127D9F003E76A1084920EC8B818F2115007CC2AE260F558618ADCCB5AB`.
Find the package, compatibility report and guarded session trace under
`artifacts/i17/build/libs` and `artifacts/i17/build/reports`.

The guarded persistent case exercises a one-shot native assertion
after three confirmed writes, failure reporting before disposal,
fresh successful preparation of the same archive, explicit
re-registration, and independent campaign replacement. It observes
the pending registration and verifies that a competing replacement
is rejected before the failure response. The focused case recorded zero
network checks and zero protected writes. The Gradle build, formatter,
five JVM compatibility probes, and 41 guarded IPC cases passed. The
connected-startup-order negative control was denied by the guard as
expected. See the [native lifecycle trace](STARTUP-RECONCILIATION.md#increment-17-partial-native-initialization-and-recovery).

### Increment 16 validation

The isolated `artifacts/i16` build qualifies the two reviewed
`org.headless.jsfirstinit` version 1.0.0 variants on pinned MapTool
1.18.9 and the existing 56 source inputs.

| Fixture | Archive SHA-256 | Native handler asset key |
|---|---|---|
| Four-handler lifecycle | `A306E118B52DFB4F83C2C803C8ADA5186451B608DFE02F1C78EF84A10DB45241` | `1db760fc7172c1adb6fddfd123616b74` |
| Guest failure in JavaScript `onFirstInit` | `71A9CC1A44EAC97916AE5087A9B02EFE23ED8186BD8DE31173A7AAA5634ECACE` | `359c6a19fe37df5ecaa177eb173c4157` |

The success case records entry and exit flag values, native datastore
readback, duplicate and explicit re-registration behavior, and
replacement while the registration completion boundary is held. The
failure case records the native exception, verifies the flag remains
true and the later callbacks stay unentered, and checks disposal
across fresh preparation in the same campaign and after replacement. Both
cases recorded zero network checks and zero protected writes. The
Gradle build, formatter, five JVM compatibility probes and 40 guarded
IPC cases passed. The connected-startup-order negative control was
denied by the guard as expected. The tested adapter JAR SHA-256 is
`933A21FBD01B0D9445F2EB74618EA1DE3B4F0CC3634030C38BC28562012FDA8E`.
The package, compatibility report and guarded traces are under
`artifacts/i16/build/libs` and `artifacts/i16/build/reports`.
See the [native lifecycle trace](STARTUP-RECONCILIATION.md#increment-16-native-javascript-onfirstinit-and-failure-semantics).

### Increment 15 validation

The isolated `artifacts/i15` build qualifies the two reviewed
`org.headless.jsinit` version 1.0.0 variants against pinned MapTool 1.18.9
with the existing 56 source inputs.

| Fixture | Archive SHA-256 | Native handler asset key |
|---|---|---|
| JavaScript lifecycle | `93F36D558633EDAC5DCB6E76E1E910EB76B20AA587BA08827939676C71AF8B23` | `8d2f6a09b3ee63388f3d261ddee425b7` |
| Guest failure in JavaScript `onInit` | `83FFC618757B94C97C79B3B4C5860C7431D09E594CD67B6BD59D33272F4AF8A5` | `652e3b3cbb22de8e024299d3596131fc` |

The persistent case verifies mixed-language order, native datastore
readback, re-registration with a new context, and independent execution
after campaign replacement. The failure case checks the guest exception,
the first-callback effect, absence of subsequent writes, resolver
restoration and native disposal. Both cases recorded zero network checks
and zero protected writes. The Gradle build, formatter, all five JVM
probes and all 38 guarded IPC cases passed. The connected-startup-order
negative control was denied by the guard as expected. The tested adapter
JAR SHA-256 is
`85EB135442013ACBCD4D43A5FFD99DB9FB7939E2593BCDA1B0D6643F3A080DB0`.
The package, compatibility report and guarded event traces are under
`artifacts/i15/build/libs` and `artifacts/i15/build/reports`. See the
[native event trace](STARTUP-RECONCILIATION.md#increment-15-native-javascript-initialization-events).

### Increment 14 validation

The isolated `artifacts/i14` build qualifies the two reviewed
`org.headless.repeatedinit` 1.0.0 fixtures on the same MapTool 1.18.9
baseline and 56 pinned source inputs used by Increment 13.

| Fixture | Archive SHA-256 | Native linked asset key |
|---|---|---|
| Repeated initialization | `872249B46F306B1219813421D9C4D61096AE76BB1BBB5B2BD3C6043598F3B580` | `1a3208d4fdc5d94fc84bc49aa3d1427a` |
| Guest failure in `onInit` | `5FC3590DABEFE75BB14C51A19BDA2612588478AC6AE19E6105DE5872003E4660` | `416292f864da65995c5cff13c622478c` |

The persistent success case verifies ordered completion, native flags,
confirmed LONG values, duplicate request idempotency, context closure and
recreation, same-store re-registration, and fresh initialization after
campaign replacement. It holds re-registration completion at the EDT
publication boundary and verifies that a competing replacement is
rejected. The failure case records the first callback's write and the
original Graal guest exception before verified native disposal. Both
cases recorded zero network checks and zero protected writes. The final
Gradle build, formatter, all five JVM probes and all 36 guarded IPC
cases passed, including the existing registration, preparation, campaign,
application and offline regressions. The connected-startup-order negative
control was denied by the guard as expected.

The standalone release JAR SHA-256 is
`23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9`.
The adapter JAR SHA-256 is
`B324E12BBE662EABF7E4E5007226382A3A07848669CEBBEF839CC3E44FB58409`.
Find the JAR and guarded session traces under `artifacts/i14/build/libs`
and `artifacts/i14/build/reports`.
See the [native lifecycle trace](STARTUP-RECONCILIATION.md#increment-14-native-oninit-and-repeated-initialization).

### Increment 13 validation

The isolated build at `artifacts/i13` uses the pinned MapTool 1.18.9
standalone JAR from upstream revision
`0016acbddd8958a588caa0c8faaee862420251e9`. The 54 patched sources and two
walker inputs use the existing build and compatibility selection.

| Reviewed `org.headless.linkedinit` 1.0.0 variant | Archive SHA-256 | Native linked asset key |
|---|---|---|
| Success | `4E6C556E3EFAC06FB3AC7A3029A433A16818A86459ED947F60C404CC8D8398EA` | `080d41778450534e3053995f8cd7480e` |
| Guest failure | `60CF5E49CFE1C4DD039722DC39DCD07E19CEB93E96C9D5FE274F8F7B6DF625E0` | `529389c40fc9f1b17d5e8b3f3c2d50b3` |

The cases cover a successful `onFirstInit` and replacement, a Graal
guest failure and disposal, and rejection of altered linked source.
Evidence includes registration and callback completion, native asset
identity, resolver restoration, success and failure datastore readback,
and preservation of the bundled libraries and application services.
The [startup trace](STARTUP-RECONCILIATION.md#increment-13-native-initialization-callback-and-linked-resource)
records the native dispatch and the adapter decisions.

The three Increment 13 cases recorded zero network checks and zero
protected writes. All five JVM probes, five registration cases, eight
preparation cases, the packaged campaign case, six application cases and
eleven offline IPC cases passed. The application suite includes the
expected guard denial during its connected-startup-order negative control.
The Gradle build and optional formatter passed.

The tested adapter JAR SHA-256 is
`D8752B7BD624ADBF75B20E31073529AD608FA42F62A51D37840523EDA5C7E0B1`.
The adapter and full compatibility report are under
`artifacts/i13/build/libs` and `artifacts/i13/build/reports`.

### Increment 12 validation

The isolated build at `artifacts/i12` qualified the synthetic
`org.headless.registration` version `1.0.0` archive. The five guarded
registration cases cover native completion and repeat registration,
replacement refused while completion is pending, shutdown with a pending
reply, a foreign JavaScript context conflict and invalid archive denial.
The native event traces verify context and datastore disposal, unchanged
resolver binding and preservation of unrelated data until the campaign
itself is replaced. All five cases recorded zero network checks and zero
protected writes.

The tested runtime JAR SHA-256 is
`0BD47EBD024EE4A2A702014818936134A048AD74C069E96E22F6F4FD9BB59A39`.
Find the runtime, compatibility report and registration traces in the
isolated build's `build/libs` and `build/reports` directories.

### Increment 11 validation

The eight guarded campaign library cases verified discovery of three
bundled namespaces, preparation in two campaign generations of one JVM,
duplicate handling, rejection of stale publication, shutdown with a
pending preparation, grant denial, missing and mismatched archives,
invalid ZIP contents and native metadata import failure. All eight
recorded zero network checks and zero protected writes. The success and
invalidation probes found no published global archive or add-on
registration. The five JVM probes, packaged campaign and application
checks, eleven offline IPC cases and formatting also passed.

The isolated build and case traces are under `artifacts/i11/build`.
Its runtime JAR SHA-256 is
`5F7F65E957B2FF798A30D3BA974051EFA7743465381C1FB149A334050BDFC429`.
The prior Gradle outputs and native compatibility source inventory are
preserved.

### Increment 10 validation

The isolated build at `artifacts/i10` passed all five JVM probes,
the campaign IPC scenario, six application lifecycle cases, eleven
offline lifecycle cases and formatting. Both campaign checks recorded
zero network checks and zero protected writes. The campaign IPC
supervisor verified explicit shutdown and cleaned up its session directory.
It recorded the JSON responses and events and the native class trace in
`build/reports/campaignLifecycle-*`. The Gradle report and JAR are in the
same isolated build's `build/reports` and `build/libs` directories.

The runtime JAR SHA-256 is
`2EBA8F9B198059D810383C84C3966A57891E68F0AFB399A01DB6BC5E74305038`.
The build retains the existing 54 overlay inputs and two walker inputs.
Generated source publication now copies the verified staged directories
because Windows denied a directory move during validation. The workspace
retains the earlier build outputs and evidence.

### Increment 9 validation

The Increment 9 Gradle build, all four focused JVM probes, all six
application lifecycle cases, all eleven offline lifecycle cases and
formatting passed on the standalone 1.18.9 lock. The application process
answered status after ready and exited successfully after external
shutdown or EOF. Those runs observed no network checks, no protected
writes and no persisted asset-cache files. The connected ordering case
recorded one denied connection check before socket connection. It
qualifies startup ordering, with connected handshake behavior covered
by the prior evidence at its recorded scope.

The isolated build under `artifacts/i9` preserves the foundation output
in `build/`. Find the new artifact and report in its `build/libs` and
`build/reports` directories. The new JAR SHA-256 is
`DC8672BF6C01E10D0986267BDB44A0A8E29EACB74F4DC6A79ED1F48FF2392784`.
The class inventory has 375 entries. Compared with the foundation
build, 365 are byte-identical, nine changed within the startup classes
and their nested classes, and NativeApplication is new.

### Foundation validation

On Windows x64, Temurin 21.0.13.1+2 and Gradle 8.5 compiled the working
tree based on `3afd3a0` with the external standalone-only lock and a
56-entry source ZIP. The sparse tree and ZIP produced identical JARs.
The formatter passed. Missing profile, mismatched release/lock and
wrong normalized source digest each stopped before compilation.
All 374 packaged class paths and bytes matched the
retained Increment 8 standalone artifact
`production-9cd45b188f7940e58cdc340e3765773c`, class-tree SHA-256
`F4B6C4BD13BD60386E05EB8C7E768B3A8C51FF95054B2D6A5ECB5E84603B4347`.
All four focused probes passed. The offline supervisor recorded two
normal exits and nine expected rejections, no network checks or protected
writes, and successful cleanup. This reuses framework evidence at its
[recorded scope](STARTUP-RECONCILIATION.md#reuse-and-next-application-boundary).
No live, graphical, framework execution or release acceptance is implied.
