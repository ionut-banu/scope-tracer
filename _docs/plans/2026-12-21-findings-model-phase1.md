# Findings model (phase 1) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use
> superpowers:subagent-driven-development (recommended) or
> superpowers:executing-plans to implement this plan task-by-task.
> Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Lower the slow-cancel default to 100 ms, then give the
analyzer a tested model of runs, verdicts, steps, kinds and findings,
which phases 2 to 5 (JSON, run view, overview, plugin list) are built
on. Apart from the threshold, the analyzer's output does not change
in this phase.

**Architecture:** New package-private classes in
`com.ionutbanu.scopetracer.analyzer`, beside `RepeatedScopeStats`,
because they reuse its package-private rules (`criticalTaskId`,
`cancellingTaskId`, `cancelledBy`, `SlowCancel`, `scopeKey`,
`taskKey`). Records and sealed types, no rendering, no sentences.
Each class is computed from a `TraceModel` and a slow-cancel
`Duration`.

**Tech Stack:** Java 27 with `--enable-preview`, JUnit 5, AssertJ,
JFR. The plugin side of task 1 is the Gradle build in
`scope-tracer-plugin/`.

**Spec:** `_docs/designs/2026-12-21-readable-reports-design.md`
(approved 2026-12-21), read with `_docs/spec.md` §3 "Analyzer". The
design's "Words used here" section is the contract for tasks 3 to 8.

## Global Constraints

- `mvn -q verify` is the only green. Never `mvn -pl` without `-am`.
- No Lombok; records, sealed types, pattern matching.
- No new dependency.
- No `Thread.sleep` in tests or fixture programs: latches only.
- No JFR event or field changes.
- Cancel attribution is `HtmlRenderer.cancellingTaskId` (#252), never
  timestamps alone.
- "Never started" tasks (`ScopeRecord.neverStarted`) are not counted
  as unfinished, as `MissingEvents` does not count them.
- Each task below is one GitHub issue, groomed by the PM per
  `_docs/process.md`, in milestone M6, `kind: feature`,
  `area: analyzer` (task 1: also the plugin).
- `_docs/` files wrap at about 70 columns.

## Review Focus

Inputs no single task's main tests cover that would most likely bite
a user. Each has a test in the task named:

1. A recording from before #156 (`joiner` null everywhere): verdicts
   must say "unknown whether join() threw" for root scopes, never
   "failed" or "succeeded" by guess. Test in task 3,
   `v020RecordingHasUnknownThrowAtRoots`.
2. A run whose root never closed (recording dumped mid-run): it is
   `UNFINISHED`, its duration is absent, and it is left out of
   percentiles, not counted as zero. Test in task 7,
   `unfinishedRunsAreLeftOutOfDurations`.
3. Unnamed scopes (`name` null): they group under the empty key, as
   `RepeatedScopeStats.scopeKey` does, and do not throw. Test in task
   7, `unnamedRootsFormOneKind`.
4. A cancel #252 cannot attribute (`cancelThreadId` null): no setter,
   ended-by "unattributed", and no "cancelled by" in the story. Test in
   task 4, `unattributedCancelHasNoSetter`.
5. The same exception message with different ids ("ORD-17",
   "ORD-204") must fall into one `FailedSameWay`. Test in task 8,
   `messagesDifferingOnlyInDigitsGroupTogether`.

---

### Task 1: Slow-cancel default of 100 ms

**Files:**
- Modify: `scope-tracer-analyzer/src/main/java/com/ionutbanu/scopetracer/analyzer/SlowCancel.java:33-34`
- Modify: `scope-tracer-analyzer/src/main/java/com/ionutbanu/scopetracer/analyzer/AnalyzerMain.java` (Javadoc near line 52, line 489)
- Modify: `scope-tracer-plugin/model/src/main/java/com/ionutbanu/scopetracer/plugin/model/AfterCancel.java:29-30`
- Modify tests: `SlowCancelTest`, `AnalyzerMainSlowCancelTest`, `HtmlRendererSlowCancelTest`, `HtmlRendererCondensedTest` (analyzer); the plugin's `AfterCancel` tests
- Modify docs: `_docs/spec.md` lines 631, 879, 1628; `README.md` ~line 481; `_docs/decisions.md` (new entry); `CHANGELOG.md` `[Unreleased]`
- Regenerate: `docs/gallery/` and `docs/example/` via `GalleryMain`

**Interfaces:**
- Produces: `SlowCancel.DEFAULT_THRESHOLD == Duration.ofMillis(100)`;
  `AfterCancel.SLOW_THRESHOLD == Duration.ofMillis(100)`. Both say
  "100 ms" in their Javadoc.

- [ ] **Step 1: Write the failing tests**

In `SlowCancelTest`: `defaultThresholdIsOneHundredMilliseconds`,
asserting `SlowCancel.DEFAULT_THRESHOLD` equals `Duration.ofMillis(100)`;
`taskReturning101msAfterCancelIsSlowByDefault` (a note with `after`
101 ms has `slow() == true` under `Context.of(model)`) and
`taskReturning100msAfterCancelIsNotSlow` (exactly 100 ms is not slow:
the rule is "greater than"). In `AnalyzerMainSlowCancelTest`, change
line 106's expectation to `Duration.ofMillis(100)`. In the plugin's
`AfterCancel` test, the same two boundary cases against
`SLOW_THRESHOLD`.

- [ ] **Step 2: Run them and see them fail**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest='SlowCancelTest,AnalyzerMainSlowCancelTest' -Dsurefire.failIfNoSpecifiedTests=false test`
Expected: FAIL, the threshold is still one second.

- [ ] **Step 3: Change both constants and their Javadoc**

`SlowCancel.DEFAULT_THRESHOLD = Duration.ofMillis(100)` and
`AfterCancel.SLOW_THRESHOLD = Duration.ofMillis(100)`. Update the
Javadoc in `AnalyzerMain` (lines ~52 and 489) to say 100 ms. Tests that
pass `Duration.ofSeconds(1)` explicitly to test a one-second threshold
keep doing so. Tests that relied on the default being one second get
an explicit `Duration.ofSeconds(1)`, or new expectations where 100 ms
is the point.

- [ ] **Step 4: Run the analyzer and plugin builds**

Run: `mvn -q verify` then `cd scope-tracer-plugin && ./gradlew build`
Expected: both pass. Fix every test that assumed the old default.

- [ ] **Step 5: Regenerate the gallery and check it**

Run, with `$JARS` as in the README's Demos section:
`java --enable-preview -cp "$JARS" com.ionutbanu.scopetracer.demos.GalleryMain`
then the same with `--check`.
Expected: `--check` exits 0. The `ignores-interrupt` report now marks
its stubborn task (659 ms after the cancel) `slow`. No other
report changes, unless a task there ran 100 ms to 1 s after a cancel.
Look at the diff and say which in the PR.

- [ ] **Step 6: Update the spec, README, changelog and decisions**

Spec lines 631 and 879: "one second" → "100 ms". Line 1628:
`AfterCancel.SLOW_THRESHOLD` (100 ms). README: "the default is
100 ms". `CHANGELOG.md` `[Unreleased]` "Changed": the slow-cancel
default is now 100 ms. `decisions.md`: a dated entry,
"2026-12-21 - Slow-cancel default lowered to 100 ms", saying the
maintainer decided it, why (a stuck call 235 ms and 305 ms past its
cancel was not flagged at one second, see the design), and that
`--slow-cancel` still sets any other value.

- [ ] **Step 7: Commit**

```bash
git add -A scope-tracer-analyzer scope-tracer-plugin docs _docs README.md CHANGELOG.md
git commit -m "Lower the slow-cancel default to 100 ms"
```

---

### Task 2: Runs: a root scope and everything under it

**Files:**
- Create: `scope-tracer-analyzer/src/main/java/com/ionutbanu/scopetracer/analyzer/Run.java`
- Test: `scope-tracer-analyzer/src/test/java/com/ionutbanu/scopetracer/analyzer/RunTest.java`

**Interfaces:**
- Produces:
  - `record Run(ScopeRecord root, List<ScopeRecord> scopes)`, where
    `scopes` holds the root first, then every scope under it in
    depth-first order (each task's child scopes in open order).
  - `static List<Run> Run.of(TraceModel model)`: one run per root
    scope, in the model's order. A root is a scope with no `parent`,
    or whose `parentScopeId` is not in the model (spec §3 "root
    scope").
  - `List<ScopeRecord> children(ScopeRecord scope, TaskRecord task)`:
    the scopes whose `ParentRef` names that scope and task, in open
    order.
  - `Optional<ScopeRecord> parentScope(ScopeRecord s)` and
    `Optional<TaskRecord> parentTask(ScopeRecord s)`.
  - `int depth(ScopeRecord s)`, where the root is 0.
  - `Optional<Duration> duration()`: from the root's open to its close,
    empty when the root has no `closeTime`.
  - `Stream<TaskRecord> tasks()`: every task of every scope.
  - A child whose `ParentRef.taskId` names no task of its parent is
    kept, after the parent's last task's children, as the tree view
    does (spec §3 "Tree view").

- [ ] **Step 1: Write the failing tests**

`RunTest` uses hand-built models, in the style of `RepeatedScopeStatsTest`'s builders:
- `rootsAreScopesWithoutAKnownParent`: three roots and two nested
  scopes give three runs, in model order.
- `scopesAreDepthFirstInOpenOrder`: root → task 1 opens A then B,
  A's task opens C. `scopes` is `[root, A, C, B]`.
- `childrenAndParentsAreFoundByParentRef`
- `depthCountsFromTheRoot`
- `durationIsEmptyWithoutClose`
- `childNamingAMissingTaskIsKeptLast`

- [ ] **Step 2: Run them and see them fail**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest=RunTest -Dsurefire.failIfNoSpecifiedTests=false test`
Expected: FAIL, `Run` does not exist.

- [ ] **Step 3: Implement `Run`**

Index scopes by id once, and children by `(parentScopeId, taskId)`
once, so `of` is linear in the number of scopes (as #92 requires of
nesting). Guard against parent loops the way `scopeKey` does.

- [ ] **Step 4: Run the tests**

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add scope-tracer-analyzer/src/main/java/com/ionutbanu/scopetracer/analyzer/Run.java scope-tracer-analyzer/src/test/java/com/ionutbanu/scopetracer/analyzer/RunTest.java
git commit -m "Add Run: a root scope and the scopes under it"
```

---

### Task 3: Did join() throw, and each scope's verdict

**Files:**
- Create: `.../analyzer/JoinThrow.java`, `.../analyzer/RunVerdict.java`
- Test: `.../analyzer/RunVerdictTest.java`

(`...` is `scope-tracer-analyzer/src/main/java/com/ionutbanu/scopetracer`
for sources and the matching `src/test/java` path for tests, here and
below.)

**Interfaces:**
- Consumes: `Run` (task 2).
- Produces:
  - `enum JoinThrow { YES, NO, UNKNOWN }` and
    `static JoinThrow JoinThrow.of(Run run, ScopeRecord scope)`, only
    meaningful when the scope has a `Failed` task. It returns `NO`
    otherwise.
  - `enum RunVerdict { SUCCEEDED, FAILED, FAILED_WITHOUT_THROWING,
    FAILED_THROW_UNKNOWN, TIMED_OUT, CANCELLED, CANCELLED_CAUSE_UNKNOWN,
    UNFINISHED }` and
    `static RunVerdict RunVerdict.of(Run run, ScopeRecord scope)`. A
    run's verdict is `of(run, run.root())`.

- [ ] **Step 1: Write the failing tests**

`JoinThrow` rule, in order:
1. `joiner` is `Joiner.awaitAllSuccessfulOrThrow` or
   `Joiner.allSuccessfulOrThrow`: `YES`.
2. `joiner` is `Joiner.anySuccessfulOrThrow`: `YES` when no task
   succeeded, else `NO`.
3. `joiner` is `Joiner.awaitAll` or `Joiner.allUntil`: `NO`.
4. Otherwise (a custom, unknown or null joiner), for a nested scope
   whose parent task has a completion: `YES` when the parent task
   `Failed` with completion at or after the scope's `closeTime`, `NO`
   when it succeeded.
5. Otherwise `UNKNOWN`.

`RunVerdict.of`, first match wins:
1. `closeTime` null, or a task with no completion for which
   `neverStarted` is false: `UNFINISHED`.
2. `cancelCause` `timeout`: `TIMED_OUT`.
3. `cancelCause` `owner-interrupted` or `close`: `CANCELLED`.
4. A `Failed` task: `YES` gives `FAILED`; `NO` gives `SUCCEEDED` when
   the joiner is `Joiner.anySuccessfulOrThrow` and a task succeeded,
   else `FAILED_WITHOUT_THROWING`; `UNKNOWN` gives
   `FAILED_THROW_UNKNOWN`.
5. A `Cancelled` task and no `cancelTime`: `CANCELLED_CAUSE_UNKNOWN`.
6. `SUCCEEDED`.

Tests (hand-built), one per numbered line of each rule, named after it:
- `awaitAllSuccessfulOrThrowThrows`
- `anySuccessfulThrowsOnlyWhenNothingSucceeded`
- `allUntilDoesNotThrow`
- `customJoinerNestedFollowsTheParentTask`
- `customJoinerAtRootIsUnknown`
- `openScopeIsUnfinished`
- `neverStartedForkIsNotUnfinished`
- `timeoutBeatsFailure`
- `ownerInterruptedIsCancelled`
- `anySuccessfulWithAFailedMirrorSucceeded`
- `allUntilWithFailureFailedWithoutThrowing`
- `cancelledTaskWithoutCancelTimeIsCauseUnknown`

On fixtures:
- `v020RecordingHasUnknownThrowAtRoots` (Review Focus 1): every root
  scope of `recordings/v0.2.0-nested-and-failed.jfr` with a failed
  task is `FAILED_THROW_UNKNOWN`.
- `joinersRecordingVerdicts`: in `recordings/v0.7.0-joiners.jfr`, the
  scopes named after JDK factories are `SUCCEEDED`, and the custom
  ones are `SUCCEEDED` (their one task returned).

- [ ] **Step 2: Run them and see them fail**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest=RunVerdictTest -Dsurefire.failIfNoSpecifiedTests=false test`
Expected: FAIL.

- [ ] **Step 3: Implement `JoinThrow.of` and `RunVerdict.of`**

Compare joiner names as exact strings. Write the five JDK names as
constants in `JoinThrow`.

- [ ] **Step 4: Run the tests**

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add .../analyzer/JoinThrow.java .../analyzer/RunVerdict.java .../analyzer/RunVerdictTest.java
git commit -m "Add RunVerdict and the join() throw rule"
```

---

### Task 4: Setters, stuck tasks and the root cause

**Files:**
- Create: `.../analyzer/RunFacts.java`
- Test: `.../analyzer/RunFactsTest.java`

**Interfaces:**
- Consumes: `Run`, `JoinThrow`, `RunVerdict`; `HtmlRenderer.criticalTaskId`,
  `HtmlRenderer.cancellingTaskId`; `SlowCancel.note`.
- Produces, all `static` on `final class RunFacts`:
  - `Optional<TaskRecord> setter(Run run, ScopeRecord s)`:
    `criticalTaskId(s)` when it is not -1. Otherwise, when
    `RunVerdict.of(run, s) == SUCCEEDED`, the cause is the joiner's
    and `cancellingTaskId(s)` is not -1, that task. Otherwise empty.
  - `List<TaskRecord> setterChain(Run run)`: the root's setter, then
    the setter of the last child scope (by open time) that task
    opened, and so on down. It stops at the first scope with no
    setter.
  - `enum EndedBy { SETTER, DEADLINE, FAILURE, OWNER, UNATTRIBUTED,
    UNFINISHED }` and `EndedBy endedBy(Run run, ScopeRecord s)`:
    - `SETTER` when `setter` is present;
    - `DEADLINE` for `TIMED_OUT`;
    - `FAILURE` for the three failed verdicts;
    - `OWNER` for `CANCELLED`;
    - `UNFINISHED` for `UNFINISHED`;
    - `UNATTRIBUTED` otherwise: a joiner cancel `cancellingTaskId`
      cannot name, or `CANCELLED_CAUSE_UNKNOWN`.
  - `record Stuck(ScopeRecord scope, TaskRecord task, Duration after)`
    and `List<Stuck> stuck(Run run, SlowCancel.Context context)`: every
    task whose `SlowCancel.note` is slow, minus any whose own child
    scopes hold a slow task. Returned in `run.scopes()` order, then
    fork order.
  - `Optional<TaskRecord> rootCause(Run run)`: the `Failed` task of
    the root with the earliest completion. Then, while that task
    opened a child scope with `JoinThrow.YES` and a `Failed` task, the
    earliest-completing `Failed` task of that child. Empty when the
    root has no `Failed` task.

- [ ] **Step 1: Write the failing tests**

Hand-built:
- `criticalTaskIsTheSetter`
- `anySuccessfulWinnerIsTheSetterEvenAfterAFailure` (the cancelling
  task by `cancelThreadId`)
- `setterChainDescendsIntoTheLastOpenedChild`
- `timedOutScopeEndedByDeadline`
- `unattributedCancelHasNoSetter` (Review Focus 4: `cancelThreadId`
  null, verdict `SUCCEEDED`, `endedBy == UNATTRIBUTED`)
- `parentWaitingOnAStuckChildIsNotStuck` (a parent task 300 ms after
  its cancel, whose child scope holds a task 290 ms after its own
  cancel: only the child's task is stuck, at the 100 ms default)
- `rootCauseIsInTheNestedScope` (root task fails after its child scope
  with `awaitAllSuccessfulOrThrow` fails: the child's failed task is
  the cause)
- `rootCauseStopsAtCustomJoinerAtRoot`

- [ ] **Step 2: Run them and see them fail**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest=RunFactsTest -Dsurefire.failIfNoSpecifiedTests=false test`
Expected: FAIL.

- [ ] **Step 3: Implement `RunFacts`**

- [ ] **Step 4: Run the tests**

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add .../analyzer/RunFacts.java .../analyzer/RunFactsTest.java
git commit -m "Add setters, stuck tasks and root causes of a run"
```

---

### Task 5: The steps of one run

**Files:**
- Create: `.../analyzer/RunStory.java`
- Test: `.../analyzer/RunStoryTest.java`

**Interfaces:**
- Consumes: `Run`, `RunVerdict`, `JoinThrow`, `RunFacts`,
  `HtmlRenderer.cancellingTaskId`.
- Produces:
  - `enum StepKind { OPENED, OPENED_NESTED, FAILED, CANCELLED,
    RETHROWN, IGNORED_CANCEL, SET_TIME, CLOSED }`, declared in that
    order. The declaration order breaks ties at equal times.
  - `record Step(int number, Instant at, StepKind kind, long scopeId,
    long taskId, long causeTaskId)`. `taskId` and `causeTaskId` are -1
    when they don't apply. `number` starts at 1.
  - `static List<Step> RunStory.of(Run run, SlowCancel.Context context)`.

- [ ] **Step 1: Write the failing tests**

What each kind records:
- `OPENED`: the root at its open time.
- `OPENED_NESTED`: each nested scope at its open, `taskId` = its
  parent task.
- `FAILED`: each `Failed` task that is not rethrown, at its
  completion.
- `RETHROWN`: a `Failed` task that opened a child with `JoinThrow.YES`
  and a failed task. `causeTaskId` is that child's first failed task.
- `CANCELLED`: each scope with a `cancelTime`, at that time.
  `causeTaskId` is `cancellingTaskId` (-1 when none).
- `IGNORED_CANCEL`: each `RunFacts.stuck` entry, at the task's
  completion. When the task has no completion, at the recording end
  that `SlowCancel` used.
- `SET_TIME`: each scope with more than one task and a present
  `setter`, at the setter's completion.
- `CLOSED`: the root at its close, absent when it has none.

Sort by `at`, then `StepKind` order, then `scopeId`, then `taskId`.
Number from 1.

Tests:
- `failedNestedRunTellsFailRethrowCancelClose`: the shape of the
  order-processing demo's ORD-002, hand-built. The kinds, in order,
  are `OPENED, OPENED_NESTED, OPENED_NESTED, FAILED, CANCELLED,
  RETHROWN, CANCELLED, CLOSED`, with the ids asserted.
- `succeededRunHasSetTimePerScope`
- `stuckTaskAppearsAsIgnoredCancel`
- `openRootHasNoClosed`
- `numbersAreConsecutiveFromOne`

- [ ] **Step 2: Run them and see them fail**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest=RunStoryTest -Dsurefire.failIfNoSpecifiedTests=false test`
Expected: FAIL.

- [ ] **Step 3: Implement `RunStory.of`**

- [ ] **Step 4: Run the tests**

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add .../analyzer/RunStory.java .../analyzer/RunStoryTest.java
git commit -m "Add RunStory: the numbered steps of one run"
```

---

### Task 6: A fixture recording with many runs

**Files:**
- Create: `scope-tracer-analyzer/src/test/resources/recordings/v0.8.0-findings.java.txt`
  (class `com.acme.findings.FindingsFixture`)
- Create: `scope-tracer-analyzer/src/test/resources/recordings/v0.8.0-findings.jfr`
- Modify: `TraceModelJsonContractTest` Javadoc, adding the fixture's
  recipe in the style of `v0.7.0-repeated`
- Regenerate: `contract/v0.8.0-findings.json` (the existing format,
  unchanged in this phase)

**Interfaces:**
- Produces: a recording that tasks 7 and 8 assert on, with exactly:
  - `order-1` … `order-30`, each with the default joiner
    (`awaitAllSuccessfulOrThrow`) and three forks, the second and third
    of which open nested scopes:
    - `validate`;
    - `pay`, which opens `payment` (`fraud`, `auth`);
    - `stock`, which opens `inventory` (`warehouse-A`, `warehouse-B`).
  - In orders 5, 10, 15, 20, 25, 30, `fraud` throws
    `RuntimeException("declined for ORD-<n>")` once `auth` has
    returned. So six runs fail the same way, deep in `payment`.
  - In orders 10 and 20 (which also fail), `warehouse-B` ignores
    interrupts: it spins on `Thread.onSpinWait` until 300 ms of
    `System.nanoTime` have passed since its fork, then returns. The
    fraud failure cancels the scope within a few milliseconds of the
    fork, so it keeps running about 300 ms after the cancel: two
    stuck runs at the 100 ms default. In every other order, the
    warehouse tasks return at once, or block interruptibly on a latch
    when the order fails. Spinning is allowed; the rule bans
    `Thread.sleep`.
  - `quote-1` … `quote-30`, each `anySuccessfulOrThrow` with three
    mirrors. The first mirror returns. The others wait on a latch and
    are cancelled. In quotes 3, 6, 9, the first mirror throws
    `IllegalStateException("503")` and the second returns.
  - `ship-1` … `ship-30`, each `awaitAllSuccessfulOrThrow` with
    `withTimeout(Duration.ofMillis(50))`. In ships 7, 14, 21, one task
    blocks on a latch until the deadline cancels it.
  - `audit-1` … `audit-5`, each `allUntil(t -> false)` with two tasks,
    one of which throws `IllegalArgumentException("bad row")`. That is
    a hidden failure.

- [ ] **Step 1: Write the program**

The run's shape is pinned above. Everything else is up to the
implementer. Plain `StructuredTaskScope`, recorded with the agent,
scope names via `withName`, one fork call per line so call sites
differ.

- [ ] **Step 2: Record it**

Follow `TraceModelJsonContractTest`'s recipe for `v0.7.0-repeated`,
with the agent built from this branch, then `jfr scrub` to keep only
`com.ionutbanu.scopetracer.*`. Write the JDK build, the agent jar,
the commit and its SHA-1 into the Javadoc entry.

- [ ] **Step 3: Write a smoke test that pins the fixture**

`FindingsFixtureTest#fixtureHasTheExpectedRuns`, on `Run.of`: 95 runs.
Then by `RunVerdict`:
- `order`: 24 `SUCCEEDED` and 6 `FAILED`;
- `quote`: 30 `SUCCEEDED`;
- `ship`: 27 `SUCCEEDED` and 3 `TIMED_OUT`;
- `audit`: 5 `FAILED_WITHOUT_THROWING`.

Also: `RunFacts.stuck` is non-empty in exactly orders 10 and 20.

- [ ] **Step 4: Run it**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest='FindingsFixtureTest,TraceModelJsonContractTest' -Dsurefire.failIfNoSpecifiedTests=false test`
Expected: PASS, with the new golden in place.

- [ ] **Step 5: Run the plugin's contract test on the new golden**

Run: `cd scope-tracer-plugin && ./gradlew build`
Expected: PASS. The parser needs no change, because the format is
unchanged.

- [ ] **Step 6: Commit**

```bash
git add scope-tracer-analyzer/src/test
git commit -m "Add the v0.8.0-findings fixture recording"
```

---

### Task 7: Kinds and their merged shape

**Files:**
- Create: `.../analyzer/KindSummary.java`
- Test: `.../analyzer/KindSummaryTest.java`

**Interfaces:**
- Consumes: `Run`, `RunVerdict`, `RunFacts`;
  `RepeatedScopeStats.scopeKey`, `taskKey`, `callSiteLabel`,
  `Percentiles.of`, `nearestRank`.
- Produces:
  - `record Share(String taskKey, String label, int count, int of)`.
    `label` is `callSiteLabel(callSite)` when the task has a call
    site, else its name, else `(unnamed)`, as `RepeatedScopeStats`
    labels rows.
  - `record ShapeTask(String taskKey, String label, CallSite callSite,
    int runs, Long p50Nanos, int rootCauses, int cancelled, int
    setterCount, int setterEligible, int stuck, List<ShapeScope>
    children)`. `setterEligible` counts runs of this task whose scope
    has a setter.
  - `record ShapeScope(String key, String joiner, int instances, Long
    p50Nanos, int threw, int ownerCancelled, List<ShapeTask> tasks)`.
    `key` is the scope's own `groupKey`, not the `›` chain. `joiner` is
    the most common joiner, null when none. `threw` counts instances
    with `JoinThrow.YES` and a failed task. Tasks are ordered by
    median fork offset from their scope's open, then by `taskKey`.
  - `record KindSummary(String key, List<Run> runs,
    Map<RunVerdict, Integer> verdicts, RepeatedScopeStats.Percentiles
    duration, ShapeScope shape, List<Share> setterShares, List<Share>
    deepestSetterShares, Map<RunFacts.EndedBy, Integer> endedBy)`.
    Shares are sorted by count descending, then by `taskKey`.
    `verdicts` is an `EnumMap` with only the verdicts that occur.
  - `static List<KindSummary> KindSummary.of(List<Run> runs,
    SlowCancel.Context context)`: one per `scopeKey(root)`, in first
    appearance order. Task 8 orders them.

- [ ] **Step 1: Write the failing tests**

- `fixtureHasFourKinds`: on `v0.8.0-findings`, the keys are `order`,
  `quote`, `ship`, `audit`, with 30, 30, 30 and 5 runs.
- `orderShapeNestsPaymentAndInventory`: the shape is `order` with
  three tasks. The second task has child `payment` with two tasks; the
  third has child `inventory` with two tasks. In `payment`, `fraud`
  has `rootCauses == 6`. In `inventory`, `warehouse-B` has
  `stuck == 2`.
- `quoteSetterIsTheFirstMirror`: `setterShares` for `quote` is
  `[first mirror 27 of 30, second mirror 3 of 30]`.
- `shipEndedByDeadlineThreeTimes`: `endedBy.get(DEADLINE) == 3`.
- `unfinishedRunsAreLeftOutOfDurations` (Review Focus 2): a hand-built
  kind of three runs, one never closed, has `duration.n() == 2`.
- `unnamedRootsFormOneKind` (Review Focus 3): two roots named null
  form one kind with key `""`.

- [ ] **Step 2: Run them and see them fail**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest=KindSummaryTest -Dsurefire.failIfNoSpecifiedTests=false test`
Expected: FAIL.

- [ ] **Step 3: Implement `KindSummary.of`**

Merge recursively. A run's scope maps to a `ShapeScope` by its path
of `(taskKey, groupKey)` from the root, so the same child kind under
two different tasks stays two nodes.

- [ ] **Step 4: Run the tests**

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add .../analyzer/KindSummary.java .../analyzer/KindSummaryTest.java
git commit -m "Add KindSummary: kinds of run and their merged shape"
```

---

### Task 8: Findings and the recording summary

**Files:**
- Create: `.../analyzer/Finding.java`, `.../analyzer/RecordingSummary.java`
- Test: `.../analyzer/FindingTest.java`, `.../analyzer/RecordingSummaryTest.java`

**Interfaces:**
- Consumes: everything above.
- Produces:
  - `sealed interface Finding`, with `String kind()` and `List<Long>
    runs()`. `runs()` holds root scope ids, in run order. The records,
    in this order, which is also the order findings are listed within
    a kind:
    - `FailedSameWay(String kind, List<Long> runs, String taskKey,
      String label, CallSite callSite, String exceptionType, String
      message)`. `message` has every run of ASCII digits replaced by
      `…` (U+2026). It groups by root cause `taskKey` +
      `exceptionType` + `message`, largest group first.
    - `IgnoredCancel(String kind, List<Long> runs, String taskKey,
      String label, CallSite callSite, List<Duration> after)`. One per
      stuck `taskKey`. `after` holds one entry per stuck occurrence,
      in run order.
    - `HitDeadline(String kind, List<Long> runs, Duration timeout,
      String stillRunningTaskKey, String stillRunningLabel, int
      stillRunningCount)`. `timeout` is the first such scope's
      `timeout`, null when unknown. The still-running task is the
      `taskKey` most often running at the cancel (forked at or before
      it, no completion before it); null when none.
    - `HiddenFailure(String kind, List<Long> runs, String taskKey,
      String label, CallSite callSite)`: runs whose verdict is
      `FAILED_WITHOUT_THROWING`, or that have a nested scope with
      that verdict. The task is the first such failed task.
    - `Unfinished(String kind, List<Long> runs)`
    - `Slowest(String kind, List<Long> runs, Duration over, String
      taskKey, String label, int count)`: only when the kind has 20
      or more closed runs. `over` is `nearestRank(durations, 95)`.
      `runs` are those with a duration strictly greater, slowest
      first. The task is the most common last element of
      `setterChain` among them; `count` is how many; null and 0 when
      none has a setter.
    - `FailedButAnswered(String kind, List<Long> runs)`:
      `SUCCEEDED` runs whose root joiner is
      `Joiner.anySuccessfulOrThrow` and that have a `Failed` task.
  - `static List<Finding> Finding.of(KindSummary kind, SlowCancel.Context context)`.
  - `record RecordingSummary(List<KindSummary> kinds, Map<String,
    List<Finding>> findings)`, and `static RecordingSummary
    RecordingSummary.of(TraceModel model, Duration slowCancel)`.
    `kinds` are sorted by:
    1. whether any `FailedSameWay`, `IgnoredCancel`, `HitDeadline`,
       `HiddenFailure` or `Unfinished` exists (those first);
    2. the number of distinct runs in those, descending;
    3. run count, descending;
    4. key.
  - `findings` is keyed by kind key, in the same order (a
    `LinkedHashMap`).

- [ ] **Step 1: Write the failing tests**

`FindingTest` on `v0.8.0-findings`:
- `orderHasOneFailedSameWayOfSix`: `message` is
  `"declined for ORD-…"`, and the label is the `fraud` fork's.
- `orderHasIgnoredCancelInTwoRuns`
- `shipHitDeadlineThreeTimes`: `timeout` is 50 ms, and the still
  running task is the blocking fork, count 3.
- `auditHasHiddenFailureInAllFive`
- `quoteHasFailedButAnsweredThreeAndNoProblem`: the only findings for
  `quote` are `FailedButAnswered` and possibly `Slowest`.
- `messagesDifferingOnlyInDigitsGroupTogether` (Review Focus 5,
  hand-built: "ORD-17" and "ORD-204" give one finding of two runs).
- `slowestNeedsTwentyRuns` (hand-built: 19 closed runs give no
  `Slowest`).

`RecordingSummaryTest`:
- `fixtureKindsAreOrderedByAttention`: the order is `order`, `audit`,
  `ship`, `quote`. `order` has 6 distinct problem runs (the 6 failed;
  the 2 stuck runs are among them), `audit` 5, `ship` 3, and `quote`
  none.
- `emptyModelHasNoKinds`.

- [ ] **Step 2: Run them and see them fail**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest='FindingTest,RecordingSummaryTest' -Dsurefire.failIfNoSpecifiedTests=false test`
Expected: FAIL.

- [ ] **Step 3: Implement `Finding.of` and `RecordingSummary.of`**

- [ ] **Step 4: Run the full build**

Run: `mvn -q verify`
Expected: PASS: Spotless, SpotBugs and Jacoco included, and no HTML or
JSON golden changed in tasks 2 to 8.

- [ ] **Step 5: Commit**

```bash
git add .../analyzer/Finding.java .../analyzer/RecordingSummary.java .../analyzer/FindingTest.java .../analyzer/RecordingSummaryTest.java
git commit -m "Add findings per kind and the recording summary"
```

---

## After this plan

Phases 2 to 6 of the design each get their own plan, written once
this one has landed, against the classes above: JSON `kinds` and the
plugin parser, the run view, the overview and condensed page, the
plugin's "What to look at" list, and the docs.
