# scope-tracer

Visualise Java structured concurrency task trees, lifetimes and
cancellation propagation.

This document describes what scope-tracer is, currently. It is edited
whenever a decision changes it, and it is always true of the code as
it stands. Issues name the section they implement.

Why a thing was decided, and what it replaced, belongs in
`_docs/decisions.md` - dated entries, never edited.

§1 to §5 describe the code as it is on `main`. §6 is the direction
and the milestone order.

---

## §1 Scope and definition of done

### What scope-tracer is

A tracer and report generator for
`java.util.concurrent.StructuredTaskScope` on JDK 27+. It records
every scope and every forked subtask as JFR events, and turns a
`.jfr` recording into a picture of what ran in parallel, what failed,
what was cancelled, and which nested scope belongs to which task.

There are two ways to produce events and one way to read them:

- `TracedScope` (core) - a drop-in wrapper the user writes in place
  of `StructuredTaskScope`.
- The Java agent - instruments `StructuredTaskScope` itself, so an
  unmodified application is traced.
- The analyzer - reads a `.jfr` file and writes a self-contained HTML
  report, or JSON for tools. The IntelliJ plugin is one such tool.

The agent and the IDE are the primary experience. `TracedScope` stays
supported, but a feature that only works through it is incomplete.

### Who it is for

Java engineers adopting virtual threads and structured concurrency,
who need to see why a scope took as long as it did, or why a task
they expected to finish was cancelled.

### Non-goals

- Not a general profiler or APM. It traces `StructuredTaskScope`
  only - not `ExecutorService`, `CompletableFuture`, or bare threads.
- Not a hosted service. Every output is a local file.
- No support for JDKs before 27. `StructuredTaskScope` is a preview
  API there and its shape has changed between releases (JDK 27's
  JEP 533 added the exception type parameter and removed
  `Joiner.awaitAll()`). Everything is built with `--release 27`, so
  nothing built here runs on 26, and there are no per-JDK artifacts.

### Invariants

These hold for every release. Work that breaks one is a bug, whatever
its acceptance criteria say.

- **Tracing never changes behaviour.** A traced scope returns the same
  result, throws the same exception and cancels the same tasks as an
  untraced one. Agent advice is declared with `suppress =
  Throwable.class` so that a tracer bug can lose events but never
  break the application.
- **The trace describes what the JDK did.** Where a report and the
  JDK's actual behaviour disagree, the report is wrong. See §4, "The
  oracle".
- **Recordings stay readable.** The analyzer reads `.jfr` files made
  by every earlier released version. Events and fields are never
  renamed or removed; a new field is nullable and readers check
  `event.hasField(...)` before reading it.
- **The agent and `TracedScope` emit the same events.** A recording
  does not reveal which one produced it, and the analyzer has one
  code path for both.
- **Reports are self-contained.** An HTML report is one file with
  inline CSS and SVG. It loads nothing from the network.

### Definition of done

A change is done when:

- `mvn -q verify` passes from the repository root
- the test count is the same or higher than before (§4)
- `docs/jfr-events.md` is updated if an event or field changed
- `README.md` is updated if user-visible behaviour changed
- `CHANGELOG.md` has an entry under `## [Unreleased]`
- for a plugin change, `./gradlew build` passes in
  `scope-tracer-plugin/`

---

## §2 The event model

The event model is the contract between the producers (core, agent)
and the consumers (analyzer, plugin, anyone reading the raw `.jfr`).

The field-level schema - every event, every field, its type and when
it is emitted - is published in `docs/jfr-events.md`. That file is
user-facing and is kept exact; this section does not repeat it.

### Lifecycle

| Event | When | `taskId` |
| --- | --- | --- |
| `ScopeOpenedEvent` | scope opened; names the scope's joiner (`joiner`) and its timeout (`timeoutNanos`, #66) | 0 |
| `TaskForkedEvent` | `fork()`, on the caller thread: `startTime` before the JDK's `fork()` runs, committed only when it returned (#91) | ≥1 |
| `TaskSucceededEvent` | task returns normally | same as fork |
| `TaskFailedEvent` | task throws anything else: an exception, an `Error`, or its own `InterruptedException` in a scope not cancelled (#91) | same as fork |
| `TaskCancelledEvent` | task throws `InterruptedException` after its scope was cancelled | same as fork |
| `ScopeClosedEvent` | `close()`, after all task threads finish; says what the owner's `join()` did (`joinOutcome`, `joinExceptionType`, `joinTimedOut`, #399) | 0 |
| `ScopeCancelledEvent` | the scope is cancelled, with its `cause`: `joiner` at the first `true` from `onFork` or `onComplete`, on the thread that called it; `owner-interrupted` or `close` at `close()` entry on the owner thread, when the JDK cancels there; `timeout` when the JDK's timer fires (agent only, #66) | 0 |

All seven extend `jdk.jfr.Event` and implement the sealed interface
`TracedScopeEvent` (`com.ionutbanu.scopetracer.core.events`), so a
consumer can switch over them exhaustively.

`scopeId` is globally unique per scope instance and is the primary
key; `scopeName` is not unique and is never used as a key.

`scopeId` is unique within one JVM's recording only: it is a per-JVM
counter, so two JVMs' recordings concatenated into one `.jfr` (which
JFR allows) both number their scopes from 1 (#197). The analyzer does
not tell those scopes apart (the later `ScopeOpened` overwrites the
earlier one, and tasks with equal `taskId` likewise); it counts the
distinct `scopeId`s with more than one `ScopeOpened` and the CLI warns
once, on stderr, that the recording looks concatenated and should be
analyzed per JVM. Telling the JVMs apart would need a JVM-identity
field on `ScopeOpened` or reading `jdk.JVMInformation` per chunk, and
is not done.

`ScopeOpenedEvent.joiner` (#156) names the joiner the caller opened
the scope with (the JDK's default for the `open` overloads that take
none), never the producer's own forwarding joiner. A joiner made by
one of the JDK's own factories is `Joiner.<factory>`, the name of the
public static method of the running JDK's `StructuredTaskScope.Joiner`
that makes it (`Joiner.awaitAllSuccessfulOrThrow`). Which class each
factory returns is not written down: once per JVM, lazily on the first
scope open (never in the agent's `premain`), each public static
`Joiner` method returning `Joiner` is called with a throwing
`java.lang.reflect.Proxy` for each interface parameter, skipping one
with another parameter or that throws, and the class of each result
maps to that factory's name. Two differently named factories returning
one class give `Joiner.a or Joiner.b`, sorted. Any other joiner is its
`Class.getName()`, uncut, as `callSiteClassName` is; a hidden class is
cut at its first `/`. A joiner that cannot be named, or a discovery
that fails as a whole (every joiner then named by its class), never
reaches the application: the field is `null` and the event is still
emitted. The field is nullable and absent in recordings made before
it; readers use `hasField`.

`ScopeClosedEvent` says what the owner's `join()` did (#399), with the
same values from both producers:

- `joinOutcome`: `returned`, `threw`, `interrupted` or `not-called`;
  `null` when the producer does not know.
- `joinExceptionType`: the binary class name of what `join()` threw
  when `joinOutcome` is `threw`, else `null`. No message, stack trace
  or cause: the message of a JDK joiner's `ExecutionException` repeats
  its cause, which is the application's data.
- `joinTimedOut`: the JDK called the joiner's `timeout()`, which it
  does only from a `join()` that found the scope's deadline passed,
  whether that `join()` then returned or threw. `false` makes no claim.

Only the owner's calls count: a `join()` from another thread changes
nothing. A `join()` that returned, or threw anything but
`InterruptedException`, is final, and a later call (the JDK's
`IllegalStateException`) changes nothing. `InterruptedException` gives
`interrupted` until a later `join()` completes and replaces it. One
thrown once the JDK has called the joiner's `result()` or `timeout()`
is `threw`: the JDK's join is complete by then and `close()` cancels
nothing. A scope closed from inside its own joiner's `result()` or
`timeout()` has `null`, as that `join()` has not ended. The fields are
absent in recordings made before them; readers use `hasField`, and
treat a `joinOutcome` that is `null`, blank or unknown as not recorded.

`ScopeCancelledEvent` (#65) is emitted at most once per `scopeId`,
before the JDK interrupts the remaining tasks, so at or before every
`TaskCancelledEvent` the cancellation caused. A task that ended by its
own `InterruptedException` before the cancel has a `TaskFailedEvent`
(the JDK reports it `FAILED`, #91), earlier; under the default joiner
that completion is itself what cancels the scope. Its one extra field, `cause` (#250),
says which of four cancellations it records:

- `joiner`: the joiner asked for it, the first `true` from `onFork` or
  `onComplete`, committed on the thread that called it (#65).
- `owner-interrupted`: the owner's `join()` threw
  `InterruptedException`, and no later one completed (#399: a second
  `join()` waits and returns as if the first had not been called). The
  JDK does not cancel the scope at the interrupt: the
  tasks keep running, `isCancelled()` is still `false`, and the JDK
  cancels the scope in `close()`, on the owner thread, before it
  interrupts the tasks (measured on JDK 27.0.1, rows (a) and (b2) of
  #250). The event is committed at entry of `close()`, on the owner
  thread, before the JDK's `close()` runs.
- `close`: `close()` was reached with no `join()`. The JDK cancels
  the scope in `close()` and interrupts any tasks still running; with
  tasks forked it then throws `IllegalStateException` (row (c)).
  Whether a scope with no tasks is cancelled, and whether its
  `close()` throws, is the JDK's to decide: the event follows
  `isCancelled()` either way. Committed at the same point as
  `owner-interrupted`.
- `timeout` (#66): the scope's `Configuration.withTimeout` expired. The
  JDK schedules the timeout on the owner thread, inside `open`, and
  its timer later runs a callback on a `ForkJoinPool` worker that, when
  the scope is not yet cancelled, marks the timeout expired and
  cancels the scope, which interrupts the tasks; `Joiner.timeout()` is
  called by `join()` on the owner thread afterwards, never at the
  deadline (measured on JDK 27.0.1.0.2, #66). A joiner that cancels
  first leaves the timer a no-op, so a scope whose joiner cancelled
  before the deadline has cause `joiner` only. The JDK accepts a zero or
  negative timeout and its timer then fires at once. `ScopeOpened`
  records the timeout in `timeoutNanos`: the agent, the only producer
  that can see it, writes the nanoseconds, `-1` for a zero or negative
  one, saturating at `Long.MAX_VALUE`; `TracedScope` writes `0` and
  emits no `timeout` cause (decision A of #66: `StructuredTaskScope.
  Configuration` is sealed and exposes no way to read its timeout, so
  a `TracedScope` cannot name it honestly; a follow-up issue tracks
  it). A reader reads `0` as unknown, so the report and the plugin
  show no timeout for a traced scope.

`owner-interrupted` and `close` follow the JDK's own flag: they are
emitted exactly when `isCancelled()` is `false` at `close()` entry and
`true` after it, so a `close()` after a `join()` that completed emits
nothing (row (d)), an interrupted one before it or not, and so does a
scope that its joiner or a timeout had already cancelled. A `close()` from a thread that is not the owner
(which the JDK refuses), a second `close()`, and a `join()` called
from another thread change nothing. Whichever cause reaches the
scope's once-guard first is the scope's one event, whatever thread it
is on; a later one emits nothing. A timeout (#66) is the cause `timeout`: the agent commits it on the JDK's timer thread, at the entry of the timer's callback and before the JDK interrupts the tasks, when the scope is not yet cancelled; a zero or negative timeout can fire before `open` returns, and then the agent commits it on the owner thread right after `ScopeOpened`. `TracedScope` emits no `ScopeCancelled` for a timeout (decision A of #66, in `decisions.md`; its `ScopeClosed` has `joinTimedOut` when `join()` found the deadline passed, #399), nor
does a joiner method that throws (the JDK does not call `onComplete`
once a scope is cancelled). The event is not inferred from the other
events: a failure that cancels (the default joiner) cannot be told
from one that does not (`anySuccessfulOrThrow`) without it, and when
every running task ignores the interrupt there is no `TaskCancelled`
to infer it from. Recordings before 0.7.0 do not have the event;
recordings made before #250 have it without `cause`, and a reader
takes the absent field as `joiner`, the only cause there was then. A
value a reader does not know (or an empty or blank one) is a
cancellation of unknown cause: the cancel is drawn, with no cause text
and no attribution (#252), and #260 does not excuse its fork.

### Ordering

JFR does not guarantee cross-thread order in a dump. A
`TaskSucceededEvent` emitted on a task thread may appear after the
`ScopeClosedEvent` emitted on the owner thread, although it logically
precedes it. Consumers order by `getStartTime()`, never by position
in the file.

File order is not time order even for the events of a single thread:
a `ScopeClosed`, a `TaskForked` or a completion can precede the
`ScopeOpened` of the same scope, and `JfrParser` keeps every event
under its `scopeId` and assembles the model after the whole file has
been read. A reader of a raw `.jfr` meets the same inversion.

### Event loss

JFR silently drops events when a per-thread buffer overflows -
empirically around 5,000 events/s per thread on default settings.
The analyzer must tolerate a missing completion or close event: a task
without one is rendered as incomplete, not as an error.
`docs/jfr-events.md` documents the buffer flags; the stress tests run
with them.

What a recording lacks is counted and said, in two tiers kept apart
because the data can prove loss for one and not the other (#68):

- **Had not finished.** A scope with no `ScopeClosed`, and the tasks
  in such a scope with no completion. They were still running when the
  recording was written (a dump of a running program, a `dumponexit`
  with a scope open on a daemon thread, the agent's at-exit report in
  that case), or JFR dropped their end events; the recording cannot
  tell which, so this is never called loss. The empty never-closed
  twin scopes that agents before #51 recorded count here too.
- **Missing.** A task with no completion in a scope that has a
  `ScopeClosed` (which is emitted after every task thread finished, so
  the completion is not in the file - usually dropped, but a task
  ending in an `Error` had none in recordings before #91, and a task forked
  after a cancellation that emitted no `ScopeCancelled`: a timeout of a
  `TracedScope` scope, or any recording before 0.7.0; an owner-interrupted or closed scope
  emits one since #250, and one whose `ScopeCancelled` was dropped is
  counted the same way, its cancel not inferred from its
  `TaskCancelled` events); a
  completion whose scope has a `ScopeOpened` and whose `TaskForked` is
  not in the file; and the events of a scope with no `ScopeOpened`
  (dropped, or opened before the recording started). The last two
  cannot be placed in the model and are left out of it, but counted.

Not counted: a failed or cancelled task (it has a completion), a scope
the agent's filter or sampling dropped (it has no events at all), an
unknown `com.ionutbanu.scopetracer.*` event type, and a task forked
after its scope was cancelled (#248): a task with no completion in a
scope that has a `ScopeClosed` and a `cancelTime`, whose `forkTime` is
at or after that `cancelTime`. The JDK does not start a task forked
into a cancelled scope, so it has no completion although nothing was
dropped, as CI on #203 recorded. The rule is per scope (another
scope's `cancelTime`, a parent's or a child's, excuses nothing) and
needs the scope's own `ScopeCancelled`.

Not counted either: the fork whose own `onFork` made the joiner cancel
the scope (#260). The JDK does not start it, and both producers take
its `TaskForked`'s `startTime` before the JDK calls `onFork` (they
commit it once `fork()` returned, #91), so it comes before the
`ScopeCancelled` and the rule above does not reach it. A scope's
cancel came from `onFork` when it has a `cancelTime`, its
`cancelThreadId` is not `null`, its `ownerThreadId` is not `-1`, and
the two are equal: `ScopeCancelled` is committed on the thread that
called the joiner method that returned `true`, `onFork` is called
inside `fork()`, which only the owner calls, and `onComplete` is called
on a subtask's thread. The fork that cancelled is the scope's task
with the highest `taskId` among those whose `forkTime` is at or before
the `cancelTime`, since the owner forks one task at a time. When that
task sits exactly on the `cancelTime` tick and has no completion, the
clock cannot say whether it is the cancelling fork or a fork made after
the cancel; it is excused as never started either way (#248), so the
fork taken for the cancelling one is the highest `taskId` strictly
before the tick, provided it has no completion either (#271). If it has
one, it ran and did not cancel, and the fork on the tick is taken. That
one
task is not counted when it has no completion and the scope has a
`ScopeClosed`; no other task is excused, and a task forked earlier
with no completion is still counted. The rule is per scope and reads
only the scope's own cancel thread, owner thread, cancel time and
tasks: a parent's or a child's cancel excuses nothing, even when it
was committed on this scope's owner thread. It applies only when the scope's `cancelCause`
is `joiner`: `owner-interrupted` and `close` are committed on the
owner's thread at `close()` entry (#250), which this rule would
otherwise read as a cancel from `onFork`, and a value the analyzer
does not know excuses nothing either. One limit the recording cannot reveal:
if the cancelling fork's own `TaskForked` and the previous fork's
completion were both dropped, the previous fork is taken for the
cancelling one and is not counted, one too few. The tick
tie-break has the same limit the other way round: if the fork on the
tick is the cancelling one and the earlier fork's completion was
dropped, the earlier fork is not counted either.

Where the order rule can be wrong (#261). Both producers take a
`TaskForked`'s `startTime` before the JDK's `fork()` and commit
`ScopeCancelled` before the JDK sets the cancelled flag, so an owner
that forks without polling `isCancelled()` while a subtask cancels
can be recorded in the other order from the one the JDK saw.
Measured with `ForkAfterCancelSubject`'s `race` program (a
non-polling owner forking at a different moment in each run, task 2's
body recording that it ran), 3,840 runs per producer on one machine:
the task ran although its `TaskForked` is at or after the
`ScopeCancelled` in 4 runs of the agent and 3 of `TracedScope`; the
JDK refused it although its `TaskForked` is before the
`ScopeCancelled` in 8 runs of each, about 0.2%. In every run the task
has a completion if and only if it ran. So the first kind hides a
loss only when that completion was also dropped, and the second shows
as one task counted "Events are missing" that no event was dropped
for, which the recording cannot tell from a dropped completion. The
rules stay as they are; telling the two apart needs a producer to
record that a task never started, which is not done.

A task excused by either rule in a scope with no `ScopeClosed` still
counts as had not finished. It stays in the model and is drawn as
incomplete like any task with no completion; only the counts leave it
out.

---

## §3 Architecture

Java 27 with `--enable-preview` project-wide, Maven 3.9+, JUnit 5,
AssertJ, Awaitility. The plugin is a separate Gradle build: Gradle runs
on JDK 21, and the plugin compiles for Java 25 on a JDK 27 toolchain.

### The pipeline

```text
user code ──TracedScope──┐
                         ├──► JFR events ──► .jfr ──► analyzer ──► HTML / JSON
plain STS ───agent───────┘                                        │
                                                    plugin ◄──JSON┘ (subprocess)
```

### Modules

| Module | Build | Depends on | Role |
| --- | --- | --- | --- |
| `scope-tracer-core` | Maven | JDK, SLF4J API | `TracedScope`, the seven events |
| `scope-tracer-analyzer` | Maven | core, SLF4J API (Logback optional, CLI only) | `.jfr` → `TraceModel` → HTML/JSON, the CLI |
| `scope-tracer-agent` | Maven | core, analyzer, ByteBuddy | bytecode instrumentation, auto-HTML |
| `scope-tracer-demos` | Maven | core, analyzer | runnable examples, correct and buggy |
| `scope-tracer-stress-tests` | Maven, `-Pstress` | agent fat-jar | high-volume ITs |
| `scope-tracer-benchmarks` | Maven, `-Pbench` | core, agent fat-jar, JMH | what tracing costs: `docs/overhead.md` |
| `scope-tracer-plugin` | Gradle | analyzer jar (as a resource) | IntelliJ tool window |

Code lives under `com.ionutbanu.scopetracer.{core,analyzer,agent,demos,plugin}`.
Maven coordinates are `com.ionutbanu:scope-tracer-*`.

### Core

`TracedScope<T, R, R_X extends Throwable>` wraps `StructuredTaskScope`
(JEP 533) and mirrors its public API exactly. The mirror rule:

- the same type parameters, with the same bounds;
- the same public static factories, each with one addition, a leading
  `String name`, and otherwise the same type parameters, bounds,
  parameter types and return type: `open(name)`,
  `open(name, Joiner)`, `open(name, UnaryOperator<Configuration>)`
  and `open(name, Joiner, UnaryOperator<Configuration>)`; no other
  public static method;
- every public instance method of `StructuredTaskScope`, with the
  same signature: `fork(Callable)`, `fork(Runnable)`, `join()`,
  `isCancelled()` and `close()`;
- two additions, and only these: `fork(String, Callable)`, which
  takes an explicit task name, and `name()`;
- no public constructor.

A reflection test in core compares the two classes on the running JDK
and fails on a missing or an extra public method, so a JDK that
changes `StructuredTaskScope` fails the build until `TracedScope`
follows. Replacing `StructuredTaskScope.open(...)` with
`TracedScope.open("name", ...)` therefore compiles and behaves the
same; only the events differ.

`open(name)` and `open(name, UnaryOperator)` use
`Joiner.awaitAllSuccessfulOrThrow()` (fail-fast). `join()` returns the
joiner's `R` and throws its `R_X`: `ExecutionException` for the
built-in joiners, whose cause is the failed task's exception, exactly
as a plain scope throws. The underlying scope is configured with
`withName(name)` and a virtual-thread factory first, and the caller's
configuration function is applied after them, so a thread factory, a
timeout or a different `withName` it sets takes effect as on a plain
scope. Every event carries the `name` argument as `scopeName`,
whatever the function does. A null or blank `name` throws
`IllegalArgumentException` before anything is opened or emitted.

`fork(Callable)` and `fork(Runnable)` derive a task name and stamp the
call site; `fork(String, Callable)` takes an explicit name and still
stamps the call site. `fork(Runnable)` emits the same events as
`fork(Callable)`, and its subtask's result is `null`, as on a plain
scope. Its name and call site always come from the calling frame, also
for a named `Runnable` class: a plain scope's `fork(Runnable)` hands
the agent only the JDK's wrapper around the `Runnable`, so that is
what the agent records, and both producers must stamp the same.
`isCancelled()` delegates and emits nothing.

The fork wrapper (core's and the agent's `TracingCallable`) runs on
the task's thread, outside any advice, so it guards itself (#90): it
returns and throws exactly what the task did, the same instance, and
leaves the thread's interrupt flag as the task left it, which is what
`Joiner.onComplete` then sees on that thread. It never sets or clears
the flag. Emitting a completion event discards whatever it throws,
losing that event only. A `getMessage()` that throws leaves
`exceptionMessage` `null`, and a `toString()` or `getMessage()` that
throws while the stack trace is formatted leaves
`exceptionStackTrace` `null`; the `TaskFailed` event is still emitted.

What a task ended with is classified as the JDK classifies it (#91).
`StructuredTaskScopeImpl.SubtaskImpl.run` catches any `Throwable`
from the task; when the scope `isCancelled()` it records nothing (the
subtask stays `UNAVAILABLE`), otherwise the subtask is `FAILED`, an
`Error` and the task's own `InterruptedException` included. The JDK
sets the cancelled flag before it interrupts any thread. So a task
that throws `InterruptedException` while its scope `isCancelled()` is
`TaskCancelled`, and any other throw, an `Error` included, is
`TaskFailed` with the thrown class as `exceptionType`. Two
deliberate differences from the JDK's states: a task that returns, or
throws something other than `InterruptedException`, after its scope
was cancelled keeps `TaskSucceeded` / `TaskFailed` (what the report's
`returned` / `threw +X after cancel` texts show, #65), though the JDK
leaves it `UNAVAILABLE`; and the wrapper reads `isCancelled()` just
before the JDK does, so a cancel landing between the two reads
leaves a `TaskFailed` for a task the JDK leaves `UNAVAILABLE`.

A `fork()` that throws (from a thread that is not the owner, after
`join()` or `close()`, or a thread factory that returns `null`) made
no subtask, and records nothing (#91): both producers `begin()` the
`TaskForked` before the JDK's `fork()`, so its `startTime` precedes
the `onFork` and the task, and commit it only once `fork()` returned.
One consequence: a recording dumped after a task started but before
its owner's `fork()` returned and committed the `TaskForked` holds a
started task with no `TaskForked` (its completion, if any, is then
counted as a completion without a fork), so a test that dumps while a
task is blocked lets the task report itself running only after
`fork()` has returned.
The `taskId` the refused fork took is given back by compare-and-set,
so the owner's next fork reuses it unless another fork took one in
between; ids stay unique and increasing, and contiguous for a scope
whose forks only its owner attempts.

`open` hands `StructuredTaskScope.open` a forwarding joiner
(`CancelRecordingJoiner`, package-private) in place of the caller's: it
forwards every `Joiner` method and returns or throws exactly what the
caller's joiner did, unwrapped. The first time `onFork` or
`onComplete` returns `true` it emits `ScopeCancelledEvent` with
`cause` `joiner` on the calling thread, then returns that `true`; a
later `true` and a method that throws emit nothing, and a failure
while emitting loses the event only. It is declared on the raw
`Joiner`, overriding by erasure, and a reflection test fails when the
running JDK's `Joiner` has a non-static method it does not override.
`join()`'s result and exception, and what the joiner sees, are those
of a plain scope.

`TracedScope` remembers its opening thread as the owner (#250). On
the owner, `join()` records in the scope's `JoinRecord` whether it
returned or threw, by the rule of §2 (#399), then returns the JDK's
own result or rethrows its own exception object; the forwarding joiner
tells the same record when the JDK calls `result()` or `timeout()`.
The record holds a state, two strings and a flag, and never the
exception, its class or the result. From any other thread `join()`
only delegates.
`close()` on the owner, the first time, takes the cause before it
delegates: `owner-interrupted` when `join()` was interrupted and no
later one completed, `close` when `join()` was never called, none
after a `join()` that completed; with a cause and `isCancelled()`
`false`, it emits `ScopeCancelledEvent` through the same once-guard as
the joiner, so the first cause wins. Then it delegates, and emits
`ScopeClosedEvent`, with the record's three values, whether the JDK's
`close()` returns or throws (row (c) throws `IllegalStateException`). A second `close()` delegates and emits
nothing, and `close()` from another thread only delegates (the JDK
throws `WrongThreadException`) and leaves the scope as it was, so the
owner's later `close()` still cancels its tasks and closes it; a
non-owner's `close()` after the owner's throws `WrongThreadException`
too, as on a plain scope (#89).

`open` names the caller's joiner (`JoinerNames`, package-private, by
the rule in §2) before it builds `CancelRecordingJoiner`, and passes
the name to the private constructor that commits `ScopeOpened`. A
naming failure leaves `joiner` `null`; the scope opens all the same.

`TaskNameDeriver` names a task by, in order: the explicit name, the
`Callable`'s simple class name when it is not a lambda, or
`SimpleClass#method:line` from the call site.
It also gives the fork's call site, stamped on `TaskForked` as
`callSiteClassName`, `callSiteMethodName` and `callSiteLine` whatever
the name, an explicit one included: for a named `Callable` its class
(no method, line `0`), otherwise the first caller frame outside
`TracedScope`, the deriver and `StructuredTaskScope`.
`callSiteClassName` is the JVM binary class name, fully qualified and
uncut (`com.acme.Plain$Named`, `com.acme.Plain$1`). One stack walk
gives both. No usable frame leaves the three fields null / `0`.

### Analyzer

`JfrParser.parse(Path)` builds a `TraceModel` (records in
`com.ionutbanu.scopetracer.analyzer.model`):

- `TraceModel` - `List<ScopeRecord>` sorted by open time.
- `ScopeRecord` - `scopeId`, name, owner thread name and id,
  open/close time, tasks, `ParentRef(parentScopeId, scopeName,
  taskId)` (null for root scopes), `cancelTime`: the
  earliest `ScopeCancelled` `startTime` of the scope, `null` when it
  has none (#65), `cancelThreadId`, `joiner`: the
  `ScopeOpened` event's `joiner`, read behind `hasField`, `null` when
  the field is absent, `null`, empty or blank (#156), and, last,
  `cancelCause` (#250), the `cause` of that earliest `ScopeCancelled`
  verbatim, and, last of all, `timeout` (#66), a `Duration`: the `ScopeOpened` event's `timeoutNanos` read behind `hasField`, `null` when the field is absent or `0`, `Duration.ZERO` for `-1`; the twelve-argument constructor stays and gives `null`. After it, `join` (#399), a `JoinFact(outcome, exceptionType, timedOut)` from the three fields of `ScopeClosed`, each read behind `hasField`: `null` when `joinOutcome` is absent, `null`, blank or unknown, and for a scope with no `ScopeClosed`; the thirteen-argument constructor stays and gives `null`. `cancelCause`: `joiner` when the event has no `cause` field (read behind
  `hasField`; a `null` value reads the same), `null` when the scope
  has no `cancelTime`. An unknown, empty or blank value is kept as it
  is. The eight-, nine-, ten- and eleven-argument constructors stay
  and give `null` for what they leave out; a hand-built record with a
  `cancelTime` and a `null` `cancelCause` is treated as the joiner's. A `ScopeCancelled` whose scope has no `ScopeOpened` is left
  out with that scope's other events and counted in
  `eventsWithoutOpen`.
- `TaskRecord` - task id, name, thread name and id, fork/completion
  time, `TaskOutcome`. The thread name and id are those of the task's
  completion event, never of its `TaskForked` (which is on the owner's
  thread); a task with no completion event has thread name `null` and
  id `-1`, shown as `<unknown>` in the report (#203).
- `TaskOutcome` - sealed: `Success`, `Failed(exceptionType,
  exceptionMessage, stackTrace)`, `Cancelled`.
- `TraceModel` also holds `LeftOut(completionsWithoutFork,
  scopesWithoutOpen, eventsWithoutOpen)`, counted by `JfrParser` in
  the same read (no second pass); the one-argument constructor gives
  it all zeros. `TraceModel.missingEvents()` is `MissingEvents(
  scopesWithoutClose, tasksWithoutCompletionInOpenScopes,
  tasksWithoutCompletionInClosedScopes, completionsWithoutFork,
  scopesWithoutOpen, eventsWithoutOpen)` (§2 "Event loss"): the first
  three derived from the scopes (by `scopeId`, nested ones included;
  a task counts when its `completionTime` is null, split by whether
  its scope has a `closeTime`, except a task for which
  `ScopeRecord.neverStarted(task)` is true: either
  `notStartedAfterCancel(task)`, its scope has a `closeTime` and a
  `cancelTime` and the task's `forkTime` is at or after the
  `cancelTime`, #248; or `cancelledByItsOwnFork(task)`, the scope was
  cancelled on its owner's thread with `cancelCause` `joiner` and the task is its latest fork at
  or before the `cancelTime`, with no completion, #260), the last
  three from `LeftOut`
  (distinct `(scopeId, taskId)` completions with a `ScopeOpened` and
  no `TaskForked`; distinct `scopeId`s with events of the seven types
  and no `ScopeOpened`, and the number of those events).
  `anyMissing()` is any of the last four non-zero, `anyUnfinished()`
  either of the first two.

**Nesting.** Scope B is a child of task T in scope A when B's
`ScopeOpened` names T: its `parentScopeId` is A's `scopeId`, its
`parentTaskId` is T's `taskId`, both stamped by the producer from the
task running on the opening thread (`0` when none, #241). A needs a
`ScopeOpened` in the recording and must not be B; T need not have any
event, so a scope opened inside a task that is still running, or
whose completion was dropped, is nested all the same. A recording
without these fields (made before #241), or with `0` in them, is
nested by the rule that follows: B's
`ScopeOpenedEvent` and T's completion event share a JFR thread id
(`event.getThread().getJavaThreadId()`), and B's lifetime lies inside
T's. Thread names are not used: unnamed virtual threads have none.
Nesting is found in one pass: completions are indexed by thread id
once and each scope looks up its own owner thread id, so the work is
linear in the number of scopes and tasks, not pairwise (#92). When
more than one task qualifies, which only a hand-made recording or the
agent and `TracedScope` in one JVM can produce, the parent is the one
with the smallest `scopeId`, then the smallest `taskId`.

**Which page (#417, #440):** `HtmlRenderer.render(TraceModel)` produces
the report. A *run* is a root scope and every scope under it
(`Run.of`). The number of runs decides the page:

| Recording | Page |
| --- | --- |
| no run: no scopes, or only scopes in no run | the small page (`NoRunPage`) |
| 1 to 12 runs, whatever `maxScopes` | the run view (`RunPage`) |
| more than 12 runs, whatever `maxScopes` | the overview (`OverviewPage`) |

`Run.of` leaves out scopes on a parent loop, those under one, and all
but the first of several with one id. Only a hand-built model has such
scopes. Where it has a run as well, the run view or the overview says
under the recording notice how many scopes are in no run and are not
drawn (`<div id="no-run-notice">`). The CLI, the agent's report at exit
and after `JFR.stop`, the plugin's Timeline, the demos and the gallery
all go through `HtmlRenderer` and so follow this one rule.
`HtmlRenderer.report` takes the arguments of `render` and gives a
`Report`: the document, how many runs the model has and how many of
them the document holds. Neither the document nor `TraceModelJson.toJson`'s
string holds a lone surrogate: a name or message with half of a pair
has U+FFFD there, so both can always be written as UTF-8 (#435). Every `render`
and `report` overload throws `IllegalArgumentException`, naming the
scope, its `scopeId` and the id, for a model in which one scope has two
tasks with the same `taskId` (#442); no parsed recording has.

**The small page (#443)** has the heading, the recording notice when
there is one, and one more line: "No scopes found in recording." for a
model with no scopes, else the no-run notice, which counts them all. A
recording can only give the first, also when it has events of scopes
but no `ScopeOpened`. The page has the base stylesheet, and no legend,
script, `trace-data` or export button. `HtmlRenderer.report` says 0
runs, 0 of them held, for it, whatever `maxScopes`.

**The run view (#414):** below the heading and the recording notice,
and with two or more runs the summary line and a strip with a link to
each run (number, name, verdict, duration), the page has an `<article
class="run" id="run-N">` for each run, in the model's order. Each has:

- a headline and a lede that say what happened (`RunWords`, from the
  root's `RunVerdict`, the root cause, and the task that finished
  last);
- the run's steps (`RunStory`), numbered in time order, those after the
  first 100 in a closed block. One exception to the order (#400): a
  scope's opening comes before every other step about it, and before
  the openings of the scopes its tasks opened, whatever the recorded
  times, so the root's opening is step 1. Recorded times are not
  altered: bars and markers stay at them, the pins of a clock row read
  in step order, and a box of the cause diagram has not ended at a
  step that a later step from before its tasks' ends follows, nor, for
  a cancelled task, before the step of the cancel;
- the cause diagram (`CauseDiagram`): scopes as containers, tasks as
  boxes, arrows for what opened, cancelled or threw into what, each
  step's number on what it is about; above 40 boxes or 40 scopes a line
  says that the run is too large for one. In a window of 900 px or more
  the steps are beside the diagram when all of it fits next to them,
  and the diagram then stays in view while the steps scroll. Otherwise
  the steps are below it, at the full width of the page, and it scrolls
  away with the page. A diagram wider than the page scrolls sideways in
  a box of its own;
- the run on a clock (`RunTimeline`): one row per scope and per task on
  one time axis, nested scopes indented, closed at load above 200 rows;
- "Exact numbers", closed at load: every scope's heading, metadata line
  and task table, a nested scope inside its parent's.

After the runs come "Repeated scopes", closed, when there are any, and
the `trace-data` element with its export button. The page opens on the
first run that did not succeed, else on the first (`data-first`). Its
script shows one run at a time, as the address says (`#run-N`, or the
id of anything in a run; `#scope-K` is the root of run K+1), steps
through a run with "Next", "Back" and "Show all", and leads from a box
or a clock row, by click, Enter or Space, to the task's row in the
exact numbers. Without the script every run is on the page.

**The overview (#432, #440)** says what kinds of run a recording has
and holds the runs themselves. A *kind* is the runs whose root scopes
have one name once a trailing `-<digits>` is removed. The page has, in
this order, in `<div id="overview">`:

- a headline and a lede for the whole recording (`OverviewWords`, from
  `RecordingSummary`), the recording notice, the no-run notice and the
  condensed notice, each only when it has something to say;
- a search by name over the kinds and the runs listed under them;
- a table of the kinds, one row each: how many runs, how long they
  usually take, how long 95% take at most (from 20 runs), and what
  stands out. Kinds with a problem come first;
- a `<section class="kind-section" id="kind-N">` for each kind: a
  sentence on how often it ran and how it ended; how long its runs
  took (`DurationHistogram`), each bar a link to its slowest run that
  the page holds; the shape its runs share (`ShapeDiagram`); "What sets
  the time?" and "Did cancelling work?"; the runs that went differently,
  a finding each with links to its runs; "All runs", closed; and "Exact
  numbers", closed, the statistics over repeated scopes of that kind.
  From 31 kinds on, those without a problem are closed but for their
  summary;
- the export button.

After it come a bar with the way back, the name of the list the open
run is from, "Previous run" and "Next run", then the `<article
class="run" id="run-N">` of each run the page holds, as in the run
view, and the `trace-data` element. `N` is the run's place in the
recording, from 1.
The address says what is shown, in the stylesheet (`:target`, `:has`):
`#run-N`, or the id of anything in a run, shows that run, and any
other address the overview, also `#scope-K` for a run that is not
held. `#scope-K` is the root of run K+1, as in the run view. This works
without the script, which adds the search and going from run to run of
the list a run was opened from.
The page holds every run up to `maxScopes` scopes; "Condensed report"
below says which ones above it.

A root scope is one with no `ParentRef`, or whose `ParentRef` names a
`scopeId` not in the model (only a hand-built model has one).

Every scope's metadata line (`thread`, `opened`, `duration`,
`tasks: N`, then ` &nbsp;|&nbsp; joiner: <name>`, HTML-escaped, when the
scope has a joiner (#156), then any `cancelled:` part) and task table
are under "Exact numbers" of its run (`ScopeTables`). A scope with no
`ScopeClosed` says `duration: no close recorded` (#412). What follows holds
for the runs of the run view and of the overview alike. The bars and
markers it names are those of the clock.
**Task identity:** a task's table row (`<tr>`), its row on the clock
and its box in the diagram carry `data-scope-id` and `data-task-id`,
the task's `scopeId` and `taskId` as plain numbers, in root and nested
scopes alike. Nothing else carries them (#190), so nothing of the
overview outside a run does. They are what the plugin's Timeline click
reads, and a run finds a task's row by them.
**Escaping (#265):** every string from the recording (scope, task
and thread names, exception types and messages, stack traces) is
written HTML-escaped (`&`, `<`, `>`, `"`) wherever the report writes
it - text, attributes and SVG `<title>`s, a failed task's whole
`Type: message` label included - and the embedded `trace-data` JSON
is `TraceModelJson.toJson`'s with every `<` written as `\u003c`, so no
string can end or reopen that element.
**Themes:** the stylesheet has a light and a dark palette as CSS custom
properties (the same set in both). The dark one applies under
`@media (prefers-color-scheme: dark)` on `:root:not([data-theme="light"])`
and under `:root[data-theme="dark"]`; an explicit `data-theme` on `<html>`
always beats the media query. The outcome fills (success, failed,
cancelled, incomplete, scope bar) and the critical-path stroke are the
same literal colours in both themes; everything drawn on the page
background (text, borders, ticks, links) uses the palette, and
text meets WCAG AA (4.5:1). Bars and strokes reach 3:1 against the page
in the dark palette; in the light palette only failed, the scope bar and
the critical stroke do, and the light fills stay unchanged by decision
(success, cancelled and incomplete measure 2.66, 2.27 and 2.57; #191).
**Critical path:** in a scope where every task succeeded and has a
completion time, the latest-completing task's bar on the clock is
outlined amber (`#d97706`) and its table row reads `← critical path
+Xms`; the run view outlines its box as well and says "finished last".
Any failure, cancellation or missing data turns highlighting off for
that scope, and so does a recorded `join()` that found the deadline
passed, was interrupted or was never called (#399): it did not wait for
the last task. Nor is there one in an `anySuccessfulOrThrow` scope with two
or more successful tasks and no recorded cancel (#396): the first
success answered `join()`, and the recording does not say which it was.
Such a scope has no setter, so it has no set-time step, the followed-down
chain of setters stops at the task that opened it (#427), and a run with
such a root is `unattributed`. Where all tasks of such a root succeeded,
the overview of its kind says that the recording does not say which
answer `join()` took. A lone task is still the setter.
**Cancellation (#65):** a scope with a `cancelTime` `C` gets, in its
metadata line, `cancelled: +<C - open>` and, when it has a close,
`closed <close - C> later`; a dashed vertical `<line
class="cancel-marker">` at `C` on the clock, with a `<title>`
`scope cancelled +<C - open>`; and, for each task running at `C`
(forked at or before `C`, completed strictly after it), a `<span
class="after-cancel">` in its Outcome cell and the same text in its
bar's `<title>`: `stopped +X after cancel` (cancelled), `returned +X
after cancel` (succeeded) or `threw +X after cancel` (failed), `X`
from `C` to its completion. A task forked after `C`, one that
completed at or before it, and one with no completion in a scope with
a `closeTime` get no text. **Slow cancel (#251):** a task whose time
after cancel is greater than the threshold (100 ms, or the CLI's
`--slow-cancel`) also gets `<span class="slow-cancel">slow</span>`
after its `after-cancel` span, and ` · slow` at the end of its bar's
`<title>`; its colour is the palette's `--failed-text`. A task with no
completion, forked at or before `C`, in a scope with a `cancelTime`
and no `closeTime` (the scope was still open when the recording was
written, or its `ScopeClosed` was dropped) gets `still running at
least +X after cancel`, `X` from `C` to the recording's end
(`TraceModel.recordingEnd`, the latest `startTime` of any event in the
file, of any type), a lower bound; it is slow by the same rule. No
text when the end is unknown or not after `C`. `HtmlRenderer.render
(model, threshold)` takes the threshold, `render(model)` uses
100 ms; the rule is `SlowCancel`'s, used by the exact numbers, the
clock, the overview's findings and the CLI alike.
The marker colour is the palette's `--cancel-line`. A scope recorded
without the event has neither a `cancel-marker` nor an `after-cancel`.
**Cancel cause (#250):** the cause's text
(`CancelCause`, one place for each value and text) follows the
duration in parentheses, in the metadata line before `, closed`
(`cancelled: +12ms (close() before join()), closed 3ms later`) and at
the end of the marker's `<title>`: `close() after interrupted join()`
for `owner-interrupted`, `close() before join()` for `close`, `timed out` for `timeout` (#66);
`joiner` and an unknown value add nothing. A scope opened with a timeout (`timeoutNanos` not `null`) gets `timeout: <duration>` in the metadata line, after `joiner:` and before `cancelled:`, and, when the deadline falls within the scope's lifetime (`0 < timeout <= its duration`), a solid vertical `<line class="deadline-marker">` at `open + timeout` on the clock, `<title>deadline +<timeout></title>`, colour `--deadline-line` (3:1 on the background in both themes). No marker for a zero timeout, a deadline past the close, or a saturated one. Everything else above is
drawn the same for every cause. A scope with
a `cancelTime` gets no critical path, even when every task succeeded:
it ended because it was cancelled, not with its slowest task.
**Cancel attribution (#252):** the cancelling task of a scope with a
`cancelTime` and `cancelCause` `joiner` is its one task that completed, at or before `C`, on the
Java thread that emitted the scope's earliest `ScopeCancelled`
(`ScopeRecord.cancelThreadId`): the joiner is called on the completing
task's thread, so the event names the completion that made it cancel,
whether a failure, a success or a quorum. A cancelled task that
completed at or after `C` reads `cancelled ← #N` in its Outcome cell
and its bar's `<title>`, `N` that task. Every other cancelled task
reads plain `cancelled`: one that ended before `C`, and every one of a
scope with no `cancelTime` (a recording without the event, a timeout of a `TracedScope` scope)
or with another cause (`owner-interrupted`, `close`, `timeout` or an unknown
value: committed on the owner's thread, which for a nested scope is
its parent task's thread, so a task's completion there names nothing)
or with no match (a completion JFR dropped; a cancel on the owner's
thread whose fork cannot be identified). A joiner's cancel on the
owner's thread (`cancelThreadId` equal to `ownerThreadId`, both
known) was asked for in `onFork`: the cancelling task is then the
scope's task for which `cancelledByItsOwnFork` holds (#260), the fork
that never started, and the tasks the cancel stopped read `cancelled ←
#N` with `N` that fork (#267). Its own row reads `never started: its
fork cancelled the scope` in the Outcome cell and its bar's `<title>`,
where it read `—` and `incomplete`. The rule never reads timestamps
alone, and never another scope's tasks.
**The clock's rows:** a scope's row (its lifetime bar) is followed by
its tasks' rows, each task's by the blocks of the scopes it opened, in
open order; a scope naming a task its parent does not have goes after
the parent's last task. The axis runs from the earliest open or fork in
the run to the latest close, cancel, fork or completion, at least 1 ns,
or to the recording's end for a task that was still running then. A time
`t` is at `(t - start) / length` of the track in every row; the tick
labels, drawn once, are offsets from the root's open. A scope with no
close runs to the axis's right edge in the incomplete colour; a task
with no known end is a 4-unit stub at its fork. Every scope's critical
task is outlined, whatever the scopes above it did. A `cancel-marker`
and a `deadline-marker` cross each of their scope's own rows (its
lifetime row and its tasks' rows) and no other. The label's indent
stops growing after 8 levels, and a label that is cut has its whole
text in a `<title>`. Above 200 rows the clock starts closed.
**Repeated scopes (#67):** when some scope key has two or more
instances, the report has a `<section id="repeated-scopes">`: in the run
view after the runs, in a closed block. The overview has one section per
kind of run with such a key, over the scopes of that kind, closed under
"Exact numbers", and the first of them has the id. It is computed
from the model alone by `RepeatedScopeStats` (so a recording from the
agent and one from `TracedScope` give the same numbers) and written
by `RepeatedScopesSection`; its stylesheet rules are added only with
it, so a report without it is byte for byte as before. An *instance*
is a `ScopeRecord`, root or nested. Its *scope key* is its name with a
trailing `-<digits>` removed (`groupKey`), and for a nested scope its
parent's key, then ` › `, then that, the parent found by `parentScopeId`
(one not in the model counts as none). A *group* is every instance of
one key anywhere in the recording, consecutive or not, shown with 2 or
more. Within a group a task's *key* is its call site (class, method,
line) when it has one, else its non-blank `taskName`, else "unnamed";
tasks of one key, in one instance or several, are pooled into one
row, labelled with the first pooled task's name (open order, then
`taskId`), else its call site as `SimpleClassName#method:line` (the
class alone with no method), else `(unnamed)`. *Percentiles* of n
sorted nanosecond values: p50 the median as the summary line computes
it (the mean of the two middle values for even n, rounded down), p95
and p99 nearest rank (index `ceil(p * n) - 1`), max the last; p50
and max from n = 1, p95 from 5, p99 from 100, otherwise `—`. The
summary line's median and p95 come from the same code. `scopeOutcome`,
the one outcome of a scope for the summary counts and the groups
(#268): incomplete
when the scope has no `closeTime` (whatever its tasks did) or no
task; else success when it is an answered `anySuccessfulOrThrow` scope
(#383: that joiner by its exact name, a task that succeeded, and a
`RunVerdict` of `SUCCEEDED`), although its other tasks failed or were
cancelled; else failed if any task failed, else cancelled if any task was
cancelled, else success if every task succeeded; else, when it has a
`cancelTime` and every task that did not succeed never started
(`neverStarted`), cancelled; else incomplete. What would be a success
is failed when the recording says that `join()` threw or found the
deadline passed, and cancelled when it says that `join()` was
interrupted or never called (#399). A group whose instances were opened with
two or more different joiners (#278) gets one more line, `joiners:`
and each joiner with `×` its instances, most instances first, then by
name; the group is not split by joiner, so its numbers, `repeatedScopes`
in the JSON and the plugin's block do not change, an instance with no
joiner is not counted, and a group with one joiner (or none) gets no
line. A group line gives the instances, the
outcomes by `scopeOutcome` (success, failed and cancelled with their
share of all instances to one decimal, incomplete), and the scope
duration percentiles over the instances with a `closeTime`. A task
row gives runs, failed, cancelled, unfinished (no completion) and
p50, p95, p99 and max of `completionTime - forkTime` over its
succeeded runs only; a task for which `notStartedAfterCancel` holds
is not a run. An instance has a critical path when it has a
`closeTime` and `criticalTaskId` (the code that outlines the task on
the clock) names a task; the group says `y of N instances have
a critical path`, and each row's share is the instances whose
critical task has its key, `x of y (p%)`, or `—` when y is 0. Groups
are ordered by instance count, largest first, then key; rows by first
appearance; never by a measured number, and no row is hidden. Every
percentage has one decimal. One fixed sentence says the numbers
describe the scopes in this recording, so a sampled or filtered
recording describes the sample. The section's size depends on the
groups and task keys, not on the instances; it carries no `<svg>`,
`fill=`, `data-scope`, `data-scope-id`, `data-task-id` or
`<details>`, its heading is an `<h2 class="repeated-title">` and
its rows start with a classed cell, so neither the page's script nor
the gallery's report reader takes it for a scope. It does not repeat
the recording notice.
**Recording notice:** when `missingEvents()` has anything missing or
unfinished, the report has `<div id="recording-notice">` before the
summary line, after the heading, and in the overview after the lede (on
the small page, before its one line): a `data-kind="missing"` part
("Events are missing from this recording.", one list item per non-zero
count: tasks with no completion event although their scope closed, drawn
as incomplete; completion events with no `TaskForked`; scopes with no
`ScopeOpened` and the events they held, both left out), then a
`data-kind="unfinished"` part ("Some scopes had not finished when the
recording ended.", the scopes with no close and the tasks in them with
no completion, both numbers always shown), each only when its tier has
something, then a link to the buffer-tuning section of
`docs/jfr-events.md` opening in a new tab. It is styled inline with
the palette's custom properties only; a recording with nothing missing
or unfinished gets no notice and a report byte for byte as before
outside the embedded JSON. It changes nothing about how scopes and
tasks are drawn. The agent's at-exit report and the plugin's
"Timeline" get it through `HtmlRenderer`.

A scope lifetime bar's `<title>` is its name and duration, or `no
close recorded` for a scope with no `ScopeClosed` (#412), then ` |
joiner: <name>` when the scope has a joiner (#278), HTML-escaped; no
other bar's `<title>` changes.

Every report declares `<meta http-equiv="Content-Security-Policy"
content="script-src 'sha256-<hash>'">` in `<head>`, before any
`<script>` or `<style>` (#277): the hash is of the exact text of the
page's one script (the run view's or the overview's), computed from the
same string at render time, so editing the script cannot leave a stale
hash. The small page has no script, and its policy is `script-src
'none'`. Only
`script-src` is set, deliberately: `style-src` was considered and declined (#306, see
`decisions.md`, 2026-12-10); the `trace-data` JSON
element has a non-script type and is unaffected. The report has no
inline event handler and no `javascript:` URL. The plugin's
`executeJavaScript` calls are injected by the browser host and are
expected to be unaffected; observe it in `runIde`.

`TraceModel.recordingEnd` (#251) is the latest `startTime` of any event
read from the file, whatever its type (the `jdk.*` events of the same
recording included), `null` for a file with no event and for a model
not read from a file; no JFR event or field is added for it. It
bounds a task's time from below: a later end (a `jdk.*` event after the
last scope-tracer one) gives a larger bound, still valid and closer to
the real time.
`TraceModelJson.toJson` is the JSON wire format consumed by the
plugin. After `repeatedScopes` it always writes `recordingEnd` (#251),
an ISO-8601 instant or `null`, then `kinds` and `slowCancelNanos`
(#393, below). No task has a slow flag: a reader applies its own
threshold, or `slowCancelNanos`. Every scope object has `joiner` right after `ownerThreadId`,
a string or `null`, always written (#156), and `cancelTime` right
after `closeTime`, an ISO-8601 instant or `null` (#65), then
`cancelCause` right after `cancelTime`, a string or `null`, always
written and escaped like every other string (#250), then `timeoutNanos` right after `cancelCause`, a number or `null` (#66): `null` when the recording has no timeout for the scope, `0` for a zero or negative one, otherwise the timeout in nanoseconds; then `joinOutcome` and `joinExceptionType`, strings or `null`, and `joinTimedOut`, a boolean or `null`, all three `null` when `joinOutcome` is not recorded (#399). After `scopes` it always writes `missing`, the six
`MissingEvents` counts as numbers in the order above (counts, not
sentences: the plugin words them itself). After `missing` it always
writes `repeatedScopes` (#263): `[]` when the recording has no group,
otherwise one object per `RepeatedScopeStats.of(model)` group in the
order `of` returns them, so the plugin shows the report's
repeated-scope numbers without computing any. A group is `key`,
`instances`, `success`, `failed`, `cancelled`, `incomplete`,
`durationNanos`, `withCriticalPath` and `tasks`; a task row is
`label`, `runs`, `failed`, `cancelled`, `unfinished`, `durationNanos`,
`critical` and `callSite` (#274: the call site the row's key is made
from, shaped as a task's, `null` for a row keyed by a name or by
none); `durationNanos` is `n`, `p50`, `p95`, `p99`, `max`,
integer nanoseconds, a percentile below its gate `null` (`n` is a
group's instances with a `closeTime`, a row's succeeded runs). Every
key is always written, in that order (a JSON from an analyzer before
#274 has no `callSite` on a row, which reads as `null`); `key` and `label` are escaped
like every string, ` › ` written as the character. The row's internal
matching key (`site:`, `name:`, `unnamed`) is not written.
**Kinds of run and findings (#393):** `TraceModelJson.toJson(model,
slowCancel)` writes `kinds`, `RecordingSummary.of(model, slowCancel)`
in its own order (the kinds that need attention first), and last
`slowCancelNanos`, the threshold it was computed with; `toJson(model)`
uses 100 ms. A kind is the runs (a root scope and everything nested
under it) whose roots share a scope key. `kinds` is `[]` for a model
with no scopes, and every key below is always written, in this order,
`null` where there is no value. A kind is `key` (`""` when unnamed),
`runs` (how many), `verdicts` and `endedBy` (runs by the root's
`RunVerdict` and `RunFacts.EndedBy`, every value in camel case, zeros
included, on either side of `durationNanos`, over the runs whose root
closed, as above), `setters` and `deepestSetters`, `shape` and
`findings`. A setter is `label`, `callSite`, `count`, `of`: the tasks
the root's time waited for, or the last of the chain down through the
nested scopes.
`shape` is the kind's scopes merged, a flat list and not a tree, so
the JSON nests no deeper for a deeper recording: the root first, each
scope followed by everything under it. An entry is `parentScope` (an
index into `shape`), `parentTask` (an index into that scope's `tasks`),
both `null` for the root only, `key`, `joiner`, `instances`,
`p50Nanos`, `threw`, `ownerCancelled` and `tasks`; a task is `label`,
`callSite`, `runs`, `p50Nanos`, `rootCauses`, `cancelled`, `setter`,
`setterEligible`, `stuck`. A scope whose opening task is not recorded
is in no entry; its run still counts.

**What `join()` did (#368, #399):** `JoinThrow` says whether a scope's
`join()` threw: what `joinOutcome` says where it is recorded, `threw`
yes and any other value no. Only where it is not, in an older
recording, is it inferred: from a named JDK joiner's rule, else for a
nested scope from its parent task, else unknown. `RunVerdict` is, in
this order: unfinished; timed out, when the cancel's cause is
`timeout` or `joinTimedOut` is `true`; cancelled, when the cause is
`owner-interrupted` or `close` or `joinOutcome` is `interrupted` or
`not-called`; failed, when `join()` is recorded to have thrown, with a
failed task or without; then by the tasks. "Task failed"
(`FAILED_THROW_UNKNOWN`) is left for scopes with no recorded
`join()`, and an `anySuccessfulOrThrow` scope got its answer only when
its `join()` returned it.

A scope whose `join()` threw with no failed task to blame (its
joiner's own `result()` threw) has no root cause, nor has a run whose
failure came up from it: the words name the scope and the exception's
simple class name instead ("R failed because join() threw E"). A
nested scope whose `join()` is recorded as returned explains no
failure of the task that opened it, even after a deadline. A deadline
known from `joinTimedOut` alone, which is all a `TracedScope` records,
has the verdict, the words and the effect on the root cause (#375,
#387) of a recorded `timeout`, but no time: the report says "The
recording does not say when that was." and draws no marker, and
`hitDeadline` has a `null` `timeoutNanos`. A `join()` that was
interrupted or never called without a cancel event (the joiner or a
deadline had cancelled the scope first) reads cancelled, with the
words of `owner-interrupted` or `close`. Not told apart: a parent task
that rethrew the exception of a scope inside it, and one that caught
it and failed for a reason of its own.

**A scope that forked nothing (#397):** `join()` of an
`anySuccessfulOrThrow` scope with no tasks has no result to return and
throws. So a closed scope whose joiner is exactly
`Joiner.anySuccessfulOrThrow`, with no tasks and with no cancel by the
joiner, by a timeout or by its owner (a cancel with a cause this
version does not know counts as none of these), threw: its
`RunVerdict` is `FAILED` (`verdicts`), its run's `endedBy` is
`failure`, and its `shape` entry counts it in `threw`. No task is its
root cause, so such a run is in the `failedSameWay` finding whose
other keys are all `null`, also when a parent task rethrew. With cause
`timeout` it is timed out, with `owner-interrupted` or `close`
cancelled, with `joiner` succeeded; with any other joiner, or none, an
empty scope is succeeded. `scopeOutcome` is unchanged: it already
reads an empty scope as incomplete. Known limits: a successful scope
whose `TaskForked` was dropped still has its cancel and stays
succeeded, so both events must be dropped to misread it; a scope
closed without `join()` whose `ScopeCancelled` was dropped reads
failed in a recording without `joinOutcome`; a parent that catches the
exception and later fails for its own reason is taken to have
rethrown, as with other named joiners.

A finding is `type`, `runs` (the root `scopeId`s) and the keys of its
type:

| `type` | Other keys |
| --- | --- |
| `failedSameWay` | `label`, `callSite`, `exceptionType`, `message` (messages that differ only in runs of ASCII digits are one finding; the message unchanged when every run has the same one, else with each run of ASCII digits written as `…` (#428); `null` without one); all `null` for the runs whose cause the recording cannot name |
| `ignoredCancel` | `label`, `callSite`, `after`: one `{nanos, stillRunning}` per occurrence, `nanos` a lower bound when `stillRunning` |
| `hitDeadline` | `timeoutNanos` (`0` for a zero one, `null` when the deadlines differ or one is unknown), and the task most often still running: `label`, `callSite`, `count` (`null`, `null`, `0` when none was) |
| `hiddenFailure` | `label`, `callSite` |
| `unfinished` | none |
| `slowest` | `overNanos`, and the most common deepest setter: `label`, `callSite`, `count` (`null`, `null`, `0` when there is none) |
| `failedButAnswered` | none |

A `callSite` is shaped as a task's and `null` when the task is not
matched by one. The report's embedded JSON is computed with the
threshold of the page. A run's steps are not in the JSON.

**Condensed report (#117, #440), only of more than 12 runs:**
`HtmlRenderer.render(model, slowCancel, maxScopes)` takes a limit on
`model.scopes().size()` (nested ones included); `render(model)` and
`render(model, slowCancel)` use `DEFAULT_MAX_SCOPES`, 2,000, and with
`UNLIMITED` the page holds every run. The limit changes nothing for 12
runs or fewer, which are always drawn whole. Above it the overview still
counts every scope and run, and holds a selection of the runs
(`RunSelection`): up to 200 from the findings that are problems, one
from each finding in turn, then up to 100 others, the slowest of each
kind in turn. A run that is not held is linked to nowhere, and a list
names at most 100 such runs. There is no `trace-data` element and no
export button. When a run is left out, `<div id="condensed-notice">`
gives the scopes, the limit, how many of the runs the page holds, and
`--max-scopes=unlimited`. With 13 runs or more that all fit in the
selection there is no notice. What is limited is the number of runs, so
a few very large ones still make a large page.

`AnalyzerMain` is the CLI:
`analyzer <in.jfr> <out> [--format=json] [--slow-cancel=<duration>]
[--max-scopes=<n>|unlimited] [--verbose]`. Options may come before, between or after the two positional
arguments, each at most once; anything else is usage on stderr and
exit 1. An argument starting with `-` (other than `-` alone) is an
option, so an input path starting with `-` is written `./-x.jfr`,
and `--help` with other arguments is usage and exit 1.
`--slow-cancel=<duration>` (#251) is the threshold past which a task
that kept running after its scope was cancelled is called out: a
duration in JFR's syntax, `<digits><unit>` with the unit `ns`, `us`,
`ms`, `s`, `m`, `h` or `d` required and in lower case, positive and
short enough for nanoseconds; 100 ms when the option is absent. It is
also the threshold of `kinds` in the JSON.
Without a value, with a malformed, zero or too long one, or given
twice, it is usage and exit 1. `--max-scopes=<n>|unlimited` (#117) is
the limit above: ASCII digits with no leading zero, 1 to 2,147,483,647, or `unlimited`;
2,000 when absent; anything else, or twice, is usage and exit 1.
`--format=json` ignores it. A report that leaves runs out adds one
`analyzer: warning:` line (scopes, limit, how many of the runs it holds,
how to get all); the exit code is unchanged. The agent's report at exit
has the default limit, 2,000, with no agent argument; it logs one INFO
line after `HTML report written to` when it leaves runs out. The plugin
runs the analyzer for its Timeline with no option, so there too a
recording above the limit can show a selection of its runs (its Tasks
table, from the JSON, holds every task); the plugin reads nothing from
`trace-data`.

Exit codes:

| Code | Meaning |
| --- | --- |
| 0 | success (warnings do not change it) |
| 1 | wrong arguments, usage on stderr |
| 2 | a file or directory was not found: the input, or the directory the output goes in |
| 3 | an I/O error from the JDK reading or writing: input that is not a JFR recording or is cut short in its header (a text file, an empty file), an input that is a directory, an output that cannot be written (a directory, not writable) |
| 4 | the JDK's JFR parser threw on content it had started to read, such as a recording cut short inside a chunk |

Which of 3 and 4 a damaged recording gets depends on where the
damage is and on `jdk.jfr.consumer.RecordingFile`, so a script treats
3 and 4 alike as "the recording could not be read". The input is read
first, so a non-JFR input with a missing output directory is 3, not
2. Nothing after the `Report written` line can change the exit code.
These exit codes are stable from 0.4.0: a later change to any code
needs a dated `_docs/decisions.md` entry and a CHANGELOG "Changed"
line.

- stdout is the one line `Report written to <absolute path>` (or the
  usage for `-h`/`--help` alone), whatever the recording.
- stderr holds the existing one-line errors and, after the report is
  written, warnings a user can act on, printed by `AnalyzerMain` from
  the `TraceModel`, never by reformatting log output. Each is one line
  starting `analyzer: warning: ` and names the input file. A model
  with scopes gets up to two lines from `model.missingEvents()`,
  missing first, keeping the two tiers of §2 "Event loss" apart as the
  report's recording notice does (#245), and both with a link to the
  buffer-tuning section of `docs/jfr-events.md`. When `anyMissing()`:
  `<input> is missing events: <items>. JFR drops events when a
  thread's buffer fills (see <url>)`, one item per non-zero count,
  joined by `; `, in this order: `N tasks without a completion event
  in a closed scope, drawn as incomplete`; `N completion events
  without a TaskForked event, left out of the report`; `N scopes
  without a ScopeOpened event, holding M events, left out of the
  report (a scope opened before the recording started has none
  either)`. A count of 1 takes the singular noun. When
  `anyUnfinished()`: `<input> has N scopes without a close event and M
  tasks without a completion event; the report draws them as
  incomplete. Either they were still running when the recording was
  written, or JFR dropped their events (see <url>)`, counting only the
  scopes with no `closeTime` and the tasks with no completion in them
  (a zero count is left out). Scopes are counted by instance, nested
  ones included, and a task the JDK never started (`neverStarted`,
  #248 and #260) is in neither line.
  When the model has no scopes, the only line is one of two from a
  count of the
  seven event types made while the file is read for the model (no second
  read, so nothing is read after "Report written"): with zero events,
  "contains no scope-tracer events" (no agent or `TracedScope`, or
  the events were not enabled); otherwise "holds N scope-tracer
  events but no ScopeOpened event" (scopes opened before the
  recording started, or events dropped). A model with scopes gets
  neither of these two, and one without scopes gets no missing line.
  Warnings do not change the exit code.
- When the model has a task slower than the threshold (#251: a task
  running at the cancellation of its scope, as the report's "Slow
  cancel" rule says, `SlowCancel.slowTasks`), one more line, after
  the others and for `--format=json` as well: `analyzer: warning:
  <input> has N tasks in M scopes that kept running more than <threshold>
  after their scope was cancelled; the slowest is task #<id> "<name>"
  of scope "<scope>", <text>`, the text the report shows for that task
  (`still running at least +X after cancel` for a lower bound). Names
  are escaped and cut at 100 characters. A failure computing it is
  `analyzer: warning: could not check <input> for slow cancellations:
  <reason>`. Exit codes do not change.
- A warning, `analyzer: warning: could not check <input> for
  problems: <reason>` (the input path, then the exception's reason,
  below), is printed when computing the warnings above throws after
  the report is written. It replaces them, and the exit code stays 0.
  No recording makes it happen today; it is there so a failure after
  `Report written` is never an exit code.
- Every `analyzer:` line on stderr is one line with no raw control
  characters (#149). A path in it (the input, or the file of a
  `file not found`) is escaped and never cut; `file not found` says
  `<unknown>` when the exception names no file. Escaping goes one code
  point at a time: `\` becomes `\\`; tab, LF and CR become `\t`,
  `\n` and `\r`; any other ISO control character, and any code point
  whose type is format, unassigned, surrogate (unpaired), line or
  paragraph separator or private use, becomes `\u` and four lowercase
  hex digits, or `\u{...}` in lowercase hex above U+FFFF. Everything
  else is kept, so every `\` in a line starts an escape and the
  original text can be recovered. Messages and type names are escaped
  and cut at 1,000 characters, then `...`, never inside an escape or a
  surrogate pair. The warning above shows a reason: entries `<Type>` or
  `<Type>: <message>` (`<Type>` the simple name, or the binary name
  when it has none), joined by `; caused by `, at most four and then
  `; caused by ...`, a message left out when it is blank or repeats its
  cause, stopping at a throwable already shown. The `I/O error` and
  `failed to parse` lines show the same chain with the first entry's
  message alone, or its type when it has no message. The
  `--verbose` output is not escaped. The `Report written to <path>` line
  on stdout (#253) shows the path as it is, unless it holds a code point
  that the rules above would escape other than a backslash (a line feed,
  an ESC, a format or private-use character and so on): then the whole
  path is escaped, backslashes doubled, and never cut. A backslash alone
  does not count, so a Windows path stays pastable. The agent's WARN lines use the same escaping
  (#136).
- The library's SLF4J output is hidden. `--verbose` shows it on
  stderr at DEBUG and up, as `LEVEL logger - message`, and adds the
  stack trace after the error line of a run that exits 3 or 4. It is
  the only switch: no system property or environment variable,
  Logback's own included (below). With
  it `JfrParser` logs one DEBUG line per parse: the file, the events
  read per type, the scopes and tasks in the model and the time taken.

Logback is the CLI's backend and an optional dependency of the
analyzer, so a library user brings its own binding. The CLI's
configuration (`src/cli/scopetracer-cli-logback.xml`, not a resource
directory, and named so that no search by `logback.xml` finds it) is
added to the `-executable` jar only, by Shade; the plain jar carries no logging
configuration, and its classes do not need Logback. That file reads
the root level from a system property that `AnalyzerMain.main` always
sets before the first logger exists (`DEBUG` with `--verbose`, `OFF`
otherwise), so a `-D` on the command line is overwritten. In the same
step `main` removes every `logback.*` system property, whether from
`-D` or `JAVA_TOOL_OPTIONS`: `logback.configurationFile` would replace
the jar's configuration, and `logback.debug` or
`logback.statusListenerClass` print Logback's status lines on stdout.
Then it sets `logback.configurationFile` to that entry of its own jar,
so a `logback.xml` or `logback-test.xml` that the user puts ahead of
the jar on the class path (for example with `-Xbootclasspath/a`) is
not read either.

### Agent

Attached with `-javaagent:scope-tracer-agent-<v>-agent.jar[=args]`.
The fat-jar (shade classifier `agent`) lists itself in
`Boot-Class-Path`, because `StructuredTaskScope` is loaded by the
bootstrap classloader and advice must be visible there.
When the jar is not under the name its manifest lists, `premain`
adds the jar it was loaded from to the bootstrap search path itself,
so the jar works under any name. (The JVM resolves that name beside
the `-javaagent` jar and ignores a missing file.) The application
loader's copy of `ScopeTracerAgent` does only that, in
`BootstrapEntry`: it prints one `[scope-tracer]` line naming the jar
and enters the bootstrap copy, which does everything else, handing
it the jar's path as an argument of a package-private method (no
system property, no public method). The jar it appends is the
`-javaagent` jar, not necessarily the one it was loaded from: the
system class loader searches `-cp` first, so a scope-tracer jar
there (the thin jar, or another copy of the fat-jar) supplies the
running `ScopeTracerAgent`. `BootstrapEntry` takes the last copy of
`ScopeTracerAgent.class` that `ClassLoader.getSystemResources`
lists, because the JVM appends the `-javaagent` jar after every
`-cp` entry and the jars their `Class-Path` attributes name. When
that is not the running copy it prints one `[scope-tracer] ignoring
<jar> on the class path: the -javaagent jar is <jar>` line, both by
real path, before the `added` line. The JVM appends the
`-javaagent` jar only when it is not already reachable from the
class path, so when the last copy is not the running copy and is
reachable from `java.class.path` (compared by real path), the agent
cannot tell which jar is its own. Reachable means an entry of
`java.class.path` (which already holds a `-cp` wildcard's jars), or
a jar listed by an entry's manifest `Class-Path`, directly or
through a chain. `BootstrapEntry` follows `Class-Path` as the JVM
does, breadth first, each file once, so a cycle ends. Entries are
whitespace-separated, and each is `new URL(<listing jar's URL>,
entry)` with its path decoded, never `java.net.URI`. So `sub/x.jar`,
`./x`, `../x`, an absolute path, `file:/abs`, `file:x.jar` and
`FILE:x.jar` (relative to the listing jar), `file://localhost/abs`,
`%20` for a space and `%5E` for `^` all resolve. So do names that
`URI` rejects (`^ [ ] { }`), a fragment (dropped) and a query (part
of the file name). The system class loader, though, lists the copy
in a jar reached through an entry with a fragment (`thin.jar#x`)
under a `jar:file:` URL with no `!/`, resolved against the jar's
directory, which names no jar. The JVM appends the `-javaagent` jar
as a `jar:file:...!/` URL after every other copy, so a last copy
that names no jar (that one, a directory, a `jrt:` or remote URL)
means the `-javaagent` jar is reachable from the class path. With
two or more copies the agent then refuses with the `WARN not
tracing` line, naming the running jar and the last copy's URL,
followed by `, which names no jar (a Class-Path entry with a
#fragment lists its copy so)`, the rename hint read from the running
jar, else the first other copy that names a jar (#171). So
`Class-Path: fat2.jar agent.jar thin.jar#x`, `thin.jar agent.jar
fat2.jar#x` and `thin.jar agent.jar#x` refuse; `fat2.jar#x` alone
(the JVM appends `agent.jar` after it) and `agent.jar#x` alone (one
copy) still trace. The same decoding reads the copies' `jar:file:`
URLs and the running jar's code source, whose path may hold the same
characters. A raw space, a backslash, a directory, `*`, an `http:`
or `jar:` URL, a `file:` URL on another host, a missing file, a jar
that is not a zip and a manifest that cannot be read are skipped
without a word. An entry that cannot be resolved at all (`%00`,
which `Path.of` rejects, or a malformed escape such as `%zz`) counts
as reachable, so the agent refuses rather than guesses, unless
another jar lists the last copy for certain. The JVM skips such
entries. It reads no manifest when the running copy is the
last copy, nor when the last copy is a `-cp` entry. That is the case
whenever the `-javaagent` jar is reachable from `-cp` together with
any other scope-tracer jar, in either order: `-cp
agent.jar:thin.jar`, `-cp thin.jar:agent.jar`, `-cp
a.jar:agent.jar:b.jar`, or `-cp app.jar` whose manifest has
`Class-Path: agent.jar thin.jar`, `Class-Path: agent.jar
file:thin.jar` or `Class-Path: thin.jar agent.jar`, with
`-javaagent:agent.jar`. It prints one `WARN not tracing` line naming
both copies and both fixes, the rename one with the file name read
from the running jar's manifest (or the last copy's when the running
jar lists none). It adds `(listed by the Class-Path of <jar>)` when
a manifest listed the last copy, or `(the Class-Path of <jar> has an
entry that cannot be resolved)`, and traces nothing. The `ignoring`
line is therefore only printed when the last copy was appended by
the JVM. A `Class-Path` that lists only the thin jar, or only the
`-javaagent` jar, still traces with the `-javaagent` jar. Copies are
compared by real path, while the JVM drops a duplicate only when its
URL string is the same. So the agent over-refuses in one accepted
case: `Class-Path: thin.jar /tmp/.../agent.jar`, with
`-javaagent:/private/tmp/.../agent.jar` reached through the `/tmp`
symbolic link. Main traced it, because the JVM did append the
`-javaagent` jar; the agent now refuses, which is conservative. If
the copies cannot be listed, or the only copy names no jar, it
appends the jar it was loaded from; if the manifests cannot be
read, the last copy is taken as appended by the JVM. No method `ScopeTracerAgent` declares names a
ByteBuddy type: the JVM resolves every one of their signatures when
it looks `premain` up, and a copy from the thin jar would abort the
JVM there; the ByteBuddy code lives in a nested class. This holds
for a scope-tracer jar of 0.4.0 or later on `-cp`; a 0.3.x or
earlier jar there still takes over, because its own `premain` is the
one the JVM calls. The `Advice.to` calls read advice
bytes from the advice class's loader and then from that jar, because
the bootstrap loader serves no resources from a jar appended at
runtime. The system class loader is never asked for them under a
renamed jar: it searches `-cp` first, and an advice class there would
be inlined instead of the agent's, or, with another method name or
descriptor, make the JDK reject `StructuredTaskScope` with a
`ClassFormatError`. The four `Advice` objects are built once, before
`installOn`, and the jar handle is closed after it; a failing close
is ignored and prints nothing. If the jar cannot
be read then, the agent prints one `WARN not tracing` line naming the
jar and the reason and instruments nothing. Under the original name,
or with `-Xbootclasspath/a:`, the second source stays the system
class loader, as before. The JVM prints
its own class-data-sharing warning then, which the original name or
`-Xbootclasspath/a:` avoids. A jar that cannot be found, opened or
appended gives one `WARN not tracing` line naming both fixes.
The bootstrap path can also hold a different jar than the
`-javaagent` one (#122): a renamed `agent.jar` beside another file
with the original name (an older build) has the JVM add that file,
and so does a different agent jar on `-Xbootclasspath/a:`. The
bootstrap loader is asked first, so every agent class then comes
from that jar and nothing can bring back the `-javaagent` jar's.
`BootPathCheck`, in the bootstrap copy's `premain` before anything
starts, finds that jar with `ScopeTracerAgent.class.getResource`
and the `-javaagent` jar as the last copy `getSystemResources` lists.
When they differ by real path, the last copy is not reachable from
`java.class.path` (as `BootstrapEntry` decides it), and their
contents differ (`Files.mismatch`), it prints one line and traces
nothing: `WARN not tracing: the JVM put <X> on the bootstrap class
path, because the Boot-Class-Path of the -javaagent jar <Y> names
that file, and it is a different jar; remove <X> or replace it with
a copy of <Y>` when `<X>`'s file name is the one `<Y>`'s manifest
lists, otherwise `WARN not tracing: the bootstrap class path holds
the agent at <X>, a different jar from the -javaagent jar <Y>;
remove <X> from -Xbootclasspath/a, or put <Y> there instead`, both
by real path. A byte-identical copy, a last copy reachable from
`-cp` (the `-javaagent` jar cannot be identified), a copy outside a
local jar, or any failure leave it tracing, with nothing printed.
The common case reads no manifest and no file content. Only a
bootstrap-path jar that carries the check can make it: the JVM
calls that jar's `premain`, so a release before 0.7.0 there runs
unchecked, as does a renamed `-javaagent` jar that is itself on
`-cp`.
The bootstrap classloader is asked first by every other loader, so a
package in the fat-jar replaces the application's own copy of it.
The jar therefore exposes no top-level entry (package, resource or
native library) outside `META-INF/` and `com.ionutbanu.scopetracer`
(`AgentIsolationIT` checks every entry): SLF4J (which the analyzer needs for
auto-HTML) and ByteBuddy are relocated under
`com.ionutbanu.scopetracer.shaded`, along with SLF4J's `slf4j.*`
system property names, and Logback is not bundled. The relocated
SLF4J finds only the agent's NOP provider, so the analyzer's log
lines go nowhere and the application's logging, whatever its layout
or SLF4J version, is the same with the agent as without.

- `premain` only; there is no `agentmain` (no dynamic attach).
- The agent attaches once per JVM (#124). The bootstrap loader's
  copy of `ScopeTracerAgent` holds a once-flag, set by the first
  `premain` that starts; every later `-javaagent` of this version,
  under any name or path, reaches that copy (under the original name
  the JVM loads `Premain-Class` from it; under a renamed jar
  `BootstrapEntry` asks it before appending anything), finds the
  flag set, and prints one line, `[scope-tracer] WARN ignoring
  another -javaagent (arguments '<args>'): the agent is already
  attached, and the first one's arguments apply`, the arguments
  escaped and cut as in the argument warnings and the parenthesis
  left out when there are none. It instruments nothing, appends
  nothing, parses none of its arguments (no argument warnings, no
  second recording) and returns. The JVM appends every `-javaagent`
  jar's `Boot-Class-Path` before the first `premain`, so with the
  original name anywhere on the command line nothing is appended at
  run time. If the bootstrap copy cannot be asked, `BootstrapEntry`
  goes on as before. A 0.3.x or earlier jar has no flag: attached
  with this version, it is guarded only when the bootstrap loader's
  copy is this version's.
- `premain` never throws: an exception out of it aborts JVM startup.
  Each step (configuration, instrumentation, the auto-HTML listener,
  the agent's own recording) catches `Throwable`, logs one warning
  line and loses only what it would have added.
- A transformation of `StructuredTaskScope` or
  `StructuredTaskScopeImpl` that ByteBuddy cannot apply, when the
  class loads or is retransformed, gives one `[scope-tracer] WARN
  cannot instrument <class>, the trace will be incomplete: <reason>`
  line per class, at most once per JVM, also without `verbose`
  (`TransformFailureListener`, added beside the `verbose` listeners).
  It only prints. A scope class in which an advice matched no method
  with code (`no method matched <advice>`, several on one line), or a
  scope returned by `open` whose class is not
  `java.util.concurrent.StructuredTaskScopeImpl` (`StructuredTaskScope.open
  returned it, and the agent instruments only
  java.util.concurrent.StructuredTaskScopeImpl`), gives one `cannot
  instrument` line for that class, with the same prefix and the same
  once-per-class rule as the line above, also without `verbose`
  (#130); on `StructuredTaskScopeImpl` the advices include the
  `join()` exit (`join()`) and the `isCancelled()` the `close()` enter
  advice calls (`isCancelled()`, #250). The first is checked when ByteBuddy reports the
  transformation (`MatcherMissListener`), the second on the first
  `open` in the JVM (`FirstOpenCheck`); `premain` does no work for
  either, and one class never gets two `cannot instrument` lines.
  Not covered: a JDK change that every matcher still matches but that
  changes what the advice sees (`fork(Runnable)` no longer delegating
  to `fork(Callable)`, the constructor's third `String` no longer
  being the configured name), which only the agent ITs on that JDK
  catch (#55).
- A transformed scope class that the JVM would refuse is withheld
  (#131). ByteBuddy reports such a transformation as a success, and
  the JVM's `ClassFormatError` only came at the program's first
  `open` (#123's `Illegal exception table range`: an advice whose
  code ByteBuddy could not find left an empty `suppress` handler
  range in every advised method). `RejectedClassGuard`, a ByteBuddy
  `TransformerDecorator`, runs `ClassFileCheck` on the bytes ByteBuddy
  returns for `StructuredTaskScope` and `StructuredTaskScopeImpl` (no
  other class is checked) when the class loads or is retransformed.
  The check is HotSpot's own format rules for what an advice can
  break, read from the raw bytes with no class loading: `0 <
  code_length < 65536`, and for each exception table entry `start_pc
  < end_pc <= code_length` and `handler_pc < code_length`; bytes it
  cannot read to the end are malformed. When the transformed bytes
  fail and the original bytes pass, the transformer returns `null`,
  so the JVM keeps the class as it was, and the class gets one
  `cannot instrument <class>, the trace will be incomplete: the JVM
  would reject the transformed class: <problem> in method
  <name><descriptor>` line, with the same once-per-class rule (and
  state) as above, also without `verbose`. The program then runs as
  without the agent, and that class's events are lost as when
  ByteBuddy cannot transform it. When the original bytes fail too,
  or the check itself throws, the transformed bytes are passed on
  unchanged, so the check can never turn a working trace off. Not
  covered: a refusal for any other reason (another format rule, or
  the bytecode verifier, which the bootstrap loader skips by
  default). `java.lang.classfile.ClassFile.verify` was measured and
  not used: it passes #123's class, and it resolves types by loading
  classes, which gave a `ClassCircularityError` inside the
  transformation of `StructuredTaskScope$Joiner`.
- Every `[scope-tracer] WARN` line that names an exception ends in
  the same `<reason>`, built by one formatter in `AgentLog`: `Type:
  message`, then `; caused by Type: message` for each cause, at most
  four entries (the throwable and three causes) and then `; caused by
  ...`. `Type` is the simple class name, or the binary name when that
  is empty (an anonymous class). A `null` or blank message is left out
  with its `: `, and so is one that only repeats `cause.toString()`.
  Each type and message is escaped with the analyzer's rules (#136):
  one code point at a time, `\` becomes `\\`; tab, LF and CR become
  `\t`, `\n` and `\r`; any other ISO control character, and any code
  point whose type is format, unassigned, surrogate (unpaired), line or
  paragraph separator or private use, becomes `\u` and four lowercase
  hex digits, or `\u{...}` in lowercase hex above U+FFFF; everything
  else is kept, so every `\` in a line starts an escape and the
  original text can be recovered. Each is then cut at 1,000
  characters: the first code point whose escape would pass the bound
  is not written and `...` is appended, so an escape or a surrogate
  pair is never split and the part before `...` is never longer than
  1,000. The chain stops at a throwable already
  printed. Suppressed exceptions and stack traces are never printed,
  and `toString()` and `getLocalizedMessage()` of the throwable are
  never called, so a hostile throwable gives a shorter reason, never
  an exception. The paths in a WARN prefix are escaped by the same
  rules and never cut. A path in an `INFO` or `DEBUG` line (`recording
  to`, `HTML report written to`, `added <jar> to the bootstrap class
  path`, `ignoring ... on the class path`, `skipping auto-HTML: ... in
  <dest>`) is printed as it is, so it can be copied, unless it holds a
  code point those rules would escape other than `\`; then the whole
  path is escaped by the same rules (#135). The JVM gives no cause for a
  class the bootstrap loader cannot find (`NoClassDefFoundError`),
  so those lines have none.
- `premain` sets ByteBuddy's experimental property to `true`.
  The pinned ByteBuddy (`<bytebuddy.version>`) reads Java 27 class
  files without it; it is kept so a JDK newer than the ByteBuddy
  release is still instrumented rather than refused. In the fat-jar
  the property is relocated with ByteBuddy
  (`com.ionutbanu.scopetracer.shaded.net.bytebuddy.experimental`), so
  the application's own `net.bytebuddy.experimental` is untouched.
- The agent's type pool (`PreviewClassFileReader.POOL`, ByteBuddy's
  `PoolStrategy.Default.FAST` with its own class reader) reads a class
  file whose minor version is `0xFFFF` as minor 0, on a copy of the
  bytes, to describe it; every other version reaches ByteBuddy's ASM
  reader unchanged. It is never used for the class being transformed,
  which the `ByteBuddy` instance reads and writes with its own
  version, so the JVM never receives a class file whose version the
  agent changed. Why: on JDK 28 with `--enable-preview` the JVM serves
  the `java.base/META-INF/preview` variants of JDK classes, such as
  `java.time.Duration` (a parameter of
  `StructuredTaskScopeImpl.scheduleTimeout`), as 72.65535, and ASM
  rejects that on purpose until it supports value classes (ASM !473).
  The experimental property above does not help, because ByteBuddy
  compares the minor version as a signed `short`, so 72.65535 reads as
  older than its latest version and is never patched (#176).
- Three matcher chains: every public static
  `StructuredTaskScope.open` overload (`ScopeOpenAdvice`); the private
  3-arg constructor of `StructuredTaskScopeImpl`
  (`ScopeConstructorAdvice`, captures `Configuration.withName()` into
  a `ThreadLocal`, and replaces the joiner argument with a forwarding
  joiner, whose handler, which keeps the application's joiner, is
  left in a second `ThreadLocal`); and
  `fork(Callable)` and `close()` on both.
  `fork(Callable)` is matched by parameter type to avoid
  `fork(Runnable)`.
- `ScopeCancelled` (#65), by the same rule as core. The forwarding
  joiner is a `java.lang.reflect.Proxy` over `StructuredTaskScope.Joiner`,
  looked up by name at run time, whose `InvocationHandler`
  (`CancelRecordingJoiner`) forwards every call to the application's
  joiner, unwraps `InvocationTargetException` so the joiner's own
  exception reaches the JDK as the same object, and emits on the first
  `true` from `onFork` or `onComplete`. It is not a class implementing
  `Joiner`: `Joiner` is a preview API, javac stamps a class naming one
  with the preview minor version (0xFFFF) of the compiling JDK, and such
  a class built on 27 cannot be loaded on 28, where the advice would
  swallow the error on every scope open and the event would be lost. No
  agent class is preview-stamped (`AgentClassFilesTest`); the advice
  classes take the joiner as `Object`. `ScopeOpenAdvice` binds the
  handler to the scope's state once the filter and the sampler accept
  the scope, and an unbound one emits nothing, so a dropped scope stays
  without events. `ScopeOpenAdvice` also names the handler's
  application joiner for `ScopeOpened.joiner` (#156), after the filter
  and the sampler accept the scope, so a dropped scope is not named;
  with no pending handler (the constructor advice did not run) the
  field is `null`. The naming is the agent's own copy of core's
  `JoinerNames` (`agent.util.JoinerNames`), which names no preview API:
  it finds `Joiner` with `Class.forName` and takes the joiner as
  `Object`. `ProducerJoinerIT` runs one program under the agent, under
  `TracedScope` and plain, and requires the same `joiner` per scope
  name and the same `join()` outcomes. `ProducerCancelIT` runs one program under the agent,
  under `TracedScope` and plain, and requires the same
  `ScopeCancelled` per scope name and the same joiner calls and
  results.
- `ScopeCancelled` with `cause` `owner-interrupted` or `close` (#250),
  by the same rule as core, from two more points of
  `StructuredTaskScopeImpl`: `JoinAdvice` on `join()` exit records, on
  the owner thread only, what the `join()` did, in the agent's own copy
  of core's `JoinRecord` (the exception type is checked with
  `instanceof`, which names no preview API); a
  `close()` enter advice in `ScopeCloseAdvice` calls `CloseCancel`,
  which emits when the scope is traced and bound, the call is on the
  owner thread, the join outcome gives a cause, the JDK's
  `isCancelled()` (found once by name with reflection on
  `StructuredTaskScope`, never named in agent code) returns `false`,
  and the scope's once-guard in `ScopeState`, shared with the joiner's
  handler, is still free. The `close()` exit advice acts only on the
  owner thread, so a `close()` the JDK refuses from another thread
  leaves the scope's state in place. It writes the record's three
  values on `ScopeClosed` (#399); that the JDK called `result()` or
  `timeout()` comes from the joiner's handler, so `joinTimedOut` is
  `false` when the constructor advice did not run. `ProducerJoinOutcomeIT`
  runs one program under the agent, under `TracedScope` and plain, and
  requires the same three values per scope from both producers and the
  same results, exceptions and threads in all three. When `join()` or
  `isCancelled()` is not found on the running JDK, the scope is still traced, no
  `owner-interrupted` or `close` event is emitted, `joinOutcome` is
  `null` when it was `join()`, never `not-called`, and the matcher-miss
  warning (#130) names `join()` or `isCancelled()`.
- `ScopeOpened.timeoutNanos` and `ScopeCancelled` with cause `timeout`
  (#66), from two more private methods of `StructuredTaskScopeImpl`
  (matchers in `MatcherMissListener`, which names them in the
  matcher-miss warning, #130): an enter advice on `scheduleTimeout
  (Duration)` keeps the duration in a thread-local (`TimeoutCause`),
  keyed by the scope, which `ScopeOpenAdvice` takes at `open`'s exit
  (`0` when there was none); an enter advice on the synthetic timer
  callback `lambda$scheduleTimeout$N()` commits the event on the
  timer's thread when the scope is not yet cancelled, through the
  scope's once-guard. A scope found cancelled right after `ScopeOpened`
  was committed (a zero or negative timeout) gets its event there, on
  the owner thread. ByteBuddy does not offer synthetic methods to an
  advice by default, so the agent's `ByteBuddy` instance un-ignores
  exactly that callback. The fields `timeoutExpired` and `cancelled`
  are not read: ByteBuddy's field advice has no optional form, so a JDK
  without one would not be transformed at all. `ProducerTimeoutIT`
  runs the measurement's rows under the agent, under `TracedScope` and
  plain, and requires the agent's event at or before the first
  `TaskCancelled`, `timeoutNanos` `0` and no timeout cause from
  `TracedScope`, and nothing from the plain run.
  `ProducerCloseCauseIT` runs rows (a) to (d) of #250 and its extra
  cases 20 times each under the agent, under `TracedScope` and plain,
  and checks every event against the program's own `isCancelled()`
  before and after `close()`. `ProducerCloseIT` (#89) runs one
  program under the same three: a non-owner `close()` before and
  after the owner's, on a scope whose task only the owner's close
  ends, so a refused close that stopped the owner's leaves the JVM
  unable to exit; every `close()` must return or throw as plain, and
  each scope must record one `ScopeClosed`, on the owner thread.
- One `open` call is one decision and at most one `ScopeOpened`.
  `open()`, `open(Joiner)` and `open(UnaryOperator)` call
  `open(Joiner, UnaryOperator)`, so the same scope leaves two advised
  frames.
  `ScopeOpenAdvice` claims the returned instance in
  `AgentState.OPENED_SCOPES` (weak, by identity) on the first exit,
  which filters, names and emits; every later exit for that
  instance returns at once. Which overloads exist and which one the
  JDK delegates to does not matter.
- `TracingCallable<T>` wraps the user's callable and emits completion
  events, as core's fork wrapper does (see "Core"). It holds the scope
  as `Object` and reads `isCancelled()` through a `MethodHandle` looked
  up by name (`ScopeCancellation`), since the agent names no preview
  API; when it cannot be read, an `InterruptedException` counts as
  cancelled.
- `ForkAdvice` begins the `TaskForked` on enter and commits it on exit
  only when `fork()` returned; on a throwing exit it gives the
  `taskId` back (`ScopeState.releaseTaskId`).
- `ForkAdvice` stamps `taskName` and the three `callSite*` fields by
  the same rule as core's `TaskNameDeriver`, from one stack walk in
  the agent's own `TaskNameDeriver` (skipping the JDK scope machinery,
  ByteBuddy and itself). The two derivers are separate copies;
  `ProducerCallSiteIT` runs one program under each producer and
  requires equal fields.
- `ScopeNameDeriver` names unnamed scopes `SimpleClassName#methodName`
  via `StackWalker`, skipping only `java.util.concurrent.StructuredTaskScope*`,
  `net.bytebuddy.*`, the agent's relocated ByteBuddy and itself -
  user code may live in the agent's own package.
- Logging goes through `AgentLog` (stderr, `[scope-tracer]` prefix),
  never SLF4J: unrelocated SLF4J or a binding on the bootstrap path
  would take the place of the host application's logging.
- Combining the agent with `TracedScope` emits every event twice.

Agent arguments, parsed by `AgentConfig`:

| Argument | Effect |
| --- | --- |
| `record` / `record=<path>` | start the agent's own recording (below); `record=true` is `record`, `record=false` is as if absent; no effect in a JDK tool (below) |
| `maxsize=<size>` | cap of the agent's own recording, JFR's syntax (`250MB`, `512k`, `1g`, bare number = bytes); default 250 MB; zero or invalid warns and keeps the default |
| `maxage=<duration>` | age cap of the agent's own recording, JFR's syntax with a required unit (`ns us ms s m h d`); default none; zero or invalid warns and keeps the default |
| `html` / `html=false` | `html=false`: no auto-HTML on `JFR.stop` or at exit |
| `verbose` / `verbose=false` | print each instrumented class (the ByteBuddy listing) and why an auto-HTML report was skipped (`skipping auto-HTML: ...`); `verbose=false` turns all of it off, beating `-Dscopetracer.agent.verbose=true` |
| `output.dir=<path>` | write auto-HTML here (created if missing) |
| `output.suffix=<ext>` | replaces `.jfr` (default `.html`) |
| `min.scopes=<N>` | skip auto-HTML below N scopes |
| `include.name=` / `exclude.name=<glob>` | filter by scope name |
| `include.package=` / `exclude.package=<glob>` | filter by opening class's package |
| `sample.rate=<0.0-1.0>` | keep this fraction of surviving scopes |

A mistyped or meaningless argument is never silent. Keys are exact
and case-sensitive; an unknown key (`recrod`, `RECORD`) or a token
with a value and no key (`=x`) gives one `[scope-tracer] WARN` line
(the unknown-key line lists the known keys, from one list that the
parser's `switch` also uses) and is ignored; the other arguments
still apply. `record`, `html` and `verbose` take `true` or `false`
ignoring case, and the bare key (or an empty value) means `true`;
`record=false` records nothing of the agent's own and prints nothing;
a file really called `true` or `false` is `record=./true`. Any other
value for `html` or `verbose` warns and keeps the default (report on,
verbose as `-Dscopetracer.agent.verbose` says). A key that needs a
value (`output.dir`, `output.suffix`, `min.scopes`, `sample.rate`, the
four globs) given none warns and keeps the default; `record=` stays
`record`. `min.scopes` below 1 and `sample.rate` outside 0.0-1.0 warn
and are clamped; `sample.rate=NaN` is malformed and keeps 1.0 (it
would otherwise drop every scope). An argument value is escaped (a `\`
shows as `\\`) and cut to 100 characters, so a warning is always one
line; each type and message of a reason is cut at 1,000 (see the
`<reason>` bullet above). A key given twice keeps the last value,
except `include.package` and `exclude.package`, which accumulate: the
globs given are a union (#152).
Parsing never throws, and runs only in the bootstrap copy of the
agent, so each warning appears once, also under a renamed jar.

Filtering happens at scope open. A filtered scope emits no events at
all, for its whole lifetime. Exclude beats include; sampling runs
last. Globs support `*`, `**`, `?` and are not segment-aware: `*` and
`**` match any characters, dots included, and the whole name must
match. `com.acme.checkout*` matches `com.acme.checkout`, its
sub-packages and a sibling such as `com.acme.checkoutx`;
`com.acme.**` matches everything under `com.acme.` and not `com.acme`
itself; a literal matches one package. "This package and below" is
two globs, `include.package=com.acme.checkout,include.package=com.acme.checkout.**`.

**Auto-HTML.** A `FlightRecorderListener` writes an HTML report next
to any recording that has a destination the moment it stops: on
`jcmd JFR.stop` or `Recording.stop()`, and when the JVM exits for a
`dumponexit` recording (`-XX:StartFlightRecording=...,dumponexit=true`,
with or without `filename=`, and the agent's own recording). At exit
JFR calls the listener from its shutdown hook, after the dump; the
agent sees that the JVM is shutting down (`addShutdownHook` refuses)
and writes the report on that thread, so exit waits for it - about
3 s for 10,000 scopes. Otherwise it writes on a thread of its own, and
a shutdown hook of the agent's joins every such write still running, so
a program that exits right after a `JFR.stop` still gets its report. A
recording without scope-tracer events, or with fewer than
`min.scopes`, gets no report. The report goes to a temporary file in
the target directory and is moved into place, so a JVM halted
mid-write leaves no partial `.html`, only its hidden `.<name>.html.<hex>.tmp`, which the next report
written to that directory deletes once it is over an hour old; every failure is one
`[scope-tracer]` warning line. `kill -9` and `Runtime.halt` run no
shutdown hooks and get no report.

*Known limitation (#118).* On JDK 27.0.1.1, a JVM that exits while many
virtual threads still commit events (between about a quarter and a half of the runs in the stress
test with 64) can leave a `.jfr` in which one event keeps a size of 0, and the JDK's
reader then fails with `Event can't have zero size`, `Unknown string
encoding` or a read past the end of the file. It was
seen only with the agent attached and correlates with event strings
longer than 16 characters (JFR's string pool); the root cause in JFR is
not established and no agent-free reproduction was found. The agent logs one `auto-HTML generation failed ...` warning with that error and writes no `.html`; the analyzer CLI prints `analyzer: I/O
error: <that error>` and exits 3. The exit code of the
program and its exit are unaffected. See `_docs/decisions.md`
(2026-12-08).

**The agent's own recording.** `record` makes `premain` start a JFR
recording (`AgentRecording`), so `-javaagent:...=record` alone leaves
a `.jfr` and its report at exit. The recording is started during
`premain`, beside the instrumentation (#169): a thread named
`scope-tracer-record-start` starts it while the `premain` thread
installs ByteBuddy, and `premain` returns only when both are done, so
the recording runs and the thread is gone before `main`. That thread
does nothing else; without `record`, and in a JDK tool, there is none,
and when it cannot be started the `premain` thread starts the
recording after the instrumentation. The auto-HTML listener is
registered before it. What it has to say (`recording to ...`, or the
one warning) is printed by the `premain` thread, last. The recording
is named `scope-tracer`, enables only the scope-tracer events (the
permitted subclasses of `TracedScopeEvent`, seven since #65) with
their own defaults, has `dumponexit`, is on disk and capped at
`maxsize` (default 250 MB, JFR's own default for
`-XX:StartFlightRecording`; the `maxsize=<size>` argument changes it)
and, with `maxage=<duration>`, at that age (default none). JFR drops
the oldest data past either cap, and applies whichever is reached
first. A zero, negative, malformed or overflowing value (`maxsize=0`
is JFR's "unlimited", which the agent does not offer) warns once and
keeps the default. Without `record` the two have nothing to apply to:
one warning, no other effect, and any recording of the user's own
keeps its own limits (#112). The destination is
`scope-tracer-<pid>-<yyyy_MM_dd_HH_mm_ss>.jfr` in `user.dir` for
`record` and `record=`; the same name inside `<path>` when it is an
existing directory; otherwise `<path>` itself, its parents created and
an existing file replaced. The default name is claimed by creating the
file, adding `-1`, `-2`, ... when it exists, so it never replaces one.
Both absolute paths are printed on stderr (`recording to ...` at
startup, `HTML report written to ...` at exit). A location that cannot
be written, or a value that is not a path, gives one warning and no
recording; instrumentation is unaffected. The agent cannot tell at
`premain` whether `-XX:StartFlightRecording` was also given (no
recording exists yet), so both together give two recordings, which
share JFR's buffers: each file holds the other's events too.

A JDK tool that inherits `JAVA_TOOL_OPTIONS` starts no recording of
the agent's (#365): when the system property `jdk.module.main` is set
and starts with `jdk.` or `java.` (`jcmd`, `jps`, `jfr`, `javac`,
`keytool`, `jshell` itself and the others), `premain` creates no file
or directory and prints one `[scope-tracer]` line saying that nothing
is recorded and naming the module. A tool would otherwise empty the
`record=<file>` of a service at its startup. No other signal is used,
and nothing else changes in that JVM: instrumentation, filters,
auto-HTML and a recording of the user's own are as before. The
property is unset for `java -cp`, `java -jar`, a source file and the
JVM in which `jshell` runs snippets, and a user's own module has its
own name, so those record. `jshell --execution local` runs snippets in
the tool's JVM, so `record` does not record them. Another ordinary JVM
using the same `record=<file>` still replaces it (#369).

**Known JDK limitation (reported to OpenJDK; no bug ID yet).** On JDK 26 and later, a JVM
that gets SIGTERM during the first ~200 ms of the
agent's `premain` can hang until `kill -9`: the JVM's exit path waits
in `JvmtiExport::post_vm_death` for a JVMTI callback (`premain`) that
is itself waiting for a handshake the exiting thread must take part
in. Any agent that loads many classes in `premain` triggers it. Measured
on Temurin 27.0.1 and 26 (hangs) and Azul Zulu 21 (a JDK-only reproducer
does not hang; the agent itself needs JDK 27). SIGINT and SIGHUP were
not measured.
`premain` does not defend against it, and the agent's instrumentation
and timing are unchanged. A signal after `premain` has returned exits
normally, with and without `record`. `AgentStartupSignalIT` pins this
with a control child that has no scope-tracer code (see decisions,
2026-11-20).

### Plugin

The plugin supports IntelliJ IDEA 2026.3 and later: `since-build`
263 and no `until-build` (see decisions, 2026-11-24). 2026.3 is the
first release that both runs on a JBR the plugin targets and whose
Java plugin knows language level 27, without which the IDE cannot
import a `release 27` project. It is built against `platformVersion`
2026.3 with the IntelliJ Platform Gradle Plugin 2.20.1, and both
Gradle modules compile with `--release 25` (class-file major 69) on a
JDK 27 toolchain, because 2026.3's own jars are Java 25 class files;
Gradle itself runs on JDK 21. `verifyPlugin` checks 2026.3 and the
newest IntelliJ IDEA build from 263 on, EAP included.
The build fails on any class in the plugin jar or `model.jar` above
the class-file major of the lowest supported IDE's JBR
(`pluginMaxClassJava`, 25 for 2026.3, major 69; `checkClassFileVersions`,
run by `check` and `buildPlugin`); nested jars such as the analyzer
are not scanned.
The build also checks the Java sources of both Gradle modules with
Spotless (`spotlessCheck`, run by `check`), with the same steps and
the same google-java-format version as the Maven modules, the version
read from `google.java.format.version` in the parent POM;
`./gradlew spotlessApply` fixes a violation.

The IDE runs on JBR 25 (2026.3 bundles 25.0.4.1) and cannot load
classes compiled with `--release 27` (class-file major version 71),
which JBR 25 rejects. So the plugin never loads analyzer classes:
it bundles the analyzer's `-executable` jar as a resource
(`copyAnalyzerJar` reads it from `../scope-tracer-analyzer/target/`),
runs it as a subprocess on a JDK 27 or newer with `--format=json`,
and parses the JSON with its own `:model` module.
For the timeline it runs the same jar a second time, after the JSON
run, with the default output, so the HTML it shows is byte for byte
what the CLI writes; it never reads the JSON embedded in the HTML.
Both runs use the same JDK. Neither action asks
for a path. The JDK is chosen (`AnalyzerJdkChooser` in `:model`)
inside the analysis's background task, never on the EDT, first usable
one wins: the JDK chosen explicitly on Settings → Tools → Scope Tracer
(an `applicationConfigurable`; the chosen `java` is saved as
`scopeTracer.jdk27JavaPath`, so a path 0.6.0 saved there is an
explicit choice, and "Automatic", the default, is that key's
absence); for "Run with Scope Tracer", the JDK the traced run itself
used (`JavaParameters.getJdk()`, read in the patcher and carried to
the analysis when the run ends, so nothing is looked up before the
run starts); the project SDK; then the registered JDKs, highest major
version first, then the newest full version, then by name, as
IntelliJ stored them. A candidate is usable when its home exists, its
`java` is executable and `java -version` (`AnalyzerJdk`, the bounded
probe) says 27 or newer; the probe's version decides, not the one
IntelliJ stored, and anything else is skipped and the next tried.
Candidates are probed lazily, in order. An explicit choice that is not
usable falls back to the automatic order with a warning naming it,
why it was skipped, and a "Configure…" link to the settings page; when
nothing is usable the analysis does not start, and an error says the
analyzer needs JDK 27 or newer, lists each candidate tried with its
reason, links to the settings page and offers "Download JDK…" (below).
The page offers "Automatic",
showing which JDK it would use and what it skipped, a registered JDK
27+, or a JDK home or `java` from disk; Apply checks the choice with
`java -version` under a modal progress and refuses one older than 27,
or a path with no `java`, keeping the previous setting. The plugin does
not scan the disk for unregistered JDKs.

"Download JDK…" (#186, `AnalyzerJdkDownload`) is in that error, and on
the settings page when "Automatic" finds no usable JDK; neither is
shown when the IDE has no `SdkDownload` extension for Java SDKs (the
registry key `jdk.downloader` off). Only a click on it fetches or
downloads anything. It opens the IDE's own dialog (vendor, version,
location), which cannot be limited to 27+; a version below 27 is
refused after the dialog's OK, before any download, with a notification
that offers the dialog again. The download is a cancellable background
task, one at a time in the whole IDE; then the JDK is added to the IDE's
SDK table, where the automatic choice finds it. The project SDK, the run
configurations and the saved setting are not changed, and nothing is
rerun: the notification says to run the action again. A failed download
registers nothing and gives one error with the platform's message and
"Download JDK…"; a cancel registers nothing and shows nothing. Closing
the project a download was started from cancels it, which the plugin does
itself: the platform leaves a background task running when its project
closes. An open settings page shows a JDK registered by any download,
keeping what the user has selected or typed. A list that cannot be
fetched is the platform's own error dialog.

Every subprocess the plugin starts (the analyzer, `java -version`)
goes through `BoundedProcess` in `:model`: stdout and stderr go to
files or are discarded, so the child never blocks on a pipe, and the
call ends when the child exits, when its timeout passes (10 minutes
for the analyzer, `AnalyzerInvocation.TIMEOUT`, until #92; 30 s for
`java -version`) or when the background task is cancelled (which is
also what closing the project does), killing and reaping the child
first and deleting its temp files; a cancel is not reported as a
failure. A failure to delete a temp file never replaces how the call
ended (a cancel, a timeout or an exit stays what it was; an exception
already propagating gets it as a suppressed exception). An analyzer
that exits 0 but writes no usable JSON (empty, `null`, no `scopes`)
is a failed analysis saying so, not an empty trace.

- `:model` - plain Java (`--release 25`), no IntelliJ dependency, so
  its tests run as ordinary JUnit. Gson is `compileOnly` (the IDE ships it).
- The root module has no tests; the IntelliJ Gradle plugin's test
  instrumentation needs a sandbox.
- Features: Tools → "Open .jfr Recording (Scope Tracer)…", a "Scope
  Tracer" tool window with three views of the recording (#62, #445):
  "Timeline", shown first, is the analyzer's HTML report in a
  `JBCefBrowser`, loaded from a temp file's `file:` URL and allowed to
  navigate only within that file (links to `#run-N`, `#scope-N` and so on;
  `ReportNavigation` decides), "What to Look At" lists what went
  differently (below), and "Tasks" is the task table. The "Tasks"
  Thread column, for a task and for a scope's owner thread, follows
  the report's rule: the thread name when not blank, else
  `vt-<id>` when the id is above 0, else `<unknown>` (a task with no
  completion event); `PluginTaskRecord.displayThread()`,
  `PluginScopeRecord.displayOwnerThread()`, #203, #243. A cancelled
  scope shows `cancelled +<ms>ms` (from its open) in its row's Outcome
  column, followed by its cause's text in parentheses for
  `owner-interrupted`, `close` and `timeout` (`cancelled +12ms (close() before
  join())`, `(timed out)`, the report's texts, #250, #66; `joiner` and an unknown value add
  nothing), and each task running at the cancellation
  (forked at or before it, completed strictly after it) has ` · `
  and `stopped`, `returned` or `threw +<ms>ms after cancel` after its
  outcome (`AfterCancel` in `:model`, from the scope's `cancelTime`,
  which `TraceModelJsonParser` maps onto `PluginScopeRecord`, `null`
  for a JSON without the key, its `timeoutNanos` (#66), a nullable number mapped by name onto `PluginScopeRecord`, `null` for a JSON without the key, its `joinOutcome`, `joinExceptionType` and `joinTimedOut` (#399) likewise, shown nowhere, and its `cancelCause`, mapped by name,
  `joiner` for a scope with a `cancelTime` and no `cancelCause`, JSON
  from an analyzer older than the key; milliseconds as
  `Duration.toMillis()`, #65). A task running longer than
  `AfterCancel.SLOW_THRESHOLD` (100 ms) after the cancellation has
  ` (slow)` at the end of that text (#251), and a task with no
  completion in a scope with no `closeTime` has `still running at
  least +<ms>ms after cancel`, the time to the JSON's top-level
  `recordingEnd` (`PluginTraceModel.recordingEnd`, `null` for a JSON
  without the key, which gives such a task no text); the plugin has
  no setting for the threshold. A scope row's "Scope / Task" cell is `<name> · <joiner>`, or
  the name alone when the JSON's `joiner` is `null` or absent
  (`PluginScopeRecord.rowText()`, #156); the joiner never starts the
  cell. "Timeline" gets the marker through the HTML. Above the
  "Tasks" table a wrapping label says what the recording lacks
  (`RecordingNotice.text` in `:model`, from the JSON's `missing`,
  which `TraceModelJsonParser` maps onto `PluginMissingEvents`, `null`
  for a JSON without the key): "Events are missing from this
  recording (...)." with each non-zero missing count, then "Some
  scopes had not finished when the recording ended (...).", each only
  when its tier has something, followed by a "JFR buffer tuning" link
  that opens the buffer-tuning section in the browser (#68). It is
  hidden when there is nothing to say and replaced with every
  recording shown, in the main content and the per-JVM tabs alike;
  "Timeline" shows the report's own notice. When the JSON's
  `repeatedScopes` has a group, "Tasks" shows a "Repeated scopes"
  block below that label and above the task table, in a vertical
  splitter with the task table under it (#263): the heading, the
  report's sentence about what the numbers describe, word for word,
  and a table with the columns `Scope / Task`, `Runs`, `Success`,
  `Failed`, `Cancelled`, `Unfinished`, `p50`, `p95`, `p99`, `Max`,
  `Critical Path`. Each group is a row (key, instances, success,
  `failed (x%)`, `cancelled (x%)`, incomplete, its duration
  percentiles, `y of N`, with the tooltip `duration over n closed; y
  of N instances have a critical path`), followed by one row per task
  in JSON order (four spaces and its label, runs, succeeded runs,
  failed, cancelled, unfinished, its percentiles, `x of y (p%)` or
  `—` when the group's `withCriticalPath` is 0). Durations read as the
  report writes them (`HtmlRenderer.formatDuration`'s rules, a `null`
  percentile `—`), percentages with one decimal, `Locale.ROOT`
  (`RepeatedScopesTable` in `:model`, from `PluginRepeatedScope`,
  which `TraceModelJsonParser` maps, `null` for a JSON without the
  key). The plugin computes no statistic: the only arithmetic is
  those percentages. The JSON's `kinds` and `slowCancelNanos` (#393)
  are parsed into `PluginTraceModel.kinds` (`PluginKind`, `PluginShare`,
  `PluginShapeScope`, `PluginShapeTask`, and one `PluginFinding` record
  per finding `type`) and `slowCancelNanos`, both `null` for a JSON
  without the keys; an unknown `type` fails the parse. "What to Look
  At" shows them (below). The repeated-scopes table is not editable or sortable, a
  double-click on a task row with a `callSite` goes to it as one on
  the task table does (#274), a double-click on any other row does
  nothing, and its cells disable Swing's
  HTML. With no group, or no key, "Tasks" is the task table alone,
  as before; the block is replaced with every recording shown, in the
  main content and the per-JVM tabs alike. A
  toolbar button "Open in Browser" opens the same file in the system
  browser. JCEF is the bundled plugin "Web Browser (JCEF)"
  (`com.intellij.modules.jcef`), an optional dependency; when it is
  absent or `JBCefApp.isSupported()` is false (checked before any JCEF
  object is made) there is no "Timeline": "What to Look At", shown first,
  "Tasks" and "Open in Browser" are, with a notice once per IDE session. Both runs happen in the one background
  task, each with the analyzer timeout and cancellation; a failed JSON
  run is one error and replaces nothing, a failed HTML run shows the
  recording in the other two views, says so in "Timeline" and is one error (`ReportAnalysis`
  and `ReportViews` in `:model`). A trace with no scopes also raises
  one information notice (#246), chosen in `:model` (`ScopeContent`)
  as the CLI chooses between its two warnings (§3 "Analyzer"): when
  `missing.eventsWithoutOpen` is greater than 0, "The recording holds
  scope-tracer events but no ScopeOpened event, so no scopes can be
  shown. Their scopes were opened before the recording started, or JFR
  dropped the events."; otherwise, a JSON without `missing` included,
  "The recording contains no StructuredTaskScope activity." A trace
  with a scope raises neither, unplaced events or not: the "Tasks"
  notice (#68) covers those. Several recordings of one run with no
  scope among them raise one notice for the run, from the parsed ones
  only (a failed analysis is its own error): when at least one has
  unplaced events, "No scopes can be shown from the analyzed
  recordings of this run. At least one holds scope-tracer events but no
  ScopeOpened event: their scopes were opened before the recording
  started, or JFR dropped the events."; otherwise the "no activity"
  one. The temp HTML file is deleted when
  the next recording replaces it and when the project closes
  (`ShownReport`), and a temp recording of "Run with Scope Tracer" only
  after both runs (a tab of its own is disposed with its file when
  closed). The embedded report follows the IDE's UI theme
  (#191): once a page has loaded and whenever the theme changes
  (`LafManagerListener`), `TimelineView` runs the one line from
  `ReportTheme.script` that sets `data-theme` to `dark` or `light` on
  `<html>` (from `JBColor.isBright()`, never removing the attribute;
  the attribute name and its two values are the whole contract with the
  report, the plugin carries no colours) and sets the browser's page
  background to the IDE's. The file is never rewritten, so "Open in
  Browser" follows the OS, not the IDE. A scripting failure is logged
  at WARN only. A single click on a task in "Timeline" (its box in the
  diagram, its row on the clock or its table row, or Enter or Space on a
  box or clock row, in the run view and in a run opened from the
  overview) goes to its `fork` call site, exactly as double-clicking
  its row in "Tasks" does (#190): in the same `onLoadEnd`,
  `TimelineView` runs `TaskClick.script`, which installs a click
  handler on the page that sends the element's
  `"<scopeId>:<taskId>"` through a `JBCefJSQuery` (made with the
  browser, disposed with its client). The file on disk carries no
  bridge code, so "Open in Browser" is unaffected. A click inside a
  link, a button, a form control, a block's or group's heading or a
  failed task's stack trace, a click that ends a text selection, and a
  click on anything without both attributes (a scope, the axis, a step
  or its number, the strip of runs, anything of the overview outside a
  run) are left to the
  page, whose own script still answers a click that was sent; the
  second click of a double click (`detail > 1`) is ignored, so it
  navigates once. A click that
  arrives after its tab or the project closed does nothing.
  `TaskClick.parse` accepts only two non-negative `long`s in ASCII
  digits; anything else is ignored and logged at INFO. On the EDT the
  panel looks the pair up in its own recording (`TaskCallSites`, from
  the parsed JSON and `CallSiteParser.forTask`, so each JVM tab uses
  its own model and a stale click for unknown ids does nothing but log
  at INFO) and hands the call site to the table's
  `TaskSourceNavigator`, the chooser anchored on the browser. A task
  with neither a structured call site nor a parseable `taskName`
  shows one information notification, "Task #N (name) has no call
  site to go to."; the table's double-click on such a row stays
  silent. A bridge failure is logged at WARN and loses the click only.
  The task table
  has click-to-source on call sites via Java PSI
  (a structured `callSite` is exact: its binary class name is looked
  up with `JavaPsiFacade.findClass`, a nested class exactly, an
  anonymous or local class as its enclosing named class, with no
  chooser; a recording without the fields falls back to parsing
  `taskName` and a short-name lookup with a chooser),
  and Tools → "Run with Scope Tracer", which runs the selected Java
  Application or JUnit run configuration (a class, a method, a
  package, a directory or a pattern; #64), or a Gradle one (#193,
  below), with the bundled agent jar
  (with `html=false`: the plugin renders the trace itself),
  `--enable-preview` and a JFR recording added to its VM options
  (`TracedLaunch` decides which, and refuses for JDK < 27, an
  already-attached agent or an existing `-XX:StartFlightRecording`;
  one a Maven project's surefire `argLine` adds is expected to be
  refused too, since 2026.3's bytecode applies the JUnit patchers
  before the program patcher, but that is not yet verified in an
  IDE), then opens the run's
  recordings when it ends. The same item, "Run '<name>' with Scope
  Tracer", is in the run gutter icon's menu (`RunLineMarkerExtraActions`)
  and the editor's and project view's context menu
  (`RunContextGroupInner`, after Run and Debug) on a test class,
  method, package or directory. It is a `BaseRunConfigurationAction`
  restricted to the configurations a `tracedConfigurationKind` offers
  for tests (`JUnitConfiguration`, `TestNGConfiguration` (#195), and a `GradleRunConfiguration`
  Gradle's test producers made, "run as test"), so it offers exactly what the
  context's Run offers (an existing configuration, or a temporary one
  created as Run creates it, with Run's chooser when there are
  several) and is not shown on a plain `main` class or where nothing
  can be run; it takes the configuration from the context
  (`ConfigurationContext`), the Tools entry the selected one, and both
  ask `RunActionState`. The action is in `plugin.xml` and names no
  JUnit, TestNG or Gradle class. The JUnit code is in an optional config file
  (`scope-tracer-junit.xml`, depending on the bundled plugin `JUnit`)
  and registers JUnit through the plugin's own
  `tracedConfigurationKind` extension point, so the plugin loads
  without it; the TestNG code likewise (`scope-tracer-testng.xml`,
  depending on the bundled plugin `TestNG-J`); the Gradle code likewise (`scope-tracer-gradle.xml`,
  depending on the bundled plugin `com.intellij.gradle`). A Gradle
  run configuration (any task list; in 2026.3 the test gutter of a
  project whose "Run tests using" is Gradle makes one, and no JUnit
  configuration is handed to Gradle) is run through Gradle, unchanged,
  and traced by an init script (#193): the starter puts the request's
  id in the configuration's user data (`TracedRuns.REQUEST_ID`,
  removed when the request is released), IntelliJ copies it into the
  `GradleExecutionSettings` of the launch, and the plugin's
  `org.jetbrains.plugins.gradle.taskManager` extension
  (`GradleTaskManagerExtension.configureTasks`, in the IDE's JVM)
  finds the request by it, asks the lifecycle once (as the patcher
  does; a Debug, Coverage or Profile launch of the same configuration
  started before the traced launch's `configureTasks` is not told
  apart and would take the request), extracts the agent and adds the
  script
  (`GradleTracing`, a `:model` resource with the run's values filled
  in) with `addInitScript`. The script is written to
  `<recording directory>/gradle/` and deleted with it, never put in the
  project, `~/.gradle/init.d` or `GRADLE_USER_HOME`. The id reaches
  `configureTasks` only while the registry key
  `GRADLE.system.in.process` is true (the default in 2026.3): with it
  off, the run is not traced and nothing says so. Once the script has
  been handed to Gradle, a new click for the same configuration
  replaces the request but does not delete its directory or agent
  jar, which the running build still reads: they are deleted when
  that run ends or fails to start, or when the project closes
  (`TracedRunLifecycle.abandon`). It touches
  `Test` tasks only and creates none: each gets `upToDateWhen` false
  and `doNotCacheIf`, so a traced run always runs its tests and its
  result is never loaded from or stored in the build cache, and a
  `doFirst` action that, at execution time, reads the task's own
  `javaLauncher` (the IDE does not know the test JVM's JDK) and leaves
  the task untraced when that JDK is older than 27, cannot be
  determined, or the task's `executable` is another `java`, or when
  its `allJvmArgs` already attach the scope-tracer agent or start a JFR
  recording; otherwise it adds `TracedLaunch`'s agent and recording
  arguments, and `--enable-preview` unless present. The arguments are
  added in a task action, so they are not task inputs. A task left
  untraced is named with the reason in the build output and in
  `<recording directory>/gradle/untraced-tasks.txt`, which the plugin
  shows as one warning when the run ends. Nothing in the script fails
  the build: each step catches everything and leaves the task as it
  was. Every test JVM writes its own `%p` recording, shown as below;
  the Gradle daemon is not traced. Checked against Gradle 9.6.1 with
  JDK 27 and JDK 21 toolchains, with `maxParallelForks`, `forkEvery`,
  a failing test and `--configuration-cache` (each traced run's script
  differs, so the configuration cache entry is recomputed); not yet in
  an IDE. A traced task is run again by the next untraced build, once.
  Gradle application runs (`JavaExec`) are #231, Maven `mvn test`
  configurations #194, TestNG #195. A run IntelliJ hands to Gradle
  or Maven (an application in a Gradle project by default, with
  "Delegate IDE build/run actions to Maven" on in a Maven one) is not
  traced and is never patched: the build
  tool's provider makes its own `JavaParameters`, so the program
  patcher is not asked (read from the 2026.3 jars; not yet observed
  in an IDE). `TracedRunLifecycle.delegatedLaunchSeen` takes a Run
  launch of another run profile, seen before the configuration's own
  launch and before the patcher, as that case (`DelegatedTool` names
  the tool from the profile's class names, loading none of them),
  releases the request at once and shows one warning naming the tool
  and the setting to change ("Build and run using" set to IntelliJ
  IDEA for Gradle, "Delegate IDE build/run actions to Maven" off for
  Maven; 2026.3 hands only applications to Gradle, #193).
  The delegated run itself runs unchanged. Tracing it is #231. A
  Run launch of an unrelated configuration in that window is taken
  for it too (#196). The recording is
  `scope-tracer-%p.jfr` in a new temp directory per run, so every JVM
  of the run, a forked test JVM included, writes its own file; JFR
  expands `%p` to the pid. `RunRecordings` decides what happens to
  them: missing and empty files are ignored; at most 10, the oldest
  first, are analyzed, each once, in one background task with the
  analyzer JDK chosen as above, a failure being one error naming its
  file; one recording is shown in the main content as before, and of
  several the ones holding scopes are shown, one in the main content
  or each in a closable tab of its own named `<configuration name>
  (pid <pid>)` with the same two views, leaving the main content as it
  was. The next run of the same configuration closes those tabs.
  Several recordings without scopes give one notice (above) and replace
  nothing; no recording at all the "wrote no recording"
  warning once. Recordings of different JVMs are never merged
  (`scopeId` restarts in each JVM, #197). The directory is deleted
  once its recordings are analyzed or failed, and when the project
  closes; a run that left more than 10 keeps them all, and a
  notification names the directory, and so does a run whose recordings
  no JDK can analyze (#186), named by that error. The agent jar is bundled like the
  analyzer's and extracted under its own file name, because its
  manifest's `Boot-Class-Path` names that file. Only the launch
  started by the action is traced (Run executor, once); an ordinary
  Run or Debug of the same configuration is not, nor is "Rerun" or
  "Rerun Failed Tests" from a traced run's test tree, and everything
  the action set up is released when that launch terminates or fails
  to start (`TracedRunLifecycle` decides). The action builds that
  launch's `ExecutionEnvironment` itself, fixes its execution id and
  gives it to the request before starting exactly that environment
  (#238), so the request claims only its own execution id: the end or
  failure to start of another launch of the configuration (the old
  process an approved "Stop and Rerun" stops) changes nothing, and a
  Run launch of the configuration with another id that starts before
  the own launch was seen and before the patcher was asked releases
  the request with a notice that the configuration was started again
  before the traced run had been launched, and is not patched. A
  request whose launch never starts (a declined "stop and rerun?"
  prompt) is released, with no timer, at the earliest of its own
  `processNotStarted`, such another Run launch of the configuration, a
  new click for the configuration, and its project closing; until
  then it holds an empty temp directory and can trace nothing.
  Requests are held in one static registry (`RunRequests`; the Gradle
  task manager extension finds a request by id alone), and a
  project-level service, the parent of each request's message-bus
  connection, removes and releases every request of its project when
  the project closes, in every state, a running traced run and a
  Gradle request abandoned to its running build included: the
  subscription, the directory and the extracted agent jar go, nothing
  is opened and nothing is shown. The plugin attaches only
  the agent, never `TracedScope`; code that uses `TracedScope` and is
  run this way records every event twice, which is not detected. The
  Tools entry is shown whenever a project is open, whatever is
  selected (`RunActionState` decides). When no configuration is
  selected, clicking it shows an information notification saying to
  select or create a Java Application, JUnit, TestNG or Gradle run
  configuration; when the selected one is of another type (Remote JVM
  Debug, Kotlin, Ant Target, ...), the notification says `"<name>" has run
  configuration type "<type>".`, with no article before the type
  (#212), and that "Run with Scope Tracer" runs Java Application,
  JUnit, TestNG and Gradle configurations. Neither starts a run.
- "What to Look At" (#445), between "Timeline" and "Tasks", lists the
  findings of the JSON's `kinds`, one row each, with no cap. It works
  without JCEF. `FindingsTable` and `FindingWords` in `:model` make the
  rows and every word, in the background task; the panel only shows them.
  - The tab's name carries the number of problems, `What to Look At (4)`,
    and none at zero. A problem is every finding but `slowest` and
    `failedButAnswered`. Problems come first, the other two follow in the
    muted text colour; within each part the order is the JSON's.
  - From the top: the recording notice of "Tasks", a line of text, the
    table `Kind of run`, `What happened`, `Source`, which cannot be
    edited, sorted or reordered. The line is `P things to look at in M
    runs.`; with no problem, `Nothing went wrong in M runs.` when every
    run's verdict is `succeeded`, else `No finding stands out, but k of M
    runs did not succeed.`; each followed by `Double-click a row to go to
    its code.` when there are rows. For `kinds` `[]` it is `No scopes
    found in this recording.`, for a JSON without `kinds` `This
    analyzer's output does not say what to look at.`, and before any
    recording `Open a recording to see what to look at.`
  - The words, N being the finding's runs, M the kind's and L the task:
    `failedSameWay` `N of M runs failed the same way: L threw T:
    "message"`, for one run `1 of M runs failed: L threw ...`, without a
    named task `... failed with no first failure that can be named`, and
    `had a task fail` for `failed` when the kind has a run whose `join()`
    may not have thrown (`failedThrowUnknown`); `ignoredCancel` `L kept
    running after a cancel in N runs, up to D`, D being the longest, and
    `at least D` when any of them was still running; `hitDeadline` `N of
    M runs reached the D deadline; most often still running then: L (C
    tasks)`, `a deadline` when the timeout is not known, and nothing after
    `deadline` without a task; `hiddenFailure` `L failed in N of M runs
    and join() did not throw`; `unfinished` `N of M runs are not shown
    finishing`; `slowest` `The N slowest runs took over D; in C of them
    the time came down to L`, `in all N` when C is N, and `The slowest run
    took over D; the time came down to L in it`; `failedButAnswered` `N of
    M runs had a task fail and another answer`. Counts read `1,474`,
    durations as in "Repeated scopes".
  - L is the finding's `label`, `method:line` for one of the form
    `Class#method:line` as on the page, or the call site when tasks of
    more than one name were forked there. L and the kind's name (`(unnamed)`
    when blank) are cut at 60 code points, a message at 200 characters.
    The row's tooltip has names whole and up to 2,000 characters of the
    message. `Source` is the class without its package and the line,
    `Outer$Inner:12`, a recording holding no file name; without a
    `callSite` it is parsed from the label, as in "Tasks".
  - Everything from the recording is plain text: cells disable Swing's
    HTML, and the tooltip, which Swing would take for HTML when it starts
    with `<html>`, is always HTML with these texts escaped. The line and
    the notifications hold none of it.
  - Double-click or Enter goes to a row's call site, as in "Tasks"; on a
    row without one nothing happens. "Show Run in Timeline", a button and
    the entry of the rows' popup menu, switches to "Timeline" and opens a
    run of the selected finding. Both are disabled when no row is
    selected, "Timeline" shows no report or no run of the finding has a
    number, and do not exist without JCEF.
  - A run's number is the N of the page's `#run-N` (`RunNumbers`): the
    place of its root, from 1, among the roots in the order of `scopes`,
    where of scopes with one id only the first counts and a root has no
    parent or one that is not there. Tests compare it with the articles
    of committed reports.
  - `TimelineView` runs `OpenRun.script`, which goes to the address of
    the first of the finding's runs that the page holds, or scrolls to it
    when that is the address already. When it holds none, which a
    condensed report may, the address stays, the page sends one fixed
    message (no `TaskClick`) and a notification says that the report
    leaves these runs out. The script holds numbers and that message, no
    text from the recording. A request made while the page loads waits for
    `onLoadEnd`; only the latest waits, and another report or a message
    drops it. A failure is logged at WARN only.
  - A new recording replaces all of it and clears the selection; the
    selected tab stays. A failed or cancelled JSON run changes nothing.
- `build.gradle.kts` reads `analyzerVersion` from the parent POM, so
  the bundled jar always matches the Maven project version.
- The plugin's version is that same version: `version` and
  `plugin.xml`'s `<version>` come from the parent POM, and nothing in
  `scope-tracer-plugin/` is bumped by hand. A plugin-only fix ships as
  a patch release of every artifact. The Marketplace does not accept
  the same version twice, so a re-release needs a new patch version.
  `<change-notes>` is generated: a release links its GitHub Release and
  the tagged `CHANGELOG.md`, a `-SNAPSHOT` links `[Unreleased]`.

A change to `TraceModelJson`'s output is a change to the plugin's
input. Both sides change in the same issue. Golden JSON files, one
per fixture recording, in
`scope-tracer-analyzer/src/test/resources/contract/` enforce it: the
analyzer's `TraceModelJsonContractTest` (`mvn verify`) checks they
are byte for byte what the analyzer writes, and the plugin's
`AnalyzerJsonContractTest` (`./gradlew build`) parses the same files
in place, asserts every value, and fails on a key it does not map.
A new key changes the goldens, the parser and that test together:
#156's `joiner` was written into all five goldens as `null` and came
with a sixth fixture, `v0.7.0-joiners`, whose scopes name real
joiners.

---

## §4 Test architecture

### Where tests live

`scope-tracer-{module}/src/test/java/com/ionutbanu/scopetracer/{module}/`.

| Suite | Runner | Count (2027-01-01, #442, JDK 27) |
| --- | --- | --- |
| core unit | surefire | 189 |
| analyzer unit | surefire | 1,689 |
| analyzer integration (`*IT`) | failsafe, needs the `-executable` jar | 42 |
| agent unit | surefire | 511 |
| agent integration (`*IT`) | failsafe, needs the fat-jar | 434 |
| demos unit | surefire | 83 |
| stress (`-Pstress`) | failsafe | 5 (`AgentExitStressIT` accepts the torn recording above, and prints how often) |
| benchmarks smoke (`-Pbench`) | surefire | 2 (`BenchSmokeTest`: one short fork per way of tracing, event counts checked) |
| plugin `:model` | Gradle | 554 (#445) |

`mvn -q verify` runs the first six: 2,948 tests (surefire plus
failsafe, measured on 2027-01-01 on the branch of #442, on JDK 27; the
benchmarks row was not measured again). It was 2,949 before #443, which
deleted the list of scopes: by the maintainer's decision the count went
down there, for that change only. The figures are a snapshot, not a
target; the stress row is the number of test methods, as that profile
needs an `install` to run. A change must leave the
count the same or higher than `main` had before it. CI runs `verify`
on every push and PR. The stress workflow (`stress.yml`) runs `-Pstress`
for only the stress module's own tests, on PRs to and pushes to `main` that
touch core, agent, analyzer, the stress module, a POM or the workflow, and weekly. A
weekly job (`jdk-ea.yml`, §5) runs the same `verify`, with the same
suites and count, on the newest JDK 28 early-access build under
`-Pjdk-ea`, and a second job there runs the stress module's tests;
it is not a required check.

The overhead benchmarks (`scope-tracer-benchmarks`, `-Pbench`, JMH) measure
baseline, `TracedScope` and the agent on three workloads, with JFR's
scope-tracer events off and on. Before a traced timing counts, a short
check run in the same JVM must find the events the workload opens and
forks, exactly (`sampled` and `none` for the agent's sampler and an
exclude-all filter). The published figure is in `docs/overhead.md`, from
named hardware, refreshed by hand before a release; no CI job gates on it,
as shared runners are too noisy.

### The oracle

Correctness here is decided by the JDK, not by opinion. A test that
asserts what scope-tracer emits must drive a real
`StructuredTaskScope` and read back a real JFR recording:

```java
try (var recording = new Recording()) {
    recording.enable("com.ionutbanu.scopetracer.*");
    recording.start();
    // ... run TracedScope, or a subject under the agent ...
    recording.stop();
    recording.dump(tempPath);
}
try (var file = new RecordingFile(tempPath)) {
    while (file.hasMoreEvents()) events.add(file.readEvent());
}
```

- Filter by `scopeName` to isolate a test's events.
- Use `containsExactlyInAnyOrder` for presence and `getStartTime()`
  for order within one thread - never file position (§2, Ordering).
- Agent ITs fork a child JVM with `-javaagent` pointing at the
  fat-jar, which is why they run in failsafe after `package`. The
  analyzer's ITs run its `-executable` jar in a child JVM the same
  way, because a logging backend is configured once per JVM.
- `JfrParserTest` is an integration test against live recordings.
  `HtmlRendererTest` builds `TraceModel` objects directly - rendering
  is the one place a hand-built model is the right input.
- What a cancelled or failed task looks like is not reasoned about.
  It is produced by running one and recording it.

### Rules

- The test count never goes down. A change that lowers it fails,
  regardless of its acceptance criteria.
- No `Thread.sleep` outside demos. Wait with Awaitility, or
  coordinate with latches.
- A test is not disabled to make a build green.

---

## §5 Build, release, distribution

- Spotless (google-java-format, sortPom), Jacoco and SpotBugs run in
  `mvn verify`; CI fails on any of them.
- CI (`ci.yml`), the release (`release.yml`) and the stress run
  (`stress.yml`) use Temurin 27, one JDK and no matrix; the plugin
  job adds JDK 21, which Gradle runs on, and names the 27 to Gradle
  as the plugin's toolchain
  (`-Dorg.gradle.java.installations.fromEnv=JAVA_HOME_27_X64`, printed
  by `javaToolchains`; no auto-provisioning). The plugin compiles with
  `--release 25` for 2026.3's JBR 25. The Maven enforcer refuses a
  JDK older than 27 before anything is compiled.
- The JDK early-access run (`jdk-ea.yml`, "JDK 28 early access")
  runs `mvn -B -Pjdk-ea verify` on Temurin `28-ea`
  (`actions/setup-java@v5`) every Saturday at 06:17 UTC, on
  `workflow_dispatch`, and on pull requests to `main` that change the
  workflow file; never on push, and it is not a required check. It
  exists to catch a JDK change that stops the agent's matchers from
  matching (§3 "Agent"): the agent ITs assert the events, so a break
  is a red run. The `jdk-ea` profile, explicit only, builds for the
  running JDK (`maven.compiler.release` is
  `${java.specification.version}`) with no `--enable-preview` in
  javac, the surefire and failsafe `argLine`s, or the child JVMs and
  javac runs the tests start (they read `scopetracer.test.preview`,
  which the POM sets to `false` under the profile); its own enforcer
  rule refuses a JDK older than 28. The job writes `java -version` to
  the step summary, uploads the surefire and failsafe reports on
  failure, and times out after 30 minutes. A red run is reported by
  GitHub's mail to whoever last edited the `cron` line, and is the
  maintainer's to triage. When `28-ea` can no longer be resolved
  (after GA) the setup step is red; moving to the next EA is #70.
  A second job in the same workflow, "agent with `--enable-preview`",
  with the same triggers, setup, summary, report upload and limit,
  runs `mvn -B -Pjdk-ea -Dscopetracer.test.preview=true -pl
  scope-tracer-agent -am verify`: the build stays without the flag,
  and every child JVM the agent ITs start gets `--enable-preview`, as
  a user on 28 who keeps the flag runs (#176). A third job, "stress
  tests", with the same triggers, setup and summary, runs `mvn -q
  -DskipTests -Pjdk-ea install` and then `-Pjdk-ea -Pstress -pl
  scope-tracer-stress-tests -am verify` with `stress.yml`'s test
  selection, without the flag, and fails when no stress report was
  written; it uploads its reports and JFR dumps on failure and times
  out after 45 minutes (#177). It catches a change in how 28's JFR or
  virtual-thread scheduler behaves under load.
- The Plugin Verifier run (`plugin-verifier.yml`, "Plugin Verifier")
  runs `buildPlugin verifyPluginStructure verifyPlugin` as
  `release.yml`'s `check` job does (JDK 21 and 27, `mvn -q
  -DskipTests package` first), against the IDEs `pluginVerification`
  names, the newest 263+ build and EAP among them, so a run can go red
  with no commit of ours. It runs on pull requests to `main` and on
  pushes to `main` that change `scope-tracer-plugin/**` or the
  workflow file, weekly (Wednesday 05:43 UTC) and on
  `workflow_dispatch`. It is not a required check, has `contents:
  read` and no secret, one run per ref (`concurrency`, cancelling the
  older), and a 30-minute limit. The IDEs are Gradle dependencies,
  cached with the Gradle user home by `setup-gradle` (saved from
  `main`, read by pull requests); nothing else is cached, and the
  verifier's own downloads (`~/.pluginVerifier/loaded-plugins`, 2.3 GB)
  are fetched on every run. It fails when fewer than two IDEs were
  verified. `release.yml`
  keeps its own `verifyPlugin`: the release is the gate, this is the
  early warning (#215).
- maven-shade-plugin runs with the ASM named by `shade.asm.version`
  (9.11.1) in place of its own 9.9.1, which cannot read class-file
  major 71.
- Releases are cut by tagging `v*.*.*`; `.github/workflows/release.yml`
  deploys to Maven Central and creates a draft GitHub Release from the
  matching `CHANGELOG.md` section; its last job, `publish-release`,
  publishes the draft once `publish-plugin` has run, whatever that
  job's result, because GitHub Releases are immutable once published
  (#330). Its `check` job (tag matches the
  POM, then `.github/scripts/check-release-docs.sh`: README, docs,
  CHANGELOG heading and link, the JBang catalog and demo, and the
  `Released:` line below name the release version) must pass before the `publish` job runs; a
  `check_only` dispatch input runs the check job alone. The script comes
  from the dispatched ref and reads the tag's docs, so a dry run from
  `main` can check an old tag. To Maven Central the release publishes
  the parent POM, core, analyzer and agent only: the `check` job also
  builds the bundle with `-DskipUpload=true`, and
  `.github/scripts/check-release-bundle.sh` fails it when it holds any
  other artifact, lacks one, or lacks a file an artifact ships (pom, jar,
  sources, javadoc, the agent's `-agent` and the analyzer's `-executable`
  jar; javadoc is built in `check`) (the demos and stress tests set `skipPublishing`).
  The IntelliJ plugin zip is never in the Central bundle; it goes to
  the GitHub Release and the JetBrains Marketplace (#42), where it is
  listed at https://plugins.jetbrains.com/plugin/36628-scope-tracer
  (#198). Steps are in
  `CONTRIBUTING.md`, the one-time setup in
  `docs/jetbrains-marketplace-setup.md`.
- The plugin in `release.yml`. The `check` job, with no secret,
  installs Temurin 21 and 27 and Gradle, runs `./gradlew buildPlugin
  verifyPluginStructure verifyPlugin` in the tag's
  `scope-tracer-plugin/` after the Central bundle build has built the
  jars it bundles, then the dispatched ref's
  `.github/scripts/check-plugin-zip.sh <zip> <version> <tag's
  gradle.properties>`. The script exits 0 only when the plugin jar's
  `plugin.xml` has the plugin id, the version, the `pluginSinceBuild`
  of `gradle.properties` and non-empty change notes, the jar has
  `META-INF/pluginIcon.svg`, exactly one `agent/*.jar` named for the
  version and matching `agent/agent-jar-name.txt`, and an
  `analyzer/analyzer.jar` whose `pom.properties` says that version;
  it refuses a SNAPSHOT version and names each rule that fails.
  `check-plugin-zip-test.sh` is its self-test, in CI. A tag whose tree
  has no `.github/scripts/check-plugin-zip.sh` predates plugin
  releases (v0.6.0 and earlier, plugin 0.1.0): its plugin steps are
  skipped with a `::notice::`, so a `check_only` dry run of it passes.
  The `publish-plugin` job (`needs: publish`, skipped by `check_only`,
  JDK 21 and 27) first runs `.github/scripts/check-plugin-secrets.sh`
  (self-test `check-plugin-secrets-test.sh`, in CI), which is told only
  whether each secret is set: a missing `JETBRAINS_CERTIFICATE_CHAIN`,
  `JETBRAINS_PRIVATE_KEY` or `JETBRAINS_PRIVATE_KEY_PASSWORD` fails the
  job before anything is built, naming the secret. It then rebuilds the
  zip from the tag, runs `signPlugin` and `verifyPluginSignature`,
  re-runs `check-plugin-zip.sh` on the `-signed` zip and attaches it to
  the tag's draft GitHub Release. `publishPlugin` uploads the signed zip to
  the Marketplace only when the repository variable
  `PLUGIN_MARKETPLACE_PUBLISH` is `true` (set after the first, manual
  upload, #198); otherwise the step is skipped with a notice, and with
  the variable `true` a missing `JETBRAINS_MARKETPLACE_TOKEN` fails the
  job. The secrets reach Gradle only as the environment of the steps
  that sign or upload, as `CERTIFICATE_CHAIN`, `PRIVATE_KEY` (both
  Base64), `PRIVATE_KEY_PASSWORD` and `PUBLISH_TOKEN`, with the
  configuration cache off and the project cache (where Gradle records
  task inputs in plain text) under `$RUNNER_TEMP`, deleted by an
  `if: always()` step. In the build, `deleteSignedZip` removes any
  earlier `-signed` zip before every `signPlugin` (#220), `signPlugin`
  writes a receipt naming the zip only when it actually signs, and
  `requireSignedZip` fails unless that receipt exists and names
  `signPlugin`'s output, so a zip not signed in this build is never
  used, even if the deleted path drifts. `verifyPluginSignature` and
  `publishPlugin` depend on it, `verifyPluginSignature` checks that
  zip against the decoded chain, and `publishPlugin`'s archive is that
  zip and nothing else (2.20.1 would take the unsigned one whenever
  `signPlugin` is up to date) and is printed before the upload. The
  plugin's bundled jars come from `copyAnalyzerJar` and
  `copyAgentJar`, `Sync`s into
  `scope-tracer-plugin/build/bundled-resources/` that run every build,
  so a zip never carries an earlier version's jar. The Marketplace
  reviews each version before users see it.
- `jbang-catalog.json` at the repository root defines the JBang aliases
  `analyze` (the analyzer's `-executable` jar from the release assets)
  and `demo` (`scope-tracer-demos/jbang/ScopeTracerDemo.java`, which
  runs itself in a child JVM with the agent attached and `record`). Both
  name the latest release with a literal version and change only in the
  release commit; `check-release-docs.sh` reads the catalog and the demo
  source and fails when either is missing, when a scope-tracer
  coordinate in them has no literal version, on any `releases/latest`
  URL, and when the catalog itself names no pinned scope-tracer artifact
  (a coordinate, or a `https://github.com/ionut-banu/scope-tracer/releases/download/vX.Y.Z/`
  URL: the same path on another host does not count). The demo passes
  its command-line arguments on to its child JVM, and SIGTERM to the
  demo stops the child too.
- Released: 0.1.0 (2026-05-14), 0.2.0 (2026-05-24), 0.3.0
  (2026-11-14), 0.4.0 (2026-11-19), 0.5.0 (2026-11-23), 0.6.0
  (2026-11-24), 0.7.0 (2026-12-14), 0.7.1 (2026-12-16), 0.7.2 (2026-12-16). `main` is 0.8.0-SNAPSHOT after the release.
- GitHub Pages serves `docs/`: the landing page, the gallery at
  `gallery/` (a page and nine reports, one per join policy and
  `many-runs`, an overview of `ManyRunsDemo`'s 64 runs, plus the
  example report) and `example/order-processing-report.html`. The
  gallery and the example are generated by `GalleryMain` in the demos
  module with `TracedScope` (never the agent); `GalleryMain --check`
  runs in CI after `verify` and fails a pull request whose renderer
  change was not followed by regenerating them. `docs/` is published;
  `_docs/` is not.
- The README's quick start uses only released artifacts (the GitHub
  Release jars, Maven Central), with literal versions that
  `check-release-docs.sh` checks; its lead image is
  `docs/img/readme-report.png`, a screenshot of the committed gallery
  report `fail-fast.html`, and `.github/scripts/readme-image.sh --check`
  (a CI step beside `GalleryMain --check`) fails when that report
  changed and the image was not shot again. The landing page's trial
  command is the README's quick start block, checked byte for byte.
- Dependabot opens weekly PRs for Maven, GitHub Actions and the plugin's
  Gradle build (`/scope-tracer-plugin`: plugin versions, literal
  dependencies and the wrapper, not `gradle.properties`); they are
  merged by a human outside the issue loop.

---

## §6 Direction

The agent plus the IDE is the primary experience; distribution
(people actually finding and using the tool) matters as much as new
features.

Milestones, in order. Each is a GitHub milestone; its issues carry
the detail.

1. **M1 — Release 0.3.0** - the first release on JDK 27 (#54, decided
   2026-10-16).
2. **M2 — Plugin: beyond the viewer** - the plugin runs the user's
   code with the agent attached and opens the trace, instead of only
   opening a `.jfr` recorded by hand.
3. **M3 — Ready for JDK 28** - CI against JDK 28 early-access builds
   (#55); JDK 27 ships structured concurrency in its seventh preview
   and JEP 543 finalizes the API in JDK 28 without further change, so
   what remains is watching the JDK internals the agent instruments.
4. **M4 — Try it in one minute** - the project has no outside users
   yet, and the quick start's analyzer step needs a clone and a Maven
   build.
5. **M5 — Plugin on the Marketplace** - the IDE is where §1 says the
   tool should reach people, and the Marketplace is a discovery
   channel of its own.
6. **M6 — Answers, not just pictures** - the report should say what
   went wrong (a task that ignored cancellation, a timeout, the task
   that dominates across many requests), not only what happened.
7. **M7 — 1.0 on JDK 28** - JDK 28 GA in March 2027 is the first JDK
   where structured concurrency needs no `--enable-preview`, and when
   most Java developers will first look at it.
8. **M8 — Dynamic attach** - `agentmain`, so a running JVM can be
   traced without a restart; the largest and least certain agent
   change, and attaching to a running JVM is planned to be disallowed
   by default (JEP 451), so it stays last.

**v2 — Backlog** holds everything not in a current milestone.
