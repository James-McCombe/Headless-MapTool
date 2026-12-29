# Headless milestones and provenance

This is a curated native history. The [production validation record](docs/PRODUCTION-VALIDATION.md) owns detailed accepted production observations. Consumer release history remains with MapTool MCP.

## Extraction and independent validation

| Checkpoint | Accepted scope and evidence |
|---|---|
| Frozen integration | The original repository is [MapTool MCP](https://github.com/James-McCombe/Maptool-MCP). Local integration source was frozen at `e37818c2f484721c0bba508540fe6e0de890ad0b`, tree `baa3042a3f818966e68b3e21aae2916af501ac9b`. The cross-project code and historical evidence remain in the original workspace. |
| Stage 4B | History-preserving extraction accepted with explicit conditions. Headless tip `8ba109ad099dc515fd68a1d29ed2ab94bc5de138`, tree `510dea4daa310568a942cb4b3b679de613da217a`, and 238 tracked paths. The extraction map connects the frozen tip to the filtered Headless tip. |
| Stage 5A | Clean independent production build from the filtered tip. All 259 class paths and hashes, 81 compilation source files and 297 ordered companions matched the accepted baseline. See [artifact identity](docs/PRODUCTION-VALIDATION.md#selected-artifact) and local `artifacts/stage-5a/comparison.json`. |
| Stages 5B.1–5B.2 | Disconnected configuration rejection and actual socket-free JSON-lines validation. Repeatable smoke test committed at `2b70637ff850b7bf66c67a7114fafc0d5a5a476b`. [Accepted observations](docs/PRODUCTION-VALIDATION.md#socket-free-production-regression). |
| Stage 5B.3 | The extracted checkout passed both focused initiative cases and consumed the shared parity vectors. The two earlier attempts stopped before assertions because of a JVM diagnostic option and PowerShell module resolution. Retained logs are under `artifacts/stage-5b3`, including `initiative-after-preflight.log`. |
| Stage 5B.4 | Independent restricted build and reviewed offline PF2e initialization and Use Action matched Stage 2D's structured report. Source and production identities were preserved. Retained local log `artifacts/stage-5b4/restricted-reviewed.log`. |
| Stages 5B.5–5B.5d | Synthetic connected production smoke and separate owner-observed desktop UAT accepted. The desktop checklist passed 8 of 8. Local implementation checkpoint `22b4cc3bbcb61776499744729b291513e1060aba`. [Connected and desktop records](docs/PRODUCTION-VALIDATION.md#automated-synthetic-connected-regression). |

## Astra findings and remaining boundaries

The independent extraction audit verdict was **READY WITH EXPLICIT CONDITIONS**. Stage 4B satisfied physical extraction and source/history verification for B1. Stage 5A and the accepted Stage 5B runs satisfy B4 clean compilation and the tested standalone runtime and connected lifecycle requirements. They do not establish full release qualification.

- **B2 remains open.** Independent MCP acceptance, explicit verified artifact selection, human approval and credential ownership, cancellation and lifecycle integration, and separate legacy validation.
- **B3 remains open.** Complete independent test operation, continued shared fixture parity, transfer of optional MCP/.NET orchestration and later PF2e scenario ownership.
- **B5 remains open.** Publication readiness, applicable dependency and component licensing, redistribution, Corresponding Source, asset rights and sensitive-content review.

Open engineering work and known coverage gaps are tracked in the [Headless backlog](BACKLOG.md).

The original checkout and artifacts remain an archive and recovery reference
during migration. See [deferred Stage 11](BACKLOG.md#deferred-stage-11-historical-artifact-inventory-and-cleanup)
for retention and cleanup gates. [Proposed Stage 5D](BACKLOG.md#proposed-stage-5d-packaging)
follows the independent Stage 5C audit and precedes consumer migration.

## Historical reference index

The frozen integration worktree is retained in the original MCP workspace under `artifacts/stage-1a-integration`. The following paths are relative to that worktree unless noted. Recover frozen source documents with `git show e37818c2f484721c0bba508540fe6e0de890ad0b:<path>` in that worktree. The local evidence directories may be absent in a new checkout. They are not required for Headless governance, builds or runtime.

| Path in the frozen reference | Retained material |
|---|---|
| `AGENTS.md`, `docs/DEVELOPMENT.md`, `docs/TESTING.md` | Source of the adapted Headless governance and confidence-based validation. Use the current Headless versions for new work. |
| `README.md`, `BACKLOG.md`, `CHANGELOG.md`, `docs/ARCHITECTURE.md`, `docs/PROTOCOL.md`, `docs/ROADMAP.md`, `docs/CONSUMER-EXPERIMENTS.md` | Mixed historical decisions and milestone anchors, including earlier read-only observer, spatial/pathfinding, passive game-data, vanilla GM mutation, callback and controlled-execution evidence. Native decisions are summarized locally. MCP projection, deployment and consumer work remain cross-project. |
| `src/MapTool.Console`, `tests/MapTool.IsolatedEncounter`, `tests/MapTool.Protocol.Tests`, `third_party/maptool/1.18.9/proto` | Retained historical MCP source, synthetic consumer cases and legacy schema snapshots. Inspect these for archival evidence rather than assuming they are available from a Headless checkout. |
| `artifacts/stage-2e-extraction-plan/` | `documentation-partition.md`, `component-matrix.csv`, `historical-evidence.md`, `astra-audit.md`, `audit-findings.md`, `manifest.json`, `headless-paths.txt`, `verification.json`, attribution and selection records. |
| `artifacts/stage-2e-extraction-plan/stage-4a-resumed/commit-map` | Original to filtered revision mapping. The audit and extraction inventories remain with the original evidence. |
| `artifacts/stage-1b/`, `artifacts/stage-2a/` through `artifacts/stage-2d/` | Accepted historical build, IPC and reviewed limited PF2e evidence, including failed attempts retained separately from passing scoped validation. |

Earlier Stage 0 and Stage 1A decisions are indexed in `historical-evidence.md` as conversation records. They are not standalone reports in this checkout. The Astra audit identified that gap. Current source and accepted milestone evidence anchor this partition without reconstructing missing reports.
