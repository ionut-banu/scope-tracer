# "What to look at" in the plugin (phase 5) Implementation Plan

**Goal:** The tool window lists what went differently in a recording,
one row per finding, each leading to the code and to a run that shows
it. It works without the embedded browser. This is the last phase of
the readable reports.

**Architecture:** The rows and their words are made in `:model` from
`PluginTraceModel.kinds`, which is parsed already (#393) and shown
nowhere. `ScopeTracerPanel` only draws them. The analyzer, the JSON
and the report do not change.

**Tech Stack:** Java 25 and Gradle in `scope-tracer-plugin/`, JUnit 5,
AssertJ, headless Chrome through `timeline-click/harness.js`. No new
dependency.

**Spec:** `_docs/designs/2026-12-21-readable-reports-design.md`, "The
plugin", read with `_docs/spec.md` §3 "Plugin".

One issue, one pull request. Milestone M6, `kind: feature`,
`area: plugin`.

## What the user sees

- **A tab "What to Look At (4)"** between "Timeline" and "Tasks". The
  number counts the problems and is left out at zero. "Timeline" stays
  the tab shown first. Without JCEF there are two tabs, this one first,
  where today there is only the task table.
- **One row per finding**: the kind of run, what happened, and the
  source file and line. Problems come first, in the JSON's order. The
  slowest runs, and runs where a task failed and another answered, are
  no problems: they follow in the muted text colour.
- **Double-click or Enter goes to the code**, as in "Tasks".
- **"Show Run in Timeline"**, a button and an entry in the row's popup
  menu, switches to "Timeline" and opens the finding's first run there.
  Absent without JCEF, disabled when no run can be shown.
- With no problem the line above the table says "Nothing went wrong in
  64 runs." With no scopes at all it says "No scopes found in this
  recording."

The design has one double-click do both: go to the code and open the
run. Here they are apart, because going to the code moves the focus to
the editor while the run would replace the list being read.

## The words

`FindingsTable` in `:model`, beside `RepeatedScopesTable`: a pure
function from the kinds to rows of `kind`, `text`, `source`,
`callSite`, `runs`, `problem`, and a tooltip with the full text.

| Finding | Text |
| --- | --- |
| `failedSameWay` | `60 of 398 runs failed the same way: payment:66 threw RuntimeException: <message>` |
| the same, all keys `null` | `3 of 40 runs failed; the recording names no first failure` |
| `ignoredCancel` | `inventory:84 kept running after a cancel in 4 runs, up to 237 ms`; `at least` when the longest was still running |
| `hitDeadline` | `41 of 338 runs reached the 150 ms deadline; shippingEstimate:110 was still running in 41` |
| `hiddenFailure` | `audit:178 failed in 5 of 5 runs and join() did not throw` |
| `unfinished` | `2 of 40 runs are not shown finishing` |
| `slowest` | `The 19 slowest runs took over 292 ms; in 17 of them inventory:84 set the time` |
| `failedButAnswered` | `34 of 400 runs had a task fail and another answer` |

- When the kind has a run with the verdict `failedThrowUnknown`,
  "failed" becomes "had a task fail": an old recording does not say
  whether `join()` threw. The page decides this per finding, the JSON only per
  kind, so the plugin can be the more careful of the two.
- One run reads "1 run"; an unnamed kind reads "(unnamed)"; durations
  follow the report's rules, as in `RepeatedScopesTable`.
- Everything from the recording is shown as text, never as HTML
  (`LiteralCellRenderer`), with line breaks written as spaces.

## Opening a run

A finding names runs by the `scopeId` of their root. The page's
address of a run is `#run-N`, N being the root's place among the
recording's roots. `RunLinks` in `:model` works N out from the JSON's
scopes: a root is a scope with no parent, or with one the JSON does not
have, and an id that comes twice counts once.

`TimelineView.open(...)` gives the page the numbers of the finding's
runs. A script picks the first the page holds, since above 2,000
scopes it holds at most 300 runs, and sets `location.hash`; the page's
own script does the rest. Only numbers go into that script. When the
page has none of them, a notification says that the report leaves these
runs out. A request made while the page is loading is carried out in
`onLoadEnd`, and is dropped when another recording is shown first.

## Steps, tests first

1. `FindingsTableTest`: a row for every finding type, in the singular
   and plural; `null` label, call site, timeout and exception; order;
   the count of problems; hostile and very long text; `kinds` `null` or
   empty.
2. `RunLinksTest`: nested scopes, a missing parent, a doubled id, a
   parent loop.
3. `AnalyzerJsonContractTest`: the rows of `v0.8.0-findings`, and for
   every finding of it the run that `#run-N` names in the real report
   has the tasks of that root scope. This is what notices a change of
   numbering in the analyzer.
4. The browser harness: opening a run from the overview, in a run view
   of 1 to 12 runs, twice in a row, with the first run not held, with
   none held; then the link back shows the overview.
5. The panel and `TimelineView`. The root module has no tests, so what
   it does stays to handing over.
6. Spec §3 "Plugin", the plugin's description and `CHANGELOG.md`, the
   README's plugin section, and a decisions entry.

## What no test covers

The Swing side: the tab, its colours in both themes, the keyboard, the
popup menu, the switch to "Timeline", IDEs without JCEF. The pull
request lists these for `./gradlew runIde`.

## Calls made in writing this down

Made by the writer, not the maintainer; open to correction:

- A tab of its own, not a block above the task table. That tab already
  has the notice, "Repeated scopes" and the task table, and a tool
  window at the bottom of the IDE has room for about ten rows.
- Double-click goes to the code only; the button opens the run.
- The plugin words the findings itself, shorter than the page.
- "Timeline" stays the first tab, as its page says the same and more.

## After this plan

The readable-reports design is then complete. #192, a timeline in
Swing for IDEs without JCEF, stays open and is not part of it.
