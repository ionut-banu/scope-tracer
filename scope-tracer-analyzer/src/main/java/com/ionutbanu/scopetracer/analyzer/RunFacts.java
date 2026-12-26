package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.function.BinaryOperator;

/**
 * For a run: which task set each scope's time (the setter) or what ended the scope instead, which
 * tasks kept running after a cancel (stuck), and which failure started it all (the root cause).
 * Scopes passed in are those of the run.
 *
 * <p>Limits. The search for the root cause rests on {@link JoinThrow}'s inference: a parent that
 * catches a nested scope's exception and then fails for its own reason is taken to have rethrown,
 * so the root cause is looked for in the child. A dropped completion, fork or cancel event can hide
 * a stuck task, a setter or a failure. A recording made before {@code ScopeCancelled} (0.7.0) has
 * no stuck tasks and cannot show that a failure came after a cancel. {@code TracedScope} records no
 * timeout, so a traced scope that timed out is never {@link EndedBy#DEADLINE}, a parent that
 * rethrew its timeout is named as the root cause, and a traced scope, root or nested, that timed
 * out after one of its tasks failed can still have that task named.
 */
final class RunFacts {

  private static final String ALL_UNTIL = "Joiner.allUntil";

  /** A task with the scope it belongs to: task ids are only unique within one scope. */
  record ScopeTask(ScopeRecord scope, TaskRecord task) {}

  /**
   * A task that kept running after its scope was cancelled.
   *
   * @param after the time after cancel, a lower bound when {@code stillRunning}.
   */
  record Stuck(ScopeRecord scope, TaskRecord task, Duration after, boolean stillRunning) {}

  /** What decided when a scope ended. */
  enum EndedBy {
    SETTER,
    DEADLINE,
    FAILURE,
    OWNER,
    UNATTRIBUTED,
    UNFINISHED
  }

  private record TaskKey(long scopeId, long taskId) {}

  private RunFacts() {}

  /**
   * The task the scope's time waited for: the last to complete where all succeeded, or the success
   * that made the joiner cancel a scope that succeeded.
   */
  static Optional<TaskRecord> setter(Run run, ScopeRecord s) {
    long critical = HtmlRenderer.criticalTaskId(s);
    if (critical != -1) return task(s, critical);
    if (RunVerdict.of(run, s) != RunVerdict.SUCCEEDED) return Optional.empty();
    // -1, which no task has, unless the joiner cancelled. The fork that cancelled in onFork has no
    // outcome: it never ran
    return task(s, HtmlRenderer.cancellingTaskId(s))
        .filter(t -> t.outcome() instanceof TaskOutcome.Success);
  }

  /**
   * The root's setter, then the setter of the last scope that task opened, and so on down, as far
   * as there is one.
   */
  static List<ScopeTask> setterChain(Run run) {
    var chain = new ArrayList<ScopeTask>();
    var scope = run.root();
    var setter = setter(run, scope);
    while (setter.isPresent()) {
      chain.add(new ScopeTask(scope, setter.get()));
      var opened = run.children(scope, setter.get());
      if (opened.isEmpty()) break;
      scope = opened.get(opened.size() - 1);
      setter = setter(run, scope);
    }
    return chain;
  }

  static EndedBy endedBy(Run run, ScopeRecord s) {
    if (setter(run, s).isPresent()) return EndedBy.SETTER;
    return switch (RunVerdict.of(run, s)) {
      case TIMED_OUT -> EndedBy.DEADLINE;
      case FAILED, FAILED_WITHOUT_THROWING, FAILED_THROW_UNKNOWN -> EndedBy.FAILURE;
      case CANCELLED -> EndedBy.OWNER;
      case UNFINISHED -> EndedBy.UNFINISHED;
      case SUCCEEDED, CANCELLED_CAUSE_UNKNOWN -> EndedBy.UNATTRIBUTED;
    };
  }

  /**
   * The tasks that are slow after their scope's cancel ({@link SlowCancel#note}) and are not
   * waiting on a slow task in a scope under them, in {@link Run#scopes()} order, then fork order. A
   * slow task below explains one above only if it was still running after the upper scope was
   * cancelled.
   */
  static List<Stuck> stuck(Run run, SlowCancel.Context context) {
    // The latest completion (MAX: none) of any slow task under a scope, and under the scopes a task
    // opened; one pass from the leaves up
    var underScope = new HashMap<Long, Instant>();
    var underTask = new HashMap<TaskKey, Instant>();
    BinaryOperator<Instant> later = (a, b) -> a.isAfter(b) ? a : b;
    var found = new ArrayList<Stuck>();
    var scopes = run.scopes();
    // run.scopes() has every scope before those under it, so this walks it backwards
    for (int i = scopes.size() - 1; i >= 0; i--) {
      var scope = scopes.get(i);
      var latest = underScope.get(scope.scopeId());
      var tasks = scope.tasks();
      for (int t = tasks.size() - 1; t >= 0; t--) {
        var task = tasks.get(t);
        var note = SlowCancel.note(scope, task, context);
        if (note == null || !note.slow()) continue;
        var end = task.completionTime() == null ? Instant.MAX : task.completionTime();
        latest = latest == null ? end : later.apply(latest, end);
        var below = underTask.get(new TaskKey(scope.scopeId(), task.taskId()));
        if (below == null || !below.isAfter(scope.cancelTime())) {
          found.add(new Stuck(scope, task, note.after(), note.stillRunning()));
        }
      }
      var parent = run.parentScope(scope);
      if (latest != null && parent.isPresent()) {
        underScope.merge(parent.get().scopeId(), latest, later);
        underTask.merge(
            new TaskKey(parent.get().scopeId(), scope.parent().taskId()), latest, later);
      }
    }
    Collections.reverse(found);
    return found;
  }

  /**
   * The failure that started the run's failure: the root's earliest, followed down through the
   * nested scopes whose failure its task rethrew. Empty when the root has no failure that can be
   * blamed, when a mirror failed while another answered, and when the recording cannot tell the
   * cause from a task that only rethrew.
   *
   * <p>Also empty when a nested scope on the way down ({@link #explaining}) was cancelled by its
   * deadline ({@code timeout}), whatever failures it holds and whenever they completed: the
   * deadline is what its opener rethrew.
   *
   * <p>Also empty when the root's own deadline cancelled it, whatever failures it or any scope
   * below it holds and whenever they completed, whether or not the root closed and whether or not a
   * task rethrew. The exception is a root {@code Joiner.allUntil}: its {@code join()} returns on
   * timeout, so the deadline is not a failure of the run and its earliest failure is still named. A
   * custom joiner counts as having hit its deadline whether its {@code timeout()} threw or
   * returned, because the recording cannot tell the two apart.
   */
  static Optional<ScopeTask> rootCause(Run run) {
    var root = run.root();
    var failure = earliestBlamable(root);
    if (failure.isEmpty()
        || deadlinePassed(root) && !ALL_UNTIL.equals(root.joiner())
        || JoinThrow.ANY_SUCCESSFUL.equals(root.joiner())
            && JoinThrow.of(run, root) == JoinThrow.NO) {
      return Optional.empty();
    }
    var cause = new ScopeTask(root, failure.get());
    while (true) {
      var explaining = explaining(run, cause);
      if (explaining.isEmpty()) return Optional.of(cause);
      var scope = explaining.get();
      // The task only rethrew what this scope threw, so it is not the cause; nor can one be named
      // if the recording cannot say that it threw, or holds no failure it threw for
      var next = rethrownFailure(scope);
      if (next.isEmpty() || JoinThrow.of(run, scope) == JoinThrow.UNKNOWN) return Optional.empty();
      cause = new ScopeTask(scope, next.get());
    }
  }

  /**
   * The failure in {@code scope} that the task which rethrew its {@code join()} passed on: its
   * {@link #earliestBlamable}, but none where the scope's deadline cancelled it.
   */
  static Optional<TaskRecord> rethrownFailure(ScopeRecord scope) {
    if (deadlinePassed(scope)) return Optional.empty();
    return earliestBlamable(scope);
  }

  /** The scope {@code failed} opened that explains its failure: of several, the last to close. */
  static Optional<ScopeRecord> explaining(Run run, ScopeTask failed) {
    ScopeRecord last = null;
    for (var scope : run.children(failed.scope(), failed.task())) {
      var thrown = JoinThrow.of(run, scope);
      boolean explains =
          thrown == JoinThrow.YES
              || thrown == JoinThrow.UNKNOWN && earliestBlamable(scope).isPresent()
              || timedOut(scope, failed.task());
      if (explains && (last == null || !closedAt(scope).isBefore(closedAt(last)))) last = scope;
    }
    return Optional.ofNullable(last);
  }

  /** Whether the scope's own deadline cancelled it. */
  private static boolean deadlinePassed(ScopeRecord scope) {
    return ScopeCancelledEvent.CAUSE_TIMEOUT.equals(scope.cancelCause());
  }

  private static Instant closedAt(ScopeRecord scope) {
    return scope.closeTime() == null ? Instant.MAX : scope.closeTime();
  }

  /**
   * Whether {@code parent}, a failed task, rethrew the deadline of {@code scope}: {@code join()} of
   * {@code Joiner.allUntil} returns on timeout instead.
   */
  private static boolean timedOut(ScopeRecord scope, TaskRecord parent) {
    return deadlinePassed(scope)
        && !ALL_UNTIL.equals(scope.joiner())
        && scope.closeTime() != null
        && parent.completionTime() != null
        && !parent.completionTime().isBefore(scope.closeTime());
  }

  /**
   * Whether {@code task} completed strictly after its scope's cancel, whatever the cause: the JDK
   * ignores a subtask that completes in a cancelled scope, although its {@code TaskFailed} is
   * recorded.
   */
  static boolean afterCancel(ScopeRecord scope, TaskRecord task) {
    return scope.cancelTime() != null
        && task.completionTime() != null
        && task.completionTime().isAfter(scope.cancelTime());
  }

  /**
   * The first of the scope's failures to complete (ties: first forked), leaving out those {@link
   * #afterCancel}.
   */
  static Optional<TaskRecord> earliestBlamable(ScopeRecord scope) {
    return scope.tasks().stream()
        .filter(t -> t.outcome() instanceof TaskOutcome.Failed)
        .filter(t -> !afterCancel(scope, t))
        .min(
            Comparator.comparing(
                TaskRecord::completionTime, Comparator.nullsLast(Comparator.naturalOrder())));
  }

  private static Optional<TaskRecord> task(ScopeRecord scope, long taskId) {
    return scope.tasks().stream().filter(t -> t.taskId() == taskId).findFirst();
  }
}
