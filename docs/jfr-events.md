# JFR events

The events are emitted by [`TracedScope`](../scope-tracer-core/src/main/java/com/ionutbanu/scopetracer/core/TracedScope.java)
and, for plain `StructuredTaskScope`s, by the `-javaagent` (`scope-tracer-agent`), which emits the same events with the same fields.
They live in [`com.ionutbanu.scopetracer.core.events`](../scope-tracer-core/src/main/java/com/ionutbanu/scopetracer/core/events/).
They share the JFR category `scope-tracer` and the prefix `com.ionutbanu.scopetracer.*`.

## Common fields

Every event carries:

| Field        | Type   | Notes                                                                          |
|--------------|--------|--------------------------------------------------------------------------------|
| `scopeId`    | long   | Globally unique monotonic ID per scope instance. Primary parser key; eliminates name-based collisions between concurrent scopes that share the same name. Unique within one JVM's recording only: two JVMs' recordings concatenated into one file repeat it, and the analyzer then warns that scopes overwrite each other (#197). |
| `scopeName`  | String | The `name` argument of `TracedScope.open`; for the agent, the name set with `Configuration.withName`, or derived from the call site when none was set. |
| `taskId`     | long   | Per-scope monotonic id starting at 1; `0` on scope-level events. A `fork()` that throws records no event; its id is reused by the next fork, so the ids of a scope whose forks only its owner attempts have no gaps. |
| `threadName` | String | The thread that produced the event (typically a virtual thread).               |

JFR records the timestamp itself via `Event.startTime` — no explicit field.

## Event catalog

| JFR name                                   | Class                 | Extra fields           | When emitted |
| ------------------------------------------ | --------------------- | ---------------------- | ------------------------------------------------------------------ |
| `com.ionutbanu.scopetracer.ScopeOpened`    | `ScopeOpenedEvent`    | `String joiner`        | Once, when the scope is opened. `taskId = 0`. `joiner` names the joiner the caller opened the scope with (the JDK's default for the `open` overloads that take none), never the producer's own forwarding joiner; `TracedScope` and the agent stamp the same value. A joiner made by one of the JDK's own factories is `Joiner.<factory>`, the public static method of the running JDK's `StructuredTaskScope.Joiner` that makes it (`Joiner.awaitAllSuccessfulOrThrow`, `Joiner.anySuccessfulOrThrow`, `Joiner.allSuccessfulOrThrow`, `Joiner.allUntil` on JDK 27; a function-taking overload has its factory's name), found at run time, not from a list of JDK class names; when two differently named factories return one class it is both names, sorted, joined by ` or ` (`Joiner.a or Joiner.b`). Any other joiner is its JVM binary class name, uncut, as `callSiteClassName` is (`com.acme.Checkout$FirstWins`, `com.acme.Checkout$1`, `com.acme.Checkout$1Quorum`, `jdk.proxy1.$Proxy12`); a hidden class (a lambda) is cut at its first `/`. `null` when the joiner could not be named. Nullable and absent in recordings made before it was added — use `event.hasField("joiner")` before reading. `long timeoutNanos` (`@Timespan`, nanoseconds): the timeout the scope was opened with (`Configuration.withTimeout`, #66), `0` when none was recorded, `-1` for a zero or negative one (the JDK accepts both and its timer then fires at once), saturated at `Long.MAX_VALUE` for one longer than a `long` of nanoseconds. Only the agent reads the JDK's timeout; `TracedScope` always writes `0`, which here means unknown, not none (spec §2). Nullable and absent in recordings made before it was added — use `event.hasField("timeoutNanos")` before reading. `long parentScopeId`, `long parentTaskId`: the scope and task whose task body was running on the opening thread when the scope was opened (`TracedScope` and the agent track it alike), `0` and `0` when the scope was not opened inside a traced task (scope ids start at 1). It lets the analyzer nest a scope under a task that has no completion event. Absent in recordings made before they were added (#241); the analyzer then nests by thread id and containment — use `event.hasField("parentScopeId")` before reading. |
| `com.ionutbanu.scopetracer.TaskForked`     | `TaskForkedEvent`     | `String taskName`, `String callSiteClassName`, `String callSiteMethodName`, `int callSiteLine` | When a subtask is submitted via `fork`: its `startTime` is taken before the JDK's `fork()` runs (so before the task starts and before a `ScopeCancelled` its `onFork` causes), and it is committed only once `fork()` returned a subtask. A `fork()` that throws (`WrongThreadException` from a non-owner, `IllegalStateException` after `join()` or `close()`, `RejectedExecutionException` from a thread factory returning `null`) records nothing. `taskName` is a human-readable label: either the explicit name passed to `TracedScope.fork(String, Callable)`, the `Callable`'s simple class name when not a lambda, or `SimpleClass#method:line` derived from the call site. The `callSite*` fields capture the fork's source location independently of `taskName` — populated even when an explicit label was supplied — for tooling such as the IntelliJ plugin's click-to-source navigation. `TracedScope` and the agent both stamp `taskName` and the three `callSite*` fields, by the same rule, so a recording does not show which one produced it. `callSiteClassName` is fully qualified: the JVM binary class name, uncut, exactly as the stack frame or `Class.getName()` reports it (`com.acme.Plain$Named` for a nested class, `com.acme.Plain$1` for an anonymous one, the hosting class for a lambda, no dot for the unnamed package). `callSiteMethodName` and `callSiteLine` (`0` = unknown) are only present for the caller-frame derivation tier; a named `Callable` class sets only `callSiteClassName`. When no call site can be derived the three fields are null / `0` and the event is still emitted. All four fields are nullable/zero-default and absent in recordings made before they were added (0.1.0 and 0.2.0 have no `callSite*` fields; an agent built before it stamped them leaves them null) — use `event.hasField(...)` before reading. |
| `com.ionutbanu.scopetracer.TaskSucceeded`  | `TaskSucceededEvent`  | —                      | When a subtask returns normally. |
| `com.ionutbanu.scopetracer.TaskFailed`     | `TaskFailedEvent`     | `String exceptionType`, `String exceptionMessage`, `String exceptionStackTrace` | When a subtask escapes by throwing anything that does not make it `TaskCancelled`: any exception, an `Error`, or its own `InterruptedException` in a scope that was not cancelled, which the JDK reports as `FAILED`. A subtask that throws something other than `InterruptedException` after its scope was cancelled is also `TaskFailed`. `exceptionType` is the FQN; `exceptionMessage` is `Throwable.getMessage()`, nullable; `null` also when `getMessage()` throws. `exceptionStackTrace` is the formatted stack trace (capped at 4 096 characters); nullable (`null` also when formatting it throws) and absent in recordings made before this field was added — use `event.hasField("exceptionStackTrace")` before reading. |
| `com.ionutbanu.scopetracer.TaskCancelled`  | `TaskCancelledEvent`  | —                      | When a subtask throws `InterruptedException` after its scope was cancelled (by its joiner, a timeout, an interrupted owner or `close()` before `join()`); the JDK then leaves the subtask `UNAVAILABLE`. |
| `com.ionutbanu.scopetracer.ScopeClosed`    | `ScopeClosedEvent`    | `String joinOutcome`, `String joinExceptionType`, `boolean joinTimedOut` | Once, after all subtasks terminate. `taskId = 0`. The three fields say what the owner's `join()` did (#399); `TracedScope` and the agent write the same values. `joinOutcome`: `returned`; `threw` — it threw anything but an interrupt of its owner; `interrupted` — it threw `InterruptedException` while it waited, and no later `join()` completed; `not-called` — `close()` came without one. Only the owner's calls count, and the first `join()` that returned or threw is final: a later one, which the JDK refuses, changes nothing. An `InterruptedException` that the joiner's own `result()` or `timeout()` throws is `threw`. `null` when the producer does not know (for the agent, when it could not instrument the JDK's `join()`; for both, when the scope's own joiner closed it from inside `result()` or `timeout()`, before that `join()` ended). `joinExceptionType` is the JVM binary class name of what `join()` threw, uncut (`java.util.concurrent.ExecutionException` for the JDK's joiners), when `joinOutcome` is `threw`, otherwise `null`; the message and the cause are not recorded. `joinTimedOut` is `true` when `join()` found the scope's deadline passed (the JDK then calls the joiner's `timeout()`), whether it returned or threw after that; it is the only sign of a deadline that `TracedScope` records, and it does not say when the deadline was. `false` makes no claim: a deadline that passed in a scope whose `join()` was interrupted or never called, or that the agent did not see, is `false` too. A reader treats a `joinOutcome` that is `null`, blank or a value it does not know as not recorded, and then ignores the other two. All three are absent in recordings made before they were added — use `event.hasField(...)` before reading. |
| `com.ionutbanu.scopetracer.ScopeCancelled` | `ScopeCancelledEvent` | `String cause`         | At most once per scope, when the scope is cancelled for one of these causes; the first cause to reach the scope wins, whatever thread it is on, and a later one emits nothing. `taskId = 0`. `cause` says why: `joiner` — its `Joiner` asked for it: the first time `onFork` or `onComplete` returns `true`, on the thread that called it (whichever thread the JDK calls the joiner on: usually a subtask's thread for `onComplete` and the owner's for `onFork`), before the JDK interrupts the remaining subtasks. `owner-interrupted` — the owner's `join()` threw `InterruptedException` and no later one completed, and the JDK cancelled the scope in `close()`. `close` — `close()` was reached without `join()` while the scope was not cancelled, and the JDK cancelled it there; with tasks forked, the JDK's `close()` then throws `IllegalStateException`, and whether it throws for a scope with no tasks is the JDK's to decide (the event follows `isCancelled()` either way). `owner-interrupted` and `close` are committed at entry of `close()`, on the owner's thread, before the JDK's own `close()` runs: that is where the JDK cancels such a scope (not when the owner is interrupted, after which the tasks keep running until `close()`), and only when the JDK's `isCancelled()` is `false` at that moment, so nothing is emitted after a `join()` that completed (also when an earlier one was interrupted) or for a scope already cancelled. So every cause comes at or before every `TaskCancelled` the cancellation caused; a task that ended by its own `InterruptedException` before the cancel (and under the default joiner may be what caused it) has a `TaskFailed`, earlier. `timeout` — the scope's timeout expired and the JDK's timer cancelled it (#66): committed by the agent on the timer's thread before the JDK interrupts the tasks, only when the scope was not yet cancelled; for a zero or negative timeout it can be committed on the owner's thread right after `ScopeOpened`. `TracedScope` cannot see the JDK's timeout and emits nothing for one (a scope it traced that timed out has no `ScopeCancelled`; its `ScopeClosed` has `joinTimedOut` when `join()` found out). Not emitted when a joiner method throws, nor when the joiner cancelled the scope first. A reader treats a value it does not know, and an empty or blank one, as a cancellation of unknown cause. The event is absent in recordings made before 0.7.0, and an analyzer that does not know it ignores it; `cause` is nullable and absent in recordings made before it was added, all of them from when `joiner` was the only cause, so an absent field reads as `joiner` — use `event.hasField("cause")` before reading. |

JFR does not write events in time order, not even those of one thread: a `TaskForked`, a completion or a `ScopeClosed` can come before the `ScopeOpened` of the same scope in the file. Order events by `startTime` and group them by `scopeId`; never rely on their position in the file.

## Sealed hierarchy

All event classes implement the sealed marker interface
[`TracedScopeEvent`](../scope-tracer-core/src/main/java/com/ionutbanu/scopetracer/core/events/TracedScopeEvent.java),
so the analyzer can pattern-match exhaustively. `ScopeCancelledEvent` was added in 0.7.0: a
`switch` written for the six earlier events no longer compiles without its case.

```java
switch (event) {
    case ScopeOpenedEvent e    -> ...;
    case TaskForkedEvent e     -> ...;
    case TaskSucceededEvent e  -> ...;
    case TaskFailedEvent e     -> ...;
    case TaskCancelledEvent e  -> ...;
    case ScopeClosedEvent e    -> ...;
    case ScopeCancelledEvent e -> ...;
}
```

## High-volume recordings: JFR buffer tuning

JFR writes events to a per-thread buffer (default ~16 KB) which is flushed to a small set
of global buffers and then to disk. When a single thread emits events faster than the
buffer can drain — for example, a tight `fork(...)` loop emitting thousands of
`TaskForkedEvent`s on the caller thread, or many virtual threads completing nearly
simultaneously — the buffer fills and JFR **silently drops events**. Empirically this
starts around ~5 000 events/second per thread on the default settings.

The analyzer's HTML report names missing events at the top, with counts: tasks with no
completion event although their scope closed (except a task forked at or after the
`ScopeCancelled` of its own scope, which the JDK never started), completion events with no
`TaskForked`, and
scopes with no `ScopeOpened` with the events they held. It keeps them apart from scopes that
had not finished when the recording was written, which it does not call loss. The JSON
(`--format=json`) carries the same counts in its `missing` object.

If a recording is missing events that scope-tracer should have emitted, raise the buffer
sizes via `-XX:FlightRecorderOptions` on the JVM that *produces* the recording:

```bash
java -XX:FlightRecorderOptions=threadbuffersize=1M,memorysize=64M,maxchunksize=128M \
     -XX:StartFlightRecording=filename=myapp.jfr,dumponexit=true \
     --enable-preview \
     -cp <classpath> \
     com.example.MyApp
```

These are JVM-level flags and must be set when the JVM starts — they cannot be changed
from the `Recording` API at runtime. The scope-tracer-stress-tests module uses the same
flags; see [scope-tracer-stress-tests/pom.xml](../scope-tracer-stress-tests/pom.xml) for
the canonical values.
