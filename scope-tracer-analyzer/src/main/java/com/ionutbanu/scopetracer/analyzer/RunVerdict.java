package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import java.util.function.Supplier;

/**
 * How one scope ended, from its own tasks and cancel; nested scopes have verdicts of their own. A
 * run's verdict is its root's.
 *
 * <p>What the recording says {@code join()} did (#399) is used where it says it. A recording made
 * before that has no sign of a {@code TracedScope}'s deadline: such a scope reads {@link
 * #CANCELLED_CAUSE_UNKNOWN} when its tasks were cancelled, and {@link #SUCCEEDED} or a failed
 * verdict when none were; and the limits of {@link JoinThrow} apply to its failed verdicts.
 */
enum RunVerdict {
  SUCCEEDED,
  /** {@code join()} threw, whether or not a task failed. */
  FAILED,
  /** A task failed and {@code join()} did not throw. */
  FAILED_WITHOUT_THROWING,
  /** A task failed; the recording does not say whether {@code join()} threw: an older one. */
  FAILED_THROW_UNKNOWN,
  /** The scope reached its deadline, whether {@code join()} then returned or threw. */
  TIMED_OUT,
  /** No {@code join()} completed: its owner was interrupted, or closed the scope without one. */
  CANCELLED,
  CANCELLED_CAUSE_UNKNOWN,
  UNFINISHED;

  static RunVerdict of(Run run, ScopeRecord scope) {
    return of(scope, () -> JoinThrow.of(run, scope));
  }

  /**
   * Whether {@code scope} is an {@code anySuccessfulOrThrow} scope that got its answer: a task
   * succeeded and its verdict is {@link #SUCCEEDED}, whatever its other tasks did. Unlike a verdict
   * in general, this one needs nothing from the scopes around it.
   */
  static boolean answered(ScopeRecord scope) {
    return JoinThrow.ANY_SUCCESSFUL.equals(scope.joiner())
        && JoinThrow.hasSuccess(scope)
        && of(scope, () -> JoinThrow.anySuccessful(scope)) == SUCCEEDED;
  }

  private static RunVerdict of(ScopeRecord scope, Supplier<JoinThrow> joinThrow) {
    if (scope.closeTime() == null
        || scope.tasks().stream()
            .anyMatch(t -> t.completionTime() == null && !scope.neverStarted(t))) {
      return UNFINISHED;
    }
    if (JoinThrow.deadlinePassed(scope)) return TIMED_OUT;
    if (JoinThrow.ownerEnded(scope)) return CANCELLED;
    if (JoinThrow.threwEmpty(scope) || scope.join() != null && scope.join().threw()) return FAILED;
    if (JoinThrow.hasCountedFailure(scope)) {
      return switch (joinThrow.get()) {
        case YES -> FAILED;
        case UNKNOWN -> FAILED_THROW_UNKNOWN;
        case NO ->
            JoinThrow.ANY_SUCCESSFUL.equals(scope.joiner()) && JoinThrow.hasSuccess(scope)
                ? SUCCEEDED
                : FAILED_WITHOUT_THROWING;
      };
    }
    // Timeout and the owner's causes are answered above, so only the joiner's cancel is known here
    boolean causeKnown = scope.cancelTime() != null && CancelCause.isJoiner(scope.cancelCause());
    boolean taskCancelled =
        scope.tasks().stream().anyMatch(t -> t.outcome() instanceof TaskOutcome.Cancelled);
    return taskCancelled && !causeKnown ? CANCELLED_CAUSE_UNKNOWN : SUCCEEDED;
  }
}
