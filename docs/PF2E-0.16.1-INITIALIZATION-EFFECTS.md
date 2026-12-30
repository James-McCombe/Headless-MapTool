# PF2e 0.16.1 offline initialization effect inventory

Source review for the pending single bounded initialization of a fresh,
token-free Grasslands campaign. First and Later refer to the native
onFirstInit and onInit MTScript callbacks. The archive's root events.json
declares these two MTScript handlers and no JavaScript event handlers.
The native add-on lifecycle creates its own JavaScript context before these
handlers. The handlers explicitly load JavaScript into a second, named
context. The three legacy event declarations do not authorize dispatch.

| Identity | Verified value |
| --- | --- |
| Framework source | bb2cb62037d6d06507343e50d1787f8d744f0192 on development/test-infrastructure |
| Add-on | ca.pz2e 0.16.1 |
| Archive SHA-256 | F6D391CADA8DF0EAC9FD99DA907C8902089F5E60E958614DB0FE2AFC3C65BE86 |
| Archive native asset key | 5df93c52ce671e878631834e08521f2e |
| Campaign properties SHA-256 | 5257A7A96CF21C4F5CAB64D62BBDF9C0F4E21C97FC36290729603CBA04B51DD8 |
| Historical campaign SHA-256 | 774AF724E9CF875A5D8AD8BCAFE39A33A2D95AAD80331EA61767F5511D1EB219 |
| Registration-only resource | library/public/script/Helper/rest_call.js, 456 bytes, SHA-256 9EFC8798F280BC692922C26F77C6F57E2F562974586F35E2E2BCAE1BA530622B |

ALLOWED means the reviewed scenario covers the effect. REGISTRATION-ONLY
permits creating and replacing one native definition. INVOCATION-DENIED
marks a function that may exist but cannot execute. PROHIBITED marks an
effect outside this scenario. UNRESOLVED identifies evidence or enforcement
still required. An expected effect confers no authority.

Paths below are relative to the archive's library directory. The checked
source index at `artifacts/stage-5e7f15-3/archive-effect-source-index.json`
contains exact per-entry hashes and sizes, all registration names and
source locations, and parsed JavaScript bridge and native API call sites.
The parser inspected all 172 JavaScript files without evaluating them.
It found 134 literal top-level registration calls and no other top-level
calls. Function bodies and registered gameplay helpers remain distinct
from the traced initialization calls.

## Preparation, libraries and resources

| Source and phase | Native operation and expected state | Category | Prior evidence and required verification |
| --- | --- | --- | --- |
| Before First | Create a native campaign with the exact reviewed property and sight definitions, one empty Grasslands zone, empty macro tables and initiative, and no external add-on. Prepare the archive through the owned asset map. | ALLOWED | F7f.2 callback-free preparation. Capture fresh identities and the combined baseline. |
| Root events.json and native AddOnLibrary.initializeControlled, both | Insert the exact prepared add-on, inspect sheets, create the owned datastore and add-on context, run First, clear internal:needsInit, run Later, publish the native add-on event and dispose. The archive has no stat-sheet metadata to install. | ALLOWED | Guarded activation and teardown. Verify combined order and completion after Later and deferred work. The cleared flag alone is insufficient. |
| mtscript/public/onFirstInit.mts:5–29 and onInit.mts:4–28, both | Native library.getContents for ca.pz2e, js.createNS and digest-checked js.evalURI in the named ca.pz2e context. Later recreates that owned context. There are 172 JS resources totaling 680,985 bytes per phase. | ALLOWED | F13 linked resolver and F7f.8 replacement. Verify actual file enumeration, resource identities, bounds and context. |
| Same loops, both | Native defineFunction for the 57 public MTScript files under ca.pz2e, repeating the same targets in Later. The native registry retains same-target ownership. | ALLOWED | F7f.8 same-target redefinition. Verify the exact mappings and absence of collisions. |
| JSAPIMTScript.registerMacro through JSAPIRegisteredMacro and JSMacro, both | Insert and replace 133 js.ca.pz2e.* names from exact resource and context pairs. Dispose only the definitions still owned by the scenario. | ALLOWED | F7f.4 and F7f.8. Verify all indexed registrations, without invoking gameplay definitions. |
| public/script/Helper/rest_call.js:3–16, both | Register js.mt.rest_call in First and replace that owned native key in Later, with the exact source digest and approved named context. Lookup can observe the key. Native and guest invocation routes are fenced. | REGISTRATION-ONLY | F15.3 inert registration, replacement, lookup and cleanup. The real rule remains unconsumed. |
| Same source and RESTfulFunctions, any phase | Reject invocation of the registry entry or guest binding, including a nested bridge or later alias. Reject offline callback entry to native REST operations before request construction. | INVOCATION-DENIED | F15.3 inert direct, bridge, alias and native entry checks. The existing network guard remains independent. |
| onFirstInit.mts:33–53 and onInit.mts:32–40, both | Build image_dict from 83 bundled PNG paths without reading their image contents. UI code emits bundled lib:// references. First reads the 10-byte UTF-16 system.txt to derive gameSystem. | ALLOWED | F7f.2 bundled image, script and text resolution. Verify exact dictionary and system value. |
| Load_Addon_JSON.mts:1–14, both | Read 19 direct JSON files through data.getStaticData. Their aggregate size is 55,660,059 bytes per import. Verify each typed object or array at native readback. | ALLOWED | F15.1 typed JSON fidelity on inert assets. Actual JSON asset dereference and graph shapes remain to be observed. |
| Foundry/load_glossary.js:4–29, Helper/merge_dict.js, Display/setup_themes.js:4–16, both | Read four non-override public/lang_data and four public/themes JSON files. Merge glossary in native enumeration order and index themes by themeName. Skip the optional SF2e branch. | ALLOWED | Inert merge evidence. Verify actual resource order, bridge values and merged input digests. |

## Datastore and completion

Every authorized access uses the exact ca.pz2e add-on and its owned addon:
MemoryDataStore namespace. Approved totals are 55 static reads,
114,334,336 source bytes and 48 property writes. JavaScript source reads are
accounted for separately. The direct imports alone require 105,576,674
compact input bytes across both phases. The aggregate write ceiling is
120,000,000 bytes and must be tightened to the derived contract. The
largest direct compact value is 30,737,982 bytes. Do not raise the existing
per-value, heap, working-set, archive or deadline limits.

| Source and phase | Operation, values, and expected state | Category | Prior evidence and required verification |
| --- | --- | --- | --- |
| onFirstInit.mts:41–52, First | Create gameSystem STRING pf2e, selectedTheme STRING Argrinyxia, image_dict JSON_OBJECT, and customContent JSON_OBJECT with empty categories and the source array. | ALLOWED | F15.1 typed writes. Check exact input and direct readback. |
| onInit.mts:40–43, Later | Update image_dict, read saved pz2e_enabledSources, let the loader write the archive default, then restore the saved JSON_ARRAY through a distinct ordered write. | ALLOWED | F15.1 actual ordered inert overwrite and restoration. Verify saved array value. |
| Load_Addon_JSON.mts:3–10, both | Create then update pz2e_action, pz2e_ammo, pz2e_ancestry, pz2e_background, pz2e_class, pz2e_condition, pz2e_effect, pz2e_feat, pz2e_hazard, pz2e_heritage, pz2e_item, pz2e_kit, pz2e_npc, pz2e_source, pz2e_spell, pz2e_tagData and pz2e_vehicle as JSON_OBJECT. Use JSON_ARRAY for pz2e_enabledSources and pz2e_publications. | ALLOWED | Verify all 38 direct writes, array roots and nested native types. |
| load_glossary.js:6,29, setup_themes.js:16, Helper/addon_data.js:3–11, both | Read gameSystem and create then update pz2e_glossary and pz2e_themes as JSON_OBJECT through the resolver bridge and native setLibProperty. | ALLOWED | F13 and F15.1. Verify actual merged objects through native readback. |
| Helper/macro_panels.js:3–21,70–73, both, and Welcome.mts:1–6, First | Read gameSystem for condition selection. Welcome reads gameSystem, selectedTheme and pz2e_themes. | ALLOWED | Resolver, native macro table and frame evidence. Check exact property scope. |
| After Later | Require all expected effects, native callback success and completed deferred work. The archive writes no separate user completion property. | ALLOWED | F15.1 completion and partial failure. Revoke on failure and retain partial readback before disposal. |
| Any other datastore access or an extra, replayed or out-of-order write | Reject before mutation and keep the original scenario deadline. | PROHIBITED | F15.1 negative matrix. Bind the actual ordered plan before grant issuance. |

## Native model, deferred execution and presentation

| Source and phase | Operation and expected state | Category | Prior evidence and required verification |
| --- | --- | --- | --- |
| onFirstInit.mts:54–59, First | List owned maps and rename exact Grasslands GUID to Player Characters. Offline Zone.setName preserves the GUID and does not submit a server command or desktop refresh. | ALLOWED | F7f.6 and F14. Verify old/new lookup and unchanged properties, tokens and initiative. |
| Same conditional, First | Fallback createMap if Grasslands is missing. | PROHIBITED | The fresh baseline must resolve Grasslands. |
| onFirstInit.mts:62–64, onInit.mts:42–45, macro_panels.js:3–93, metaMacros.js:3–27, both | Query native Campaign and GM buttons by name, index and properties. Create one Campaign and 50 GM buttons, then update the owned definitions. The 50 comprise 16 explicit and 34 condition buttons. Preserve native UUIDs, indices and groups. Store button commands as data. | ALLOWED | F7f.7. Verify exact definitions, index matching, campaign ownership and no duplicate buttons, rendering or server acknowledgement. |
| onFirstInit.mts:65 and Welcome.mts:1–22, First | Invoke Welcome, capture inline frame5 named Welcome with width 1000, height 700, temporary=0, and a bundled theme stylesheet in HTML. | ALLOWED | F7f.9. Verify actual prepared HTML and native metadata. |
| onFirstInit.mts:66, onInit.mts:46 and updateUI.mts:1, both | Queue one deferred self-targeted execFunction for ca.pz2e.updateUI per phase. Generate the native link and dispatch execLink to loadOverlays with empty arguments and recipient all. Record remote delivery as unavailable after actual local execution. | ALLOWED | F7f.5, F7f.10 and F7f.11. Verify exact ordering, phase and inherited deadline. |
| loadOverlays.mts:1, Display/party_overlay.js:3–75 and PC/find_pc_libs.js:3–16, both | Invoke the exact overlay macro, read MapTool.tokens.getMapTokens for empty Player Characters and capture Party Characters with its bundled stylesheet. | ALLOWED | F13, F14 and F7f.11. Verify empty result, owned zone and original HTML/options. |
| party_overlay.js:8–66, both | Per-token HP, ownership, state and image helper paths require nonempty tokens. The approved scenario must never reach these branches. | PROHIBITED | Verify the native empty baseline and preserved token inventory. |
| onFirstInit.mts:68–90 and isLibraryLoaded.mts:1–9, First | Native registry metadata read to establish no DateTime library. Calls to js.datetime.saveTheme or setActiveTheme are outside the scenario. | ALLOWED for the absence check; PROHIBITED for DateTime effects | Verify the fresh registry and confine inquiry to the approved scope. |
| Legacy events, gameplay, connected delivery, presentation lifecycle and external I/O | No token or initiative callbacks, gameplay, frame close/update, browser JS, form dispatch, actual broadcast, server command, filesystem write beyond owned session storage, or network request. External links and bundled stylesheet references are data. | PROHIBITED | Verify scope guards and actual native state; future interaction scenarios have separate authority. |

The source index distinguishes registrations from calls. Foundry import
and source lookup, Pathbuilder retrieval, and particular action, condition,
compendium, NPC and token helpers reference the REST helper from their
function bodies. None belongs to the traced fresh initialization route.
The explicit REST registration-only rule covers one native key, with
invocation denial and the independent network guard in force.

## Reconciliation and unresolved requirements

- **UNRESOLVED — combined linked plan.** Explicit per-phase parser
  evaluation counts are implemented and passed focused inert validation.
  F15.4 traced 70 First and 121 Later bridge evaluations. Bind those
  counts to native resource order and downstream effects in the
  complete grant after the memory boundary is resolved.
- **UNRESOLVED — exact archive activation.** Preparation still does not
  admit the real archive to activation. The combined grant needs the
  exact owned campaign, zone and archive, a reviewed ordered input-digest
  plan derived in native traversal order, and native macro definitions
  and deferred presentation rules.
- **UNRESOLVED — actual bridge semantics and capacity.** Verify actual
  JSON resource dereference, merges, registry reading, enum/phase and
  resolver propagation, captured HTML and options, all memory/time limits,
  and native teardown. F15.4 stopped during callback-free preparation
  when Gson exhausted the approved 512 MiB heap parsing pz2e_npc.json.
  See the [F15.4 native preflight record](NATIVE-OFFLINE-LIBRARY-LIFECYCLE.md#stage-5e7f154-final-preflight-and-native-memory-boundary).

Pinned native source is MapTool 1.18.9 at
0016acbddd8958a588caa0c8faaee862420251e9. Registration uses
client/script/javascript/api/JSAPIRegisteredMacro.java and
client/script/javascript/JSMacro.java. The REST fence precedes the native
body in client/functions/RESTfulFunctions.java. Targeted upstream review
found bridge changes but no compatible registration-only mechanism.
[RPTools JavaScript registration](https://wiki.rptools.info/index.php/js%3AMTScript) ·
[MapTool releases](https://github.com/RPTools/maptool/releases)
