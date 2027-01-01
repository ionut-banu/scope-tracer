package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.ionutbanu.scopetracer.analyzer.RunFacts.EndedBy;
import com.ionutbanu.scopetracer.analyzer.RunFacts.ScopeTask;
import com.ionutbanu.scopetracer.analyzer.RunFacts.Stuck;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Setters, what ended each scope, stuck tasks and the root cause of a run. */
class RunFactsTest {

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

  /** A scope opened at 0 ms. */
  private static final class Scope {
    final long id;
    String joiner;
    Integer closeMs = 1000;
    Integer cancelMs;
    Long cancelThread;
    String cause;
    Duration timeout;
    int openMs;
    ScopeRecord.ParentRef parent;
    List<TaskRecord> tasks = List.of();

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

    /** A timeout was set, whether or not it fired. */
    Scope withTimeout() {
      this.timeout = Duration.ofMillis(20);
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
          cause,
          timeout);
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

  private static Optional<TaskRecord> setter(ScopeRecord scope) {
    return RunFacts.setter(run(scope), scope);
  }

  private static EndedBy endedBy(ScopeRecord scope) {
    return RunFacts.endedBy(run(scope), scope);
  }

  /** {@code scopeId:taskId} of each. */
  private static List<String> ids(List<ScopeTask> tasks) {
    return tasks.stream().map(t -> t.scope().scopeId() + ":" + t.task().taskId()).toList();
  }

  private static String cause(ScopeRecord... scopes) {
    return RunFacts.rootCause(run(scopes))
        .map(t -> t.scope().scopeId() + ":" + t.task().taskId())
        .orElse("none");
  }

  private static SlowCancel.Context context(Integer endMs) {
    return new SlowCancel.Context(
        endMs == null ? null : T0.plusMillis(endMs), Duration.ofMillis(100));
  }

  private static List<String> stuck(ScopeRecord... scopes) {
    return RunFacts.stuck(run(scopes), context(5000)).stream()
        .map(t -> t.scope().scopeId() + ":" + t.task().taskId())
        .toList();
  }

  // ── setter ─────────────────────────────────────────────────────────────────

  @Test
  void criticalTaskIsTheSetter() {
    var scope = s(1).of(ok(1, 5), ok(2, 9), ok(3, 7));
    assertThat(setter(scope)).contains(scope.tasks().get(1));
    assertThat(endedBy(scope)).isEqualTo(EndedBy.SETTER);
  }

  @Test
  void anySuccessfulWinnerIsTheSetterEvenAfterAFailure() {
    var scope = s(1).joiner(ANY).cancel(10, JOINER).by(2).of(failed(1, 5), ok(2, 9), ok(3, 20));
    assertThat(setter(scope)).contains(scope.tasks().get(1));
    assertThat(endedBy(scope)).isEqualTo(EndedBy.SETTER);
  }

  @Test
  void aCancellingTaskThatDidNotSucceedIsNotASetter() {
    var scope = s(1).joiner(CUSTOM).cancel(10, JOINER).by(1).of(cancelledTask(1, 9), ok(2, 5));
    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(1);
    assertThat(RunVerdict.of(run(scope), scope)).isEqualTo(RunVerdict.SUCCEEDED);
    assertThat(setter(scope)).isEmpty();
    assertThat(endedBy(scope)).isEqualTo(EndedBy.UNATTRIBUTED);
  }

  @Test
  void theForkThatCancelledInOnForkIsNotASetter() {
    var base = s(1).joiner(CUSTOM).cancel(10, JOINER);
    base.cancelThread = OWNER_THREAD;
    var scope = base.of(ok(1, 5), running(2));
    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(2);
    assertThat(setter(scope)).isEmpty();
    assertThat(endedBy(scope)).isEqualTo(EndedBy.UNATTRIBUTED);
  }

  @Test
  void aCancellingSuccessIsNotTheSetterUnlessTheScopeSucceeded() {
    // FAILED: task 1 failed before the joiner cancelled on task 2's success
    var scope = s(1).joiner(AWAIT_ALL).cancel(10, JOINER).by(2).of(failed(1, 5), ok(2, 9));
    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(2);
    assertThat(setter(scope)).isEmpty();
    assertThat(endedBy(scope)).isEqualTo(EndedBy.FAILURE);
  }

  @Test
  void aCancelThatIsNotTheJoinersHasNoSetter() {
    for (var cause : List.of(TIMEOUT, INTERRUPTED, CLOSE, "later")) {
      var scope = s(1).cancel(10, cause).by(1).of(ok(1, 9));
      assertThat(setter(scope)).as(cause).isEmpty();
    }
  }

  @Test
  void anAnswerThatIsNotRecordedHasNoSetter() {
    var root = s(1).joiner(ANY).of(ok(1, 5), ok(2, 9));
    var returned = CancelFactsTest.joined(root, ScopeClosedEvent.JOIN_RETURNED, null, false);
    for (var scope : List.of(root, returned)) {
      assertThat(setter(scope)).isEmpty();
      assertThat(HtmlRenderer.criticalTaskId(scope)).isEqualTo(-1);
      assertThat(endedBy(scope)).isEqualTo(EndedBy.UNATTRIBUTED);
    }
    var parent = s(2).of(ok(1, 50), ok(2, 20));
    var nested = s(3).joiner(ANY).under(2, 1).of(ok(1, 5), ok(2, 9));
    var run = run(parent, nested);
    assertThat(RunFacts.setter(run, nested)).isEmpty();
    assertThat(HtmlRenderer.criticalTaskId(nested)).isEqualTo(-1);
    assertThat(ids(RunFacts.setterChain(run))).containsExactly("2:1");
  }

  @Test
  void theLoneTaskOfAnAnySuccessfulScopeIsStillTheSetter() {
    var scope = s(1).joiner(ANY).of(ok(1, 5));
    assertThat(setter(scope)).contains(scope.tasks().get(0));
    assertThat(endedBy(scope)).isEqualTo(EndedBy.SETTER);
  }

  // ── ended by ───────────────────────────────────────────────────────────────

  @Test
  void timedOutScopeEndedByDeadline() {
    var scope = s(1).cancel(10, TIMEOUT).of(cancelledTask(1, 12));
    assertThat(setter(scope)).isEmpty();
    assertThat(endedBy(scope)).isEqualTo(EndedBy.DEADLINE);
  }

  @Test
  void eachFailedVerdictEndedByFailure() {
    var thrown = s(1).joiner(AWAIT_ALL).of(failed(1, 5));
    var swallowed = s(1).joiner(ALL_UNTIL).of(failed(1, 5));
    var unknown = s(1).joiner(CUSTOM).of(failed(1, 5));
    for (var scope : List.of(thrown, swallowed, unknown)) {
      assertThat(setter(scope)).isEmpty();
      assertThat(endedBy(scope)).isEqualTo(EndedBy.FAILURE);
    }
  }

  @Test
  void ownerAndUnfinished() {
    assertThat(endedBy(s(1).cancel(10, CLOSE).of(cancelledTask(1, 12)))).isEqualTo(EndedBy.OWNER);
    var open = s(1).close(null).of(ok(1, 5), running(2));
    assertThat(setter(open)).isEmpty();
    assertThat(endedBy(open)).isEqualTo(EndedBy.UNFINISHED);
  }

  @Test
  void unattributedCancelHasNoSetter() {
    var scope = s(1).joiner(ANY).cancel(10, JOINER).of(ok(1, 9), cancelledTask(2, 11));
    assertThat(RunVerdict.of(run(scope), scope)).isEqualTo(RunVerdict.SUCCEEDED);
    assertThat(setter(scope)).isEmpty();
    assertThat(endedBy(scope)).isEqualTo(EndedBy.UNATTRIBUTED);
  }

  @Test
  void unknownCauseAndNoTasksAreUnattributed() {
    var unknown = s(1).of(cancelledTask(1, 5));
    var empty = s(1).of();
    for (var scope : List.of(unknown, empty)) {
      assertThat(setter(scope)).isEmpty();
      assertThat(endedBy(scope)).isEqualTo(EndedBy.UNATTRIBUTED);
    }
  }

  // ── setter chain ───────────────────────────────────────────────────────────

  @Test
  void setterChainDescendsIntoTheLastOpenedChild() {
    var run =
        run(
            s(1).of(ok(1, 5), ok(2, 90)),
            s(3).under(1, 2).open(50).of(ok(1, 60)),
            s(2).under(1, 2).open(10).of(ok(1, 20), ok(2, 30)),
            s(4).under(3, 1).open(51).of(ok(1, 55), ok(2, 58)));
    assertThat(ids(RunFacts.setterChain(run))).containsExactly("1:2", "3:1", "4:2");
  }

  @Test
  void setterChainStopsWhenTheLastScopeHasNoSetter() {
    var run =
        run(
            s(1).of(ok(1, 90)),
            s(2).under(1, 1).open(10).of(ok(1, 20)),
            s(3).under(1, 1).open(50).of());
    assertThat(ids(RunFacts.setterChain(run))).containsExactly("1:1");
  }

  @Test
  void setterChainIsEmptyWithoutARootSetter() {
    var run = run(s(1).of(failed(1, 90)), s(2).under(1, 1).of(ok(1, 20)));
    assertThat(RunFacts.setterChain(run)).isEmpty();
  }

  // ── stuck ──────────────────────────────────────────────────────────────────

  @Test
  void slowIsStrictlyMoreThanTheThresholdWhateverTheOutcome() {
    var scope =
        s(1).cancel(10, JOINER)
            .of(cancelledTask(1, 110), cancelledTask(2, 111), ok(3, 210), failed(4, 310));
    assertThat(RunFacts.stuck(run(scope), context(5000)))
        .containsExactly(
            new Stuck(scope, scope.tasks().get(1), Duration.ofMillis(101), false),
            new Stuck(scope, scope.tasks().get(2), Duration.ofMillis(200), false),
            new Stuck(scope, scope.tasks().get(3), Duration.ofMillis(300), false));
  }

  @Test
  void aTaskStillRunningIsALowerBound() {
    var scope = s(1).close(null).cancel(10, JOINER).of(running(1));
    assertThat(RunFacts.stuck(run(scope), context(510)))
        .containsExactly(new Stuck(scope, scope.tasks().get(0), Duration.ofMillis(500), true));
  }

  @Test
  void parentWaitingOnAStuckChildIsNotStuck() {
    assertThat(
            stuck(
                s(1).cancel(10, JOINER).of(cancelledTask(1, 310)),
                s(2).under(1, 1).cancel(10, JOINER).of(cancelledTask(1, 300))))
        .containsExactly("2:1");
  }

  @Test
  void parentIsStuckWhenTheChildIsNotSlow() {
    assertThat(
            stuck(
                s(1).cancel(10, JOINER).of(cancelledTask(1, 111)),
                s(2).under(1, 1).cancel(10, JOINER).of(cancelledTask(1, 109))))
        .containsExactly("1:1");
  }

  @Test
  void onlyTheInnermostOfThreeSlowLevels() {
    assertThat(
            stuck(
                s(1).cancel(10, JOINER).of(cancelledTask(1, 400)),
                s(2).under(1, 1).cancel(10, JOINER).of(cancelledTask(1, 390)),
                s(3).under(2, 1).cancel(10, JOINER).of(cancelledTask(1, 380))))
        .containsExactly("3:1");
  }

  @Test
  void aSlowTaskTwoScopesDownExplainsThroughAMiddleWithNone() {
    assertThat(
            stuck(
                s(1).cancel(10, JOINER).of(cancelledTask(1, 400)),
                s(2).under(1, 1).of(ok(1, 390)),
                s(3).under(2, 1).cancel(10, JOINER).of(cancelledTask(1, 380))))
        .containsExactly("3:1");
  }

  @Test
  void aTaskUnderAScopeWhoseForkingTaskWasDroppedStillExplains() {
    assertThat(
            stuck(
                s(1).cancel(10, JOINER).of(cancelledTask(1, 400)),
                s(2).under(1, 1).of(),
                s(3).under(2, 9).cancel(10, JOINER).of(cancelledTask(1, 380))))
        .containsExactly("3:1");
  }

  @Test
  void aScopeAnotherTaskOpenedDoesNotExplain() {
    assertThat(
            stuck(
                s(1).cancel(10, JOINER).of(cancelledTask(1, 400), ok(2, 390)),
                s(2).under(1, 2).cancel(10, JOINER).of(cancelledTask(1, 380))))
        .containsExactly("1:1", "2:1");
  }

  @Test
  void aNestedOverrunThatEndedBeforeTheOuterCancelDoesNotExplain() {
    // At the cancel exactly is not after it
    for (int end : new int[] {150, 200}) {
      assertThat(
              stuck(
                  s(1).cancel(200, JOINER).of(cancelledTask(1, 500)),
                  s(2).under(1, 1).cancel(10, JOINER).of(cancelledTask(1, end))))
          .containsExactly("1:1", "2:1");
    }
    assertThat(
            stuck(
                s(1).cancel(200, JOINER).of(cancelledTask(1, 500)),
                s(2).under(1, 1).cancel(10, JOINER).of(cancelledTask(1, 201))))
        .containsExactly("2:1");
  }

  @Test
  void theLatestSlowTaskBelowDecides() {
    assertThat(
            stuck(
                s(1).cancel(200, JOINER).of(cancelledTask(1, 500)),
                s(2).under(1, 1).cancel(10, JOINER).of(ok(1, 150), ok(2, 300)),
                s(3).under(1, 1).open(5).cancel(10, JOINER).of(ok(1, 160))))
        .containsExactly("2:1", "2:2", "3:1");
  }

  @Test
  void aNestedTaskStillRunningExplains() {
    assertThat(
            stuck(
                s(1).close(null).cancel(200, JOINER).of(running(1)),
                s(2).under(1, 1).close(null).cancel(10, JOINER).of(running(1))))
        .containsExactly("2:1");
  }

  @Test
  void stuckIsInRunOrderThenForkOrder() {
    assertThat(
            stuck(
                s(1).cancel(10, JOINER).of(ok(1, 5), ok(2, 300), ok(3, 300)),
                s(3).under(1, 2).open(1).cancel(10, JOINER).of(ok(1, 5)),
                s(2).under(1, 1).open(2).cancel(10, JOINER).of(ok(1, 300), ok(2, 300))))
        .containsExactly("1:2", "1:3", "2:1", "2:2");
  }

  @Test
  void noneWithoutACancelOrForANeverStartedFork() {
    assertThat(stuck(s(1).of(ok(1, 900)))).isEmpty();
    var late = RepeatedScopeStatsTest.task(1, "t", null, 20, null, null);
    assertThat(stuck(s(1).cancel(10, JOINER).of(late))).isEmpty();
  }

  // ── root cause ─────────────────────────────────────────────────────────────

  @Test
  void theEarliestFailureThenTheFirstForked() {
    assertThat(cause(s(1).of(failed(1, 9), failed(2, 5), ok(3, 1)))).isEqualTo("1:2");
    assertThat(cause(s(1).of(failed(1, 5), failed(2, 5)))).isEqualTo("1:1");
    var noTime = new TaskRecord(1, "t", "w", 101, T0, null, RepeatedScopeStatsTest.failure());
    assertThat(cause(s(1).cancel(10, JOINER).of(noTime, failed(2, 5)))).isEqualTo("1:2");
    assertThat(cause(s(1).cancel(10, JOINER).of(noTime))).isEqualTo("1:1");
  }

  @Test
  void aRootWithoutFailureHasNoCause() {
    assertThat(cause(s(1).of(ok(1, 90)), s(2).under(1, 1).joiner(AWAIT_ALL).of(failed(1, 5))))
        .isEqualTo("none");
  }

  @Test
  void aFailureAfterTheCancelIsNotBlamedWhateverTheCause() {
    for (var c : Arrays.asList(JOINER, null, TIMEOUT, INTERRUPTED, CLOSE, "later")) {
      assertThat(cause(s(1).cancel(10, c).of(failed(1, 11)))).as("%s", c).isEqualTo("none");
      // The root's own deadline clears the cause even for a failure from before it
      assertThat(cause(s(1).cancel(10, c).of(failed(1, 10))))
          .as("%s", c)
          .isEqualTo(TIMEOUT.equals(c) ? "none" : "1:1");
    }
  }

  @Test
  void aMirrorThatFailedWhileAnotherAnsweredIsNotACause() {
    assertThat(cause(s(1).joiner(ANY).of(failed(1, 5), ok(2, 9)))).isEqualTo("none");
    assertThat(cause(s(1).joiner(ANY).of(failed(1, 5), failed(2, 9)))).isEqualTo("1:1");
    // UNKNOWN is not NO
    assertThat(cause(s(1).joiner(ANY).of(failed(1, 5), running(2)))).isEqualTo("1:1");
    // Another joiner that did not throw still has a cause
    assertThat(cause(s(1).joiner(ALL_UNTIL).of(failed(1, 5)))).isEqualTo("1:1");
  }

  @Test
  void rootCauseIsInTheNestedScope() {
    for (var joiner : List.of(AWAIT_ALL, CUSTOM)) {
      assertThat(
              cause(
                  s(1).of(failed(1, 90)),
                  s(2).under(1, 1).joiner(joiner).close(50).of(failed(1, 30), failed(2, 20))))
          .isEqualTo("2:2");
    }
  }

  @Test
  void itGoesDownAtAnyDepth() {
    assertThat(
            cause(
                s(1).of(failed(1, 90)),
                s(2).under(1, 1).joiner(AWAIT_ALL).close(80).of(failed(1, 70)),
                s(3).under(2, 1).joiner(AWAIT_ALL).close(60).of(failed(1, 50))))
        .isEqualTo("3:1");
  }

  @Test
  void aChildThatSucceededOrSwallowedDoesNotExplain() {
    assertThat(
            cause(
                s(1).of(failed(1, 90)),
                s(2).under(1, 1).joiner(AWAIT_ALL).close(30).of(ok(1, 20)),
                s(3).under(1, 1).joiner(ALL_UNTIL).close(50).of(failed(1, 40))))
        .isEqualTo("1:1");
  }

  @Test
  void anUnknownChildWithAFailureGivesNoCause() {
    // The parent failed before the child closed, so the recording cannot say whether it threw
    var parent = s(1).of(failed(1, 40));
    var child = s(2).under(1, 1).joiner(CUSTOM).close(50);
    assertThat(cause(parent, child.of(failed(1, 30)))).isEqualTo("none");
    assertThat(cause(parent, child.of(ok(1, 30)))).isEqualTo("1:1");
    // A failure the child's cancel makes unblamable does not make it explain
    assertThat(cause(parent, child.cancel(20, "later").of(failed(1, 30)))).isEqualTo("1:1");
  }

  @Test
  void aTimedOutChildWithoutABlamableFailureGivesNoCause() {
    for (var joiner : Arrays.asList(AWAIT_ALL, CUSTOM, null)) {
      var child = s(2).under(1, 1).joiner(joiner).cancel(20, TIMEOUT).close(50);
      // failed at the child's close, or after it
      for (int end : new int[] {50, 60}) {
        var parent = s(1).of(failed(1, end));
        assertThat(cause(parent, child.of(failed(1, 30)))).isEqualTo("none");
        assertThat(cause(parent, child.of(cancelledTask(1, 30)))).isEqualTo("none");
        assertThat(cause(parent, child.of(failed(1, 10)))).isEqualTo("none");
      }
    }
  }

  @Test
  void whatDoesNotCountAsTimedOut() {
    var parent = s(1).of(failed(1, 60));
    var quiet = cancelledTask(1, 30);
    // join() of allUntil returns on timeout
    var allUntil = s(2).under(1, 1).joiner(ALL_UNTIL).cancel(20, TIMEOUT).close(50);
    assertThat(cause(parent, allUntil.of(quiet))).isEqualTo("1:1");
    var otherCause = s(2).under(1, 1).cancel(20, JOINER).close(50);
    assertThat(cause(parent, otherCause.of(quiet))).isEqualTo("1:1");
    var closedLater = s(2).under(1, 1).cancel(20, TIMEOUT).close(61);
    assertThat(cause(parent, closedLater.of(quiet))).isEqualTo("1:1");
    var open = s(2).under(1, 1).cancel(20, TIMEOUT).close(null);
    assertThat(cause(parent, open.of(quiet))).isEqualTo("1:1");
  }

  @Test
  void aDeadlineWhoseLosersThrowHasNoCauseAtTheRoot() {
    assertThat(cause(s(1).joiner(AWAIT_ALL).cancel(20, TIMEOUT).of(failed(1, 30))))
        .isEqualTo("none");
  }

  @Test
  void ofSeveralExplainingScopesTheLastToClose() {
    var parent = s(1).of(failed(1, 90));
    var first = s(2).under(1, 1).joiner(AWAIT_ALL).open(1);
    var second = s(3).under(1, 1).joiner(AWAIT_ALL).open(2);
    var f = failed(1, 10);
    assertThat(cause(parent, first.close(50).of(f), second.close(40).of(f))).isEqualTo("2:1");
    assertThat(cause(parent, first.close(40).of(f), second.close(50).of(f))).isEqualTo("3:1");
    assertThat(cause(parent, first.close(null).of(f), second.close(50).of(f))).isEqualTo("2:1");
  }

  @Test
  void aNestedDeadlineAfterAFailedMirrorGivesNoCause() {
    var parent = s(1).of(failed(1, 60));
    for (var joiner : Arrays.asList(ANY, CUSTOM, null, AWAIT_ALL)) {
      var child = s(2).under(1, 1).joiner(joiner).cancel(20, TIMEOUT).close(50);
      // the other mirror: cancelled, failed after the cancel, or succeeded after it
      for (var other : List.of(cancelledTask(2, 30), failed(2, 30), ok(2, 30))) {
        assertThat(cause(parent, child.of(failed(1, 10), other)))
            .as("%s %s", joiner, other.outcome())
            .isEqualTo("none");
      }
    }
  }

  @Test
  void aNestedDeadlineTwoLevelsDownGivesNoCause() {
    assertThat(
            cause(
                s(1).of(failed(1, 90)),
                s(2).under(1, 1).joiner(AWAIT_ALL).close(80).of(failed(1, 70)),
                s(3).under(2, 1).joiner(ANY).cancel(20, TIMEOUT).close(50).of(failed(1, 10))))
        .isEqualTo("none");
  }

  @Test
  void aFailureBelowTheTimedOutScopeIsNotNamedEither() {
    assertThat(
            cause(
                s(1).of(failed(1, 90)),
                s(2).under(1, 1).joiner(ANY).cancel(60, TIMEOUT).close(80).of(failed(1, 50)),
                s(3).under(2, 1).joiner(AWAIT_ALL).close(40).of(failed(1, 30))))
        .isEqualTo("none");
  }

  @Test
  void ofTwoScopesOnlyTheLastToCloseDecidesWhetherADeadlineHidesTheCause() {
    var parent = s(1).of(failed(1, 90));
    var timedOut = s(2).under(1, 1).joiner(ANY).cancel(20, TIMEOUT).open(1);
    var threw = s(3).under(1, 1).joiner(AWAIT_ALL).open(2);
    var f = failed(1, 10);
    assertThat(cause(parent, timedOut.close(50).of(f), threw.close(40).of(f))).isEqualTo("none");
    assertThat(cause(parent, timedOut.close(40).of(f), threw.close(50).of(f))).isEqualTo("3:1");
  }

  @Test
  void aNestedScopeCancelledByItsJoinerStillNamesItsFailureWithATimeoutSet() {
    for (var joiner : List.of(AWAIT_ALL, "Joiner.allSuccessfulOrThrow", CUSTOM)) {
      assertThat(
              cause(
                  s(1).of(failed(1, 60)),
                  s(2).under(1, 1)
                      .joiner(joiner)
                      .withTimeout()
                      .cancel(10, JOINER)
                      .close(50)
                      .of(failed(1, 10), cancelledTask(2, 30))))
          .as(joiner)
          .isEqualTo("2:1");
    }
  }

  @Test
  void aNestedAnySuccessfulThatFailedBeforeItsDeadlineNamesItsEarliestFailure() {
    assertThat(
            cause(
                s(1).of(failed(1, 60)),
                s(2).under(1, 1)
                    .joiner(ANY)
                    .withTimeout()
                    .close(50)
                    .of(failed(1, 15), failed(2, 10))))
        .isEqualTo("2:2");
  }

  @Test
  void aNestedAllUntilDeadlineDoesNotExplainEvenWithAFailure() {
    assertThat(
            cause(
                s(1).of(failed(1, 60)),
                s(2).under(1, 1).joiner(ALL_UNTIL).cancel(20, TIMEOUT).close(50).of(failed(1, 10))))
        .isEqualTo("1:1");
  }

  @Test
  void theRootsOwnDeadlineAfterAFailedMirrorGivesNoCause() {
    for (var joiner : Arrays.asList(ANY, CUSTOM, null)) {
      var root = s(1).joiner(joiner).cancel(20, TIMEOUT);
      // the other mirror: cancelled, failed after the cancel, or succeeded after it
      for (var other : List.of(cancelledTask(2, 30), failed(2, 30), ok(2, 30))) {
        assertThat(cause(root.of(failed(1, 10), other)))
            .as("%s %s", joiner, other.outcome())
            .isEqualTo("none");
      }
    }
  }

  @Test
  void theRootsOwnDeadlineGivesNoCauseForAJoinerThatCancelsOnFailure() {
    // Possible only if the timer fires between the task's failure and the joiner's cancel
    for (var joiner : List.of("Joiner.allSuccessfulOrThrow", AWAIT_ALL)) {
      var root = s(1).joiner(joiner).cancel(20, TIMEOUT);
      assertThat(cause(root.of(failed(1, 10), cancelledTask(2, 30)))).as(joiner).isEqualTo("none");
    }
  }

  @Test
  void theRootsOwnDeadlineHidesAFailureRethrownFromBelow() {
    assertThat(
            cause(
                s(1).joiner(AWAIT_ALL).cancel(90, TIMEOUT).of(failed(1, 60)),
                s(2).under(1, 1).joiner(AWAIT_ALL).close(50).of(failed(1, 30))))
        .isEqualTo("none");
  }

  @Test
  void aRootAllUntilDeadlineStillNamesItsEarliestFailure() {
    // join() of allUntil returns on timeout, so the deadline is not a failure of the run
    var root = s(1).joiner(ALL_UNTIL).cancel(20, TIMEOUT);
    assertThat(cause(root.of(failed(1, 15), failed(2, 10), cancelledTask(3, 30)))).isEqualTo("1:2");
  }

  @Test
  void aRootNotCancelledByItsDeadlineStillNamesItsFailureWithATimeoutSet() {
    for (var joiner : List.of(AWAIT_ALL, "Joiner.allSuccessfulOrThrow", CUSTOM)) {
      var root = s(1).joiner(joiner).withTimeout().cancel(10, JOINER);
      assertThat(cause(root.of(failed(1, 10), cancelledTask(2, 30)))).as(joiner).isEqualTo("1:1");
    }
    var any = s(1).joiner(ANY).withTimeout();
    assertThat(cause(any.of(failed(1, 15), failed(2, 10)))).isEqualTo("1:2");
  }

  @Test
  void theRootsOwnDeadlineWithEventsMissing() {
    var mirrors = new TaskRecord[] {failed(1, 10), cancelledTask(2, 30)};
    // No ScopeCancelled: nothing says there was a deadline
    assertThat(cause(s(1).joiner(ANY).of(mirrors))).isEqualTo("1:1");
    assertThat(cause(s(1).joiner(ANY).cancel(20, TIMEOUT).close(null).of(mirrors)))
        .isEqualTo("none");
  }

  @Test
  void aNestedDeadlineWithEventsMissing() {
    var parent = s(1).of(failed(1, 60));
    var mirrors = new TaskRecord[] {failed(1, 10), cancelledTask(2, 30)};
    // No ScopeCancelled: nothing says there was a deadline
    var noCancel = s(2).under(1, 1).joiner(ANY).close(50);
    assertThat(cause(parent, noCancel.of(mirrors))).isEqualTo("2:1");
    var noClose = s(2).under(1, 1).joiner(ANY).cancel(20, TIMEOUT).close(null);
    assertThat(cause(parent, noClose.of(mirrors))).isEqualTo("none");
  }

  // ── size ───────────────────────────────────────────────────────────────────

  /** A chain of {@code n} scopes, each opened by the one task of the one above. */
  private static Run chain(int n, java.util.function.BiFunction<Scope, Integer, ScopeRecord> make) {
    var scopes = new ArrayList<ScopeRecord>(n);
    for (int i = 1; i <= n; i++) {
      var scope = s(i).open(i).close(10 * n - i);
      if (i > 1) scope.under(i - 1, 1);
      scopes.add(make.apply(scope, i));
    }
    return run(scopes.toArray(ScopeRecord[]::new));
  }

  @Test
  void aDeepChainOfSettersAndFailuresDoesNotOverflow() {
    int n = 10_000;
    var succeeded = chain(n, (scope, i) -> scope.of(ok(1, 10 * n - i)));
    var failing = chain(n, (scope, i) -> scope.joiner(AWAIT_ALL).of(failed(1, 10 * n - i)));

    assertThat(RunFacts.setterChain(succeeded)).hasSize(n);
    var last = succeeded.scopes().get(n - 1);
    assertThat(RunFacts.setter(succeeded, last)).isPresent();
    assertThat(RunFacts.endedBy(succeeded, last)).isEqualTo(EndedBy.SETTER);
    assertThat(RunFacts.rootCause(failing).orElseThrow().scope().scopeId()).isEqualTo(n);
  }

  @Test
  void stuckOnADeepChainDoesNotRescanEachSubtree() {
    int n = 100_000;
    var run = chain(n, (scope, i) -> scope.cancel(1, JOINER).of(ok(1, 10 * n)));
    var found =
        assertTimeoutPreemptively(
            Duration.ofSeconds(20),
            () ->
                RunFacts.stuck(
                    run, new SlowCancel.Context(T0.plusMillis(10 * n), Duration.ofNanos(1))));
    assertThat(found).extracting(t -> t.scope().scopeId()).containsExactly((long) n);
  }

  // ── recordings ─────────────────────────────────────────────────────────────

  private static Path recordings() throws URISyntaxException {
    return Path.of(RunFactsTest.class.getResource("/recordings").toURI());
  }

  private static EndedBy endedBy(List<Run> runs, String name) {
    for (var run : runs) {
      for (var scope : run.scopes()) {
        if (scope.name().equals(name)) return RunFacts.endedBy(run, scope);
      }
    }
    throw new AssertionError(name);
  }

  private static Run runOf(List<Run> runs, String name) {
    return runs.stream()
        .filter(r -> r.scopes().stream().anyMatch(x -> x.name().equals(name)))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void v020LegacyFailing() throws Exception {
    var runs = Run.of(JfrParser.parse(recordings().resolve("v0.2.0-nested-and-failed.jfr")));
    assertThat(endedBy(runs, "legacy-failing")).isEqualTo(EndedBy.FAILURE);
    assertThat(RunFacts.rootCause(runOf(runs, "legacy-failing"))).isPresent();
  }

  @Test
  void v070CancelCause() throws Exception {
    var runs = Run.of(JfrParser.parse(recordings().resolve("v0.7.0-cancel-cause.jfr")));
    assertThat(endedBy(runs, "fail-fast")).isEqualTo(EndedBy.FAILURE);
    assertThat(RunFacts.rootCause(runOf(runs, "fail-fast"))).isPresent();
    assertThat(endedBy(runs, "interrupted-owner")).isEqualTo(EndedBy.OWNER);
    assertThat(endedBy(runs, "no-join")).isEqualTo(EndedBy.OWNER);
  }

  @Test
  void everyRecordingGoesThroughEveryMethod() throws Exception {
    List<Path> files;
    try (var list = Files.list(recordings())) {
      files = list.filter(f -> f.toString().endsWith(".jfr")).toList();
    }
    assertThat(files).isNotEmpty();
    for (var file : files) {
      var model = JfrParser.parse(file);
      for (var run : Run.of(model)) {
        for (var scope : run.scopes()) {
          assertThat(RunFacts.setter(run, scope)).isNotNull();
          assertThat(RunFacts.endedBy(run, scope)).as("%s %s", file, scope.name()).isNotNull();
        }
        assertThat(RunFacts.setterChain(run)).isNotNull();
        assertThat(RunFacts.stuck(run, SlowCancel.Context.of(model))).isNotNull();
        assertThat(RunFacts.rootCause(run)).isNotNull();
      }
    }
  }

  @Test
  void anEmptyAnySuccessfulScopeEndedInFailureWithNoRootCause() {
    var root = s(1).joiner(ANY).of();
    assertThat(endedBy(root)).isEqualTo(EndedBy.FAILURE);
    assertThat(cause(root)).isEqualTo("none");
    // Rethrown by the parent task, one and two levels down
    assertThat(cause(s(1).of(failed(1, 90)), s(2).under(1, 1).joiner(ANY).close(50).of()))
        .isEqualTo("none");
    assertThat(
            cause(
                s(1).of(failed(1, 90)),
                s(2).under(1, 1).close(80).of(failed(1, 70)),
                s(3).under(2, 1).joiner(ANY).close(50).of()))
        .isEqualTo("none");
  }
}
