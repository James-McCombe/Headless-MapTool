# Owner-directed Headless development

The owner assigns one bounded increment to a primary agent and accepts or redirects the result. Check the working tree, relevant backlog item and affected boundaries first. Separate investigation from implementation when the cause is uncertain. Continue routine decisions within approved scope and raise material changes for review.

## Scenario review

Obtain owner approval for the complete bounded test scenario before running it.
Record its scope, expected effects, limits and cleanup under
[Scenario-Level Authorization](ARCHITECTURE.md#scenario-level-authorization).
Apply operation-level checks throughout execution. Return to the owner
for a scope change or milestone acceptance.

## Reuse and selective context

Start with the [reuse assessment](REUSE-ASSESSMENT.md), pinned upstream source and relevant implementation. Compare an existing native capability, adaptation, narrow backport, upgrade and independent implementation where applicable. Consider licensing, compatibility, effort, future maintenance and validation. Record the evidence that decides the approach. Further substantial native or overlay development requires the isolated upstream compatibility assessment specified in [governance](../AGENTS.md). Research grants no upgrade authority.

Load applicable sections of local governance and technical records. Consult historical or cross-project documents when a decision needs their evidence. Update the local authoritative document when the change alters behavior. Avoid duplicating detailed results or reporting proposed work as implemented.

## Model selection and delegation

| Model | Intended work |
|---|---|
| GPT-6.2 Sol Light | Routine focused work, compilation and targeted validation |
| GPT-6.2 Sol Medium | Default for substantive implementation, investigation and cross-component debugging |
| GPT-6 Luna Light | Narrowly scoped mechanical work with explicit expected output |
| GPT-6 Astra Medium | Exceptional complexity and independent architectural review |

Prefer Sol when it reduces total cost. Account for retries, context, supervision, and owner time. Split large increments before escalating model capability. Model choice grants no authority.

Use a single primary agent by default. Delegate only when a bounded contribution or independent review is worth the coordination cost. The ceiling is four agents including the primary. Give delegates explicit evidence, scope and stopping conditions. Verify delegated findings against primary sources. Assign one writer per file and one owner of each shared build or approved live environment.

## Review and handoff

Use the [testing guide](TESTING.md) to choose proportionate validation and reuse accepted evidence. Identify defects, environment failures, timeouts and uncertainty from observed results. Avoid automatic retries. Review the intended diff and document affected source, artifact or runtime identity. Report any open risk or owner decision, then stop at the checkpoint.

This guide adapts the frozen MCP development policy listed in the [provenance index](../CHANGELOG.md#historical-reference-index).
