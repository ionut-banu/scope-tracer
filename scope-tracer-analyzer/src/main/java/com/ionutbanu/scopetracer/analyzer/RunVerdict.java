package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.util.function.Supplier;

/**
 * How one scope ended, from its own tasks and cancel; nested scopes have verdicts of their own. A
 * run's verdict is its root's.
 *
 * <p>{@code TracedScope} records no timeout, so a traced scope that timed out reads {@link
 * #CANCELLED_CAUSE_UNKNOWN} when its tasks were cancelled, and {@link #SUCCEEDED} or a failed
 * verdict when none were. The limits of {@link JoinThrow} apply to the failed verdicts.
 */
enum RunVerdict {
  SUCCEEDED,
  /** A task failed and {@code join()} threw, or it {@link JoinThrow#threwEmpty threw with none}. */
  FAILED,
  /** A task failed and {@code join()} did not throw. */
  FAILED_WITHOUT_THROWING,
  /** A task failed; the recording does not say whether {@code join()} threw. */
  FAILED_THROW_UNKNOWN,
  TIMED_OUT,
  /** The owner's {@code close()} cancelled the scope. */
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
    if (ScopeCancelledEvent.CAUSE_TIMEOUT.equals(scope.cancelCause())) return TIMED_OUT;
    if (JoinThrow.ownerEnded(scope)) return CANCELLED;
    if (JoinThrow.threwEmpty(scope)) return FAILED;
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
