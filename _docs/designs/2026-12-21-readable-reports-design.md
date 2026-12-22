# Reports that answer questions - design

Status: approved by the maintainer, 2026-12-21. Feeds the
PM, who turns the phases below into groomed issues in milestone M6.

## Why

Today's HTML report takes too long to understand. A headless review
of the demo and gallery reports found the same problems each time:

- It never says what happened in plain words. The reader has to
  rebuild the story from bars, tables and colours.
- Each task is drawn up to three times, on different scales (the
  overview, the per-scope Gantt and the tree view).
- A task that ignored a cancel shows as a green "success" bar.
- The red wrapper task looks like the cause. The real root cause is
  in a nested scope.
- Default task names (`Class#method:line`) are hard to read.
- A recording with many runs opens on percentile tables. Above
  2,000 scopes the report is condensed and keeps mostly failures,
  so `anySuccessful` runs (cancelled on purpose) crowd out the real
  problems.

Spec §1 says the reader needs to see "why a scope took as long as it
did, or why a task they expected to finish was cancelled". M6,
"Answers, not just pictures", says the report should name what went
wrong: a task that ignored cancellation, a timeout, the task that
dominates across many requests. This design does that for the HTML
report and for the IntelliJ plugin.

## What the reader gets

The report answers six questions. The first three are always on the
first screen; the rest are one click away.

1. What sets the time? Which task finished last, and through which
   nested scope, in one run and across many.
2. Did cancelling work? Which tasks kept running after their scope
   was cancelled, and for how long.
3. What shape is the code? Which task opens which scope, with which
   joiner.
4. Did the joiner do what was meant? A deadline that fires, a
   failure that `allUntil` swallowed, `anySuccessful` cancelling the
   losers on purpose.
5. How much work was wasted? Results thrown away after a failure.
6. Across many runs: what is usual, and which runs went differently.

## Prototypes

Throwaway spikes, built from real recordings of the demos and the
gallery, kept in `2026-12-21-readable-reports/` next to this file
(its `README.md` says what each file is):

- `prototype/index.html` - one self-contained page to open in a
  browser: twelve small recordings and one large one (400 orders,
  1,496 root scopes, 2,292 scopes in all). Variant D is the run view
  this design adopts. The large case opens on the overview.
- `prototype/template.html` and `prototype/overview.js` - the page's
  source. They are a reference for layout and wording, not code to
  port: the rules here are what counts.
- `Workload.java` - the workload that made the large recording, with
  the command that records it in the README; phase 4 adds a
  deterministic equivalent to the demos (see "Phases").

## Goals

- **Run view.** For one run (a root scope with everything under it):
  - a headline sentence: what happened, and why;
  - numbered steps in plain words, in time order;
  - a cause diagram: tasks as boxes inside their scope, scopes as
    dashed containers, arrows for "opens", "cancels" and
    "join() throws", numbered to match the steps;
  - the same run on a clock: one timeline, below the diagram.
- **Overview.** For a recording with many runs, one section per kind
  of run:
  - a duration histogram, coloured by outcome;
  - the shape every run of that kind shares, as one cause diagram,
    with how often each task sets the time, fails or ignores a
    cancel;
  - short answers to "What sets the time?" and "Did cancelling
    work?";
  - "Runs that went differently": failures grouped by cause, tasks
    that ignored a cancel, deadlines hit, hidden failures,
    unfinished runs, the slowest runs. Each row lists its runs, and
    each run opens in the run view.
- **The plugin shows both.** Its Timeline view already embeds the
  analyzer's HTML page, so it gets the run view and the overview from
  the page. Its native Swing side gets a "What to look at" list built
  from the JSON. The list works without JCEF and jumps to source.
- **Large recordings work.** The overview is computed over every
  scope, condensed or not.

## Non-goals

- No new JFR event or field. Everything here is computed from what
  recordings already hold, so recordings from every released version
  get the new report.
- No source code in the report. Task labels stay as the recording
  names them. The plugin can jump to source; the HTML cannot show it.
- No comparison between two recordings, and no regression tracking.
- No diagrams drawn natively in Swing. The plugin shows the page.
- No change to the agent, `TracedScope` or the CLI's options, except
  the slow-cancel default below.

## Slow-cancel default: 100 ms

Decided by the maintainer on 2026-12-21. The threshold past which a
task that kept running after its cancel is called out (#251) drops
from one second to 100 ms: the default of `--slow-cancel`, of
`HtmlRenderer.render(model)` and of the agent's at-exit report. At one
second, the spike's stuck warehouse call (235 ms and 305 ms after the
cancel) was not flagged at all. `--slow-cancel` still sets any other
value. This changes an existing rule: the spec's "Slow cancel" text,
the CLI usage, the tests that assume one second, and a `decisions.md`
entry, in phase 1.

## Anti-goals

The work has failed, even if it runs, if:

- the report says something the recording does not support. Every
  sentence must follow from the data by a rule in the spec. When the
  data cannot tell (no cancel event, a dropped completion), it says
  so instead of guessing;
- `anySuccessful` losers, cancelled by design, are reported as a
  problem;
- a wrapper task is named as the root cause;
- any number today's report shows becomes unreachable. Every exact
  number stays one click away;
- the plugin's clicks break: bars and boxes keep `data-scope-id` and
  `data-task-id`;
- the page needs the network, or a second script that breaks the CSP
  hash rule (#277).

## Constraints

From `AGENTS.md` and the spec, and binding:

- A change to `TraceModelJson`'s output changes the plugin's `:model`
  parser, the golden files in
  `scope-tracer-analyzer/src/test/resources/contract/` and both
  contract tests in the same issue.
- The plugin never loads analyzer classes. It reads JSON from a
  subprocess.
- JSON keys are added, never renamed or removed. A new key is always
  written, in a fixed place, and a reader of an older JSON treats it
  as absent.
- The page has one script, and its hash is in the CSP. Interactivity
  (stepping, opening a run, going back) lives in that script.
- Escaping (#265, #277) applies to every string from the recording,
  in every new place it is written.
- Both themes, and text at WCAG AA, as today (#191).
- `mvn -q verify` stays green. `GalleryMain --check` is regenerated
  with the change that alters the gallery's reports.

## Approaches

Considered:

1. **The analyzer works out the answers (chosen).** The analyzer
   computes, in Java, the kinds of run, their shapes, the findings and
   each run's steps. It writes the findings and kinds into the JSON
   and draws the HTML from the same objects. One implementation,
   tested with JUnit, used by both outputs. It covers recordings above
   the condensing limit, because the analyzer sees every scope before
   condensing. Cost: the largest option, and the JSON contract grows.
2. **The page's script works it all out**, as the spike did. Cheapest,
   and the JSON doesn't change. Rejected because the condensed report
   has no `trace-data`, so the overview could not be computed for
   exactly the recordings it exists for, and because the logic would
   be JavaScript that `mvn verify` never runs. Users without JCEF
   would get nothing.
3. **The plugin draws the diagrams in Swing.** Rejected: two renderers
   that must agree, when the plugin already embeds the page.

The maintainer picked approach 1 on 2026-12-21. The maintainer also
decided that the plugin shows the new views too.

## Design

### Words used here

- **Run:** a root scope and every scope under it.
- **Kind:** runs whose root scopes share a group key, the key
  `ScopeGrouping.groupKey` gives today (the name without a trailing
  `-digits`).
- **Fork point:** one place in the code that forks a task. Its key is
  the task key `RepeatedScopeStats` uses today (`site:`, then `name:`,
  then `unnamed`).
- **Setter:** the task that set a scope's time. In a scope where every
  task succeeded and nothing was cancelled, the critical-path task. In
  a scope that succeeded because its joiner cancelled it after a
  success (an `anySuccessful` winner, even after other tasks failed;
  a quorum), the cancelling task by #252's attribution. Every other
  scope has no setter task, and the answer says what ended it
  instead: the deadline (timed out), the failure (failed), its owner
  (`owner-interrupted`, `close`), or "the recording does not say"
  (a cancel #252 cannot attribute). These are counted per kind as
  "ended by" shares, next to the setter shares.
- **Setter chain:** the setter, then the setter of the last scope it
  opened, and so on down. Its last task is the **deepest setter**.
- **Stuck task:** a task that kept running after its scope was
  cancelled for longer than the slow-cancel threshold (#251), and
  none of whose own child scopes holds a stuck task. A parent that
  waits on a stuck child is not itself stuck.
- **Root cause:** the first task to fail in the run that did not fail
  because a scope it opened failed.
- **Did `join()` throw?** No event says so. The rule, in order:
  1. A JDK joiner named in the recording decides it:
     `awaitAllSuccessfulOrThrow` and `anySuccessfulOrThrow` (when no
     task succeeded) throw on failure; `awaitAll` and `allUntil` do
     not.
  2. Otherwise, for a nested scope, the structure decides: the scope
     threw when its parent task failed after the scope closed with a
     failed task in it; it did not when the parent task succeeded.
  3. Otherwise (a custom or unnamed joiner on a root scope, or a
     parent task with no completion) the answer is unknown. The
     verdict is then "a task failed; the recording does not say
     whether `join()` threw", and no "join() throws" arrow is drawn.
  `RunVerdict` has this unknown case. The same rule decides
  "rethrown" steps, `HiddenFailure` and `FailedButAnswered`.

### The analyzer's new model

A new package, for example `analyzer.findings`, of records with no
rendering in them:

- `RunStory.of(root, slowCancel)` - the steps of one run, in time
  order. Each step has a time, a kind (opened, opened-nested,
  failed, rethrown, cancelled, ignored-cancel, set-time, closed) and
  the scope and task ids it is about. No sentences: the renderer words
  them, as the plugin words `missing` today.
- `RunVerdict` - succeeded, failed, failed without throwing (a joiner
  that does not throw on failure), timed out, cancelled, cancel
  cause unknown, unfinished. One rule set, used by the story, the
  overview and the JSON.
- `KindSummary.of(runs, slowCancel)` - for one kind: run count,
  verdict counts, duration percentiles, the merged shape (scopes by
  kind, tasks by fork point, with per-fork-point counts: runs, usual
  duration, root-cause failures, cancelled, times it was the setter,
  times stuck), setter shares at the top and deepest levels, the
  slowest runs and their deepest setters, and the findings below.
- `Finding` - sealed, one record per type. Each names the kind, the
  runs it covers (root scope ids), and its own facts:
  - `FailedSameWay`: the root cause's fork point, exception type and
    message with digits normalised;
  - `IgnoredCancel`: the stuck fork point, and the time after cancel
    in each run;
  - `HitDeadline`: the timeout, the count, and the fork point most
    often still running at the deadline;
  - `HiddenFailure`: a failed task in a scope whose joiner did not
    throw;
  - `Unfinished`;
  - `Slowest`: the runs above the kind's p95 (only with 20 or more
    runs), and their most common deepest setter;
  - `FailedButAnswered`: `anySuccessful` runs where a task failed and
    another answered. Information, not a problem.
- `RecordingSummary` - the kinds, ordered by what needs attention
  (failures, stuck tasks, deadlines and hidden failures before
  slowness), then by run count.

All of it uses the rules the spec already has for critical path,
cancel attribution (#252, `cancelThreadId`), never-started forks
(#248, #260) and slow cancel (#251). The spike approximated
attribution from timestamps. The analyzer must not.

### JSON

After `recordingEnd`, a new key `kinds`, always written: one object
per `KindSummary` in `RecordingSummary` order, `[]` for an empty
recording. Each holds the key, counts, percentiles, the shape and the
findings, as structured values (ids, counts, nanoseconds, call sites),
never sentences. The exact layout is the builder's, within the rules
in "Constraints". Run steps are not in the JSON: the plugin shows
them through the page. `repeatedScopes` stays as it is.

### The HTML report

The page is redrawn around the two views. Today's per-scope tables,
Gantt charts and tree view are replaced, and their numbers move into
an "Exact numbers" block in the run view, collapsed by default.

- **One run** in the recording: the page is its run view.
- **2 to 12 runs:** a strip of the runs at the top, coloured by
  verdict, then the run view of the first run that did not succeed
  (the first run when all did).
- **More than 12 runs:** the overview. A run opens in the run view,
  with a bar to go back and to step through the other runs of the
  same finding. Below the condensing limit every run can be opened:
  from a finding row, from a histogram bin, or from a list of all
  runs of the kind, collapsed under its section. How runs are kept in
  the page (drawn up front or drawn by the script from embedded data)
  is the builder's call; the page size at the limit should stay near
  today's.
- **Repeated scopes (#67)** move into the overview: each kind's
  "Exact numbers" block holds today's table for it (per fork point
  p50/p95/p99/max, critical share, `parent › child` keys), from
  `RepeatedScopeStats` as now. `KindSummary` does not repeat those
  percentiles.

The cause diagram's layout is the spike's: the root scope lays its
tasks out left to right with child scopes below, and each deeper
level alternates direction. The renderer draws the SVG on the server,
like `TreeView` today. The script only toggles classes and swaps
which run is shown.

Wording follows the spike's: plain sentences, the task's label in
monospace, "finished last" rather than "critical path", "kept running
after the cancel" rather than "slow cancel". Each kind of step and
finding has one sentence template, in one place.

**Above the condensing limit** (`--max-scopes`, 2,000 by default) the
overview is computed over every scope as usual. The page embeds at
least as many runs as today's condensed page draws (up to 200 that
went differently, then the 100 slowest), but chosen by finding, not
by outcome: runs in finding rows first, shared fairly across rows and
kinds, so `anySuccessful` runs cancelled on purpose no longer crowd
out real problems. Runs not embedded stay listed by name, with a note
that `--max-scopes=unlimited` includes them. This replaces today's
condensed selection (#117).

### The plugin

- The Timeline view shows the new page unchanged. Task clicks keep
  working because bars and boxes keep their ids.
- A new "What to look at" list, built from `kinds`. It goes above
  the Tasks table, or replaces "Repeated scopes" when there is
  nothing to look at; placement is the builder's call. One row per
  finding, in the JSON's order, worded by the plugin. Double-click
  jumps to the fork point's source, as the Tasks table does. With
  JCEF, it also opens the finding's first run in the Timeline.

### Tests

- Unit tests for every rule in "Words used here" and every `Finding`
  type, on hand-built models and on the fixture recordings.
- A new fixture recording with many runs of several kinds: a stuck
  task, a deadline, `anySuccessful` with failing mirrors, failures in
  a nested scope. It is the spike's workload, recorded once and
  committed like the existing fixtures.
- Goldens updated, the plugin's parser and `AnalyzerJsonContractTest`
  extended in the same issue.
- HTML tests rewritten for the new page. They keep the checks for
  escaping, the CSP, themes and task ids.

## Phases

Each phase is one or more issues, groomed by the PM, in M6, in this
order:

1. **Model.** The slow-cancel default lowered to 100 ms (its own
   issue, first, since it changes today's report too). Then
   `RunVerdict`, `RunStory`, `KindSummary`, `Finding`,
   `RecordingSummary`, with tests and the new fixture recording.
   The analyzer's output does not change.
2. **JSON and plugin parser.** `kinds` in `TraceModelJson`, goldens,
   the `:model` parser and both contract tests.
3. **Run view in the HTML report**, for recordings of up to 12 runs.
4. **Overview in the HTML report**, and the condensed page replaced.
   A demo like the spike's workload is added to `scope-tracer-demos`.
5. **Plugin "What to look at" list.**
6. **Docs.** The spec's HTML-report section rewritten as each phase
   lands, `docs/jfr-events.md` untouched (no event changes), README
   screenshot, gallery and example report regenerated, a
   `decisions.md` entry for the move to the run view and overview.

Phases 3 and 4 change the gallery's committed reports. They
regenerate them in the same change.

## Calls made in writing this down

Made by the writer, not the maintainer; open to correction:

- Variant D is the run view, because the overview's "open a run" was
  built on it and its cause diagram is the picture the maintainer
  pointed to.
- The run strip is used up to 12 runs and the overview above that,
  following the spike.
- Run steps are not in the JSON. The plugin shows them through the
  page.
- Above the condensing limit, the page keeps today's 200 + 100
  budget of runs, chosen by finding.
- When `join()` threw is decided by the JDK joiner's name, then by
  the nested structure, else reported as unknown.
- Scopes with no setter task are counted by what ended them.
- Every run can be opened from the overview below the limit, and the
  repeated-scopes table moves into each kind's exact numbers.
- The design lives in `_docs/designs/`, not `docs/`, because `docs/`
  is published by GitHub Pages.

## Left to the builder

- Package and class names, and the exact JSON layout of `kinds`.
- Colours and spacing within the existing palette and themes.
- Where the "What to look at" list sits in the plugin's tool window.
- Keyboard handling for stepping through the run view, as long as
  every control is reachable by keyboard.
