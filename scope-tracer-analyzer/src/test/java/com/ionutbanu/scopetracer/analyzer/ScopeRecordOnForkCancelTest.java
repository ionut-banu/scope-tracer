package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link ScopeRecord#cancelledByItsOwnFork(TaskRecord)} and {@link
 * ScopeRecord#neverStarted(TaskRecord)} on hand-built models (#260, spec §2 "Event loss"): the fork
 * whose own {@code onFork} made the joiner cancel, on the owner's thread, is not counted as
 * missing, and nothing else is excused. Every test checks that {@link TraceModel#missingEvents()}
 * and {@link JfrParser#incompleteTasks(TraceModel)} agree.
 */
class ScopeRecordOnForkCancelTest {

  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final Instant CANCEL = T0.plusMillis(10);
  private static final Instant CLOSE = T0.plusMillis(20);
  private static final long OWNER = 1;

  /** Task 1 running and cancelled by the scope's cancel, task 2's own fork cancelled it. */
  @Test
  void theForkThatCancelledInOnForkIsNotCounted() {
    var scope =
        scope(OWNER, OWNER, cancelled(1, T0.plusMillis(1)), incomplete(2, T0.plusMillis(2)));

    assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).isTrue();
    assertThat(scope.neverStarted(task(scope, 2))).isTrue();
    assertThat(scope.notStartedAfterCancel(task(scope, 2))).isFalse();
    assertThat(scope.cancelledByItsOwnFork(task(scope, 1))).isFalse();
    assertThat(scope.neverStarted(task(scope, 1))).isFalse();
    assertCounts(new TraceModel(List.of(scope)), MissingEvents.NONE);
  }

  /** A fork at exactly {@code cancelTime} is the latest fork at or before it. */
  @Test
  void aForkAtCancelTimeIsTheCancellingFork() {
    var scope = scope(OWNER, OWNER, cancelled(1, T0.plusMillis(1)), incomplete(2, CANCEL));

    assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).isTrue();
    assertCounts(new TraceModel(List.of(scope)), MissingEvents.NONE);
  }

  /**
   * Task 2 cancelled in {@code onFork} before the tick, the owner's next fork, task 3, lands on the
   * cancel's tick (#271): task 2 is the cancelling fork and task 3 is excused as never started, so
   * nothing is counted.
   */
  @Test
  void aForkOnTheCancelTickDoesNotMakeTheRealCancellingForkMissing() {
    var scope =
        scope(
            OWNER,
            OWNER,
            cancelled(1, T0.plusMillis(1)),
            incomplete(2, T0.plusMillis(2)),
            incomplete(3, CANCEL));

    assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).isTrue();
    assertThat(scope.cancelledByItsOwnFork(task(scope, 3))).isFalse();
    assertThat(scope.notStartedAfterCancel(task(scope, 3))).isTrue();
    assertThat(scope.neverStarted(task(scope, 2))).isTrue();
    assertThat(scope.neverStarted(task(scope, 3))).isTrue();
    assertCounts(new TraceModel(List.of(scope)), MissingEvents.NONE);
  }

  /**
   * Several forks on the tick: the owner forked tasks 3 and 4 after the cancel, all on its tick.
   * Tasks 3 and 4 are excused as never started, task 2 as the cancelling fork.
   */
  @Test
  void severalForksOnTheTickAreAllExcused() {
    var scope =
        scope(
            OWNER,
            OWNER,
            cancelled(1, T0.plusMillis(1)),
            incomplete(2, T0.plusMillis(2)),
            incomplete(3, CANCEL),
            incomplete(4, CANCEL));

    assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).isTrue();
    assertCounts(new TraceModel(List.of(scope)), MissingEvents.NONE);
  }

  /**
   * The tick's fork is the cancelling one when the fork before it ran: a task with a completion did
   * not cancel, so it is not taken, and the earlier fork with no completion elsewhere is still
   * counted.
   */
  @Test
  void aCompletedForkBeforeTheTickIsNotTakenForTheCancellingFork() {
    var scope =
        scope(
            OWNER,
            OWNER,
            incomplete(1, T0.plusMillis(1)),
            cancelled(2, T0.plusMillis(2)),
            incomplete(3, CANCEL));

    assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).isFalse();
    assertThat(scope.cancelledByItsOwnFork(task(scope, 3))).isTrue();
    assertCounts(new TraceModel(List.of(scope)), new MissingEvents(0, 0, 1, 0, 0, 0));
  }

  /** Tasks 1 and 2 forked before the cancel, neither with a completion: exactly task 2 excused. */
  @Test
  void anEarlierForkWithoutCompletionIsStillCounted() {
    var scope =
        scope(OWNER, OWNER, incomplete(1, T0.plusMillis(1)), incomplete(2, T0.plusMillis(2)));

    assertThat(scope.cancelledByItsOwnFork(task(scope, 1))).isFalse();
    assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).isTrue();
    assertCounts(new TraceModel(List.of(scope)), new MissingEvents(0, 0, 1, 0, 0, 0));
  }

  /** The latest fork before the cancel has a completion: the earlier task is still counted. */
  @Test
  void whenTheLatestForkHasACompletionNothingIsExcused() {
    var scope =
        scope(
            OWNER,
            OWNER,
            incomplete(1, T0.plusMillis(1)),
            new TaskRecord(
                2,
                null,
                "w",
                12,
                T0.plusMillis(2),
                T0.plusMillis(15),
                new TaskOutcome.Cancelled()));

    assertThat(scope.tasks()).noneMatch(scope::cancelledByItsOwnFork);
    assertCounts(new TraceModel(List.of(scope)), new MissingEvents(0, 0, 1, 0, 0, 0));
  }

  /**
   * An {@code onComplete} cancel, on a task's thread: the task with no completion forked before the
   * cancel is counted, whether a task of the scope ran on the cancel thread or none did.
   */
  @Test
  void aCancelOnAThreadOtherThanTheOwnersExcusesNothing() {
    var failing =
        new TaskRecord(
            1,
            null,
            "w",
            11,
            T0.plusMillis(1),
            CANCEL,
            new TaskOutcome.Failed("java.lang.IllegalStateException", "x", null));
    var withTaskOnIt = scope(OWNER, 11L, failing, incomplete(2, T0.plusMillis(2)));
    var withNoTaskOnIt = scope(OWNER, 99L, incomplete(2, T0.plusMillis(2)));

    for (var scope : List.of(withTaskOnIt, withNoTaskOnIt)) {
      assertThat(scope.tasks()).noneMatch(scope::cancelledByItsOwnFork);
      assertThat(scope.tasks()).noneMatch(scope::neverStarted);
      assertCounts(new TraceModel(List.of(scope)), new MissingEvents(0, 0, 1, 0, 0, 0));
    }
  }

  /** A {@code ScopeCancelled} with no thread: {@code cancelThreadId} is null. */
  @Test
  void aCancelWithNoThreadExcusesNothing() {
    var scope = scope(OWNER, null, incomplete(2, T0.plusMillis(2)));

    assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).isFalse();
    assertCounts(new TraceModel(List.of(scope)), new MissingEvents(0, 0, 1, 0, 0, 0));
  }

  /** A {@code ScopeOpened} with no thread: {@code ownerThreadId} is -1, as may be the cancel's. */
  @Test
  void anUnknownOwnerThreadExcusesNothing() {
    for (Long cancelThread : new Long[] {-1L, 1L}) {
      var scope = scope(-1, cancelThread, incomplete(2, T0.plusMillis(2)));

      assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).as("%s", cancelThread).isFalse();
      assertCounts(new TraceModel(List.of(scope)), new MissingEvents(0, 0, 1, 0, 0, 0));
    }
  }

  /**
   * No {@code cancelTime}: the {@code ScopeCancelled} was dropped, or the recording is from before
   * 0.7.0. Without a cancel time there is no cancel thread either; a hand-made model with one is
   * still excused nothing.
   */
  @Test
  void noCancelTimeExcusesNothing() {
    for (Long cancelThread : new Long[] {null, OWNER}) {
      var scope =
          new ScopeRecord(
              1,
              "s",
              "main",
              OWNER,
              T0,
              CLOSE,
              List.of(incomplete(2, T0.plusMillis(2))),
              null,
              null,
              cancelThread);

      assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).as("%s", cancelThread).isFalse();
      assertCounts(new TraceModel(List.of(scope)), new MissingEvents(0, 0, 1, 0, 0, 0));
    }
  }

  /** No {@code ScopeClosed}: the task stays under "had not finished". */
  @Test
  void noCloseTimeLeavesTheTaskUnfinished() {
    var scope =
        new ScopeRecord(
            1,
            "s",
            "main",
            OWNER,
            T0,
            null,
            List.of(incomplete(2, T0.plusMillis(2))),
            null,
            CANCEL,
            OWNER);

    assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).isFalse();
    assertCounts(new TraceModel(List.of(scope)), new MissingEvents(1, 1, 0, 0, 0, 0));
  }

  /**
   * The accepted limit: the cancelling fork's {@code TaskForked} and the previous fork's completion
   * were both dropped. The previous fork is then the latest at or before the cancel and is taken
   * for the cancelling one, so nothing is counted, one too few; the recording cannot reveal it.
   */
  @Test
  void aDroppedCancellingForkLeavesThePreviousForkExcused() {
    // task 2, the real cancelling fork, has no TaskForked and so is not in the model
    var scope = scope(OWNER, OWNER, incomplete(1, T0.plusMillis(1)));

    assertThat(scope.cancelledByItsOwnFork(task(scope, 1))).isTrue();
    assertCounts(new TraceModel(List.of(scope)), MissingEvents.NONE);
  }

  /** A task with no {@code forkTime} is never the cancelling fork, and does not hide the one. */
  @Test
  void aTaskWithNoForkTimeIsNeverTheCancellingFork() {
    var noForkTime = new TaskRecord(3, null, null, -1, null, null, null);
    var scope =
        scope(OWNER, OWNER, cancelled(1, T0.plusMillis(1)), incomplete(2, T0.plusMillis(2)));
    var withIt =
        new ScopeRecord(
            1,
            "s",
            "main",
            OWNER,
            T0,
            CLOSE,
            List.of(scope.tasks().get(0), scope.tasks().get(1), noForkTime),
            null,
            CANCEL,
            OWNER);

    assertThat(withIt.cancelledByItsOwnFork(noForkTime)).isFalse();
    assertThat(withIt.neverStarted(noForkTime)).isFalse();
    assertThat(withIt.cancelledByItsOwnFork(task(withIt, 2))).isTrue();
    assertCounts(new TraceModel(List.of(withIt)), new MissingEvents(0, 0, 1, 0, 0, 0));
  }

  /** A task forked after the cancel is not the cancelling fork; #248's rule excuses it instead. */
  @Test
  void aForkAfterTheCancelIsNotTheCancellingFork() {
    var scope =
        scope(OWNER, OWNER, incomplete(1, T0.plusMillis(1)), incomplete(2, CANCEL.plusMillis(1)));

    assertThat(scope.cancelledByItsOwnFork(task(scope, 1))).isTrue();
    assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).isFalse();
    assertThat(scope.notStartedAfterCancel(task(scope, 2))).isTrue();
    assertThat(scope.tasks()).allMatch(scope::neverStarted);
    assertCounts(new TraceModel(List.of(scope)), MissingEvents.NONE);
  }

  /**
   * Two levels: scope A (owner thread 1) cancels in {@code onComplete} for task T, on T's thread
   * 10; T owns scope B, which cancels in {@code onFork} for B's task 2, on thread 10. A's cancel is
   * on its child's owner thread but not its own, so A's task with no completion is counted; only
   * B's task 2 is excused.
   */
  @Test
  void twoLevelsDeepOnlyTheInnerOnForkCancelExcuses() {
    var t = new TaskRecord(1, null, "t", 10, T0.plusMillis(1), CANCEL, failure());
    var a =
        new ScopeRecord(
            1,
            "a",
            "main",
            OWNER,
            T0,
            CLOSE,
            List.of(t, incomplete(2, T0.plusMillis(2))),
            null,
            CANCEL,
            10L);
    var innerCancel = T0.plusMillis(5);
    var b =
        new ScopeRecord(
            2,
            "b",
            "t",
            10,
            T0.plusMillis(2),
            T0.plusMillis(8),
            List.of(
                new TaskRecord(
                    1,
                    null,
                    "u",
                    20,
                    T0.plusMillis(3),
                    T0.plusMillis(6),
                    new TaskOutcome.Cancelled()),
                incomplete(2, T0.plusMillis(4))),
            new ScopeRecord.ParentRef(1, "a", 1),
            innerCancel,
            10L);

    assertThat(a.tasks()).noneMatch(a::cancelledByItsOwnFork);
    assertThat(a.tasks()).noneMatch(a::neverStarted);
    assertThat(b.cancelledByItsOwnFork(task(b, 1))).isFalse();
    assertThat(b.cancelledByItsOwnFork(task(b, 2))).isTrue();
    assertCounts(new TraceModel(List.of(a, b)), new MissingEvents(0, 0, 1, 0, 0, 0));
  }

  /** Two scopes named alike, one cancelled in {@code onFork} and one not, told apart by id. */
  @Test
  void twoScopesWithOneNameAreToldApartByScopeId() {
    var onFork =
        new ScopeRecord(
            1,
            "same",
            "main",
            OWNER,
            T0,
            CLOSE,
            List.of(cancelled(1, T0.plusMillis(1)), incomplete(2, T0.plusMillis(2))),
            null,
            CANCEL,
            OWNER);
    var onComplete =
        new ScopeRecord(
            2,
            "same",
            "main",
            OWNER,
            T0,
            CLOSE,
            List.of(cancelled(1, T0.plusMillis(1)), incomplete(2, T0.plusMillis(2))),
            null,
            CANCEL,
            11L);

    assertThat(onFork.cancelledByItsOwnFork(task(onFork, 2))).isTrue();
    assertThat(onComplete.cancelledByItsOwnFork(task(onComplete, 2))).isFalse();
    assertCounts(new TraceModel(List.of(onFork, onComplete)), new MissingEvents(0, 0, 1, 0, 0, 0));
    assertCounts(new TraceModel(List.of(onComplete, onFork)), new MissingEvents(0, 0, 1, 0, 0, 0));
  }

  // --- the cause of the cancel (#250) ---

  /**
   * An {@code owner-interrupted}, {@code close} or unknown cancel is committed on the owner's
   * thread too, at {@code close()} entry: the fork before it whose completion was dropped is not
   * excused and is counted as missing. The same scope with cause {@code joiner}, or with no cause
   * (built with the constructors from before it), excuses it as before.
   */
  @ParameterizedTest
  @ValueSource(strings = {"owner-interrupted", "close", "timeout-someday", ""})
  void aCancelNotAskedForByTheJoinerExcusesNoFork(String cause) {
    var scope =
        withCause(
            cause,
            scope(OWNER, OWNER, cancelled(1, T0.plusMillis(1)), incomplete(2, T0.plusMillis(2))));

    assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).isFalse();
    assertThat(scope.neverStarted(task(scope, 2))).isFalse();
    assertCounts(new TraceModel(List.of(scope)), new MissingEvents(0, 0, 1, 0, 0, 0));
  }

  @Test
  void aJoinerCancelOrNoCauseStillExcusesTheCancellingFork() {
    var tasks = new TaskRecord[] {cancelled(1, T0.plusMillis(1)), incomplete(2, T0.plusMillis(2))};
    for (var scope :
        List.of(withCause("joiner", scope(OWNER, OWNER, tasks)), scope(OWNER, OWNER, tasks))) {
      assertThat(scope.cancelledByItsOwnFork(task(scope, 2))).as(scope.cancelCause()).isTrue();
      assertCounts(new TraceModel(List.of(scope)), MissingEvents.NONE);
    }
  }

  /**
   * #259's rule under a cause other than the joiner's: a fork at or after the {@code cancelTime}
   * with no completion is not counted, one before it still is. A real program cannot fork after
   * {@code close()} entry; a hand-built model pins the rule.
   */
  @ParameterizedTest
  @ValueSource(strings = {"owner-interrupted", "close", "timeout-someday"})
  void aForkAfterANonJoinerCancelIsNotCountedAndOneBeforeIs(String cause) {
    var scope =
        withCause(
            cause,
            scope(
                OWNER,
                OWNER,
                incomplete(1, T0.plusMillis(1)),
                incomplete(2, CANCEL),
                incomplete(3, CANCEL.plusMillis(2))));

    assertThat(scope.notStartedAfterCancel(task(scope, 1))).isFalse();
    assertThat(scope.notStartedAfterCancel(task(scope, 2))).isTrue();
    assertThat(scope.notStartedAfterCancel(task(scope, 3))).isTrue();
    assertCounts(new TraceModel(List.of(scope)), new MissingEvents(0, 0, 1, 0, 0, 0));
  }

  /** {@code scope} with {@code cancelCause} set. */
  private static ScopeRecord withCause(String cause, ScopeRecord s) {
    return new ScopeRecord(
        s.scopeId(),
        s.name(),
        s.ownerThreadName(),
        s.ownerThreadId(),
        s.openTime(),
        s.closeTime(),
        s.tasks(),
        s.parent(),
        s.cancelTime(),
        s.cancelThreadId(),
        s.joiner(),
        cause);
  }

  // --- helpers ---

  /** {@code missingEvents()} as expected, and the CLI's task count agreeing with it. */
  private static void assertCounts(TraceModel model, MissingEvents expected) {
    var missing = model.missingEvents();
    assertThat(missing).isEqualTo(expected);
    assertThat(JfrParser.incompleteTasks(model))
        .isEqualTo(
            missing.tasksWithoutCompletionInClosedScopes()
                + missing.tasksWithoutCompletionInOpenScopes());
  }

  /** A closed scope cancelled at {@code CANCEL} on {@code cancelThread}. */
  private static ScopeRecord scope(long ownerThread, Long cancelThread, TaskRecord... tasks) {
    return new ScopeRecord(
        1, "s", "main", ownerThread, T0, CLOSE, List.of(tasks), null, CANCEL, cancelThread);
  }

  private static TaskRecord incomplete(long taskId, Instant forkTime) {
    return new TaskRecord(taskId, null, null, -1, forkTime, null, null);
  }

  private static TaskRecord cancelled(long taskId, Instant forkTime) {
    return new TaskRecord(
        taskId,
        null,
        "w",
        10 + taskId,
        forkTime,
        CANCEL.plusMillis(1),
        new TaskOutcome.Cancelled());
  }

  private static TaskOutcome failure() {
    return new TaskOutcome.Failed("java.lang.IllegalStateException", "x", null);
  }

  private static TaskRecord task(ScopeRecord scope, long taskId) {
    return scope.tasks().stream()
        .filter(t -> t.taskId() == taskId)
        .findFirst()
        .orElseThrow(() -> new AssertionError("no task " + taskId + " in " + scope.name()));
  }
}
