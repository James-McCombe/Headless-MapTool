# Native pathfinding design and isolated proof

The C# MCP server exposes `preview_movement_path` through the persistent
trusted GM session. The native Java adapter calculates a single route from
a token's current position using the adapted MapTool 1.18.9 walkers.
The isolated proof shares the route calculation and keeps its own launcher,
independent of the regular Java overlay and C# console. The owner accepted
MVP 1D.4A–D after offline testing and the connected GM desktop comparison.

## Reuse decision

The 22 December 2026 compatibility assessment compared the standalone MapTool
1.18.9 JAR at revision
[`0016acbddd8958a588caa0c8faaee862420251e9`](https://github.com/RPTools/maptool/tree/0016acbddd8958a588caa0c8faaee862420251e9)
with nightly-20261222 at revision
[`4b9450efb946528609d43d5d239c302e99178159`](https://github.com/RPTools/maptool/tree/4b9450efb946528609d43d5d239c302e99178159).
Their verified SHA-256 digests were respectively
`23cad5dc002750980adb3398a77a5f3f71a4fea4e6533e102d87c3a7cd1d12f9` and
`db2da31448cbebaab95474234adc25521c96d62dcb58a06f82a8ce06fca6543f`.

The source and bytecode assessment found that both versions of
`AbstractAStarWalker` dereference the desktop frame before checking for the
renderer. Simply bypassing that block loses movement topology and fog
preparation. Both versions also contain desktop debug-label mutations.
The A* implementation itself is largely stable. Eleven of the thirteen
reviewed sources match after normalizing license URLs and line endings.

The thirteen sources include the ten under `client/walker`,
`MovementBlockingTopology`, `RenderPathWorker` and `SelectionSet`.
Microsoft OpenJDK 21.0.13.1 was used for isolated `javac -proc:none -encoding
UTF-8` compilation with empty source search and output directories, and only
the named standalone JAR on the classpath.

| Source set | 1.18.9 JAR | Nightly JAR |
| --- | --- | --- |
| 1.18.9 pathfinding (13 files) | Pass, 18 classes | Fail, 3 errors |
| Nightly pathfinding (13 files) | Fail, 3 errors | Pass, 18 classes |
| Existing client (38 overlay, 26 main, 26 test files) | Pass, unchecked-operation note | Fail, 481 errors across 51 files |

All failures returned exit code 1, with cascading errors included. The
cross-version walker errors were in fog and footprint interfaces. Source
comparison also found the frame dependency in 1.19.0-rc.1. The assessment
ran no route searches and established no desktop parity. A version upgrade
would require extensive reconsideration of the client and host overlays,
protocol and security behavior while leaving the frame dependency in place.

The design adapts the pinned native walker and reuses native search,
movement topology, terrain cost and footprint behavior.
The extraction is independent of MCP and follows the direction suggested
in the [upstream walker API discussion](https://github.com/RPTools/maptool/issues/4619#issuecomment-2457930417).
That discussion proposes explicit inputs captured at a stable model boundary,
then calculation serialized against updates for each walker. Desktop waypoint
generation and the separate race in issue #4619 remain outside this change.

The reusable boundary is a synchronous calculation on detached inputs. It
uses Java geometry classes without creating a hidden frame or renderer.
A desktop caller could capture a stable view, run the calculation on a
worker and draw the returned cells only if the view still matches. The
isolated tests establish that the calculation can run without the UI.
Measuring desktop latency and integrating result delivery on the event
thread would require separate work.

## Isolated native contract

The reusable Java parts are the
[two-class walker patch](../src/MapTool.Headless.Java/src/isolatedPathfinding/walker.patch)
and its companion helpers
[`PathPreview.java`](../src/MapTool.Headless.Java/src/isolatedPathfinding/java/net/rptools/maptool/client/walker/astar/PathPreview.java)
and [`PreviewMasks.java`](../src/MapTool.Headless.Java/src/isolatedPathfinding/java/net/rptools/maptool/client/walker/astar/PreviewMasks.java).
The [shared build script](../src/MapTool.Headless.Java/PathPreviewBuild.ps1)
applies the patch to copies of the pinned sources and renames the two walkers
before compilation. This preserves the native A* search loop and leaves the
ordinary walkers in the JAR. The resulting classes have no dependency on MCP,
C#, the test launcher or its isolation guards.

`net.rptools.maptool.client.walker.astar.PathPreview.compute` operates on
an explicitly supplied, exclusively owned detached zone, square-grid start
and goal cells, a token footprint, an optional moving-token identifier,
terrain exemptions, native walker metric, a VBL movement policy and work
limits. A second overload accepts `initialSearchSquares`, a positive integer
geometric step window which defaults to 25. The caller must detach the zone
from any live model and keep the zone and footprint stable through the
synchronous call. Native legacy
getters may normalize local values and caches, so a detached model is
required even when only requesting a preview.

The proof uses restricted movement and a GM viewpoint with fog excluded.
Movement blocking layers (MBL) apply. The caller explicitly selects whether
vision blocking layers (VBL) also block movement. Preparation excludes
the supplied moving token's own masks. Native walls, terrain and footprint
rules remain applicable. Each call owns and closes a fresh walker with
zero initial leg distance and diagonal parity. Existing distance and
cancellation flags on caller points are discarded. The detached walker
omits desktop debug labels and event-bus registration.
The API receives cell coordinates directly and provides no conversion
from unsnapped token positions or desktop selection state. The preview
does not constrain a GM's ability to reposition tokens manually.

The result distinguishes `SUCCESS`, `EXHAUSTED`, `TIMEOUT`, `CANCELLED`,
`WORK_LIMIT`, `INVALID_INPUT` and `GEOMETRY_ERROR`. Only success returns
ordered immutable cells and the native rounded distance in zone units.
Exhaustion is relative to the native search envelope. Pinned native A* can
otherwise return a fallback containing the endpoints and zero distance for
cancellation, timeout or search exhaustion. The search outcome is therefore
captured directly. A valid same-cell zero distance is a separate case.

## Adaptive search and mask selection

The first window is raised to at least the direct geometric step count.
It admits cells whose minimum steps from the start plus minimum steps to the
goal fit within that window, using Manhattan distance for `NO_DIAGONALS`
and Chebyshev distance for the other square metrics. A retry widens the
window by five steps. Exhaustion with a reachable neighbor clipped by the
window triggers a retry. A blocked goal, or exhaustion when no reachable
neighbor was clipped, yields `EXHAUSTED`.

The walker can accept a found route when the window covers the native
search domain, its raw cost is zero, or the raw cost is no greater than the
window and applicable native terrain cannot discount a single step below
one. Otherwise it widens the window to investigate additional routes. The
discount check follows native summed multipliers and `FREE` exemptions.
The native A* heuristic and metric behavior are retained. The heuristic
can overestimate the remaining cost on discounted or free terrain, so even
a full search window does not guarantee the cheapest route. The full
relevant mask bounds, walls, terrain and native padding determine the finite
native domain even when distant mask contours have been omitted from a round.

`PreviewMasks` validates and indexes relevant source contours once, including
those outside the initial window. It derives conservative two-end lower
bounds for each precision-padded envelope from the occupied-cell offsets
of the moving footprint and the native grid centers. It includes every
eligible contour and the transitive closure of overlapping envelopes of the
same topology type. Whole contours preserve winding, holes and islands.
Token transforms retain their native order, and selected subsets retain the
original pairwise union tree, including slots for omitted inputs. This uses
the native `Area`, `MaskTopology` and `MovementBlockingTopology` behavior
on the selected geometry. Walls and terrain remain available to the walker
for every attempt.

Each expansion adds previously omitted contours as needed. Unchanged
selected inputs and unions are cached for the request. Native prepared
topology and ray checks are reused while the selection remains unchanged.
A changed selection invalidates those native checks and charges its newly
prepared polygon points against the same cumulative budget. Each search
attempt starts with a fresh native search frontier and shares the original
deadline and expanded-node allowance.

The proof restricts both search input and search work.

| Input | Supported bounds |
| --- | --- |
| Deadline, expanded nodes | 1–5,000 ms, 1–20,000 nodes |
| Grid, zone scale | Native square with 9–350 pixel cells, absolute offsets ≤100,000 pixels, positive units/cell ≤10,000 |
| Endpoints and world geometry | Absolute cell coordinates ≤2,048 relative to grid offset |
| Footprints | Scale >0 and ≤16, at most 64 occupied cells, absolute cell offsets ≤16 |
| Models and terrain | At most 128 tokens and 1,024 aggregate terrain cells, finite terrain values with magnitude ≤10,000 and nonnegative ADD |
| Walls | At most 128 walls and 256 vertices |
| Masks | Straight polygon paths only, 16,384 aggregate source scan segments, 512 per token mask or selected union, 512 distinct selected source segments across attempts |
| Mask preparation | 32,768 indexed comparison pairs, 262,144 construction pairs and 2,048 native prepared polygon points, cumulative across selection changes |
| Token mask data | Positive dimensions ≤1,000,000, positive X/Y/size scales ≤16, absolute local and anchor coordinates ≤1,000,000 |

Unsupported grid types, invalid scales, unknown moving token IDs, invalid
coordinates, curved paths or variable occupied-cell offsets detected during
footprint use produce `INVALID_INPUT`. The footprint must include its anchor
and retain its origin-relative occupied cells when translated. Materializing
a native footprint precedes the occupied-cell check. An individual native geometry
operation may also run beyond the cooperative deadline. These limits apply
to trusted synthetic inputs and do not constitute hard bounds on all native
allocation or runtime work.

Native mask conversion can silently omit invalid or precision-collapsed
polygons. The preview compares the reconstructed mask areas by topology type
against the selected source unions and rejects invalid polygons or any
mismatch with `GEOMETRY_ERROR`. The externally bounded test JVM provides an additional
deadline. The patch retains the desktop entry path and policy preparation.
The initial detached proof established offline behavior. Subsequent connected
validation checked the restricted profile under a specific GM desktop
configuration.

## Offline validation

The dedicated [offline launcher](../src/MapTool.Headless.Java/README.md#isolated-native-pathfinding-proof)
uses the original standalone JAR and pinned source files with Java 21.
It runs synthetic fixtures only, with a separate classpath and no ordinary
client or host overlay. It verifies the JAR digest and the normalized digests
of the two pinned upstream walker files. The launcher allowlists text patch
paths and uses Git for forward and reverse applicability checks. It prints
the patch digest. Each run has separate build, data, home and temporary directories
under `artifacts/isolated-pathfinding`. The launcher bounds compilation to
120 seconds and the fixture JVM to 90 seconds. The child uses a restricted
environment and existing test-only preference and network guards in offline
mode. The Java 21 Security Manager provides limited test isolation and
requires trusted pinned inputs.

The test token uses the JAR's XStream deserializer on a constant XML literal,
with native `readResolve` supplying the legacy defaults. No consumer,
campaign or user-provided data is accepted.

In the original proof on 22 December 2026, Windows PowerShell 5.1 and
Microsoft OpenJDK 21.0.13.1 compiled the proof without diagnostics.
All 64 synthetic route checks passed,
with 46 successes and 18 expected `EXHAUSTED` outcomes. The separate safety
suite passed. The JVM trace confirmed initialization of the native square
walker without initialization of MapTool, its client, server, desktop frame
or zone renderer. The JVM emitted the expected Java 21 Security Manager
warnings. A separate run with a mismatched source file stopped before
compilation.

Five desktop reference screenshots informed these synthetic cases. They use
50-pixel cells, five units per cell, alternating diagonal costs and a start
at (0, 0). The fixtures do not load the campaign or recreate its exact geometry.

| Reference | Synthetic result |
| --- | --- |
| Short move | (-1, -2) costs 10 units. |
| Long move | (-9, -2) costs 50 units. Creature speed is outside the calculation. |
| Destination inside MBL | (0, -3) yields no route or distance. A separate same-cell query succeeds with one cell and zero distance. |
| Detour | (0, 4) costs 20 in the clear and 30 around either an enabled wall or a movement mask. Each detour step clears the barrier. |
| Mixed MBL and VBL | All eight neighbors were checked with VBL blocking off, on, then off again. MBL and combined masks always blocked. Only the VBL-only target changed with the policy. |

[Other route checks](../src/MapTool.Headless.Java/src/isolatedPathfinding/test/net/rptools/maptool/client/walker/astar/PathPreviewTests.java)
cover all four square metrics, stacked terrain and exemptions,
own and other token masks, larger footprints, polygon holes and disjoint
parts. [Safety cases](../src/MapTool.Headless.Java/src/isolatedPathfinding/test/net/rptools/maptool/client/walker/astar/PathPreviewSafetyTests.java)
cover precision loss, work limits, deterministic timeout,
interruption during search, invalid inputs, repeatability, immutable results
and preservation of caller inputs and synthetic zone state including labels.

The additional [adaptive fixtures](../src/MapTool.Headless.Java/src/isolatedPathfinding/test/net/rptools/maptool/client/walker/astar/PathPreviewAdaptiveTests.java)
cover detours, terrain discounts, cumulative work limits, dense geometry,
translated footprints, contour selection and malformed token masks. They
also compare initial windows of 1 and 128 squares on the same small maps.
The larger window covers all the geometry. For each of four native metrics,
the tests check a straight route, a diagonal, a blocked goal and a detour
against explicit expected outcomes. Equivalent routes can use different cells.

## Standalone outward reachability proof

[PathReachability](../src/MapTool.Headless.Java/src/isolatedPathfinding/java/net/rptools/maptool/client/walker/astar/PathReachability.java)
uses the same detached-square-grid validation, movement masks, footprint and
native neighbor evaluation as the route preview. A cost-ordered outward search
retains both native diagonal parity states for each cell. It compares the
native rounded map-unit distance with an externally supplied allowance;
settled destinations include the origin and are deduplicated by cell. It has
no goal heuristic or goal corridor. Existing goal-directed previews retain
their adaptive windows.

The search reports `SUCCESS` and `searchComplete=true` only after its affordable
frontier is exhausted. `reachableCount` then counts all qualifying destinations
in the accepted detached movement model. On `WORK_LIMIT` or `TIMEOUT` it is a
lower bound based on settled destinations. Cancellation, invalid input and
geometry errors return no destinations. `resultsTruncated` independently
indicates omitted settled destinations and `detailsTruncated` indicates omitted
requested routes for returned destinations. Each returned destination has its
native distance and step count; optional route cells include the origin.

The calculation reuses the five-second cooperative deadline, 20,000 expansion
limit and existing snapshot geometry, token, terrain and coordinate limits.
All movement contours are validated. The selector retains whole contours within
a conservative outward envelope and their existing overlap closure. For a
budget in native units, the radius in steps is bounded by the expansion cap
and `ceil(budget / unitsPerCell) + 2 * terrainCellCount + 2`. A settled path
cannot repeat a cell/parity state, so this accounts for discounted or free
terrain even when its effective step cost is zero. The extra steps cover
native rounding and the next evaluated edge. The existing two-end contour
selector receives the origin twice and twice this radius. Native walls remain
prepared as before. Exceeding preparation limits or reaching an affordable cell
beyond the supported coordinate envelope produces an incomplete result. Output is bounded to 512 destinations, 256 cells per
optional route and 4,096 route cells in total. The search is independent of
game systems, accepts nonnegative supported movement costs and has no fog or
player-view semantics. The deadline is cooperative, including native geometry
checks, rather than a hard process deadline.

[ReachabilityTests](../src/MapTool.Headless.Java/src/isolatedPathfinding/test/net/rptools/maptool/client/walker/astar/ReachabilityTests.java)
passed in the guarded Java 21 offline launcher with the existing preview
fixtures. An independently enumerated open square grid with five map units per
cell and a 40-unit allowance contains 205 destinations (including the origin)
under `ONE_TWO_ONE`. The fixtures also verify all four square movement metrics,
terrain, rounding, parity through free terrain, topology, footprint and failure
boundaries. The integration exposes this proof as the read-only
[`get_reachable_cells` operation](PROTOCOL.md#native-pathfinding-and-reachable-cells) (historical source: `docs/PROTOCOL.md#reachable-cells`) through the
existing detached capture and shared worker. Consumer Experiment 1C completed
read-only live acceptance on Drann Quays. A hypothetical 40-map-unit allowance
returned 118 cells including the origin, with `searchComplete=true` and
`resultsTruncated=false`. The separate offline open-grid reference remains 205
cells at the same scale, allowance and metric. These results describe different
geometry, not a discrepancy. See the
[frozen consumer experiment record](../CHANGELOG.md#historical-reference-index) (`docs/CONSUMER-EXPERIMENTS.md#consumer-experiment-1c--native-reachability-validation`).

Consumer Experiment 1C observed repeatable `work_limit` with zero expansions
at a 40-unit allowance on Drann Quays. The saved response carried snapshot
metadata, confirming capture succeeded; it did not retain the failing guard.
The original outward proof selected every movement contour. An offline
515-segment distant-mask fixture reproduced the same failure while point
preview succeeded. The bounded selection correction preserves the complete
205-cell region in standalone and connected synthetic snapshots. Relevant
nearby geometry over the original 512 selected-segment limit still fails with
`failureStage: "mask_selection"` and `workLimit: "selected_mask_segments"`.
Free-terrain, cost, rounding, cancellation and existing preview fixtures passed.
The earlier numeric Drann Quays replay documented 410 MBL contours and 6,346
source segments; its pinned archive was unavailable for this retest. The exact
guard encountered by the historical live request remains unverified. The
historical response did not report a failure stage, so the exact guard cannot
be attributed directly to that call. The reproduced 515-segment distant-mask
fixture and selected-segment limit establish the contour-selection root cause
and correction independently of that missing diagnostic.

### Consumer Experiment 1C live acceptance

On 2026-12-24 the registered Release runtime reported version `1.0.0`, commit
`a53ac02c8eb05499f9d0fa592ce48c736c904ce1` and build timestamp
`2026-12-24T01:46:11.5751874Z`. The synchronized GM session used a 50-pixel
square grid with `unitsPerCell = 5`, `ONE_TWO_ONE`, rounding `NONE`, and
movement blocking by VBL disabled. The Abandoned Zealot's start cell was
`(54, 11)`. With a hypothetical 40-map-unit allowance, the summary request
completed in approximately 243 ms and returned 118 cells including the origin
(117 movement destinations), after 218 expanded nodes. It reported
`searchComplete=true`, `resultsTruncated=false` and `detailsTruncated=false`.
The serialized summary was approximately 7.6 KB.

An optional detail request returned the same 118 destinations, costs and step
counts. It supplied 118 complete routes containing 703 ordered route cells,
with no detail truncation, in approximately 25.4 KB of serialized result JSON.
Candidate F `(55, 19)` cost 40 units in both reachability and independent
`preview_movement_path` results, with eight steps and matching ordered route
cells. Candidates A–D remained over budget at costs 70, 65, 75 and 75. Candidate
E `(57, 17)` remained absent from the complete affordable region and its
individual preview returned `exhausted`. The complete region establishes that
E is outside this 40-unit allowance under the supported native model. Its route
cost beyond the allowance is unknown. A new candidate `(54, 18)` also matched
between operations at 35 units and seven steps. See the
[frozen experiment record](../CHANGELOG.md#historical-reference-index) (`docs/CONSUMER-EXPERIMENTS.md#consumer-experiment-1c--native-reachability-validation`)
for the full consumer observation.

## Persistent GM observer

The [snapshot builder](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativePathSnapshot.java)
captures the current token anchor, footprint, terrain exemptions, units,
rounding and server policy on the Java event dispatch thread. The search can
detour beyond a straight segment, so capture includes the relevant map masks,
walls and contributing tokens in native order. The proof's adaptive selector
then decides which contours to prepare. The 128-token input limit applies to
the source map before filtering.

Three 1.18.9 details constrain this read-only copy.

- Constructing a square grid fires `GridChanged`. The builder clones the exact
  square grid type and replaces its mutable references on the detached copy.
- The `Token` constructor copies campaign properties. The builder deserializes
  only a fixed blank token literal through the bundled XStream library, then
  assigns bounded movement fields. Request and campaign data never enter the
  XML parser. It reads legacy defaults without normalizing the original token.
- Serializing mask areas through native DTOs can reduce precision. Direct
  `Area` copies preserve contours. Assigning them to the detached zone avoids
  global change events. The builder relies on private fields in the pinned
  model for event-free assembly and access to unnormalized values. Recheck
  these fields and the preservation fixtures before changing MapTool versions.

The [preview worker](../src/MapTool.Headless.Java/src/main/java/net/rptools/maptool/headless/NativePathPreview.java)
accepts one job at a time. The cooperative five-second and 20,000-node search
limits apply after capture. Ordinary reads and native updates can proceed
during the search. The model thread checks GM access, session health, model
identity and observed changes again before returning a result. This detects
local invalidation without providing an atomic server revision.
Reachability uses the same slot and checks, captures no goal-specific input,
and evaluates the snapshot with the supplied map-unit allowance.
The synthetic connected fixture verifies 21 reachable cells at a five-unit
allowance and 2.5 units per cell, native obstacle exclusion, response limits,
shared-slot contention, cancellation, policy and mask changes, token and map
replacement, connection loss and recovery. It passed offline with the network
guard and the existing path snapshot and preview regression fixtures. Live
acceptance is complete for the Drann Quays scenario documented above. Broader
performance characterization across campaign snapshots remains unmeasured.

## Connected GM desktop validation

Eight read-only previews through one persistent replacement MCP connection to
MapTool 1.18.9 matched all five GM desktop references confirmed by the owner
from screenshots. The configuration used a snapped one-cell token, a
50-pixel square grid, five units per cell, `ONE_TWO_ONE`, rounding `NONE`
and `vblBlocksMovement` false.

| Desktop reference | Connected MCP result |
| --- | --- |
| Short route | Success, 10 units and 2 steps |
| Long route | Success, 50 units and 9 steps |
| North blocked destination | Exhausted, with no ordered cells or distance. The desktop lost its path and displayed zero. |
| South leftward detour | Success, 30 units and 5 steps, with an identical repeat |
| Extended route | Success, 155 units and 29 steps |

The same-cell control succeeded with zero units and zero steps. The direct
lines for the north, south and extended targets contacted MBL and WALL_VBL,
with MBL blocking movement. These results establish agreement for the five
reference cases. See the
[frozen MVP 1D.4D validation record](../CHANGELOG.md#historical-reference-index) (`CHANGELOG.md#mvp-1d4d-desktop-validation`).

## Gridded coordinate measurement qualification

At this investigation checkpoint, the console's gridded `getDistanceToXY()`
was guarded. The production preview answers a restricted movement
question, while pinned coordinate
measurement runs an unrestricted A* leg from each occupied source cell.
Both already use native Java models and square-walker rules.

| Concern | Pinned MapTool 1.18.9 | Existing Headless | RPTools PR #6409 |
| --- | --- | --- | --- |
| Preparation | `AbstractAStarWalker.calculatePath` obtains the zone renderer, player view, topology and exposed area, and schedules debug-label removal. The constructor indexes terrain and registers for topology events. | `NativePathSnapshot` captures the exact active zone and snapped token, metric, rounding, offsets, walls, masks and terrain on the EDT. The detached walker prepares bounded topology from that snapshot and calculates off the EDT. The request revalidates live inputs before reporting. | `DesktopPathInputs` acquires policy, topology and visibility at the desktop boundary. `CalculationInputs` supplies per-leg restriction, exemptions, topology revision and supplier, exposure, timeout and a diagnostic observer. |
| Search and grid | `AbstractAStarWalker` uses a priority queue, updates lower-cost parents and reconstructs the route from parent links. Square and isometric grids delegate to the square walker. Both hex orientations have native grid-specific walkers. Square metrics include diagonal parity for `ONE_TWO_ONE`. | Generated, separately named copies of the pinned A* and square walker keep the native square heuristics and neighbor evaluation. Preview adds bounded work, adaptive windows, cancellation and explicit failure statuses. The endpoint is square-only. | Keeps the native search and metric behavior. One calculation entry point receives explicit leg inputs. Waypoint operations obtain a fresh input for each leg and preserve prior route state on preparation failure. |
| Footprint, obstacles and terrain | Measurement starts each leg at a different source cell, with the default walker footprint and no key token. The `restrictMovement` flag defaults to false, so neighbor evaluation skips walls, MBL, VBL, fog and terrain costs. Restricted desktop movement translates the moving footprint, uses wall and mask intersections, and applies native terrain operations. | Preview always enables restrictions. It translates the actor footprint, excludes the actor's mask, applies terrain exemptions, always checks MBL and enables VBL masks according to server policy. It models an unrestricted GM view for fog. | Keeps restricted and unrestricted callers distinct. The coordinate-distance caller uses `DesktopPathInputs.unrestricted(zone)`. Topology caching includes source, policy and excluded token and is invalidated by geometry changes. Explicitly empty exposure means no exposed cells for independent callers. The desktop adapter preserves the prior unrestricted behavior for an empty exposed area. |
| Results and movement | `setWaypoints` runs the leg and `getDistance` reads its native rounded cost. Stock failed calculation can return fallback endpoints with zero cost and a cancellation marker. Desktop movement constructs a native `Path` with ordered cells and waypoints. | Preview only returns cells and cost on success. `NativeTokenMovement` checks the planned route and its inputs. `NativeMoveToken` records the previous coordinates, last zone and ordered single-leg `Path` in the token DTO. | Preserves ordered waypoint legs and carries native cost and diagonal parity across legs. The caller can observe considered nodes without a dependency on desktop debug labels. |

The PR's explicit per-leg inputs and separation of presentation from search
are compatible with the local 1.18.9 architecture. The pinned release already
has the underlying topology, grid, footprint and path model types. The PR
changes caller and walker signatures and uses the later
`ZoneView.getVisibility(view).exposedArea()` API where the pin uses
`getExposedArea(view)`. Its topology revision contract, waypoint rollback
and fog representation have broader effects than coordinate measurement
requires. The existing detached snapshot and bounded preparation already
serve restricted preview. No PR source, dependency, model schema or
protocol change is needed for the measurement boundary.
[RPTools PR #6409 and source diff](https://github.com/RPTools/maptool/pull/6409/files)

Pinned `TokenLocationFunctions.getDistance(Token,int,int,boolean,String,boolean)`
resolves the source zone, obtains `Token.getOccupiedCells(grid)` and
converts pixel destinations through the owning grid with
`Grid.convert(ZonePoint)`. Cell arguments are used directly. An explicit
metric uses the square walker where the grid supports metrics. Otherwise
the grid creates its own walker. For square and isometric grids the default
comes from server policy. Each leg uses `CellPoint.getDistanceTraveled(zone)`
for the source map's units and rounding, and the function takes the minimum.
When cell units are requested, stock Desktop divides that result by the
**current map's** units per cell. An inactive source map with a different
scale needs an explicit parity case. That last conversion is separate from
choosing the exact source zone. Topology and terrain may contribute to
the bounds computed by desktop preparation even though unrestricted
neighbor evaluation ignores their effects on steps.
[Pinned call site](https://github.com/RPTools/maptool/blob/0016acbddd8958a588caa0c8faaee862420251e9/src/main/java/net/rptools/maptool/client/functions/TokenLocationFunctions.java)

### Focused comparison

The isolated fixture ran the actual 1.18.9 JAR's unrestricted
`AStarSquareEuclideanWalker.getNeighbors` and native cell-cost conversion on
selected shortest legs. It supplied native topology directly for the stock
walker, and ran the full detached preview on the same synthetic zones.
Source and JAR bytecode confirm how the MTScript function selects and
reduces those legs. This fixture does not execute the full desktop macro,
desktop bounds preparation or the gridded Headless console branch.

| Representative case | Pinned unrestricted leg | Headless restricted preview |
| --- | --- | --- |
| Clear two-by-two diagonal, five units per cell, shifted negative pixel destination | 10 for `ONE_ONE_ONE`, 15 for `ONE_TWO_ONE`, 20 for both `MANHATTAN` and `NO_DIAGONALS` | Same costs across all four metrics |
| Destination in MBL or any of four VBL types | 5 units | Exhausted when the applicable mask blocks movement |
| Destination with `BLOCK` terrain | 5 units | Exhausted |
| Wall across a four-cell straight leg | 20 units | 30 units, with steps verified clear of the wall |
| Large token with the target one cell beyond its nearest occupied cell | 5 units from that cell | 10 units from the anchor |

The new and existing cases run in separate headless JVMs. Class-init traces
exclude the application, client, server, frame and renderer in both runs.
The original 64 detached cases passed again, with 46 routes and 18 expected
unavailable outcomes. The 16 adaptive versus broad-window comparisons and
the safety and reachability groups passed. These fixtures cover mixed MBL
and VBL with the policy off, on, then off, stacked terrain, coordinate
bounds, route continuity and unavailable results. The existing
[Drann Quays results](#connected-gm-desktop-validation) remain the connected
movement reference. This increment
reran the screenshot-derived synthetic cases and did not reopen the
campaign or replay the earlier numeric capture.

### Integration proposal at the investigation checkpoint

Use the PR's preparation boundary as a design reference and reuse the
generated pinned square walker for a separate unrestricted leg. Keep the
macro's native token resolution, per-cell minimum, pixel conversion and
output conversion. Feed only inputs required to reproduce the pinned
unrestricted search and bounds. Review bounded failures explicitly before
deciding how to map native zero-cost fallback versus Headless work limits.
Keep the restricted movement endpoint and its cache, footprint and history
contract intact. Leave hex and isometric console measurement guarded until
each has pinned desktop parity evidence. Before enabling square-grid
measurement, compare the full pinned and Headless macros on isolated maps,
including a distinct active-map scale, policy and explicit metric, same-cell,
negative and pixel destinations, rounding, overlays and bounded failures.

The current native `getDistance()` closed-form branch, `getTokens()` range
filtering and gridless or `NO_GRID` `getDistanceToXY()` remain independent of
this proposal. The existing movement preview, reachability, and bounded
single-leg `move_token` already benefit from the detached walker. Native
ruler or additional waypoint callers would require their own parity
qualification.

## Unrestricted coordinate measurement integration

The native MTScript function keeps its original argument parsing, source
token resolution and return formatting. The Headless branch resolves the
exact owning zone, expands the native occupied cells and converts pixel
destinations with that zone's grid. It passes the independent start cells
to `CoordinateMeasurement`, which reuses the pinned walker's
`setWaypoints` and `getDistance` per leg. The walker retains its default
footprint and unrestricted neighbor evaluation, and the measurement takes
the minimum of the converted leg costs.

Square and isometric maps use the generated pinned square walker.
Each hex orientation uses its corresponding pinned walker and neighbor
table, generated through the same provenance-checked build. The
installed MapTool JAR continues to supply the stock walkers. Square and
isometric maps use the explicit metric when supplied, local preferences
on a personal or detached map, and server policy in a connected session.
The pin ignores the metric argument for hex grids. Source map units and
rounding apply to each leg. Cell-unit output divides by the current
map's scale, even when an existing token context belongs to another map.

The measurement prepares the native wall, mask and terrain inputs for
the stock search envelope. MBL and policy-selected VBL participate in
that preparation. Movement restrictions are disabled on the leg, so
these inputs do not block moves or adjust step costs. Measurement uses
the stock search envelope directly. The adaptive restricted-preview
window is suited to a different query and could change tie-breaking on
hex legs. The shared budget limits an expression to 20,000 expansions,
five seconds of cooperative execution and 64 starting cells within
the existing inclusive ±2,048 cell limit. Native exhaustion retains
zero distance. Work limits, cancellation and timeout produce a parser
error, so a partially measured footprint does not yield a misleading
minimum. Native topology preparation can complete an individual
geometry call before the next cooperative check.

The isolated regression exercises the actual pinned neighbor costs
and the production Headless measurement on all four square metrics,
MBL and all VBL mask types, blocking terrain, a wall detour and a large
footprint. Additional cases verify isometric and both hex walkers,
rounding, coordinate bounds, cancellation and the exhausted-leg
fallback. The production console fixture exercises the same macro
through the owner and Java adapter. The different-scale expression
starts with native token context, selects another map and retrieves a
cell-unit result from the original token. This preserves the native
map-scoped explicit token lookup. Class initialization checks verify
that the frame and renderer are absent from both test paths. The console
returned 10, 15, 20 and 20 map units on the square fixture, 15 on
isometric and 5 on each hex orientation. The different-scale case
returned 1.5 using 15 source map units and 10 units per cell on the
current map. The Java child acknowledged shutdown and exited with code 0.
Local evidence is in
`artifacts/native-coordinate-measurement-662bd9372cb643eb93792fc0037ca520`
and `artifacts/isolated-pathfinding/52d4c308c16241f29ae4777cfa332d36`.

The original movement preview and movement history paths retain their
existing contracts. The 64 detached routes, 16 adaptive comparisons,
safety, reachability, preview IPC and token movement regressions remain
the coverage for those operations. Existing Drann Quays results remain
[historical movement evidence](#connected-gm-desktop-validation).
The original campaign was not reopened for this increment. A full
stock Desktop macro run and player-view fog-envelope parity remain
outside the observed comparison.

## Remaining limits

The restricted GM preview excludes fog. It requires native A* and a snapped,
exactly aligned token on a square grid. A route does not establish movement
legality or a player's view. Broader desktop agreement and route optimality
remain unverified.

Further grid types, player viewpoints, fog composition, waypoint handling,
and movement policies require independent parity cases. Cumulative native
cost and diagonal parity need preservation across any future waypoint legs.
The pinned native empty-fog behavior also needs independent characterization.
Future desktop comparisons require the same geometry, cells, scale, metric,
footprint, policy and waypoints on both sides.
Any geometry backport requires separate reproduction of the upstream defect
and validation against the pin.

The checked-in tests use synthetic data. The separate
[frozen offline replay](../CHANGELOG.md#historical-reference-index) (`CHANGELOG.md#native-topology-correction-and-adaptive-pathfinding--offline-checkpoint`)
used numeric geometry on a detached grid. Broader server authorization, movement execution,
callbacks, framework rules and inference of crossed cells remain separate
future work. Existing `Path` serialization omits search distance and
cancellation, so its endpoints alone cannot establish a successful calculation.

See the [protocol record](PROTOCOL.md#native-pathfinding-and-reachable-cells) (historical source: `docs/PROTOCOL.md#restricted-movement-path-preview-mvp-1d4`) and
[upstream provenance](../third_party/maptool/1.18.9/provenance.md).
