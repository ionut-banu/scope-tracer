package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.RunStory.Step;
import com.ionutbanu.scopetracer.analyzer.RunStory.StepKind;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * The numbered steps of a run. A step reads {@code KIND scope:task causeScope:causeTask @ms}, with
 * {@code -} for an id of {@code -1} and {@code late} for {@code afterCancel}.
 */
class RunStoryTest {

  private static final String ALL_UNTIL = "Joiner.allUntil";
  private static final String AWAIT_ALL = "Joiner.awaitAllSuccessfulOrThrow";
  private static final String ANY = "Joiner.anySuccessfulOrThrow";
  private static final String CUSTOM = "com.acme.MyJoiner";

  private static final String JOINER = ScopeCancelledEvent.CAUSE_JOINER;
  private static final String TIMEOUT = ScopeCancelledEvent.CAUSE_TIMEOUT;
  private static final String INTERRUPTED = ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED;
  private static final String CLOSE = ScopeCancelledEvent.CAUSE_CLOSE;

  private static final long OWNER_THREAD = 1;

  // ── builders ───────────────────────────────────────────────────────────────

  /** A task forked at 1 ms on thread {@code 100 + id}; {@code endMs} null: no completion. */
  private static TaskRecord task(long id, Integer endMs, TaskOutcome outcome) {
    return RepeatedScopeStatsTest.task(id, "t" + id, null, 1, endMs, outcome);
  }

  private static TaskRecord ok(long id, int endMs) {
    return task(id, endMs, new TaskOutcome.Success());
  }

  private static TaskRecord failed(long id, int endMs) {
    return task(id, endMs, RepeatedScopeStatsTest.failure());
  }

  private static TaskRecord cancelledTask(long id, int endMs) {
    return task(id, endMs, new TaskOutcome.Cancelled());
  }

  private static TaskRecord running(long id) {
    return task(id, null, null);
  }

  /** A scope opened at 0 ms and closed at 1000 ms. */
  private static final class Scope {
    final long id;
    String joiner;
    Integer closeMs = 1000;
    Integer cancelMs;
    Long cancelThread;
    String cause;
    int openMs;
    ScopeRecord.ParentRef parent;

    Scope(long id) {
      this.id = id;
    }

    Scope joiner(String joiner) {
      this.joiner = joiner;
      return this;
    }

    Scope open(int openMs) {
      this.openMs = openMs;
      return this;
    }

    Scope close(Integer closeMs) {
      this.closeMs = closeMs;
      return this;
    }

    Scope cancel(int cancelMs, String cause) {
      this.cancelMs = cancelMs;
      this.cause = cause;
      return this;
    }

    /** The thread of task {@code taskId} asked for the cancel. */
    Scope by(long taskId) {
      this.cancelThread = 100 + taskId;
      return this;
    }

    Scope under(long parentId, long taskId) {
      this.parent = new ScopeRecord.ParentRef(parentId, "s", taskId);
      return this;
    }

    ScopeRecord of(TaskRecord... tasks) {
      return new ScopeRecord(
          id,
          "s",
          "main",
          OWNER_THREAD,
          T0.plusMillis(openMs),
          closeMs == null ? null : T0.plusMillis(closeMs),
          List.of(tasks),
          parent,
          cancelMs == null ? null : T0.plusMillis(cancelMs),
          cancelThread,
          joiner,
          cause);
    }
  }

  private static Scope s(long id) {
    return new Scope(id);
  }

  private static Run run(ScopeRecord... scopes) {
    var runs = Run.of(new TraceModel(Arrays.asList(scopes)));
    assertThat(runs).hasSize(1);
    return runs.get(0);
  }

  private static List<Step> steps(ScopeRecord... scopes) {
    return RunStory.of(
        run(scopes), new SlowCancel.Context(T0.plusMillis(2000), Duration.ofMillis(100)));
  }

  private static String id(long id) {
    return id == -1 ? "-" : Long.toString(id);
  }

  private static String text(Step step) {
    return step.kind()
        + " "
        + id(step.scopeId())
        + ":"
        + id(step.taskId())
        + " "
        + id(step.causeScopeId())
        + ":"
        + id(step.causeTaskId())
        + (step.afterCancel() ? " late" : "")
        + " @"
        + Duration.between(T0, step.at()).toMillis();
  }

  private static List<String> story(ScopeRecord... scopes) {
    return steps(scopes).stream().map(RunStoryTest::text).toList();
  }

  /** The steps of the given kinds only. */
  private static List<String> only(List<StepKind> kinds, ScopeRecord... scopes) {
    return steps(scopes).stream()
        .filter(step -> kinds.contains(step.kind()))
        .map(RunStoryTest::text)
        .toList();
  }

  private static List<String> failures(ScopeRecord... scopes) {
    return only(List.of(StepKind.FAILED, StepKind.RETHROWN), scopes);
  }

  // ── what each kind records ─────────────────────────────────────────────────

  @Test
  void theRootOpensAndCloses() {
    assertThat(story(s(1).open(3).close(9).of()))
        .containsExactly("OPENED 1:- -:- @3", "CLOSED 1:- -:- @9");
  }

  @Test
  void aRootWithNoCloseHasNoClosed() {
    assertThat(story(s(1).close(null).of())).containsExactly("OPENED 1:- -:- @0");
  }

  @Test
  void aNestedScopeNamesTheTaskThatOpenedItAsItsCause() {
    assertThat(story(s(1).of(running(7)), s(2).under(1, 7).open(5).close(8).of()))
        .containsExactly("OPENED 1:- -:- @0", "OPENED_NESTED 2:- 1:7 @5", "CLOSED 1:- -:- @1000");
  }

  @Test
  void aNestedScopeWhoseParentTaskIsNotRecordedNamesTheParentScope() {
    assertThat(only(List.of(StepKind.OPENED_NESTED), s(1).of(), s(2).under(1, 7).open(5).of()))
        .containsExactly("OPENED_NESTED 2:- 1:- @5");
  }

  @Test
  void onlyAFailedTaskFails() {
    assertThat(failures(s(1).of(ok(1, 10), failed(2, 20), cancelledTask(3, 30))))
        .containsExactly("FAILED 1:2 -:- @20");
  }

  @Test
  void aFailureAfterItsScopesCancelIsMarkedWhateverTheCause() {
    for (var cause : Arrays.asList(JOINER, null, TIMEOUT, INTERRUPTED, CLOSE, "later")) {
      assertThat(failures(s(1).cancel(10, cause).of(failed(1, 9), failed(2, 10), failed(3, 11))))
          .as("%s", cause)
          .containsExactly("FAILED 1:1 -:- @9", "FAILED 1:2 -:- @10", "FAILED 1:3 -:- late @11");
    }
  }

  @Test
  void aFailureInAScopeWithoutACancelIsNotAfterIt() {
    assertThat(failures(s(1).of(failed(1, 900)))).containsExactly("FAILED 1:1 -:- @900");
  }

  @Test
  void onlyTheScopesOwnCancelCounts() {
    assertThat(
            failures(
                s(1).cancel(10, JOINER).of(running(1)),
                s(2).under(1, 1).joiner(ALL_UNTIL).of(failed(1, 20))))
        .containsExactly("FAILED 2:1 -:- @20");
  }

  @Test
  void aRethrownFailureAfterTheCancelIsMarkedToo() {
    assertThat(
            failures(
                s(1).cancel(10, JOINER).of(failed(1, 60)),
                s(2).under(1, 1).joiner(AWAIT_ALL).close(50).of(failed(1, 40))))
        .containsExactly("FAILED 2:1 -:- @40", "RETHROWN 1:1 2:1 late @60");
  }

  @Test
  void aTaskWhoseChildThrewRethrows() {
    for (var joiner : List.of(AWAIT_ALL, CUSTOM)) {
      assertThat(
              failures(
                  s(1).of(failed(1, 90)),
                  s(2).under(1, 1).joiner(joiner).close(50).of(failed(1, 30))))
          .containsExactly("FAILED 2:1 -:- @30", "RETHROWN 1:1 2:1 @90");
    }
  }

  @Test
  void aTaskWhoseChildTimedOutRethrowsNamingNoTask() {
    // Losers that were cancelled, and losers that threw from their interrupt handlers
    for (var loser : List.of(cancelledTask(1, 30), failed(1, 30))) {
      assertThat(
              only(
                  List.of(StepKind.RETHROWN),
                  s(1).of(failed(1, 60)),
                  s(2).under(1, 1).joiner(AWAIT_ALL).cancel(20, TIMEOUT).close(50).of(loser)))
          .containsExactly("RETHROWN 1:1 2:- @60");
    }
  }

  @Test
  void aNestedDeadlineAfterAFailedMirrorKeepsItsStepsAndNamesNoTask() {
    for (var joiner : Arrays.asList(ANY, CUSTOM, null, AWAIT_ALL)) {
      assertThat(
              only(
                  List.of(StepKind.FAILED, StepKind.CANCELLED, StepKind.RETHROWN),
                  s(1).of(failed(1, 60)),
                  s(2).under(1, 1)
                      .joiner(joiner)
                      .cancel(20, TIMEOUT)
                      .close(50)
                      .of(failed(1, 10), cancelledTask(2, 30))))
          .as("%s", joiner)
          .containsExactly("FAILED 2:1 -:- @10", "CANCELLED 2:- -:- @20", "RETHROWN 1:1 2:- @60");
    }
  }

  @Test
  void aTimedOutRootKeepsTheMirrorsFailureAndTheCancel() {
    assertThat(
            only(
                List.of(StepKind.FAILED, StepKind.CANCELLED),
                s(1).joiner(ANY).cancel(20, TIMEOUT).of(failed(1, 10), cancelledTask(2, 30))))
        .containsExactly("FAILED 1:1 -:- @10", "CANCELLED 1:- -:- @20");
    assertThat(steps(s(1).joiner(ANY).cancel(20, TIMEOUT).of(failed(1, 10), cancelledTask(2, 30))))
        .filteredOn(step -> step.kind() == StepKind.FAILED)
        .noneMatch(Step::afterCancel);
  }

  @Test
  void aTimedOutRootDoesNotChangeARethrowFromBelow() {
    assertThat(
            failures(
                s(1).joiner(AWAIT_ALL).cancel(90, TIMEOUT).of(failed(1, 60)),
                s(2).under(1, 1).joiner(AWAIT_ALL).close(50).of(failed(1, 30))))
        .containsExactly("FAILED 2:1 -:- @30", "RETHROWN 1:1 2:1 @60");
  }

  @Test
  void aRethrowAboveATimedOutScopeStillNamesTheMiddleTask() {
    assertThat(
            failures(
                s(1).of(failed(1, 90)),
                s(2).under(1, 1).joiner(AWAIT_ALL).close(80).of(failed(1, 70)),
                s(3).under(2, 1).joiner(ANY).cancel(20, TIMEOUT).close(50).of(failed(1, 10))))
        .containsExactly("FAILED 3:1 -:- @10", "RETHROWN 2:1 3:- @70", "RETHROWN 1:1 2:1 @90");
  }

  @Test
  void aRethrowNamesTheFailureOfALaterScopeThatDidNotTimeOut() {
    var parent = s(1).of(failed(1, 90));
    var timedOut = s(2).under(1, 1).joiner(ANY).cancel(20, TIMEOUT).open(1);
    var threw = s(3).under(1, 1).joiner(AWAIT_ALL).open(2);
    var f = failed(1, 10);
    var kinds = List.of(StepKind.RETHROWN);
    assertThat(only(kinds, parent, timedOut.close(50).of(f), threw.close(40).of(f)))
        .containsExactly("RETHROWN 1:1 2:- @90");
    assertThat(only(kinds, parent, timedOut.close(40).of(f), threw.close(50).of(f)))
        .containsExactly("RETHROWN 1:1 3:1 @90");
  }

  @Test
  void aChildThatSucceededOrSwallowedDoesNotMakeARethrow() {
    var parent = s(1).of(failed(1, 90));
    var child = s(2).under(1, 1).close(50);
    for (var scope :
        List.of(
            child.joiner(AWAIT_ALL).of(ok(1, 20)),
            child.joiner(ALL_UNTIL).of(failed(1, 20)),
            child.joiner(ANY).of(failed(1, 20), ok(2, 30)),
            child.joiner(ALL_UNTIL).cancel(20, TIMEOUT).of(cancelledTask(1, 30)))) {
      assertThat(only(List.of(StepKind.RETHROWN), parent, scope)).isEmpty();
      assertThat(failures(parent, scope)).contains("FAILED 1:1 -:- @90");
    }
  }

  @Test
  void aChildThatMayHaveThrownDoesNotMakeARethrow() {
    // The parent failed before the child closed, so the recording cannot say whether it threw
    assertThat(
            failures(
                s(1).of(failed(1, 40)),
                s(2).under(1, 1).joiner(CUSTOM).close(50).of(failed(1, 30))))
        .containsExactly("FAILED 2:1 -:- @30", "FAILED 1:1 -:- @40");
  }

  @Test
  void ofSeveralExplainingScopesTheLastToCloseIsNamed() {
    var parent = s(1).of(failed(1, 90));
    var first = s(2).under(1, 1).joiner(AWAIT_ALL).open(1);
    var second = s(3).under(1, 1).joiner(AWAIT_ALL).open(2);
    var f = failed(1, 10);
    var kinds = List.of(StepKind.RETHROWN);
    assertThat(only(kinds, parent, first.close(50).of(f), second.close(40).of(f)))
        .containsExactly("RETHROWN 1:1 2:1 @90");
    assertThat(only(kinds, parent, first.close(40).of(f), second.close(50).of(f)))
        .containsExactly("RETHROWN 1:1 3:1 @90");
    assertThat(only(kinds, parent, first.close(null).of(f), second.close(50).of(f)))
        .containsExactly("RETHROWN 1:1 2:1 @90");
  }

  @Test
  void anUnknownScopeThatClosedLastMakesTheStepFailed() {
    // The custom scope closes after the parent failed: it may have thrown
    var parent = s(1).of(failed(1, 60));
    var threw = s(2).under(1, 1).joiner(AWAIT_ALL).close(40).of(failed(1, 10));
    var unknown = s(3).under(1, 1).joiner(CUSTOM).open(45);
    assertThat(failures(parent, threw, unknown.close(70).of(failed(1, 50))))
        .contains("FAILED 1:1 -:- @60")
        .noneMatch(step -> step.startsWith("RETHROWN"));
    // With no failure to blame it does not explain, so the one that threw does
    assertThat(failures(parent, threw, unknown.close(70).of(ok(1, 50))))
        .contains("RETHROWN 1:1 2:1 @60");
    assertThat(failures(parent, threw, unknown.close(70).cancel(46, "later").of(failed(1, 50))))
        .contains("RETHROWN 1:1 2:1 @60");
  }

  @Test
  void anUnknownScopeThatClosedEarlierDoesNotHideALaterThrow() {
    var parent = s(1).of(failed(1, 90));
    // No close time would be UNKNOWN too, but counts as the last to close
    var unknown = s(2).under(1, 1).joiner(ANY).close(30).of(failed(1, 10), running(2));
    var threw = s(3).under(1, 1).joiner(AWAIT_ALL).open(40).close(50).of(failed(1, 45));
    assertThat(failures(parent, unknown, threw)).contains("RETHROWN 1:1 3:1 @90");
  }

  @Test
  void aRethrowNamesTheEarliestFailureFromBeforeTheCancel() {
    var parent = s(1).of(failed(1, 90));
    var child = s(2).under(1, 1).joiner(AWAIT_ALL).close(50);
    var kinds = List.of(StepKind.RETHROWN);
    assertThat(only(kinds, parent, child.of(failed(1, 30), failed(2, 20))))
        .containsExactly("RETHROWN 1:1 2:2 @90");
    assertThat(only(kinds, parent, child.of(failed(1, 20), failed(2, 20))))
        .containsExactly("RETHROWN 1:1 2:1 @90");
    // A cancel the joiner did not ask for: the later failure counts, but is not blamed
    assertThat(only(kinds, parent, child.cancel(10, "later").of(failed(1, 30))))
        .containsExactly("RETHROWN 1:1 2:- @90");
    assertThat(only(kinds, parent, child.cancel(10, TIMEOUT).of(failed(1, 30))))
        .containsExactly("RETHROWN 1:1 2:- @90");
  }

  @Test
  void anInnermostFailureRethrownTwice() {
    assertThat(
            failures(
                s(1).of(failed(1, 90)),
                s(2).under(1, 1).joiner(AWAIT_ALL).close(80).of(failed(1, 70)),
                s(3).under(2, 1).joiner(AWAIT_ALL).close(60).of(failed(1, 50))))
        .containsExactly("FAILED 3:1 -:- @50", "RETHROWN 2:1 3:1 @70", "RETHROWN 1:1 2:1 @90");
  }

  @Test
  void everyCancelHasAStepNamingTheCancellingTaskWhenThereIsOne() {
    var kinds = List.of(StepKind.CANCELLED);
    assertThat(only(kinds, s(1).cancel(10, JOINER).by(2).of(running(1), failed(2, 10))))
        .containsExactly("CANCELLED 1:- 1:2 @10");
    assertThat(only(kinds, s(1).cancel(10, JOINER).of(failed(2, 10))))
        .containsExactly("CANCELLED 1:- -:- @10");
    for (var cause : Arrays.asList(TIMEOUT, CLOSE, INTERRUPTED, "later")) {
      assertThat(only(kinds, s(1).cancel(10, cause).by(2).of(failed(2, 10))))
          .as("%s", cause)
          .containsExactly("CANCELLED 1:- -:- @10");
    }
  }

  @Test
  void theForkThatCancelledInOnForkIsNamedAndHasNoStepOfItsOwn() {
    // Thread 1 is the owner's
    var scope = s(1).cancel(10, JOINER).by(-99).of(running(1));
    assertThat(story(scope))
        .containsExactly("OPENED 1:- -:- @0", "CANCELLED 1:- 1:1 @10", "CLOSED 1:- -:- @1000");
  }

  @Test
  void aTaskThatKeptRunningAfterTheCancelIgnoredIt() {
    var kinds = List.of(StepKind.IGNORED_CANCEL);
    assertThat(only(kinds, s(1).cancel(10, JOINER).of(ok(1, 500))))
        .containsExactly("IGNORED_CANCEL 1:1 -:- @500");
    // Not slow
    assertThat(only(kinds, s(1).cancel(10, JOINER).of(ok(1, 110)))).isEmpty();
    // Still running: up to the recording's end
    assertThat(only(kinds, s(1).close(null).cancel(10, JOINER).of(running(1))))
        .containsExactly("IGNORED_CANCEL 1:1 -:- @2000");
  }

  @Test
  void aStuckTaskThatThrewBothFailedAndIgnoredTheCancel() {
    assertThat(story(s(1).cancel(10, TIMEOUT).of(failed(1, 500))))
        .containsExactly(
            "OPENED 1:- -:- @0",
            "CANCELLED 1:- -:- @10",
            "FAILED 1:1 -:- late @500",
            "IGNORED_CANCEL 1:1 -:- @500",
            "CLOSED 1:- -:- @1000");
  }

  @Test
  void theSetterSetsTheTimeOfAScopeWithMoreThanOneTask() {
    var kinds = List.of(StepKind.SET_TIME);
    assertThat(only(kinds, s(1).of(ok(1, 30), ok(2, 20)))).containsExactly("SET_TIME 1:1 -:- @30");
    assertThat(only(kinds, s(1).of(ok(1, 30)))).isEmpty();
    // No setter: the scope failed
    assertThat(only(kinds, s(1).of(ok(1, 30), failed(2, 20)))).isEmpty();
  }

  @Test
  void theWinnerSetsTheTimeBeforeTheCancelItCaused() {
    var winner = s(1).joiner(ANY).by(1);
    var kinds = List.of(StepKind.SET_TIME, StepKind.CANCELLED);
    assertThat(only(kinds, winner.cancel(21, JOINER).of(ok(1, 20), cancelledTask(2, 25))))
        .containsExactly("SET_TIME 1:1 -:- @20", "CANCELLED 1:- 1:1 @21");
    // On one tick the order of the kinds decides
    assertThat(only(kinds, winner.cancel(20, JOINER).of(ok(1, 20), cancelledTask(2, 25))))
        .containsExactly("CANCELLED 1:- 1:1 @20", "SET_TIME 1:1 -:- @20");
  }

  @Test
  void noTaskSetsTheTimeWhereTheAnswerIsNotRecorded() {
    assertThat(only(List.of(StepKind.SET_TIME), s(1).joiner(ANY).of(ok(1, 30), ok(2, 20))))
        .isEmpty();
  }

  @Test
  void onlyTheRootCloses() {
    assertThat(only(List.of(StepKind.CLOSED), s(1).of(), s(2).under(1, 1).close(5).of()))
        .containsExactly("CLOSED 1:- -:- @1000");
  }

  // ── order ──────────────────────────────────────────────────────────────────

  @Test
  void theKindsAreInTieOrder() {
    assertThat(StepKind.values())
        .containsExactly(
            StepKind.OPENED,
            StepKind.OPENED_NESTED,
            StepKind.FAILED,
            StepKind.CANCELLED,
            StepKind.RETHROWN,
            StepKind.IGNORED_CANCEL,
            StepKind.SET_TIME,
            StepKind.CLOSED);
  }

  @Test
  void timeComesFirstThenKindThenScopeThenTask() {
    // Scope 3 opened by the first fork comes before scope 2 in the run
    assertThat(
            story(
                s(1).of(running(1), running(2)),
                s(3).under(1, 1).open(5).of(failed(2, 30), failed(1, 30)),
                s(2).under(1, 2).open(5).cancel(30, JOINER).of(failed(1, 40), failed(2, 30))))
        .containsExactly(
            "OPENED 1:- -:- @0",
            "OPENED_NESTED 2:- 1:2 @5",
            "OPENED_NESTED 3:- 1:1 @5",
            "FAILED 2:2 -:- @30",
            "FAILED 3:1 -:- @30",
            "FAILED 3:2 -:- @30",
            "CANCELLED 2:- -:- @30",
            "FAILED 2:1 -:- late @40",
            "CLOSED 1:- -:- @1000");
  }

  @Test
  void theStepsAreNumberedFromOne() {
    var steps =
        steps(s(1).of(failed(1, 90)), s(2).under(1, 1).joiner(AWAIT_ALL).close(50).of(ok(1, 30)));
    assertThat(steps)
        .extracting(Step::number)
        .containsExactlyElementsOf(IntStream.rangeClosed(1, steps.size()).boxed().toList());
    assertThat(steps).hasSize(4);
  }

  @Test
  void anOrderWhosePaymentFails() {
    assertThat(
            story(
                s(1).joiner(AWAIT_ALL)
                    .cancel(51, JOINER)
                    .by(1)
                    .close(70)
                    .of(failed(1, 50), cancelledTask(2, 60)),
                s(2).under(1, 1)
                    .open(2)
                    .joiner(AWAIT_ALL)
                    .cancel(40, JOINER)
                    .by(2)
                    .close(45)
                    .of(cancelledTask(1, 42), failed(2, 40)),
                s(3).under(1, 2).open(3).joiner(AWAIT_ALL).close(20).of(ok(1, 15))))
        .containsExactly(
            "OPENED 1:- -:- @0",
            "OPENED_NESTED 2:- 1:1 @2",
            "OPENED_NESTED 3:- 1:2 @3",
            "FAILED 2:2 -:- @40",
            "CANCELLED 2:- 2:2 @40",
            "RETHROWN 1:1 2:2 @50",
            "CANCELLED 1:- 1:1 @51",
            "CLOSED 1:- -:- @70");
  }

  @Test
  void aSuccessfulRunHasOneSetTimePerScopeWithSeveralTasks() {
    assertThat(
            story(
                s(1).of(ok(1, 50), ok(2, 60)),
                s(2).under(1, 1).open(2).close(45).of(ok(1, 40), ok(2, 30)),
                s(3).under(1, 2).open(3).close(20).of(ok(1, 15))))
        .containsExactly(
            "OPENED 1:- -:- @0",
            "OPENED_NESTED 2:- 1:1 @2",
            "OPENED_NESTED 3:- 1:2 @3",
            "SET_TIME 2:1 -:- @40",
            "SET_TIME 1:2 -:- @60",
            "CLOSED 1:- -:- @1000");
  }

  // ── a scope's events recorded before it opened ─────────────────────────────

  @Test
  void theRootOpensBeforeItIsCancelled() {
    assertThat(story(s(1).open(10).cancel(4, TIMEOUT).of(cancelledTask(1, 12))))
        .containsExactly("OPENED 1:- -:- @10", "CANCELLED 1:- -:- @4", "CLOSED 1:- -:- @1000");
    assertThat(steps(s(1).open(10).cancel(4, TIMEOUT).of()))
        .extracting(Step::number)
        .containsExactly(1, 2, 3);
  }

  @Test
  void aNestedScopeOpensBeforeAllThatIsSaidOfIt() {
    assertThat(
            story(
                s(1).of(failed(1, 45)),
                s(2).under(1, 1)
                    .open(50)
                    .joiner(AWAIT_ALL)
                    .cancel(40, JOINER)
                    .by(2)
                    .of(cancelledTask(1, 46), failed(2, 40))))
        .containsExactly(
            "OPENED 1:- -:- @0",
            "OPENED_NESTED 2:- 1:1 @50",
            "FAILED 2:2 -:- @40",
            "CANCELLED 2:- 2:2 @40",
            "RETHROWN 1:1 2:2 @45",
            "CLOSED 1:- -:- @1000");
  }

  @Test
  void aScopeOpensBeforeThoseItsTasksOpened() {
    assertThat(
            story(
                s(3).under(2, 1).open(20).of(),
                s(1).open(40).of(ok(1, 50)),
                s(2).under(1, 1).open(30).of(ok(1, 45))))
        .containsExactly(
            "OPENED 1:- -:- @40",
            "OPENED_NESTED 2:- 1:1 @30",
            "OPENED_NESTED 3:- 2:1 @20",
            "CLOSED 1:- -:- @1000");
    // Recorded at one time, the parent with the larger id still comes first
    assertThat(story(s(5).of(ok(1, 50)), s(3).under(5, 1).of(ok(1, 45)), s(2).under(3, 1).of()))
        .containsExactly(
            "OPENED 5:- -:- @0",
            "OPENED_NESTED 3:- 5:1 @0",
            "OPENED_NESTED 2:- 3:1 @0",
            "CLOSED 5:- -:- @1000");
  }

  // ── missing events, size and recordings ────────────────────────────────────

  @Test
  void aTaskWithNoCompletionHasNoStep() {
    var noCompletion =
        new TaskRecord(2, "t2", "w", 102, T0.plusMillis(1), null, RepeatedScopeStatsTest.failure());
    assertThat(story(s(1).of(running(1), noCompletion)))
        .containsExactly("OPENED 1:- -:- @0", "CLOSED 1:- -:- @1000");
  }

  @Test
  void aScopeWithNoCancelTimeHasNoCancelledStep() {
    for (var cause : Arrays.asList(null, TIMEOUT, CLOSE)) {
      var scope =
          new ScopeRecord(
              1, "s", "main", 1, T0, T0.plusMillis(9), List.of(), null, null, null, null, cause);
      assertThat(story(scope)).containsExactly("OPENED 1:- -:- @0", "CLOSED 1:- -:- @9");
    }
  }

  @Test
  void aDeepChainDoesNotOverflow() {
    int n = 10_000;
    var scopes = new ArrayList<ScopeRecord>(n);
    for (int i = 1; i <= n; i++) {
      var scope = s(i).joiner(AWAIT_ALL).open(i).close(10 * n - i);
      if (i > 1) scope.under(i - 1, 1);
      scopes.add(scope.of(failed(1, 10 * n - i)));
    }
    assertThat(steps(scopes.toArray(ScopeRecord[]::new)))
        .hasSize(2 * n + 1)
        .filteredOn(step -> step.kind() == StepKind.RETHROWN)
        .hasSize(n - 1);
  }

  private static Path recordings() throws URISyntaxException {
    return Path.of(RunStoryTest.class.getResource("/recordings").toURI());
  }

  @Test
  void v020HasNoCancelSteps() throws Exception {
    var model = JfrParser.parse(recordings().resolve("v0.2.0-nested-and-failed.jfr"));
    var steps =
        Run.of(model).stream()
            .flatMap(run -> RunStory.of(run, SlowCancel.Context.of(model)).stream())
            .toList();
    assertThat(steps)
        .extracting(Step::kind)
        .contains(StepKind.FAILED)
        .doesNotContain(StepKind.CANCELLED, StepKind.IGNORED_CANCEL);
  }

  @Test
  void everyRecordingGoesThrough() throws Exception {
    List<Path> files;
    try (var list = Files.list(recordings())) {
      files = list.filter(f -> f.toString().endsWith(".jfr")).toList();
    }
    assertThat(files).isNotEmpty();
    for (var file : files) {
      var model = JfrParser.parse(file);
      for (var run : Run.of(model)) {
        var steps = RunStory.of(run, SlowCancel.Context.of(model));
        assertThat(steps).isNotEmpty();
        for (var step : steps) {
          assertNames(run, step.scopeId(), step.taskId());
          assertNames(run, step.causeScopeId(), step.causeTaskId());
          assertThat(step.scopeId()).isNotEqualTo(-1);
        }
      }
    }
  }

  /** Each id that is not {@code -1} names a scope of the run, or a task of that scope. */
  private static void assertNames(Run run, long scopeId, long taskId) {
    if (scopeId == -1) {
      assertThat(taskId).isEqualTo(-1);
      return;
    }
    var scope = run.scopes().stream().filter(x -> x.scopeId() == scopeId).findFirst();
    assertThat(scope).isPresent();
    if (taskId != -1) {
      assertThat(scope.get().tasks()).anyMatch(t -> t.taskId() == taskId);
    }
  }

  @Test
  void anEmptyAnySuccessfulScopeIsRethrownNamingNoTask() {
    assertThat(
            failures(
                s(1).of(failed(1, 90)),
                s(2).under(1, 1).close(80).of(failed(1, 70)),
                s(3).under(2, 1).joiner("Joiner.anySuccessfulOrThrow").close(50).of()))
        .containsExactly("RETHROWN 2:1 3:- @70", "RETHROWN 1:1 2:1 @90");
  }
}
