Decisions made while building. Newest last, one short entry each.

If a decision contradicts `_docs/spec.md`, edit the spec in the same
commit that records the decision here.

The entries dated before 2026-10-02 were reconstructed on that date
from commit history, code comments and the old `CLAUDE.md`, when this
file was created. Their dates are the dates of the commits that made
them. Every entry from 2026-10-02 on is written when the decision is.

---

2026-04-26 - JFR is the transport, not a custom format

Every JDK 26 ships a recorder that is cheap when off, safe on
virtual threads, controllable from `jcmd` on a running process, and
readable with `RecordingFile`. A custom log format would need its own
buffering, its own file handling, and its own way to be switched on
in production. Choosing JFR also means inheriting its one real
weakness - silent drops under per-thread buffer pressure - which §2
of the spec documents rather than works around.

2026-04-26 - Events form a sealed hierarchy in core

The analyzer pattern-matches over `TracedScopeEvent` exhaustively, so
a new event that the analyzer does not handle is a compile error
rather than a silently ignored record. Core carries no JFR-consumer
dependency to make this work.

2026-04-28 - Nesting is detected by JFR thread id and containment

A child scope is opened on its parent task's thread, inside that
task's lifetime. Thread names cannot be the key: unnamed virtual
threads have empty names. The JFR thread id is stable and present on
every event.

2026-04-28 - The agent instruments StructuredTaskScope itself

Wrapping is the cheap path but requires the user to change their
code, and the people most likely to need a trace are looking at code
they did not write. The agent puts its advice on the bootstrap
classpath via `Boot-Class-Path` because `StructuredTaskScope` is a
bootstrap class. ByteBuddy runs in experimental mode until it
officially supports Java 26 class files.

2026-04-30 - scopeId, not scopeName, identifies a scope

Two concurrent scopes with the same name - the normal case for a
request handler - were merged by a name-keyed parser. Every event now
carries a globally unique `scopeId`, and `ParentRef` carries the
parent's id.

2026-05-04 - Fields are only ever added, nullable, behind hasField

`exceptionMessage`, `exceptionStackTrace` and later `taskName` were
added after recordings already existed in the wild. Readers check
`event.hasField` so that a recording from any earlier release still
parses. Renaming or removing a field would break every recording
anyone has kept.

2026-05-06 - Auto-HTML on JFR.stop

People attach the agent to a service and drive JFR with `jcmd`. A
report that appears next to the `.jfr` the moment the recording stops
removes the step most of them would otherwise skip. It is on by
default and turned off with `html=false`.

2026-05-13 - The agent logs through AgentLog, not SLF4J

The agent runs on the bootstrap classloader of someone else's
application. An SLF4J binding there collides with theirs. `AgentLog`
writes `[scope-tracer]`-prefixed lines to stderr and nothing else.

2026-06-02 - Capture filters act at scope open, and drop everything

A filtered scope emits no events for its whole lifetime, rather than
emitting an open and suppressing the rest. Half a scope in a
recording is worse than none, and the existing null-state checks in
fork, close and `TracingCallable` make the excluded path free.
Exclude beats include; sampling runs last so filtered-out traffic
does not consume the sample.

2026-08-07 - The plugin runs the analyzer as a subprocess

The project is compiled with `--enable-preview` for 26, which stamps
every class file so it only loads on that JDK. The IDE runs on JBR,
pinned to 21. So the plugin can never load analyzer classes, not
because of what they use but because of how they were compiled. It
bundles the analyzer's executable jar, runs it on a user-configured
JDK 26 with `--format=json`, and parses the JSON in a plain Java 21
`:model` module. The alternative - a preview-free, lower-target copy
of the parser - would be a second implementation of the same thing.

2026-10-02 - Work is run as an orchestrated team, from historian

Adopted the process from the historian project: an orchestrator
session that dispatches PM, engineer and QA subagents per GitHub
issue, one worktree per issue, a human merging every pull request,
and a reviewer at milestone boundaries. The specification moved from
`CLAUDE.md` into `_docs/spec.md`; `CLAUDE.md` now only includes
`AGENTS.md`. `_docs/` rather than `docs/` because `docs/` is the
published GitHub Pages site.

Adapted where the projects differ: the oracle is the JDK, observed
through real JFR recordings, rather than SQLite; the conformance
count is the total test count; and the worktree hazard is the shared
`~/.m2` repository rather than a shared virtualenv, so `mvn -pl`
always takes `-am`.

2026-10-02 - Milestones: release, then plugin, then dynamic attach

0.3.0 comes first because finished work is sitting unreleased on
`main`, and nobody can adopt what has not shipped. The plugin comes
before dynamic attach because the IDE is where the agent is meant to
reach people, and today the plugin only opens recordings made by
hand. Dynamic attach is the largest agent change and the least
certain, so it goes last.

2026-11-08 - JfrParser stores every event, then assembles the model

`JfrParser` buffered completions and closes that arrived before their
`ScopeOpened` and dropped a `TaskForked` that did. Forks do arrive
first (issue #43; 25 of 60 local stress recordings lost 2 to 31
tasks), so extending the pending buffers to forks would have left the
same position-dependence one event kind at a time. The parser now
records each event under its `scopeId` as it reads it and builds the
model from scopes that have a `ScopeOpened` after the loop; nothing
depends on file order, and the pending buffers are gone. Events of a
scope without a `ScopeOpened`, and completions without a fork, are
still left out (counting them is #68).

2026-11-08 - The open advice acts once per scope instance

Every public static `StructuredTaskScope.open` is advised, and on
JDK 26 `open()` and `open(Joiner)` call `open(Joiner,
UnaryOperator)`, so one call ran `ScopeOpenAdvice` twice: two
`ScopeOpened`, an empty never-closed twin, and two sampling draws
(issue #51). Matching only the overload that does the work would
tie the agent to the JDK's delegation, which changes between
previews (`open(UnaryOperator)` arrives in 27). A per-thread depth
counter was rejected too: an exit that never ran would leave a
thread untraced for good, and a scope opened inside a configuration
function would be hidden. The advice instead claims the returned
instance in a weak identity set on its first exit, the innermost
frame; later exits for the same instance return. A failure after the
claim loses that scope's events, never more.

2026-11-08 - The agent fat-jar relocates SLF4J and ByteBuddy

The fat-jar has to be on the bootstrap class path for the advice, and
every class loader asks the bootstrap loader first, so a third-party
package in the jar replaces the application's copy (issue #50: the
application's SLF4J became the agent's, which looks for providers
only through the system class loader). Excluding SLF4J would not
work: the analyzer, which auto-HTML runs inside the agent, logs
through it, and from the bootstrap path it cannot see the
application's SLF4J. So SLF4J and ByteBuddy are relocated under
`com.ionutbanu.scopetracer.shaded`, and the jar exposes nothing
outside `com.ionutbanu.scopetracer`.

The relocated SLF4J finds no logging backend, and would print its own
"No SLF4J providers were found" warning; a small NOP provider in the
agent module, registered under the relocated service name, keeps it
quiet, so the analyzer's log lines are dropped (routing them to
`AgentLog` is for #68). Bundling `slf4j-nop` would have been a new
dependency for the same twenty lines. SLF4J's `slf4j.*` system
properties are renamed too, because the relocated copy would read the
application's `slf4j.provider`, fail to load that class from the
bootstrap path and break. Relocating ByteBuddy also renames its
`net.bytebuddy.experimental` property, so the agent sets the relocated
name and no longer changes the application's own ByteBuddy. A
two-jar layout (only the advice on the bootstrap path) would avoid
relocation altogether, but is a larger change than this fix needs.

2026-11-13 - The milestones after M2 are re-planned

On 2026-10-16 the milestones were re-planned, and the spec's three
milestones no longer matched them. JDK 27 shipped on 2026-09-15 with
structured concurrency in its seventh preview (JEP 533), and
`TracedScope` built for 26 does not load on it, so M1 became the
first release on JDK 27 (#54) and a new M3 watches JDK 28 early
access, because JEP 543 finalizes the API there without further
change. The project has no outside users yet, so M4 makes the first
minute work and M5 puts the plugin on the Marketplace, where the
IDE's audience is. M6 makes the report say what went wrong, not only
what happened. M7 is 1.0 on JDK 28, the first JDK where structured
concurrency needs no `--enable-preview` (GA March 2027). Dynamic
attach moved from M3 to M8: it is still the largest and least certain
agent change, and loading an agent into a running JVM is planned to
be disallowed by default (JEP 451), so it stays last. The spec's §6
now lists M1 to M8 in that order.

2026-11-13 - Correction: the 2026-08-07 reason was wrong

The 2026-08-07 entry says `--enable-preview` "stamps every class
file". It does not. Measured on the 0.3.0-SNAPSHOT build, bytes 4 to
7 of the class file (minor, then major version): `TracedScope.class`
in core has minor `ffff` (preview) and major `0046`;
`AnalyzerMain.class` in the analyzer and `ScopeTracerAgent.class` in
the agent have minor `0000` and major `0046`. Only `TracedScope`,
which uses the preview API, is stamped. What keeps the analyzer out
of the IDE's JBR 21 is `--release 26` (major version 70), which JBR
21 rejects. The decision stands, the plugin still runs the analyzer
as a subprocess and parses its JSON, and only the reason changes:
the class-file version, not preview stamping.

2026-10-16 - 0.3.0 is the first release on JDK 27; JDK 26 is dropped

JDK 27 ships structured concurrency in its seventh preview (JEP 533),
which changes the API (a third type parameter for the exception
`join()` throws, `ExecutionException` from the built-in joiners,
`Joiner.awaitAll()` gone) and loads preview-stamped class files only
at major 71, so `TracedScope` built for 26 does not load on 27. The
maintainer chose to move everything to 27 and drop 26 rather than
ship a 26 build and follow it with 0.4.0, or keep per-JDK artifacts:
JEP 543 finalizes the API in JDK 28 without further change, so 27 is
the shape 1.0 will have, and one JDK keeps one build, one CI job and
one `TracedScope` signature. The project has no outside users on 26;
0.1.0 and 0.2.0 stay the releases for it, and recordings they made
must still parse (a 0.1.0 fixture was added for that). Done in #54
on 2026-11-13.

maven-shade-plugin 3.6.2, the newest release, depends on ASM 9.9.1,
which cannot read class-file major 71, and the agent's relocation of
SLF4J and ByteBuddy rewrites every class through ASM. Its ASM is
overridden with 9.10.1 in the parent `<pluginManagement>`
(`shade.asm.version`), approved by the maintainer on #54: the version
JaCoCo 0.8.15 and SpotBugs 4.10.3 already use, so the build has one
ASM. An ASM that reads JDK 28 (major 72) is left to #55 together
with whatever JaCoCo and SpotBugs need for 28. ByteBuddy 1.18.11 reads
27 on its own, but `net.bytebuddy.experimental` stays set so a JDK
newer than the ByteBuddy release is still instrumented.

`byte-buddy-agent` is dropped from the agent fat-jar, and from the
parent `<dependencyManagement>`, on 2026-11-13 (#96). Nothing used it:
`premain` hands the JVM-supplied `Instrumentation` to `AgentBuilder`,
which is in `byte-buddy`. It brought 330 `shaded/net/bytebuddy/agent/`
entries and two `attach_hotspot_windows.dll` files at the jar root,
on the bootstrap path, which the old `AgentIsolationIT` check missed
because it only looked at Java package roots. The check now rejects
every entry outside `META-INF/` and `com/ionutbanu/scopetracer/`.
Dynamic attach (#37) decides its own attach mechanism: `agentmain`
receives its `Instrumentation` from the JVM like `premain`, so an
attach tool is needed only on the side that starts the attach, not
in the agent jar.
2026-11-13 - Plugin: which launch is traced, and what a repeated click does

Decided in #88. The state of one "Run with Scope Tracer" request lives
in `TracedRunLifecycle` (`:model`); `RunWithScopeTracerAction`,
`TracedRuns` and `ScopeTracerProgramPatcher` only forward the
platform's callbacks to it and carry out its answers.

How the traced launch is identified. `JavaProgramPatcher
.patchJavaParameters` receives the executor and the run profile, not
the `ExecutionEnvironment`, so at patch time the traced launch cannot
be told from another launch of the same configuration by anything but
the executor. The order of the callbacks was NOT observed in `runIde`
(no GUI where this was built; the maintainer's by-hand QA on the issue
is where it is observed). It was read from the bytecode of the
platform the plugin compiles against, IC 2025.3.6.1 (`lib/app.jar`,
`com.intellij.execution.impl.ExecutionManagerImpl`, `javap -c`):
`startRunProfile` publishes `processStartScheduled(executorId, env)`
first; the 2-argument `processStarting(executorId, env)` is published
inside the starter's lambda, before the runner executes (which is
where the Java command line state builds `JavaParameters` and the
patchers run); the 3-argument `processStarting`/`processStarted` with
the process handler come after the process exists; `processNotStarted`
is reachable from many places after `processStartScheduled`
(before-run failure or cancel, runner exception), so it can arrive
with or without the patcher having run; `processTerminated` comes
from the handler. The logic does not rely on that reading: it is
correct for any order of those six callbacks.

- Only the Run executor (`"Run"`, `DefaultRunExecutor.EXECUTOR_ID`) is
  patched, and only once. A Debug launch is never patched and does not
  consume the request.
- The traced launch is claimed by its execution id from the first
  callback that names a Run launch of the configuration. Callbacks
  with another execution id, executor or configuration change nothing,
  so an ordinary Run overlapping the traced one cannot take its
  recording, nor delete it.
- A second Run launch of the configuration that appears before the
  patcher has been asked cannot be told apart from the traced one at
  patch time, so the request gives up (releases everything, shows one
  warning, nothing is patched) rather than guess. After the patcher
  has run, a second launch is simply not patched.
- A token in the launch's user data was rejected: the patcher does not
  see the environment, so it could not read it.

A repeated click releases the old request and starts a new one; it
does not refuse. The earlier request's subscription, temp file and
agent jar are released, an information notification says its trace
will not be shown, and its process, if one is running, keeps running
untraced from the plugin's side. Refusing was rejected because a
request whose callbacks never arrive (a platform path we did not
read) would then block the action until the IDE restarts; replacing
cannot get stuck. Two live traced runs of one configuration remain
out of scope (they would need one `.jfr` file each).

2026-11-13 - Fork call sites: the agent stamps them, and the class is the binary name

Decided in #86 and #100. `TaskForked`'s `callSiteClassName` is
redefined from the simple class name to the JVM binary class name,
fully qualified and uncut: exactly what `StackFrame.getClassName()` or
`Class.getName()` reports (`com.acme.Plain$Named`, `com.acme.Plain$1`,
the hosting class for a lambda, no dot in the unnamed package).
Nothing is cut at `$` when recording: a reader can always cut, and a
recorded cut cannot be undone. Consumers decide; the plugin resolves a
nested class exactly and falls back to the enclosing named class only
for anonymous and local classes.

Redefining the field is allowed here because it has never been in a
release: 0.1.0 and 0.2.0 have no `callSite*` fields (checked with
`jfr print` on their fixtures), and 0.3.0 is the first release that
has them. The rule that events and fields are never renamed, removed
or redefined applies to them from 0.3.0 on. No fourth field for the
simple name was added; `taskName` keeps the simple name for display.

The agent's `ForkAdvice` now stamps `callSiteClassName`,
`callSiteMethodName` and `callSiteLine` by the same rule as
`TracedScope`, because §1 says a recording does not reveal which
producer made it. Before, agent recordings had the fields (they belong
to core's event) but left them null, so the plugin fell back to
parsing `taskName`. Those recordings were never released either and
still parse, with no call site.

The frame formatting now exists in three copies: core's
`TaskNameDeriver`, the agent's `TaskNameDeriver` and its
`ScopeNameDeriver`. They stay separate here; one shared formatter is
#97. A shared class in core would add a public type to the API and
move code onto the bootstrap classloader, more than this change needs.
`ProducerCallSiteIT` runs one program under each producer and fails
if the two derivers stop agreeing.

2026-11-13 - TracedScope mirrors StructuredTaskScope's public API

`TracedScope` has `StructuredTaskScope`'s type parameters
(`<T, R, R_X extends Throwable>`), its four public static `open`
factories with a leading `String name` and otherwise the same
signatures, and every one of its public instance methods with the same
signature (`fork(Callable)`, `fork(Runnable)`, `join()`,
`isCancelled()`, `close()`). The only additions are
`fork(String, Callable)`, which names a task, and `name()`. A
reflection test compares the two on the running JDK and fails on a
missing or an extra public method. Decided by the maintainer on #95,
#87 and #80, and done in one change for all three.

Why: spec §1 calls `TracedScope` a drop-in wrapper, and it was not
one. `T` was fixed to `Object`, so typed joiners did not compile
without casts (`Joiner.<String>allSuccessfulOrThrow()` was rejected)
and the Javadoc examples needed `(Response) scope.join()`. JEP 543
finalizes the API in JDK 28 without further change, so this is the
shape 1.0 ships, and adding `T` after 0.3.0 would break every declared
`TracedScope` type a second time. A rule settles the API once, rather
than one overload at a time at each review.

What follows from it:

- `T` is added: `TracedScope<R, R_X>` becomes
  `TracedScope<T, R, R_X>`, and `fork`'s method type parameter becomes
  `<U extends T>`, as in the JDK.
- The two public constructors are deleted, not deprecated. They let a
  caller pick an `R_X` the compiler trusted while `join()` threw
  `ExecutionException` past it (an undeclared checked exception, #87).
  A deprecated constructor would keep that hole, there are no outside
  users yet, and 0.3.0 already breaks source compatibility.
- `open(String, UnaryOperator<Configuration>)` and
  `open(String, Joiner, UnaryOperator<Configuration>)` are added
  (#80): under the rule no JDK factory is missing.
- `open(String, ThreadFactory)` and `open(String, Joiner,
  ThreadFactory)` are removed. The JDK has no such factories, and next
  to `open(String, UnaryOperator)` they make `open("x", c -> c)`
  ambiguous, because both parameters are functional interfaces. The
  replacement is `open(name, cfg -> cfg.withThreadFactory(factory))`.
- The caller's configuration function runs after scope-tracer's own
  defaults, `withName(name)` and a virtual-thread factory, so whatever
  it sets is honoured as on a plain scope. Events keep the `name`
  argument as `scopeName` even if the function calls `withName`.
- `fork(Runnable)` and `isCancelled()` are added. `fork(Runnable)` is
  traced like `fork(Callable)`, call site included; `isCancelled()`
  only delegates.
- `fork(Runnable)` takes its name and call site from the calling frame
  even for a named `Runnable` class, where `fork(Callable)` would use
  the class. A plain scope's `fork(Runnable)` wraps the task in a JDK
  lambda before the agent's advice sees it, so the agent records the
  calling frame, and §1 requires the two producers to agree.
  `ProducerCallSiteIT` showed the difference (`NamedRunnable` from
  `TracedScope`, `ProducerCallSiteSubject#forkRunnables:124` from the
  agent) and now checks it. Changing the agent instead was out of
  scope here.

Two extras were kept rather than removed. `fork(String, Callable)` is
how a task gets an explicit name, which the report and the plugin
use. `name()` returns the `name` argument; removing it would break
callers for no gain in the mirror, since an extra method does not stop
`TracedScope` being a drop-in replacement. Both are named in the
reflection test, so any other extra fails it.

The `fork` methods now check for a null task before emitting
`TaskForked`, as the JDK's `fork` does. Before, a null `Callable`
emitted `TaskForked`, was wrapped, and failed inside the task, so
`join()` threw `ExecutionException` where a plain scope's `fork`
throws `NullPointerException`.

2026-11-14 - The agent writes the report at exit, and records on its own with `record`

Decided by the maintainer on #56. Two changes to the agent, one
reason: a first-time user should get a report from one flag.

The report at exit. A `dumponexit` recording reaches `STOPPED` at JVM
exit, and the agent's `FlightRecorderListener` is called then, on
JFR's shutdown hook thread, after the file is written (measured on
Temurin 27.0.1). The listener used to start a new thread for the
report, and the JVM does not wait for a thread started during
shutdown, so no report appeared. It now writes synchronously when the
JVM is shutting down, detected by `Runtime.addShutdownHook` refusing,
which is decided before any hook runs. A flag set by a hook of the
agent's own was rejected: hooks run concurrently and JFR's was seen
both before and after another hook. The synchronous write is why exit
waits for the report (about 3 s for 10,000 scopes, 30 MB of HTML);
there is no timeout, by decision, until that number is shown to
matter. The report is written to a temporary file and moved into
place, so a halt mid-write leaves no partial `.html`. A `kill -9` still leaves the hidden temp file
(#115): the next report in that directory deletes `.<name><suffix>.<hex>.tmp` files over an hour old.
The temp file was not moved to `java.io.tmpdir`: an atomic move needs the same filesystem.

`record` is opt-in. On by default, everyone who already drives JFR
with `jcmd` or `-XX:StartFlightRecording` would get a second recording
and two more files, and the agent cannot tell at `premain` whether
`-XX:StartFlightRecording` was given: no recording exists yet then.
One flag stays one flag: `=record` replaces the JFR option.

The default location is the working directory, as for
`-XX:StartFlightRecording` without `filename=`, and the name follows
JFR's `hotspot-pid-...` convention:
`scope-tracer-<pid>-<yyyy_MM_dd_HH_mm_ss>.jfr`. It is never written
over an existing file; an explicit `record=<path>` is replaced, as
JFR's `filename=` is. `maxsize` is 250 MB, JFR's own default, so a
long-running service cannot fill the disk; there is no argument for
it. `java.io.tmpdir` was the alternative, rejected as harder to find.

The behaviour change for 0.3.0 users - the README's own command now
leaves an `.html` at exit and waits for it - was accepted as the fix
the missing report always was, with `html=false` as the way back. The
plugin's "Run with Scope Tracer" passes `html=false`: it renders the
trace itself, and an unread report would only delay the IDE.

`premain` was also made to never throw, since an exception out of it
aborts JVM startup; every step now catches `Throwable` and warns.

2026-11-14 - A renamed agent jar puts itself on the bootstrap class path

Decided by the maintainer on #113. The fat-jar's `Boot-Class-Path`
names its own original file, which the JVM resolves beside the
`-javaagent` jar and silently skips when it is missing. A renamed
copy (`agent.jar`, a Dockerfile's `COPY`) was therefore loaded by the
application class loader, ByteBuddy still transformed
`StructuredTaskScope`, and every advice call died with a swallowed
`NoClassDefFoundError`: the program ran, `recording to` was printed,
and the `.jfr` was empty.

The agent now fixes it rather than only warning. Renaming a jar is
what build scripts and copy-pastes do, and M4 is "try it in one
minute"; a warning would still have left the first-time user with a
second step. `Boot-Class-Path` stays, so the original name behaves
exactly as before, with no new line. When `ScopeTracerAgent` is not
loaded by the bootstrap loader, its first `premain` appends the jar
found from its code source (not from `-javaagent:` in the JVM's
input arguments, which would load `java.management`) and calls
`premain` again on the bootstrap copy. The first copy does nothing
else: its classes are not the ones the advice sees, and parsing the
arguments there would print every warning twice. It loads `AgentLog`
before the append, because afterwards the application loader would
find the bootstrap copy, whose package-private methods it cannot
call.

The append alone was not enough. `Advice.to(type)` reads the advice
bytes through the class's own loader, and the bootstrap loader serves
no resources from a jar appended at runtime, so the transformation
failed silently. The four `Advice.to` calls now look in the advice
class's loader and then the system class loader, which has every
`-javaagent` jar on its path. A locator over the agent's own file was
the alternative; the bootstrap copy does not know that file's path.

The cost is one line HotSpot prints in the renamed case, `Sharing is
only supported for boot loader classes because bootstrap classpath
has been appended`. The agent cannot suppress it, start-up was not
measurably slower (281 vs 286 ms, median of 7), and it does not touch
what the traced code returns, throws or cancels, which is what
"tracing never changes behaviour" protects. It is accepted and
documented, with the original name or `-Xbootclasspath/a:` as the way
to avoid it. The agent prints one `[scope-tracer]` info line when it
appends, so the JVM's line does not appear unexplained.

2026-11-15 - Agent arguments that do nothing are warned about, not refused (#114)

`-javaagent:...=recrod` used to give a run that looked fine and
recorded nothing, `verbose=false` turned verbose on and `record=false`
wrote a file called `false`. An argument is now either understood or
named in one WARN line, and the agent carries on with the rest. It
does not stop: an exception out of `premain` aborts the JVM, and a
typo in an optional key should not cost the whole trace when the
warning already makes it visible. There is no strict mode.

Keys stay exact. Accepting any case would make a second spelling of
every key permanent, and the unknown-key line lists the known keys,
built from the one list the parser's `switch` also uses, so the fix is
on the same line and adding a key cannot leave the list stale.
`record`, `html` and `verbose` are booleans, ignoring case, the bare
key meaning true; `record=false` is as if absent and silent, so a
build script can write `record=${flag}`, and a file called `true` or
`false` is `record=./true`. A bad boolean keeps the default.
Out-of-range numbers warn and keep the clamped result they always had;
`sample.rate=NaN` is malformed, because NaN survived the clamp and
dropped every scope. Warnings escape control characters and cut a
value at 100 characters, so one is always one line. The unknown-key
line names the key, not the whole token, so a path in the value is not
repeated. Since #113 parsing runs only in the bootstrap copy of the
agent, so each warning appears once, also under a renamed jar.

2026-11-15 - Under a renamed jar, advice bytes come from the agent's own jar (#123)

#113 made the `Advice.to` calls read the advice bytes from the advice
class's loader and then the system class loader. Under a renamed jar
the first finds nothing, so the system class loader answered, and it
searches `-cp` first. QA found that a `-cp` jar with its own
`ScopeOpenAdvice` was inlined into `StructuredTaskScope.open`: its
body ran, and nothing was traced. Grooming measured worse: with an
advice method of another name or descriptor, ByteBuddy takes the
method from the loaded class and the code from the located bytes,
and the JDK rejects the transformed class (`ClassFormatError:
Illegal exception table range`). The program's first `open` throws
and it exits 1. `suppress = Throwable.class` cannot help, because the
class file itself is broken before any advice runs. That breaks
"tracing never changes behaviour".

The #113 alternative, a locator over the agent's own file, is now
taken. It was rejected because the bootstrap copy did not know that
file's path. `BootstrapEntry` does know it, and now hands it over as
an argument of a package-private method of the bootstrap copy,
reached by reflection (both copies are in unnamed modules). No system
property and no public method: nothing new reaches the application.
The second locator under a renamed jar is
`ClassFileLocator.ForJarFile` on that jar. Under the original name
and with `-Xbootclasspath/a:` the bootstrap loader serves the bytes
from the startup boot path, ahead of `-cp`, and the locator is as
before.

If the jar cannot be read when the locator is built, the agent does
not trace: one `WARN not tracing` line naming the jar and the reason.
Falling back to the system class loader would reopen exactly this
hole, and a run that traces nothing with a warning is better than one
that inlines unknown bytes (maintainer, open question 1).

The four `Advice` objects are built once in `premain`, before
`installOn`, and the jar is closed after it (open question 2).
`StructuredTaskScope` loads after `premain` returns, so with
`Advice.to` inside the transformers, closing the jar recorded zero
events with no warning; `Advice.to` reads the bytes when called and
keeps them. A broken advice class now fails at startup with the
existing `instrumentation failed` warning instead of silently at the
first `open`. Under the original name this changes when the bytes are
read, not which, nor anything printed or recorded.

A whole scope-tracer jar on `-cp` under a renamed jar is not covered:
the JVM loads `Premain-Class` through the system class loader, so that
jar's agent runs instead. It needs its own design (#128).

2026-11-15 - A scope class the agent cannot transform is named on one line (#121)

When ByteBuddy could not apply the advice to `StructuredTaskScope`
or `StructuredTaskScopeImpl`, the agent said nothing unless `verbose`
was set: the program ran, and the recording was empty or held only
`ScopeOpened`. That was the one failure in §3's "each step ... logs
one warning line" that did not. A changed JDK is the likely cause,
which is what M3 watches for.

The line is printed with or without `verbose` (maintainer, open
question 3). It is a `warn`, not a debug line: a trace that will be
incomplete is the thing a user needs to know, and under `verbose`
it is the greppable `[scope-tracer]` line next to ByteBuddy's own
report and stack trace, which it does not replace. Its text is
`WARN cannot instrument <class>, the trace will be incomplete:
<reason>` (question 4), not `not tracing`, because when only
`StructuredTaskScopeImpl` fails the scopes are still recorded as
opened.

One line per class, at most once per JVM (question 2). The two
classes fail independently and lose different events, so the name
says which. ByteBuddy reports a class again on every retransformation
(three reports measured with a later agent retransforming twice), so
a listener that printed every report would repeat itself. The state
is one flag per class name in one shared listener; it keeps no
`Class` or `ClassLoader`.

Not covered: a class that loads but in which no advised method
matches (#130), and a transformed class the JVM rejects (#131).
ByteBuddy reports no error for either, so a listener cannot see them.

Closing the jar locator after `installOn` (#123) could throw and
make the step print `not tracing: instrumentation failed` while
tracing was on, or hide the exception that did stop it. A failing
close is now ignored and prints nothing (question 1): it loses one
file handle and nothing else.

## 2026-11-15 - The agent's DEBUG lines follow the verbose argument (#126)

The two `skipping auto-HTML` lines were gated on
`-Dscopetracer.agent.verbose` alone, read once into a constant,
while the ByteBuddy listing followed the parsed `verbose` value
since #114. So `verbose` printed no skip line and `verbose=false`
did not silence it: one switch with two precedence rules, which is
what #114 set out to remove. The lines now follow the parsed value;
the property is the default when the argument is absent or
malformed, and until `start` sets the gate.

They stay verbose-only, not `info` (maintainer): a recording with
`-XX:StartFlightRecording` in a program that opens no scope reaches
the line, and as `info` it would appear for every unrelated
recording. A recording with no scopes now says `no scopes recorded
in <file>`, since `0 scope(s) is below min.scopes=1` reads as a
threshold problem when nothing was recorded. The gate is set in the
bootstrap copy's `start` and is volatile, because the html-gen and
shutdown-hook threads read it. `-Dscopetracer.agent.verbose` stays.

## 2026-11-15 - A WARN reason is the cause chain, one bounded escaped line (#132)

The agent's WARN lines named only the top exception, so a real
`installOn` failure printed ByteBuddy's wrapper (`Could not install
class file transformer`) and dropped the JDK's reason, and a
throwable with an empty simple name or message left the line ending
in `: ` or nothing. Two formatters existed, one a copy in
`BootstrapEntry`, and neither escaped anything but `\n` and `\r`.

One formatter, `AgentLog.describe`, serves all ten lines. It lives in
`AgentLog` because `BootstrapEntry`, which runs from the application
class loader's copy, already pre-loads it before appending the jar,
so no second class crosses the two copies. Maintainer decisions
(2026-11-15): the format is `Type: message; caused by Type: message`,
as Java's own `Caused by:` reads; at most four entries, then `; caused
by ...` (printing only the root would lose the useful middle, such as
`UncheckedIOException: reading t.jfr`); a message equal to the cause's
`toString()` is not printed twice; 300 characters per type or
message, because real `FileSystemException` messages run to about 170
and keep their reason at the end, which #114's 100 would cut; `\n` is
written as `\n` like `AgentConfig.shown` instead of a space; the
binary name is shown only when the simple name is empty, so a line
without a cause is byte-identical to before. Suppressed exceptions
and stack traces are never printed, and the unused
`AgentLog.warn(String, Throwable)` is deleted. Paths in WARN
prefixes are escaped and never cut, because a cut path is useless;
INFO lines keep printing paths raw, as users copy them (#135).

The JDK's answer differs from what grooming expected in one place:
with `--limit-modules java.base,java.instrument`, the lines for
`jdk/jfr/Recording` and `FlightRecorderListener` have no cause. The
agent's classes are on the bootstrap loader, and a class that loader
cannot find is a `NoClassDefFoundError` with no `ClassNotFoundException`
under it; a probe loaded by the application loader sees one. Those
lines stay as they were.

## 2026-11-17 - The CLI's diagnostics are behind --verbose; Logback is optional (#58)

The `-executable` jar bundled Logback with no configuration, so its
root level was DEBUG and its output went to stdout in the developer
format. The one WARN left in `JfrParser` reached stdout with a
timestamp, `[main]` and the logger class, ahead of the report line,
and any later `log.debug` would have printed on every run. Its text
said the file "may have been cut short" when the scope had only been
open at dump time. And `logback-classic` was a compile dependency of
the analyzer library, so a host with its own binding got SLF4J's
"multiple providers" warning and Logback took over its logging.

Maintainer decisions (2026-11-17), all six recommendations accepted:
a `--verbose` flag is the only switch, with no system property or
environment variable, since a flag shows in the usage, matches the
agent's `verbose`, and the only programmatic caller (the plugin) can
edit its argument list; the user-facing lines are printed by
`AnalyzerMain` from the `TraceModel` and the library's SLF4J output is
hidden by default, because showing library WARNs would make every
future log line a user message whether or not it is phrased as one
(under `--verbose` the incomplete warning appears twice, accepted);
the empty-recording warning is part of this, being the likeliest
first-run mistake; `--verbose` gets one DEBUG summary per parse, as
it would otherwise have nothing to show on a healthy recording;
options are accepted in any position, a strict relaxation; and
library users who got Logback through the analyzer lose it, noted in
the CHANGELOG, because choosing the binding is the host's job.

How: Logback is `<optional>`, so Shade still bundles it into the
`-executable` jar, and the CLI's `logback.xml` lives in `src/cli/`
and is added to that jar alone by an `IncludeResourceTransformer`.
A `logback.xml` in the plain jar would configure a library user's
Logback. The file reads its root level from a property that
`AnalyzerMain.main` sets every time, before the first logger is
created, rather than configuring Logback through its API: `AnalyzerMain`
is in the plain jar, whose classes must load without Logback. Because
`main` always overwrites the property, `-D` cannot turn diagnostics
on. An argument starting with `-` (other than `-` alone) is now an
option, so an input path starting with `-` is written `./-x.jfr`.
Exit codes stay as they were, including the two that disagree with
the Javadoc (#138).

## 2026-11-17 - Logback's own properties and orphan-only recordings (#58)

QA found that the previous entry's "`-D` cannot turn diagnostics on"
held only for scope-tracer's property. `logback.configurationFile`
replaced the jar's configuration and logged at DEBUG on stdout, and
`logback.debug` or `logback.statusListenerClass` printed Logback's
status lines on stdout, by `-D` or through `JAVA_TOOL_OPTIONS`.
Maintainer decision: fix the CLI rather than narrow the claim.
`AnalyzerMain.main` now removes every `logback.*` system property
before the first logger exists. Removing the whole prefix, not the
three named, also covers the ones nobody tried; the CLI has no use
for any of them. The variable `LOGBACK_CONFIGURATION_FILE` is not
read by this Logback, as QA measured.

A recording whose scope-tracer events all lack their `ScopeOpened`
(a recording started while scopes were open) was told it "contains
no scope-tracer events", which is false. It now gets its own line,
`holds N scope-tracer events but no ScopeOpened event`, with
wording set in the issue. The count comes from a second
`RecordingFile` pass that runs only when the model has no scopes, so
`TraceModel`, `TraceModelJson` and `JfrParser.parse` are unchanged
and a normal run reads the file once. A model with scopes plus
orphan events gets no orphan line (#68).

Accepted as a consequence of options in any position plus "unknown
option exits 1": a bare `-x.jfr` input now exits 1 (write
`./-x.jfr`), and `--help extra` exits 1 instead of 2. Both are in
the CHANGELOG.

## 2026-11-17 - The orphan count comes from the first read (#142)

#58 counted the six event types in a second `RecordingFile` pass
after the report was written. PM measured (#142, Temurin 27.0.1)
that a recording changed in that window - the CLI's stdout a pipe
filled to 64 KiB, so the `Report written` line blocks - turned a
complete report into exit 3: truncated to 0 bytes, overwritten with
text and deleted all gave `I/O error`, with the 4429-byte report on
disk. Maintainer decision: take the count from the read that builds
the model. `JfrParser.parseCounting`, package-private, returns the
model and the count of the six known types from the per-type
counter the DEBUG line already used; `parse(Path)` delegates to it
and is unchanged, as are `TraceModel` and `TraceModelJson`, so the
plugin is untouched. Nothing is read after `Report written`, and
there is no "warning without N" fallback, which would be dead code.
The catch clauses and exit codes are #138's; the rule that nothing
after `Report written` may change the exit code is recorded there.

## 2026-11-17 - Exit codes: correct the docs, not the codes (#138)

The `AnalyzerMain` Javadoc said 3 was an I/O error and 4 "not a
valid JFR recording", and that 2 was a missing input. The CLI
exits 3 for a non-JFR file and 2 for an output in a missing
directory. PM measured (Temurin 27.0.1) that `v0.3.0` and `main`
give identical codes and first stderr lines for 14 command lines,
so 0.3.0 users already see them. Maintainer decision: keep the
codes, correct the Javadoc, spec section 3 and the README, add no
sixth code for "not a JFR recording", and promise the codes stable
from 0.4.0 (a change needs a decisions entry and a CHANGELOG
"Changed" line).

Why not change the codes: a non-JFR file as 4 needs classifying
`IOException`s by message text, since the JDK has no type for it
and truncation shows up as both 3 and 4; a missing output directory
as 3 changes a code a script may test, and `file not found` is
true. The plugin tests only non-zero. A script treats 3 and 4 alike
as "could not read the recording".

One code change: the warnings are computed after the try whose
catch clauses return 2, 3 and 4, through a package-private seam,
so a failure there cannot change the exit code (#142's rule). The
catch clauses are untouched.

## 2026-11-18 - The demos module has unit tests (#106)

The demos module has unit tests since #106 (`DemoJarsTest`), with
test-scoped junit-jupiter and assertj. Both are managed in the
parent's `<dependencyManagement>`, so no new dependency. This
supersedes #139's "no tests or test dependencies in the demos
module" for the demos module as a whole: #139's rule held for the
demos' logging setup, and the module may now carry tests.

## 2026-11-18 - The release docs check runs in `release.yml` only (#105)

0.2.0 shipped a README that said `<version>0.1.0</version>` and a
`docs/maven-central-setup.md` that said `scope-tracer-core:0.1.0`.
`.github/scripts/check-release-docs.sh X.Y.Z` now fails the release
when a version in README, CONTRIBUTING, `docs/*.md`, `docs/index.html`
or `jbang-catalog.json` is not X.Y.Z, or when the CHANGELOG heading
and link or spec section 5 `Released:` lack it. It runs in the `check`
job of `release.yml`, which `publish` needs, and by hand in
CONTRIBUTING step 2.

Release only, no `main` or PR check: on `main` the POM is a SNAPSHOT
and the README rightly names the last release, so there is nothing to
compare; the release PR opens after the tag is pushed, so a PR check
comes after the point of no return (Central cannot be un-published).
Spec section 4 test counts are not checked: they are a dated
snapshot that changes with every merged issue, and comparing them
needs `verify`, the stress profile and `:model`. README prose such as
the JDK sentence is not checked either. A qualifier tag
(`v0.4.0-rc1`) exits 2; there has never been one. The plugin's
`pluginVersion` and a jar manifest check are not part of it (#151).
`check_only` on `workflow_dispatch` runs the check job alone, the
only way to see it on a real runner without publishing. The `check`
job checks out the dispatched ref (the script) and the tag into
`tagged/` (the docs and POM), so a dry run from `main` can check a tag
that predates the script; on a tag push the two are the same tree.
The script takes the docs root as a second argument and strips CR, so
a CRLF checkout is not a false "Released:" error.

## 2026-11-18 - The -javaagent jar is the last copy the system loader lists (#128)

Under a renamed `-javaagent` jar the JVM loads `Premain-Class`
through the system class loader, which searches `-cp` first, so a
scope-tracer jar on `-cp` supplied the running `ScopeTracerAgent`
and `BootstrapEntry` appended its jar. Two failures followed: the
thin jar aborted the JVM (exit 134) in `getDeclaredMethod("premain")`,
which resolves every method signature of the class and four named
ByteBuddy types; and once past that, the thin jar was appended,
where the bootstrap loader cannot see ByteBuddy, so nothing was
traced. Another fat-jar copy on `-cp` traced, but from itself.

Decided: every ByteBuddy use moves to a nested class of
`ScopeTracerAgent`, with a unit test on its declared methods' types;
and `BootstrapEntry` appends the last copy of `ScopeTracerAgent.class`
that `ClassLoader.getSystemResources` lists. The JVM appends the
`-javaagent` jar after the `-cp` entries and their `Class-Path` jars,
and measured on Temurin 27.0.1 it was last for a renamed jar, a
symbolic link, a relative path, `JAVA_TOOL_OPTIONS` and a `-cp`
wildcard. It needs no JVM arguments and no `java.management`. The
JVM does not append a jar already on the path, so when the
`-javaagent` jar is also on `-cp` the last copy is a `-cp` jar.
When the last copy is an entry of `java.class.path` and not the
running copy, the agent refuses with one `WARN not tracing` line.
That covers the `-javaagent` jar on `-cp` together with any other
scope-tracer jar, in either order (`a:agent:b`, `agent:thin`,
`thin:agent`), and the rename hint names the file from the running
jar's manifest, or the last copy's. A second layout the rule does
not read, found by QA: a `-cp` jar whose manifest `Class-Path` lists
the `-javaagent` jar and then another scope-tracer jar. The last
copy is that other jar, which is not a `java.class.path` entry, so
the agent chooses it. Known and not handled here; #158 is the
follow-up. A wrong guess would instrument with the wrong jar,
which is the bug; the maintainer chose to refuse. When the copies
cannot be listed or read, the running copy's jar is used, as before.

Measured and not adopted: the running class's `CodeSource` (the bug
itself); `Launcher-Agent` (read only for `java -jar`, not for
`-javaagent`); a `Premain-Class` unique per jar (the jar is renamed
after it is built, and the failing pairs are a thin and a fat jar of
one version, with the same class names); `ProcessHandle` arguments
(no `JAVA_TOOL_OPTIONS` or `@argfiles`, can be empty in a container,
and the JVM-arguments route #113 ruled out); making the class
loadable alone (no abort, but the thin rows do not trace and the
fat-jar row traces from the wrong jar; it is what the design falls
back to). A 0.3.x or earlier scope-tracer jar on `-cp` still takes
over, because its own `premain` runs: documented, not fixed. The
new `ignoring` info line is kept, printed only when the agent passes
over the running copy.

## 2026-11-18 - The gallery is generated, by TracedScope, and checked in CI (#59)

`docs/gallery/` shows what each join policy does as real reports.
Decided with the maintainer: `TracedScope` produces them (every task
can be named; the agent labels lambdas `Class#method:line` and needs a
JVM per scenario; the same shapes were measured under both); the page
is generated from a template resource plus per-scenario text, with
snippets cut from the scenarios' source between `gallery:begin` and
`gallery:end` markers, so a snippet cannot differ from the code that
ran; one file per report in a lazy `<iframe src>` (a report is a whole
document with global CSS and element ids, so inlining breaks it).
`GalleryMain` refuses a recording whose shape differs from the one the
scenario declares (retried at most 3 times, then exit 1, nothing
written): decisive events are at least 150 ms after open and 100 ms
apart, so a descheduled main thread cannot reorder them. The one
exception is ignores-interrupt, whose failure is at about 60 ms: its
criterion wants the failure and the cancelled sibling within 100 ms of
the start, and a main thread stalled more than about 60 ms between two
forks can leave `stubborn` unforked, which the gate rejects and retries. `--check`
compares each report after dropping times, thread names, SVG, JDK
frames and the order of sibling child scopes; the critical-path note
stays as a placeholder (it must be present, on the same row), except
in order-processing, where two tasks of a scope can finish within
milliseconds and the note may sit on either row, so only its presence
per scope is compared;
it is a CI step and not part of `verify`, so a timing flake cannot
fail the build. `OrderProcessingDemo` draws from generators seeded
from order id and step, so ORD-002 is always the declined order and
`#scope-2` on the landing page always opens on it. The joiner's name
on `ScopeOpened` is out of scope (#156).

## 2026-11-19 - README leads with a report and a one-command trial (#60)

The README's first element is a screenshot of the gallery's fail-fast
report, not a new illustration: it is the real renderer's output, the
report already says what the tool is, and a gallery report cannot
drift from the renderer silently. A PNG cannot be compared byte for
byte (times and thread names change each run), so
`readme-image.sh` writes the SHA-256 of the report it was shot from
beside the PNG and `--check`, which needs no Chrome, runs in CI
beside `GalleryMain --check`: regenerating the gallery without
shooting the image again fails the pull request. The order-processing
report was not used: shot at `#scope-2` it is blank in headless Chrome.

The quick start is a self-contained trial (a `Trial.java` heredoc with
a succeeding, a failing and a slow task, run under
`-javaagent:...=record`), not `<your-classpath> com.example.MyApp`:
it is the only form that runs as written and ends in a report in
seconds, with nothing cloned and no Maven. The own-program form
follows it. The landing page carries the same block, and
`check-release-docs.sh` checks that both files hold the `=record`
command at the release version. The quick start is for a POSIX shell;
Windows is untested and says so. The README's license badge became
plain text, so nothing in the first screen depends on shields.io
reaching GitHub.

The order is quick start, what the report shows, `TracedScope`, the
plugin, reference, contributing: the agent leads because spec section 1
makes the agent and the IDE the primary experience, `TracedScope`
follows, and building from source is for contributors, so it comes
last. The agent and analyzer reference stays in the README (under
"Reference") rather than moving to `docs/*.md`; the "Demos" heading
keeps its name because `AGENTS.md` and `CONTRIBUTING.md` cite it.

## 2026-11-19 - The Central bundle is checked, and demos opt out with skipPublishing (#162)

`scope-tracer-demos` 0.3.0 and 0.4.0 reached Maven Central although its pom said it should not.
The pom set `maven.deploy.skip`, which belongs to maven-deploy-plugin and is ignored because the
central-publishing extension replaces that plugin, and `central.publishing.skip`, which is not a
parameter of the plugin at all (absent from the 0.12.0 `plugin.xml`). The extension stages every
reactor module's artifacts. The stress tests were safe only by accident: they are a `-Pstress`
module, so `mvn -P release deploy` never had them in the reactor, and `-P release,stress` would
have bundled them.

The parameter the plugin reads is `skipPublishing`, so both poms set that property. Central never
deletes a release, so the old demos artifacts stay; the README does not mention them (nobody
links them), and the CHANGELOG says they were published by mistake and are unsupported.

A property that nothing reads fails silently, so the release also checks the result.
`.github/scripts/check-release-bundle.sh` fails when the bundle holds an artifactId other than
the parent, core, analyzer and agent, or lacks one of them. It runs in the `check` job, on every
tag push and on `check_only`, after a `mvn -P release deploy -DskipUpload=true` of the tag that
needs no credentials and no signing key. It cannot run in `publish`: the extension builds and
uploads in one `deploy`, so a check there would need a second build after the upload. It is not a
pull request check: on `main` the version is a SNAPSHOT and the plugin stages nothing. Local runs
of the release profile install into the local repository, so they use a scratch
`-Dmaven.repo.local`.

## 2026-11-19 - JBang catalog: pinned aliases, a demo that relaunches itself (#57)

`jbang-catalog.json` at the repository root has two aliases, `analyze`
and `demo`, so `jbang demo@ionut-banu/scope-tracer` runs without a
clone or a build. Decided with the maintainer: the aliases name the
latest release and move only in the release commit (a bare
`group:artifact` would move under users, and `main` must never name an
artifact that is not on Central); `check-release-docs.sh` requires the
catalog and the demo source and a literal version on every scope-tracer
coordinate in them. Both need JDK 27+, the demo with `--enable-preview`;
JBang downloads JDK 27 itself when the machine has none (measured with
JBang 0.143.0: 296 MB, 12 s, into JBang's own cache). The demo is one
source file using only the JDK, so no change to `TracedScope` or the
analyzer can break it.

Measured with a real JBang 0.143.0 run, against what the issue assumed:
the alias key `java-agents` is read from the catalog but ignored when
the alias runs (no `-javaagent` reaches the JVM, with a GAV, a path or
a URL), and `//JAVAAGENT` in a source does not attach an external agent
(it marks the file itself as an agent and splits its value on `=`, so
`record=<path>` cannot be written either). Only the CLI flag
`--javaagent` works, and an alias cannot add CLI flags. So the demo has
`//DEPS com.ionutbanu:scope-tracer-agent:X.Y.Z:agent`, which puts the
agent jar on its class path, and starts itself a second time in a
child JVM with `-javaagent:<that jar>=record=scope-tracer-demo.jfr`
(scope-tracer's own jars left off the child's class path), which keeps
the fixed file name. The `analyze` alias takes the release asset URL,
not a Maven coordinate: JBang adds the pom's dependencies (`scope-tracer-core`
and a second `slf4j-api`) after the already self-contained
`-executable` jar. Cost: JBang asks the user once to trust the
`github.com/.../releases/download/` URL for `analyze`.

## 2026-11-20 - A signal during agent start-up can hang JDK 26+; documented, not fixed (#167)

QA found that a JVM with the agent attached that gets SIGTERM in its first ~200 ms
can hang until `kill -9`. Measured on macOS arm64 (Temurin 27.0.1, Temurin 26+35,
Azul Zulu 21.0.11). It is a JDK bug: the thread that exits the JVM sits in
`JVM_Halt` -> `before_exit` -> `JvmtiExport::post_vm_death` waiting for the JVMTI
callback that is `premain`, and `premain`, defining a class, waits for a
deoptimization handshake that needs the exiting thread. A standalone agent with no
scope-tracer code that loads many `java.base` classes hangs the same way. JDK 26
is affected; a JDK-only reproducer did not hang on Azul Zulu 21 (the agent itself
needs JDK 27, so it was not run there). Only SIGTERM was measured.

Not what the issue first assumed: the agent retransforms nothing at `premain`
today (877 classes loaded, neither `StructuredTaskScope` nor its impl among them;
`REDEFINE COMPLETE 0 batch(es)`), so narrowing the retransformation does nothing.
What matters is how long `premain` keeps loading classes.

Decision: document the limit (README agent reference, spec section 3, the
`ScopeTracerAgent` Javadoc, CHANGELOG known issues), pin it with an IT, and do not
change the agent. Wording says "JDK 26 and later", not "27.0.1 only". The bug id
is a placeholder (`JDK-XXXXXXX`) until the maintainer gets one from OpenJDK.
The occasional hangs a signal at 250-300 ms showed are not understood and are
left out of the wording.

Prototyped and rejected, all from `main`: (1) lazy install - `premain` only
registers a transformer and ByteBuddy is built on the first `StructuredTaskScope`
load: the hang moves to that load, `record` still hangs in `premain`, and an
already-loaded `StructuredTaskScope` is missed; (2) installing on a background
thread with the transformer waiting for it: still hangs; (3) swallowing SIGTERM,
SIGINT and SIGHUP with `sun.misc.Signal` during `premain`, then re-raising: the
re-raised exit races the launcher's main-class load and hangs. A
`java.lang.classfile` rewrite without ByteBuddy was not tried; it is a redesign.
Revisit if OpenJDK answers "won't fix".

The IT is differential, because a signal sent after a delay is a race and
`Thread.sleep` is not allowed. A test-only gate agent, first on the command line,
blocks in a native `System.in.read()` at the first load of a class with the real
agent's package prefix. That load happens while the agent's `Premain-Class` is
loaded, just before `premain` is entered, not inside it. The test is still valid:
the JVM is paused in the agent's start-up with the JVMTI start-up callbacks
running, and the unmodified agent hung 22 of 22 gated runs. A gate in the gate
agent's own `premain` does not work, since a second agent is never started once
shutdown has begun. The test
sends SIGTERM, waits for the gate's shutdown hook to print `GATE-HOOK`, and
releases the gate. A control child (gate plus an agent that loads many
`java.base` classes) says whether this JDK has the bug: if the control exits, the real agent
must exit within 15 s; if the control hangs, the JDK is at fault and the test
passes, printing `JDK shutdown hang present: <java.version>`. A red build that
cannot be fixed would be `@Disabled` in another form.

## 2026-11-22 - Release docs guards ignore what a reader cannot see; the PNG is pinned (#157)

Found by QA on #60 and measured on `main` at 9d588e1: six guards passed for the wrong reason.
A download URL or a README snippet inside an HTML comment satisfied "is it present"; a deleted
`docs/index.html` was skipped; the README half of the `=record` guard was satisfied by a
different line ("Trace your own program"); an emptied PNG matched its sidecar, which hashed only
the report; an upper-case hex sidecar failed with a misleading "report changed".

Decided: "is it present" guards read the page with HTML comments stripped (a small awk state
machine, one output line per input line); the stale-version scans keep the raw file, so a stale
version in a comment still fails. `docs/index.html` is required. The quick start block (first
bash fence under `## Quick start`) and the trial block (first `<pre>`, entities decoded) are
found by position, not by a marker comment, must each carry the `=record` command, and must be
equal; a renamed heading fails loudly with its own message. The sidecar
`docs/img/readme-report.source` is two `sha256sum`-format rows (report, PNG), found by path and
compared in lower case; an empty or malformed one says "no valid SHA-256 row", not "changed".
Rejected: a PNG signature check (the hash covers empty, truncated and edited files), a marker
comment, an `href` requirement (the real page names the URL in plain text in a `<pre>`), and
making `docs/*.md` a fixed list (those files carry no version a reader copies). The committed
sidecar was migrated without re-shooting the PNG.

## 2026-11-22 - A last copy reachable through a manifest Class-Path refuses (#158)

This supersedes the 2026-11-18 entry's "Known and not handled here;
#158 is the follow-up." The layout is now handled.

The #128 rule, "the last copy of `ScopeTracerAgent.class` is the
`-javaagent` jar unless it is a `java.class.path` entry", rested on
the JVM appending the `-javaagent` jar. Measured on Temurin 27.0.1,
it does not append a jar that is already reachable through a `-cp`
jar's manifest `Class-Path` either. With `Class-Path: agent.jar
thin.jar` the system loader lists exactly `[agent.jar, thin.jar]`:
the last copy is the thin jar, which is not an entry, so the agent
printed `ignoring agent.jar ... the -javaagent jar is thin.jar`,
appended the thin jar and failed with `NoClassDefFoundError`; with
another fat-jar in place of the thin one, it traced from that jar.

Decided: only when the last copy is not the running copy, and is
not a `-cp` entry, `BootstrapEntry.chooseJar` expands
`java.class.path` through every jar's manifest `Class-Path`, breadth
first, each file once by real path, with the JVM's resolution rules
(space-separated URLs relative to the listing jar; `./`, `../`,
absolute, `file:` and `%20` resolve; a raw space, a backslash, a
directory, `*` and `http:` find nothing; a missing entry is
skipped). A reachable last copy refuses with the existing `WARN not
tracing` line plus `(listed by the Class-Path of <jar>)`; an
unreachable one was appended by the JVM, so it is the `-javaagent`
jar, as before. Comparing positions alone cannot work: `[agent,
thin]` and `[thin, agent]` look the same whichever jar is the
`-javaagent` one.

The maintainer's three answers on the issue: `Class-Path: thin.jar
agent.jar`, which traced by luck, refuses, as `-cp
thin.jar:agent.jar` does since #128; the expansion has no size or
depth cap, because each file is read once, errors are swallowed per
entry, and it runs only in the layout that would otherwise be wrong;
and the refusal names the listing jar, so the fix is findable in a
chain. A failure of the walk as a whole keeps the pre-#158 answer
(the last copy). The common case, a renamed jar with no other
scope-tracer copy, reads no manifest, so #167's start-up window does
not widen: with a `-cp` jar listing 400 real jars from `~/.m2`, 11
runs each, the median was 379 ms under the original name, 374 ms
renamed, and 422 ms in a layout that forced the expansion.

## 2026-11-23 - Class-Path entries are resolved with java.net.URL, as the JVM does (#158)

QA on #158 found that the 2026-11-22 resolver, built on
`new URI(entry)` and `Path.of(uri)`, dropped entries the JVM follows.
Measured on Temurin 27.0.1 with a probe that prints
`getSystemResources`: `file:thin.jar` and `FILE:thin.jar` (relative
to the listing jar), names with `^ [ ] { }`, `t.jar#frag` (the
fragment is dropped) and `t.jar?q` (a file of that name). In those
layouts the agent still printed the swapped `ignoring` line, or
traced from another fat-jar. `jarOf` and the running jar's code
source had the same hole. A running jar at `odd/a^b.jar` refused
with `URISyntaxException` and the generic file name, a #128 bug.

Decided by the maintainer: each entry is `new URL(<listing jar's
URL>, entry)`, as `URLClassPath` does, and a `file:` URL is decoded
to a path the way `ParseUtil.decode` does (`%XX` as UTF-8, the
query kept, the fragment dropped, a `file:` URL on another host
naming nothing on Unix). The copies' `jar:file:` URLs and the code
source go through the same decoding. An entry that still cannot be
resolved, such as `%00` (rejected by `Path.of`) or a malformed
escape, counts as reachable, so the agent refuses rather than
guesses. The JVM skips those entries, so this is a deliberate
over-refusal for a manifest nobody writes on purpose. A jar that
lists the copy for certain is named in the refusal ahead of one with
an unresolvable entry.

Accepted over-refusal: copies are compared by real path, but the JVM
drops a duplicate only when its URL string is the same. With
`Class-Path: thin.jar /tmp/.../agent.jar` and the same jar as
`-javaagent` through `/private/tmp`, the JVM appends it again and
main traced. The agent now refuses. That is conservative and
consistent with refusing `thin.jar agent.jar`, and the spec says so.

## 2026-11-23: neutral wording for the unfiled JDK bug ID (#173)

The `JDK-XXXXXXX` placeholder is replaced with "reported to OpenJDK; no
bug ID yet" in the README, CHANGELOG, spec, `ScopeTracerAgent` Javadoc and
`AgentStartupSignalIT`, for the 0.5.0 release. The real ID will be added
once OpenJDK assigns one.

## 2026-11-23 - The JDK 28 early-access build runs without --enable-preview (#55)

A weekly job builds and tests scope-tracer on the newest JDK 28 EA
build, to catch a JDK change that stops the agent's matchers from
matching months before 28 GA. It runs under an explicit `-Pjdk-ea`
profile that targets the running JDK (`--release 28`) and passes
`--enable-preview` nowhere: not to javac, not in the surefire and
failsafe `argLine`s, not to the child JVMs and javac runs the tests
start (they read `scopetracer.test.preview`, set by the POM).

Why not keep the flag, measured on OpenJDK 28-ea+25 while grooming:
javac 28 cannot target 27 with `--enable-preview`, and classes built
as 71.65535 do not load on 28. With `--release 28 --enable-preview`,
value classes are in preview, so javac stamps every class that
touches `Record`, `Optional` or a box type 72.65535 (on 27 only the
classes that use `StructuredTaskScope` are stamped). ASM 9.11.1, the
newest, rejects 72.65535, so Shade and SpotBugs fail and no agent IT
runs. On 28 `StructuredTaskScope` is final (JEP 543) and needs no
flag. Without the flag everywhere, `verify` passes with the same 878
tests as on 27.

Decided by the maintainer: the AGENTS.md rule that `--enable-preview`
is never disabled gains this one exception. The profile is explicit
only, never activated by the JDK version, so a release cannot be cut
by accident without the flag; automatic activation belongs with #70,
when 28 becomes the default. The profile's own enforcer rule refuses
a JDK older than 28, so it never runs tests against 27 without the
preview flag. Temurin `28-ea` through `setup-java@v5`, weekly on
Saturday 06:17 UTC plus `workflow_dispatch` and pull requests that
change the workflow file. A red run is reported by GitHub's cron
mail and the step summary; nothing opens an issue. The agent on 28
with `--enable-preview` (class file 72.65535 in the instrumented
`StructuredTaskScopeImpl`) is a separate defect, #176.


## 2026-11-23 - A scope class that no advice matches is named at transformation time (#130)

On a JDK whose `StructuredTaskScope` classes still load but changed,
ByteBuddy reports a transformation in which a method matcher missed
as a success, exactly like a good one, and a renamed
`StructuredTaskScopeImpl` is never transformed at all. Measured on
Temurin 27.0.1 with the class bytes rewritten through
`--patch-module java.base`: a 4th constructor parameter lost the
configured name, and a renamed impl left only `ScopeOpened`, both with
no line. #121's `onError` never fired.

Decided by the maintainer, following the PM's recommendations:

- **When.** At transformation time, in an `AgentBuilder.Listener`
  (`MatcherMissListener.onTransformation`) installed beside #121's,
  with or without `verbose`. `premain` does nothing new. The PM's
  prototypes, median wall time of 25 interleaved runs: a plain `main`
  took 191.2 ms with no check, 190.5 ms with this approach (A), 194.8
  ms with a `TypePool` check in `premain` (B) and 220.4 ms with
  `Class.forName` in `premain` (C). B also described the unpatched class
  file in `jrt:/` and missed the rename; C loads both classes inside
  `premain`, which widens #167's SIGTERM window.
- **How it counts.** The four advice matchers are the same objects the
  agent weaves with (`MatcherMissListener.OPEN`, `CONSTRUCTOR`, `FORK`,
  `CLOSE`), and the listener applies them, with `not(isAbstract())`,
  to the declared methods of the type ByteBuddy just transformed. The
  issue suggested wrapping the matchers to count as ByteBuddy calls
  them; the engineer applied them again in the listener instead,
  because then nothing in the weaving path changes, no per-thread
  state has to carry counts from the matcher to the listener, and the
  decision is a function of a `TypeDescription` that a unit test can
  build. For `REDEFINE`, the methods ByteBuddy's `Advice` matches are
  that type's declared methods, so the answer is the same. On
  `StructuredTaskScope` only `open` is checked: `fork` and `close` are
  abstract there on JDK 27, and the advice weaves nothing into them.
- **A renamed impl.** Checked on the first `open` in the JVM
  (`FirstOpenCheck`, called from `ScopeOpenAdvice` before the filter),
  by comparing the returned scope's class name with
  `java.util.concurrent.StructuredTaskScopeImpl`. Rejected: checking
  `StructuredTaskScope`'s permitted subtypes when it is transformed,
  which depends on the interface staying sealed. The check costs one
  volatile read per `open` after the first.
- **The line.** #121's prefix, `WARN cannot instrument <class>, the
  trace will be incomplete: `, so one grep finds every kind of failure,
  with `no method matched <advice>` (several joined with `, `) or
  `StructuredTaskScope.open returned it, and the agent instruments only
  java.util.concurrent.StructuredTaskScopeImpl`. All three reporters
  share one set of class names (`CannotInstrument`), so a class gets at
  most one `cannot instrument` line whichever fires first. No JDK
  version in the line.
- **Not done.** An advice that matches more methods than on JDK 27 is
  not reported, and a change that every matcher still matches (V2,
  `fork(Runnable)` no longer delegating) is left to the agent ITs on
  the new JDK (#55).


## 2026-11-23 - The agent's type pool reads JDK 28's preview class files (#176)

On JDK 28 EA (measured on 28-ea+25) with `--enable-preview`, the agent
printed `cannot instrument java.util.concurrent.StructuredTaskScopeImpl
... Unsupported class file version 72.65535` and recorded only
`ScopeOpened`. The instrumented class is 72.0. The failing class file
is the `java.base/META-INF/preview` variant of `java.time.Duration`,
which the JVM serves under the flag and which ByteBuddy's `TypePool`
reads to validate `StructuredTaskScopeImpl.scheduleTimeout(Duration)`.
ASM rejects 72.65535 on purpose until it supports value classes (ASM
!473). ByteBuddy's experimental property, which `premain` already
sets, does not apply: `ClassFileVersion` reads the minor version as a
signed `short`, so 72.65535 compares as older than 72.0.

Decided by the maintainer, following the PM's recommendations:

- **The fix: (a).** A class reader for the agent's `TypePool` only
  (`PreviewClassFileReader`), which clears a `0xFFFF` minor version on
  a copy of the bytes and hands every other version to
  `AsmClassReader.Factory.Default.ASM_ONLY` unchanged. Its one-argument
  `make`, the one `TypePool.Default` calls, passes
  `OpenedClassReader.EXPERIMENTAL`, so a 73.65535 class file has only
  its minor cleared and then takes ByteBuddy's own experimental path;
  the PM's prototype passed `false`, which would have refused it. The
  pool is ByteBuddy's `PoolStrategy.Default.FAST` otherwise (lazy
  resolution, `ReaderMode.FAST`). Public ByteBuddy API, no dependency,
  no system property. With it, all agent ITs pass on 28 with
  `--enable-preview` in the child JVMs; without it, 36 of 48 in
  `ScopeTracerAgentIT` and `ScopeTracerAgentFilterIT` fail.
- **Rejected:** turning off ByteBuddy's type validation (works only
  because validation is today the one step that resolves `Duration`,
  and drops a check on every JDK); ByteBuddy's ClassFile-API reader
  (not in the fat-jar, never selected on the bootstrap loader, and
  ByteBuddy #1927 reports a VerifyError in that mode); patching
  through an ASM visitor wrapper (ASM rejects the version in
  `ClassReader`'s constructor, before any visitor); waiting for
  upstream (no date); documenting only (every plugin run on 28 adds
  `--enable-preview`, so all of them would stay broken).
- **Never the transformed class.** The `ByteBuddy` instance keeps its
  default reader, so the class being transformed is read and written
  with its own version. If a JDK ships a preview variant of a scope
  class itself, the agent prints today's `cannot instrument` line.
- **CI.** A second job in `jdk-ea.yml` runs the agent module on 28 EA
  with `-Dscopetracer.test.preview=true`, weekly, beside #55's job,
  which stays without the flag. It uploads its reports under its own
  artifact name, so a run in which both jobs fail keeps both.
- **README.** One Requirements bullet for 0.5.0 and earlier on 28
  with the flag, with both measured workarounds (drop the flag, or
  `-Dcom.ionutbanu.scopetracer.shaded.net.bytebuddy.validation=false`).
  A wider JDK 28 section is #70.
- **No hint in the WARN line**, as #130 decided.
- **Upstream.** The maintainer may file a ByteBuddy issue about the
  signed minor comparison; nothing here waits on it.

## 2026-11-24 - The plugin's version is the Maven version (#151)

- **Decision.** `scope-tracer-plugin` takes its version from the
  parent POM, the same value it already reads as `analyzerVersion`.
  `gradle.properties` has no `pluginVersion`. The zip bundles that
  exact analyzer and agent, so one number names one set of bits and the
  release's `mvn versions:set` is the only bump.
- **Cost.** A plugin-only fix is a patch release of every artifact,
  and the Marketplace refuses the same version twice, so a re-release
  needs a new patch version.
- **Change notes.** Generated in `build.gradle.kts`: a link to the
  GitHub Release and to the tagged `CHANGELOG.md`; a `-SNAPSHOT` links
  `[Unreleased]`. Rendering the section would need a changelog plugin,
  which the maintainer declined.
- **Alternative rejected.** An independent plugin version needs its own
  bump, its own tag check and a bundled-analyzer mapping.

## 2026-11-24 - The plugin supports IntelliJ IDEA 2026.3 and later (#120)

`./gradlew runIde` against 2025.3.6.1 failed to import the
repository's own `release 27` project with a `getNonPreviewLevel`
null, and the built zip was refused by the maintainer's 2026.3. Two
things decide which IDEs the plugin can support.

- **Language level 27.** Whether an IDE imports a `release 27` project
  depends on its Java plugin's `com.intellij.pom.java.LanguageLevel`,
  not on its JBR. Read with `javap` from
  `com.jetbrains.intellij.java:java-syntax:<build>` and from the IDEs'
  own jars: 253 (2025.3.6.1) stops at `JDK_26`/`JDK_26_PREVIEW`;
  261.x, 262.8665 (2026.2) and 262.9437 (2026.2.1) have no `JDK_27`;
  `JDK_27` and `JDK_27_PREVIEW` first appear in 262.10315 (2026.2.2)
  and are in every later 262 build and in 263.7307.200 (2026.3). No
  build has `JDK_28` (#188).
- **JBR.** 2025.3.6.1 bundles JBR 21.0.11, 2026.3 bundles 25.0.4.1
  (each IDE's `jbr/Contents/Home/release`). The statement "the IDE
  runs on JBR (JDK 21)" in the spec was stale. Neither loads
  class-file major 71, so the analyzer stays a subprocess.

Decided by the maintainer, following the PM's recommendations:

- **`since-build` 263.** 2026.3 is the only release checked in a real
  IDE and against the verifier with the new build. 262.10315 to 262.x
  would also know language level 27 but nobody opened a JDK 27 project
  in one; rejected for now.
- **No `until-build`.** JetBrains recommends against it, and Plugin
  Verifier 1.411 finds the zip without one compatible with 2026.3. If
  2026.3 still refuses the zip by hand, the fallback is `263.*`.
- **A JDK 27 toolchain with `--release 25`**, against `platformVersion`
  2026.3 and IntelliJ Platform Gradle Plugin 2.20.1. 2026.3's jars are
  Java 25 class files (major 69), which a JDK 21 javac refuses ("class
  file has wrong version 69.0, should be 65.0", 99 errors). JDK 27 is
  already required by the repository and installed in CI's plugin
  job; a JDK 25 toolchain would add a third JDK everywhere. Gradle
  itself stays on JDK 21. `platformVersion` 2026.3.0.1 does not
  resolve a download URL in 2.20.1, so it is 2026.3.
- **Verification.** `pluginVerification.ides` names 2026.3 and selects
  the newest IntelliJ IDEA build from 263 on, release or EAP, which is
  what `printProductsReleases` returns (on 2026-11-24, IU-263.8311.30,
  2026.3.1 Preview; the newest release is 2026.3 itself).
- **CI.** The plugin job names the 27 for Gradle with
  `-Dorg.gradle.java.installations.fromEnv=JAVA_HOME_27_X64` rather than
  rely on auto-detection of the runner's tool cache, and prints
  `javaToolchains`. No auto-provisioning.

## 2026-11-24 - The stress workflow is path-filtered and runs only the stress tests (#208)

- **Trigger.** `stress.yml` runs on PRs to `main` and pushes to `main` that touch
  `scope-tracer-{core,agent,analyzer,stress-tests}/**`, `pom.xml`, `*/pom.xml` or the workflow,
  weekly, and on `workflow_dispatch`. A plugin-only or docs-only PR does not start it.
- **Only the stress tests.** The step is `mvn -q -Pstress -pl scope-tracer-stress-tests -am verify`
  with `-Dtest=NoUnitTests`, `-Dit.test='**/stress/*IT'` and both `failIfNoSpecifiedTests`
  properties false. `-am` stays, as AGENTS.md requires; upstream modules' surefire and failsafe
  find no matching test and run nothing, the stress ITs run and fail the job. No POM change. The
  `build` job covers the other modules.

## 2026-11-24 - The tool window embeds the report with JCEF (#62)

- **JCEF, with the table as the fallback**, the maintainer's choice on
  #62. One renderer: the timeline is the analyzer's own HTML. A native
  Swing timeline is #192 (v2).
- **Two analyzer runs, JSON then HTML.** The HTML embeds the JSON, but
  reading it from there would make the report's inner structure part
  of the plugin's contract. The second run costs one more parse.
- **JCEF is an optional plugin dependency.** The 2025.3 reading on #62
  had JCEF in the core platform; in 2026.3 it is the bundled plugin
  "Web Browser (JCEF)" (`com.intellij.modules.jcef`), so the build
  declares it with `bundledPlugin` and `plugin.xml` depends on it with
  `optional="true"`. A user who disables that plugin keeps the table;
  a required dependency would have disabled Scope Tracer. Plugin
  Verifier 1.411 finds 2026.3 and IU-263.8311.30 compatible either
  way.
- **Remote development and Gateway are not a target for M5.** Where
  JCEF does not reach the client, the table fallback covers it.

## 2026-11-24 - The release signs and publishes the plugin, opt-in for the Marketplace (#42)

Decided by the maintainer, following the PM's recommendations:

- **Vendor.** An individual vendor, "Ionut Banu", with the address
  `plugin.xml` and the POM's `<developers>` already give; it is public
  on the listing.
- **Signed with a self-signed key.** JetBrains' publishing guide says to
  sign before publishing, and a signed zip lets the Marketplace detect a
  zip changed between CI and the upload. A self-signed certificate is
  accepted; its validity is picked when it is made and its expiry is
  written in `docs/jetbrains-marketplace-setup.md`. The cost is a key to
  keep and renew.
- **No unsigned zip, ever.** With a signing secret missing,
  `publish-plugin` fails before building and names it. The build closes
  the three ways IntelliJ Platform Gradle Plugin 2.20.1 lets an unsigned
  zip through, each found by QA: `verifyPluginSignature` passes as
  NO-SOURCE when `signPlugin` skipped itself (a `requireSignedZip` task
  now fails first); `publishPlugin` takes the unsigned zip whenever
  `signPlugin` is up to date in that run (its archive is now set to the
  `-signed` zip); and `verifyPluginSignature` writes the Base64 chain to
  a `.pem` file verbatim and finds no certificate (the build decodes it).
  Gradle's project cache records the keys in plain text, so the signing
  steps keep it under `$RUNNER_TEMP` and delete it. Maven Central and the
  GitHub Release are finished in `publish` first, so a red
  `publish-plugin` holds back only the plugin.
- **The Marketplace upload is opt-in, by a repository variable.** The
  first version can only be uploaded through the web form (#198), so
  `publishPlugin` runs only when `PLUGIN_MARKETPLACE_PUBLISH` is `true`,
  a variable rather than a secret because it is not sensitive and must
  be readable in a step's `if`. Until it is set, each release attaches
  the signed zip to the GitHub Release and skips the upload with a
  notice.
- **"Predates plugin releases"** means the tag's tree has no
  `.github/scripts/check-plugin-zip.sh`. It is the one file that arrived
  with this pipeline, so the rule needs no list of versions; v0.6.0 and
  earlier take it and their plugin steps are skipped.
- **The secret gate sees no value.** The workflow passes
  `secrets.X != ''` to `check-plugin-secrets.sh`, so the step that
  decides is testable locally and never holds a secret.

## 2026-11-25 - Small QA findings are fixed in the same pull request

Decided by the maintainer.

- **The problem.** Every finding QA reported beyond the acceptance
  criteria became a follow-up issue. A task closed one issue and opened
  one to three, so the backlog kept growing: by 2026-11-24, 33 of the 66
  open issues came from QA or review, most of them a few lines each.
- **The rule.** QA sorts each finding as small or follow-up. A small one
  (a few lines in code the branch touches, no decision needed) goes back
  to the engineer and is fixed on the same branch before the pull
  request opens; QA checks the fix. Only the rest become `from: qa`
  issues. `_docs/process.md`, "Small findings", has the details.
- **The cost.** One more engineer and QA pass on some tasks. It does not
  count toward the three-round ceiling, since the work had passed.
- **Unchanged.** The milestone reviewer's findings still become issues:
  the reviewer reads merged code, so there is no open pull request to
  fix them in.

## 2026-11-27 - The report has two palettes; the plugin sets an explicit theme attribute (#191)

- **Decision.** `HtmlRenderer`'s stylesheet owns a light and a dark
  palette as CSS custom properties. The dark one follows the OS through
  `prefers-color-scheme` and an explicit `data-theme` attribute on
  `<html>` beats it. The plugin only sets that attribute, always to an
  explicit `dark` or `light` from `JBColor.isBright()`, because it is not
  known that JCEF's media query follows the IDE theme and a light IDE on a
  dark OS must stay light.
- **Bar fills are identical in both themes**, so a bar means the same on
  either background; only text, borders, tracks, ticks and links change.
- **Byte-identity.** The plugin still runs the same jar with the same
  arguments and never rewrites the file, so the file is byte for byte the
  CLI's. What changed is that the rendering now differs by the one
  attribute set in the live DOM. "Open in Browser" opens the same bytes
  and shows the OS theme, not the IDE's: accepted.
- **Cost.** Every committed report and the README image changed.

## 2026-11-27 - "Run with Scope Tracer" for JUnit: one trace per JVM

Decided by the maintainer on #64 (2026-11-24 and 2026-11-27); the
details below are the engineer's, within those decisions.

- **What.** The action runs JUnit run configurations started by the
  IDE's own JUnit runner, through the same `java.programPatcher` and
  `TracedRunLifecycle` as applications. No custom `Executor`: §3's
  "Run executor, once" stays. Gradle delegation is #193, Maven
  `mvn test` #194.
- **One trace per JVM, never merged.** The recording is
  `scope-tracer-%p.jfr` in a temp directory per run; JFR expands `%p`
  to the pid, so forked test JVMs write their own files. Merging is
  wrong while `scopeId` restarts per JVM (#197). Applications use the
  same directory, so there is one code path.
- **A cap of 10.** A `forkEvery`-style run could otherwise start
  hundreds of analyzer runs. Past the cap, every recording is kept on
  disk, the analyzed ones included, so the named directory holds them
  all.
- **Where the item is.** The gutter menu's `RunLineMarkerExtraActions`
  and `RunContextGroupInner` after `RunContextExecutorsGroup` (the
  editor's and project view's Run and Debug), checked in 2026.3's
  `ExecutionActions.xml`. The action is a `BaseRunConfigurationAction`,
  registered as a `<group>` as the platform's `CreateRunConfiguration`
  is, so the context's configurations, Run's chooser and Run's
  temporary configuration come from the platform, not a copy of them.
- **JUnit stays optional.** Everything that names a JUnit class is in
  `scope-tracer-junit.xml`; the main code asks a
  `tracedConfigurationKind` extension point, never a class name.
- **Rerun is not traced.** A rerun after the traced run finds no
  registered request, as an ordinary Run does.

## 2026-11-27 - A click in the embedded Timeline goes to the fork call site

Decided by the maintainer on #190 (2026-11-27); the details below are
the engineer's, within those decisions. #217's `ReportNavigation` tests
are folded in.

- **The page carries identity, nothing else.** `HtmlRenderer` writes
  `data-scope-id` and `data-task-id` on each task bar's `<svg>` and
  each task `<tr>`, so the CLI's report gains them too and the gallery,
  the example and the README image were regenerated. Matching bars by
  DOM order, title text or scope name was rejected: scope names repeat,
  and order and text are presentation. Tagging the elements from a
  plugin script instead was rejected for the same reason: it would have
  to re-derive identity from presentation.
- **The handler is injected, not shipped.** The plugin runs
  `TaskClick.script` on the loaded page (in the same `onLoadEnd` as the
  theme) and receives the click through a `JBCefJSQuery`. The file on
  disk has no bridge code, so the CLI's report and "Open in Browser"
  behave as before. A `JBCefJSQuery` call is not a navigation, so
  `ReportNavigation` is unchanged.
- **Call sites stay in the plugin's JSON.** The page sends only
  `"<scopeId>:<taskId>"`; the plugin joins it to its own parsed model
  (`TaskCallSites`, `CallSiteParser.forTask`) and navigates through
  the table's `TaskSourceNavigator`. The page is never trusted with a
  class name, a path or a line, and the plugin never reads the
  `trace-data` block.
- **Gesture.** A single click on a bar or a row of the report's table,
  since both are in the Timeline tab; the "Tasks" table keeps its
  double-click.
- **No call site is said out loud.** A dead click in a page reads as
  broken, so a task with neither a structured call site nor a parseable
  `taskName` shows one information notification ("no call site to go
  to"). The table's double-click stays silent, as before.

## 2026-11-27 - The Plugin Verifier runs on plugin pull requests; no verifier cache (#215)

Decided by the maintainer on #215 (2026-11-27): `actions/cache` is
approved but then not used (below); the workflow runs on plugin pull
requests, on pushes to `main` and weekly; it is advisory, not
required; the EAP IDE is included; the warm run has to finish in 15
minutes, or it runs on `main` and the schedule only. The details are
the engineer's.

- **What it is.** `.github/workflows/plugin-verifier.yml`, a separate
  workflow because `paths:` work per workflow. It builds as
  `release.yml`'s `check` job does and runs one `verifyPlugin`.
  `release.yml` is unchanged: the release stays the gate.
- **The premise about `~/.pluginVerifier/ides` was wrong.** The
  groomed issue assumed the IDEs are downloaded into
  `~/.pluginVerifier/ides`. With the IntelliJ Platform Gradle Plugin
  2.20.1 (verifier 1.411) that directory stays empty: the IDEs are
  Gradle dependencies, in the Gradle user home, which `setup-gradle`
  already caches. What the verifier itself downloads is
  `~/.pluginVerifier/loaded-plugins`, about 58 plugin and dependency
  zips in the measured run (the directory accumulates, so it can hold
  more; the biggest are 522 and 342 MB), and `extracted-plugins`,
  which it empties on every start. The groomed plan would have cached
  `loaded-plugins`; see "No verifier cache".
- **Measurements, all local** (macOS, arm64, one home network, Gradle
  9.6.1, JDK 21 for Gradle and 27 as toolchain; nothing here was run
  on a GitHub runner, so the CI figures are still to be measured, see
  below). IDEs verified: IU-263.7307.200 (2026.3) and IU-263.8311.30
  (2026.3.1 Preview).
  - Each IDE, as the Gradle dependency: 1.5 GB (the macOS `.dmg`; the
    Linux archive on a runner will differ). The IDE part of a fresh
    Gradle user home was 2.9 GB.
  - Verifier downloads (`loaded-plugins`): 2.23 GB, the same for a
    cold run and a warm one.
  - Cold run, nothing cached (fresh Gradle user home, fresh verifier
    home), `verifyPlugin` alone: 18 min 6 s. The verifier spent 6 min
    on its downloads and 6 min 38 s verifying.
  - IDEs already in the Gradle cache, verifier home empty: 6 min 6 s,
    of which 5 min 19 s downloading plugins.
  - Warm (IDEs and `loaded-plugins` present), `--rerun-tasks
    verifyPlugin`, so it also recompiled: 1 min 44 s, of which the
    verification was 1 min 11 s and the downloads 0 B.
- **No verifier cache.** Decided by the maintainer on #215: the
  workflow uses no `actions/cache`. A `loaded-plugins` entry is about
  2.3 GB (zips do not compress further), and an entry per week with
  seven-day eviction leaves two or three, 4.6 to 6.9 GB of the 10 GB
  repository limit shared with the Maven and Gradle caches, which
  already hold the two IDEs. It is not needed for the ceiling either:
  the IDEs come from `setup-gradle`'s cache, and with them cached and
  the verifier home empty a run took 6 min 6 s locally, well inside
  15 minutes. The cold run (18 min) fits the 30-minute limit.
- **Warm ceiling.** 6 min 6 s locally is the expected warm figure (IDEs
  cached, verifier downloads fetched). If a runner misses 15 minutes,
  the fallback is `main` and the schedule only.
- **Not measured, for the maintainer**: cold and warm times on a
  runner, and that the job fails for the right reason. See the pull
  request.
- **One concurrency group per ref.** A push to `main` and the weekly
  run share a group, so a push can cancel a scheduled run in
  progress. That is fine for an advisory job.
- **`DirectoryNotEmptyException`.** It comes from `extracted-plugins`
  (the verifier clears it at start), not from `ides`: a second
  `verifyPlugin` on the same machine deletes the directory the first
  is reading. The cleanup is deleting `extracted-plugins`, not `ides`.
  `-Dplugin.verifier.home.dir=<dir>`, passed to the verifier's JVM
  (`JAVA_TOOL_OPTIONS` works), points one run at its own home.

## 2026-11-27 - "Run with Scope Tracer" for Gradle tests: an init script

Decided by the maintainer on #193 (2026-11-27); the details below are
the engineer's, within those decisions.

- **What.** Any Gradle run configuration runs through Gradle, and an
  init script traces its `Test` tasks only. `JavaExec` is #231.
- **An optional dependency on the bundled Gradle plugin**, id
  `com.intellij.gradle` (settled by `verifyPlugin`: it declares
  `org.jetbrains.plugins.gradle.taskManager` and holds
  `GradleRunConfiguration`; `org.jetbrains.plugins.gradle` is "Gradle
  for Java", which holds only the test producers). Everything that
  names a Gradle class is in `scope-tracer-gradle.xml`.
- **Found by user data, not by profile.** `GradleTaskManagerExtension`
  sees only `GradleExecutionSettings`. In 2026.3's bytecode
  `ExternalSystemExecuteTaskTask` copies the run configuration's user
  data into the task and then into those settings, and
  `GradleTaskManager` calls the extensions in the IDE's JVM, so a
  request id in the configuration's user data reaches the extension.
  The lifecycle still hands the launch out once. Not distinguished: a
  Debug, Coverage or Profile launch of the same configuration started
  between the click and the traced launch's `configureTasks` would take
  the request. The one key that marks a Debug launch,
  `ExternalSystemRunnableState.BUILD_PROCESS_DEBUGGER_PORT_KEY`, is
  `@ApiStatus.Internal`, and `verifyPlugin` fails on it.
- **Only in-process.** The user data reaches `configureTasks` because
  `GradleTaskManager` runs in the IDE's JVM, which it does while the
  registry key `GRADLE.system.in.process` is true, the default. With
  it off, the run is silently untraced; not handled.
- **A double click keeps the first build's files** (the maintainer's
  decision on #193, 2026-11-28). A second click abandons the first
  request; deleting its directory then deleted the init script before
  Gradle read it, and the first build failed with "initialization
  script does not exist". Once the script is handed to Gradle,
  `abandon` releases nothing at once: the request keeps following its
  own launch, ignores every other, and deletes the directory and agent
  jar when that launch ends or fails to start; the project closing
  deletes the directory too. The replaced-run notice still shows.
  Application and JUnit runs still release at once.
- **The JDK is checked in Gradle.** The IDE cannot know a `Test` task's
  toolchain, and the agent on a JDK before 27 aborts the JVM. The script
  reads `javaLauncher` when the task runs.
- **Arguments in `doFirst`.** Added in a task action, they are not task
  inputs, so the per-run recording path does not show up as a changed
  input. `upToDateWhen` false and `doNotCacheIf` make the traced task
  run and keep its result out of the build cache. The cost: a JDK 21
  `Test` task also runs in every traced build, and the next untraced
  build runs the traced task once more.
- **The script lives in the recording directory**, under `gradle/`, with
  `addInitScript(Path)`, so it goes when the directory goes, instead of
  in the IDE's temp directory until the IDE exits
  (`addInitScript(String, String)`). Being a subdirectory, it is not
  listed as a recording.
- **Tests gutter moved to `plugin.xml`.** In a Gradle project the gutter
  configuration is a `GradleRunConfiguration` (2026.3 hands no JUnit
  configuration to Gradle), so the gutter action asks the
  `tracedConfigurationKind` extension point instead of naming JUnit.


## 2026-11-30 - Nesting is found in one pass; ties go to the smallest ids (#92)

Decided while grooming #92, from the 0.3.0 milestone review.

- **Index, then look up.** The analyzer compared every scope with
  every completion in every other scope: 40,000 scopes took 75 s. Now
  the completions that can be a parent (with a fork, in a scope with a
  `ScopeOpened`, on a known thread) are indexed by thread id once, and
  each scope looks up its owner thread id. The rule itself, same
  thread id and lifetime inside the task's with both bounds inclusive,
  is unchanged.
- **The detector takes plain values.** `ScopeNesting` sees ids,
  thread ids and `Instant`s, not `RecordedEvent`s, so a test can build
  300,000 scopes in memory and count the containment tests instead of
  timing them. The old loop is kept verbatim in test sources and the
  new one is compared with it on generated inputs.
- **Ties: smallest `scopeId`, then `taskId`.** Two tasks qualify only
  when both completed on one thread id. `StructuredTaskScope` starts a
  new thread per fork and the JVM never reuses a thread id, so no
  recording the JDK produces has that; a hand-made recording, or the
  agent and `TracedScope` in one JVM (both number scopes from 1), can.
  The old answer was whichever `HashMap` order reached first, which
  depends on capacity. Any fixed rule would do; the smallest ids are
  stable and need no extra data.


## 2026-11-30 - A task's thread comes from its completion only (#203)

Decided while grooming #203, from QA on #94.

- **No completion, no thread.** `TaskForked` is emitted on the owner's
  thread (spec §2), so taking a running task's thread name from it
  claimed the task ran on the owner. A task with no completion event
  now has `threadName` `null` and `threadId` `-1` in `TaskRecord`; `-1`
  already meant "unknown", `null` joins it. `ForkData` no longer
  carries a thread name.
- **JSON: the key stays, the value is `null`.** That is
  `TraceModelJson`'s existing rule for a missing value (`taskName`,
  `completionTime`, `outcome`, `callSite`), and the plugin's Gson
  parser already maps it onto a `String`. `""` was rejected: blank
  already means "an unnamed thread". An absent key was rejected: it
  breaks "every key is always written" and the plugin's key-path
  check. A label computed only in the renderers was rejected: the
  model and the JSON are public and would keep the wrong name.
- **`<unknown>` replaces `<virtual>`.** After this the report's
  fallback is reached only when the thread id is unknown, and
  "virtual" was a guess: `TracedScope`'s caller can install a
  platform thread factory. The angle brackets keep the placeholder
  convention, so a real thread named `unknown` stays distinguishable.
  The plugin's "Tasks" view shows the same through
  `PluginTaskRecord.displayThread()`; showing `vt-<id>` there for an
  unnamed thread, as the report does, is #243.
- **No inference.** A running task's thread is not guessed from other
  events (a scope opened inside it): nesting links a scope to a task
  through the task's completion thread (#92), so it would be circular.


## 2026-12-01 - What a recording lacks: two tiers, counted, said (#68)

Decided while grooming #68.

- **Two tiers, not one "incomplete" notice.** A scope with no
  `ScopeClosed`, and the tasks in it with no completion, may simply
  have been running when the recording was written - a `JFR.dump` of a
  live process, a `dumponexit` with a scope open on a daemon thread.
  The data cannot tell that from dropped events, so the report says
  "had not finished" and never calls it loss. A task with no
  completion in a scope that closed, a completion with no
  `TaskForked`, and events of a scope with no `ScopeOpened` are
  missing from the file whatever the cause, so the report says so.
  It states the fact, not the cause: an `Error` (#91) or a task
  forked after its scope was cancelled (CI on #203) leaves no
  completion either.
- **Counted in the parser's one read.** The two left-out kinds were
  dropped without a word before; `JfrParser` now counts them while it
  reads the file (`TraceModel.LeftOut`), and `TraceModel.missingEvents()`
  derives the rest from the scopes. No second pass over the file.
- **Counts in the JSON, not prose.** `TraceModelJson` writes a
  `missing` object of six numbers, always. The plugin words them
  itself (`RecordingNotice`), so the wording can change on either side
  without changing the contract, and a reader of the JSON can act on
  numbers.
- **A complete recording looks as before.** No notice, no new rule in
  the shared stylesheet (the notice is styled inline with the
  palette's properties), so the gallery and the README image need no
  regeneration. The CLI's stderr warning stays as it is; making it say
  what the notice says is #245.
- **Pre-#51 twin scopes are "had not finished".** #51 decided the
  analyzer cannot tell the empty never-closed twin scope of 0.1.0 and
  0.2.0 agent recordings from a scope whose close was dropped; the
  "had not finished" wording does not call it loss.

## 2026-12-01 - A traced-run request claims only its own execution id; project close releases it (#238)

Decided while grooming #238, from QA on #193 (2026-11-28); the details
below are the engineer's, within those decisions.

- **The request knows its own launch.** `TracedRunStarter` builds the
  `ExecutionEnvironment` (`ExecutionEnvironmentBuilder.createOrNull`,
  then `contentToReuse(null)`, `dataContext(null)`, `activeTarget()`
  and `build`, as `executeConfiguration(settings, executor)` does),
  fixes its id (`assignNewExecutionId`), gives it to the request, and
  starts exactly that environment with
  `ProgramRunnerUtil.executeConfiguration(env, true, false)`:
  `showSettings` true as before, so a configuration set to show its
  settings before launch still does (cancelling that dialog sends
  `processNotStarted` for the own id, which releases the request), and
  `assignNewId` false keeps the id the request knows. Guessing the own
  launch as "the first Run launch any callback names" was rejected: a
  declined "stop and rerun?" prompt never starts it, so the next
  ordinary Run was claimed and patched, and in an approved one the old
  process's `processTerminated`, arriving first, released the new
  request. The first-claim rules stay as `TracedRunLifecycle`'s
  no-argument fallback, so no existing test changed.
- **No runner, no request.** When `createOrNull` returns null the click
  calls `executeConfiguration(settings, executor)`, as before, and no
  request, directory or subscription is made, so there is nothing to
  release.
- **No timer** for a launch that never starts. It cannot tell a
  declined prompt from a slow before-launch build or a prompt left
  open, and an ordinary Run started before it fires would still be
  traced. The request goes at the earliest of its own
  `processNotStarted`, another Run launch of the configuration, a new
  click and the project closing; until then it holds an empty temp
  directory.
- **Project close.** The registry stays static (`RunRequests`, plain
  Java in `:model`): the Gradle task manager extension finds a request
  from `GradleExecutionSettings` alone and has no project. A light
  project service, `ProjectTracedRuns`, is the parent of each request's
  message-bus connection and on dispose removes every request of its
  project and carries out `TracedRunLifecycle.projectClosed()`. That
  release deletes the directory with
  `TracedRunDirectories.deleteRecursively`, not `delete`, because a
  project service must not be asked while the project is being
  disposed, and it never opens a recording or notifies.
- **Callbacks a declined prompt sends (step 0): not yet observed.** The
  implementation was written where no IDE could run; the rules above
  release the request whichever callbacks arrive. Each callback the
  request's subscription receives is logged at DEBUG (category
  `#com.ionutbanu.scopetracer.plugin.TracedRunStarter`) with the
  executor id, the execution id and the profile name; the sequence
  observed in `runIde` for steps 1 and 2 of #238's manual script is to
  be added here before the pull request merges.

## 2026-12-01 - The analyzer's stderr lines are escaped by their own helper (#149)

Decided while grooming #149, from QA on #138; the four open questions
took the groomer's recommendations, and the pull request names them
for the maintainer.

- **A separate copy, not shared with `AgentLog`.** The analyzer gets a
  package-private, JDK-only `CliText` (about 80 lines). The analyzer
  cannot depend on the agent, which depends on it. The agent should not
  call into the analyzer either: `AgentLog` is pre-loaded on the
  bootstrap loader and must stay JDK-only (#132 criterion 14), so that
  no call crosses between the two copies of the agent's classes. Core
  was rejected because a helper there is public API with Javadoc for
  one caller.
- **Unambiguous, and different from the agent on purpose.** `\` always
  becomes `\\` and a code point above U+FFFF that needs escaping becomes
  `\u{...}`, so every `\` in a line starts an escape and the original
  can be recovered. The cost is that Windows paths read `C:\\Users\\...`.
  `AgentLog.escape` does neither (#136 records it as ambiguous); whether
  the agent adopts these rules is #136's decision, and `CliTextTest`'s
  table is written so that it can be reused there.
- **1,000 characters per message or type name, not the agent's 300.** A
  real `Files.writeString` failure on a directory six 60-character
  directories deep has a 425-character message whose reason
  (`Is a directory`) is at the end; 300 would cut it off. Paths are
  never cut: a cut path is useless, and its length is the user's own
  argument.
- **E4/E5 keep the message alone; W4 gets the full chain.** The
  `I/O error` and `failed to parse` lines keep their message-only first
  entry, so every real failure measured on #138 prints the same bytes as
  before; only a missing message changes (`IOException`, not `null`).
  The `could not check` warning switches from `toString()` to the simple
  name plus causes, the #132 format.
- **stdout is not part of this.** `Report written to <path>` still
  prints the path raw; #253 decides it together with #135.

## 2026-12-02 - The agent's WARN lines use the analyzer's escaping (#136)

Decided while grooming #136, after #149 gave the analyzer `CliText`.

- **Same rules as `CliText`.** `AgentLog.escape` doubles `\`, writes a
  non-printable code point above U+FFFF as `\u{...}` instead of
  `\ufffd`, and never overshoots its bound. Before, `\` was kept as it
  was, so the two characters `\` `n` read like a line feed and
  `C:\new\x.jfr` like a path with one, and U+E0001 and U+F0000 both
  printed `\ufffd`. Two tools with two escaping dialects in the same
  terminal and CI log is the bug class this removes.
- **Its own copy, not shared.** `AgentLog` is pre-loaded on the
  bootstrap loader and must use only JDK classes (#132 criterion 14),
  so it cannot call the analyzer, and the analyzer cannot depend on the
  agent, which depends on it. `AgentLogTest` copies `CliTextTest`'s
  table and decoder rather than taking a test-jar dependency; the two
  tables must be kept the same.
- **1,000 characters per message or type name, not 300.** Under six
  nested 60-character directories, `Files.createDirectories(<file>/sub)`
  throws a `FileSystemException` with a 417-character message ending
  `: Not a directory`; 300 cut that off. The worst case grows to a
  reason under 4,200 characters, once per cause.
- **Argument values keep 100.** They echo the user's own argument, and
  100 is enough to recognise it; they get the new escaping and the
  never-overshoot cut.
- **The Windows-path cost.** Every WARN line that names a Windows path
  now shows its backslashes doubled, so it is no longer pastable and a
  script grepping for the raw path stops matching. INFO and DEBUG lines
  keep raw paths; whether to escape them is #135, with #253.


## 2026-12-03 - The agent's INFO and DEBUG paths are escaped only when they hold a control character (#135)

Decided while implementing #135, choosing among the three options the issue lists.

- **Escape only when needed.** `AgentLog.copyablePath` prints the path
  raw unless it contains a code point that `AgentLog.escape` would
  escape other than `\\`; then the whole path goes through `escape`,
  never cut, with #136's rules and no third dialect. A newline, `ESC`
  or a private-use code point can no longer split a line or reach the
  terminal; an ordinary path, a Windows path included, still pastes.
- **Why not always escape.** Under #136's rules a Windows path shows
  `C:\\Users\\...`, which cannot be pasted, and these are the lines
  people copy from. Why not always raw: a path with a newline splits
  the line, the very bug #132 closed for WARN lines.
- **Cost.** A path with a control character and a backslash prints
  both escaped, so it is not pastable either, but a path like that
  was not before (the newline split it). Unlike WARN, a script
  grepping for the raw path keeps matching for every path that does
  not hold a control character.
- **#253 is not decided here.** The analyzer's `Report written to`
  line is a separate contract; the same rule fits it, and the
  maintainer can adopt it there.
, for joiner cancellations only (#65)

Decided while grooming #65; the permitted subclass approved by the
maintainer on 2026-12-01.

- **A new event, not an inference.** The moment a scope is cancelled
  cannot be read from the other six events. `join()` emits nothing and
  the joiner is not recorded, so a failure that cancels (the default
  joiner) and one that does not (`anySuccessfulOrThrow`) look the
  same. The earliest `TaskCancelled` is only an upper bound, and it is
  absent in exactly the case worth showing: every running task ignored
  the interrupt. `ScopeCancelled` carries the common fields only and
  is emitted at most once per scope, before the JDK interrupts the
  tasks.
- **Joiner cancellations only.** It is emitted when the joiner's
  `onFork` or `onComplete` first returns `true`, and for nothing else.
  A timeout, an interrupted owner and `close()` before `join()` cancel
  the scope without the joiner, and no public hook says when; the
  timeout is #66. A joiner method that throws does not cancel through
  its answer, so it emits nothing.
- **A forwarding joiner in both producers.** `TracedScope` and the
  agent each put a joiner in front of the caller's that forwards every
  method and returns or throws exactly what it did, so the scope's
  behaviour is unchanged. `TracedScope`'s is a class declared on the
  raw `Joiner`, so it overrides by erasure whatever the running JDK's
  type arguments and `throws` clauses, and a reflection test fails
  when a JDK adds a method it does not forward; core is preview-stamped
  anyway, like any code using `StructuredTaskScope`. The agent binds its
  joiner to the scope only after the filter and the sampler accepted
  it, so a dropped scope stays without events.
- **The agent's joiner is a `Proxy`, not a class implementing
  `Joiner` (QA on #65).** A class naming the preview `Joiner` is
  stamped with the compiling JDK's preview minor version, so a 0.7.0
  agent built on 27 could not load it on 28: `suppress = Throwable`
  would hide the error, every scope open would pay a failed class
  load, and `ScopeCancelled` would be lost, while the README promises
  the agent traces fully on 28 early-access builds. A
  `java.lang.reflect.Proxy` over the `Joiner` interface found by name
  at run time, with an `InvocationHandler` that names no preview API,
  is made by the running JDK and forwards every method, present and
  future, without a reflection check. The cost is a reflective call per
  joiner method, and a checked exception that `onFork` or `onComplete`
  throws without declaring it reaches the JDK wrapped in
  `UndeclaredThrowableException`, as `Proxy` does; a joiner can only
  do that by sneaky throwing. `AgentClassFilesTest` fails when any
  agent class is preview-stamped.
- **A permitted subclass of the public sealed `TracedScopeEvent`.**
  It breaks an exhaustive `switch` over the interface in user code;
  the CHANGELOG says so. The alternative, an event outside the sealed
  hierarchy, would have made the hierarchy's promise ("all events")
  false.

## 2026-12-02 - "cancelled ← #N" names the task on the cancel event's thread, or none (#252)

Decided while grooming #252; the maintainer took the PM's defaults on
2026-12-02.

- **By the thread of `ScopeCancelled`, not by the earliest failure.**
  The report named the scope's earliest failed task whatever its
  joiner, which is false under `anySuccessfulOrThrow` (a failure
  cancels nothing; the success does) and under a quorum. Both
  producers emit `ScopeCancelled` on the thread that called the
  joiner, and for `onComplete` that is the thread of the task that
  just completed, as the v0.7.0 fixture shows for both joiners. The
  cancelling task is the scope's one task that completed on that Java
  thread at or before `cancelTime`. Virtual threads are unnamed, so
  the match is on the Java thread id, which `ScopeRecord` now carries
  as `cancelThreadId`.
- **Not by timestamps.** The task that completed last before
  `cancelTime` is not a reliable answer: JFR order across threads is
  not time order, and two completions can tie at the clock's
  resolution. The thread decides; the time only rules out a task that
  completed after the cancel.
- **No attribution where the recording does not say.** A scope with
  no `cancelTime` (a recording before 0.7.0, a timeout, an interrupted
  owner, `close()` before `join()`), a cancel asked for in `onFork`
  (the owner's thread), a cancel thread no task completed on, and a
  dropped completion event all give plain "cancelled". The old
  fallback to the earliest failure is dropped rather than kept for
  old recordings, because for a scope its joiner did not cancel it is
  a false statement. A cancelled task that ended before `cancelTime`
  (its own `InterruptedException`) is not blamed on the cancel either.
- **Report only.** The attribution is not in the JSON and not in the
  plugin's views; adding it changes `TraceModelJson` and the plugin's
  `:model` parser together and is a new issue if wanted. The arrow
  reads "cancelled ← #N" whether `#N` failed or succeeded.

## 2026-12-02 - A task forked after its scope was cancelled is told apart by the analyzer (#248)

A task forked into a scope its joiner already cancelled is never
started by the JDK, so it has a `TaskForked` and no completion. #68
counted it as a completion missing from the recording, and a normal
fail-fast program got "Events are missing" with nothing dropped.

- **The analyzer tells it apart; the producers do not change.** A
  task with no completion in a scope with a `ScopeClosed` and a
  `cancelTime` (#65), whose `forkTime` is at or after that
  `cancelTime`, is counted in no tier. The recording already holds
  what the rule needs, so it works for every 0.7.0+ recording,
  including ones already made, with no new event, field or JSON key.
- **Not a completion emitted by the producers.** A completion for a
  task that never ran records something that did not happen, and
  needs a new outcome or a misleading existing one; it cannot fix
  recordings that exist; and the agent cannot see the JDK declining
  to start the task at all.
- **"At or after", per scope.** A fork at the same instant as the
  cancel cannot have been started after it either. Only the task's
  own scope's `cancelTime` counts; a parent's or a child's excuses
  nothing.
- **One predicate.** `ScopeRecord.notStartedAfterCancel(task)` is
  used by `missingEvents()` and by `JfrParser.incompleteTasks`, which
  feeds the parse WARN and the CLI's warning line, so the three never
  disagree.
- **What stays reported.** A fork after a cancel that emitted no
  `ScopeCancelled` (a timeout, an interrupted owner, `close()` before
  `join()`, recordings before 0.7.0) is still counted as missing; #250
  would bring those under the same rule with no change here. So is
  the fork whose own `onFork` cancels the scope, a known false alarm
  (#260): both producers emit its `TaskForked` before the JDK calls
  the joiner, so it is before the `ScopeCancelled` its `onFork`
  causes, and the JDK does not start it, so it has no completion. CI
  measured this in 40 of 40 runs under both producers, and
  `ForkAfterCancelIT` pins it. Telling it apart would need to know
  which fork cancelled, which the events do not say.

## 2026-12-02 - The tree view is drawn beside the detail view, with no script (#69)

Decided while grooming #69; the maintainer took the PM's defaults.

- **Beside the per-scope sections, not instead of them.** The task
  tables, stack traces and per-scope scales are the detail view, and
  they stay byte for byte as they were. That keeps the existing tests,
  the plugin's click and every report without nesting unchanged, at
  the cost of drawing each task of a nested tree twice. Only a root
  that has a nested scope gets a tree: a root without one is already
  one scope on one axis.
- **A nested scope is on the critical path** when the task that
  opened it is its parent's critical task (the report's existing rule:
  no `cancelTime`, every task a success with a completion time, the
  latest to complete), the parent is on the critical path, and it has
  a critical task of its own; the root always is. Only such a scope's
  lifetime bar is outlined. A scope's own critical task keeps its
  outline in the tree unless a scope above it has a failure, a
  cancellation or a missing completion: below such a scope nothing is
  outlined, though the bar's tooltip, which is the detail view's,
  still says `critical path`. The state is a stroke inside `<svg>` and
  nothing else, so which of two near-simultaneous tasks ends last
  cannot change the markup `GalleryMain --check` compares.
- **No script.** Collapse is the native `<details>`/`<summary>`,
  which is keyboard-accessible by itself. The report's only script is
  the filter bar, and the plugin's scripts are tested only as strings
  (#235). A `<summary>` holds a scope's lifetime row and never a task
  bar, because the plugin's click script leaves clicks inside a
  summary to the page.
- **Tree bars carry `data-scope-id` and `data-task-id`**, so a click
  on one in the plugin goes to source with no plugin change; the scope
  blocks carry `data-tree-scope` instead, so nothing but a task's
  elements carries the first two.
- **A scope whose parent is not in the model is a root.** The report
  left such a scope out of every section; `JfrParser` cannot produce
  one, so this only changes hand-built models.

## 2026-12-02 - Repeated scopes: recording-wide groups, call-site task keys (#67)

Decided while grooming #67; the maintainer took the PM's defaults.

- **Scope key is the trailing-number rule, recording-wide.** The
  report's scope groups join only consecutive roots, and its
  correlated-suffix rule keys `order-processing-ORD-001` and
  `order-dispatch-ORD-001` together by `001`, which joins different
  scopes of one request. A service's requests interleave, so the
  statistics group every instance of a key anywhere in the recording,
  and never by the suffix. A nested scope's key includes its parent's
  key, found by `parentScopeId`, so a `fetch` under `request` and one
  under `batch` are two groups. Names that differ by something other
  than a trailing number (`req-abc`) stay separate until someone asks.
- **Tasks are matched by call site first, then name.** The call site
  is recorded whether or not a name was given, so a loop forking
  `shard-1`, `shard-2` on one line is one task, and a name embedding a
  request id does not make hundreds of rows.
- **Task percentiles are over succeeded runs only.** A failed task's
  duration is the time to its failure and a cancelled one's is cut
  short; both are counted in their own columns. A task forked after
  its scope was cancelled never ran and is not counted at all.
- **The critical-path share is over the instances that have one.**
  Any failure, cancellation or missing data turns the critical path
  off for an instance (§3), so it is in neither numerator nor
  denominator, and the shares of a group add up to that denominator.
  The selection is the report's own `criticalTaskId`, one copy. An
  instance with no `closeTime` is also left out of the denominator,
  as the issue's missing-events criterion says, although its section
  can still outline a critical task when every task completed.
- **Nothing is sorted by a measured number.** Groups go by count, then
  key; rows by first appearance. `GalleryMain --check` compares the
  example report with digits and durations dropped, and rows sorted by
  a timing would reorder from run to run.
- **p99 only from 100 values.** Below it p99 is the max and would
  mislead; p95 keeps the report's existing gate of 5.

## 2026-12-02 - The fork whose own onFork cancelled its scope is told apart by the cancel's thread (#260)

A joiner whose `onFork` returns `true` makes the JDK cancel the scope
and not start the task being forked. That task has a `TaskForked`
before the `ScopeCancelled` and no completion, so #248's rule did not
reach it and the report said "Events are missing" with nothing
dropped. This supersedes the last sentence of the #248 entry's "What
stays reported" bullet: since #258 the events do say which fork
cancelled, through the thread of the `ScopeCancelled`.

- **The cancel's thread says it was `onFork`.** `ScopeCancelled` is
  committed on the thread that called the joiner method that returned
  `true`. `onFork` is called inside `fork()`, which only the owner
  calls; `onComplete` is called on a subtask's thread. So a scope
  whose `cancelThreadId` equals its `ownerThreadId` (both known) was
  cancelled in `onFork`. `ForkAfterCancelIT` checks both halves in
  every run of both producers rather than taking them from the JDK's
  documentation.
- **The cancelling fork is the latest fork at or before the cancel.**
  Both producers commit `TaskForked` before the JDK calls `onFork`,
  and the owner forks one task at a time, so the scope's task with the
  highest `taskId` forked at or before `cancelTime` is the one whose
  `onFork` cancelled. Only it is excused, only with no completion, and
  only in a scope with a `ScopeClosed`; an earlier fork with no
  completion is still counted.
- **Per scope.** A parent's or a child's cancel excuses nothing, even
  when committed on this scope's owner thread, which is what a nested
  scope's owner thread is.
- **One predicate, still.** `ScopeRecord.cancelledByItsOwnFork(task)`
  joins `notStartedAfterCancel` in `ScopeRecord.neverStarted(task)`,
  which `missingEvents()` and `JfrParser.incompleteTasks` both use.
  `notStartedAfterCancel` keeps its meaning.
- **An accepted limit.** If the cancelling fork's own `TaskForked`
  and the previous fork's completion are both dropped, the previous
  fork is taken for the cancelling one and excused, and the count is
  one low. The recording cannot reveal that.
- **Valid only for a joiner's cancel.** On `main` a `ScopeCancelled`
  is emitted only for a cancel the joiner asked for. #250 adds causes
  committed on the owner's thread (`owner-interrupted`, `close`);
  whichever of #250 and #260 merges second restricts this rule to the
  `joiner` cause (or none).

## 2026-12-02 - A gallery report may be up to 160 KiB (#59, #69)

The 120 KiB budget for each committed report (#59) was set when the
order-processing example was 98 KB. #69's tree view draws every task
of a nested root a second time, and the example grew to 131.5 KB
(14.7 KB gzipped, up from 12.0 KB), so `GalleryTest` failed on main.

- **Raised, not worked around.** The budget exists because the
  gallery page loads each report in a lazy iframe, so a visitor
  downloads a report only when its section scrolls into view. At
  under 15 KB on the wire that still holds. Shrinking the tree's
  markup or the example's scenario would hide a real feature to fit
  a number.
- **160 KiB leaves room** for #67's repeated-scopes section on the
  same example, about 2 KB, and keeps a cap that still catches a
  renderer change that doubles the page.

## 2026-12-02 - The plugin shows the repeated-scope numbers from the JSON (#263)

- **The analyzer computes, the plugin shows.** `TraceModelJson`
  writes `RepeatedScopeStats.of(model)` as a top-level
  `repeatedScopes` array; the plugin parses and formats it. The only
  arithmetic in `:model` is the two display percentages, from counts
  on the wire. A second copy of the statistics in the plugin would
  drift from the report's; a copy of the formatting cannot, because a
  test pins it to literal strings.
- **Always written, `[]` when empty, after `missing`.** Every key is
  always written (#203). The cost looked like a regenerated gallery,
  but `ReportSkeleton` drops the embedded `trace-data` JSON, so
  `GalleryMain --check` passes and the committed reports keep their
  old embedded JSON until the next regeneration.
- **Numbers, not text, on the wire.** Durations are integer
  nanoseconds under `durationNanos`, `null` below a percentile's gate.
  The row's matching key (`site:`, `name:`, `unnamed`) is internal
  and stays off the wire; only `label` is written, so no call site
  goes with a row yet (go-to-source from a row is #274).
- **"Tasks" reads like the report.** Durations use the report's
  `formatDuration` rules (`50.50ms`), not the task table's whole
  milliseconds, so "Timeline" and "Tasks" show the same text for the
  same number.
- **A block inside "Tasks", not a third tab.** Without JCEF "Tasks"
  is the whole tool window and there are no tabs, so a tab would
  vanish exactly where it is most needed. The block sits under the
  recording notice and above the task table in a vertical splitter,
  only when there is a group.
- **The fixture names tasks by call site.** The agent names a lambda
  `Class#method:line` and cannot give two tasks forked from one line
  two names, so the new contract fixture's rows are
  `RepeatedFixture#order:47` and so on, not `load` or `shard`; the
  fork in a loop is still one row of 10 runs.
- **Swing HTML is disabled in the new table only.** A name beginning
  with `<html>` renders as HTML in the existing task table too; that
  is #275, kept out of this change.

## 2026-12-03 - The report's embedded JSON escapes `<`, `TraceModelJson` does not (#265)

- **Only the embedded copy is HTML.** `HtmlRenderer` puts the model
  in a `<script type="application/json" id="trace-data">`, where the
  HTML parser still reacts to `</script` and to `<!--`: a string
  holding `<!--<script>` keeps the element open past its own end tag
  and the rest of the page becomes its text. `TraceModelJson` already
  writes `/` as `\/`, which stops `</script>` but not that. Writing
  every `<` as `\u003c` stops both, and `JSON.parse` reads it back as
  `<`, so the value is the same.
- **`TraceModelJson` stays as it is.** Its output (`--format=json`)
  is never parsed as HTML; it is the plugin's input and the contract
  goldens pin it byte for byte. Escaping there would change both for
  nothing. The cost: the report's "Export JSON" download equals
  `--format=json` as a JSON value but no longer byte for byte when a
  string contains `<`, as a stack trace with `<init>` does.
- **The tooltip escapes the whole label.** `failedLabel` stays raw,
  as its Javadoc says, and both writers of it - the Outcome cell and
  a bar's `<title>` - pass it through `escape`, type and message
  together; a crafted recording can put markup in the type too.

## 2026-12-03 - `ScopeOpened` names the scope's joiner (#156)

- **One nullable field, `joiner`, on `ScopeOpened`.** Both producers
  hold the caller's joiner before the event is committed:
  `TracedScope.open` before it wraps it, the agent's constructor
  advice as argument 0 of `StructuredTaskScopeImpl`'s constructor.
  Without it a fail-fast scope, an `allSuccessfulOrThrow` scope that
  failed and a custom joiner's scope gave identical reports. No event
  is added, so the sealed hierarchy and users' switches are untouched.
- **Built-in joiners by factory, found at run time.** The JDK's joiner
  classes are package-private and may be renamed in any release, so
  the name is `Joiner.<factory>`, the public static method that makes
  it, and the class-to-factory map is discovered once per JVM on the
  first scope open by calling every factory (throwing proxies for
  interface parameters). A fixed table would have needed a JDK 27
  measurement before code and would show internal names on a JDK that
  renames them; discovery is right on the JDK 28 early-access build
  with no change. Two factories returning one class give `Joiner.a or
  Joiner.b`: the instance cannot say which was used.
- **Everything else by `Class.getName()`, uncut**, the same rule as
  `callSiteClassName`, with a hidden class cut at its first `/` so a
  lambda's per-run suffix (possible on a later JDK; on 27 `Joiner` has
  two abstract methods) does not reach the recording.
- **Never at the application's expense.** A naming failure gives
  `null`; a discovery failure names every joiner by class. Discovery
  is lazy (never in `premain`, so the agent loads no
  `StructuredTaskScope` class early) and runs only for a scope the
  filter kept.
- **Two copies of the naming**, core's and the agent's, as for
  `TaskNameDeriver`, because the agent names no preview API.
  `ProducerJoinerIT` keeps them equal.
- **Shown in the metadata line, the JSON and the "Tasks" row only.**
  The tree view, the repeated-scope groups and the bar tooltips are
  #278. The JSON key sits after `ownerThreadId` so #250's and #66's
  keys do not move it. A report of a recording without the field is
  byte for byte as before outside the embedded JSON, which gains
  `"joiner":null`.

## 2026-12-03 - `ScopeCancelled` also records the JDK's cancel in `close()`, with a cause (#250)

Supersedes the "Joiner cancellations only" bullet of the 2026-12-01
entry (#65) for an interrupted owner and `close()` before `join()`;
timeouts stay out until #66.

- **The JDK cancels in `close()`, not at the owner's interrupt.**
  Measured on JDK 27.0.1 under a plain scope, `TracedScope` and the
  agent, 20 runs per row (the measurement comment on #250): when the
  owner is interrupted in `join()`, `join()` throws
  `InterruptedException` with every task still running and none
  interrupted, `isCancelled()` is still `false`, and the JDK cancels
  the scope and interrupts the tasks from `close()` on the owner
  thread. `close()` with tasks running and no `join()` does the same
  and then throws `IllegalStateException`. A `close()` after a
  `join()` that returned cancels nothing. So the honest moment for
  these cancels is `close()` entry: the moment `join()` threw is too
  early (the tasks run on, and every after-cancel time would be
  inflated), the moment `close()` returns is after the interrupts
  (0/20 at or before the first `TaskCancelled`), and a hook on the
  JDK's private `cancel()` would be agent-only, brittle on JDK 28 and
  no earlier.
- **One event, a new nullable `cause` field.** `joiner`,
  `owner-interrupted`, `close`; #66 adds `timeout`. No new event type,
  so no user's `switch` breaks. A recording without the field was made
  when `joiner` was the only cause, so readers take the absent field
  as `joiner`; an unknown, empty or blank value is a cancel of unknown
  cause, drawn, with no text, no #252 attribution and no #260 excuse.
- **The JDK's flag decides, not the producer's guess.** The close
  causes are emitted only when the owner's `join()` did not complete
  (interrupted, or never called) and `isCancelled()` is `false` at
  `close()` entry; row (d) and a scope already cancelled by its joiner
  or a timeout emit nothing. The agent finds `isCancelled()` by name
  at run time and needs its `join()` exit hook: without either it
  emits no close cause and the matcher-miss warning says so.
- **One once-guard per scope across causes.** Whichever cause reaches
  it first, on whatever thread, is the scope's one event. In the agent
  the guard moved from the joiner's handler to `ScopeState`, which both
  hooks share.
- **Owner-only.** Both producers record `join()` outcomes and act at
  `close()` only on the owner thread. This also fixes two things the
  close hook exposed: a `close()` from another thread (which the JDK
  refuses) no longer marks a `TracedScope` closed or drops the agent's
  state for the scope, and `TracedScope` now emits `ScopeClosed` when
  the JDK's `close()` throws (row (c)).
- **Each value and text in one place per module.** The analyzer's
  `CancelCause` holds the values it reads and the report texts
  (`close() after interrupted join()`, `close() before join()`), core's
  `ScopeCancelledEvent` the emitted values; the agent and the plugin
  have their own copies, since neither may load the other's classes.
- **#252 and #260 apply to `joiner` only.** Both close causes are
  committed on the owner thread, which for a nested scope is its
  parent task's thread; read as a joiner's cancel they would name the
  wrong task and excuse the wrong fork.
- **"Byte for byte as on `main`" holds outside the embedded JSON.**
  The report embeds `TraceModelJson`, which gains `cancelCause`, so a
  report of an old recording differs by that key and nothing else.

---

## 2026-12-03 - Dependabot watches the plugin's Gradle build (#189)

The plugin's Gradle build was watched by nothing, so its versions
moved only by hand: on 2026-11-24 the IntelliJ Platform Gradle Plugin
was two minor versions behind.

- **A `gradle` entry for `/scope-tracer-plugin`**, weekly, minor and
  patch grouped, a limit of five open PRs, like the other two
  ecosystems. It reads the `plugins` block and the literal
  dependencies of `build.gradle.kts` and `model/build.gradle.kts`,
  and the Gradle wrapper.
- **No version catalog.** Moving the versions into
  `gradle/libs.versions.toml` was the alternative. It would have
  touched every build file for a gain Dependabot's own reading
  already gives, and the two values a catalog would have added are
  the two that must not be bumped by a bot.
- **`platformVersion` and `gsonVersion` stay in `gradle.properties`,
  unwatched, on purpose.** `platformVersion` is the lowest IDE the
  plugin supports (it moves with `pluginSinceBuild` and
  `pluginMaxClassJava`), so a newer value would silently narrow the
  range users have; `gsonVersion` must match the Gson inside the IDE.
  Both are decisions, not drift. Whoever raises the supported floor
  does it by hand, in an issue.
- **Major versions are grouped out.** Only minor and patch updates
  are grouped; a major one arrives as its own PR for a human to read,
  as for Maven.

---

## 2026-12-03 - The fork that cancelled in onFork is named as the cancelling task (#267)

#252 left every task an `onFork` cancel stopped as plain `cancelled`,
because no task of the scope completes on the owner's thread. #260
already identifies that fork for the missing-events count, so the same
predicate drives the attribution.

- **Same predicate.** When `cancelThreadId` equals `ownerThreadId`,
  `HtmlRenderer.cancellingTaskId` returns the task for which
  `ScopeRecord.cancelledByItsOwnFork` is true; otherwise #252's thread
  rule is unchanged. Not identifiable (scope not closed, latest fork
  has a completion, a thread unknown) still gives plain `cancelled`.
- **The fork's own row says why.** It has no completion, so it read
  `—` / `incomplete`; it now reads `never started: its fork cancelled
  the scope` in the Outcome cell and both bar titles (detail and tree),
  and never `cancelled ← #`.
- **Not in the plugin.** The JSON is unchanged and the plugin's "Tasks"
  view shows plain `cancelled` and `incomplete` for every task, as it
  does for #252. Naming the cancelling task there needs the JSON to
  carry it, a separate task.
- **Valid only for a joiner's cancel**, as for #260: once #250 lands the
  rule holds only for the `joiner` cause.

---

## 2026-12-03 - The CLI also removes SLF4J's own properties (#143)

#58 made `--verbose` the only switch for the analyzer CLI's
diagnostics and removed every `logback.*` property. QA found that
SLF4J's own properties still printed its bootstrap lines on stderr:
`slf4j.internal.verbosity=DEBUG` adds a `SLF4J(D)` line, and
`slf4j.provider=<x>` adds an `SLF4J(I)` line (plus an `SLF4J(E)` stack
trace when the class does not exist). Nothing reached stdout.

Decision: `AnalyzerMain.configureLogging` removes every `slf4j.*`
property as well, before the first logger exists, so the claim "no
system property turns diagnostics on" has no exception. The CLI jar
bundles exactly one provider (Logback) and has no use for choosing
another; a user who wants SLF4J's bootstrap output has `--verbose`.
Only the CLI entry point does this: a program that calls the library
keeps its own properties.

---

## 2026-12-03 - A Logback file on the class path is not read by the CLI (#144)

QA found that a `logback.xml` or `logback-test.xml` placed ahead of
the `-executable` jar on the class path (`-Xbootclasspath/a:<dir>`,
also through `JAVA_TOOL_OPTIONS`) still turned the parser's WARN and
DEBUG lines on, on stdout, without `--verbose`. The issue left open
whether to configure Logback programmatically or to document that a
file on the class path is honoured. Chosen: the CLI ignores it, which
keeps "`--verbose` is the only switch" true without an exception.
Programmatic configuration was rejected for the reason in the #58
entry: `AnalyzerMain` is in the plain jar, whose classes must load
without Logback, and a reset after auto-configuration would still let
a stray file's appenders start and print its status lines first.

How: the CLI's configuration is renamed to
`scopetracer-cli-logback.xml`, a name Logback never searches for, and
`AnalyzerMain.main` sets `logback.configurationFile` (after removing
every `logback.*` property, as before) to that entry of the jar
`AnalyzerMain` was loaded from. An explicit file wins over every
search, so nothing ahead of the jar on the class path is read. When
`AnalyzerMain` is not loaded from a jar that holds the entry (the
plain library jar, a class directory) the property is not set and
the host's Logback is left alone. Nothing in the file's content or the
level property changes.

---

## 2026-12-03 - The agent attaches once per JVM (#124)

- **The first `-javaagent` wins; later ones warn and do nothing.**
  A second attach used to instrument every scope class again and
  emit every event twice. Ignoring it (rather than merging its
  arguments, or letting the last one win) keeps the rule simple and
  the first agent's state untouched; the warning names the ignored
  arguments, so a user whose `record` lost to a build tool's flag
  sees why.
- **The flag lives in the bootstrap copy of `ScopeTracerAgent`.**
  It is the one copy every `premain` reaches: directly under the
  original name, through `BootstrapEntry` under a renamed jar. A flag
  in the application loader's copy, or a system property, would miss
  one of the two routes or be visible to the application.
  `BootstrapEntry` asks before it appends, so the jar is appended,
  and the `added` line printed, once.
- **The later `-javaagent`'s arguments are not parsed**, so it
  prints no argument warnings and starts no recording: one line per
  extra flag, and nothing else.

---

## 2026-12-03 - A different jar on the bootstrap class path refuses (#122)

Decided while grooming #122, which asked whether the agent should
check that its boot-path classes come from its own jar.

- **It checks, and refuses.** A renamed `agent.jar` beside a
  different file with the original name, or a different agent jar
  on `-Xbootclasspath/a:`, puts that other jar's classes where the
  advice runs. Nothing can repair it at run time: the bootstrap
  loader is asked first. Tracing on would give a recording made by
  a jar the user did not attach, without a word; the agent refuses
  with one `WARN not tracing` line naming both jars and the fix, as
  #158 refuses rather than guess.
- **A byte-identical copy is not a mismatch.** Copies are compared
  by real path, then by content, so a second copy of the same build
  traces silently, as before.
- **The `-javaagent` jar is identified as in #128**, the last copy of
  `ScopeTracerAgent.class` on the system class loader, and only when
  it is not reachable from `java.class.path`. Otherwise it cannot be
  told from a `-cp` jar and the agent traces as before, so
  `-cp <fat-jar>:<thin jar>` never refuses falsely.
- **Only a jar with the check can make it.** The JVM runs the
  `premain` of the bootstrap copy, so an older release there is not
  detected. Accepted: nothing in the `-javaagent` jar runs then.
- **Its own class, `BootPathCheck`.** It reuses `BootstrapEntry`'s
  helpers, whose visibility was widened, so the diff stays out of the
  code #124, #131 and #171 change.

---

## 2026-12-03 - A transformed scope class the JVM would refuse is withheld, not only reported (#131)

The issue asked for a report. A report alone would leave the program
throwing `ClassFormatError` at its first `StructuredTaskScope.open`,
which breaks "a tracer bug may lose events, never break the
application". No listener can see the refusal (ByteBuddy reports
success first), so the agent checks the bytes itself before the JVM
gets them, and withholds them (returns `null`, so the class loads as
it was) when they would be refused. That loses the class's events,
exactly as a transformation ByteBuddy cannot apply does (#121).

- **HotSpot's exception-table and code-length rules, on the raw
  bytes.** Measured on Temurin 27.0.1 with #123's mechanism
  reproduced (the advice class's method renamed as it is loaded, so
  ByteBuddy finds no code for it): every advised method got an
  exception table entry `0 0 0` and the JVM refused the class with
  `Illegal exception table range`. These are the parser's checks, so
  they apply to the bootstrap loader, which skips the verifier.
- **Not `java.lang.classfile.ClassFile.verify`.** Measured on the
  same bytes: 0 errors for the refused class, and its default class
  hierarchy resolver loads classes, giving `ClassCircularityError`
  when run inside the transformation of `StructuredTaskScope$Joiner`.
- **Only what the transformation introduced.** If the original bytes
  fail the check too, the gap is the check's, and the transformed
  bytes pass on as before. The check runs only on the two scope
  classes, when they load or are retransformed; `premain` does none.
- **The same line and state as #121 and #130**, so a class still gets
  at most one `cannot instrument` line.

Not covered: a refusal for any other reason. None is known.

---

## 2026-12-04 - A last copy that names no jar refuses when there are two or more (#171)

QA on #158 found `Class-Path: fat2.jar agent.jar thin.jar#x`
tracing from `fat2.jar`, and `thin.jar agent.jar fat2.jar#x`
appending the thin jar and failing with `NoClassDefFoundError`.
Measured on JDK 27: `URLClassPath` builds a jar's base URL as
`jar:` + its URL + `!/`, so for `thin.jar#x` the `!/` lands in the
fragment, and `getSystemResources` lists the copy as
`jar:file:<dir>/com/.../ScopeTracerAgent.class`, with no `!/` and
no jar name. `jarOf` returned `null`, and `chooseJar` kept the
running copy, the #128 answer for copies that cannot be read.

Decided (PM, on QA's suggestion): the JVM appends the `-javaagent`
jar as a `jar:file:...!/` URL after every other copy, so a last copy
that names no jar was not appended by it, and the `-javaagent` jar
is reachable from the class path. With two or more copies the agent
cannot tell which is its own and refuses, as #158 does, naming the
last copy by its URL. The rule covers every such URL, not only the
fragment form (a directory or `jrt:` copy last, as in `-cp
agent.jar:classes/`, now refuses too, which is conservative), and a
`jar:file:` URL whose path cannot be decoded. Kept from #128: a
listing that throws, is `null` or empty, or holds one copy keeps the
running jar. The rename hint reads the running jar, then the other
copies that name a jar, so `thin.jar agent.jar fat2.jar#x` still
names the fat-jar's exact file name. The old unit test that listed
`jar:file:/no-separator.jar` among "nothing usable" built that URL
inside the listing, where it threw, so it never exercised the case;
the new tests build the URL as `URLClassPath` does.

Not handled: a `jar:file:` URL from a fragment entry whose directory
holds `!/` maps to a wrong path; that jar cannot be opened, so the
agent prints `cannot add` and traces nothing.

---

## 2026-12-04 - A concatenated recording warns, it is not separated (#197)

- **Detect and warn in the analyzer only.** `scopeId` is a per-JVM
  counter and JFR allows concatenated recordings, so a merged file
  repeats ids and the later scope overwrote the earlier one. The
  parser counts the distinct `scopeId`s with more than one
  `ScopeOpened`; the CLI prints one `analyzer: warning:` line and
  keeps the exit code.
- **Not separated by JVM.** That needs a JVM-identity field on
  `ScopeOpened` (a new nullable field, both producers, old recordings
  without it still ambiguous) or reading `jdk.JVMInformation` per
  chunk and re-keying every map, which also breaks the plugin's
  `"<scopeId>:<taskId>"` ids. The warning removes the silence, which
  is the defect; #64 already analyzes each forked JVM on its own.
- **Not in `TraceModel` or the JSON**, so the plugin's `:model` parser
  is untouched; the count travels in the parser's package-private
  `Parsed`, as the event count does.

---

## 2026-12-04 - ScopeOpened names the task that opened it (#241)

Decided while implementing #241; the issue left the schema to the
maintainer. Nesting by the thread of a task's completion event placed
a scope opened inside a still-running task, or one whose completion
was dropped, at the root.

- **Two fields on `ScopeOpened`, not a new event.** `parentScopeId`
  and `parentTaskId`, `0` for none (scope ids start at 1). A
  "task started" event carrying the thread id would add an eighth
  event type and a cost per task; the fields cost nothing per task.
- **The producer knows, the analyzer no longer guesses.** `TracedScope`
  and the agent's `TracingCallable` keep the running task in a
  `ThreadLocal`, set and restored around the task body, and the open
  path reads it. Two copies, core's and the agent's, as for the other
  shared logic; `ProducerNestingIT` keeps them equal.
- **The fields win, the thread-id rule (#92) stays as fallback** for
  recordings without them, and for `0`. A named scope that is not in
  the recording, or is the scope itself, is ignored. A named task the
  parent has no record of still nests under the parent scope.
- **Not covered:** a scope opened on a thread a task started itself,
  or inside a task of a scope the agent's filter dropped, has no
  traced task on its thread and stays a root, as before.

---

## 2026-12-04 - The fork wrapper guards itself (#90)

- **The task's outcome is the task's.** The completion events are
  emitted on the task's thread, inside the user's task and outside
  any advice, so `suppress = Throwable.class` does not cover them.
  Both wrappers (core's and the agent's `TracingCallable`) now catch
  `Throwable` around each emission and drop it; a tracer failure
  loses that event only.
- **A failure that cannot be read is still a failure.** When
  `getMessage()` throws, `TaskFailed` is still emitted with its
  `exceptionType` and a `null` `exceptionMessage`, rather than lost
  with the rest of the event: the field was already nullable, so no
  reader changes. `formatStackTrace` now catches `Throwable`, so an
  `Error` from the exception's `toString()` gives a `null` stack trace
  instead of losing the event.
- **The interrupt flag is not ours to set.** The wrappers re-set it
  before rethrowing `InterruptedException`, the usual idiom for code
  that swallows the exception, but these rethrow it. Measured on
  27.0.1: a plain scope's `Joiner.onComplete` sees the flag as the
  task left it (clear after `throw new InterruptedException()`, set
  when the task set it), and a task cancelled by the scope gets no
  `onComplete` at all. The wrappers now leave the flag alone.

## 2026-12-04 - Task outcomes and refused forks follow the JDK (#91)

- **Classified by the scope's state.** Read from 27.0.1's
  `SubtaskImpl.run` and measured by `ProducerOutcomeIT`'s plain run:
  the JDK makes any throw `FAILED`, an `Error` and the task's own
  `InterruptedException` included, unless the scope `isCancelled()`,
  which leaves the subtask `UNAVAILABLE`. Both wrappers now catch
  `Throwable`, and an `InterruptedException` is `TaskCancelled` only
  when the scope is cancelled. `cancel()` sets the flag before it
  interrupts, so a cancel's interrupt always sees it.
- **Only `InterruptedException` becomes cancelled.** A task that
  returns, or throws anything else, after the cancel keeps
  `TaskSucceeded` / `TaskFailed`, though the JDK leaves it
  `UNAVAILABLE`: the report's after-cancel texts (#65) are built on
  it, and following the JDK's state there changes the report's model,
  which is the maintainer's call, not this bug's.
- **The agent reads `isCancelled()` by name.** It names no preview
  API, so `ScopeCancellation` looks the method up once with
  `MethodHandles.publicLookup()`. Unreadable means the old rule
  (`InterruptedException` is cancelled), the common cause of one.
- **`TaskForked` is begun before the fork and committed after it.**
  Emitting after `fork()` returned would put its `startTime` after
  the task's start and after the `ScopeCancelled` of an `onFork`
  cancel (#260's rule needs it before); `begin()` keeps the time,
  and the event gains a duration nothing reads. The cost: a recording
  dumped between a task starting and its `TaskForked` commit shows a
  started task with no `TaskForked`, so tests that dump while a task
  blocks now wait for `fork()` to return before the task signals
  (found by QA as two flaky analyzer tests).
- **A refused fork gives its `taskId` back** by compare-and-set, so
  the report's `#N` stays contiguous without a lock; a non-owner fork
  racing the owner's may still leave a gap, which is harmless.
- **A `close()` that throws is #89's.** Its branch already changes
  both producers' close by a measured rule (a refused non-owner close
  emits nothing; an owner close that throws after closing emits), so
  #91 leaves close alone rather than conflict with it.
- **`formatStackTrace(Throwable)` is added beside the `Exception`
  overload**, which stays for binary compatibility.

## 2026-12-05 - `maxsize` and `maxage` arguments for the agent's own recording (#112)

Reverses the sentence in the #56 decision, "there is no argument for
it". The cap was left out to keep one flag one flag, and nobody had
asked. #112 asks whether a long-running service needs it, and it does:
250 MB is JFR's default for a recording a person starts and stops, but
a service that runs for weeks with `record` either fills 250 MB of
events it does not need (a day is enough) or holds less history than
an incident needs. The recording is the agent's own, so `-XX:StartFlightRecording`
options cannot reach it. Taken by the orchestrator for the maintainer,
reversible, flagged in the PR (option A of #112).

- **JFR's syntax and units, not our own.** `maxsize` is a whole number
  with an optional `k`/`kb`/`m`/`mb`/`g`/`gb` (any case; no unit is
  bytes); `maxage` is a whole number with a required `ns`/`us`/`ms`/
  `s`/`m`/`h`/`d`. Checked against `-XX:StartFlightRecording` on JDK 27:
  decimals (`1.5m`), a missing age unit and `2D` are rejected there too.
  Anyone who knows the JFR options knows these.
- **Zero is rejected, not "unlimited".** JFR reads `maxsize=0` and
  `maxage=0` as no limit. The agent would then put no bound on a file
  in a process the user did not write, which is what the 250 MB default
  was for. The default for `maxage` is already "none", so `maxage=0`
  adds nothing. An invalid value warns once and keeps the default,
  because `premain` must never throw and a warning plus a default is
  how every other argument behaves.
- **Both caps drop the oldest data.** Measured on JDK 27 (3,000,000
  events into a disk recording with `maxsize` 40 MB, then dumped): the
  file held events 808,764 to 2,999,999, the newest. So `maxsize`
  alone is not a "keep the first N MB" cap, and the issue's guess that
  it keeps the oldest events is wrong. What differs is the bound: size
  limits disk, `maxage` limits time and so is what a service wants
  ("the last hour"). With both, whichever is reached first applies.
- **Only the agent's own recording.** The arguments are read by
  `AgentRecording`, so without `record` there is nothing to cap. They
  print one warning rather than being silently ignored (the spec's
  rule that a meaningless argument is never silent), and the at-exit
  report, `jcmd JFR.stop` and a user's own recording behave as before.

## 2026-12-04 - A repeated package key accumulates (#152)

- **Option (a), not a new glob suffix.** No single glob meant "this
  package and everything below it": `com.acme.checkout*` also takes the
  sibling `com.acme.checkoutx`, `com.acme.checkout.**` skips
  `com.acme.checkout`. A repeated `include.package` / `exclude.package`
  key is now a union, so the two globs the user can already write
  combine. A suffix with its own meaning (`.**` as "and the package
  itself") would have made one more glob dialect to document and to
  keep stable.
- **Only the two package keys.** `include.name`, `exclude.name` and the
  rest keep "last wins": nothing asked for it, and changing a
  documented argument costs a CHANGELOG entry each. A single key
  behaves exactly as before.
- **Chosen without a maintainer answer on the issue.** The PM's
  stated preference was (a); it is the smaller, reversible-by-addition
  choice, and is flagged in the issue comment for the maintainer to
  overrule before 0.4.0 documents it.

## 2026-12-04 - The stress profile runs on JDK 28 early access as a third job (#177)

- **A job in `jdk-ea.yml`**, beside the build and `agent-preview` jobs, not a separate workflow:
  it shares the Saturday cron, `workflow_dispatch` and the workflow-path pull-request trigger,
  runs in parallel, and needs no second `cron` line to mail a failure to.
- **Under `-Pjdk-ea`, without `--enable-preview`.** The stress module already reads
  `scopetracer.test.preview` and `scopetracer.preview.flag`, which the profile switches off, so
  no test or POM change. The flag on 28 is `agent-preview`'s (#176), not repeated under load.
- **`install` first**, as `stress.yml`: the stress ITs need the agent fat-jar. Quality plugins are
  skipped there, as the build job already ran them.
- **Timeout 45 minutes**, above `stress.yml`'s 30: a matcher break makes the ITs wait for events
  that never come.

## 2026-12-04 - The bundle check looks at files, and `check` builds javadoc (#165)

`check-release-bundle.sh` checked artifactIds only, so a bundle missing a jar, a sources or
javadoc jar, the agent's `-agent` jar or the analyzer's `-executable` jar passed. It now requires,
per version directory of core, analyzer and agent, the pom, jar, sources and javadoc jars, plus
`-agent` for the agent and `-executable` for the analyzer; the parent POM needs only its pom. Each
missing file is its own annotation, and a missing artifactId stays one annotation. Signatures and
checksums are not checked: the `check` build skips gpg. An empty zip is "bundle is empty" (exit 1),
not "not a readable zip" (exit 2).

The `check` job no longer passes `-Dmaven.javadoc.skip=true`. Javadoc for three modules costs a
few seconds on a runner that already builds the bundle and the plugin, and without it the first
javadoc build was in `publish`, after the check had passed, and the check could not prove the
`-javadoc.jar` files exist.

## 2026-12-04 - The Timeline click script is tested in headless Chrome (#235)

- **Chrome, not a JS runner.** `TimelineClickBrowserTest` in the
  plugin's `:model` suite runs headless Chrome with `--dump-dom`: no
  new dependency, no protocol client, and the same Chrome the README
  image script already uses. A JS runner (jsdom, Playwright) would have
  needed the maintainer's yes for a new dependency, and jsdom is not the
  engine the IDE embeds. The page runs a harness script that dispatches
  `click` events at real elements and writes what a stub
  `window.cefQuery` received into the DOM; the Java test decides.
- **Against the committed gallery.** The reports are the analyzer's
  output, and CI's gallery step already fails when they are stale, so
  the test needs no analyzer jar. They are a Gradle test input, so a
  regenerated report reruns it.
- **Skipped locally, failing on CI.** No Chrome skips the test on a
  developer's machine; with `CI` set it fails, so the plugin job cannot
  go green without having run it. It belongs to the existing `plugin`
  job (which runs on every pull request), not the gallery step.

## 2026-12-04 - A fork on the cancel's own tick (#271)

- **The tie.** #260 takes the highest `taskId` forked at or before
  `cancelTime` for the cancelling fork. When the owner's next fork
  lands on the same clock tick as the `ScopeCancelled`, that fork is
  taken and the real cancelling fork, forked earlier, is counted
  missing: a false alarm. The clock cannot tell this from the
  cancelling fork itself being on the tick.
- **Prefer the fork strictly before the tick.** A fork on the tick with
  no completion is excused as never started by #248's rule whichever
  it is, so only the earlier fork's treatment is in doubt. Taking it
  errs only when the cancelling fork is on the tick and the earlier
  fork's completion was also dropped (two rare events together);
  taking the tick fork errs on the tie alone. The earlier fork is
  taken only when it has no completion: one with a completion ran, so
  did not cancel.
- **Spec §2 "Not counted" states it.** Only `ScopeRecord`'s private
  choice of the cancelling fork changes; no event, field or JSON key.

## 2026-12-04 - The joiner in the tree, the bar titles and the repeated groups (#278)

#156 named a scope's joiner in its metadata line, the JSON and the
plugin's "Tasks" row. The three other places the report names a scope
now show it too:

- **Tree row**: ` · joiner: <name>` after the task count, in the row's
  meta text and so in its `title`. The label already wraps, so a long
  class name needs no new CSS, and the `↳ task N of <parent>` text keeps
  its place before the meta.
- **Bar `<title>`**: ` | joiner: <name>` after the duration, in the one
  function that writes it for the detail view and the tree.
- **Repeated scopes: not split.** A group is every instance of one scope
  key; splitting it by joiner would make two groups of one key, change
  `RepeatedScopeStats`, the JSON `repeatedScopes` and the plugin's
  block, and hide the thing the group exists to show, how the same
  code path behaves over many runs. A group that mixes joiners says so
  with a `joiners:` line (name and instance count), which is a hint
  and not a statistic, so it is not in the JSON and the plugin's block
  does not show it. A group with one joiner, none, or one named and the
  rest unnamed has no line, so a report without joiners is unchanged.

Every one of the three writes nothing for a `null` joiner. The embedded
JSON is unchanged by this issue.

## 2026-12-04 - A fork racing a cancel can be recorded in the other order; not fixed (#261)

- **Measured, not reasoned.** `ForkAfterCancelSubject`'s `race`
  program: task 1 fails once released, the owner busy-waits 0 to 126
  microseconds (a different time each run) and forks task 2 without
  polling `isCancelled()`, and task 2's body records that it ran.
  3,840 runs per producer on one machine, on the code of #91: the
  agent had 4 runs where the task ran with its `TaskForked` at or
  after the `ScopeCancelled` and 8 where the JDK refused it with the
  `TaskForked` before; `TracedScope` had 3 and 8. In all 7,680 runs a
  task has a completion if and only if it ran.
- **What each case costs.** A task that ran has its completion, so
  the first kind is invisible unless that completion is dropped too.
  The second kind (the owner is descheduled between `begin()` and
  the JDK's check; gaps from 2 microseconds to 4 ms) is a false
  "Events are missing" of one task, about 0.2% of such races.
- **Not fixed.** The analyzer cannot tell a refused fork from a
  dropped completion: the recordings are the same. A producer could
  (the wrapper knows whether the body began) only by adding an event
  or a field, for a case that needs an owner that forks without
  polling while another task cancels, and costs one task in a notice
  that says the recording may be incomplete. If it is wanted later,
  a nullable field on `ScopeClosed` counting forks that never
  started, read with `hasField`, is the shape; the order rules would
  then drop out. `ForkAfterCancelIT.aRacedForkIsRecordedAsTheJdkRanIt`
  keeps the invariant (completion iff ran, the analyzer's count is
  exactly the no-completion forks before the cancel) and logs the
  two counts.

## 2026-12-04 - The report declares a script-only Content-Security-Policy (#277)

- **Worth it, as defence in depth.** #265 closed the known paths by
  which recording text reaches the page; a CSP means the next missed
  path does not run script. The report is a static file, so the policy
  is a `<meta>` tag, not a header.
- **A hash, not a nonce.** The filter script is fixed text; a nonce
  would need a fresh value per render and gives nothing a hash does
  not. The hash is computed from the same constant that is written
  into the page, so the two cannot drift.
- **`script-src` only.** The report's inline `style` attributes would
  need `'unsafe-inline'` or `'unsafe-hashes'`, which restrict nothing
  useful; moving them out is #306.
- **JCEF's `executeJavaScript`** is injected by the host into the
  frame, not loaded by the page, so a page CSP is not expected to
  apply. Not assumed: checked in `runIde` by the maintainer.

## 2026-12-04 - The stdout path is escaped only when it would break the line (#253)

Decided while grooming #253, as a recommendation for the maintainer; #135 had already kept the agent's INFO paths raw.

- **Conditional escaping.** `Report written to <path>` prints the path raw unless it contains a code point `CliText` escapes other than `\`; then the whole path goes through `CliText.escape`. Always raw leaves the one-line contract false for a path with a newline or an ESC; always escaped doubles every backslash and breaks copy-paste of Windows paths.
- **A backslash alone is not a trigger.** Otherwise the conditional would be always-escaped on Windows.
- **Cost.** An escaped line is not marked as such, so a raw Windows path like `C:\new\x.html` reads like an escaped line feed. Only a path that also holds a real control character is escaped, so in practice an escape sequence appears only when the path was odd.
- **`--verbose` stays raw**, multi-line by design.

## 2026-12-07 - Slow cancellations are called out against a fixed threshold, and a stuck task is a lower bound (#251)

Decided with the maintainer while grooming #251, which #65 left open.

- **A fixed 1 s default, one CLI option.** `--slow-cancel=<duration>` in JFR's duration syntax
  overrides it; the plugin uses the same default and has no setting. A rule relative to the
  scope's length was not chosen: a long scope would hide a task that held it open. The analyzer
  has its own small parser: `AgentConfig.parseAge` is package-private in the agent, which the
  analyzer does not depend on, and a dependency was not worth the 20 lines. Zero is rejected, as
  `maxage` rejects it. Slow is strictly greater than the threshold.
- **A marker and one line, no exit code.** The report and the plugin's "Tasks" view mark the
  task; the CLI prints one more `analyzer: warning:` line, so exit codes, which are stable from
  0.4.0, do not change. A `--fail-on-slow-cancel` was not added.
- **No slow flag in the JSON.** Slowness is a reader's rule against its own threshold, so the
  JSON stays the model's data; the plugin applies its default itself (`AfterCancel`).
- **A task still running when the recording ended is included, as a lower bound.** The recording's
  end is the `startTime` of the last event in the file, of any type: the cheapest honest bound,
  needing no new JFR event and no change to `docs/jfr-events.md`. It can be later than every
  scope-tracer event when the recording holds `jdk.*` events; a later end gives a larger lower
  bound, which is still valid and closer to the real time. It is not exact, so the text says `still running at least`. It applies only to a scope
  with no `closeTime`: for a closed scope a task with no completion is a dropped event or a task
  the JDK never started (#248, #260), and a time would claim what the recording cannot say.
- **The model gains `recordingEnd`, nullable.** A `TraceModel` built by hand, or from a file with
  no event, has `null` and gives such a task no text; its constructors are kept. The JSON gains
  a top-level `recordingEnd`, last, because the plugin needs it for the same text; a JSON without
  it parses as `null`.

## 2026-12-07 - A large recording gets a condensed report above 2,000 scopes (#117)

Decided by the maintainer ("summary plus the slowest and failed scopes once the count passes a limit"); the numbers and details below are the engineer's, to confirm.

- **Condense, do not lazy-render.** The report is a static file with a script-only CSP (#277); lazy rendering needs more script and the embedded trace anyway. Condensing keeps the per-scope rendering and the CSP as they are.
- **The limit is 2,000 scopes, nested ones included.** Measured on a recording of 3-task scopes (JDK 27, laptop): 1,000 scopes 4.7 MB, 2,000 9.5 MB, 5,000 24 MB, 10,000 47 MB, 30,000 143 MB, about 4.7 KB per scope, a fifth of it the embedded JSON. Up to 10 MB opens quickly in a browser; beyond it does not. Rendering is small next to parsing (30,000 scopes: 7.1 s unlimited, 2.3 s condensed).
- **Shown: the problem roots, then the 100 slowest of the others.** First the root scopes that failed, were cancelled or did not finish, at most 200 (failed first, then cancelled, then unfinished, each in open order). Then the 100 closed root scopes with the longest lifetime that are not already among those, longest first. So up to 300 roots are drawn, and a failed root that is also among the longest is drawn once, not counted against the 100. The selection is by root scope, so a nested scope comes with its root, and a root counts as a problem when it or a scope under it is one. The summary's outcome counts are by each root's own tasks, so they can differ from the problem count; the banner says which is which. Incomplete is in the first list because a scope still running at the end of a recording is what a hung process leaves. Both caps are fixed constants, not options: one option is enough.
- **No embedded trace, no export button.** The embedded JSON was 30 MB of 143. A partial trace behind "export JSON" would pass for the recording; the full data is `--format=json`. The filter script is untouched, so its hash is.
- **Never silent.** The notice says how many scopes are not drawn and how to get them; the CLI prints a warning line; the agent logs an INFO line.
- **The agent has no new argument.** It uses the default; a recording it wrote is still there to analyze with `--max-scopes=unlimited`. An agent argument is a follow-up if anyone asks.
- **The plugin is unchanged.** Its Timeline is the analyzer's HTML with no option, so a large recording shows the condensed page; its Tasks table reads the JSON. Task clicks work for the drawn scopes only.

## 2026-12-08 - The at-exit stress test accepts JFR's torn recording on JDK 27 (#118)

Decided by the maintainer (option "make the test honest"); the measurements are the engineer's.

- **What we saw.** `AgentExitStressIT` (a subject calls `System.exit(7)` with 32 held and 32 looping virtual-thread scopes, under the agent) failed in between about a quarter and a half of the runs on the `record` route (JDK 27.0.1.1, 4 cores; 8/30, 9/20, 4/10 in separate batches). The `.jfr` is torn: the chunk header is valid, one event has a size field of 0 (never patched), later events are intact. `RecordingFile` reads a few hundred to ~1,300 events and then throws `Event can't have zero size` (sometimes `Unknown string encoding` or an `EOFException`). The `dumponexit` route passes only because the default profile hides it; with `settings=none` it fails as often.
- **Where it comes from.** Only ScopeOpened and TaskForked are torn: the two events with strings over 16 characters, which JFR writes through its `StringPool` (`EventWriter.putString`). Making every string 16 characters or shorter gave 0 bad runs in 40. It needs writers still running at the dump (stopping them before `exit`: 0/30; a live `jcmd JFR.dump`: 0/20), virtual threads (platform threads, or one carrier: 0/20), and held plus looping scopes together. Controls with no agent (custom events, our event classes, `TracedScope` of the same shape, 100+ runs) never tore. Summary: seen only with the agent attached; it correlates with event strings longer than 16 characters (JFR's string pool); the root cause in JFR is not established and no agent-free reproduction was found.
- **Why the test accepts it.** We cannot fix the JDK, and nothing in the agent can order itself against JFR's shutdown hook. Each repetition must end one of two ways: a good result (report, parse, all 32 held scopes unfinished, closed looping scopes, one `HTML report written to`, no WARN), or exactly the torn file: the parser fails with one of three read errors, `Event can't have zero size`, `Unknown string encoding` or `Trying to read at N, but file is only M bytes` (any other failure fails the test), the file is a whole chunk (at least 100,000 bytes, the smallest torn file seen was 187 KB; magic valid; the header's chunk size equals the file size), the agent logs exactly one `auto-HTML generation failed` WARN, no `.html`. Exit code 7, no hang and no `.tmp` hold in both. The runs of the second kind are counted and printed per route, never silent. A regression of the exit wait or the dump (no `.jfr`, a hang, a report for a torn file, a parseable file without the held scopes) still fails.
- **Rejected for now.** Shortening the strings (joiner, task name, call-site class) to 16 characters would hide the limitation but drops information from events whose fields are never removed or renamed. A lenient reader that skips the torn event would be a large change in the analyzer for a file that JDK tools (`jfr print`, `jfr summary`, which spins at 100% CPU on it) cannot read either. Both can be reopened if the JDK does not fix it or real users hit it. Not shown to happen on other JDKs; we only measured 27.0.1.1.
- **This relaxes #118's original acceptance** (every run parses, no WARN) by the maintainer's decision: a run may end torn, as above.
- **The whitelist was widened on the maintainer's decision.** The first version accepted only `Event can't have zero size`; it flaked in about 1 of 20 to 30 `record` runs, because torn files also show the other two errors. They are what a truncated or overwritten file gives too, so they count only for a whole chunk (at least 100,000 bytes, JFR magic, header chunk size equal to the file size). Known gap: a mid-file corruption of another kind that gives `Unknown string encoding` or a read error in a file of the right size and header would pass. Measured on 4 good recordings with a 4-byte 0xff overwrite at 25 offsets each (100 files): 35 still parsed, 43 failed with one of the three accepted errors, 22 with others (constant pool or index errors); so about two thirds of the overwrites that break the parse would pass the guard. Truncation, an empty file and a missing file do not.

## 2026-12-10 - The report's CSP stays script-only; no `style-src` (#306)

Decided by the maintainer (option "decide against, record why"); the reasoning is the engineer's.

- **What the CSP is for.** #277 stops markup injected through a task or scope name from running script. `script-src` does that. It is the only injection with a real impact: a static, self-contained file with no network calls, cookies or origin of value has nothing for restyling alone to steal.
- **What `style-src` would add.** Injected markup could no longer restyle or overlay the page, only mislead by looking different. Injected markup is already escaped everywhere a name is written (#277), so this is a second layer against a bug that should not exist.
- **What it would cost.** The report depends on inline styles that carry data: per-depth `padding-left` on tree labels, per-scope and per-task `fill`, the legend swatches, the notice boxes, the timeline wrapper. A hash cannot cover attributes without `'unsafe-hashes'`, and `style-src 'unsafe-inline'` adds nothing. Removing them means a class per depth and per colour (or a CSSOM script, which moves rendering into the one script whose hash must not change), a change to every renderer (`HtmlRenderer`, `TreeView`, `CondensedReport`), and the plugin's click tests, for no protection against script.
- **Reopen if** a report is ever served from a shared origin, loaded with network access, or embeds user-controlled content other than escaped names. Then restyling stops being cosmetic.

## 2026-12-11 - No time limit on the at-exit report (#111)

Decided by the maintainer, on the measurement below.

- **Why it was open.** #56 writes the report synchronously on JFR's shutdown hook, so exit waits for it. At #56 it took about 3 s for 10,000 scopes (a 30 MB report). #117 then condensed any report above 2,000 scopes to about 5 MB.
- **Measured now** (JDK 27.0.1.1, 4 cores, `ExitSubject many <n>` with `-javaagent:...=record`, median of 5 wall times, minus the same run with `html=false`): 1,500 scopes about 0.14 s, 10,000 about 0.48 s, 30,000 about 0.78 s, 100,000 about 2.0 s. The report is about 5 MB at every size above the limit.
- **Decision.** No timeout and no "do not wait" option. The wait is under a second up to 30,000 scopes and grows about linearly. `html=false` already skips the report for anyone who cannot wait. Reopen if a user reports a slow exit or a service with far more scopes than measured here.

## 2026-12-15 - The GitHub Release is a draft until the plugin zip is attached (#330)

- **What happened.** v0.7.0 failed at "Attach the signed plugin zip to the GitHub Release": `publish` had published the release, the repository's releases are immutable, and GitHub refuses assets on a published release. The Marketplace upload came after that step and was skipped.
- **Decision.** `publish` creates the release as a draft, `publish-plugin` attaches the zip and uploads, and a last job, `publish-release`, publishes the draft. It runs whether `publish-plugin` succeeded, failed or was skipped, so a plugin failure still never holds back the Maven jars' release (as #42 decided); it does not run when `publish` failed.
- **Cost.** A failed plugin job now means a published release without the plugin zip that cannot be fixed afterwards; the remedy is the next patch release. Keeping the release a draft on failure would let a re-run attach the zip, but it would also hide the release the landing page's download links point at.

## 2026-12-16 - The signer is declared, and the Marketplace upload comes before the attach (#336)

- **What happened.** Release 0.7.1's `publish-plugin` failed in `signPlugin`: "No Marketplace ZIP Signer executable found". The IntelliJ Platform Gradle Plugin had resolved the signer implicitly for 0.7.0 and to nothing for 0.7.1, with no change in the build between them. `publish-release` then published an immutable v0.7.1 without the zip.
- **Decision.** `zipSigner()` is declared in the plugin build, as the error message asks. In `release.yml` the Marketplace upload runs before the attach, so a failure to attach no longer costs the upload. The signing itself could not be run where this was written; 0.7.2 is its first test.

## 2026-12-18 - Scope timeouts: the agent records them, `TracedScope` does not (#66)

Decided by the maintainer (option A), on the measurement below.

- **Measured** on JDK 27.0.1.0.2 (plain scopes, `TracedScope`, the agent; the output is on #66). `open` calls the private `scheduleTimeout(Duration)` on the owner thread. At the deadline a `ForkJoinPool.commonPool` worker runs a synthetic callback that, when the scope is not yet cancelled, sets `timeoutExpired` and calls `cancel()`, which interrupts the tasks. `Joiner.timeout()` is called only by `join()`, on the owner thread, after the first interrupt, and never when the joiner cancelled first, when the owner's `join()` was interrupted, or when `join()` was not called. The JDK accepts a zero or negative timeout and its timer then fires at once: a scope can be cancelled before `open` returns. `Configuration` is sealed (`withName`, `withThreadFactory`, `withTimeout`), so `TracedScope` cannot read the timeout it was given.
- **Decision.** The agent records `ScopeOpened.timeoutNanos` and a `ScopeCancelled` with cause `timeout`; `TracedScope` records `timeoutNanos` `0` and no timeout event, and the spec, the event docs and the report say so. `0` means unknown, `-1` a zero or negative timeout, saturation at `Long.MAX_VALUE`. A follow-up issue tracks `TracedScope`.
- **Hooks.** The duration comes from an enter advice on `scheduleTimeout(Duration)`; the moment from an enter advice on the timer callback, gated on `isCancelled()` being `false`, which is the JDK's own test. The measurement's comment on #66 proposed a hook on `cancel()` gated on the private fields `timeoutExpired` and `cancelled`. That needs ByteBuddy's `@Advice.FieldValue` to be optional; 1.18.17 has no such option, and a missing field would stop the scope class from being transformed at all, losing every event. The callback hook reads no private field. Its cost: ByteBuddy ignores synthetic methods by default, so the agent un-ignores exactly this one; and a JDK that renames the lambda is caught by the matcher-miss warning (#130), not silently.
- **Not recorded.** A scope cancelled by something else at the same moment keeps one event (the once-guard), and its cause may differ from the exception `join()` throws. A timeout that fires after the joiner cancelled, or after `close()`, emits nothing, as the JDK does nothing then.
- **Supersedes** "timeouts stay out until #66" of the 2026-12-03 entry for #250: the cause `timeout` now exists, for the agent.

## 2026-12-19 - Overhead is measured with JMH in an opt-in module (#84)

- **Decision.** The maintainer approved JMH 1.37 on #84. It is managed in the parent POM and used only by `scope-tracer-benchmarks`, a module in the `bench` profile, as `stress` is. The default `mvn -q verify` neither builds nor runs it. The benchmark classes are generated by JMH's annotation processor, so SpotBugs skips the `jmh_generated` package.
- **Method.** One benchmark class runs under three ways of tracing, chosen by the JVM it is forked into (`-Dbench.api`, `-javaagent`): untraced, `TracedScope`, agent. Time per open, join and close is the 0-task scope; per fork is the slope between 0 and 1000 tasks. Before any traced timing, a check run in the same JVM counts the recorded `ScopeOpened` and `TaskForked` events and fails the run when they are not what the workload opened and forked, so a benchmark that traced nothing cannot produce a number.
- **No CI gate.** Shared runners are too noisy for a threshold; the figure is refreshed by hand before a release. A gate is a separate decision.

## 2026-12-21 - Slow-cancel default lowered to 100 ms

- **Decision.** The maintainer decided that the default slow-cancel
  threshold (#251) is 100 ms, not one second, in the analyzer and in
  the plugin's "Tasks" view (#362).
- **Why.** At one second a stuck call that ran 235 ms and 305 ms past
  its cancel was not flagged at all (see
  `_docs/designs/2026-12-21-readable-reports-design.md`).
- `--slow-cancel=<duration>` still sets any other value.

## 2026-12-22 - The `join()` throw rule and the scope verdicts (#368)

Where `JoinThrow` and `RunVerdict` differ from, or add to, the
readable-reports design and its phase 1 plan. Checked against JDK
27.0.1 with the agent.

- **A failure after the joiner's cancel does not count.** The JDK
  leaves that subtask `UNAVAILABLE`: the joiner never sees it and
  `join()` does not throw for it, although `TaskFailed` is recorded.
- **`owner-interrupted` and `close` mean `join()` did not throw** the
  joiner's exception, whatever the joiner.
- **`anySuccessfulOrThrow`** threw after a `timeout`, even with a task
  recorded as succeeded (it returned after the deadline). The joiner's
  cancel alone shows a success, its event dropped or not; a task with
  no completion that did start makes the answer unknown.
- **No `Joiner.awaitAll`.** JDK 27 has no such factory (JEP 533) and
  no supported producer records it, so there are four JDK names.
- **A cancelled task under a cause this version does not know** reads
  "cancelled, cause unknown", as one with no `cancelTime` does.
- **Known limit: the parent task is an inference.** For a joiner the
  name does not decide, a parent task that catches the exception and
  returns reads "did not throw", and one that fails for an unrelated
  reason after a `join()` that returned reads "threw".
- **Known limit: old recordings.** One made before `ScopeCancelled`
  (0.7.0) or before `cause` (#250) cannot show an interrupted or
  missing `join()`.

## 2026-12-22 - The CLI warns of missing events separately from unfinished scopes (#245)

- **Decision.** A model with scopes gets up to two stderr warnings, from
  `TraceModel.missingEvents()`: one for events missing from the
  recording, one for scopes that had not finished, the two tiers of the
  report's recording notice (#68).
- **Why.** The single line called a dropped completion "still running or
  dropped" although the data proves loss, and said nothing about events
  the report left out. A recording with events left out, such as a
  `jcmd` window that starts while scopes are open, now warns.

## 2026-12-22 - A JDK tool starts no recording of the agent's own (#365)

- **What happened.** With `record=<file>` in `JAVA_TOOL_OPTIONS`,
  `jcmd`, `jps`, `jfr` and the other JDK tools attached the agent and
  opened the same file, emptying a service's recording. `jfr summary
  <file>` emptied the file it was asked to read.
- **Decision.** When `jdk.module.main` starts with `jdk.` or `java.`,
  the agent does not start its own recording and prints one line saying
  so. `sun.java.command` is not used (it names `jdk.compiler` for `java
  Source.java`), nor is the executable's name. Instrumentation, filters
  and auto-HTML are unchanged, and there is no new argument.
- **Given up.** `record` no longer records inside a JDK tool, which
  matters for `jshell --execution local`. `-XX:StartFlightRecording`
  still works there.
- **Not covered.** A second ordinary JVM on the same path (#369).

## 2026-12-23 - Setters, stuck tasks and the root cause (#374)

Where `RunFacts` differs from the readable-reports design's phase 1
plan.

- **Chains and causes name the scope with the task.** Task ids are
  only unique within one scope.
- **A stuck task says when its time is a lower bound**
  (`stillRunning`), so it is never written as exact.
- **A setter is a success.** A cancelling task that did not succeed,
  the never-started fork of #267 included, sets no time.
- **A slow task below, at any depth, explains the one above** only if
  it was still running after the upper scope's cancel. An earlier
  overrun does not hide a later one.
- **A failure after its scope's cancel is not blamed, whatever the
  cause.** The JDK ignores it after a timeout or an owner's `close()`
  too. `JoinThrow.counts` is unchanged.
- **A mirror that failed while another answered**
  (`anySuccessfulOrThrow`) is no root cause.
- **No root cause rather than a wrapper.** The descent also enters a
  scope that timed out, or that may have thrown and holds a failure;
  if it shows no failure to blame, or the recording cannot say it
  threw, the run has no root cause. The same holds for a scope whose
  `join()` threw with no failure from before its cancel.
- **Known limits.** The descent rests on `JoinThrow`'s inference: a
  parent that catches a nested scope's exception and then fails for
  its own reason is taken to have rethrown. A dropped completion, fork
  or cancel event can hide a stuck task, a setter or a failure. A
  recording made before `ScopeCancelled` (0.7.0) has no stuck tasks
  and cannot show that a failure came after a cancel. `TracedScope`
  records no timeout, so a traced timeout is never `DEADLINE`, and a
  parent that rethrew it is named as the root cause.

## 2026-12-23 - The steps of one run (#377)

Where `RunStory` differs from the readable-reports design's phase 1
plan.

- **A cause names the scope with the task** (`causeScopeId`), because
  task ids are only unique within one scope. A nested scope's opening
  has the task that opened it as its cause, not as its `taskId`.
- **A failure after its own scope's cancel is kept and marked**
  (`afterCancel`), under any cause: the JDK ignored it, and the report
  can say so. `RunFacts` uses the same test to blame a failure.
- **Rethrown only where `join()` is known to have thrown, or the
  scope timed out**, by the rule the root cause steps down with. A
  scope that may only have thrown leaves the step a failure.
- **A rethrow names the failure the root cause would step to**, the
  earliest from before that scope's cancel, not the first failed task;
  none when there is no such failure.

## 2026-12-25 - An answered `anySuccessfulOrThrow` scope is a success (#383)

- **Decision.** The maintainer chose to change `scopeOutcome`, the one
  outcome of a scope (#268), not only the repeated-scopes counts. The
  summary line, the groups, the filter bar, the overview's colours and
  the condensed report's choice of scopes follow with it.
- **Why.** Losing mirrors are cancelled on purpose, and one that fails
  before another answers is what the joiner is for. Changing the
  repeated-scopes table alone would have made one report disagree with
  itself.
- **Given up.** The filter's "Failed" and "Cancelled" no longer list
  these scopes, and a condensed report draws one only when it is among
  the slowest. A failed mirror still shows in its scope's section, where
  one is drawn, and in the `failed` column of the repeated-scopes task
  rows.
- **One rule.** `RunVerdict.answered` is the verdict itself, asked of a
  scope alone, so the counts and the verdicts cannot drift apart. Where
  the verdict is not `SUCCEEDED` (a timeout, the owner's `close()`, a
  missing completion), the outcome stays the worst task's.
- **Not covered.** Other joiners that stop their tasks on purpose, such
  as a quorum through `allUntil`: the name does not say the scope was
  answered.

## 2026-12-26 - A deadline is blamed, not an earlier failure (#375)

- **Decision, nested.** The maintainer chose "Blame the deadline". Where
  the root cause would step down into a nested scope that its deadline
  cancelled, the run has no root cause, and the `RETHROWN` step names
  that scope and no task. The earlier failure stays a step.
- **Decision, root.** For the root scope's own deadline (#387) the
  maintainer chose "Same rule at the root: A deadline clears the root
  cause at any level". The run has no root cause, whatever failed in or
  below the root.
- Both key on the scope's `cancelCause`, not its joiner or verdict,
  with one exception: a root `Joiner.allUntil` scope still names its
  earliest failure. Its `join()` returns on timeout, so the deadline is
  not a failure of the run, just as an `allUntil` deadline never clears
  a parent's cause.
- **Refines** "No root cause rather than a wrapper" (#374): a timed-out
  scope now gives no cause even when it holds a failure from before its
  cancel. And "A rethrow names the failure the root cause would step
  to" (#377): both ask `RunFacts.rethrownFailure`.
- **Not covered.** `TracedScope` records no `timeout` cause, so a traced
  scope, root or nested, can still name the mirror.
- **Known limit.** A custom joiner whose `timeout()` returns, with a
  parent that then fails for its own reason, is still read as a
  rethrow (#374's inference). The run now has no root cause instead of
  naming the mirror. The same holds for a root scope whose custom
  joiner returns from `timeout()`: the recording cannot tell that from
  a throw.

## 2026-12-26 - Kinds of run and their merged shape (#386)

- **Label.** A shape task or setter share is labelled as the
  repeated-scopes rows are: first non-blank name, else call site, else
  `(unnamed)`. The phase 1 plan had call site before name. A share's
  label comes from the setter tasks it counts.
- **Never-started tasks** are counted in no field, and a fork point
  with no other task is left out. That includes the fork whose `onFork`
  cancelled its scope, which the repeated-scopes table still counts.
- **Missing opener.** A scope whose opening task is not recorded, and
  everything under it, is in no shape node. Its run still counts.
- **Durations.** A task's p50 is over its succeeded tasks only, as in
  the repeated-scopes table. A kind's duration leaves out a run whose
  root never closed, whatever its verdict.
- **Share denominator.** Both setter shares are of the runs whose root
  has a setter.
- **Additions.** `Share` has a call site, `ShapeScope` counts
  `ownerCancelled`, and child scopes are ordered by median open offset
  from the opening task's fork, then key.
- **No recursion** in merging or building, so a chain of 10,000 scopes
  works. The records themselves still recurse in `equals`, `hashCode`
  and `toString`.

## 2026-12-27 - Findings per kind and the recording summary (#392)

Where these differ from the phase 1 plan, or settle what it did not
say:

- **Failed the same way** covers only root verdicts `FAILED` and
  `FAILED_THROW_UNKNOWN`; hidden failures and deadlines have findings
  of their own. Runs with no root cause are one finding with every part
  of the cause null, listed last. It does not say they failed alike.
- **Ignored cancel** keeps, for each occurrence, whether the task was
  still running, so a lower bound is not read as an exact time.
- **Deadline.** The timeout is given only when every timed-out scope
  has the same known one. The task still running has a call site.
- **Hidden failure** is one per task key, so no task is blamed for a
  run in which another one failed. A run can be in several.
- **Slowest** has a call site, and there is none when no run is
  strictly longer than the 95th percentile.
- **Failed but answered** needs a counted failure of the root from
  before the scope's cancel. A cancelled loser that threw, or a mirror
  that failed in a nested scope, does not make it.
- **Order.** Kinds are sorted by distinct runs in problem findings,
  which already puts every kind with one before those without.

## 2026-12-27 - Kinds and findings in the JSON (#393)

- **`shape` is a flat list.** Each scope points to its parent scope and
  task by index. A tree would nest as deep as the scopes do, so the
  writer and Gson would recurse, and the plugin's contract test, which
  lists every key path, would have no end of them.
- **`slowCancelNanos` is written.** The JSON had no slow flag because
  the threshold is the reader's. Stuck counts and `ignoredCancel`
  depend on a threshold the analyzer applied, so the JSON says which.
- **`--slow-cancel` reaches the JSON**, and the report's embedded JSON
  uses the threshold of the page, so the two agree. The plugin passes
  no option and gets 100 ms.
- **Counts by verdict and by what ended a run have every value**, zeros
  included, so a reader needs no list of them to know one is zero.
- **An unknown finding type fails the plugin's parse**, as an unknown
  outcome type does. The plugin bundles the analyzer of its own
  version, so only a development build can meet one.
- **Comparing reports.** A run's verdict depends on the joiner and the
  cancel cause, so two models that differ in either have different
  `kinds`. The tests that say such reports differ only in their text
  leave `kinds` out.

## 2026-12-27 - The run view's words (#394)

The points where #394 differs from the phase 3 plan's tables, or
settles what they leave open. The issue's tables are the rule.

- **Claim no more than the recording shows.** A missing `ScopeClosed`
  reads "does not show `R` finishing", not "had not finished". With no
  root cause the recording "does not say which failure caused it": the
  times of the failures are recorded, so "which came first" would be
  false. A recording with no `ScopeCancelled` names no winner, so
  `T` "answered", not "answered first". A success before a failed
  scope's cancel is not said to be unused: a `catch` block can still
  read it, so `join()` only "throws instead of returning" it.
- **A joiner's cancel is told as recorded.** "Its joiner cancelled `R`
  after `T` returned", not "had what it needed", which is a guess at
  its reason; an answered scope's joiner "cancels `S`", not "the
  rest", since there may be no rest.
- **An unknown cause says what is missing.** With no cancel event the
  lede says so, and that a recording made before 0.7.0 looks the same
  as a deadline on a `TracedScope`.
- **`R`'s `join()`.** Where the root finished over a failure the
  headline says whose `join()` did not throw: a nested one may have.
- **`join()` could not return before the last task.** The approved
  prototype said it "set the time", and that it "sets how long `S`
  takes". Both can be untrue, since the owner may work on after
  `join()`.
- **No wrapper is named.** With no root cause the headline names no
  task, the root's failed one included. With several counted failures
  that `join()` did not throw for, it counts them.
- **No "too" where nothing else need have failed**: a rethrown
  deadline, and an interrupted opener.
- **Own rows** for what the plan leaves out: an answered scope with one
  task or with no nameable winner; a joiner cancel by a success or a
  never-started fork in a run that succeeded; an
  `anySuccessfulOrThrow` scope in which nothing succeeded; a rethrow
  after the parent's cancel; a cancelling task that was itself
  cancelled; an unknown or blank cause; missing threads, joiners,
  openers and timeouts.
- **"Finishes last" is not said of `anySuccessfulOrThrow`.** With no
  cancel event such a scope did not wait for its last task.
- **Discarded on purpose.** The tasks of an answered scope, and every
  task under one of its tasks that did not succeed, are left out of
  the cancelled and nested-failure counts.
- **Names.** Only `Class#method:line` is shortened, so `order #12`
  stays whole. Tasks of one scope with one label get ` #N`, scopes of
  one run with one name get ` (K)`. A joiner is its recorded name
  without `Joiner.`.
- **Several.** Nested failures in more than one scope are counted "in
  K nested scopes". Of several stuck tasks the longest is named (ties:
  first step), and "So did K other tasks."
- **`StepKind` and `Step` stay nested in `RunStory`**, as merged; the
  plan's `StepKind.java` is not added.
- **Text.** An exception is named by its class name after the last
  `.`; a message is one line of at most 200 characters, and a missing
  or blank one is left out with its colon.
- **Nothing to name.** A scope without tasks "forks no tasks", a
  rethrow whose task is not known starts "A task failed in `S`". A
  timeout that is not positive is "zero or less" where a scope opens;
  elsewhere a zero or missing one reads "its deadline", with no time.
- **Verdict words** for the strip: succeeded, failed, failure ignored,
  task failed, timed out, cancelled, tasks cancelled, unfinished.
- **Tone.** `CLOSED` is `OPEN`, since `tone` sees only the step.

## 2026-12-27 - The plugin offers the IDE's JDK download (#186)

- **One experimental API.** `SdkDownload.EP_NAME` is
  `@ApiStatus.Experimental`, the only such usage `verifyPlugin` reports,
  and is accepted. The public way in,
  `ProjectSdksModel.createDownloadActions`, starts downloading before
  the plugin can refuse a JDK older than 27. The rest of the API used is
  public. If the field changes, the offer breaks, not the choice among
  registered JDKs.
- **The version is checked after the dialog.** Filtering the dialog
  needs `JdkItem`, which is `@ApiStatus.Internal`. By then the platform
  may have created the empty target directory; the plugin deletes
  nothing itself.
- **A traced run's recordings are kept** when no JDK can analyze them,
  because the run cannot be repeated for free. The error names the
  directory. They are not deleted later either.
- **No automatic rerun** after a download: the user may have moved on.
- **No automated tests.** The change is IDE wiring in the root plugin
  module, which has none; the version rule is `TracedLaunch`'s, tested
  in `:model`.
- **The plugin cancels the download itself when the project closes.** In
  2026.3 the indicator of a running `Task.Backgroundable` belongs to the
  application and outlives its project, so the download went on and kept
  "one at a time" busy for every other project. A light service of the
  project (of the application, when there is none) holds the indicator
  and cancels it when disposed, which also covers unloading the plugin.

## 2026-12-27 - The recording starts beside the instrumentation (#169)

- **Decision.** With `record`, `premain` starts the recording on a
  thread of its own, installs ByteBuddy itself, and joins the thread
  before it returns. JFR's initialisation (about 115 ms) and the
  install (about 200 ms) need nothing from each other. In one session
  medians went from 395 to 310 ms (plain `main`) and from 554 to 465
  ms (one scope, -16.1%); without `record` nothing changed. Over the
  quiet sessions, the engineer's and QA's, the gain was about 20% for
  the plain `main` (18 to 22%) and about 15% for one scope (14.0 to
  16.1%), so the latter sits on the 15% the issue asked for.
- **The thread only starts the recording.** The JDK-tool check (#365)
  is made before the thread is created, and again where the recording
  is started. The listener for the auto-HTML report is registered
  first. The thread's one line is printed by `premain` after the join,
  so the order on stderr does not depend on which was faster. It
  inherits everything from the `premain` thread, because JFR's own
  threads inherit from it. An interrupt does not end the join.
- **Why it cannot deadlock.** The two threads share no lock and only
  `premain` waits. Class initialisation was measured, not reasoned:
  for each class either thread initialises, a fresh JVM listed what
  its initialiser initialises in turn, with and without CDS. The only
  cycle in the JDK's classes is `ZoneRulesProvider` and its subclass,
  which only the recording thread uses; ByteBuddy's are an enum and
  its constants, and `JavaDispatcher` with a nested class only it
  uses. The recording thread's classes also pass through ByteBuddy's
  transformer once it is registered. On a quiet machine JFR is done by
  then, so an agent that delayed class loading at random forced it:
  500 runs (100 with a renamed jar), 488 of which had such loads, all
  recorded the same events.
- **SIGTERM in `premain` (#167)** hangs as before; the window is
  shorter. 100 runs each, signalled 30 to 450 ms after launch: 81
  hangs before, 56 after.
- **Rejected**, all for the agent without `record`: skipping
  retransformation when `StructuredTaskScope` is not loaded (about 19
  ms, and nothing for a program that opens a scope); narrowing
  ByteBuddy's `ignore` (no change); an uncompressed fat-jar (about 17
  ms for 15.8 MB instead of 5.3 MB); ByteBuddy built lazily or in the
  background (#167); `java.lang.classfile` instead of ByteBuddy (a
  redesign, not measured).
- **Given up.** The program's thread ids may be shifted by one more
  short-lived thread, as they already are by JFR's.

## 2026-12-27 - `ScopeRecord` remembers one cancelling fork (#378)

`neverStarted` is asked once per task, and the fork whose `onFork`
cancelled a scope is only known after reading every task. A record
cannot hold an instance field and a new component would change its
public API and `equals`, so the answer is kept in one static slot for
the scope last asked about, matched by identity and held weakly. One
slot cannot grow and needs no lock. Its cost: callers alternating
between two scopes that both need the answer compute it each time,
which is correct and no slower than before. Rejected: wrapping
`tasks` in a list that carries the answer (changes what `tasks()`
returns), and an identity map (more code, and something to evict).

## 2026-12-28 - What the cause diagram draws (#403)

The rules of `CauseDiagram`, added to the phase 3 plan's Task 3 or
changed from it. Nothing calls it yet, so the spec does not
describe it. The diagram attributes nothing itself: what it shows is
what `RunStory`, `RunFacts` and `RunVerdict` say.

- **D1, the cancelling task** is the `CANCELLED` step's
  `causeTaskId`. `HtmlRenderer.cancellingTaskId` is not called again,
  as it is slow for a very large scope (#378).
- **D2, `data-step`** is on the numbers and on the "cancels" and
  "join() throws" arrows only. Boxes, scopes and "opens" arrows are
  always there.
- **D3, `data-end-step`** is the first step at or after the task's
  end, or the last step when none is; 0 for a task that never
  started, absent for any other task with no end. A folded box has
  the largest of its tasks', and none if one of them has none.
- **D4, "not ended yet"** is what a box says before that step, not
  "running": the task may not have been forked by then.
- **D5, a scope** says its verdict in a word, so that colour is not
  the only sign, and for `owner-interrupted` and `close` one more line
  has the cancel's cause. The outline is neutral for a success, the
  failed colour for the three failed verdicts, the cancelled one for a
  deadline and both cancelled verdicts, grey for unfinished.
- **D6, a scope whose opener is not recorded** is inside its parent's
  container after the tasks, with no "opens" arrow and its number on
  its own container.
- **D7, "kept running D"**, not "ignored the cancel": the recording
  does not show intent. A task that only waited on a slow one below it
  does not say it.
- **D8, "success after the cancel" and "failed after the cancel"**:
  the JDK ignored the result, so the plain word would mislead.
- **D9, "root cause"** is only in a run with a failed verdict or
  `TIMED_OUT`; any other has no failure to explain. **"Finished
  last"** needs two tasks and a joiner that is not
  `anySuccessfulOrThrow`, as in the words.
- **D10, no "join() throws" arrow** from a nested scope whose
  `JoinThrow` is `UNKNOWN`, and no "cancels" arrow from the task that
  opened a scope whose owner was interrupted.
- **D11, a number** is on what its step is about: the root's top
  corners for its open and close, the "opens", "cancels" or "throws"
  arrow, or just above the task's box. A cancel with no arrow, and a
  nested open with no known opener, are in the scope's header.
- **D12, a folded box** reads the tasks' common label and `×N`, `task
  ×N` when they are unnamed, and the call site when their names
  differ. It gets one "cancels" arrow.
- **D13, at most 40 scopes** as well as 40 boxes: nested scopes can be
  empty, so boxes alone bound neither depth nor width. Past either:
  "This run is too large for a diagram. See the steps and the clock."
- **D14, long text**: a character counts as 0.6 of the font size, and
  a wide one (CJK, Hangul, kana, fullwidth forms, emoji) as twice
  that: counted as one, such names spilled out of their boxes. A list
  of code point ranges and `Character.isEmoji` past ASCII say which.
  Combining marks, joiners and variation selectors count as one, so
  some texts are cut earlier than they need to be. A state is never
  cut, and all boxes of a diagram are as wide as its longest one
  needs. A label, scope name or joiner is cut with `…`, and the whole
  text is in a `<title>`.
- **D15, `--ignored-text`** is defined in this stylesheet, the first
  to draw with it, and not in Task 5.
- **D16, the svg is a `group`**, not an `img`, which would hide the
  boxes from a screen reader. Each scope has a label, the numbers are
  hidden since the steps say the same, and there are no ids outside
  the shared arrowheads, so several runs fit in one page.

## 2026-12-28 - What the clock of a run draws (#411)

The rules of `RunTimeline`, added to the phase 3 plan's Task 4 or
changed from it. Nothing calls it yet, so the spec does not
describe it.

- **D1, the cancelling task** is the `CANCELLED` step's
  `causeTaskId`, for the notes and for the bars' titles.
  `HtmlRenderer.cancellingTaskId` is not called again (#378).
- **D2, the axis** covers every time of the run's scopes, as the tree
  view's does. It reaches the recording's end only when a task's bar
  runs to it; widening it always would squeeze a short run in a long
  recording.
- **D3, at most 9 ticks.** `niceTickIntervalNs` stops at 5 s and gives
  more for a run past about 40 s. There, and where labels would be
  too close, a whole multiple of it is used.
- **D4, one svg at its natural size**, in a container that scrolls
  sideways, so that text never shrinks. Labels are cut with `…`, with
  the full text in a `<title>`. Notes are never cut: they are what the
  row says.
- **D5, a task's note** is `D · state`, the state being the text of
  its box in the cause diagram, from the same code. A bar that runs
  to the recording's end has "at least D". With no end recorded, or
  one before the fork, there is no duration and the bar is a stub at
  the fork.
- **D6, a scope's note** is `D · verdict`, then the cancel's cause for
  `owner-interrupted` and `close`, then "opener not recorded" where
  that is so. No duration without a close or with one before the open.
- **D7, the outline** is on the task `criticalTaskId` names for its own
  scope, so that it agrees with the bar's title, also below a scope
  that failed. Scope bars have none.
- **D8, hatching** is on task bars only, from their own scope's cancel
  to their end. A parent's cancel hatches nothing in a child scope,
  whose own cancel says when it was told to stop.
- **D9, the cancel and deadline markers** cross their own scope's rows
  only. One line across the descendants, as in the prototype, reads
  as if it cancelled them.
- **D10, a step's number** is at its time, over the bar of the scope or
  task it is about: a nested open and a cancel on the row of the scope
  that opened or was cancelled. Numbers too close to each other are
  spread evenly around their times, in step order. They are not links:
  a link would change the address, which picks the run shown.
- **D11, rows** are a scope, then its tasks in fork order, each
  followed by the scopes it opened. A scope whose opener is not
  recorded comes after its parent's tasks, and its note says so, as
  the indent alone would blame the last task. The indent is one step
  per level and half a step more for a task, and stops growing at 8
  levels, as in the tree view.
- **D12, above 200 rows** the clock starts closed, and its heading is
  "The same run on a clock (N rows)".
- **D13, the row carries the ids**, not the bar, so that a click on the
  label or the note finds them too. There is no `data-end-step`: rows
  and bars are there whatever step is shown.

## 2026-12-28 - An empty `anySuccessfulOrThrow` scope failed (#397)

Such a scope read as succeeded, although its `join()` throws. The
maintainer decided that it stops counting as succeeded. That it counts
as `FAILED`, and the rest, was the team's choice: an existing value,
so no new JSON key or value. `scopeOutcome` already read it as
incomplete and is unchanged.

Limits, not fixed: a success is misread only if both its `TaskForked`
and its cancel are dropped; without `join()`, a dropped
`ScopeCancelled` reads as `FAILED`; a parent that catches the
exception and fails later for its own reason is taken to have
rethrown.

## 2026-12-29 - The run view as a page (#414)

The rules of `RunPage` and its script, added to the phase 3 plan's
Task 5 or changed from it. Nothing calls the page yet, so the spec
does not describe it.

- **D1, the cancelling task** in the exact numbers is the `CANCELLED`
  step's `causeTaskId`, as in the diagram and on the clock.
  `HtmlRenderer.cancellingTaskId` is not called again (#378).
- **D2, a link of the strip** says the run's number, since runs of one
  name are common, the root's name as the steps show it, the verdict
  in words, and the duration when the recording has one. It has the
  success colour for a success, the failed one for the three failed
  verdicts, the cancelled one for a deadline and both cancelled
  verdicts, grey for unfinished.
- **D3, no run is written `hidden`**: the script hides all but one.
  Without the script every run is shown and the strip's links jump to
  them. Only the controls that need the script are written `hidden`.
- **D4, the run shown first** is the first whose verdict is not
  `SUCCEEDED`, else the first. Java decides it and marks it
  `data-first`.
- **D5, the address**: `#run-N` shows that run; the id of something
  in a run shows its run, opens what is closed around it and scrolls
  to it; the id of something outside every run leaves the run; and
  anything else, or no fragment, shows the run of D4 (`data-first`),
  which need not be run 1. The fragment is only looked up as
  an id. The script never writes the address, so Back and Forward walk
  the runs that were chosen. When the address changes to another run
  the focus goes to its headline, at load it stays.
- **D6, `scope-K`** is the id of the root's heading in the exact
  numbers of run K+1, so today's links into a report still work.
- **D7, the step player**: a run starts at "all", from where "Next"
  goes to the first step and "Back" to the last. At either end a
  button is `aria-disabled` and keeps the focus. A line says "Step K
  of S" or "All S steps" ("1 step" for one). A step whose number is
  outside the box its drawing scrolls in is scrolled into it, never
  the page. A run with no diagram has no buttons and no line; its
  steps still mark their number on the clock.
- **D8, at step K** the diagram hides what has a later `data-step` and
  marks `pending` the boxes whose `data-end-step` is later. A box with
  no recorded end, or whose task never started, is never `pending`:
  the recording does not say that it had not ended. SVG elements are
  hidden by a class, as `hidden` has no effect on them.
- **D9, the clock** marks the current number and hides nothing.
- **D10, Space as well as Enter** opens a task's numbers, and Escape
  on the marked row goes back to where the reader came from. The key
  press is sent on as a click with `detail` 0, so the plugin's
  listener on the document hears it.
- **D11, no motion**: no transition, no animation, no smooth
  scrolling, so there is nothing to turn off.
- **D12, a narrow screen**: the page has a viewport meta, the steps go
  below the diagram, and drawings and tables scroll in boxes of their
  own.
- **D13, printing** shows every run with all its steps, whatever the
  screen shows, without the strip and the buttons. Closed blocks print
  closed.

## 2026-12-29 - The run view is the report of a few runs (#417)

- **D1, which recordings get it**: those with 1 to 12 runs, no more
  scopes than `maxScopes`, and every scope in one of the runs. The
  limit wins over the number of runs, so a recording above it is
  condensed as before. The third condition is for hand-built models:
  `Run.of` leaves out scopes on a parent loop and all but the first
  with one id, and the page would lose them without a word. Every other
  recording keeps `ClassicReport`'s page byte for byte. Two pages exist
  until phase 4 gives many runs an overview.
- **D2, what a small report no longer has** until then: the search and
  the outcome filters with "Errors only", the legend, the recording
  overview, the groups of repeated scope names, the tree view and the
  timeline of each scope. With at most 12 runs the strip of runs does
  the finding, and the clock shows every scope on one axis.
- **D3, what `GalleryMain --check` ignores on the new page**: the order
  of the steps within one run, since scopes opened by tasks forked back
  to back open in either order; and, only for a scenario with
  `noteMayMove`, which task the lede and the step for the task that set
  the time name as the last. A step that changed, came, went or moved
  to another run is reported, and so is a changed headline, state or
  cancelling task.
- **D4, the size limit of a gallery report** is 220 KB, up from 160.
  The example report of nine runs grew from 143 to 206 KB, half of it
  diagrams and clocks. The maintainer chose the number.
- **D5, the steps are beside the diagram only when all of it fits
  there** (from 900 px, as before), else below it. In #414 they had a
  fixed column beside it, which at 1200 px cut off the last box of
  `fail-fast`, one of the two the text sends the reader to. The two
  parts are a wrapping flex row, so the browser compares the diagram's
  real width with the room there is; no width is written in Java and
  no script measures. What stays in view is a block inside the
  diagram's part, which is taller than the block only beside the steps,
  so below them nothing is held. The gallery page is 80 px wider
  (1120 px), as `fail-fast` was 16 px too wide for its frame even with
  the steps below. The README image stays at 1440 px, where the four
  boxes and the steps are side by side.

## 2026-12-29 - The recording says what `join()` did (#399)

The maintainer decided that the event says it, after two scopes whose
`join()` threw read as succeeded. The fields and rules are the team's.

- **D1, three fields on `ScopeClosed`**: `joinOutcome`,
  `joinExceptionType` and `joinTimedOut`. Not a new event: a scope has
  one answer, known at its close, and a new type would break every
  exhaustive `switch`. No message: that of a JDK joiner's
  `ExecutionException` repeats its cause, which can hold application
  data. Not the cause's class either: a task or a joiner can throw
  `CancelledByTimeoutException` itself, so it does not prove a
  deadline, and `joinTimedOut` does. The class of the exception is
  kept because nothing else says what happened when `join()` threw and
  no task failed.
- **D2, which `join()` counts**: the owner's first that completed, by
  returning or by throwing anything but `InterruptedException`. An
  interrupted one counts until a later one completes. This supersedes
  the rule of #250, in the agent's code and in the event docs, that an
  interrupted join stays incomplete: on JDK 27.0.1.1 a second `join()`
  waits and returns, and `close()` then cancels nothing, yet both
  producers recorded `owner-interrupted`. An `InterruptedException`
  from the joiner's own `result()` or `timeout()` is `threw`, as the
  JDK's join is complete by then.
- **D3, a `TracedScope` deadline** is named from the JDK having called
  the joiner's `timeout()`, which only a `join()` that found the
  deadline passed does. There is still no `ScopeCancelled` and no
  duration for it, so #66 and #350 stand, and the report says that it
  does not know when the deadline was. It narrows two limits noted
  with #375 and #387: a traced scope's deadline now clears the root
  cause as the agent's does, and a nested scope whose `join()`
  returned at its deadline no longer passes for the one that threw. A
  root scope whose custom joiner returns from `timeout()` still has no
  root cause.
- **D4, the recorded fact replaces the inference** of #368 wherever
  there is one, also where the two disagree. A recording without the
  fields, or with a value this version does not know, keeps the
  inference, so its report does not change.
- **D5, an interrupted or missing `join()` reads "cancelled"** even
  with no cancel event for it, which is so when the joiner or a
  `TracedScope`'s deadline had cancelled the scope first: nobody got
  its result, so it did not succeed. No new verdict: the words already
  say which of the two it was.

## 2026-12-30 - The drawings' repeated attributes are in the stylesheet (#422)

- **D1, a drawing needs its page**: the font sizes, text anchors and
  corner radii of the cause diagram and the clock are rules of the
  page's stylesheet, no longer attributes of every element. An SVG
  copied out of the page loses them, as it already lost its colours.
  That is accepted because nothing exports one.
- **D2, the size reached**: the order-processing report, rendered from
  one recording before and after, went from 211,344 to 192,006 bytes,
  9.2% smaller, against the 10% in the phase 4 plan. What would be left
  to move stays in the markup. The bars' inline fills: moving them
  saves 0.5% on this report and makes the eight small gallery reports
  slightly bigger. `r` of the diagram's pins and `marker-end` of its
  arrows: together they are 0.4% of this report, and the rules in
  their place would take some of that back.

## 2026-12-30 - The words of the overview (#425)

- **D1, the headline's span** is from the first run's open to the last
  run's close, "1,474 runs of 4 kinds over 21.603s", and is left out
  when a run has no recorded close. Not "recorded over": the model does
  not have the start of the recording.
- **D2, the lede names at most four problem findings**, one kind at a
  time: each kind's first, then each kind's second. One kind with many
  causes of failure cannot hide the others. With no problem finding it
  says "Every run succeeded" only when every run did. Cancelled runs
  make no finding, so otherwise it says that not every run succeeded,
  and how many were cancelled.
- **D3, a flag counts runs**, each type for itself. A run can have
  several flags, so they are never added, nor are the counts of two
  findings. "Failure ignored" as in the run view, instead of the
  prototype's "hid a failure".
- **D4, a fork point has one label in its kind**: the one name of its
  tasks, else its call site, since one of `warehouse-1` and
  `warehouse-2` would put a count on a task it is not about. Labels
  that two fork points share are told apart by the class, then by the
  call site, then by a number in the order of the shape. A name over 60
  characters is cut, with the whole of it in the `title`. The label can
  differ from `Finding.label` in the JSON, which is the first name met.
- **D5, shares** are counts under 20 runs and percentages from there,
  rounded half up, but "under 1%" and "over 99%" instead of a 0% or
  100% that is not true. The share of a setter is of the runs in which
  one task set the time, not of those that succeeded: a failed run can
  have a setter and a successful one none. A task "answered first" when
  every such run is a cancelled `anySuccessfulOrThrow`, "finished last"
  when none was cancelled, and otherwise `join()` "stopped waiting"
  when it succeeded. An `anySuccessfulOrThrow` run of several tasks
  without a cancel event is an older recording, whose last task is not
  the answer, so no task is named.
- **D6, `CancelFacts` measures recorded cancels only.** Every slow task
  is left out of the times, not only the stuck ones: a task waiting on
  a stuck one below it would give that one's time as its own. The 95th
  percentile is given from 20 tasks. Tasks whose end is not recorded,
  and runs where something was cancelled without a cancel event, are
  counted and said apart. A kind is cancelled "on purpose" when every
  cancel is a joiner's of a scope that had its answer.
- **D7, no cause is guessed** for a task that ran on after a cancel.
  The prototype's "probably blocking without checking for interrupts"
  is not in the recording.
- **D8, "95% took at most"**, not "under": a nearest-rank percentile is
  one of the values. It is given from 20 runs, since under that it is
  the slowest one. What the slowest runs have in common is said by
  their finding only, not again under "What sets the time?".

## 2026-12-30 - The shape of a kind of run (#429)

- **D1, one layout for two drawings**: `ScopeLayout` places the scopes,
  the boxes and the arrows between them for the cause diagram and for
  `ShapeDiagram`. The size of a box, the room for headers, pins and
  the line of the cancels, and the words at the arrows are given to it.
  Nothing calls `ShapeDiagram` yet; the page of the overview will.
- **D2, `KindSummary` has three new counts**: how many tasks of a fork
  point failed, and in how many runs a fork point and a scope are.
  `rootCauses` could not stand in for the first: in a recording of 400
  orders one fork point failed 31 times and was the root cause of 2
  runs. The JSON does not have them.
- **D3, a box has at most two facts**, the first that apply of: fails,
  ignored a cancel, sets the time, cancelled. Setting the time is left
  out below 20% of the scopes that have a setter. Counts under a base
  of 20 and percentages from there, as in the sentences (#425); a base
  of 1 is "once", not "1 of 1 times".
- **D4, the verb is the joiner's**: "answers first" for
  `anySuccessfulOrThrow`, "finishes last" for the two that wait for all
  to succeed, and "ends the wait" for any other or an unknown one,
  where the setter may be either. When any `anySuccessfulOrThrow` scope
  of the recording has several tasks and a setter but no cancel event,
  nested ones included, no such scope says who answered: the recording
  is an older one, and its setter is only the last to finish.
- **D5, a box has one colour**, of the first that applies: a run's root
  cause was here, it ignored a cancel, it set the time in more than
  half of the scopes that have a setter. The last needs a second fork
  point in the scope, as the only one always sets the time. A task
  that only rethrew a nested failure is not marked. A line of the box
  says the same in words. Scopes are neutral: their line, or the word
  at the arrow, says that `join()` threw.
- **D6, the caption says whether every run has the shape**, and only
  then says "Every run". Otherwise each box and scope that is not in
  every run says how many it is in. The time of a box is the median of
  the tasks that succeeded, and the caption says so.
- **D7, left out of the prototype**: "always returns" and "another
  answers", which the counts do not show; "cancelled with it" at an
  arrow; the red outline of a scope from 5% failed; and scaling a wide
  drawing down, which scrolls instead.
- **D8, a label is cut before the suffix** that tells it from another,
  and a box is wide enough for that suffix. Names that are the same
  only once cut get a number. A fork point reached on two paths has a
  box in each place with the same label, as it is one place in the
  code.

## 2026-12-30 - How long the runs of a kind took (#430)

- **D1, a linear axis from zero**, in bins of 1, 2 or 5 × 10^k ns, at
  most 60, so that every edge a bar names is a round number. Runs that
  differ by a few percent share a bar or two, which is the answer then.
  Heights are linear too, not square roots as in the prototype. A part
  of a bar is at least 3 pixels, taken from the larger parts of the
  bar. The ticks are not those of `TimeAxis`, which are offsets, nor of
  `niceTickIntervalNs` alone, which stops at 5 s.
- **D2, a run far slower than the rest**, over 10 times the 95th
  percentile, cuts the axis at twice that percentile. A last bar apart
  from the others, marked "longer", holds the runs beyond it and says
  how long the slowest took.
- **D3, no 95% under 20 runs**: by nearest rank it is the slowest run
  there, as in the summary line. So the axis is not cut either.
- **D4, each run is counted once**: ignored a cancel, else did not
  succeed, else succeeded. Ignored comes first because in a recording
  of 400 orders every run that ignored a cancel had also failed, and
  would not show. The parts then add up to the flag of the index table.
  Stripes, a solid fill and a pale one tell them apart without colour,
  and a bar's words have the counts of every verdict. The striped part
  has an outline, as stripes alone can hide one of 3 pixels.
- **D5, a bar opens its slowest run that the page holds**, and says so
  when that is not its slowest. The page gives the numbers. Every bar
  that opens a run is a tab stop, and its whole column is the target,
  as most bars are low. A line under the chart names the kinds of part,
  only when some run did not succeed.
- **D6, horizontal places are percentages** and there is no `viewBox`,
  so on a phone the bars get narrower and the text keeps its size. All
  text is 10 pixels, with which the labels of runs of hours still fit
  400 pixels. The labels of the median and of the 95% have a row each
  above the bars, with a halo where a line crosses them.
- **D7, the drawing needs the clock's stylesheet** for the colour of
  the stripes, as it takes its pattern. The page of the overview has
  both.
- **D8, a negative duration counts as 0** here.
- **D9, all words are in `OverviewWords`**, which `render` is given. It
  also says which runs ignored a cancel, for the flag and the bars.

## 2026-12-30 - The page of the overview (#432)

- **D1, nothing calls it yet**: `OverviewPage` and `RunSelection` are
  used by tests only, and every report is as it was. The page becomes
  the report in a later task of the plan.
- **D2, the address says what is shown**, in the stylesheet, with
  `:target` and `:has`. The overview, a run and the way back work
  without the script. A browser without `:has`, Firefox before 121,
  does not switch between them.
- **D3, a run has a number**, its place in the recording from 1.
  `Run.of` gives it, so the lists, the bars, `#run-N`, `#scope-K` and
  the choice of the held runs cannot disagree. It need not be the
  number at the end of the scope's name, which is in the `title`.
- **D4, above the limit of scopes the page holds up to 300 runs**: 200
  from the problem findings, one from each in turn, so that a large
  finding does not hide a small one, then 100 others, the slowest of
  each kind in turn. The slowest of all left a kind of quick runs with
  none to open. The limit is asked of the model's number of scopes, as
  in the report of today. What it limits is runs, not scopes, so very
  large runs still make a large page. The rest are counted everywhere
  and linked to nowhere, and a list names at most 100 of them. There is
  no embedded JSON then, as in the condensed list of scopes.
- **D5, the list a run was opened from is in the state of its history
  entry**, and is named above the run by its finding or its bar.
  Previous and Next replace the entry, so one Back returns to the
  overview. A run reached by its address alone is in the list of all
  runs of its kind, and a link inside a run keeps the list but not the
  short way back. The kind in front of a list's name is written once,
  on its section, and a bar's list takes its name and its size from the
  bar's title, as the 60 bars of a drawing would repeat both.
- **D6, `All runs` is in the order of the numbers**, which is the order
  the runs started in. "95% took at most" is empty under 20 runs, and
  "Usually" is the time of the one run where there is one.
- **D7, from 31 kinds** those without a problem finding show their
  summary only, and the rest is in a closed block.
- **D8, a run's player is made when the run is first shown**, so that
  loading the page does not pay for over a thousand of them. The code
  of the steps and rows is shared with the run view, whose script and
  hash are as before.
- **D9, printing prints what is shown**, the overview or the open run,
  and not every run as the run view does.
- **D10, the search knows the names in the page**: those of the kinds,
  and of the runs in `All runs`. Above the limit it cannot find a run
  that is only counted there.
- **D11, half of a surrogate pair** in a name becomes U+FFFD in the
  whole page, since a file in UTF-8 cannot hold it.

## 2026-12-31 - The overview is the report of many runs (#440)

- **D1, the number of runs alone decides the page**: 1 to 12 get the
  run view, more get the overview, whatever the limit of scopes. A run
  is what a reader opens, and the list of scopes said less about one
  than the run view. This replaces the condensed list above 2,000
  scopes for few runs. One run of 100,000 scopes makes 550 MB and does
  not fit a default heap, as before; a bound for that is left open.
- **D2, a model with scopes but no run keeps `ClassicReport`**, as
  neither new page can be written without one. Only a hand-built model
  is like that. Scopes in no run beside others that are in one are not
  drawn, and both pages say how many, under the recording notice.
- **D3, "condensed" now means that runs are left out**, not that the
  recording is above the limit, in the CLI's warning, the agent's line
  and the page alike. They give the runs held and the runs there are.
- **D4, `HtmlRenderer.report` returns the page with those two numbers**
  in a public record, since the agent is another module. A second method
  that only counts would have to sum up the recording again, which is
  the costly part. `render` stays as it was.
- **D5, the overview is bigger**: 14.4 MB against 10.1 MB for 1,700
  scopes, as each run has its steps, diagram and clock. Up to 2,000
  scopes that was preferred to leaving runs out.
- **D6, the fork that cancelled a scope is kept for 256 scopes, not
  one** (#404). One place (#378) was enough while a scope's tasks were
  asked about one after the other. The words of a run and the summary of
  a kind go back and forth between a parent and its children, and found
  it empty each time. A place per scope would hold on to every model.
  Two scopes that share a place still get the right answer, slower.
- **D7, one run of 99,999 tasks that each open a scope may take 5 s
  longer** than the list did; the plan had said 3 s. It took 3 s more,
  9.9 to 10.5 s against 7.1 to 7.5 s with a heap of 11 GB, once a run
  looked its tasks up by id and not by reading all of them.
- **D8, the gallery has a report of many runs, with a limit of its own
  of 1.5 MB**, where the plan gave it none and the others keep 220 KB.
  An example of what most recordings look like is worth a file of
  0.8 MB, and a limit still catches a page that grows by mistake. The
  coordinator chose it on the maintainer's behalf.
- **D9, `ManyRunsDemo` is the gallery's scenario too**, so the code
  shown is the code that ran. Its delays are fixed by the number of the
  request. In every kind the slowest runs are of one variant, far slower
  than the rest, because the overview names what they waited for, and
  that would change from one recording to the next if other runs were
  about as slow. The gate asks for a gap of 50 ms and tries again
  without it. Its deadline finding does not name the task that was still
  running, as `TracedScope` records no cancel for a deadline.
- **D10, the other nine reports were not recorded again**: `--check`
  finds them as the renderer writes them, and new times would only add
  to the change.

## 2026-12-31 - The list of scopes is gone (#443)

`ClassicReport`, `CondensedReport` and `TreeView` are deleted. Since
#440 only a model without a run reached them.

- **D1, the scope headings and task tables are `ScopeTables`**, all of
  the old page that the run view and the overview still show. Their
  markup is as before.
- **D2, what only the old page used went with it**, though the plan did
  not name it: the filter script, the parts of the stylesheet written on
  a condition, the grouping of roots by a common suffix, the fitting of
  a label into a bar, and the second layout of a marker.
- **D3, a rule of the stylesheet went only when it matched nothing** in
  a browser, on the run view, the overview and an open run of recordings
  from every release, of the gallery and of up to 1,474 runs. That took
  `svg .track` and `svg .tick` as well, which reading the renderers had
  not found, and the colours `--track` and `--bar-text`. `.legend` and
  `.legend-item` stay: the chart of durations has no rules of its own
  for them.
- **D4, a model without a run gets a small page**: the heading, the
  recording notice and one sentence. A recording with no scopes gives
  one, so a user does see it. The plan did not mention it. It had a
  legend of nothing, an embedded trace without a scope and the hash of a
  script it did not contain. Scopes in no run are now counted there and
  not drawn, as beside other runs; this replaces D2 of #440.
- **D5, the small page allows no script** (`script-src 'none'`), as it
  has none.
- **D6, the test count goes down, by the maintainer's decision and for
  this change only**: 2,949 to 2,926. Of the test methods 75 are no
  longer there by their old name: 20 were renamed or moved, 44 checked a
  rule that a test of the new pages checks, and 11 checked something no
  page does any more. The pull request lists each with where its rule is
  checked now. 24 are new besides the renamed ones, among them literal
  checks of the tables, which had been compared with the old page's.
- **D7, all reports of the gallery were recorded again**, since
  `--check` compares the stylesheet.

## 2026-12-31 - The plugin lists what to look at (#445)

The last phase of the readable reports: a tab with one row per finding.
The maintainer approved a tab of its own, not a block above the task
table. The rest was settled in the issue or while building; where it
departs from the plan or the mockup, this holds.

- **D1, "things to look at", not "things went wrong"**: a run that is not
  shown finishing may have gone well.
- **D2, "Nothing went wrong" only when every run succeeded.** Cancelled
  runs, for one, make no finding; then the line says how many runs did
  not succeed. A JSON without `kinds` and a panel without a recording
  have a line of their own.
- **D3, `at least D` when any task was still running**, not only the
  longest: a shorter lower bound may really be the longest. A deadline's
  count is written as tasks, which is what it counts.
- **D4, a task is named by its call site when tasks of several names were
  forked there.** The label is the first of these names, and the
  sentence would be false of the others.
- **D5, `Source` is `Workload:66`, not `Workload.java:66`.** A recording
  holds no file name, and the class may be in a `.kt` file.
- **D6, tooltips are always HTML with the recording's text escaped.**
  `html.disable` on a cell does not reach its tooltip, which Swing takes
  for HTML when it starts with `<html>`, as a task's name may.
- **D7, double-click and Enter go to the code, a button opens the run**,
  where the design had one double-click do both: the run would replace
  the list being read.
- **D8, the recording notice is on this tab too**: without JCEF it is the
  first tab, and "Nothing went wrong" must not be read without it.
- **D9, the script tries the finding's runs in turn**, as a condensed
  report holds at most 300, and sets no address when it holds none: an
  address without its run would lead to the overview.
- **D10, one row per finding without a cap.** Only digits are folded in
  messages, so a user name per failure gives a row per run. The rows are
  made off the EDT and set in one change.
- **D11, a report that the embedded browser fails to load is no report**:
  "Timeline" then says so, where it left the browser's own error page,
  and "Show Run in Timeline" is disabled.
- **D12, asking again for the run already in the address scrolls to it**,
  as setting an unchanged address does nothing.
- **D13, the notification for an IDE without JCEF is reworded**: it said
  that only the task table is shown, which is no longer so.

## 2027-01-01 - Small answers from the QA of the readable reports

- Where the recording does not say which answer `join()` took, no task
  is named, and none is inferred from completion times (#396, #427).
- A scope's opening is put first in the story, and no recorded time is
  changed for it (#400): the times are what the recording says.
- A failure message is folded only when the messages of a finding
  differ; what is grouped is unchanged (#428).
