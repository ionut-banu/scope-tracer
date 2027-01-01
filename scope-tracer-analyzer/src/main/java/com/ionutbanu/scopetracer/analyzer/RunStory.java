package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * What happened in one run, as numbered steps in time order: each a time, a kind and the scope and
 * task ids it is about. No sentences: a renderer words them. One exception to the order: a scope's
 * opening comes before every step about that scope, and after its parent's, whatever the recorded
 * times say (#400). A step keeps its recorded time, so times need not rise with the numbers.
 *
 * <p>Limits, those of {@link JoinThrow} and {@link RunFacts}. A parent that catches a nested
 * scope's exception and then fails for its own reason reads as {@link StepKind#RETHROWN}. A dropped
 * completion, fork or cancel event can remove a step or leave {@link Step#afterCancel} false. A
 * recording made before {@code ScopeCancelled} (0.7.0) has no cancel steps and cannot show that a
 * failure came after a cancel. {@code TracedScope} records no cancel for a timeout, so a traced
 * scope that timed out has no {@link StepKind#CANCELLED} step for the deadline.
 */
final class RunStory {

  /** In the order that breaks ties between steps at one time. */
  enum StepKind {
    /** The root opened. */
    OPENED,
    /** A nested scope opened; the cause is the task that opened it. */
    OPENED_NESTED,
    FAILED,
    /** A scope was cancelled; the cause is the cancelling task, where one can be named. */
    CANCELLED,
    /**
     * A task failed because a scope it opened did; the cause is that scope and its earliest failure
     * from before its cancel. No task is named where the scope reached its deadline, even if one of
     * its tasks had already failed, where it forked none, or where its {@code join()} threw with no
     * failed task.
     */
    RETHROWN,
    /** A task kept running after its scope was cancelled ({@link RunFacts#stuck}). */
    IGNORED_CANCEL,
    /** The task that set the time of a scope with more than one task completed. */
    SET_TIME,
    /** The root closed. */
    CLOSED
  }

  /**
   * One step. {@code taskId} is a task of {@code scopeId} and {@code causeTaskId} one of {@code
   * causeScopeId}: task ids are only unique within one scope. An id that does not apply, or that
   * the recording cannot give, is {@code -1}.
   *
   * @param number from 1, in order.
   * @param afterCancel for {@link StepKind#FAILED} and {@link StepKind#RETHROWN}, whether the task
   *     completed after its scope's cancel, so that the JDK ignored it; otherwise false.
   */
  record Step(
      int number,
      Instant at,
      StepKind kind,
      long scopeId,
      long taskId,
      long causeScopeId,
      long causeTaskId,
      boolean afterCancel) {}

  private static final long NONE = -1;

  private static final Comparator<Step> ORDER =
      Comparator.comparing(Step::at)
          .thenComparing(Step::kind)
          .thenComparingLong(Step::scopeId)
          .thenComparingLong(Step::taskId);

  private final Run run;

  /** The steps found so far, not yet numbered. */
  private final List<Step> steps = new ArrayList<>();

  private RunStory(Run run) {
    this.run = run;
  }

  /** The steps of {@code run}; {@code context} says which tasks ignored a cancel. */
  static List<Step> of(Run run, SlowCancel.Context context) {
    var story = new RunStory(run);
    for (var scope : run.scopes()) {
      story.opened(scope);
      story.failures(scope);
      story.cancelled(scope);
      story.setTime(scope);
    }
    for (var stuck : RunFacts.stuck(run, context)) {
      story.add(
          stuck.scope().cancelTime().plus(stuck.after()),
          StepKind.IGNORED_CANCEL,
          stuck.scope().scopeId(),
          stuck.task().taskId());
    }
    var closed = run.root().closeTime();
    if (closed != null) story.add(closed, StepKind.CLOSED, run.root().scopeId(), NONE);
    return story.numbered();
  }

  private void opened(ScopeRecord scope) {
    var parent = run.parentScope(scope);
    // Only the root has no parent in its run
    if (parent.isEmpty()) {
      add(scope.openTime(), StepKind.OPENED, scope.scopeId(), NONE);
      return;
    }
    long opener = run.parentTask(scope).map(TaskRecord::taskId).orElse(NONE);
    add(
        scope.openTime(),
        StepKind.OPENED_NESTED,
        scope.scopeId(),
        NONE,
        parent.get().scopeId(),
        opener,
        false);
  }

  private void failures(ScopeRecord scope) {
    for (var task : scope.tasks()) {
      if (!(task.outcome() instanceof TaskOutcome.Failed) || task.completionTime() == null) {
        continue;
      }
      // A scope that may only have thrown does not make a rethrow
      var threw =
          RunFacts.explaining(run, new RunFacts.ScopeTask(scope, task))
              .filter(child -> JoinThrow.of(run, child) != JoinThrow.UNKNOWN);
      add(
          task.completionTime(),
          threw.isPresent() ? StepKind.RETHROWN : StepKind.FAILED,
          scope.scopeId(),
          task.taskId(),
          threw.map(ScopeRecord::scopeId).orElse(NONE),
          threw.flatMap(RunFacts::rethrownFailure).map(TaskRecord::taskId).orElse(NONE),
          RunFacts.afterCancel(scope, task));
    }
  }

  private void cancelled(ScopeRecord scope) {
    if (scope.cancelTime() == null) return;
    long by = HtmlRenderer.cancellingTaskId(scope);
    add(
        scope.cancelTime(),
        StepKind.CANCELLED,
        scope.scopeId(),
        NONE,
        by == NONE ? NONE : scope.scopeId(),
        by,
        false);
  }

  private void setTime(ScopeRecord scope) {
    if (scope.tasks().size() < 2) return;
    RunFacts.setter(run, scope)
        .ifPresent(
            task -> add(task.completionTime(), StepKind.SET_TIME, scope.scopeId(), task.taskId()));
  }

  /** A step with no cause. */
  private void add(Instant at, StepKind kind, long scopeId, long taskId) {
    add(at, kind, scopeId, taskId, NONE, NONE, false);
  }

  private void add(
      Instant at,
      StepKind kind,
      long scopeId,
      long taskId,
      long causeScopeId,
      long causeTaskId,
      boolean afterCancel) {
    steps.add(new Step(0, at, kind, scopeId, taskId, causeScopeId, causeTaskId, afterCancel));
  }

  /**
   * The sorted steps, each held back until the scopes it names have opened; a scope's opening names
   * its parent as the cause, so it waits for that one. Every scope of the run has an opening step
   * and the scopes are a tree, so none stays held.
   */
  private List<Step> afterOpenings() {
    var ordered = new ArrayList<Step>(steps.size());
    var opened = new HashSet<Long>();
    var held = new HashMap<Long, List<Step>>();
    var next = new ArrayDeque<Step>();
    for (var step : steps) {
      next.add(step);
      while (!next.isEmpty()) {
        var s = next.remove();
        boolean opening = s.kind() == StepKind.OPENED || s.kind() == StepKind.OPENED_NESTED;
        long missing = NONE;
        if (!opening && !opened.contains(s.scopeId())) missing = s.scopeId();
        else if (s.causeScopeId() != NONE && !opened.contains(s.causeScopeId())) {
          missing = s.causeScopeId();
        }
        if (missing != NONE) {
          held.computeIfAbsent(missing, k -> new ArrayList<>()).add(s);
          continue;
        }
        ordered.add(s);
        if (opening) {
          opened.add(s.scopeId());
          var waiting = held.remove(s.scopeId());
          if (waiting != null) next.addAll(waiting);
        }
      }
    }
    return ordered;
  }

  private List<Step> numbered() {
    steps.sort(ORDER);
    var numbered = new ArrayList<Step>(steps.size());
    for (var s : afterOpenings()) {
      numbered.add(
          new Step(
              numbered.size() + 1,
              s.at(),
              s.kind(),
              s.scopeId(),
              s.taskId(),
              s.causeScopeId(),
              s.causeTaskId(),
              s.afterCancel()));
    }
    return List.copyOf(numbered);
  }
}
