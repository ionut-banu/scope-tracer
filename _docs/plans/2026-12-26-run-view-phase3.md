# Run view in the HTML report (phase 3) Implementation Plan

**Goal:** A report of a recording with 1 to 12 runs opens on one run
and tells its story: a headline, numbered steps, a cause diagram and
the same run on a clock, with today's exact numbers one click away.

**Architecture:** The new page is built beside today's and takes over
in the last task, so every pull request before it leaves the output
unchanged. Java draws everything; the page's one script only shows
and hides. Package-private classes in
`com.ionutbanu.scopetracer.analyzer`, each writing one part from a
`Run` and its steps.

**Tech Stack:** Java 27 with `--enable-preview`, inline SVG and CSS,
JUnit 5, AssertJ. Browser checks run in the plugin's `:model` tests,
which already drive headless Chrome.

**Spec:** `_docs/designs/2026-12-21-readable-reports-design.md`, "The
HTML report" and "Anti-goals", read with `_docs/spec.md` §3
"Analyzer". Variant D of
`_docs/designs/2026-12-21-readable-reports/prototype/index.html` is
the reference for layout and wording. It is not code to port: it
guesses attribution and `join()` from timestamps and names.

## What it depends on

- **Tasks 1 to 5 need only merged code:** `Run`, `JoinThrow`,
  `RunVerdict`, `RunFacts` and `RunStory`. They can start while phase
  1's tasks 7 and 8 and phase 2 are still open.
- **Tasks 1 and 6 touch `HtmlRenderer`, as phase 2 does** (the
  embedded JSON). Whichever is second merges the other's change. Nothing here reads `kinds` or
  `Finding`.
- **Issue #375 is decided, not yet built.** When a nested
  `anySuccessfulOrThrow` scope reaches its deadline after a mirror
  failed, `RunFacts.rootCause` still names the mirror. The maintainer
  decided on 2026-12-26 that the deadline is to blame: there is no
  root cause then, and the headline says the scope reached its
  deadline. The mirror's failure stays a step. Task 2 needs that fix
  merged first.

## Global Constraints

- Everything under "Global Constraints" in the phase 1 plan.
- Each task is one GitHub issue, groomed by the PM, in milestone M6,
  `kind: feature`, `area: analyzer`.
- Every sentence follows from a `Step`, a `RunVerdict` or a
  `RunFacts` answer. No renderer decides attribution, a root cause or
  whether `join()` threw, and none compares timestamps to find a
  cause.
- `ReportFormat.escape` on every string from the recording, in text,
  attributes and SVG `<title>`s (#265).
- One script per page, its hash in the policy, no inline handlers
  (#277). No colour outside the palette and the outcome fills, both
  themes, text at WCAG AA (#191).
- Every task box, bar and row carries `data-scope-id` and
  `data-task-id`; nothing else carries both (#190).
- Call `HtmlRenderer.cancellingTaskId` once per scope and pass the
  answer on: it is slow for very large scopes (#378).
- The test count never goes down. Tests of today's page keep running
  against it until phase 4 removes it.

## Review Focus

Inputs that would most likely mislead a reader, each with a test:

1. A wrapper named as the cause. `headlineNamesTheNestedFailure`,
   `headlineNamesNoWrapperWithoutARootCause` (task 2).
2. `anySuccessfulOrThrow` losers told as a problem.
   `answeredScopeIsToldAsASuccess` (task 2).
3. An old recording (`v0.2.0`) with no joiner and no cancel events:
   the page says what it does not know.
   `oldRecordingSaysItCannotTell` (task 2).
4. A run dumped while still open, and a task still running after a
   cancel: "at least", never an exact time.
   `stillRunningIsALowerBound` (tasks 2 and 4).
5. One scope with 500 forks from one line: the page stays readable.
   `equalForksFoldIntoOneBox`, `tooManyBoxesDrawNoDiagram` (task 3).
6. Two tasks with the same label in one scope, and two scopes with
   one name. `sameLabelsAreToldApart` (task 2),
   `arrowsJoinTheRightBoxes` (task 3).

---

### Task 1: Move today's page into its own class

**Files:**
- Create: `.../analyzer/ClassicReport.java`
- Modify: `.../analyzer/HtmlRenderer.java`, `ReportScript.java`
- Modify tests: those in the analyzer that call
  `HtmlRenderer.render` to check today's markup

(`...` is as in the phase 1 plan.)

**Interfaces:**
- Produces:
  - `static String ClassicReport.render(TraceModel model, Duration
    slowCancel, int maxScopes)`: today's page, whole, condensed form
    included.
  - `HtmlRenderer.render(...)` checks `maxScopes` and calls it.
  - `static String ReportScript.cspMeta(String script)`, replacing the
    constant `CSP_META`, so each page hashes its own script.
  - `static void ClassicReport.scopeHeader(StringBuilder sb,
    ScopeRecord scope, String sectionId)` and `static void
    ClassicReport.taskTable(StringBuilder sb, ScopeRecord scope,
    Map<Long, String> nestedScopes, SlowCancel.Context context)`: a
    scope's heading with its metadata line, and its task table, cut
    out of `renderScope`. Task 5 reuses them.

- [ ] **Step 1: Save today's output for comparison**

Render every `.jfr` in `src/test/resources/recordings/` with
`HtmlRenderer.render(model)`, and one with `maxScopes` 1, into a
scratch directory outside the repository.

- [ ] **Step 2: Move the code**

A move and two extractions. The rules other classes use
(`criticalTaskId`, `cancellingTaskId`, `cancelledBy`, `scopeOutcome`,
the bar and marker titles, the colours) stay in `HtmlRenderer`.

- [ ] **Step 3: Point the tests of today's page at `ClassicReport`**

Only the call changes, never an assertion. `HtmlRendererTest`,
`...TreeTest`, `...CondensedTest`, `...RepeatedScopesTest`,
`...SlowCancelTest`, `...Joiner*Test`, `...OnForkCancelTest`,
`...ThemeTest`, `...CspTest`, `...EscapingTest`,
`...RecordedEscapingTest`, `AnsweredScopeOutcomeTest`,
`ScopeTimeoutTest` and `CancelCauseTest` are the ones to go through.
Tests outside the analyzer keep calling `HtmlRenderer.render`.

- [ ] **Step 4: Compare and build**

Expected: every file from step 1 is byte for byte the same, and
`mvn -q verify` passes with the same test count.

- [ ] **Step 5: Commit**

```bash
git commit -am "Move today's report page into ClassicReport"
```

---

### Task 2: The words: headline and steps

**Files:**
- Create: `.../analyzer/RunWords.java`
- Test: `.../analyzer/RunWordsTest.java`

**Interfaces:**
- Consumes: `Run`, `RunVerdict`, `JoinThrow`, `RunFacts`,
  `RunStory.Step`, `SlowCancel`, `CancelCause`.
- Produces:
  - `RunWords(Run run, List<RunStory.Step> steps, SlowCancel.Context
    context)`
  - `String headline()`, `String lede()`, `String step(RunStory.Step
    s)`: escaped HTML. Task labels are `<b class="task">`, scope names
    `<b class="scope">`.
  - `enum Tone { OPEN, FAIL, CANCEL, IGNORED, OK }` and `static Tone
    tone(RunStory.Step s)`: the step's colour here and in tasks 3
    and 4.
  - `String label(ScopeRecord scope, TaskRecord task)`: unescaped.
    `Class#method:line` becomes `method:line`, as `fitBarLabel` does;
    an unnamed task is `task #N`; a label another task of the scope
    shares gets ` #N`. The full name goes in a `title` wherever the
    short one is shown.
  - `static String verdict(RunVerdict v)`: one or two words for the
    run strip.

All templates live in this class. `D` is a duration by
`formatDuration`, so it reads the same as in the exact numbers.

**Headline and lede, by the root's verdict:**

| Verdict | Headline | Lede |
| --- | --- | --- |
| `SUCCEEDED`, with a critical task | `R` succeeded in D | All N tasks returned. `T` finished last and set the time. |
| `SUCCEEDED`, answered `anySuccessfulOrThrow` | `R` succeeded in D | `T` answered first, so the other N tasks were not needed. |
| `SUCCEEDED`, other joiner cancel | `R` succeeded in D | Its joiner had what it needed after `T` returned and cancelled the rest. |
| `SUCCEEDED`, otherwise | `R` succeeded in D | none |
| `FAILED`, root cause known | `R` failed because `T` threw `E`: "message" | It started in the nested scope `S`. (only when nested) |
| `FAILED`, no root cause, `explaining` leads to a scope that timed out | `R` failed because `S`, a scope inside it, reached its D deadline | none |
| `FAILED`, no root cause otherwise | `R` failed | The recording does not say which failure came first. |
| `FAILED_WITHOUT_THROWING` | `R` finished, but `T` failed and `join()` did not throw | The failure shows only where the code checks the subtask. |
| `FAILED_THROW_UNKNOWN` | `T` failed in `R` | The recording does not say whether `join()` threw. |
| `TIMED_OUT` | `R` reached its D deadline | Still running at that point: `T`, `U`. |
| `CANCELLED` | `R` was cancelled | Its owner was interrupted. / It was closed before `join()`. |
| `CANCELLED_CAUSE_UNKNOWN` | Tasks of `R` were cancelled | The recording does not say why. A deadline on a `TracedScope` looks like this. |
| `UNFINISHED`, no close | `R` had not finished when the recording ended | none |
| `UNFINISHED`, closed | `R` closed, but the recording is missing the end of N tasks | none |

Then, whatever the verdict:
- for tasks cancelled, "N tasks were cancelled." (not under an
  answered `anySuccessfulOrThrow` root);
- for a root that succeeded over a nested failure, "N tasks failed on
  the way, in `S`, and the run went on.", counting `FAILED` steps with
  `afterCancel` false in scopes that were not answered;
- for `RunFacts.stuck`, "`T` kept running D after the cancel.", or
  "for at least D" when `stillRunning`.

**Steps:**

| Kind | Sentence |
| --- | --- |
| `OPENED` | `R` opens on thread X and forks N tasks. Its joiner is J. (and its deadline, when it has one) |
| `OPENED_NESTED` | `T` opens `S` and forks N tasks in it. / `S` opens inside `P`; the recording does not say which task opened it. |
| `FAILED` | `T` throws `E`: "message". |
| `FAILED`, `afterCancel` | `T` throws `E` after `S` was cancelled, so `S` ignores it. |
| `RETHROWN`, scope failed | `C` failed in `S`, so `join()` inside `T` throws and `T` fails too. |
| `RETHROWN`, scope timed out | `S` reached its deadline, so `join()` inside `T` throws and `T` fails too. |
| `CANCELLED`, by a failure | `T` failed, so the joiner of `S` cancels it. |
| `CANCELLED`, answered | `T` is the first to succeed. `S` needs one answer, so its joiner cancels the rest. |
| `CANCELLED`, by another success | After `T` returns, the joiner of `S` cancels it. |
| `CANCELLED`, by a fork that never started | The joiner of `S` cancels it while `T` is being forked, so `T` never starts. |
| `CANCELLED`, joiner, no task named | The joiner of `S` cancels it. The recording does not say after which task. |
| `CANCELLED`, `timeout` | `S` reaches its D deadline and is cancelled. |
| `CANCELLED`, `owner-interrupted` | `T`, which opened `S`, was interrupted, so `S` is cancelled too. / The owner of `S` was interrupted, so `S` is cancelled. |
| `CANCELLED`, `close` | `S` is closed before `join()`, which cancels it. |
| `CANCELLED`, a cause this version does not know | `S` is cancelled (the cause, as recorded). |
| `IGNORED_CANCEL` | `T` kept running D after `S` was cancelled, then returned (or stopped, or threw). / `T` was still running at least D after `S` was cancelled, when the recording ended. |
| `SET_TIME`, critical task | `T` finishes last, D after its fork. It sets how long `S` takes. |
| `SET_TIME`, otherwise | `T` returns, D after its fork. |
| `CLOSED` | `R` closes after D. Then, for the three failed verdicts only: `join()` threw. / `join()` did not throw. / The recording does not say whether `join()` threw. |

A `CANCELLED` step also says who was still running, from
`SlowCancel.note`, with how much longer each ran: five tasks at most,
then "and N more". When the scope's verdict is `FAILED`, it adds the
tasks that had already returned: "`T` had already returned; its
result is not used." That answers "How much work was wasted?".

- [ ] **Step 1: Write the failing tests**

One hand-built test per row of both tables, asserting the whole
sentence, plus those "Review Focus" gives this task, and:
- `answeredScopeIsToldAsASuccess`: one mirror failed, one answered,
  one was cancelled; neither "failed" nor "cancelled" is in the
  headline or the lede
- `nestedDeadlineAfterAFailedMirror`: the headline blames the
  deadline and does not name the mirror (#375)
- `sharedStringsAreEscaped`: names, exception types, messages, the
  joiner and an unknown cause, each holding `<b>&"`
- `everyRecordingHasWordsForEveryStep`: every fixture `.jfr`, every
  run and step, no empty sentence and no `null` in one

- [ ] **Step 2: Run them and see them fail**

Run: `mvn -pl scope-tracer-analyzer -am -Dtest=RunWordsTest -Dsurefire.failIfNoSpecifiedTests=false test`
Expected: FAIL.

- [ ] **Step 3: Implement `RunWords`**

Exhaustive switches over `RunVerdict` and `StepKind`, no `default`.
The nested deadline behind a failure is found by stepping down with
`RunFacts.explaining`, as `rootCause` does.

- [ ] **Step 4: Run the tests, then commit**

```bash
git commit -m "Word a run's headline and steps"
```

---

### Task 3: The cause diagram

**Files:**
- Create: `.../analyzer/CauseDiagram.java`
- Test: `.../analyzer/CauseDiagramTest.java`

**Interfaces:**
- Consumes: `Run`, `RunStory.Step`, `RunWords.label` and `tone`,
  `RunFacts`, `HtmlRenderer.cancelledBy`.
- Produces:
  - `static boolean CauseDiagram.render(StringBuilder sb, Run run,
    List<RunStory.Step> steps, RunWords words, SlowCancel.Context
    context)`: false when it drew a note instead.
  - `static final String STYLESHEET` and `static final String DEFS`:
    the arrowheads, written once per page in an `<svg>` of zero size.
    It must not be `display:none`, which stops markers working in some
    browsers.

**What it draws:**
- **Scopes** are dashed containers with the name and joiner, coloured
  by verdict. The root lays its tasks out left to right with child
  scopes below; each deeper level alternates.
- **Tasks** are boxes: `#N label` and a state: `success`, `success,
  finished last`, `failed`, `failed (root cause)`, `failed (rethrown)`,
  `cancelled ← #N`, `cancelled`, `ignored the cancel for D`, `never
  started`, `no end recorded`.
- **Arrows:** "opens" from a task to its scope, for every nested
  scope; "cancels" from `causeTaskId` to each task `cancelledBy` gives
  it; "join() throws" from a scope to its parent task, only for a
  `RETHROWN` step.
- **Numbers** on the arrow or box each step is about. Two never cover
  each other.
- Everything a step adds has `data-step="N"`. A box has
  `data-end-step`, the step by which its task has ended, so the script
  can show it as running before that.

**Large runs:**
- In a scope with more than 6 tasks, tasks with the same fork point
  and the same state, with no child scope and in no step, fold into
  one box, `label ×N`. It carries no ids.
- Above 40 boxes after folding, no diagram: one line says the run is
  too large to draw and points to the steps and the clock.

- [ ] **Step 1: Write the failing tests**

- `boxesSitInsideTheirScopeAndNeverOverlap`: rectangle checks on a
  three-level run
- `arrowsJoinTheRightBoxes`: same-named scopes and labels, told apart
  by id
- `noThrowArrowWhenUnknown`: a custom joiner at the root
- `noCancelArrowWithoutAttribution`
- `rootCauseBoxIsTheNestedTask`
- `everyStepHasOneNumber`, `numbersDoNotCoverEachOther`: on every
  fixture run it draws
- `everyBoxCarriesItsIds`, `aFoldedBoxCarriesNone`
- `equalForksFoldIntoOneBox`: 500 forks from one line, one failed:
  two boxes
- `tooManyBoxesDrawNoDiagram`: 41 different fork points
- `deepNestingDoesNotOverflow`: 10,000 nested scopes give the note
- `labelsAndTitlesAreEscaped`

- [ ] **Step 2: Run them and see them fail**
- [ ] **Step 3: Implement it**

Count boxes before laying out, so the layout may recurse: at most 40
levels. Sizes are constants, starting from the prototype's `DB`. Draw
at natural size inside a container that scrolls sideways, so the text
never shrinks.

- [ ] **Step 4: Look at it**

Draw `fail-fast`, `nested`, `ignores-interrupt`, `timeout` and
ORD-002 into a scratch page, in both themes. Put the screenshots on
the issue.

- [ ] **Step 5: Run the tests, then commit**

```bash
git commit -m "Draw a run's cause diagram"
```

---

### Task 4: The same run on a clock

**Files:**
- Create: `.../analyzer/RunTimeline.java`
- Test: `.../analyzer/RunTimelineTest.java`

**Interfaces:**
- Consumes: as task 3, and `HtmlRenderer.taskBarTitle`,
  `scopeBarTitle`, `cancelMarkerTitle`, `deadlineMarkerTitle`,
  `drawsDeadline`, `ReportFormat.niceTickIntervalNs`.
- Produces: `static void RunTimeline.render(StringBuilder sb, Run
  run, List<RunStory.Step> steps, RunWords words, SlowCancel.Context
  context)` and `static final String STYLESHEET`.

**What it draws:** one row per scope and per task, a task's child
scopes right under it, all on one axis by the tree view's rule (spec
§3, "Tree view"): from the earliest open or fork to the latest close,
cancel, fork or completion, with ticks as offsets from the root's
open. Each row has a label, a bar and a short note of how long it
took and what happened. Outcome fills, the critical outline and the
`cancel-marker` and `deadline-marker` lines are today's, titles
included. The part of a bar after its scope's cancel is hatched. Step
numbers sit at their time, and link to the step.

A task with no completion runs to the recording's end only where
`SlowCancel.note` says it was still running; otherwise it is today's
stub. Above 200 rows, the tree view's limit, the block starts closed.

- [ ] **Step 1: Write the failing tests**

- `everyRowIsOnTheOneAxis`
- `childScopesFollowTheTaskThatOpenedThem`
- `barTitlesAreTheExactNumbersTitles`
- `cancelAndDeadlineMarkersCoverTheirScopesRowsOnly`
- `theTimeAfterACancelIsHatched`
- `stillRunningIsALowerBound`
- `barsCarryTheirIds`
- `aRunOfZeroLengthHasNoNanWidth`
- `moreThan200RowsStartClosed`
- `labelsAndNotesAreEscaped`

- [ ] **Step 2: Run them and see them fail**
- [ ] **Step 3: Implement it**

`TreeView` goes away in phase 4, so move its `Axis` to a class both
use rather than calling into it.

- [ ] **Step 4: Run the tests, then commit**

```bash
git commit -m "Draw a run on one clock"
```

---

### Task 5: The page, its strip and its script

**Files:**
- Create: `.../analyzer/RunPage.java`
- Modify: `.../analyzer/ReportScript.java`, `ReportStyles.java`
- Test: `.../analyzer/RunPageTest.java`, `RunPageThemeTest.java`

**Interfaces:**
- Produces:
  - `static final int RunPage.MAX_RUNS = 12`
  - `static String RunPage.render(TraceModel model, List<Run> runs,
    Duration slowCancel)`, for 1 to `MAX_RUNS` runs. Not called by
    `HtmlRenderer` yet.
  - `ReportScript.RUN_SCRIPT`

**The page, from the top:**
1. The title and the recording notice, as today.
2. With 2 or more runs, today's summary line and a strip of links to
   `#run-1` ... `#run-N`, each with its name, verdict in words and in
   colour, and duration.
3. One `<article class="run" id="run-N">` per run, in the model's
   order: headline, lede, diagram beside the steps, clock, exact
   numbers. All are in the page; all but one have `hidden`.
4. With repeated scopes, today's section inside a closed `<details>`.
   The overview takes it in phase 4; until then its numbers have to
   stay reachable here.
5. "Export JSON" and the `trace-data` element, as today.

The run shown first is the first whose verdict is not `SUCCEEDED`,
or the first run.

**Exact numbers** is a closed `<details>` per run. For each scope it
holds the heading, metadata line and task table from
`ClassicReport.scopeHeader` and `taskTable`, with today's markup. The
agent's integration tests and the gallery's `ReportRows` read that
markup, and it keeps every number today's report shows.

**The script** toggles classes and `hidden`, nothing else:
- the run in the address (`#run-N`), at load and on `hashchange`; an
  unknown one shows the first run by the rule above;
- "Back", "Next" and "Show all" per run, and a click on a step or a
  number, which show the diagram as of that step;
- a click or Enter on a box or a bar opens the exact numbers and
  marks the task's row. The IDE's click handler runs as well and
  still jumps to source. A box must not be a link or a button
  element: `TaskClick` skips those, so it gets `role="button"` and
  `tabindex="0"`;
- "Export JSON", as today.

Steps are an `<ol>`; each step's number is a `<button>`. Past 100
steps the rest are in a closed `<details>`.

- [ ] **Step 1: Write the failing tests**

- `oneRunHasNoStrip`, `severalRunsHaveAStripInOrder`
- `theFirstRunThatDidNotSucceedIsShown`, `theFirstRunWhenAllSucceeded`
- `everyNumberOfTodaysReportIsInThePage`: for each fixture with at
  most 12 runs, every table row and metadata line of `ClassicReport`
  is in the page
- `repeatedScopesStayReachable`
- `theRecordingNoticeIsShown`
- `thePolicyHoldsTheRunScriptsHash`, `noInlineHandlers`
- `onlyTasksCarryBothIds`
- `everythingFromTheRecordingIsEscaped`: a model with markup in every
  string field
- `aHundredStepsThenDetails`
- `RunPageThemeTest`: the checks of `HtmlRendererThemeTest` for this
  page, new colours included. "Ignored the cancel" needs a new
  palette colour, `--ignored-text`, at 4.5:1 in both themes

- [ ] **Step 2: Run them and see them fail**
- [ ] **Step 3: Implement it**
- [ ] **Step 4: Look at it**

Render the gallery's scenarios and the order-processing demo. Check
both themes, a 400-pixel-wide window and the keyboard alone. Put
screenshots on the issue.

- [ ] **Step 5: Run `mvn -q verify`, then commit**

```bash
git commit -m "Put the run view together as a page"
```

---

### Task 6: Make it the report

The only task here that changes what users see.

**Files:**
- Modify: `.../analyzer/HtmlRenderer.java`
- Modify: `scope-tracer-demos/.../ReportSkeleton.java`,
  `GalleryCatalog.java`, `GalleryTest.java`, `ReportSkeletonTest.java`
- Regenerate: `docs/gallery/`, `docs/example/`,
  `docs/img/readme-report.png` and `.source`
- Modify: `docs/index.html`
- Modify: `scope-tracer-plugin/model/src/test/resources/timeline-click/harness.js`,
  `TimelineClickBrowserTest.java`
- Create: `RunPageBrowserTest.java`, beside it
- Docs: `_docs/spec.md`, `_docs/decisions.md`, `README.md`,
  `CHANGELOG.md`

**Interfaces:**
- `HtmlRenderer.render` uses `RunPage` when the recording has 1 to 12
  runs and no more scopes than `maxScopes`. Everything else keeps
  today's page until phase 4: more than 12 runs, a condensed report,
  and an empty recording.

- [ ] **Step 1: Write the failing tests**

- `HtmlRendererPageChoiceTest`: 0, 1, 12 and 13 runs, and 1 run with
  more scopes than the limit
- `RunPageBrowserTest`, on the example report with its policy left
  in: `#run-1` in the address shows run 1 and hides the others. This
  is the check that the script runs under its own hash. With the
  policy stripped, as `TimelineClickBrowserTest` does: "Next" twice
  shows two steps, and Enter on a box marks its row
- `TimelineClickBrowserTest`: its selectors move to the box, the bar
  and the exact-numbers row; every scenario stays
- `GalleryTest`: the landing page's test becomes "the example report
  opens on ORD-002, which has a cancelled sibling"

- [ ] **Step 2: Switch `HtmlRenderer` over**

The agent's integration tests must pass unchanged. They look for
rows, `(timed out)` and `cancelled ← #N`. If one fails, the page has
lost something.

- [ ] **Step 3: Teach `ReportSkeleton` the new page**

Two correct recordings must still compare equal:
- steps that can swap between recordings are sorted within a run, as
  sibling child scopes are today;
- where `noteMayMove` is set, "finishes last" and the lede that
  repeats it lose their task, as the critical-path note does;
- how long each task ran on after a cancel is a duration, which is
  dropped already.

Run `GalleryMain --check` 20 times. Every run must pass: CI runs it on
every pull request, so a flake here blocks everyone.

- [ ] **Step 4: Regenerate what is published**

Run `GalleryMain`, then `.github/scripts/readme-image.sh`. The
landing page's frame drops `#scope-2`, and the scroll workaround that
existed for it, because the report now opens on the declined order.
Rewrite the gallery's "look for" texts: they describe gold outlines
and sections. The example report is 142 KB of its 160 KB budget
today. If it no longer fits, make the page smaller; do not raise the
budget without asking.

- [ ] **Step 5: Update the documents**

- Spec §3 "Analyzer": the run view's rules, and which recordings
  still get the page described there today.
- `decisions.md`: the move to the run view and the calls below.
- README: the report section and its image. `CHANGELOG.md`
  `[Unreleased]` "Changed".

- [ ] **Step 6: Run every build**

`mvn -q verify`, `cd scope-tracer-plugin && ./gradlew build` (with
Chrome, so the browser tests are not skipped), `GalleryMain --check`
and `readme-image.sh --check`.

- [ ] **Step 7: Ask the maintainer to try it in the IDE**

`./gradlew runIde`, which the maintainer runs: open a recording, step
through a run, click a box and land on its source, switch the theme.

- [ ] **Step 8: Commit**

```bash
git commit -m "Open small recordings on the run view"
```

---

## Calls made in writing this down

Made by the writer, not the maintainer; open to correction:

- **Two pages for a while.** Between phases 3 and 4, recordings with
  more than 12 runs keep today's page.
- **No "Play" button and no drag to zoom**, which the prototype has.
  The design's script only toggles classes. Zooming means redrawing
  in the browser.
- **Equal forks fold into one box, and above 40 boxes there is no
  diagram.** The design has no rule for a scope with hundreds of
  forks.
- **The filter bar goes** for up to 12 runs; the strip does its job.
- **Runs are addressed by position** (`#run-3`), not by scope id,
  which changes with every recording.
- **"How much work was wasted" is told in words**, in the cancel
  step, without a total.

## After this plan

Phase 4 (the overview, and the end of `ClassicReport`, `TreeView` and
`CondensedReport`) gets its own plan once this one has landed. The
tests of today's page go with that page, so that plan has to say how
the test count holds.
