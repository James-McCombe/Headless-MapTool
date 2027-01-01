# Headless development guide

[AGENTS.md](../AGENTS.md) governs each session. The
[development direction](DEVELOPMENT-DIRECTION-2026-12.md) defines the product
and component responsibilities. The [testing guide](TESTING.md) governs
validation and safeguards.

Ordinary authorized application file operations follow native Desktop MapTool
validation, permissions, confirmations and failure behavior. Do not require
Headless-specific archive hashes, fixture registration or allowlists for
campaign opening, library and asset imports, saving or exporting. Keep bounded
fixture restrictions in test infrastructure; resolve demonstrated native
dependencies in the milestone for each operation.

Ordinary interactive sessions use native MapTool networking with independent
session storage and filesystem protections. Use `--offline` for launcher
fixtures that must remain offline. Dedicated host and client fixtures retain
their own loopback and connection grants. An authenticated application command
must never depend on a fixture endpoint or grant. Review the
[pre-dev.5 restriction audit](PRE-DEV5-RESTRICTION-AUDIT.md) when changing these
boundaries.

## Native Parity and Temporary Scaffolding Review

Trace the ordinary application entry point to the pinned Desktop MapTool
operation. Check native state, callback and failure ordering, and permission
ownership. Identify restrictions introduced for qualification and verify
whether an ordinary caller can reach them. Lack of test coverage alone does
not justify blocking a native function. An independent replacement for
available native functionality requires a documented justification and owner
approval.

Record the purpose, reachable scope and removal or retirement condition for
temporary scaffolding when introducing it. Keep fixture identities, endpoint
grants and experimental effect guards in their explicit fixtures. Review
remaining scaffolding against those conditions before promoting a runtime.

Perform a focused self-review each increment, an architectural review at
major milestones, and a targeted restriction review before runtime publication.
Use an independent Astra review at major architectural transitions or when
repeated compatibility problems justify one. Record which findings affect
release scope, which describe real missing native dependencies, and which
protect the application or its test fixtures.

## Mandatory MVP alignment and constructive pushback

Before proposing or implementing an increment, answer these questions
against the [authoritative MVP](DEVELOPMENT-DIRECTION-2026-12.md#authoritative-startup-objective-and-mvp).

1. What native state does the MVP require?
2. What does desktop MapTool do?
3. What does Headless currently do?
4. Which specific state difference remains?
5. How does it limit the MVP?
6. What implementation or artifact can we reuse?
7. What is the smallest coherent change that closes the difference?
8. How will we verify equivalent native state?

Classify the increment as directly advancing the MVP, enabling a necessary
MVP milestone, supporting infrastructure, or deferred work. Supporting
infrastructure earns its own classification. Each increment names its
parent, unresolved difference, bounded scope, focused validation and
completion criteria. Record unrelated discoveries as deferred.

Challenge proposals that do not materially advance or enable the MVP,
including owner proposals. Explain the disconnect, name the outstanding
requirement, check whether existing work already covers it, and recommend
the smallest relevant alternative and what to defer. Examples include
duplicating native events or the campaign factory, replacing the qualified
personal-session probe, restarting settled investigations, or expanding
controller monitoring without a startup dependency. The owner can approve
a deliberate scope change. Explain the trade-off and record that decision.

Inspect relevant evidence in both repositories. In Headless, check
production Java, overlays, bootstrap, lifecycle code, experimental probes,
fixtures, suites, reports and build/acceptance artifacts. In MCP, check
RuntimeOwner, controller and protocol/event infrastructure, Java
integration, lifecycle/authorization and integration evidence. Label
production, experimental and test-only paths separately. Extend the
[cumulative startup map](STARTUP-RECONCILIATION.md). Reopen settled questions
only for changed code or upstream behavior, conflicting evidence or an
observed defect.

## Native-first, adapt only when necessary

The Desktop-First Investigation Gate applies to each required native
operation. Trace its desktop invocation, prerequisites, inputs, outputs,
resulting state and downstream consumers. Separate presentation from
native responsibilities before extracting a UI-independent seam.

Prefer verified native capability and detect it by behavior or available
interfaces where practical. Use the smallest fallback where native support
is absent. Establish what happened before recovering from partial effects.
Preserve lazy initialization, test native and fallback paths where both
apply, and prefer upstream improvements that remove custom adaptations.

Before writing code, ask:

1. Does MapTool already provide this operation?
2. Does the authenticated connection already provide the required trust?
3. Does the server already process and broadcast the result?
4. Can Headless simply observe and verify the resulting native state?

Use the MapTool JAR and native execution paths for authentication, roles,
User Access Level, command permissions, message routing, campaign
synchronization, datastore and library management, macros, JavaScript,
tokens, and maps. The server stays authoritative for connected state.
Preserve the native model and existing desktop semantics. Remove the
smallest demonstrated graphical dependency. Keep framework-specific
behavior with the framework or its consumer.

MapTool identity, permissions and source attribution retain their native
meaning. A relayed payload name alone does not authenticate a peer.
Add a Headless-specific restriction only for a demonstrated path that
bypasses a native protection. Use existing owner authorization and Codex
permissions for development, and preserve the enforcement of the runtime
path under test. Keep tool execution permission distinct from authority
to change a live campaign. Report a demonstrated trust gap before changing
that boundary.

MapTool 1.18.9 remains the supported baseline. Check relevant pinned
source, schemas and JAR behavior when they bear on the change. Preserve
overlay provenance and attribution. Use the [reuse assessment](REUSE-ASSESSMENT.md)
and [upstream review](REUSE-UPSTREAM.md) for decisions about larger overlays,
backports or upgrades. Evaluate upgrades and broad compatibility changes
in isolation and take an owner decision before adopting them. Routine
compatibility fixes on the pin can proceed within the assigned scope.
Record generally useful upstream contribution opportunities.

## Execution-first increments

1. Check the working tree and agree on a bounded outcome. Identify the
   native entry point, environment, and permitted effects. Use a fresh
   disposable fixture for unfamiliar execution paths.
2. Attempt the actual native operation early. Record the first observed
   failure, original exception and execution context. Distinguish a missing
   Headless capability from a native, fixture or environment failure.
3. Fix the smallest demonstrated dependency. Retry within the permitted
   scope after establishing the prior outcome. Continue through successive
   dependencies while they fit the increment and its acceptance criteria.
4. Turn meaningful defects into focused regressions, validate the real path
   at the appropriate confidence level, and record the accepted evidence.

Use a single primary agent by default. Delegate bounded work only where
it adds material value, with one writer per file and one operator per
shared build or authorized live environment. Verify delegated findings
against primary evidence. Use the least expensive suitable Codex model
and reasoning level available.

| Model | Default use |
| --- | --- |
| Sol Light | Routine implementation, compilation, and focused validation. |
| Sol Medium | Substantive investigation, uncertain implementation, or cross-component debugging. |
| Astra | Exceptional complexity or independent high-risk review. |

Proceed through routine implementation and tests under the existing
authorization. Bring significant architecture or scope decisions,
unexpected mutations, security issues, and material data-integrity risks
to the owner. At handoff, report the observed outcome, evidence, remaining
uncertainty and next increment. The owner decides milestone acceptance.

## Progress and prompts

Record increment numbers and observed scope. Use **Completed** for work
with finished implementation or investigation, **Accepted** for an
established acceptance result, **Testing** for ongoing verification,
**Next** for the proposed immediate follow-up, **Pending** for open work,
and **Deferred** for work deliberately moved later. Link to the existing
evidence once and identify reused validation so it is counted once. Keep
implementation, test results and plans distinct. The
[increment index](DEVELOPMENT-DIRECTION-2026-12.md#increment-status)
points to durable records without replacing them.

For each increment, report the prior outcome and accepted evidence,
current MVP target, remaining desktop/Headless difference, proposed work
and rationale, reuse, design decisions, risks or scope expansion, and
verification. Include the recommended Codex model and effort, a focused
copyable prompt and the updated milestone tracker. Explain unfamiliar
Java concepts with VB.NET comparisons where they clarify the architecture.

Separate automated results, manual acceptance and reused evidence. Avoid
double-counting overlapping evidence. Revalidate only affected behavior
and turn observed defects into faithful regressions. Final MVP acceptance
compares actual native state on desktop and Headless.

Keep new prompts short. Reference the repository governance and state:

- The previous outcome and accepted evidence.
- The specific objective, native capability to reuse, and observed gap.
- Expected behavior, acceptance criteria, and relevant safeguards.
- Repository state and preservation requirements.

Recommend the least expensive suitable model and reasoning level for the
work. Record scoped technical findings with the implementation or evidence
they describe.
