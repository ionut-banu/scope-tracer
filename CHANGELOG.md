# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Fixed

- **Analyzer: `HtmlRenderer` refuses a model with two tasks of one id in a scope** (#442) with an `IllegalArgumentException` that names them, where it threw a `NullPointerException` or drew a page. Only a model built through the programmatic API can be like that.
- **Analyzer: half of a surrogate pair in a name or message no longer stops the report from being written** (#435). It appears as U+FFFD in the HTML report and in the JSON; before, no file was written.
- **Analyzer: a finding keeps the digits of a failure message that all its runs share** (#428), so `v0.1.0 failure` no longer reads `v….….… failure`, in the overview and in the JSON's `findings`. Messages that differ are still one finding with `…` for their numbers.
- **Analyzer: the overview says "which opens" only when every task of the fork point opened the scope** (#426). It compared the number of scopes with the number of tasks, so one task opening two and another none read as all opening it, and all opening two read as none.
- **Analyzer: a scope that never closed no longer says it lasted `0ns`** (#412). Its bar's title and its metadata line say that no close is recorded.
- **Analyzer: a scope no longer starts its story with its cancel** (#400). With a deadline of zero, or a short one in a cold JVM under the agent, the cancel can be recorded earlier than the opening. A scope's opening now comes before every other step about it; the recorded times are unchanged.
- **Analyzer: no task is named as the one a scope waited for when the recording cannot say** (#396, #427). In an `anySuccessfulOrThrow` scope where several tasks succeeded and no cancel event was recorded, the report marked the last to finish as the critical path, although the first success answered `join()`. No task is named now, in the run view, the overview, "Repeated scopes" or the JSON, also for nested scopes.
- **A `TracedScope` whose deadline passed no longer reads "succeeded"** (#399). When its tasks ignored the interrupt and then returned, the report said that the last one is what `join()` had waited for, although `join()` threw. It now says that the scope reached its deadline, and that the recording does not say when that was, also when the tasks were cancelled or the exception went up through a parent task. Needs a new recording.
- **A scope whose own joiner threw from `result()` no longer reads "succeeded"** (#399). The report says that `join()` threw, and which exception class. Whether `join()` threw is now recorded, so a failed task under your own joiner no longer gives "The recording does not say whether join() threw", and a parent that catches the exception no longer hides that the scope inside it failed. Needs a new recording.
- **An interrupted `join()` that was called again and returned no longer counts as cancelled** (#399). `TracedScope` and the agent recorded a `ScopeCancelled` with cause `owner-interrupted` for such a scope, which the JDK never cancelled.
- **Analyzer: a cancelled scope with many tasks that never completed no longer takes quadratic time** (#378). When a joiner's `onFork` cancelled a scope and many of its earlier forks had no completion event, finding the cancelling fork reread every task once per task. The answers, and every report, are unchanged.
- **An `anySuccessfulOrThrow` scope that got its answer counts as a success** (#383). It counted as failed when a mirror had failed first, and as cancelled when the joiner had stopped the others, so 30 answered requests could read "0 success, 3 failed, 27 cancelled". The "Repeated scopes" section, the same numbers in the JSON and the plugin, the summary line, the scope groups, the timeline's colours, the filter bar and the condensed report all follow; the filter's "Failed" and "Cancelled" no longer list such a scope. Its tasks are shown and counted as before. A scope that timed out, that its owner's `close()` cancelled, or that has a started task with no completion event is unchanged, as is every other joiner.
- **An `anySuccessfulOrThrow` scope that forked no tasks no longer counts as succeeded in the JSON's `kinds`** (#397). Its `join()` throws, so a closed one that nothing cancelled counts as failed, also when a parent task rethrew the exception.
- **The plugin no longer says a recording has no `StructuredTaskScope` activity when its events just lack their `ScopeOpened`** (#246). It now says the scopes cannot be shown because they were opened before the recording started or JFR dropped the events, for one recording and for a run that left several.

- **A scope with many tasks whose nested scopes were cancelled in `onFork` no longer takes quadratic time** (#404). Summing up such a scope reread every task once per nested scope: 40,000 of them took 10 s and now take under 1 s. The answers are unchanged.

### Changed

- **A report of a recording with few runs opens on one run and says what happened** (#417). A run is a scope that no other scope encloses, with everything nested under it. For 1 to 12 runs the HTML report now shows one run at a time, starting with the first that did not succeed: a headline (which task failed and why, or which one the scope waited for), numbered steps to go through with "Next" and "Back", a diagram of what opened, failed and was cancelled, and the run on a clock. The tables of every scope and task are as before, under "Exact numbers", and a link to `#scope-N` still opens on the same scope. This is the page the analyzer, the agent, the plugin's Timeline and the gallery now give for such a recording; in the Timeline a click on a box, a clock row or a table row goes to the `fork` call. These reports no longer have the name search and the outcome filters with "Errors only", the colour legend, the timeline of the whole recording, the groups of repeated scope names, the tree view and the timeline in each scope's section. Reports of more than 12 runs change too, see the next entry. The JSON and the JFR events are unchanged.
- **A report of a recording with many runs opens on an overview** (#440). For more than 12 runs the HTML report now starts with the kinds of run, runs whose names differ only in the number at the end. For each kind it says how often it ran, how long it took, what stands out, what sets the time, whether cancelling worked, and which runs went differently. Each run opens in the view described above. The analyzer, the agent and the gallery give this page, and the plugin's Timeline does with its next release. Search by name stays. The outcome filters, the colour legend, the timeline of the whole recording, the groups of repeated scope names, the tree view and the timeline in each scope's section are gone for these reports too. The files are bigger: 14.4 MB instead of 10.1 MB for 1,700 scopes, about 8.5 KB a scope. The JSON and the JFR events are unchanged.
- **The report of a recording with no scopes is only a short page** (#443): the heading, the notice about events missing from the recording when there are any, and "No scopes found in recording." The colour legend and the embedded trace, which held no scope, are gone from it, and it no longer allows any script.
- **The limit of 2,000 scopes, `--max-scopes`, only matters above 12 runs** (#440). A recording of 12 runs or fewer is always drawn whole, so a few runs with a great many scopes now make a large file. Above 12 runs and above the limit the overview counts every scope and holds a selection of the runs: up to 200 with a problem and the 100 slowest others. The analyzer's warning and the agent's line about a condensed report now say how many of the runs the report holds, and are printed only when it leaves some out. A saved `#scope-N` link into a condensed report can reach another run in the new one, as its scopes used to be numbered by their place in the report; links into other reports still open on the same scope.
- **Agent: `record` starts faster** (#169). The agent starts its recording on a second thread while it installs its instrumentation, instead of after it; both are done before `main`, as before. On the machine measured, a whole start with `record` got about 20% faster for a program that only prints a line and about 15% faster for one with a single scope; in one session they went from 395 to 310 ms and from 554 to 465 ms. The agent without `record` starts as before, about 240 ms. `docs/overhead.md` has the figures and why that part stays.
- **Agent: `record` no longer records inside a JDK tool** (#365), including `jshell --execution local`, where snippets run in the tool's own JVM. A tool is a JVM whose main module is `jdk.*` or `java.*` (`jcmd`, `jps`, `jfr`, `javac`, `keytool`, ...); it prints one line saying nothing is recorded. Before, a tool that inherited `JAVA_TOOL_OPTIONS` with `record=<file>` emptied or replaced the file a service was recording to. Applications, including the JVM in which `jshell` runs snippets by default, record as before.
- **The analyzer's stderr warnings keep missing events apart from scopes that had not finished** (#245), as the report's recording notice does. A recording with scopes can print up to two lines: one for events missing from it (tasks with no completion in a closed scope, completions with no `TaskForked`, scopes with no `ScopeOpened`) and one for scopes that had not finished. Events left out of the report used to print nothing. Exit codes and stdout are unchanged.
- **The slow-cancel default is 100 ms, down from one second** (#362). A task that keeps running more than 100 ms after its scope is cancelled is now marked slow in the HTML report (the agent's at-exit report included) and in the plugin's "Tasks" view, and the analyzer prints its slow-cancel warning line, so the same recording can show more slow tasks than before. Exit codes are unchanged, and `--slow-cancel=<duration>` still sets any other value.

### Added

- **The plugin lists what went differently in a recording** (#445). The Scope Tracer tool window has a new tab, "What to Look At", between "Timeline" and "Tasks", with one row for each thing the analyzer found: runs that failed the same way, tasks that kept running after a cancel, deadlines reached, failures that `join()` did not throw and runs not shown finishing. The number in the tab's name counts them. Below them, muted, are the slowest runs and the runs that got their answer although a task failed. Double-click or Enter goes to the `fork` call, and "Show Run in Timeline", a button and in the row's popup menu, opens a run that shows the finding. Without the IDE's embedded browser (JCEF) the tool window now has this tab and "Tasks", where it had only the task table. "Timeline" is still the view shown first, and "Tasks" is unchanged.
- **`ManyRunsDemo`** (#440), a small shop that serves 64 requests, and its report as the last example in the gallery.
- **`HtmlRenderer.report`** (#440) renders like `HtmlRenderer.render` and also says how many runs the recording has and how many of them the report holds.
- **A recording says what each scope's `join()` did** (#399). `ScopeClosed` has three new fields, written by `TracedScope` and the agent alike: `joinOutcome` (`returned`, `threw`, `interrupted` or `not-called`), `joinExceptionType` (the class of what `join()` threw; no message) and `joinTimedOut` (`join()` found the deadline passed). The analyzer's JSON has them on every scope, after `timeoutNanos`, all `null` when they are not recorded, and the plugin parses them and shows nothing new. Recordings without them read as before. No event, field or key is renamed or removed.
- **The plugin offers to download a JDK when it finds none for the analyzer** (#186). The error and Settings → Tools → Scope Tracer have a "Download JDK…" that opens IntelliJ's own download dialog; the plugin downloads the chosen JDK in the background, registers it in the IDE and uses it for the next analysis. A version older than 27 is refused before anything is downloaded, and nothing is fetched without that click. A "Run with Scope Tracer" that finds no JDK for the analyzer now keeps its recordings and names their directory instead of deleting them.
- **Analyzer: an internal model of runs** (#366). A run is a root scope and every scope nested under it. Each scope of a run gets one verdict, and an answer to whether `join()` threw (#368). It also knows which task set each scope's time or what ended the scope instead, which tasks kept running after a cancel, and which failure started a run's failure (#374). It can list what happened in a run as numbered steps in time order (#377). Over the runs that share a root name it lists what went differently, such as failures grouped by cause and ignored cancels, and orders these kinds of run by the attention they need (#392). The HTML report and the command line output are unchanged; the JSON has part of it as `kinds` (#393, below).
- **The analyzer's JSON says which kinds of run a recording holds and what went differently** (#393). A new top-level `kinds`, after `recordingEnd`, has one object per kind: how its runs ended, their durations, which tasks set their time, the shape they share as a flat list of scopes, and findings (runs that failed the same way, ignored cancels, deadlines hit, hidden failures, unfinished runs, the slowest runs, failures another task answered). `slowCancelNanos`, last, is the threshold it was computed with, which `--slow-cancel=<duration>` now sets for `--format=json` too. The JSON embedded in the HTML report and its "export JSON" download have both keys. The plugin lists the findings (#445, above). No key is renamed or removed.
- **README: tracing a service in Kubernetes** (#360). How to add the agent to a pod through `JAVA_TOOL_OPTIONS`, capture windows of activity with `jcmd`, copy the recording out, and what to do without `jcmd` or `tar`, when Java is not pid 1, or with a read-only root filesystem.
- **"Run with Scope Tracer" for TestNG run configurations** (#195). The plugin runs a `TestNGConfiguration` like a JUnit one, from the Tools menu and the test gutter and context menu. The plugin depends optionally on the bundled `TestNG-J` plugin, so it still loads without it.
- **Overhead benchmarks** (#84). A new module `scope-tracer-benchmarks`, built only with `-Pbench`, measures what `TracedScope` and the agent add per scope, per fork and per join, and the allocation, against an untraced baseline, with JFR's events off and on and under the agent's `sample.rate` and an exclude-all filter. `docs/overhead.md` has the method and how to reproduce it; the measured figure is published there (measured on an Apple M2 Pro). JMH is a new dependency, used by that module only. No production code changes.
- **A scope's timeout is recorded and shown** (#66). The agent writes `ScopeOpened.timeoutNanos` (new, nullable; `0` none recorded, `-1` a zero or negative timeout) and a `ScopeCancelled` with cause `timeout` when the JDK's timer cancels the scope, on the timer's thread and before it interrupts the tasks. The report names the timeout in a scope's metadata line (`timeout: 50.00ms`), draws a deadline marker where it falls inside the scope's timeline, and reads the cause as `timed out`; the analyzer's JSON has `timeoutNanos` after `cancelCause`, and the plugin shows `(timed out)`. `TracedScope` cannot read a scope's timeout (the JDK's `Configuration` is sealed), so it records `timeoutNanos` `0` and no timeout event; see `_docs/decisions.md`.

## [0.7.2] - 2026-12-16

### Fixed

- **The plugin job finds the Marketplace ZIP Signer, and a failed attach no longer skips the Marketplace upload** (#336). 0.7.1's `publish-plugin` job failed in `signPlugin` with "No Marketplace ZIP Signer executable found": the IntelliJ Platform Gradle Plugin had resolved the signer for 0.7.0 and to nothing for 0.7.1. The plugin build now declares `zipSigner()`, and `release.yml` uploads to the Marketplace before it attaches the zip to the GitHub Release. 0.7.2 changes nothing in the library, the agent, the analyzer or the plugin's code; 0.7.0 and 0.7.1 have no plugin zip on their GitHub Releases, which are immutable, so this is the first release whose plugin reaches the Marketplace.

## [0.7.1] - 2026-12-16

### Fixed

- **The release workflow can attach the signed plugin zip to the GitHub Release** (#330). 0.7.0's `publish-plugin` job failed with "Cannot upload asset ... to an immutable release": GitHub Releases are immutable once published, and `publish` had already published it, so 0.7.0 has no plugin zip on its GitHub Release and was never uploaded to the JetBrains Marketplace. `publish` now creates the release as a draft, `publish-plugin` attaches the zip and uploads it, and a last job, `publish-release`, publishes the draft (also when the plugin job failed). 0.7.1 changes nothing in the library, the agent, the analyzer or the plugin's code; it is the first release whose plugin zip reaches the Marketplace.

## [0.7.0] - 2026-12-14

### Added

- **The analyzer calls out tasks that kept running after their scope was cancelled** (#251). A
  task that ran more than one second after the cancellation gets a `slow` marker beside its
  `returned +X after cancel` text in the report (detail and tree views), a `(slow)` suffix in the
  plugin's "Tasks" view, and the CLI prints one more `analyzer: warning:` line naming the slowest.
  `--slow-cancel=<duration>` (`500ms`, `2s`, `1m`; JFR's syntax) changes the threshold; the plugin
  has no setting and uses one second. A task with no completion event in a cancelled scope with
  no `ScopeClosed`, as in a recording dumped from a stuck process, reads `still running at least
  +X after cancel`, measured to the last event in the recording. The JSON gains a top-level
  `recordingEnd` (nullable; the plugin reads it, an older JSON parses without it) and
  `TraceModel` a nullable `recordingEnd` component, its constructors kept. No JFR event or field
  changes, and exit codes do not change: the new line is a warning.

- **A recording with more than 2,000 scopes gets a condensed report** (#117). A report draws every
  scope, about 5 KB each (143 MB for 30,000), so the one the agent writes at exit was slow to write
  and too large to open. Above the limit (nested scopes count) it shows a notice, a summary of the
  whole recording (outcomes, duration percentiles, the repeated-scopes section), the root scopes
  with a failed, cancelled or unfinished scope in them (at most 200) and the 100 slowest of the
  others, and no embedded trace or export button: 30,000 scopes make a 1 MB report. The notice and a stderr `analyzer: warning:` line say how
  many scopes are not drawn. `--max-scopes=<n>` moves the limit and `--max-scopes=unlimited`
  removes it; `--format=json` is never condensed. A report at or below the limit is unchanged, byte
  for byte. The agent has no argument for it; its log says when the report was condensed. No JFR
  event or JSON change; `HtmlRenderer.render(model)` condenses by the same rule, `render(model,
  slowCancel, maxScopes)` is new.

### Known issues

- **JDK 27.0.1.1: an exit with many virtual threads still emitting can leave a torn `.jfr`** (#118). In our stress test (64 virtual threads opening scopes at `System.exit`) between about a quarter and a half of the runs left a recording with one event of size 0; the JDK's reader, `jfr print` and the analyzer fail on it with one of three read errors (`Event can't have zero size`, `Unknown string encoding`, or a read past the end of the file; analyzer exit code 3), the agent logs one warning and writes no report. The program's own exit is unaffected. Seen only with the agent attached and correlated with event strings longer than 16 characters (JFR's string pool); the root cause in JFR is not established, no agent-free reproduction was found, and other JDKs were not measured.

### Changed

- **The weekly JDK 28 early-access run also runs the stress tests** (`.github/workflows/jdk-ea.yml`,
  #177). A third job installs the agent and runs the stress module under `-Pjdk-ea`, so a change in
  how a new JDK's JFR or virtual-thread scheduler behaves under load shows up as a red run. CI only;
  not a required check.

### Fixed

- **The report of a stopped recording is no longer lost when the JVM exits while it is being
  written** (#116). After `jcmd JFR.stop` or `Recording.stop()` the report is written on a
  daemon thread, which the JVM does not wait for, so a program that returned or called
  `System.exit` soon after (10,000 scopes take about 3 s) left a `.jfr` and no `.html`, with no
  warning. A shutdown hook of the agent's now waits for a write in progress. The stop itself is
  still not held up.
- **A report killed mid-write no longer leaves its hidden temp file for good** (#115). `kill -9`, or a
  container's SIGKILL after SIGTERM, during the at-exit report leaves `.<name>.html.<random>.tmp`
  (16 MB in one run). The next report written to that directory deletes such files when they are
  more than an hour old; a fresh one may belong to a JVM still writing. A file that cannot be
  deleted gives one warning and the report is still written.
- **The agent's INFO and DEBUG lines no longer let a path split them** (#135). A path with a
  newline or another control character in `recording to`, `HTML report written to`, `added <jar>
  to the bootstrap class path`, `ignoring ... on the class path` and `skipping auto-HTML: ... in
  <dest>` is escaped as in the WARN lines; any other path, a Windows path included, is printed
  as before so it can still be copied.
- **A scope opened inside a task with no completion event is nested under that task** (#241).
  It was shown as a root scope, because nesting matched the scope's thread to the thread of the
  task's completion event, and a task still running when the recording was written (a `JFR.dump`
  of a live service) or whose completion JFR dropped has none. `ScopeOpened` has two new fields,
  `parentScopeId` and `parentTaskId`, stamped by `TracedScope` and the agent alike from the task
  running on the opening thread; the analyzer uses them first. Recordings made before the fields
  still parse and nest by thread id as before. No change to the JSON's shape.

### Changed

- **A repeated `include.package` or `exclude.package` agent argument now adds to the earlier
  ones** (#152). It used to replace them, so no argument meant "this package and everything
  below it". `include.package=com.acme.checkout,include.package=com.acme.checkout.**` now does,
  without taking `com.acme.checkoutx`. A scope matches when any of the globs given does. Every
  other key given twice still keeps the last value, and a single `include.package` behaves as
  before. A setup that already repeated one of these keys, relying on the last winning, now gets
  the union: a repeated `include.package` can widen what is captured and a repeated
  `exclude.package` can narrow it.
- **The analyzer's `Report written to <path>` line is always one line** (#253). An output path
  containing a line feed, an ESC or another control, format or private-use character is now
  printed escaped, by the rules of the stderr lines (#149), instead of splitting stdout or
  sending raw control bytes to the terminal. A path without such a character, a Windows path
  with backslashes included, is printed exactly as before. `--verbose` output is unchanged.

### Added

- **`maxsize=<size>` and `maxage=<duration>` agent arguments** (#112). The agent's own recording
  (`record`) was capped at JFR's default 250 MB with no way to change it. `maxsize=1g` raises or
  lowers that cap and `maxage=1h` keeps only the last hour, both in JFR's syntax and units; with
  both, whichever is reached first applies. Defaults are unchanged (250 MB, no age limit). A
  malformed, zero, negative or too large value (`maxsize=0` too) warns once and keeps the default. Without
  `record` they warn once and change nothing; a recording of your own keeps its own limits.

- **A scope cancelled by `close()` is recorded too, with its cause** (#250). The JDK cancels a
  scope in `close()` when its owner was interrupted in `join()`, or when `close()` is reached
  without `join()` while tasks run; until now that emitted no `ScopeCancelled`, so the report
  showed no cancel marker and no "after cancel" times for it. `ScopeCancelled` has a new nullable
  field, `cause`: `joiner` (as before), `owner-interrupted` or `close`, the last two committed at
  `close()` entry on the owner thread, where the JDK cancels, and only when the JDK's
  `isCancelled()` is still `false` there. `TracedScope` and the agent emit the same; the agent
  instruments two more points of `StructuredTaskScopeImpl` (`join()` exit, `close()` entry). Still
  at most one `ScopeCancelled` per scope, the first cause to arrive. The report's metadata line and
  the cancel marker's tooltip add `(close() after interrupted join())` or `(close() before
  join())`; the plugin's "Tasks" view shows the same after `cancelled +<ms>ms`. `ScopeRecord` and
  the plugin's `PluginScopeRecord` gain `cancelCause` (the existing constructors stay), and the
  JSON a `cancelCause` key right after `cancelTime`. A recording without the field reads as
  `joiner`, and renders as before outside the embedded JSON. The "cancelled ← #N" attribution
  (#252) is made only for a joiner's cancel. Timeouts still emit nothing (#66).
- **The analyzer warns when a recording opens one `scopeId` more than once** (#197).
  `scopeId` is a per-JVM counter, so `cat a.jfr b.jfr > merged.jfr` of two JVMs' recordings
  repeats every id and the second JVM's scopes silently overwrote the first's. The CLI now
  prints one `analyzer: warning:` line on stderr naming the number of repeated ids and
  advising to analyze each JVM's recording on its own; the exit code and the report are
  unchanged. The scopes are still not told apart. No event or field changes.

- **The report carries a Content-Security-Policy** (#277). Every report has a
  `<meta http-equiv="Content-Security-Policy" content="script-src 'sha256-...'">` before its first
  script or style, with the hash of the report's own filter script, computed when the report is
  rendered. If text from a recording ever reached the page unescaped again, a `<script>` in it
  would not run, in a browser, in the agent's at-exit report or in the plugin's "Timeline". The
  `trace-data` JSON element is data and is not affected. Only `script-src` is set; `style-src`
  needs the report's inline `style` attributes moved out first (#306).

- **Every scope names the joiner it was opened with** (#156). `ScopeOpened` has a new nullable
  field, `joiner`: `Joiner.<factory>` for one of the JDK's own joiners
  (`Joiner.awaitAllSuccessfulOrThrow`, also for the `open` overloads that take none), found at
  run time from the running JDK's factories, so the names stay right on a JDK that renames its
  joiner classes; otherwise the joiner's binary class name (`com.acme.Checkout$FirstWins`).
  `TracedScope` and the agent record the same value, never their own forwarding joiner. The
  report's scope metadata line shows `joiner: <name>` after the task count, so a fail-fast
  scope and an `allSuccessfulOrThrow` scope that failed no longer look the same; the JSON
  gains `joiner` in every scope after `ownerThreadId`; the plugin's "Tasks" view shows it in
  the scope row (`<name> · <joiner>`). Recordings made before the field still parse and render
  byte for byte as before outside the embedded JSON, which gains `"joiner":null`. The gallery says so, and still says what a report cannot show: an
  `allUntil` predicate or a custom joiner's logic.

- **The joiner is in the tree view, the bar tooltips and the repeated-scopes groups too**
  (#278). A scope's row in the tree view ends with `· joiner: <name>`, its lifetime bar's
  tooltip with `| joiner: <name>`, and a repeated-scopes group whose instances were opened with
  different joiners gets a `joiners:` line with each name and how many instances have it (the
  group is not split). A scope with no joiner is drawn as before, and the JSON and the plugin
  do not change.

- **The report summarises scopes that occur more than once** (#67). When a recording holds
  two or more scopes with one key (the name without a trailing `-<digits>`; a nested scope's
  key includes its parent's), a "Repeated scopes" section after the recording timeline shows,
  per key: how many instances, how many succeeded, failed (with a percentage), were cancelled
  (with a percentage) or are incomplete, and their duration p50, p95, p99 and max; and per task
  (matched across instances by its call site, else its name) its runs, failures, cancellations,
  unfinished runs, p50/p95/p99/max over its successful runs, and in how many instances it was
  the critical path. The numbers describe the recording, so a sampled or filtered one gives
  the sample's. A report with no repeated scope is byte for byte as before. The JSON gains
  the same numbers as `repeatedScopes` (#263, below).

- **The plugin's "Tasks" view shows the repeated-scope numbers** (#263). The analyzer's JSON
  (`--format=json`, the report's "Export JSON" and its embedded `trace-data`) always ends with
  a `repeatedScopes` array after `missing`: `[]` when no scope key occurs twice, otherwise one
  object per group with its counts, its duration percentiles in integer nanoseconds (`null`
  below a percentile's gate) and its task rows, in the report's order. When there is a group,
  the plugin's "Tasks" view shows a "Repeated scopes" table above the task table with the
  report's numbers, formatted as the report writes them; the plugin computes none of them. A
  JSON from an older analyzer still parses, with no block.

- **A double-click on a task row of the "Repeated scopes" table goes to its source** (#274).
  Each `repeatedScopes[].tasks[]` object gains a nullable `callSite`, shaped as a task's: the
  call site the row's key is made from, `null` for a row keyed by a name or by none. The
  plugin's "Tasks" view navigates to it on a double-click on such a row, as it does on the task
  table, and does nothing on a row without one or on a group row. A JSON without the key parses
  with `null`.

- **The report draws a scope and its nested scopes on one timeline** (#69). A root scope
  that has nested scopes gets a tree view at the top of its section: the root, its tasks and
  every scope nested under them, at any depth, on one time axis, each nested scope's block
  directly under the task that opened it and collapsible (a native `<details>`, no script;
  closed from the start in a tree of more than 200 rows). The lifetime bar of each nested
  scope on the critical path is outlined amber, and every bar's tooltip is the detail view's,
  `cancelled ← #N` and `after cancel` included. Tree bars carry `data-scope-id` and
  `data-task-id`, so a click on one in the plugin's "Timeline" goes to the task's call site.
  The per-scope sections are unchanged, and a report with no nested scope is byte for byte as
  before. A scope whose parent is not in the model (only a hand-built `TraceModel` has one)
  is now drawn as a root; before, it was in no section of the report.

- **The trace records when a joiner cancels a scope, and the report shows what kept running**
  (#65). A seventh event, `com.ionutbanu.scopetracer.ScopeCancelled` (`ScopeCancelledEvent`,
  common fields only), is emitted by `TracedScope` and by the agent alike, once per scope, when
  its `Joiner`'s `onFork` or `onComplete` first returns `true`; the joiner's answers, results and
  exceptions are unchanged. A cancellation the joiner did not ask for (a timeout, an interrupted
  owner, `close()` before `join()`) emits nothing. `ScopeRecord` gains `cancelTime` (the
  eight-argument constructor stays) and the JSON (`--format=json`) a `cancelTime` key in every
  scope, `null` when there was no cancellation. The HTML report draws a dashed marker on a
  cancelled scope's timeline, says in its heading when it was cancelled and how long `close()`
  waited after it, and gives each task still running at that moment `stopped`, `returned` or
  `threw +… after cancel`, so a task that swallowed the interrupt and returned no longer looks
  like an ordinary success. The plugin's "Tasks" view shows the same texts. Recordings without
  the event look as before, and analyzers before this one ignore it. **Breaking for an exhaustive
  `switch` over `TracedScopeEvent` in your code:** the sealed interface gains a permitted
  subclass, so such a switch needs a `case ScopeCancelledEvent`.

- **The report says when a recording is missing events** (#68). The HTML report, from the CLI,
  the agent's at-exit report and the plugin's "Timeline" alike, gains a notice at the top with
  counts, in two parts: events missing from the recording (a task with no completion event
  although its scope closed; a completion event with no `TaskForked` and the events of a scope
  with no `ScopeOpened`, which were left out of the report silently before), and scopes that had
  not finished when the recording ended, which it does not call loss. A recording with nothing
  missing looks as before. The JSON (`--format=json`) gains a top-level `missing` object with the
  six counts, and the plugin's "Tasks" view shows them above its table with a link to the JFR
  buffer tuning section. The library gains `MissingEvents`, `TraceModel.LeftOut` and
  `TraceModel.missingEvents()`. The CLI's output is unchanged. A task forked after its scope's
  joiner cancelled it, which the JDK never starts, is not counted as missing, in the report, the
  JSON or the CLI's warning (#248), nor is the fork whose own `onFork` made the joiner cancel the
  scope, which the JDK does not start either (#260, also when the owner's next fork lands on the
  cancel's own clock tick, #271); the library gains
  `ScopeRecord.notStartedAfterCancel`, `ScopeRecord.cancelledByItsOwnFork` and
  `ScopeRecord.neverStarted`.

- **Clicking a task in the plugin's timeline goes to its source** (#190). In the Scope Tracer
  tool window's "Timeline" view, a single click on a task's bar or on its row in the report's
  table opens the editor at the `fork` call that created it, the same place double-clicking the
  task in "Tasks" goes. A task with no call site to go to (an explicit lowercase label in a
  recording without structured call sites) says so in a notification. The HTML report, from the
  CLI as well, gains `data-scope-id` and `data-task-id` attributes on each task bar and row; the
  file has no script for the click, which the plugin adds in the IDE only.

- **"Run with Scope Tracer" runs Gradle tests** (#193). A Gradle run configuration, including
  the one the test gutter creates in a project whose tests Gradle runs, now runs through Gradle,
  traced: `Run '<name>' with Scope Tracer` is in the gutter and context menu there too. A
  temporary init script, kept in the run's recording directory and deleted with it, touches
  `Test` tasks only: each test JVM gets the agent, `--enable-preview` unless present, and its own
  recording, shown one per JVM as for JUnit runs. A traced `Test` task always runs and is never
  loaded from or stored in the build cache, so a second traced run traces too. A `Test` task on a
  JDK older than 27, or whose own JVM arguments already attach the agent or start a JFR
  recording, runs untraced, named in the build output and in one warning. The script never
  fails the build. It works with the configuration cache. Gradle application runs are still not
  traced (#231). The plugin gains an optional dependency on the bundled Gradle plugin.

- **Reports follow the OS dark mode, and the plugin's timeline follows the IDE theme** (#191).
  The HTML report has a light and a dark palette; a browser set to dark shows the dark one, and the
  outcome colours keep their meaning on both. In the IDE the embedded timeline switches with the
  UI theme, without reloading, and "Open in Browser" follows the operating system.

- **"Run with Scope Tracer" runs JUnit tests** (#64). The Tools menu entry now runs a
  selected JUnit run configuration (a class, a method, a package, a directory or a pattern) as
  it runs a Java application, and a new `Run '<name>' with Scope Tracer` item in the run gutter
  icon's menu and the editor's context menu on a test class or method runs exactly what that
  gutter's Run would, traced. The test results appear in the Run tool window as usual. Every JVM
  of a traced run writes its own recording into a new temp directory (`scope-tracer-%p.jfr`), so
  tests that fork JVMs give one trace per JVM: one recording is shown in the tool window as
  before, several with scopes each get a closable tab named `<configuration> (pid <pid>)`, which
  the next run of the same configuration replaces. A run that leaves more than 10 recordings
  opens the first 10 and keeps them all on disk, naming the directory. Recordings of different
  JVMs are never merged (#197). Only test runs the IDE's own JUnit runner starts are traced:
  Gradle-delegated test runs are #193, Maven `mvn test` configurations #194. The plugin gains an
  optional dependency on the bundled JUnit plugin.

- **The plugin's tool window shows the report's timeline** (#62). After a recording is
  analyzed, the Scope Tracer tool window has two views: "Timeline", the analyzer's own HTML
  report for that recording (per-scope Gantt bars, nested scopes under their parent task, the
  critical path, "cancelled ← #N", the recording overview) in the IDE's embedded browser
  (JCEF), shown first, and "Tasks", the task table with double-click to source, unchanged. A new
  toolbar button, "Open in Browser", opens the same report in the system browser. Where JCEF is
  not available (`ide.browser.jcef.enabled` off, a runtime other than the bundled JBR, the "Web
  Browser (JCEF)" plugin disabled) the tool window shows only "Tasks" and "Open in Browser",
  with a one-time notice. The plugin runs the analyzer twice, `--format=json` for the table and
  the default HTML output for the timeline, both with the 10-minute timeout and cancellation; a
  failed HTML run costs only the timeline. The report is loaded from a temp file, which is
  deleted when the next recording replaces it or the project closes, and the embedded page
  cannot navigate anywhere but its own file.
- **Each release attaches the IntelliJ plugin, signed, to its GitHub Release** (#42). The
  release workflow builds the plugin from the tag, runs the Plugin Verifier and a new
  `.github/scripts/check-plugin-zip.sh` (version, IDE range, change notes, icon, exactly one
  bundled agent jar and an analyzer of the same version) before anything is published, then
  signs the zip and attaches `scope-tracer-plugin-X.Y.Z-signed.zip` to the release. Once the
  first Marketplace upload is done (#198) it also uploads each version to the JetBrains
  Marketplace. The plugin has an English description and an icon, and its build can no longer
  bundle an agent jar left over from an earlier version.

### Changed

- **The plugin's "Tasks" Thread column reads like the report** (#243). A task or a scope owner on an unnamed thread shows `vt-<id>` instead of a blank cell; `<unknown>` stays for a thread not in the recording.
- **The agent's WARN lines are escaped like the analyzer's** (#136). In every `[scope-tracer]
  WARN` line, a backslash now shows as `\\`, so a Windows path reads `C:\\Users\\me\\x.jfr`
  and a script that greps a WARN line for a raw Windows path must look for the doubled form. A
  non-printable code point above U+FFFF shows as `\u{e0001}` instead of a lossy `\ufffd`. Each
  type and message in a reason is cut at 1,000 characters instead of 300, so a long path message
  keeps its end (`: Not a directory`), and a cut part is never longer than its bound (it could be
  five characters over). Argument values are still cut at 100. Lines without a backslash, such a
  code point or a part over 300 characters are unchanged, and so are the INFO and DEBUG lines.

- **The analyzer's stderr lines are escaped and bounded** (#149). Every `analyzer:` error or
  warning line is now one line whatever the paths and exception messages in it hold: a line feed
  shows as `\n`, an escape character as `\u001b`, and a backslash as `\\`, so a Windows path reads
  `C:\\Users\\me\\x.jfr`. Paths are never cut; a message longer than 1,000 characters is cut with
  `...`. The `could not check <input> for problems` warning names the exception by its simple name
  with its causes (`IllegalStateException: boom`, not `java.lang.IllegalStateException: boom`). An
  `I/O error` with no message names its type instead of `null`. Lines with plain paths and
  messages are unchanged, and so are stdout, the exit codes and `--verbose`.

- **Nesting is found in time linear in the number of scopes and tasks** (#92). The analyzer
  compared every scope with every task completion, so analysis time grew with the square of the
  scope count; on one 40,000-scope agent recording, JSON output went from 6.2 s to 1.2 s, and the
  output is unchanged. When two tasks on one thread both qualify as a scope's parent, which only a
  hand-made recording or the agent and `TracedScope` in one JVM can produce, the smallest
  `scopeId`, then `taskId`, now wins.

- **The plugin build fails on classes the lowest supported IDE cannot load** (#200). The new
  `checkClassFileVersions` task, run by `check` and `buildPlugin`, reads the class-file version of
  every class in the plugin jar and `model.jar` and fails, naming each offender, when one is
  newer than the Java feature version in `pluginMaxClassJava` (25, the JBR of IntelliJ IDEA
  2026.3). Before, dropping `--release 25` left `build` and `verifyPlugin` green.

- **"Run with Scope Tracer"'s notice for a configuration it does not run reads correctly for
  every type** (#212). It used to say, for example, "is a Ant Target run configuration"; it now
  says `"<name>" has run configuration type "<type>".` and that the action runs Java Application
  and JUnit configurations. The notice for no selected configuration says "Java Application or
  JUnit".
- The JFR recording of an application run with Scope Tracer is now a file under a temp
  directory, as for tests, instead of a single temp file (#64); only the path in the run's
  command line shows it.

- **The IntelliJ plugin finds a JDK for the analyzer instead of asking for a path** (#63).
  Neither action shows a path dialog any more. The analyzer runs on the JDK chosen on the new
  Settings → Tools → Scope Tracer page, or, on "Automatic" (the default), on the traced run's own
  JDK, the project SDK, or the newest registered JDK 27+, each checked with `java -version` off
  the EDT. A path saved by 0.6.0 is kept as the chosen JDK. When no JDK 27+ is found, an error
  lists each JDK tried and why it was skipped, with a "Configure…" link to the settings page.

- **The stress workflow runs only when stressed code changes, and only the stress tests**
  (#208). `stress.yml` has a `paths` filter (core, agent, analyzer, the stress module, POMs and
  the workflow itself) on PRs and pushes to `main`, plus a weekly schedule and
  `workflow_dispatch`. Its test step no longer re-runs the other modules' unit tests and ITs.

- **The IntelliJ plugin's version follows the project's** (#151). The plugin zip is now
  `scope-tracer-plugin-<project version>.zip` and its `plugin.xml` carries that version
  (it was a fixed `0.1.0`), with generated change notes linking the GitHub Release and the
  changelog. There is no separate plugin version to bump.

- **The IntelliJ plugin requires IntelliJ IDEA 2026.3 or later** (`since-build` 263, no
  `until-build`, #120). 2025.3 cannot import a JDK 27 project (a `PluginException` from
  `getNonPreviewLevel` when it opens one), and 2026.3 is the first release checked with one. The plugin is
  compiled for Java 25, 2026.3's JBR, on a JDK 27 toolchain; Gradle still runs on JDK 21. The
  plugin was never published, so no installed version stops working.

- **The analyzer's JSON and the plugin's parser are tested against each other** (#94). Golden
  JSON files, the analyzer's real output for each fixture recording, sit in
  `scope-tracer-analyzer/src/test/resources/contract/`. `mvn verify` checks they are byte for
  byte what `TraceModelJson` writes, and the plugin's `:model` tests parse the same files,
  assert every value and fail on a key the parser does not map, so a renamed or added key fails
  a build instead of reaching the plugin as `null` or `0`. A new fixture,
  `v0.6.0-contract.jfr`, recorded by 0.6.0's agent, covers structured call sites, escaped names
  and a scope still open when the recording was dumped. Nothing changes for users.

### Fixed

- **The trace reports an `Error`, a task's own interrupt and a refused fork as the JDK does**
  (#91). In the agent and in `TracedScope`, a task that threw an `Error` (an `AssertionError`)
  recorded no completion; it now records `TaskFailed`. A task that threw its own
  `InterruptedException` in a scope nobody cancelled recorded `TaskCancelled`, though the JDK
  reports it `FAILED`; it now records `TaskFailed`, and `TaskCancelled` means an
  `InterruptedException` after the scope was cancelled. A `fork()` that threw (after `join()`,
  from a thread that is not the owner, or a thread factory returning `null`) recorded a
  `TaskForked` for a task that never existed; it now records nothing, and the next fork reuses its
  `taskId`. `TaskForked` keeps its `startTime` from before the fork and is committed once
  `fork()` returned. `TaskFailedEvent.formatStackTrace(Throwable)` is new.

- **`close()` from a thread that is not the owner no longer loses the scope's close** (#250). The
  JDK refuses it with `WrongThreadException`, but `TracedScope` had already marked the scope closed
  and the agent had dropped its state, so the owner's own `close()` later emitted no
  `ScopeClosed`. Both now act on the owner's `close()` only. And `TracedScope` emits `ScopeClosed`
  when the JDK's `close()` throws (as `close()` without `join()` does when tasks were forked), as
  the agent did. This also fixes #89: `TracedScope` skipped the owner's `close()` itself, not only
  its event, so the scope's tasks were never cancelled and the JVM could not exit; and a
  non-owner's `close()` of a closed `TracedScope` returned instead of throwing
  `WrongThreadException` as on a plain scope. `ProducerCloseIT` now checks both against a plain
  scope, under the agent and `TracedScope`.
- **A scope with no close is incomplete, and a cancelled scope whose only unfinished task
  never ran is cancelled** (#268). The report's filter bar, overview bar colours, summary counts
  and the "Repeated scopes" section now share one rule: an unclosed scope whose tasks all
  succeeded was counted as success; a closed scope cancelled by its joiner whose only
  non-success task never started was counted as incomplete.
- **A recording with an event type from a newer version still parses** (#147). An event of a
  `com.ionutbanu.scopetracer.*` type the analyzer does not know, and which lacked `scopeName`
  (or `scopeId`, `taskId`, `threadName`), failed the whole parse (CLI exit 4, `Attempt to get
  unknown field scopeName`). Such events are now skipped before any field is read, so the
  analyzer and the plugin ignore them as the spec already said they do.
- **The agent given twice no longer traces every scope twice** (#124). With
  `-javaagent:a.jar -javaagent:a.jar`, a renamed copy beside the original, or a build tool adding
  the flag on top of the user's own, every scope class was instrumented once per flag, so a scope
  with two forks recorded four `TaskForked`; under a renamed jar the jar was also appended to the
  bootstrap class path, and the `added` line printed, once per flag. The first `-javaagent` of
  the agent now wins: each later one instruments nothing, appends nothing, parses none of its
  arguments and prints one line, `[scope-tracer] WARN ignoring another -javaagent (arguments
  '<args>'): the agent is already attached, and the first one's arguments apply` (without the
  parenthesis when it has none). The traced program behaves as before.
- **A different jar on the bootstrap class path no longer traces in the agent's place** (#122).
  A renamed agent jar (`agent.jar`) beside a different file with the original name
  (`scope-tracer-agent-<v>-agent.jar`, an older build, say) had the JVM put that other file on
  the bootstrap class path through `Boot-Class-Path`, and every agent class came from it without
  a word; so did a different agent jar on `-Xbootclasspath/a:`. The agent now prints one
  `[scope-tracer] WARN not tracing:` line naming both jars and the fix, and traces nothing. A
  byte-identical copy beside it traces as before, with no new line. Only a jar on the bootstrap
  path from this release or later can notice; an older one runs its own `premain` unchecked.
- **A scope class the JVM would refuse no longer breaks the program** (#131). When the agent's
  transformation of `StructuredTaskScope` or `StructuredTaskScopeImpl` produced a class file
  the JVM refuses (#123's `ClassFormatError: Illegal exception table range`, which ByteBuddy
  reports as a success), the program's first `StructuredTaskScope.open` threw and scope-tracer
  said nothing. The agent now checks the transformed bytes of those two classes against the
  JVM's exception-table and code-length rules before handing them over; bytes that fail are
  withheld, so the class loads as it was, and one `[scope-tracer] WARN cannot instrument
  <class>, the trace will be incomplete: the JVM would reject the transformed class: ...` line
  says so. That class's events are lost; the program runs as without the agent.
- **The agent no longer traces from another jar when the last copy comes from a `Class-Path`
  entry with a `#fragment`** (#171). The system class loader lists such a copy under a URL
  that names no jar, and the agent kept the copy it was loaded from: `Class-Path: fat2.jar
  agent.jar thin.jar#x` traced from `fat2.jar`, and `thin.jar agent.jar fat2.jar#x` failed
  with `NoClassDefFoundError`. With two or more copies, a last copy that names no jar now
  gives the `WARN not tracing` line naming its URL; this includes a directory holding the
  agent's classes after another copy (`-cp agent.jar:classes/`). One copy is still used.
- **Tracing no longer changes what a task throws or what its joiner sees** (#90). In the agent
  and in `TracedScope`, a task whose exception's `getMessage()` threw failed with that new
  exception instead of its own, and a joiner's `onComplete` saw the thread interrupted after a
  task threw `InterruptedException`, though untraced it was not. The fork wrapper now rethrows
  the task's own exception, leaves the interrupt flag as the task left it, and discards anything
  thrown while emitting a completion event. Such a failure still records `TaskFailed`, with
  `exceptionMessage` (and `exceptionStackTrace` when printing the exception throws) `null`.

- **The analyzer CLI also ignores SLF4J's own system properties** (#143). `-Dslf4j.internal.verbosity` and `-Dslf4j.provider`, by `-D` or `JAVA_TOOL_OPTIONS`, no longer print SLF4J's bootstrap lines on stderr: `--verbose` is the only switch, as #58 intended.
- **The analyzer CLI ignores a Logback configuration file on the class path** (#144). A
  `logback.xml` or `logback-test.xml` placed ahead of the `-executable` jar (for example with
  `-Xbootclasspath/a` or `JAVA_TOOL_OPTIONS`) no longer turns the parser's log lines on, on stdout,
  without `--verbose`: `--verbose` is the only switch. The CLI's own configuration is now the jar
  entry `scopetracer-cli-logback.xml`, which `logback.configurationFile` points at; the plain
  library jar is unchanged.
- **The plugin's "Tasks" table shows names literally** (#275). A scope, thread or task name beginning with `<html>` was rendered as HTML by the table's cells; every cell is now plain text, as the "Timeline" and the "Repeated scopes" table already were.

- **Text from a recording can no longer break the report** (#265). A failed task's exception
  type and message were written unescaped into its bar's tooltip, in the detail view and the tree
  view: a message with an unclosed tag hid the rest of the page inside the tooltip, and one with
  `<svg><script>` ran script, in a browser and in the plugin's "Timeline" alike. The label is now
  escaped as the Outcome cell's always was. And a name, message or stack trace holding
  `<!--<script>` kept the embedded `trace-data` JSON open past its end tag, so nothing showed below
  the legend; the embedded copy now writes every `<` as `\u003c`. `--format=json` is unchanged, so
  the report's "Export JSON" download is the same JSON value as before but not the same bytes
  when a string contains `<`.

- **A cancel asked for in `onFork` names the fork that never started** (#267). The tasks it
  stopped read "cancelled ← #N", N the fork whose own `onFork` cancelled the scope (found as in
  #260), instead of plain "cancelled"; that fork's row says "never started: its fork cancelled
  the scope" where it read "—" (bar tooltip: "incomplete"). The JSON and the plugin are
  unchanged; the plugin's "Tasks" view still shows plain "cancelled".

- **"cancelled ← #N" names the task that made the joiner cancel** (#252). The report named the
  scope's earliest failed task, whatever its joiner: under `anySuccessfulOrThrow()` a failure
  that cancelled nothing was blamed for the cancellation the success caused, and a quorum joiner's
  cancelled replica pointed at a failed one. The cancelling task is now read from the recording:
  the task that completed on the thread that emitted the scope's `ScopeCancelled`, at or before
  it. Where the recording does not say (no `ScopeCancelled`: a recording made before 0.7.0, a
  timeout, an interrupted owner; a cancel asked for in `onFork`; a dropped completion event), and
  for a task that ended before the cancel, a cancelled task reads plain "cancelled". `ScopeRecord`
  gains `cancelThreadId` (the eight- and nine-argument constructors stay). The JSON and the
  plugin are unchanged.

- **"Run with Scope Tracer" traces only the launch it started** (#238). When the configuration was
  already running and the "stop and rerun?" prompt was declined, the request stayed armed and the
  next ordinary Run of the configuration was traced instead; it now runs untraced. An approved
  "Stop and Rerun" used to run untraced, because the old process's end released the request; it is
  now traced. A request whose launch never starts is released when the configuration is run again,
  clicked again, or its project closes, and closing a project releases every request of it,
  running traced runs included, with their temp directories and agent jars.

- **A task with no completion event no longer shows its owner's thread** (#203). A task still
  running when the recording was written (or whose completion JFR dropped) was shown on the
  thread that forked it, the scope owner, next to thread id `-1`. Its thread is now unknown: the
  HTML report and the plugin's "Tasks" view show `<unknown>`, and in the analyzer's JSON and
  `TaskRecord` its `threadName` is `null`. The report's fallback label for a thread with neither
  a name nor an id is `<unknown>` instead of `<virtual>`.

- **"Run with Scope Tracer" says so when IntelliJ hands the run to Gradle or Maven** (#196). A run
  that Gradle or Maven starts is not patched, so it used to run untraced and end with "The run
  finished but wrote no recording" (or nothing). The program still runs; one notice now says it is
  not traced and names the setting to change: for Gradle, set "Build and run using" to "IntelliJ
  IDEA"; for Maven, turn off "Delegate IDE build/run actions to Maven". The request releases its recording directory and subscription at once. Tracing such
  runs is #231.

- **The plugin says so when the analyzer writes no trace** (#204). An analyzer that exited 0 but
  left an empty or unusable JSON file ended in an "analysis failed" balloon carrying a Java
  null-pointer message. It now says the analyzer wrote no trace. A temp file that cannot be
  deleted no longer turns a cancelled or timed-out analyzer run into a failure, and an analyzer
  error message no longer ends in half a character.
- **Tools → "Run with Scope Tracer" is shown whenever a project is open** (#187). It was hidden
  unless a Java Application run configuration was selected, so a new user saw no such item and
  no reason. Now, with no configuration selected, clicking it says to select or create a Java
  Application run configuration; with another kind selected (JUnit, Gradle, ...), it names that
  configuration and its type and says the action runs Java Application configurations. Running
  an Application configuration is unchanged.

- **The plugin's analyzer subprocess is bounded, and cancelling it stops it** (#93). Before,
  the plugin read the analyzer's stderr to the end before its 2-minute timeout started, so the
  timeout could never fire, cancelling the background task left the analyzer running (past the
  IDE's own exit), and an analyzer writing more than a pipe buffer to stdout deadlocked. Now
  stdout is discarded and stderr goes to a temp file, the analysis is stopped after 10 minutes
  with a message saying large recordings are slow (#92) and can be cancelled, and cancelling
  from the progress bar, or closing the project, kills the analyzer within 2 s without an error
  balloon. The extracted analyzer jar and the temp JSON are deleted however it ends. The
  `java -version` check is bounded the same way (30 s), so a hanging `java` is reported as an
  undeterminable JDK instead of freezing the IDE.

### Dependencies

- The plugin depends, optionally, on the bundled IntelliJ plugin "Web Browser (JCEF)"
  (`com.intellij.modules.jcef`, #62). In 2026.3 JCEF is no longer part of the core platform.
  Nothing is bundled into the plugin.
- IntelliJ Platform Gradle Plugin 2.18.1 → 2.20.1
- IntelliJ Platform (`platformVersion`) 2025.3.6.1 → 2026.3
- Logback 1.6.6 → 1.6.8
- Awaitility 4.3.0 → 4.4.0
- Spotless maven-plugin 3.11.0 → 3.12.0
- Spotless Gradle plugin 8.12.0 (new, in the plugin build)

## [0.6.0] - 2026-11-24

### Added

- **A weekly build on JDK 28 early access** (`.github/workflows/jdk-ea.yml`, #55). Every
  Saturday the full `mvn verify` runs on the newest Temurin `28-ea` build under a new,
  explicit `-Pjdk-ea` Maven profile, which builds for the running JDK without
  `--enable-preview`. A JDK change that stops the agent's matchers from matching shows up as
  a red run within a week, not on the day of the JDK 28 release. It is not a required check.
  The default build and the release are unchanged: Java 27 with `--enable-preview`.

- **The agent says when a JDK's scope classes no longer match what it instruments.** When
  `StructuredTaskScope` or `StructuredTaskScopeImpl` loads but an instrumented method is not
  found in it (say a changed constructor signature), or `StructuredTaskScope.open` returns a
  class other than `StructuredTaskScopeImpl`, the agent prints one `[scope-tracer] WARN cannot
  instrument <class>, the trace will be incomplete: <reason>` line per class, as for a failed
  transformation (#121). Before, the trace was silently partial or empty. Nothing is added to
  `premain` (#130).

### Fixed

- **The agent traces on JDK 28 with `--enable-preview`.** Under the flag JDK 28 serves some of its
  own classes, `java.time.Duration` among them, as preview class files (version 72.65535), which
  the agent's bundled ASM refuses to read. The agent printed `cannot instrument
  java.util.concurrent.StructuredTaskScopeImpl` and recorded only `ScopeOpened`. It now reads such
  a class file as minor version 0, on a copy, when it only needs to describe the type; the class
  it instruments is read and written with its own version, unchanged. A second weekly JDK 28
  early-access job runs the agent's tests with `--enable-preview` (#176).

## [0.5.0] - 2026-11-23

### Known issues

- **JDK 26 and later: a signal during agent start-up can hang the JVM** (reported to OpenJDK; no bug ID yet). A JVM that
  gets SIGTERM in the first ~200 ms of its life, while the agent installs itself, may never
  exit and needs `kill -9` (SIGINT and SIGHUP were not measured). It is a JDK bug in the shutdown
  path that any agent loading many classes in `premain` triggers; a reproducer with no
  scope-tracer code did not hang on JDK 21 (the agent itself needs JDK 27). The agent cannot avoid it in
  this release. `AgentStartupSignalIT` pins the behaviour against a control with no scope-tracer
  code. See the README's agent reference (#167).

### Fixed

- **A scope-tracer jar reached through a manifest `Class-Path` no longer takes over a renamed
  agent jar.** With `-javaagent:agent.jar` and a `-cp` jar whose manifest `Class-Path` listed
  `agent.jar` and then another scope-tracer jar, the agent printed an `ignoring` line with the two
  jars swapped and then `WARN not tracing: agent startup failed: NoClassDefFoundError` (the thin
  jar), or traced from the other fat-jar. The agent now refuses whenever the `-javaagent` jar and
  another scope-tracer jar are both reachable from `-cp`, directly or through manifest
  `Class-Path` attributes, followed through chains as the JVM follows them: one `WARN not
  tracing` line names both jars, the jar whose `Class-Path` listed the other copy, and the two
  fixes, and nothing is traced. `Class-Path: thin.jar agent.jar` now refuses too: it traced only
  by luck, and cannot be told apart from the reverse order. A `Class-Path` that lists only the
  thin jar, or only the `-javaagent` jar, traces as before. Entries are resolved as the JVM
  resolves them, so `file:thin.jar` and jar names with `^`, `[`, `]`, `{` or `}` count, and an
  entry the agent cannot resolve at all (such as `%00`) makes it refuse rather than guess. One
  accepted over-refusal: the `-javaagent` jar listed by a `Class-Path` under another path to the
  same file (`/tmp/.../agent.jar` against `/private/tmp/.../agent.jar`) now refuses, where the
  JVM had appended it and the agent traced. Manifests are read only in that rare layout; a
  renamed jar with no other scope-tracer copy reads none (#158).
- **A renamed agent jar whose path holds `^`, `[`, `]`, `{` or `}` is read correctly.** When
  such a jar was reached through a manifest `Class-Path`, the agent failed with
  `URISyntaxException` and suggested the generic file name; it now reads the jar's path and its
  exact file name (#158).
- **`scope-tracer-demos` is no longer published to Maven Central.** The bundle held it although
  its pom meant to skip it (the property it set is not read by the publishing plugin). 0.3.0 and
  0.4.0 of `scope-tracer-demos` on Central were published by mistake and are not supported; run
  the demos from a checkout. The release's `check` job now builds the bundle with
  `-DskipUpload=true` and fails a release whose bundle holds anything but the parent POM, core,
  analyzer and agent.

### Changed

- **README quick start from the released jars.** The README opens with a real report (the
  gallery's fail-fast report, as `docs/img/readme-report.png`) and a one-command quick start:
  `curl` the agent from the GitHub Release, run a small `Trial.java` under
  `-javaagent:...=record`, and open `trial.html`. Nothing is cloned or built. The analyzer is run
  from its released `-executable` jar without `--enable-preview`, and the agent, analyzer and
  filter reference follows the `TracedScope` and plugin sections; the contributor material
  (building, demos, modules, the plugin build) moved under "Contributing". The landing page's
  trial command is the same block, and `check-release-docs.sh` now fails a release where either
  file lacks the `=record` command at the release version.

### Added

- **Run scope-tracer with JBang, without cloning or building.** `jbang-catalog.json` defines
  two aliases for the latest release: `analyze` turns a `.jfr` recording into an HTML report, and
  `demo` runs a small structured-concurrency program (a failing task, a cancelled sibling and a
  nested scope) with the agent attached and leaves `scope-tracer-demo.jfr` and
  `scope-tracer-demo.html` in the current directory. The demo source is
  `scope-tracer-demos/jbang/ScopeTracerDemo.java`. The release check now requires the catalog and
  the demo source and a literal version on every scope-tracer coordinate in them, rejects any
  `releases/latest` URL, and requires the catalog itself to name a pinned scope-tracer artifact on
  this repository's releases. The demo passes its arguments on to the traced program, and stopping
  it with SIGTERM stops the traced program too.

## [0.4.0] - 2026-11-19

### Added

- **Gallery of join policies.** `docs/gallery/` shows what `StructuredTaskScope` does under
  each join policy on JDK 27 (fail-fast, all-successful, any-successful, a policy that never
  cancels, a custom joiner, a timeout, nested scopes, a task that ignores its interrupt, and the
  order pipeline): the code, what to look for, and the real report the code produced. The page and
  its reports are generated by `GalleryMain` (`java --enable-preview -cp "$JARS"
  com.ionutbanu.scopetracer.demos.GalleryMain`, from the repository root; see "Demos" in the
  README), which refuses a recording that does not show the behaviour it was written to show.
  `GalleryMain --check` runs in CI and fails a pull request that changed the renderer without
  regenerating the reports. `OrderProcessingDemo` is now deterministic: it always declines
  ORD-002, so the example report on the landing page always shows a failed order.
- **Agent `record` argument.** `-javaagent:scope-tracer-agent-<v>-agent.jar=record` makes
  the agent start a JFR recording of its own in `premain`, so no `-XX:StartFlightRecording`
  is needed: when the program exits there is a `.jfr` and its HTML report on disk, and both
  absolute paths are printed on stderr. By default the file is
  `scope-tracer-<pid>-<yyyy_MM_dd_HH_mm_ss>.jfr` in the working directory, never written over
  an existing file; `record=<path>` names the file (or a directory for the default name).
  The recording is named `scope-tracer`, holds only scope-tracer events, and is capped at
  250 MB. A location that cannot be written gives one warning and no recording; the program
  runs and is instrumented as without the argument. Opt-in: without `record` nothing changes.
- **Analyzer `--verbose`.** `analyzer <in.jfr> <out> [--format=json] [--verbose]` shows the
  analyzer's own log lines on stderr at DEBUG and up, with level and logger name, including one
  summary line per parse (events read by type, scopes and tasks, time taken), and adds the
  stack trace to a run that exits 3 or 4. It is the only switch; no system property or
  environment variable turns it on, Logback's own `logback.configurationFile`, `logback.debug`
  and `logback.statusListenerClass` included (the CLI removes every `logback.*` property before
  logging starts, from `-D` or `JAVA_TOOL_OPTIONS`). Options may now come before, between or
  after the two file arguments, each at most once. Two command lines change because of this:
  an input path that starts with `-` must be written with `./` (`./-x.jfr out.html`; bare
  `-x.jfr out.html` now prints the usage and exits 1, where it exited 0), and `--help extra`
  now prints the usage and exits 1, where it exited 2 (`input.jfr not found: --help`).
- **Analyzer warnings a user can act on.** After writing the report the CLI prints one
  `analyzer: warning:` line on stderr for scopes without a close event or tasks without a
  completion event (counted by scope, with both causes: still running when the recording was
  written, or dropped by JFR), and one for a recording with no scope-tracer events at all
  (the agent or `TracedScope` was not used, or `com.ionutbanu.scopetracer.*` was not
  enabled). A recording whose scope-tracer events all lack a `ScopeOpened` gets `holds N
  scope-tracer events but no ScopeOpened event, so the report shows no scopes` instead, with
  its two causes (scopes opened before the recording started, or dropped events). The exit
  code stays 0.
- **Every jar names its version.** All six built jars, the agent fat-jar included, carry
  `Implementation-Title`, `Implementation-Version` and `Implementation-Vendor` in their
  manifest. `Premain-Class`, `Boot-Class-Path` and `Main-Class` are unchanged.

### Changed

- **Release check.** `release.yml` now runs `.github/scripts/check-release-docs.sh X.Y.Z` in a
  `check` job before the Central publish, and fails the release when the README, `docs/`,
  `CONTRIBUTING.md`, the `CHANGELOG.md` heading and link, or spec section 5 `Released:` name a
  version other than the one being released (0.2.0 shipped a README that said 0.1.0). A
  `check_only` dispatch input runs the checks without publishing. A tag with a qualifier such
  as `v0.4.0-rc1` is rejected. Nothing changes for users of the library.
- **Analyzer exit codes are documented as they are.** The codes are unchanged since 0.3.0;
  the `AnalyzerMain` Javadoc, the spec and the README now describe them, and correct the two
  cases the Javadoc got wrong: a non-JFR input exits 3 (not 4) and an output in a missing
  directory exits 2 (not 3). The codes are stable from 0.4.0. A failure while computing the
  warnings, after the report is written, can no longer change the exit code from 0.
- **The analyzer CLI prints only its report line on stdout.** The library's log lines no
  longer reach stdout in Logback's developer format (`09:26:00.199 [main] WARN
  ...JfrParser -- ...`): they are hidden unless `--verbose` is given, and then go to stderr.
  The parser's WARN for incomplete scopes and tasks no longer says the file "may have been cut
  short"; it names both causes. Exit codes, the report line and the HTML and JSON output are
  unchanged.
- **The analyzer no longer brings Logback to library users.** `logback-classic` is now an
  optional dependency of `scope-tracer-analyzer`, bundled only into its `-executable` jar
  together with the CLI's `logback.xml`; the plain jar carries no logging configuration. A
  program that uses the analyzer as a library logs through its own SLF4J binding, and SLF4J no
  longer warns about multiple providers. A project that relied on getting Logback through the
  analyzer must now declare a binding itself.

- **Agent warnings name the cause.** Every `[scope-tracer] WARN` line that names an exception
  now ends in the whole cause chain: `IllegalStateException: Could not install class file
  transformer; caused by UnsupportedOperationException: adding retransformable transformers is
  not supported in this environment`, at most four entries and then `; caused by ...`, each
  type and message cut at 300 characters. A reason is never empty (an anonymous class is shown
  by its binary name, a blank message is left out), line breaks and control characters in a
  reason or in a path in the line's prefix are written as `\n`, `\uXXXX` and so on, and a line
  without a cause and with a plain message is unchanged. One formatter now serves all of them;
  the unused stack-trace `AgentLog.warn` is gone.
- **`verbose` also prints why a report was skipped.** The `[scope-tracer] DEBUG skipping
  auto-HTML: ...` lines now follow the parsed `verbose` argument, as the ByteBuddy listing does:
  `verbose` prints them, `verbose=false` silences them even with
  `-Dscopetracer.agent.verbose=true`, and without the argument (or with a malformed value) the
  property decides, as before. They stay verbose-only. A recording with no scopes now says
  `skipping auto-HTML: no scopes recorded in <file>` instead of `0 scope(s) is below
  min.scopes=1`; one with scopes but fewer than `min.scopes` keeps `<n> scope(s) is below
  min.scopes=<N>`.
- **The agent warns about arguments that did nothing.** An unknown key (`recrod`; keys are
  case-sensitive, so `RECORD` too), a value with no key (`=x`), a `record`, `html` or
  `verbose` value that is not `true`/`false`, a key that needs a value and has none
  (`output.dir=`), `min.scopes` below 1, and `sample.rate` outside 0.0-1.0 now each print one
  `[scope-tracer] WARN` line naming the argument, and the agent carries on with the others.
  `sample.rate=NaN` is rejected (it used to drop every scope silently). Two behaviours change
  for existing users: `verbose=false` now means off (it used to turn verbose on), and
  `record=true` / `record=false` are booleans, no longer a file of that name - `record=false`
  records nothing of the agent's own, and a file called `true` or `false` needs `./true` or
  `./false`. `html=no` and `html=flase` still keep the report, now with a warning.
- **The agent writes the HTML report when the JVM exits.** A recording with a destination
  that is stopped by JVM exit (`-XX:StartFlightRecording=filename=...,dumponexit=true`, or the
  agent's own `record`) now gets its report, as one stopped with `jcmd JFR.stop` always did.
  Before, the report was started on a thread the JVM did not wait for, and none appeared.
  This applies to the README's own 0.3.0 command: it now leaves an `.html` beside the `.jfr`,
  and exit waits while the report is written (about 3 s for 10,000 scopes). `html=false`
  restores the 0.3.0 behaviour; `output.dir`, `output.suffix` and `min.scopes` apply to the
  report at exit as on `JFR.stop`. A report is written to a temporary file and moved into
  place, so it is never left half-written.
- **The agent never aborts JVM startup.** A failure in `premain` (an `output.dir` that is
  not a valid path, for example) is one `[scope-tracer]` warning and loses only what that
  step would have added. Before, the exception left `premain`, which aborts JVM startup.
- **The agent names a scope class it cannot instrument.** When ByteBuddy cannot transform
  `StructuredTaskScope` or `StructuredTaskScopeImpl`, one `[scope-tracer] WARN cannot
  instrument <class>, the trace will be incomplete: <reason>` line per class is printed, at
  most once per JVM and with or without `verbose`; before, the program ran and the recording
  was silently empty or held only `ScopeOpened`. A failing close of the agent's jar after
  instrumenting no longer prints a false `WARN not tracing: instrumentation failed`.
- **IntelliJ plugin:** "Run with Scope Tracer" attaches the agent with `html=false`. The
  plugin shows the trace itself, so no `.html` is written beside its recording and the IDE
  does not wait for one at exit.

### Fixed

- **The analyzer's orphan count no longer reads the file twice.** The `holds N scope-tracer
  events but no ScopeOpened event` count now comes from the read that builds the model, so a
  recording that changes or disappears after `Report written` can no longer turn a complete
  report into exit 3. Output for an unmodified recording is unchanged.
- **A renamed agent jar traces.** The fat-jar's `Boot-Class-Path` names its original file,
  so a copy under another name (`agent.jar`) used to be instrumented but record nothing, with
  no warning. The agent now adds the jar it was loaded from to the bootstrap class path
  itself and prints one `[scope-tracer]` line saying so; arguments, `record`,
  `-XX:StartFlightRecording` and the report work as under the original name. The JVM prints
  its own `Sharing is only supported for boot loader classes because bootstrap classpath has
  been appended` warning in that case; the original name or `-Xbootclasspath/a:<jar>` avoids
  it. If the jar cannot be added, one `WARN not tracing` line names the reason and the fix.
- **Under a renamed agent jar, advice comes from the agent's own jar.** The advice inlined
  into `StructuredTaskScope` used to be read through the system class loader, `-cp` first,
  so an application class named like a scope-tracer advice class was inlined instead of the
  agent's: nothing was traced, or, with another method signature, the program's first
  `StructuredTaskScope.open` threw `ClassFormatError` and the program exited 1. The advice
  bytes are now read from the jar the agent added to the bootstrap class path. If that jar
  cannot be read, one `WARN not tracing` line names it and the agent instruments nothing.
  Nothing changes under the original name or with `-Xbootclasspath/a:`.
- **A scope-tracer jar on `-cp` no longer takes over a renamed agent jar.** With the agent
  under another name (`-javaagent:agent.jar`), a scope-tracer jar also on `-cp` was the one
  the JVM ran: the thin `scope-tracer-agent-<v>.jar` aborted the JVM (exit 134,
  `NoClassDefFoundError: net/bytebuddy/agent/builder/AgentBuilder`), the thin jar with
  ByteBuddy beside it recorded nothing, and another copy of the fat-jar traced but from
  itself. The agent now always adds the `-javaagent` jar to the bootstrap class path and
  traces with it, and prints one `[scope-tracer] ignoring <jar> on the class path: the
  -javaagent jar is <jar>` line when it passes over the copy that started it. When the
  `-javaagent` jar is also on `-cp` together with any other scope-tracer jar, in either order
  (`-cp agent.jar:thin.jar`, `-cp thin.jar:agent.jar`, `-cp a.jar:agent.jar:b.jar`), it cannot
  tell the jars apart: one `WARN not tracing` line
  names the two fixes (the fat-jar's exact original file name, or
  `-Xbootclasspath/a:<jar>`), nothing is traced, and the program runs as without the agent. This needs the jar on `-cp` to be 0.4.0
  or later: a 0.3.x or earlier scope-tracer jar on `-cp` still takes over, because its own
  `premain` is the one the JVM calls. A `-cp` jar whose manifest `Class-Path` lists the
  `-javaagent` jar and then another scope-tracer jar is not handled in this release; it refuses
  from the next one (#158). Nothing changes under the original name.
- **The live demos print jar names that exist.** `LiveServiceDemo` and `LiveOrderProcessingDemo`
  printed `0.1.0-SNAPSHOT` jar paths; they now read the version from their own jar's manifest
  (`<VERSION>` and one line saying so when run from `target/classes` or an IDE) and say the
  paths are relative to the repository root. The demos' Javadoc no longer has `0.1.0-SNAPSHOT`,
  `mvn -pl` without `-am` or `exec:java`, and `FilteringDemo` quotes its `-javaagent:`
  arguments so `zsh` runs them.
- **The package-glob documentation says what is matched.** `com.acme.checkout*` takes
  `com.acme.checkout`, its sub-packages and a sibling such as `com.acme.checkoutx`;
  `com.acme.**` does not take `com.acme` itself; a literal takes one package; no glob means
  "this package and below". README, spec, `ScopeTracerAgent` and `Glob` Javadoc agree, and
  a test pins every row. The "use a literal pattern for a strict prefix" advice was wrong
  and is gone. Glob behaviour is unchanged.

### Dependencies

- gradle/actions/setup-gradle GitHub Action v4 → v6

## [0.3.0] - 2026-11-14

### Added

- **Agent capture filters & sampling.** Five new `-javaagent` arguments let operators
  scope tracing to a subset of `StructuredTaskScope` instances at scope-open time:
  `include.name=<glob>`, `exclude.name=<glob>`, `include.package=<glob>`,
  `exclude.package=<glob>`, and `sample.rate=<0.0-1.0>`. Filtered or sampled-out scopes
  emit **zero** JFR events for their entire lifetime (open, fork, completion, close);
  the existing null-state short-circuits in `ForkAdvice` and `ScopeCloseAdvice` make the
  hot fork/close paths cost-free for excluded scopes.
  Exclude rules win over include rules; sampling is applied last so out-of-scope
  traffic does not consume the sample budget. Glob dialect supports `*`, `**`, `?`
  and is not path-segment aware. Unblocks production deployments at scale where
  unconditional tracing would exhaust JFR per-thread buffers or balloon `.jfr` size.
- **Analyzer JSON output.** `--format=json` (third CLI argument) writes the parsed trace as
  JSON instead of an HTML report, for tools that want the model without loading any
  scope-tracer classes. The IntelliJ plugin is the first consumer.
- **Fork call sites.** `TaskForked` events carry `callSiteClassName`, `callSiteMethodName`
  and `callSiteLine`, captured independently of the task label (also when an explicit
  name is passed to `fork`). `TracedScope` and the agent both stamp them, by the same rule.
  `callSiteClassName` is fully qualified: the JVM binary class name, uncut
  (`com.acme.Plain$Named`). The fields are nullable and absent in recordings made before
  0.3.0; the analyzer's `TaskRecord` and the JSON output expose them as `callSite`. The
  IntelliJ plugin opens the exact class for them, with no chooser, and falls back to the
  task name for recordings without them.
- **IntelliJ plugin (first milestone).** `scope-tracer-plugin/` adds Tools → "Open .jfr
  Recording (Scope Tracer)…", a "Scope Tracer" tool window showing the parsed trace, and
  click-to-source from a task to its fork call site. It runs the bundled analyzer jar as
  a subprocess on a user-configured JDK 27 and parses its JSON, so it needs no
  preview-API classes in the IDE's JVM. Built from source in this release; see the README.
- **Run with Scope Tracer.** Tools → "Run with Scope Tracer" runs the selected Java application
  run configuration with the agent attached and opens the recording in the Scope Tracer tool
  window when the process exits, so no JVM flags need to be written by hand.

### Changed

- **Agent jar.** The agent fat-jar no longer ships `byte-buddy-agent` (the unused
  `shaded/net/bytebuddy/agent/` classes) or its Windows attach DLLs at the jar root, and
  `AgentIsolationIT` now fails on any entry outside `META-INF/` and `com/ionutbanu/scopetracer/`.
- **JDK 27 is required; JDK 26 is no longer supported.** Everything is built with
  `--release 27` (class-file major 71), so the core, agent and analyzer jars do not load on
  JDK 26, and `TracedScope` (the one preview-stamped class) loads only on 27. On JDK 26 the
  build stops at the Maven enforcer. There are no per-JDK artifacts; 0.1.0 and 0.2.0 stay the
  releases for JDK 26, and the recordings they made still parse. The plugin refuses a run
  configuration or an analyzer `java` older than 27 with a message naming 27; the analyzer
  path is saved under a new key, so a JDK 26 path saved by an earlier build is asked for again.
- **`TracedScope` mirrors JDK 27's `StructuredTaskScope` (JEP 533) — breaking.** It has the
  same type parameters, the same four `open` factories with a leading `String name`, and the same
  instance methods, so `StructuredTaskScope.open(...)` becomes `TracedScope.open("name", ...)`
  and nothing else changes:
  - `TracedScope<R>` becomes `TracedScope<T, R, R_X extends Throwable>`. `T` is the tasks'
    result type, so typed joiners compile without casts, and `R_X` is the exception `join()`
    throws: `R join() throws R_X, InterruptedException`. With the built-in joiners `join()` throws
    `java.util.concurrent.ExecutionException` (cause: the failed task's exception), as a plain
    `StructuredTaskScope` on 27 does; `StructuredTaskScope.FailedException` and
    `Joiner.awaitAll()` no longer exist (use `Joiner.allUntil(subtask -> false)`). `fork`'s
    type parameter is `<U extends T>`.
  - The factories are `open(String)`, `open(String, Joiner)`,
    `open(String, UnaryOperator<Configuration>)` (new) and
    `open(String, Joiner, UnaryOperator<Configuration>)` (new). The configuration function runs
    after scope-tracer's defaults (the name and virtual threads), so a thread factory, a timeout
    or a name it sets takes effect; events keep the `name` argument as `scopeName`.
  - `open(String, ThreadFactory)` and `open(String, Joiner, ThreadFactory)` are removed: the JDK
    has no such factories, and next to the new ones they make `open(name, cfg -> ...)`
    ambiguous. Pass the factory through the configuration function instead.
  - The public constructors `TracedScope(String)` and `TracedScope(String, ThreadFactory)` are
    removed, with no deprecation period, because they were a hole: the caller chose `R_X`, so
    `new TracedScope<Void, RuntimeException>("sneaky")` compiled with no `catch` and its `join()`
    threw a checked `ExecutionException` nothing declared. That no longer compiles.
    `new TracedScope<Void>("checkout")` (0.2.0) and `new TracedScope<Void,
    ExecutionException>("checkout")` (0.3.0 snapshots) become `TracedScope.open("checkout")`.
  - `fork(Runnable)` and `isCancelled()` are added, as on `StructuredTaskScope`. `fork(Runnable)`
    emits the same events as `fork(Callable)`, with the calling frame as its name and call site
    (also for a named `Runnable` class, as the agent records it). All three `fork` methods now
    throw `NullPointerException` for a null task before emitting anything, as the JDK's do.

  ```java
  // 0.2.0 (0.3.0 snapshots: new TracedScope<Void, ExecutionException>("checkout"))
  try (var scope = new TracedScope<Void>("checkout")) { ... }
  try (var scope = TracedScope.open("race", Joiner.anySuccessfulOrThrow(), factory)) {
    Response first = (Response) scope.join();
  }

  // 0.3.0
  try (var scope = TracedScope.open("checkout")) { ... }   // join() throws ExecutionException
  try (var scope = TracedScope.open("race", Joiner.<Response>anySuccessfulOrThrow(),
                                    cfg -> cfg.withThreadFactory(factory))) {
    Response first = scope.join();
  }
  ```

### Fixed

- **IntelliJ plugin: "Run with Scope Tracer" traced launches the user did not ask for and leaked
  what it set up.** A run that never started (failed before-run build, cancelled task) left its
  configuration registered, so later ordinary Runs and Debug launches of it got `-javaagent`,
  `--enable-preview` and the JFR options and opened a trace; it also left the message-bus
  subscription, the temp `.jfr` file and the extracted agent jar behind. Now only the Run launch
  started by the action is patched, once, and everything is released when it terminates, fails to
  start or is not patched. Clicking the action again replaces the earlier request.

- **Agent recorded two scopes for `open()` and `open(Joiner)`.** Both overloads call
  `open(Joiner, UnaryOperator)`, and the agent advised all three, so each call emitted two
  `ScopeOpened`: the forks and the close went to the second, and the first stayed in the report
  as an empty scope that never closed (counted as "truncated" by the analyzer). Sampling also
  drew twice for these scopes, so `sample.rate=0.5` kept about 75% of them. The agent now makes
  one decision and emits one `ScopeOpened` per scope, whichever overload is called. 0.1.0 and
  0.2.0 are affected; recordings they made still contain the empty scopes.
- **Analyzer dropped tasks whose `TaskForked` came before `ScopeOpened` in the `.jfr` file.**
  JFR does not write the events of a scope in time order, even those of one thread, and
  `JfrParser` discarded a fork it read before its scope's open event. A report built from a
  real recording could silently lack tasks (and nested scopes could lose their `parent`),
  in 0.1.0 and 0.2.0 too. The parser no longer depends on the position of any event.
- **Attaching the agent silenced the application's SLF4J logging.** The agent fat-jar is on
  the bootstrap class path, which every class loader asks first, and it carried SLF4J (for the
  analyzer's auto-HTML) and ByteBuddy unrelocated, so they replaced the application's own
  copies. Logging loaded by a child class loader (Spring Boot executable jars, servlet
  containers) and SLF4J 1.7 on the class path fell back to `NOPLoggerFactory` and printed
  nothing, SLF4J 2.x on the class path ran on the agent's copy, and an application that sets
  `slf4j.provider` failed at its first log call. SLF4J and ByteBuddy are now relocated under
  `com.ionutbanu.scopetracer.shaded`, the jar exposes no package outside
  `com.ionutbanu.scopetracer`, and the analyzer's own log lines no longer reach the
  application's output.

### Dependencies

- ByteBuddy 1.18.8 → 1.18.17
- Logback 1.5.32 → 1.6.6; SLF4J 2.0.18 → 2.0.20
- JUnit 6.1.0 → 6.1.3
- google-java-format 1.27.0 → 1.36.1; Spotless maven-plugin 3.5.1 → 3.11.0
- maven-surefire-plugin 3.5.5 → 3.6.1; maven-compiler-plugin 3.15.0 → 3.16.0;
  maven-enforcer-plugin 3.6.3 → 3.7.0; maven-jar-plugin 3.5.0 → 3.5.1
- JaCoCo 0.8.14 → 0.8.16; SpotBugs maven plugin 4.9.8.3 → 4.10.5.0
- central-publishing-maven-plugin 0.10.0 → 0.12.0
- maven-shade-plugin now runs with ASM 9.11.1 (`shade.asm.version`) in place of its own
  ASM 9.9.1, which cannot read class-file major 71 (JDK 27); the agent's relocation rewrites
  every class through ASM
- actions/checkout GitHub Action v6 → v7
- New with the IntelliJ plugin's separate Gradle build: IntelliJ Platform Gradle plugin 2.18.1
  (building against IntelliJ IDEA 2025.3.6.1), Gson 2.10.1, JUnit 5.11.0 and AssertJ 3.27.7 for
  its `:model` tests, and the gradle/actions/setup-gradle v4 and actions/setup-java v5 actions in
  the CI job that builds it

## [0.2.0] - 2026-05-24

### Fixed

- Median task-duration calculation in HTML reports was incorrect for even-length
  task lists (it always selected the upper-middle element instead of averaging
  the two middle values). Both the per-scope summary bar and the repeating-scope
  group row are corrected.

### Dependencies

- JUnit 6.0.3 → 6.1.0
- Spotless maven-plugin 3.4.0 → 3.5.1
- central-publishing-maven-plugin 0.9.0 → 0.10.0
- maven-javadoc-plugin 3.11.2 → 3.12.0; maven-source-plugin 3.3.1 → 3.4.0;
  maven-enforcer-plugin 3.6.2 → 3.6.3; maven-gpg-plugin 3.2.7 → 3.2.8
- softprops/action-gh-release GitHub Action v2 → v3

## [0.1.0] - 2026-05-14

### Added
- CI hardening: Jacoco code coverage, SpotBugs static analysis, and Dependabot
  weekly updates for Maven and GitHub Actions.
- `NOTICE` file with attribution required by Apache 2.0.
- Maven Central publishing infrastructure: `release` profile with sources,
  javadoc, GPG signing, and `central-publishing-maven-plugin`.
- `.github/workflows/release.yml` — tag-triggered automated publish to Maven
  Central with a GitHub Release.
- JPMS `module-info.java` descriptors for `scope-tracer-core` and
  `scope-tracer-analyzer` — both modules now declare their `requires` and
  `exports` and work on the module path.
- New `scope-tracer-stress-tests` module with high-concurrency integration tests
  (`HighConcurrencyTracedScopeIT`, `LongRunningScopeIT`, `AgentParallelStressIT`)
  and a dedicated `.github/workflows/stress.yml` CI job.
- `CONTRIBUTING.md` documenting the development workflow and coding conventions.

### Changed
- Surefire `argLine` now prepends `@{argLine}` so the Jacoco agent is attached
  during unit tests.
- **License changed from PolyForm Noncommercial 1.0.0 to Apache 2.0.** The
  library is now free for any use, including commercial.

## [0.1.0-SNAPSHOT]

Initial pre-release. The project is still under active development and the
public API may change without notice until the first tagged release.

### Added

#### `scope-tracer-core`
- `TracedScope<R>` — wraps `java.util.concurrent.StructuredTaskScope` and emits
  six JFR events covering every lifecycle moment: scope opened/closed and task
  forked/succeeded/failed/cancelled.
- Static factories `TracedScope.open(name)` (fail-fast default) and
  `TracedScope.open(name, joiner)` for custom joiners (race / collect-all).
- Globally unique `scopeId` on every event for reliable correlation across
  scopes with the same name and across parent/child nesting.
- `TaskFailedEvent` carries `exceptionType`, `exceptionMessage`, and
  `exceptionStackTrace` for failure analysis.
- Auto-derived task names (`fork(Callable)`) inferred from the callable's class
  or lambda call-site.

#### `scope-tracer-analyzer`
- `JfrParser` reads `.jfr` recordings and builds a `TraceModel` of scopes,
  tasks, outcomes, and parent/child nesting.
- Nesting detection via stable JFR thread IDs (works for unnamed virtual
  threads).
- `HtmlRenderer` produces a self-contained HTML report with inline CSS and SVG
  Gantt timelines per scope.
- Critical-path highlighting: the latest-completing task in an all-successful
  scope is rendered amber with a `← critical path +Xms` annotation.
- Width-aware bar labels — task indices shown only when the rendered bar is
  wide enough to fit them.
- Filtering and summary statistics on the rendered report.
- `AnalyzerMain` CLI entry point and shaded `-executable.jar` artifact.

#### `scope-tracer-agent`
- ByteBuddy-based Java agent that instruments `StructuredTaskScope` at the
  bytecode level, so any JDK 26+ application can be traced without source
  changes (`-javaagent:scope-tracer-agent-*-agent.jar`).
- Auto-HTML generation: any JFR recording started with `filename=` produces an
  HTML report alongside the `.jfr` file when `JFR.stop` is called.
- `AgentConfig` parses agent arguments: `html=false`, `verbose`, `output.dir`,
  `output.suffix`, `min.scopes`.
- Scope-name resolution: `Config.withName(...)` first, falling back to a
  `StackWalker`-based call-site deriver.

#### `scope-tracer-demos`
- Runnable examples: `ParallelFetchDemo`, `FailFastDemo`, `NestedScopesDemo`,
  `OrderProcessingDemo`, `LiveOrderProcessingDemo`, `LiveServiceDemo`,
  `AgentDemo`.
- Each demo writes a `.jfr` recording and an `.html` report to `target/`.

#### Build & docs
- Maven multi-module project under `com.ionutbanu:scope-tracer-*:0.1.0-SNAPSHOT`.
- GitHub Actions CI: build + tests + Spotless style check on every push and PR.
- Spotless with google-java-format 1.27.0 and sortPom.
- maven-enforcer-plugin requires Maven 3.9+ and Java 26+.
- `--enable-preview` enabled project-wide.
- License: PolyForm Noncommercial 1.0.0.
- `docs/jfr-events.md` documents the JFR event schema.

[Unreleased]: https://github.com/ionut-banu/scope-tracer/compare/v0.7.2...HEAD
[0.7.2]: https://github.com/ionut-banu/scope-tracer/compare/v0.7.1...v0.7.2
[0.7.1]: https://github.com/ionut-banu/scope-tracer/compare/v0.7.0...v0.7.1
[0.7.0]: https://github.com/ionut-banu/scope-tracer/compare/v0.6.0...v0.7.0
[0.6.0]: https://github.com/ionut-banu/scope-tracer/compare/v0.5.0...v0.6.0
[0.5.0]: https://github.com/ionut-banu/scope-tracer/compare/v0.4.0...v0.5.0
[0.4.0]: https://github.com/ionut-banu/scope-tracer/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/ionut-banu/scope-tracer/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/ionut-banu/scope-tracer/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/ionut-banu/scope-tracer/compare/v0.1.0-SNAPSHOT...v0.1.0
[0.1.0-SNAPSHOT]: https://github.com/ionut-banu/scope-tracer/releases/tag/v0.1.0-SNAPSHOT
