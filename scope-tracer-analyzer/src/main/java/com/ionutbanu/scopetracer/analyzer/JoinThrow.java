package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.util.Optional;

/**
 * Whether {@code join()} threw: what the scope's {@code ScopeClosed} recorded (#399, {@link
 * ScopeRecord#join()}), and only where it recorded nothing, an inference. That one says whether it
 * threw because a task of the scope failed, or because an {@code anySuccessfulOrThrow} scope forked
 * none ({@link #threwEmpty}): for a JDK joiner its name says, otherwise, for a nested scope, the
 * structure around it.
 *
 * <p>Two limits of the inference. For any other joiner the answer is an inference, not a
 * measurement: a parent task that catches the exception and returns reads {@link #NO} although
 * {@code join()} threw, and one that fails for an unrelated reason after a {@code join()} that
 * returned reads {@link #YES}. And a recording made before {@code ScopeCancelled} (0.7.0) or before
 * its {@code cause} (#250) cannot show an interrupted or missing {@code join()}.
 */
enum JoinThrow {
  /** {@code join()} threw, other than for an interrupt of its owner. */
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
    if (scope.join() != null) return scope.join().threw() ? YES : NO;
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
   * owner cancelled. One closed without {@code join()} is cancelled by {@code close()}. Where the
   * recording says what {@code join()} did, it must have thrown.
   */
  static boolean threwEmpty(ScopeRecord scope) {
    return ANY_SUCCESSFUL.equals(scope.joiner())
        && scope.closeTime() != null
        && scope.tasks().isEmpty()
        && !(scope.cancelTime() != null && CancelCause.isJoiner(scope.cancelCause()))
        && !deadlinePassed(scope)
        && !ownerEnded(scope)
        && (scope.join() == null || scope.join().threw());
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
   * Whether {@code join()} threw with no failed task to throw for, by the record: the joiner's own
   * {@code result()} did. Never for a deadline or for {@link #threwEmpty}, which have words of
   * their own. A failure from after the scope's cancel is not one the joiner saw.
   */
  static boolean threwItself(ScopeRecord scope) {
    return scope.join() != null
        && scope.join().threw()
        && !deadlinePassed(scope)
        && !threwEmpty(scope)
        && RunFacts.earliestBlamable(scope).isEmpty();
  }

  /**
   * Whether the scope reached its deadline: its timeout cancelled it, or, as the only sign a {@code
   * TracedScope} leaves, its {@code join()} found the deadline passed (#399).
   */
  static boolean deadlinePassed(ScopeRecord scope) {
    return ScopeCancelledEvent.CAUSE_TIMEOUT.equals(scope.cancelCause())
        || scope.join() != null && scope.join().timedOut();
  }

  /**
   * Whether no {@code join()} of the owner completed, so that none gave a result: the recording
   * says that it was interrupted or never called, or that {@code close()} cancelled the scope for
   * that.
   */
  static boolean ownerEnded(ScopeRecord scope) {
    return closeCancelled(scope) || scope.join() != null && scope.join().incomplete();
  }

  /** Whether the owner's {@code close()} cancelled the scope. */
  static boolean closeCancelled(ScopeRecord scope) {
    return ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED.equals(scope.cancelCause())
        || ScopeCancelledEvent.CAUSE_CLOSE.equals(scope.cancelCause());
  }

  /** {@link #of} for {@link #ANY_SUCCESSFUL}, with a counted failure and not ended by its owner. */
  static JoinThrow anySuccessful(ScopeRecord scope) {
    // A task that returned after the deadline is recorded as succeeded, and the JDK ignored it
    if (deadlinePassed(scope)) return YES;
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
