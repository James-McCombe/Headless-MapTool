# Native function index

The index supports discovery and evidence tracking for the native MTScript
console. It is development metadata and uses the existing native parser's
registrations. The inventory build reads them without executing a macro,
starting a campaign, or applying a Headless overlay.

## Pinned inventory

| Registration layer | Registered lookup names | Identifier names | Symbolic operators | Java classes |
| --- | ---: | ---: | ---: | ---: |
| MapTool native function registry | 583 | 583 | 0 | 80 |
| Dicelib | 41 | 41 | 0 | 24 |
| Parser defaults | 74 | 59 | 15 | 35 |
| Effective total | 698 | 683 | 15 | 139 |

The pinned production JAR is MapTool 1.18.9 with SHA-256
`23CAD5DC002750980ADB3398A77A5F3F71A4FEA4E6533E102D87C3A7CD1D12F9`.
Its corresponding source revision is
`0016acbddd8958a588caa0c8faaee862420251e9`.
The exporter read the public `MapToolExpressionParser.getMacroFunctions()`
list and compared the separately instantiated base parser, Dicelib and
full MapTool parser. It retained the exact alias arrays, checked the
effective implementation with `getFunction()`, and compared its
effective count with `getFunctions().size()`. The 583 MapTool alias and
Java class pairs match the existing Astra registry exactly.

The 683 identifier names are callable parser spellings. Some are
synonyms and some share a Java dispatcher while doing different work.
There are 139 native registration objects and 139 implementation classes
on this pin. The inventory leaves the semantic operation count unknown.
For example, the compiled `AbsoluteValue` implementation confirms
`abs` and `absolutevalue` as synonyms. `getTokens` has three argument
forms under one registered name. Its narrower per-name signatures are
separate from `FindTokenFunctions`' wider constructor arity. A JSON
`null` argument policy maximum with `unboundedMaximum: true` reflects the
compiled parser's `-1` sentinel.

Runtime-defined MTScript and JavaScript names, campaign macros, and
add-on library targets have separate source records with unknown
counts. Their contents depend on the runtime and campaign. This index
covers the built-in MTScript parser, including Dicelib and default
operators. JavaScript host APIs, chat command names, syntax variables,
and macro events are outside that registry boundary.

## Wiki capture and reconciliation

The 2026-12-31 MediaWiki capture checked all 698 names. It captured
669 name-to-revision matches across 606 distinct UTF-8 Wiki text
objects. Of the other names, 24 had missing pages, four could not be
retrieved, and the MediaWiki title-list separator `||` could not be
queried as a title in that batch API. Every name retains a generated
Wiki link. The MapTool-only registry has 575 captures and eight missing
pages.

The Macro Function category contained 761 page titles. After MediaWiki's
first-letter and underscore normalization, 667 matched a registry name,
94 were category-only by name, and 31 were registry-only by name.
Category-only examples include the special variable `bar.name` and
JavaScript APIs under `MapTool.tokens`. Registry-only examples include
symbolic operators. The canonical JSON retains the exact difference
lists and separate per-page redirect routes. These lists compare
titles and registry spellings. They leave semantic equivalence open.
[RPTools Wiki Macro Function category](https://wiki.rptools.info/index.php/Category:Macro_Function)

The capture stores each original revision as a content-addressed
`wiki-snapshots/<sha256>.txt` file in the local artifact package, separate
from the extracted fields in JSON. Each record carries the generated URL,
resolved title, revision URL and timestamp, capture time, parsing status,
and snapshot hash. The extracted fields preserve 201 version-change
sections and 545 explicit Wiki version claims. They also include syntax,
parameters, examples, notes, and identifiable return descriptions.
The extractor handles the common MacroFunction template and named
sections. Narrative that it cannot confidently classify remains in the
original snapshot. A Wiki introduction claim carries its source and
does not determine a test's first validated version.
[Example Wiki version history](https://wiki.rptools.info/index.php/setPropertyType)

## Schema and evidence

The [JSON schema](schema.json) separates the release pin, registration
objects, function records, Wiki snapshots, and versioned test references.
A function record carries one exact name, links to every declaration and
the effective implementation, a canonical name for any verified
synonym, native signatures where known, and an alphabetical batch.
Symbolic operators use the `#` batch. A shared Java dispatcher or a Wiki
redirect alone is insufficient evidence of synonymy.

The [1.18.9 evidence seed](evidence-1.18.9.json) imports the existing
native console, token update, drawing, map metadata, zone registration,
movement history, shape publication, label state, token lifecycle, and
application readback and fog exposure results. It links 104 names to successful operation
evidence, including 57 enabled by shared changes and four with partial
coverage. Ten records identify desktop presentation requirements. The `moveToken` record retains the previous
renderer failures as historical evidence. The other 584 names remain
unverified in this seed.
`setState` has two tested forms in one name record. Validation applies to the test cases linked
from each result. Earlier fixture digests are unknown where the
historical records lack them. Existing evidence outside the seed
remains in the development records. The [map metadata batch](../STARTUP-RECONCILIATION.md#shared-native-map-metadata)
adds shared dependency references and current production console and
offline rename results without replacing the earlier evidence.

Future help can project names, verified signatures, Wiki descriptions,
arguments, return descriptions, and examples from the local data. It
can leave source references, artifact identities, test history, and
limitations to development views. Future versions can keep a separate
package per pin and compare names, registration IDs, argument policies,
and signatures. Each test reference retains that release's source
revision and JAR identity, along with fixture identity where known.
The index carries context and side-effect fields for safe batch planning.
Unknown fields require review before a future batch executes a function.

[HM-03](../HM-03.md) adds source-only dependency and signature review
for 111 names, including model inputs and movement-only controls. Search
`headless.reason` for `HM-03 source review`. Related JUnit references
describe scenario reuse. HM-03.1 adds packaged-runtime evidence for two exposure aliases and
`selectTokens`. HM-03.2 adds packaged-runtime and RuntimeOwner evidence for the three native calculated reads. HM-03.3 adds mutation and fresh-read evidence. HM-03.4 adds native impersonation and viewport boundary evidence. HM-03.5 adds explicit native fog writes and personal-server history evidence. HM-03.5A adds the focused native server-policy fixture and source boundaries for movement and exposure. HM-03.5B adds personal-session policy update and fog regression evidence and records the retained route gate. HM-03.6 records all 15 getTokens conditions, verified defaults and compatibility findings for both aliases. See the [parameter matrix](../HM-03.md#updated-full-condition-acceptance-matrix). Earlier validation history remains intact. To reproduce the historical alias comparison, pass
`--historical-csv` with the original Astra Registry.csv to the build.

## HM-03 checkpoint

The owner accepted the demonstrated non-viewport scope. Both `getTokens` and `getTokenNames` remain partial because a nonempty `visible` filter requires a real viewport. The checkpoint audit verified the schema, exact registry, all 606 archived Wiki text objects and six byte-for-byte generated views. No classifications or validation histories changed during closure.

| Existing compatibility class | Registered lookup names |
| --- | ---: |
| `qualified_headless` | 43 |
| `enabled_by_shared_fix` | 57 |
| `partial` | 4 |
| `requires_graphical_presentation` | 10 |
| `unverified` | 584 |

Qualification applies to the forms recorded in each entry. The 698 effective lookup names include 683 identifiers and 15 operators. The registry has 139 implementation classes and 139 registration objects. These counts do not establish the number of semantically distinct operations.

The verified local canonical JSON SHA-256 is `776ACCBE0690A94D8246EB1AB418D63087853B3FA43DBD86A1841475A012D10F`. Retain that package, its raw Wiki snapshots and extraction inputs in the existing local evidence area. The source checkpoint carries the evidence seed, schema, generators and validator. The generated package and views remain reproducible outputs under `artifacts/native-function-index`.

## Reproduce the package

Use Java 21 and Python 3.10 or newer. Run these commands from the
Headless MapTool repository. Generated data and original Wiki captures
live under the ignored local `artifacts/` directory.

```powershell
$indexOutput = 'artifacts/native-function-index'
New-Item -ItemType Directory -Force $indexOutput | Out-Null
java -Djava.awt.headless=true -cp MapTool-1.18.9.jar docs/native-function-index/ExportNativeRegistry.java |
    Set-Content -Encoding utf8 "$indexOutput/jar-registry.json"

# Run this once to build the Wiki cache. --refresh explicitly fetches it again.
python -B docs/native-function-index/capture_wiki.py "$indexOutput/jar-registry.json" $indexOutput

python -B docs/native-function-index/native_index.py build "$indexOutput/jar-registry.json" MapTool-1.18.9.jar $indexOutput `
    --wiki "$indexOutput/wiki-capture.json"

# jsonschema is required by the validator only.
python -B docs/native-function-index/validate_index.py $indexOutput
```

Pass `--historical-csv <Astra Registry.csv>` to compare the 583 MapTool
alias/class pairs to the prior assessment. Omit `--wiki` for a fully
offline build with generated links and explicit uncaptured status.
Given a canonical index, `native_index.py render <native-functions.json>`
regenerates the views without Java, Wiki, or seed inputs.

| Output | Contents |
| --- | --- |
| `native-functions.json` | Canonical release, registry, documentation, and compatibility data |
| `INVENTORY.md` | Alphabetical human-readable inventory |
| `registry.csv` | One row per native name |
| `function-to-java.json` | Native name to effective Java implementation |
| `wiki-status.csv` | Documentation coverage, source revisions, and hashes |
| `validation.csv` | Versioned test results and fixture evidence |
| `alphabetical-batches.json` | Future batch membership |
| `jar-registry.json` and `wiki-capture.json` | Extraction inputs and independent evidence |
