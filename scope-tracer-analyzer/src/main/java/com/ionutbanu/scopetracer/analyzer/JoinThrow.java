package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.util.Optional;

/**
 * Whether {@code join()} threw because a task of a scope failed, or because an {@code
 * anySuccessfulOrThrow} scope forked none ({@link #threwEmpty}): for a JDK joiner its name says,
 * otherwise, for a nested scope, the structure around it.
 *
 * <p>Two limits. For any other joiner the answer is an inference, not a measurement: a parent task
 * that catches the exception and returns reads {@link #NO} although {@code join()} threw, and one
 * that fails for an unrelated reason after a {@code join()} that returned reads {@link #YES}. And a
 * recording made before {@code ScopeCancelled} (0.7.0) or before its {@code cause} (#250) cannot
 * show an interrupted or missing {@code join()}.
 */
enum JoinThrow {
  /** {@code join()} threw the joiner's exception for the scope. */
  YES,
  /** It did not, or no failure counts. */
  NO,
  /** The recording does not say. */
  UNKNOWN;

  private static final String ALL_UNTIL = "Joiner.allUntil";
  private static final String AWAIT_ALL_SUCCESSFUL = "Joiner.awaitAllSuccessfulOrThrow";
  private static final String ALL_SUCCESSFUL = "Joiner.allSuccessfulOrThrow";
  static final String ANY_SUCCESSFUL = "Joiner.anySuccessfulOrThrow";

  static JoinThrow of(Run run, ScopeRecord scope) {
    if (threwEmpty(scope)) return YES;
    if (!hasCountedFailure(scope) || ownerEnded(scope)) return NO;
    // Exact names: an application's own class may contain any of them
    return switch (scope.joiner() == null ? "" : scope.joiner()) {
      case ALL_UNTIL -> NO;
      case AWAIT_ALL_SUCCESSFUL, ALL_SUCCESSFUL -> YES;
      case ANY_SUCCESSFUL -> anySuccessful(scope);
      default -> fromParentTask(run, scope);
    };
  }

  /**
   * Whether {@code scope} is a closed {@code anySuccessfulOrThrow} scope with no tasks, so that
   * {@code join()} had no result to return and threw: not one that its joiner, a timeout or its
   * owner cancelled. One closed without {@code join()} is cancelled by {@code close()}.
   */
  static boolean threwEmpty(ScopeRecord scope) {
    return ANY_SUCCESSFUL.equals(scope.joiner())
        && scope.closeTime() != null
        && scope.tasks().isEmpty()
        && !(scope.cancelTime() != null && CancelCause.isJoiner(scope.cancelCause()))
        && !ScopeCancelledEvent.CAUSE_TIMEOUT.equals(scope.cancelCause())
        && !ownerEnded(scope);
  }

  /**
   * Whether {@code task}'s failure counts: it {@code Failed}, and not after the scope's joiner had
   * cancelled it. The JDK leaves such a subtask {@code UNAVAILABLE}, so the joiner never sees it
   * and {@code join()} does not throw for it, although its {@code TaskFailed} is recorded.
   */
  static boolean counts(ScopeRecord scope, TaskRecord task) {
    if (!(task.outcome() instanceof TaskOutcome.Failed)) return false;
    return scope.cancelTime() == null
        || !CancelCause.isJoiner(scope.cancelCause())
        || task.completionTime() == null
        || !task.completionTime().isAfter(scope.cancelTime());
  }

  static boolean hasCountedFailure(ScopeRecord scope) {
    return scope.tasks().stream().anyMatch(task -> counts(scope, task));
  }

  static boolean hasSuccess(ScopeRecord scope) {
    return scope.tasks().stream().anyMatch(t -> t.outcome() instanceof TaskOutcome.Success);
  }

  /**
   * Whether the owner's {@code close()} cancelled the scope: no {@code join()} returned a result.
   */
  static boolean ownerEnded(ScopeRecord scope) {
    return ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED.equals(scope.cancelCause())
        || ScopeCancelledEvent.CAUSE_CLOSE.equals(scope.cancelCause());
  }

  /** {@link #of} for {@link #ANY_SUCCESSFUL}, with a counted failure and not ended by its owner. */
  static JoinThrow anySuccessful(ScopeRecord scope) {
    // A task that returned after the deadline is recorded as succeeded, and the JDK ignored it
    if (ScopeCancelledEvent.CAUSE_TIMEOUT.equals(scope.cancelCause())) return YES;
    // This joiner cancels only on a success, even one whose event was dropped
    boolean joinerCancelled =
        scope.cancelTime() != null && CancelCause.isJoiner(scope.cancelCause());
    if (joinerCancelled || hasSuccess(scope)) return NO;
    boolean mayHaveSucceeded =
        scope.tasks().stream().anyMatch(t -> t.completionTime() == null && !scope.neverStarted(t));
    return mayHaveSucceeded ? UNKNOWN : YES;
  }

  /** A parent task that failed at or after the scope's close is taken to have rethrown. */
  private static JoinThrow fromParentTask(Run run, ScopeRecord scope) {
    var close = scope.closeTime();
    Optional<TaskRecord> parent = run.parentTask(scope);
    if (close == null || parent.isEmpty()) return UNKNOWN;
    var task = parent.get();
    if (task.completionTime() == null) return UNKNOWN;
    return switch (task.outcome()) {
      case TaskOutcome.Success s -> NO;
      case TaskOutcome.Failed f -> task.completionTime().isBefore(close) ? UNKNOWN : YES;
      case TaskOutcome.Cancelled c -> UNKNOWN;
      case null -> UNKNOWN;
    };
  }
}
