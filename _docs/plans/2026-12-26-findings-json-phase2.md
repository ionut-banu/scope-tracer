# Findings in the JSON (phase 2) Implementation Plan

**Goal:** The analyzer's JSON says which kinds of run a recording
holds, the shape each kind shares and what went differently, and the
plugin's `:model` parses it. Nothing the user sees changes: the
plugin shows it in phase 5.

**Architecture:** `TraceModelJson` writes `RecordingSummary` (phase 1,
task 8) under a new top-level key `kinds`. The plugin reads it into
records of its own. JSON stays the only coupling.

**Tech Stack:** Java 27 with `--enable-preview`, JUnit 5, AssertJ in
the analyzer; Java 25, Gson and Gradle in `scope-tracer-plugin/`.

**Spec:** `_docs/designs/2026-12-21-readable-reports-design.md`,
"JSON" and "Constraints", read with `_docs/spec.md` §3 "Analyzer"
(the `TraceModelJson.toJson` paragraph) and §3 "Plugin".

## Depends on phase 1

Written while tasks 6 to 8 of
`_docs/plans/2026-12-21-findings-model-phase1.md` were not merged.
The task below cannot start before all three are. Before grooming it,
compare the names here with the merged code; **the merged code wins**.

| This plan uses | From |
| --- | --- |
| `contract/v0.8.0-findings.json`, 95 runs | task 6 (#381) |
| `KindSummary`, `Share`, `ShapeScope`, `ShapeTask` | task 7 |
| `Finding` and its seven records, `RecordingSummary.of` | task 8 |
| `RunVerdict`, `RunFacts.EndedBy`, `SlowCancel` | merged |

### What tasks 7 and 8 should add first

Reading the phase 1 plan against the code merged since, five things
are missing for the JSON to be right. They are cheaper to add while
those tasks are built than here:

1. **A call site on `Share`, `HitDeadline` and `Slowest`.** The
   plugin's list jumps to the fork point's source (design, "The
   plugin"), and these three name a fork point by label only.
2. **"At least" on `IgnoredCancel.after`.** `RunFacts.Stuck` now has
   `stillRunning`, because the time of a task with no completion is a
   lower bound and is never written as exact (#374). A bare
   `List<Duration>` loses that.
3. **A failed run with no root cause.** `RunFacts.rootCause` is now
   empty where the recording cannot name the failure, or where a
   nested deadline caused it (#374). Such a run must still be in a
   finding: `FailedSameWay` with null `taskKey`, `label`, `callSite`,
   `exceptionType` and `message`.
4. **Which scopes `HitDeadline` looks at.** The run's root or any
   nested scope with the verdict `TIMED_OUT`. The phase 1 text does
   not say.
5. **No recursion over the shape.** `Run` and `RunStory` are tested on
   10,000 nested scopes. `KindSummary` should be too.

## Global Constraints

- Everything under "Global Constraints" in the phase 1 plan.
- One issue, one pull request: the design requires the JSON, the
  parser, the goldens and both contract tests to change together.
  Milestone M6, `kind: feature`, `area: analyzer`.
- Keys are added, never renamed or removed. Every key is always
  written, `null` where there is no value.
- Values only: ids, counts, nanoseconds, labels, call sites. No
  sentences, and not the internal `taskKey` (as `repeatedScopes`
  leaves it out).
- Changes in the plugin are checked with
  `cd scope-tracer-plugin && ./gradlew build`, which includes
  `spotlessCheck`. It needs the analyzer's `-executable` jar first
  (`mvn -q -DskipTests package`).

## Review Focus

Inputs that would most likely bite, each with a named test:

1. `--slow-cancel=1s --format=json`: the findings follow the option,
   not the default. `kindsUseTheGivenThreshold`,
   `slowCancelOptionReachesTheJson`.
2. A JSON from an analyzer without the key: `kinds` is `null`, not
   empty. `jsonWithoutKindsParsesToNull`.
3. A JSON that the parser rebuilds because it has a `cancelTime` and
   no `cancelCause`: `kinds` survives the rebuild.
   `kindsSurviveTheJoinerCauseRebuild`.
4. A scope name or an exception message with quotes, `</script>` or a
   newline. `kindStringsAreEscaped`.
5. 10,000 nested scopes: no stack overflow in the writer or in Gson.
   `deepShapeIsWrittenFlat`.

## The layout

After `recordingEnd`, which until now was last:

```json
"kinds": [
  {
    "key": "order",
    "runs": 30,
    "verdicts": {
      "succeeded": 24, "failed": 6, "failedWithoutThrowing": 0,
      "failedThrowUnknown": 0, "timedOut": 0, "cancelled": 0,
      "cancelledCauseUnknown": 0, "unfinished": 0
    },
    "durationNanos": { "n": 30, "p50": 1, "p95": 2, "p99": null, "max": 3 },
    "endedBy": {
      "setter": 24, "deadline": 0, "failure": 6,
      "owner": 0, "unattributed": 0, "unfinished": 0
    },
    "setters": [
      { "label": "...", "callSite": {}, "count": 20, "of": 24 }
    ],
    "deepestSetters": [],
    "shape": [
      {
        "parentScope": null, "parentTask": null,
        "key": "order", "joiner": "Joiner.awaitAllSuccessfulOrThrow",
        "instances": 30, "p50Nanos": 1, "threw": 6, "ownerCancelled": 0,
        "tasks": [
          {
            "label": "...", "callSite": {}, "runs": 30, "p50Nanos": 1,
            "rootCauses": 0, "cancelled": 0, "setter": 4,
            "setterEligible": 24, "stuck": 0
          }
        ]
      }
    ],
    "findings": []
  }
],
"slowCancelNanos": 100000000
```

Decisions in it:

- **`shape` is a flat list, not a tree.** Scopes are in depth-first
  order, the root first. `parentScope` is an index into `shape` and
  `parentTask` an index into that scope's `tasks`; both are `null` for
  the root. A tree would recurse as deep as the scopes nest, in the
  writer and in Gson, and would give the plugin's contract test an
  endless set of key paths.
- **`slowCancelNanos` is new and not in the design.** The spec says no
  slow flag is written because the threshold is the reader's. Findings
  do depend on a threshold, so the JSON has to say which one.
- **All verdicts and all `endedBy` values are written**, zeros
  included, in the order the enums declare them.
- `runs` on a kind is the count. The ids are only in the findings.

Each finding has `type`, `runs` (root scope ids, in the model's order,
and slowest first for `slowest`) and its own keys:

| `type` | Other keys |
| --- | --- |
| `failedSameWay` | `label`, `callSite`, `exceptionType`, `message` |
| `ignoredCancel` | `label`, `callSite`, `after`: `[{ "nanos", "stillRunning" }]` |
| `hitDeadline` | `timeoutNanos`, `label`, `callSite`, `count` |
| `hiddenFailure` | `label`, `callSite` |
| `unfinished` | none |
| `slowest` | `overNanos`, `label`, `callSite`, `count` |
| `failedButAnswered` | none |

`after` has one entry per occurrence, not per run. `label` and
`callSite` in `hitDeadline` name the task most often still running at
the deadline, and in `slowest` the most common deepest setter; `count`
says how often. `callSite` has the shape of a task's.

---

### Task 1: `kinds` in the JSON and in the plugin's parser

**Files (analyzer):**
- Modify: `scope-tracer-analyzer/src/main/java/com/ionutbanu/scopetracer/analyzer/TraceModelJson.java`
- Modify: `AnalyzerMain.java:216`, `HtmlRenderer.java` (`embeddedJson`
  and its caller), same package
- Test: `TraceModelJsonKindsTest` (new), `TraceModelJsonTest`,
  `AnalyzerMainSlowCancelTest`
- Regenerate: every file in
  `scope-tracer-analyzer/src/test/resources/contract/`

**Files (plugin, under `scope-tracer-plugin/model/`):**
- Create: `PluginKind.java`, `PluginShare.java`,
  `PluginShapeScope.java`, `PluginShapeTask.java`,
  `PluginFinding.java`
- Modify: `PluginTraceModel.java`, `TraceModelJsonParser.java`
- Test: `TraceModelJsonParserTest`, `AnalyzerJsonContractTest`

**Files (docs):** `_docs/spec.md`, `_docs/decisions.md`,
`CHANGELOG.md`

**Interfaces:**
- Produces, analyzer:
  - `public static String toJson(TraceModel model, Duration slowCancel)`.
    `toJson(model)` stays and uses `SlowCancel.DEFAULT_THRESHOLD`.
  - `HtmlRenderer.embeddedJson(TraceModel, Duration)`, so the exported
    JSON agrees with the page around it.
- Produces, plugin:
  - `record PluginKind(String key, int runs, Map<String, Integer>
    verdicts, PluginPercentiles durationNanos, Map<String, Integer>
    endedBy, List<PluginShare> setters, List<PluginShare>
    deepestSetters, List<PluginShapeScope> shape, List<PluginFinding>
    findings)`
  - `record PluginShare(String label, CallSite callSite, int count,
    int of)`
  - `record PluginShapeScope(Integer parentScope, Integer parentTask,
    String key, String joiner, int instances, Long p50Nanos, int
    threw, int ownerCancelled, List<PluginShapeTask> tasks)`
  - `record PluginShapeTask(String label, CallSite callSite, int runs,
    Long p50Nanos, int rootCauses, int cancelled, int setter, int
    setterEligible, int stuck)`
  - `sealed interface PluginFinding` with `List<Long> runs()` and one
    record per row of the table above, named after its `type`
  - `PluginTraceModel` gains `List<PluginKind> kinds` and `Long
    slowCancelNanos`, last. The present four-argument constructor
    stays as an extra one, giving `null` for both.

- [ ] **Step 1: Write the failing analyzer tests**

`TraceModelJsonKindsTest`, reading the JSON back with `TestJson`:
- `kindsFollowRecordingEndAndSlowCancelIsLast`
- `emptyModelHasNoKinds`: `"kinds":[]`
- `fixtureKindsAreInSummaryOrder`: on `v0.8.0-findings`, the keys are
  `order`, `audit`, `ship`, `quote`
- `everyKindEqualsItsSummary`: each value on the fixture equals the
  `KindSummary` it came from, field by field, as
  `everyGroupAndRowEqualsRepeatedScopeStatsFieldByField` does for
  `repeatedScopes`
- `everyVerdictAndEndedByIsWrittenWithZeros`
- `shapeIsFlatAndPointsToItsParents`: on `order`, three scopes;
  `payment` and `inventory` have `parentScope` 0 and different
  `parentTask`s
- `eachFindingTypeHasItsKeysInOrder`: one hand-built finding of each
  type
- `failedRunWithNoRootCauseHasNullFacts`
- `kindsUseTheGivenThreshold`: on the fixture, `toJson(model,
  Duration.ofSeconds(1))` has no `ignoredCancel` and
  `slowCancelNanos` is 1,000,000,000; `toJson(model)` has one with two
  runs
- `kindStringsAreEscaped`
- `internalTaskKeysAreNotWritten`: no `site:` or `name:` in the text
- `deepShapeIsWrittenFlat`: 10,000 nested scopes

In `TraceModelJsonTest`, `recordingEndIsTheLastKeyAndNullWhenUnknown`
becomes "is followed by `kinds`". In `AnalyzerMainSlowCancelTest`,
`slowCancelOptionReachesTheJson`.

- [ ] **Step 2: Run them and see them fail**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest='TraceModelJson*Test,AnalyzerMainSlowCancelTest' -Dsurefire.failIfNoSpecifiedTests=false test`
Expected: FAIL, there is no `kinds`.

- [ ] **Step 3: Write `kinds`**

Compute `RecordingSummary.of(model, slowCancel)` once per call. Write
findings with an exhaustive `switch` over the sealed `Finding`, so a
new type does not compile until it is written. Flatten the shape with
an explicit stack. Document both keys in the class Javadoc's schema.

- [ ] **Step 4: Regenerate the goldens**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest=TraceModelJsonContractTest -Dsurefire.failIfNoSpecifiedTests=false -Dscopetracer.regenerateGoldens=true test`
(the property is the one `TraceModelJsonContractTest.REGENERATE`
names). Then check that every golden only gained the two keys at its
end: with them removed, each file is byte for byte what it was.

- [ ] **Step 5: Write the failing plugin tests**

In `TraceModelJsonParserTest`: `jsonWithoutKindsParsesToNull`,
`emptyKindsParseToAnEmptyList`, `eachFindingTypeParsesToItsRecord`,
`unknownFindingTypeIsRejected` (a `JsonParseException`, as an unknown
outcome type is), `kindsSurviveTheJoinerCauseRebuild`.

In `AnalyzerJsonContractTest`: the new paths in `MAPPED_PATHS` and
`EXPECTED_TYPES`; the fixture's value test asserts its four kinds in
full; the other goldens' value tests assert theirs.

- [ ] **Step 6: Run them and see them fail**

Run: `cd scope-tracer-plugin && ./gradlew :model:test`
Expected: FAIL.

- [ ] **Step 7: Parse it**

Gson maps the records by name. `PluginFinding` needs a
`JsonDeserializer` that reads `type` and hands the object to
`ctx.deserialize` with the matching record. `parse` builds a second
`PluginTraceModel` in the `cancelCause` rebuild: pass both new values
there.

- [ ] **Step 8: Run both builds**

Run: `mvn -q verify`, then `cd scope-tracer-plugin && ./gradlew build`
Expected: both pass.

- [ ] **Step 9: Update the documents**

- Spec §3 "Analyzer": the `toJson` paragraph gets both keys and their
  rules, and "no slow flag is written, the threshold is the reader's"
  is corrected. §3 "Plugin": what `kinds` maps to, and that nothing
  shows it yet.
- `decisions.md`: the flat shape and `slowCancelNanos`, with why.
- `CHANGELOG.md` `[Unreleased]` "Added".

The gallery is not regenerated: `GalleryMain --check` leaves the
embedded JSON out of its comparison, and phase 3 rewrites the reports.

- [ ] **Step 10: Commit**

```bash
git add scope-tracer-analyzer scope-tracer-plugin _docs CHANGELOG.md
git commit -m "Write kinds of run and their findings into the JSON"
```

---

## Not in this plan

- Showing any of it in the plugin: phase 5.
- A run's steps: not in the JSON, by the design.
- `repeatedScopes`: unchanged.
