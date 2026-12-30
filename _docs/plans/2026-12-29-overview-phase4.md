# Overview in the HTML report (phase 4) Implementation Plan

**Goal:** A report of a recording with more than 12 runs opens on an
overview: which kinds of run there are, how long each usually takes,
what sets its time, and which runs went differently. Every run listed
opens in the run view. Then today's page, the list of scopes, goes.

**Architecture:** As in phase 3, Java draws everything and the page's
one script only shows and hides. The new parts are built beside
today's page and take over in task 6, so nothing a user sees changes
before that, except the smaller drawings of task 1. Package-private
classes in `com.ionutbanu.scopetracer.analyzer`, all reading
`RecordingSummary`, `KindSummary` and `Finding` from phase 1.

**Tech Stack:** Java 27 with `--enable-preview`, inline SVG and CSS,
JUnit 5, AssertJ, headless Chrome through the harness of
`RunPageBrowserTest`. No new dependency.

**Spec:** `_docs/designs/2026-12-21-readable-reports-design.md`, "The
HTML report", read with `_docs/spec.md` §3 "Analyzer". The first case
of the prototype (`prototype/index.html`, "A busy recording") is the
reference for layout and wording. It is not code to port.

## What it depends on

- **#399 (PR 421), merged on 2026-12-30.** The words for a `join()` that threw, and
  deadlines of `TracedScope`, come from it.
- Everything else is merged: phase 1, `RunPage` and its parts.

## Measured before writing this

On `main` with #399, JDK 27, the design's `Workload.java` under the
agent, in this repository's cloud container:

| Recording | Today's page | Every run as a run view |
| --- | --- | --- |
| 158 runs, 238 scopes | 1.4 MB | 2.3 MB |
| 1,100 runs, 1,700 scopes | 10.1 MB | 16.4 MB (1.2 MB gzipped) |
| 1,474 runs, 2,270 scopes, condensed | 3.0 MB | not drawn whole |

- The 16.4 MB page loads in 2.4 s in headless Chrome, today's 10.1 MB
  in 1.5 s. Showing another run takes under 0.1 s in both.
- Diagrams and clocks are 10 of the 16.4 MB. Task 1 takes 7 to 9%
  off such a page.
- `RecordingSummary.of` over 102,000 scopes takes 0.7 to 1.6 s, so an
  overview of a recording above the limit is affordable at exit.

So every run is drawn up front, as phase 3 does, and hidden until it
is opened. Drawing runs in the browser from data would be smaller, but
puts the drawing rules into JavaScript that no unit test runs.

## Global Constraints

- Everything under "Global Constraints" in the phase 3 plan.
- Each task is one GitHub issue in milestone M6, `kind: feature`,
  `area: analyzer`, groomed by the PM.
- The overview states only what `KindSummary`, `Finding` and
  `RunFacts` answer. A number or a cause they do not give is not
  worked out in a renderer.
- Shares are said with their base ("in 79% of the runs that
  succeeded"), and under 20 runs as counts, not percentages.
- Boxes of a shape and bars of a histogram stand for many tasks, so
  they carry neither `data-scope-id` nor `data-task-id` (#190).
- The page works without its script: the overview is all there, and
  `#run-N` shows run N by CSS (`:target`).
- An overview's size, apart from its runs, depends on the number of
  kinds, fork points and findings, never on the number of runs; run
  lists are the exception, and are capped (task 5).

## Review Focus

Inputs that would most likely mislead a reader, each with a test:

1. A kind where every run is cancelled on purpose
   (`anySuccessfulOrThrow`): "nothing unusual", not "400 cancelled".
2. A kind with one run, and a recording of 500 kinds with one run
   each (names without a trailing number): no percentiles of one, and
   a page that is still a list one can read.
3. A shape no single run has: tasks that only some runs fork. The
   words say "in N runs", never "every run has this shape".
4. A recording of an old version without cancel events or joiners.
5. Runs above the limit that are listed but not in the page: no link
   that leads nowhere.
6. A run in two findings: "Next" in the run bar goes through the runs
   of the finding it was opened from.

---

### Task 1: Smaller drawings (done, #422)

**Files:** `SvgText`, `CauseDiagram`, `RunTimeline`, their tests;
regenerated gallery.

The text sizes, anchors and corner radii of the diagram and the clock
moved from every element into rules per class. The picture did not
change by a pixel. The order-processing example got 9% smaller, not
the 10% first written here; #422 and `decisions.md` say why the bars'
fills stay in the markup.

---

### Task 2: The words of the overview

**Files:** Create `OverviewWords.java`, `CancelFacts.java` and tests.

**Interfaces:**
- `CancelFacts.of(KindSummary kind, SlowCancel.Context context)`: the
  runs with a cancel, by cause; and, for tasks that ended after their
  scope's cancel and were not stuck, the 95th percentile and the
  maximum of the time they took to stop. This is the one answer phase
  1 does not have. It is not in the JSON.
- `OverviewWords(RecordingSummary summary, SlowCancel.Context
  context)`, all escaped HTML, all templates in this class:
  - `headline()`: "1,496 runs of 4 kinds, recorded over 21.87s"
  - `lede()`: "Worth a look: ..." with at most four problem findings,
    or "Every run finished normally."
  - `standsOut(KindSummary)`: the flags of the index table
  - `summary(KindSummary)`: runs by verdict, usual, 95% and slowest
  - `whatSetsTheTime(KindSummary)`, `didCancellingWork(KindSummary)`
  - `finding(Finding)`: one sentence for each of the seven types

Sentences follow the prototype's. "Usually" is the median. The causes
of a cancel use the words of `RunWords`.

- [ ] Tests first: one for every finding type with every optional part
  present and missing; every verdict; a kind of 1, 19 and 20 runs; the
  first, second and fourth input of "Review Focus"; escaping; every
  fixture recording gives no empty sentence and no `null`
- [ ] Commit: "Word the overview"

---

### Task 3: The shape of a kind

**Files:** Create `ShapeDiagram.java` and its test; `CauseDiagram`
gives its layout away to both.

`static boolean ShapeDiagram.render(StringBuilder sb, KindSummary
kind, OverviewWords words)`: one drawing of `KindSummary.shape`, laid
out like the cause diagram. A box is a fork point: its label, its
usual time, and at most two of: throws in N%, ignored a cancel N
times, finishes last (or answers first) in N%, cancelled in N%. Arrows
say how often a nested `join()` threw. Colour marks a fork point that
throws, ignored a cancel, or most often finishes last.

Above 40 boxes or 40 scopes, a line says so instead, as in phase 3.

- [ ] Move the layout out of `CauseDiagram` first, with its tests
  untouched and its output byte for byte the same
- [ ] Tests first: the counts of the `v0.8.0-findings` fixture's four
  kinds; the third input of "Review Focus"; no box or label overlaps
  or leaves its frame; both themes
- [ ] Commit: "Draw the shape a kind of run shares"

---

### Task 4: How long the runs took

**Files:** Create `DurationHistogram.java` and its test.

`static void DurationHistogram.render(StringBuilder sb, KindSummary
kind, ToIntFunction<Run> number)`: at most 60 bars over the durations
of the closed runs, coloured by outcome (did not succeed, ignored a
cancel, succeeded), with lines at the median and the 95th percentile,
on the round ticks of `TimeAxis`. A bar is a link to its slowest run
in the page, and lists its runs for the run bar.

- Heights are linear. The prototype used square roots, which make 1
  run look like a tenth of 100; instead a bar is at least 3 pixels
  high, and its title has the count.
- Under 5 closed runs there is no histogram.
- Run durations of one kind can span a wide range. When the slowest
  run is over 10 times the 95th percentile, the axis ends there and
  the last bar holds the rest and says so.

- [ ] Tests first: bars add up to the closed runs; equal durations;
  one outlier; the last bar's words; both themes
- [ ] Commit: "Draw how long the runs of a kind took"

---

### Task 5: The page

**Files:** Create `OverviewPage.java`, `RunSelection.java` and tests;
`RunPage` gives its article away to both; `ReportScript`,
`ReportStyles`.

**Interfaces:**
- `static String OverviewPage.render(TraceModel model, List<Run> runs,
  Duration slowCancel, int maxScopes)`. Nothing calls it yet.
- `RunSelection.of(RecordingSummary summary, int maxScopes)`: which
  runs the page holds.

**The page, top to bottom:** headline, lede, recording notice, a table
of the kinds (runs, usually, 95%, what stands out), then a section per
kind: summary, histogram, shape beside the two answers, "Runs that
went differently", "All runs" (closed), and "Exact numbers" (closed)
with the table of `RepeatedScopeStats` for the scopes of this kind.

- **Runs in a list** are links with number and duration. A finding
  shows 14, the rest behind "N more". "All runs" shows them in rows by
  time, all of them.
- **A run open** replaces the overview: a bar with "All runs", the
  finding or bar it was opened from, "3 of 49", "Previous run" and
  "Next run"; below it the article of phase 3. The browser's Back goes
  to the overview, where the reader was.
- **More than 30 kinds:** sections of kinds with no problem finding
  start closed.
- **Search:** one field above the table filters kinds and "All runs"
  by name. Of what today's filter bar does, this is what the overview
  does not answer.
- **Above the limit:** the overview counts every scope. The page holds
  at most 200 runs from problem findings, taken in turn from each
  finding so that one large finding does not crowd out the others,
  then the 100 slowest. Runs it does not hold are plain text, and the
  notice says how to get them (`--max-scopes=unlimited`).

- [ ] Tests first: `OverviewPageTest`, `RunSelectionTest`, and a
  browser test for opening a run from a finding, a bar and "All runs",
  "Next run" within a finding, Back, a link to `#run-N`, search, the
  keyboard alone, and no script
- [ ] No horizontal scroll at 400 px; screenshots in both themes at
  1200 and 400 px for the maintainer
- [ ] The page of the 1,700-scope recording above loads in under 3 s,
  and is under 15.5 MB
- [ ] Commit: "Add the overview page"

A sample goes to the maintainer before task 6, as in phase 3.

---

### Task 6: Make it the report

**Files:** `HtmlRenderer` and its page-choice test; agent ITs; the
plugin's `TimelineClickBrowserTest`; a demo; docs.

| Recording | Page |
| --- | --- |
| no scopes | today's line that there is nothing to show |
| 1 to 12 runs, whatever the limit | run view |
| more than 12 runs | overview |

- **The limit no longer applies to 12 runs or fewer.** Today's
  condensed page draws up to 300 runs whole, so for 12 it leaves
  nothing out; it only looks different.
- Scopes in no run (a hand-built model only) are counted in a notice.
- `#repeated-scopes` leads to the first kind's exact numbers.
- Fix #404 first or in this change: the page of a large recording now
  goes through `KindSummary` where the condensed one did not.
- Add a repeatable demo of many runs to `scope-tracer-demos`, with a
  failing check, a task that ignores the cancel, a deadline and an
  `anySuccessfulOrThrow` race. Delays are fixed, not random.
- The gallery does not get a report of it: about 40 runs are 500 KB,
  over the 220 KB limit. See "Open question".
- Spec, `decisions.md`, README, CONTRIBUTING, CHANGELOG, the landing
  page's list of what one gets.

- [ ] Tests first; agent ITs pass with their assertions unchanged
- [ ] The agent's report at exit for 100,000 scopes takes no more than
  3 s longer than today's
- [ ] All builds, and the maintainer tries it with `./gradlew runIde`
- [ ] Commit: "Open large recordings on the overview"

---

### Task 7: Remove the list of scopes

**Files:** Delete `ClassicReport`, `CondensedReport`, `TreeView`, and
their styles and script. The scope heading and the task table, which
the run view uses, move to `ScopeTables`.

About 430 test methods are in classes that call the old page. Most check a
rule that still exists (escaping, themes, the policy, joiners, cancel
causes, missing events, task tables), and are pointed at the page that
has it now. Some check only what goes: the tree view (36), the
condensed selection (16), the filter bar, the overview timeline.

- [ ] The issue lists every test method removed and why, and what
  checks its rule now
- [ ] No reader sees a difference: every fixture renders byte for byte
  as before this task
- [ ] Commit: "Remove the list of scopes"

---

## Decided by the maintainer

- 2026-12-30: build this plan, and the test count may go down in task
  7, for that one issue, with every removed test listed in it.
  `_docs/process.md` keeps its rule for everything else.

## Open question for the maintainer

- **An overview in the gallery.** It is the page a service's
  recording gives, and the gallery would not show it. Proposed: ask
  for a limit of its own once task 5 has a sample to look at.

## Calls made in writing this down

Made by the writer, not the maintainer; open to correction:

- **Every run is drawn up front.** The page of a large recording gets
  about 40% bigger than today's: about 17 MB instead of 12 at the
  limit of 2,000 scopes. `--max-scopes=unlimited` grows in the same
  way: the README's 143 MB for 30,000 scopes becomes about 200 MB.
- **The outcome filters, the legend, the recording overview timeline
  and the tree view go for good.** Findings answer "which failed", the
  clock shows nesting on one axis. Search by name stays.
- **Exact numbers per kind** are computed from that kind's runs, so a
  nested scope used by two kinds appears in both, each with its own
  numbers. The JSON's `repeatedScopes` does not change.
- **Heights of the histogram are linear**, unlike the prototype's.
- **Nothing new in the JSON.** How fast cancelled tasks stopped is
  shown in the page only.

## After this plan

Phase 5, the plugin's "What to look at" list from the JSON's `kinds`,
is one issue and needs none of this. It can go first or alongside.
