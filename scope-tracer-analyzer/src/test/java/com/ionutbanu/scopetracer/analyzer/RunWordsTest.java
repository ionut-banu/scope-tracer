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
 * One test per row of the headline and step tables of #394. Unless a test is about markup, a
 * sentence is read as its text: tags removed and entities read back.
 */
class RunWordsTest {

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
  private static TaskRecord task(long id, String name, Integer endMs, TaskOutcome outcome) {
    return RepeatedScopeStatsTest.task(id, name, null, 1, endMs, outcome);
  }

  private static TaskRecord ok(long id, int endMs) {
    return task(id, "t" + id, endMs, new TaskOutcome.Success());
  }

  private static TaskOutcome threw(String type, String message) {
    return new TaskOutcome.Failed(type, message, null);
  }

  private static TaskRecord failed(long id, int endMs) {
    return task(id, "t" + id, endMs, threw("java.lang.IllegalStateException", "boom"));
  }

  private static TaskRecord cancelledTask(long id, int endMs) {
    return task(id, "t" + id, endMs, new TaskOutcome.Cancelled());
  }

  private static TaskRecord running(long id) {
    return task(id, "t" + id, null, null);
  }

  /** A scope named {@code s<id>}, opened at 0 ms and closed at 1000 ms, with no joiner. */
  private static final class Scope {
    final long id;
    String name;
    String owner = "main";
    long ownerId = OWNER_THREAD;
    String joiner;
    Integer closeMs = 1000;
    Integer cancelMs;
    Long cancelThread;
    String cause;
    Duration timeout;
    int openMs;
    ScopeRecord.ParentRef parent;

    Scope(long id) {
      this.id = id;
      this.name = "s" + id;
    }

    Scope name(String name) {
      this.name = name;
      return this;
    }

    Scope owner(String owner, long ownerId) {
      this.owner = owner;
      this.ownerId = ownerId;
      return this;
    }

    Scope joiner(String joiner) {
      this.joiner = joiner;
      return this;
    }

    Scope timeout(Duration timeout) {
      this.timeout = timeout;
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

    /** The owner's thread asked for the cancel. */
    Scope byOwner() {
      this.cancelThread = ownerId;
      return this;
    }

    Scope under(long parentId, long taskId) {
      this.parent = new ScopeRecord.ParentRef(parentId, "s", taskId);
      return this;
    }

    ScopeRecord of(TaskRecord... tasks) {
      return new ScopeRecord(
          id,
          name,
          owner,
          ownerId,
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

  /** The words and the steps of one run. */
  private record Told(RunWords words, List<Step> steps) {

    String headline() {
      return text(words.headline());
    }

    String lede() {
      return text(words.lede());
    }

    List<String> all(StepKind kind) {
      return steps.stream().filter(s -> s.kind() == kind).map(s -> text(words.step(s))).toList();
    }

    /** The one step of {@code kind} about scope {@code scopeId}. */
    String step(StepKind kind, long scopeId) {
      var found = steps.stream().filter(s -> s.kind() == kind && s.scopeId() == scopeId).toList();
      assertThat(found).hasSize(1);
      return text(words.step(found.get(0)));
    }
  }

  private static Told told(Run run) {
    var context = new SlowCancel.Context(T0.plusMillis(2000), Duration.ofMillis(100));
    var steps = RunStory.of(run, context);
    return new Told(new RunWords(run, steps, context), steps);
  }

  private static Told told(ScopeRecord... scopes) {
    var runs = Run.of(new TraceModel(Arrays.asList(scopes)));
    assertThat(runs).hasSize(1);
    return told(runs.get(0));
  }

  private static String text(String html) {
    return html.replaceAll("<[^>]*>", "")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&amp;", "&");
  }

  // ── headline and lede: SUCCEEDED ───────────────────────────────────────────

  @Test
  void theFirstAnswerIsNamed() {
    var told =
        told(
            s(1).joiner(ANY)
                .cancel(5, JOINER)
                .by(1)
                .of(ok(1, 5), cancelledTask(2, 6), cancelledTask(3, 6)));

    assertThat(told.headline()).isEqualTo("s1 succeeded in 1.000s");
    assertThat(told.lede()).isEqualTo("t1 answered first, so the other 2 tasks were not needed.");
  }

  @Test
  void theFirstAnswerWithOneOtherTaskIsSingular() {
    var told = told(s(1).joiner(ANY).cancel(5, JOINER).by(1).of(ok(1, 5), cancelledTask(2, 6)));

    assertThat(told.lede()).isEqualTo("t1 answered first, so the other task was not needed.");
  }

  @Test
  void anAnswerWithNoCancelEventIsNotCalledFirst() {
    var told = told(s(1).joiner(ANY).of(ok(1, 5), cancelledTask(2, 6), failed(3, 3)));

    assertThat(told.headline()).isEqualTo("s1 succeeded in 1.000s");
    assertThat(told.lede()).isEqualTo("t1 answered, so the other 2 tasks were not needed.");
  }

  @Test
  void anAnswerFromTheOnlyTaskHasNoOthers() {
    assertThat(told(s(1).joiner(ANY).cancel(5, JOINER).by(1).of(ok(1, 5))).lede())
        .isEqualTo("t1 answered.");
  }

  @Test
  void twoAnswersWithNoWinnerNameNone() {
    assertThat(told(s(1).joiner(ANY).of(ok(1, 5), ok(2, 6))).lede())
        .isEqualTo("It needed one answer and got it.");
  }

  @Test
  void aCancellingSuccessThatAnotherBeatIsNotCalledFirst() {
    var told = told(s(1).joiner(ANY).cancel(7, JOINER).by(2).of(ok(1, 5), ok(2, 6)));

    assertThat(told.lede()).isEqualTo("It needed one answer and got it.");
    assertThat(told.step(StepKind.CANCELLED, 1))
        .isEqualTo("After t2 returns, the joiner of s1 cancels it.");
  }

  @Test
  void whenAllReturnedTheLastOneHeldJoinBack() {
    var told = told(s(1).joiner(AWAIT_ALL).of(ok(1, 5), ok(2, 9)));

    assertThat(told.headline()).isEqualTo("s1 succeeded in 1.000s");
    assertThat(told.lede())
        .isEqualTo("Both tasks returned. t2 finished last, so join() could not return before it.");
  }

  @Test
  void theOnlyTaskReturned() {
    assertThat(told(s(1).of(ok(1, 5))).lede()).isEqualTo("Its one task, t1, returned.");
  }

  @Test
  void aJoinerThatCancelledAfterASuccessIsSaidTo() {
    var told = told(s(1).joiner(ALL_UNTIL).cancel(5, JOINER).by(1).of(ok(1, 5), ok(2, 4)));

    assertThat(told.headline()).isEqualTo("s1 succeeded in 1.000s");
    assertThat(told.lede()).isEqualTo("Its joiner cancelled s1 after t1 returned.");
  }

  @Test
  void aJoinerThatCancelledInOnForkIsSaidTo() {
    var told = told(s(1).joiner(ALL_UNTIL).cancel(5, JOINER).byOwner().of(ok(1, 3), running(2)));

    assertThat(told.lede()).isEqualTo("Its joiner cancelled s1 while t2 was being forked.");
  }

  @Test
  void aScopeWithNoTasksHasNoLede() {
    var told = told(s(1).of());

    assertThat(told.headline()).isEqualTo("s1 succeeded in 1.000s");
    assertThat(told.words().lede()).isEmpty();
  }

  @Test
  void aJoinerCancelThatNamesNoTaskHasNoLede() {
    assertThat(told(s(1).joiner(ALL_UNTIL).cancel(5, JOINER).of(ok(1, 3))).lede()).isEmpty();
  }

  // ── headline and lede: FAILED ──────────────────────────────────────────────

  @Test
  void theRootCauseIsNamed() {
    var told = told(s(1).joiner(AWAIT_ALL).of(failed(1, 5)));

    assertThat(told.headline())
        .isEqualTo("s1 failed because t1 threw IllegalStateException: \"boom\"");
    assertThat(told.words().lede()).isEmpty();
  }

  @Test
  void headlineNamesTheNestedFailure() {
    var told =
        told(
            s(1).joiner(AWAIT_ALL).of(failed(1, 20)),
            s(2).joiner(AWAIT_ALL)
                .under(1, 1)
                .open(2)
                .close(15)
                .of(task(1, "inner", 10, threw("java.io.IOException", "disk"))));

    assertThat(told.headline()).isEqualTo("s1 failed because inner threw IOException: \"disk\"");
    assertThat(told.lede()).isEqualTo("It started in the nested scope s2.");
  }

  @Test
  void aBlankMessageDropsTheColon() {
    var none = task(1, "t1", 5, threw("com.acme.Outer$Oops", null));
    var blank = task(1, "t1", 5, threw("Oops", "  "));

    assertThat(told(s(1).joiner(AWAIT_ALL).of(none)).headline())
        .isEqualTo("s1 failed because t1 threw Outer$Oops");
    assertThat(told(s(1).joiner(AWAIT_ALL).of(blank)).headline())
        .isEqualTo("s1 failed because t1 threw Oops");
  }

  @Test
  void aLongMessageIsCutAndItsLineBreaksBecomeSpaces() {
    var lines = task(1, "t1", 5, threw("E", "a\r\nb\nc"));
    var exactly = task(1, "t1", 5, threw("E", "x".repeat(200)));
    var longer = task(1, "t1", 5, threw("E", "x".repeat(201)));
    var pair = task(1, "t1", 5, threw("E", "x".repeat(199) + "😀"));

    assertThat(told(s(1).joiner(AWAIT_ALL).of(lines)).headline())
        .isEqualTo("s1 failed because t1 threw E: \"a b c\"");
    assertThat(told(s(1).joiner(AWAIT_ALL).of(exactly)).headline())
        .isEqualTo("s1 failed because t1 threw E: \"" + "x".repeat(200) + "\"");
    assertThat(told(s(1).joiner(AWAIT_ALL).of(longer)).headline())
        .isEqualTo("s1 failed because t1 threw E: \"" + "x".repeat(200) + "…\"");
    assertThat(told(s(1).joiner(AWAIT_ALL).of(pair)).headline())
        .isEqualTo("s1 failed because t1 threw E: \"" + "x".repeat(199) + "…\"");
  }

  @Test
  void aFailureWithNoTypeIsAnException() {
    var task = task(1, "t1", 5, threw(null, null));

    assertThat(told(s(1).joiner(AWAIT_ALL).of(task)).headline())
        .isEqualTo("s1 failed because t1 threw an exception");
  }

  private static ScopeRecord[] deadlineBelow(Duration timeout) {
    return new ScopeRecord[] {
      s(1).joiner(AWAIT_ALL).of(failed(1, 30)),
      s(2).joiner(AWAIT_ALL)
          .under(1, 1)
          .open(2)
          .close(25)
          .cancel(20, TIMEOUT)
          .timeout(timeout)
          .of(task(1, "mirror", 10, threw("E", "x")), cancelledTask(2, 21))
    };
  }

  @Test
  void nestedDeadlineAfterAFailedMirror() {
    var told = told(deadlineBelow(Duration.ofMillis(20)));

    assertThat(told.headline())
        .isEqualTo("s1 failed because s2, a scope inside it, reached its 20.00ms deadline");
    assertThat(told.headline()).doesNotContain("mirror");
    assertThat(told.lede()).isEqualTo("1 task was cancelled.");
    assertThat(told.step(StepKind.RETHROWN, 1))
        .isEqualTo("s2 reached its deadline, so join() inside t1 throws and t1 fails.");
  }

  @Test
  void aDeadlineThatIsNotRecordedHasNoDuration() {
    assertThat(told(deadlineBelow(null)).headline())
        .isEqualTo("s1 failed because s2, a scope inside it, reached its deadline");
    assertThat(told(deadlineBelow(Duration.ZERO)).headline())
        .isEqualTo("s1 failed because s2, a scope inside it, reached its deadline");
  }

  @Test
  void headlineNamesNoWrapperWithoutARootCause() {
    // The nested scope may only have thrown: it closed after its parent task failed
    var told =
        told(
            s(1).joiner(AWAIT_ALL).of(failed(1, 5)),
            s(2).joiner(CUSTOM).under(1, 1).open(2).close(15).of(failed(1, 3), running(2)));

    assertThat(told.headline()).isEqualTo("s1 failed");
    assertThat(told.lede()).isEqualTo("The recording does not say which failure caused it.");
  }

  @Test
  void noDeadlineIsBlamedBelowAScopeThatMayNotHaveThrown() {
    var told =
        told(
            s(1).joiner(AWAIT_ALL).of(failed(1, 5)),
            s(2).joiner(CUSTOM).under(1, 1).open(2).close(15).of(failed(1, 4), running(2)),
            s(3).under(2, 1).open(2).close(3).cancel(3, TIMEOUT).of(cancelledTask(1, 3)));

    assertThat(told.headline()).isEqualTo("s1 failed");
  }

  // ── headline and lede: the other failed verdicts ───────────────────────────

  @Test
  void oneFailureThatJoinDidNotThrow() {
    var told = told(s(1).joiner(ALL_UNTIL).of(failed(1, 5), ok(2, 6)));

    assertThat(told.headline())
        .isEqualTo("s1 finished, but t1 failed and s1's join() did not throw");
    assertThat(told.lede()).isEqualTo("The failure shows only where the code checks the subtask.");
  }

  @Test
  void aNestedFailureThatJoinDidNotThrow() {
    var told =
        told(
            s(1).joiner(ALL_UNTIL).of(failed(1, 20)),
            s(2).joiner(AWAIT_ALL).under(1, 1).open(2).close(15).of(failed(1, 10)));

    assertThat(told.headline())
        .isEqualTo("s1 finished, but t1 failed and s1's join() did not throw");
    assertThat(told.lede())
        .isEqualTo(
            "It started in the nested scope s2. The failure shows only where the code checks the"
                + " subtask.");
  }

  @Test
  void severalFailuresThatJoinDidNotThrow() {
    var told = told(s(1).joiner(ALL_UNTIL).of(failed(1, 5), failed(2, 6)));

    assertThat(told.headline())
        .isEqualTo("s1 finished, but 2 tasks failed and its join() did not throw");
    assertThat(told.lede()).isEqualTo("The failures show only where the code checks the subtasks.");
  }

  @Test
  void oneFailureWithNoRootCauseIsNotNamed() {
    var scopes = deadlineBelow(null);
    var told = told(s(1).joiner(ALL_UNTIL).of(failed(1, 30)), scopes[1]);

    assertThat(told.headline())
        .isEqualTo("s1 finished, but a task failed and its join() did not throw");
    assertThat(told.lede())
        .isEqualTo(
            "The failure shows only where the code checks the subtask. 1 task was cancelled.");
  }

  @Test
  void aFailureWhereJoinIsUnknownIsNamed() {
    var told = told(s(1).of(failed(1, 5)));

    assertThat(told.headline()).isEqualTo("t1 failed in s1");
    assertThat(told.lede()).isEqualTo("The recording does not say whether join() threw.");
  }

  @Test
  void aNestedFailureWhereJoinIsUnknownSaysWhereItStarted() {
    var told =
        told(
            s(1).of(failed(1, 20)),
            s(2).joiner(AWAIT_ALL).under(1, 1).open(2).close(15).of(failed(1, 10)));

    assertThat(told.headline()).isEqualTo("t1 failed in s1");
    assertThat(told.lede())
        .isEqualTo(
            "It started in the nested scope s2. The recording does not say whether join() threw.");
  }

  @Test
  void aFailureWhereJoinIsUnknownWithNoRootCauseNamesNoTask() {
    var scopes = deadlineBelow(null);
    var told = told(s(1).of(failed(1, 30)), scopes[1]);

    assertThat(told.headline()).isEqualTo("A task failed in s1");
    assertThat(told.lede())
        .isEqualTo("The recording does not say whether join() threw. 1 task was cancelled.");
  }

  // ── headline and lede: the rest ────────────────────────────────────────────

  private static ScopeRecord timedOut(Duration timeout, TaskRecord... tasks) {
    return s(1).joiner(AWAIT_ALL).cancel(100, TIMEOUT).timeout(timeout).of(tasks);
  }

  @Test
  void aDeadlineNamesWhoWasStillRunning() {
    var told =
        told(
            timedOut(
                Duration.ofMillis(100), ok(1, 5), cancelledTask(2, 101), cancelledTask(3, 102)));

    assertThat(told.headline()).isEqualTo("s1 reached its 100.00ms deadline");
    assertThat(told.lede())
        .isEqualTo("Still running at that point: t2, t3. 2 tasks were cancelled.");
  }

  @Test
  void aDeadlineWithNobodyRunningSaysNothingMore() {
    var told = told(timedOut(null, ok(1, 5)));

    assertThat(told.headline()).isEqualTo("s1 reached its deadline");
    assertThat(told.words().lede()).isEmpty();
  }

  @Test
  void atMostFiveNamesThenHowManyMore() {
    var tasks = IntStream.rangeClosed(1, 7).mapToObj(i -> ok(i, 101)).toArray(TaskRecord[]::new);

    assertThat(told(timedOut(Duration.ZERO, tasks)).lede())
        .isEqualTo("Still running at that point: t1, t2, t3, t4, t5 and 2 more.");
  }

  @Test
  void anInterruptedOwner() {
    var told = told(s(1).cancel(5, INTERRUPTED).of());

    assertThat(told.headline()).isEqualTo("s1 was cancelled");
    assertThat(told.lede()).isEqualTo("Its owner was interrupted.");
  }

  @Test
  void aCloseBeforeJoin() {
    var told = told(s(1).cancel(5, CLOSE).of());

    assertThat(told.headline()).isEqualTo("s1 was cancelled");
    assertThat(told.lede()).isEqualTo("It was closed before join().");
  }

  @Test
  void tasksCancelledWithNoCancelEvent() {
    var told = told(s(1).of(cancelledTask(1, 5)));

    assertThat(told.headline()).isEqualTo("Tasks of s1 were cancelled");
    assertThat(told.lede())
        .isEqualTo(
            "The recording does not say why: it holds no cancel event for s1. A deadline on a"
                + " TracedScope, or a recording made before 0.7.0, looks like this. 1 task was"
                + " cancelled.");
  }

  @Test
  void aCauseThisVersionDoesNotKnow() {
    var told = told(s(1).cancel(3, "quota").of(cancelledTask(1, 5)));

    assertThat(told.headline()).isEqualTo("Tasks of s1 were cancelled");
    assertThat(told.lede())
        .isEqualTo(
            "The recording does not say why: it gives a cause this version does not know (quota)."
                + " 1 task was cancelled.");
  }

  @Test
  void anUnknownCauseIsEscapedInTheLede() {
    var told = told(s(1).cancel(3, "<b>&\"").of(cancelledTask(1, 5)));

    assertThat(told.words().lede()).contains("does not know (&lt;b&gt;&amp;&quot;).");
  }

  @Test
  void aBlankCause() {
    assertThat(told(s(1).cancel(3, " ").of(cancelledTask(1, 5))).lede())
        .isEqualTo("The recording does not say why. 1 task was cancelled.");
  }

  @Test
  void aRunThatDidNotClose() {
    var told = told(s(1).close(null).of(running(1)));

    assertThat(told.headline()).isEqualTo("The recording does not show s1 finishing");
    assertThat(told.lede())
        .isEqualTo(
            "It was still running when the recording was written, or its close event was dropped.");
  }

  @Test
  void aClosedScopeMissingTheEndOfTasks() {
    assertThat(told(s(1).of(running(1), running(2), ok(3, 5))).headline())
        .isEqualTo("s1 closed, but the recording is missing the end of 2 tasks");
    var one = told(s(1).of(running(1)));
    assertThat(one.headline())
        .isEqualTo("s1 closed, but the recording is missing the end of 1 task");
    assertThat(one.words().lede()).isEmpty();
  }

  @Test
  void aForkThatNeverStartedIsNotMissingItsEnd() {
    var told = told(s(1).joiner(ALL_UNTIL).cancel(5, JOINER).byOwner().of(running(1), running(2)));

    assertThat(told.headline())
        .isEqualTo("s1 closed, but the recording is missing the end of 1 task");
  }

  // ── the sentences after the lede ───────────────────────────────────────────

  @Test
  void answeredScopeIsToldAsASuccess() {
    var told =
        told(
            s(1).joiner(ANY)
                .cancel(5, JOINER)
                .by(2)
                .of(failed(1, 3), ok(2, 5), cancelledTask(3, 6)));

    assertThat(told.headline()).isEqualTo("s1 succeeded in 1.000s");
    assertThat(told.lede()).isEqualTo("t2 answered first, so the other 2 tasks were not needed.");
    assertThat(told.headline() + told.lede()).doesNotContain("failed").doesNotContain("cancelled");
  }

  @Test
  void theTasksAnAnsweredScopeDiscardedAreNotCounted() {
    // Task 1 of the answered scope 2 was cancelled, and so was everything under it
    var told =
        told(
            s(1).joiner(AWAIT_ALL).of(ok(1, 50), ok(2, 40)),
            s(2).joiner(ANY)
                .under(1, 1)
                .open(2)
                .close(30)
                .cancel(10, JOINER)
                .by(2)
                .of(cancelledTask(1, 12), ok(2, 10)),
            s(3).under(2, 1).open(3).close(13).of(failed(1, 5), cancelledTask(2, 12)),
            s(4).under(3, 1).open(3).close(5).of(failed(1, 4), cancelledTask(2, 4)));

    assertThat(told.lede())
        .isEqualTo("Both tasks returned. t1 finished last, so join() could not return before it.");
  }

  @Test
  void oneNestedFailureTheRunWentOnAfter() {
    var told =
        told(
            s(1).joiner(AWAIT_ALL).of(ok(1, 50)),
            s(2).joiner(ALL_UNTIL).under(1, 1).open(2).close(30).of(failed(1, 5)));

    assertThat(told.lede())
        .isEqualTo(
            "Its one task, t1, returned. 1 task failed on the way, in s2, and the run went on.");
  }

  @Test
  void nestedFailuresInSeveralScopes() {
    var told =
        told(
            s(1).joiner(AWAIT_ALL).of(ok(1, 50), ok(2, 51)),
            s(2).joiner(ALL_UNTIL).under(1, 1).open(2).close(30).of(failed(1, 5)),
            s(3).joiner(ALL_UNTIL).under(1, 2).open(2).close(30).of(failed(1, 5), failed(2, 6)));

    assertThat(told.lede())
        .isEqualTo(
            "Both tasks returned. t2 finished last, so join() could not return before it. 3 tasks"
                + " failed on the way, in 2 nested scopes, and the run went on.");
  }

  @Test
  void aFailureAfterItsScopesCancelIsNotCounted() {
    var told =
        told(
            s(1).joiner(AWAIT_ALL).of(ok(1, 50)),
            s(2).joiner(ALL_UNTIL)
                .under(1, 1)
                .open(2)
                .close(30)
                .cancel(5, JOINER)
                .of(failed(1, 8)));

    assertThat(told.lede()).isEqualTo("Its one task, t1, returned.");
  }

  @Test
  void theFailedMirrorOfAnAnsweredNestedScopeIsNotCounted() {
    var told =
        told(
            s(1).joiner(AWAIT_ALL).of(ok(1, 50)),
            s(2).joiner(ANY).under(1, 1).open(2).close(30).of(failed(1, 3), ok(2, 5)));

    assertThat(told.lede()).isEqualTo("Its one task, t1, returned.");
  }

  @Test
  void anAnsweredRootReportsNoCancelledTasksUnderItsWinner() {
    var told =
        told(
            s(1).joiner(ANY).cancel(40, JOINER).by(1).of(ok(1, 30), cancelledTask(2, 41)),
            s(2).joiner(ALL_UNTIL)
                .under(1, 1)
                .open(2)
                .close(25)
                .cancel(10, JOINER)
                .of(cancelledTask(1, 11)));

    assertThat(told.lede()).isEqualTo("t1 answered first, so the other task was not needed.");
  }

  @Test
  void whatTheWinnerOfAnAnsweredScopeOpenedIsNotDiscarded() {
    var told =
        told(
            s(1).joiner(AWAIT_ALL).of(ok(1, 50)),
            s(2).joiner(ANY).under(1, 1).open(2).close(30).of(ok(1, 20)),
            s(3).joiner(ALL_UNTIL).under(2, 1).open(3).close(13).of(failed(1, 5)));

    assertThat(told.lede())
        .isEqualTo(
            "Its one task, t1, returned. 1 task failed on the way, in s3, and the run went on.");
  }

  @Test
  void theTaskThatKeptRunningLongestIsNamed() {
    var one = told(s(1).joiner(AWAIT_ALL).cancel(10, JOINER).by(1).of(failed(1, 10), ok(2, 510)));
    var two =
        told(
            s(1).joiner(AWAIT_ALL)
                .cancel(10, JOINER)
                .by(1)
                .of(failed(1, 10), ok(2, 210), cancelledTask(3, 410)));
    var three =
        told(
            s(1).joiner(AWAIT_ALL)
                .cancel(10, JOINER)
                .by(1)
                .of(failed(1, 10), ok(2, 410), cancelledTask(3, 410), ok(4, 210)));

    assertThat(one.lede()).isEqualTo("t2 kept running 500.00ms after the cancel.");
    assertThat(two.lede())
        .isEqualTo(
            "1 task was cancelled. t3 kept running 400.00ms after the cancel. So did 1 other"
                + " task.");
    assertThat(three.lede())
        .isEqualTo(
            "1 task was cancelled. t2 kept running 400.00ms after the cancel. So did 2 other"
                + " tasks.");
  }

  @Test
  void stillRunningIsALowerBound() {
    var told = told(s(1).close(null).cancel(500, JOINER).by(1).of(failed(1, 500), running(2)));

    assertThat(told.lede())
        .isEqualTo(
            "It was still running when the recording was written, or its close event was dropped."
                + " t2 kept running for at least 1.500s after the cancel.");
    assertThat(told.step(StepKind.CANCELLED, 1))
        .isEqualTo(
            "t1 failed, so the joiner of s1 cancels it. Still running then: t2, for at least"
                + " 1.500s more.");
    assertThat(told.step(StepKind.IGNORED_CANCEL, 1))
        .isEqualTo(
            "t2 was still running at least 1.500s after s1 was cancelled, when the recording"
                + " ended.");
  }

  // ── steps: opening ─────────────────────────────────────────────────────────

  private static String opened(Scope scope, TaskRecord... tasks) {
    return told(scope.of(tasks)).step(StepKind.OPENED, scope.id);
  }

  @Test
  void theRootOpens() {
    assertThat(opened(s(1).joiner(ANY), ok(1, 5), ok(2, 5)))
        .isEqualTo(
            "s1 opens on thread main and forks 2 tasks. Its joiner is anySuccessfulOrThrow.");
  }

  @Test
  void theRootOpensWithNoTasks() {
    assertThat(opened(s(1).joiner(CUSTOM)))
        .isEqualTo("s1 opens on thread main and forks no tasks. Its joiner is com.acme.MyJoiner.");
  }

  @Test
  void theRootOpensOnAnUnknownThread() {
    assertThat(opened(s(1).owner("", -1).joiner("Joiner.a or Joiner.b"), ok(1, 5)))
        .isEqualTo("s1 opens and forks 1 task. Its joiner is a or b.");
  }

  @Test
  void theRootOpensWithNoJoinerRecorded() {
    assertThat(opened(s(1), ok(1, 5)))
        .isEqualTo(
            "s1 opens on thread main and forks 1 task. The recording does not name its joiner.");
  }

  @Test
  void theRootOpensWithADeadline() {
    assertThat(opened(s(1).joiner(ALL_UNTIL).timeout(Duration.ofSeconds(2))))
        .isEqualTo(
            "s1 opens on thread main and forks no tasks. Its joiner is allUntil. Its deadline is"
                + " 2.000s.");
    assertThat(opened(s(1).joiner(ALL_UNTIL).timeout(Duration.ZERO)))
        .isEqualTo(
            "s1 opens on thread main and forks no tasks. Its joiner is allUntil. Its deadline is"
                + " zero or less.");
  }

  @Test
  void aTaskOpensANestedScope() {
    var told =
        told(
            s(1).of(ok(1, 50), ok(2, 50)),
            s(2).under(1, 1).open(2).of(ok(1, 5), ok(2, 6)),
            s(3).under(1, 2).open(3).of());

    assertThat(told.step(StepKind.OPENED_NESTED, 2))
        .isEqualTo("t1 opens s2 and forks 2 tasks in it.");
    assertThat(told.step(StepKind.OPENED_NESTED, 3))
        .isEqualTo("t2 opens s3 and forks no tasks in it.");
  }

  @Test
  void aNestedScopeWhoseOpenerIsNotRecorded() {
    var told =
        told(s(1).of(), s(2).under(1, 7).open(2).of(ok(1, 5)), s(3).under(1, 8).open(3).of());

    assertThat(told.step(StepKind.OPENED_NESTED, 2))
        .isEqualTo(
            "s2 opens inside s1; the recording does not say which task opened it. It forks 1"
                + " task.");
    assertThat(told.step(StepKind.OPENED_NESTED, 3)).endsWith("It forks no tasks.");
  }

  // ── steps: failures ────────────────────────────────────────────────────────

  @Test
  void aTaskThrows() {
    assertThat(told(s(1).of(failed(1, 5))).step(StepKind.FAILED, 1))
        .isEqualTo("t1 throws IllegalStateException: \"boom\".");
    var silent = task(1, "t1", 5, threw("E", null));
    assertThat(told(s(1).of(silent)).step(StepKind.FAILED, 1)).isEqualTo("t1 throws E.");
  }

  @Test
  void aTaskThrowsAfterTheCancel() {
    var told = told(s(1).cancel(5, JOINER).of(failed(1, 8)));

    assertThat(told.step(StepKind.FAILED, 1))
        .isEqualTo("t1 throws IllegalStateException after s1 was cancelled, so s1 ignores it.");
  }

  /** Task 1 of scope 1 fails at 30 ms, after scope 2, which it opened, closed at 25 ms. */
  private static String rethrown(Scope child, TaskRecord... tasks) {
    var told = told(s(1).of(failed(1, 30)), child.under(1, 1).open(2).close(25).of(tasks));
    return told.step(StepKind.RETHROWN, 1);
  }

  @Test
  void rethrownAfterATimeout() {
    assertThat(rethrown(s(2).joiner(ANY).cancel(20, TIMEOUT), cancelledTask(1, 21)))
        .isEqualTo("s2 reached its deadline, so join() inside t1 throws and t1 fails.");
  }

  @Test
  void rethrownBecauseNoTaskSucceeded() {
    assertThat(rethrown(s(2).joiner(ANY), failed(1, 10)))
        .isEqualTo("No task of s2 succeeded, so join() inside t1 throws and t1 fails too.");
  }

  @Test
  void rethrownNamesTheCause() {
    assertThat(rethrown(s(2).joiner(AWAIT_ALL), task(1, "inner", 10, threw("E", "x"))))
        .isEqualTo("inner failed in s2, so join() inside t1 throws and t1 fails too.");
  }

  @Test
  void rethrownWithNoTaskToName() {
    assertThat(rethrown(s(2).joiner(AWAIT_ALL).cancel(5, "quota"), failed(1, 10)))
        .isEqualTo("A task failed in s2, so join() inside t1 throws and t1 fails too.");
  }

  @Test
  void rethrownAfterTheParentsCancel() {
    var told =
        told(
            s(1).cancel(28, JOINER).of(failed(1, 30)),
            s(2).joiner(AWAIT_ALL).under(1, 1).open(2).close(25).of(failed(1, 10)));
    var timedOut =
        told(
            s(1).cancel(28, JOINER).of(failed(1, 30)),
            s(2).under(1, 1).open(2).close(25).cancel(20, TIMEOUT).of(cancelledTask(1, 21)));

    assertThat(told.step(StepKind.RETHROWN, 1))
        .isEqualTo(
            "t1 failed in s2, so join() inside t1 throws and t1 fails after s1 was cancelled, so"
                + " s1 ignores it.");
    assertThat(timedOut.step(StepKind.RETHROWN, 1))
        .isEqualTo(
            "s2 reached its deadline, so join() inside t1 throws and t1 fails after s1 was"
                + " cancelled, so s1 ignores it.");
  }

  // ── steps: cancels ─────────────────────────────────────────────────────────

  private static String cancelled(Scope scope, TaskRecord... tasks) {
    return told(scope.of(tasks)).step(StepKind.CANCELLED, scope.id);
  }

  @Test
  void theJoinerCancelsAfterAFailure() {
    assertThat(cancelled(s(1).cancel(5, JOINER).by(1), failed(1, 5)))
        .isEqualTo("t1 failed, so the joiner of s1 cancels it.");
  }

  @Test
  void theJoinerCancelsOnceItHasItsAnswer() {
    assertThat(cancelled(s(1).joiner(ANY).cancel(5, JOINER).by(1), ok(1, 5)))
        .isEqualTo("t1 is the first to succeed. s1 needs one answer, so its joiner cancels s1.");
  }

  @Test
  void theJoinerCancelsAfterASuccess() {
    assertThat(cancelled(s(1).joiner(ALL_UNTIL).cancel(5, JOINER).by(1), ok(1, 5)))
        .isEqualTo("After t1 returns, the joiner of s1 cancels it.");
  }

  @Test
  void theJoinerCancelsAfterACancelledTask() {
    assertThat(cancelled(s(1).cancel(5, JOINER).by(1), cancelledTask(1, 5)))
        .isEqualTo("After t1 ends, the joiner of s1 cancels it.");
  }

  @Test
  void theJoinerCancelsWhileATaskIsForked() {
    assertThat(cancelled(s(1).cancel(5, JOINER).byOwner(), running(1)))
        .isEqualTo("The joiner of s1 cancels it while t1 is being forked, so t1 never starts.");
  }

  @Test
  void theJoinerCancelsAndNoTaskIsNamed() {
    assertThat(cancelled(s(1).cancel(5, JOINER)))
        .isEqualTo("The joiner of s1 cancels it. The recording does not say after which task.");
  }

  @Test
  void theDeadlineCancels() {
    assertThat(cancelled(s(1).cancel(5, TIMEOUT).timeout(Duration.ofMillis(5))))
        .isEqualTo("s1 reaches its 5.00ms deadline and is cancelled.");
    assertThat(cancelled(s(1).cancel(5, TIMEOUT)))
        .isEqualTo("s1 reaches its deadline and is cancelled.");
  }

  @Test
  void theOpenerWasInterrupted() {
    var told = told(s(1).of(ok(1, 50)), s(2).under(1, 1).open(2).cancel(5, INTERRUPTED).of());

    assertThat(told.step(StepKind.CANCELLED, 2))
        .isEqualTo("t1, which opened s2, was interrupted, so s2 is cancelled.");
  }

  @Test
  void theOwnerWasInterrupted() {
    var sentence = "The owner of s1 was interrupted, so s1 is cancelled.";
    assertThat(cancelled(s(1).cancel(5, INTERRUPTED))).isEqualTo(sentence);

    var unknown = told(s(1).of(), s(2).under(1, 7).open(2).cancel(5, INTERRUPTED).of());
    assertThat(unknown.step(StepKind.CANCELLED, 2))
        .isEqualTo("The owner of s2 was interrupted, so s2 is cancelled.");
  }

  @Test
  void theScopeIsClosedBeforeJoin() {
    assertThat(cancelled(s(1).cancel(5, CLOSE)))
        .isEqualTo("s1 is closed before join(), which cancels it.");
  }

  @Test
  void cancelledForAnUnknownCause() {
    assertThat(cancelled(s(1).cancel(5, "quota"))).isEqualTo("s1 is cancelled (quota).");
    assertThat(cancelled(s(1).cancel(5, ""))).isEqualTo("s1 is cancelled.");
  }

  @Test
  void aCancelSaysWhoWasStillRunning() {
    // t2 has no completion in a closed scope, so there is no note to speak of
    assertThat(cancelled(s(1).cancel(5, CLOSE), ok(1, 3), running(2)))
        .isEqualTo("s1 is closed before join(), which cancels it.");
    assertThat(cancelled(s(1).cancel(5, CLOSE), ok(1, 3), cancelledTask(2, 6), cancelledTask(3, 8)))
        .isEqualTo(
            "s1 is closed before join(), which cancels it. Still running then: t2, for 1.00ms"
                + " more; t3, for 3.00ms more.");
  }

  @Test
  void aCancelNamesFiveRunningTasks() {
    var tasks =
        IntStream.rangeClosed(1, 7).mapToObj(i -> cancelledTask(i, 6)).toArray(TaskRecord[]::new);

    assertThat(cancelled(s(1).cancel(5, CLOSE), tasks))
        .isEqualTo(
            "s1 is closed before join(), which cancels it. Still running then: t1, for 1.00ms"
                + " more; t2, for 1.00ms more; t3, for 1.00ms more; t4, for 1.00ms more; t5, for"
                + " 1.00ms more; and 2 more.");
  }

  @Test
  void aFailedScopeSaysWhoHadReturned() {
    var scope = s(1).joiner(AWAIT_ALL).cancel(5, JOINER).by(1);
    var failure = "t1 failed, so the joiner of s1 cancels it. ";
    var instead = " had already returned; join() throws instead of returning ";

    assertThat(cancelled(scope, failed(1, 5), ok(2, 3)))
        .isEqualTo(failure + "t2" + instead + "its result.");
    assertThat(cancelled(scope, failed(1, 5), ok(2, 3), ok(3, 5)))
        .isEqualTo(failure + "t2 and t3" + instead + "their results.");
    assertThat(cancelled(scope, failed(1, 5), ok(2, 3), ok(3, 4), ok(4, 4)))
        .isEqualTo(failure + "t2, t3 and t4" + instead + "their results.");
  }

  @Test
  void aTaskThatReturnedAfterTheCancelHadNotAlreadyReturned() {
    assertThat(cancelled(s(1).joiner(AWAIT_ALL).cancel(5, JOINER).by(1), failed(1, 5), ok(2, 8)))
        .isEqualTo(
            "t1 failed, so the joiner of s1 cancels it. Still running then: t2, for 3.00ms more.");
  }

  @Test
  void whoReturnedComesAfterWhoWasRunning() {
    assertThat(
            cancelled(
                s(1).joiner(AWAIT_ALL).cancel(5, JOINER).by(1),
                failed(1, 5),
                ok(2, 3),
                cancelledTask(3, 6)))
        .isEqualTo(
            "t1 failed, so the joiner of s1 cancels it. Still running then: t3, for 1.00ms more."
                + " t2 had already returned; join() throws instead of returning its result.");
  }

  // ── steps: ignored, set time, closed ───────────────────────────────────────

  @Test
  void aTaskThatIgnoredTheCancel() {
    var scope = s(1).cancel(10, CLOSE);

    assertThat(told(scope.of(ok(1, 510))).step(StepKind.IGNORED_CANCEL, 1))
        .isEqualTo("t1 kept running 500.00ms after s1 was cancelled, then returned.");
    assertThat(told(scope.of(cancelledTask(1, 510))).step(StepKind.IGNORED_CANCEL, 1))
        .isEqualTo("t1 kept running 500.00ms after s1 was cancelled, then stopped.");
    assertThat(told(scope.of(failed(1, 510))).step(StepKind.IGNORED_CANCEL, 1))
        .isEqualTo("t1 kept running 500.00ms after s1 was cancelled, then threw.");
  }

  @Test
  void joinCannotReturnBeforeTheLastTask() {
    var told = told(s(1).joiner(AWAIT_ALL).of(ok(1, 5), ok(2, 9)));
    var step = told.steps().stream().filter(s -> s.kind() == StepKind.SET_TIME).findFirst();

    assertThat(told.words().step(step.orElseThrow()))
        .isEqualTo(
            "<b class=\"task\">t2</b> finishes last, 8.00ms after its fork. <b"
                + " class=\"scope\">s1</b>'s join() cannot return before that.");
  }

  @Test
  void aSetterThatWasNotWaitedForOnlyReturns() {
    assertThat(told(s(1).joiner(ANY).of(ok(1, 5), ok(2, 9))).step(StepKind.SET_TIME, 1))
        .isEqualTo("t2 returns, 8.00ms after its fork.");
    var cancelling = s(1).joiner(ALL_UNTIL).cancel(5, JOINER).by(1);
    assertThat(told(cancelling.of(ok(1, 5), cancelledTask(2, 6))).step(StepKind.SET_TIME, 1))
        .isEqualTo("t1 returns, 4.00ms after its fork.");
  }

  private static String closed(Scope scope, TaskRecord... tasks) {
    return told(scope.of(tasks)).step(StepKind.CLOSED, scope.id);
  }

  @Test
  void theRootClosesAndSaysWhatJoinDid() {
    assertThat(closed(s(1).joiner(AWAIT_ALL), failed(1, 5)))
        .isEqualTo("s1 closes after 1.000s. join() threw.");
    assertThat(closed(s(1).joiner(ALL_UNTIL), failed(1, 5)))
        .isEqualTo("s1 closes after 1.000s. join() did not throw.");
    assertThat(closed(s(1), failed(1, 5)))
        .isEqualTo("s1 closes after 1.000s. The recording does not say whether join() threw.");
    assertThat(closed(s(1), ok(1, 5))).isEqualTo("s1 closes after 1.000s.");
  }

  // ── tone and verdict words ─────────────────────────────────────────────────

  @Test
  void everyStepKindHasItsTone() {
    var tones = new ArrayList<String>();
    for (var kind : StepKind.values()) {
      tones.add(kind + " " + RunWords.tone(new Step(1, T0, kind, 1, 1, -1, -1, false)));
    }

    assertThat(tones)
        .containsExactly(
            "OPENED OPEN",
            "OPENED_NESTED OPEN",
            "FAILED FAIL",
            "CANCELLED CANCEL",
            "RETHROWN FAIL",
            "IGNORED_CANCEL IGNORED",
            "SET_TIME OK",
            "CLOSED OPEN");
  }

  @Test
  void everyVerdictHasItsWords() {
    assertThat(Arrays.stream(RunVerdict.values()).map(RunWords::verdict))
        .containsExactly(
            "succeeded",
            "failed",
            "failure ignored",
            "task failed",
            "timed out",
            "cancelled",
            "tasks cancelled",
            "unfinished");
  }

  // ── names ──────────────────────────────────────────────────────────────────

  @Test
  void onlyACallerNameIsShortened() {
    var caller = task(1, "Demo#run:160", 5, new TaskOutcome.Success());
    var order = task(2, "order #12", 5, new TaskOutcome.Success());
    var noLine = task(3, "Demo#run", 5, new TaskOutcome.Success());
    var unnamed = task(4, null, 5, new TaskOutcome.Success());
    var blank = task(5, " ", 5, new TaskOutcome.Success());
    var scope = s(1).of(caller, order, noLine, unnamed, blank);
    var words = told(scope).words();

    assertThat(scope.tasks().stream().map(t -> words.label(scope, t)))
        .containsExactly("run:160", "order #12", "Demo#run", "task #4", "task #5");
  }

  @Test
  void theShortenedLabelCarriesTheFullName() {
    var told = told(s(1).of(task(1, "Demo#run:160", 5, threw("E", null))));
    var step = told.steps().stream().filter(s -> s.kind() == StepKind.FAILED).findFirst();

    assertThat(told.words().step(step.orElseThrow()))
        .isEqualTo("<b class=\"task\" title=\"Demo#run:160\">run:160</b> throws E.");
    assertThat(told.words().headline())
        .isEqualTo(
            "<b class=\"task\" title=\"Demo#run:160\">run:160</b> failed in <b"
                + " class=\"scope\">s1</b>");
  }

  @Test
  void sameLabelsAreToldApart() {
    var first = task(1, "A#load:3", 5, new TaskOutcome.Success());
    var second = task(2, "B#load:3", 6, new TaskOutcome.Success());
    var parent = s(1).name("job").of(first, second);
    var told =
        told(
            parent,
            s(2).name("job").under(1, 1).open(2).of(ok(1, 4)),
            s(3).name("other").under(1, 2).open(3).of(ok(1, 4)));

    assertThat(told.words().label(parent, first)).isEqualTo("load:3 #1");
    assertThat(told.words().label(parent, second)).isEqualTo("load:3 #2");
    assertThat(told.all(StepKind.OPENED_NESTED))
        .containsExactly(
            "load:3 #1 opens job (2) and forks 1 task in it.",
            "load:3 #2 opens other and forks 1 task in it.");
    assertThat(told.headline()).isEqualTo("job (1) succeeded in 1.000s");
  }

  @Test
  void sharedStringsAreEscaped() {
    var x = "<b>&\"";
    var told =
        told(
            s(1).name("scope " + x)
                .owner("thread " + x, 1)
                .joiner("joiner " + x)
                .cancel(8, "cause " + x)
                .of(
                    task(1, "task " + x, 5, threw("type " + x, "message " + x)),
                    task(2, "A" + x + "#m:1", 30, new TaskOutcome.Cancelled())));
    var all = new ArrayList<String>();
    all.add(told.words().headline());
    all.add(told.words().lede());
    told.steps().forEach(s -> all.add(told.words().step(s)));
    var html = String.join("\n", all);

    assertThat(html).doesNotContain("<b>").doesNotContain("&\"");
    for (var shared : List.of("scope", "thread", "joiner", "cause", "task", "type", "message")) {
      assertThat(html).contains(shared + " &lt;b&gt;&amp;&quot;");
    }
    assertThat(html).contains("title=\"A&lt;b&gt;&amp;&quot;#m:1\"");
  }

  // ── recordings ─────────────────────────────────────────────────────────────

  private static Path recordings() throws URISyntaxException {
    return Path.of(RunWordsTest.class.getResource("/recordings").toURI());
  }

  @Test
  void oldRecordingSaysItCannotTell() throws Exception {
    var runs = Run.of(JfrParser.parse(recordings().resolve("v0.2.0-nested-and-failed.jfr")));
    var opened = new ArrayList<String>();
    var failedRuns = new ArrayList<Told>();
    for (var run : runs) {
      var told = told(run);
      opened.addAll(told.all(StepKind.OPENED));
      if (RunVerdict.of(run, run.root()) == RunVerdict.FAILED_THROW_UNKNOWN) failedRuns.add(told);
    }

    assertThat(opened)
        .isNotEmpty()
        .allSatisfy(s -> assertThat(s).contains("The recording does not name its joiner."));
    assertThat(failedRuns)
        .isNotEmpty()
        .allSatisfy(
            told -> {
              assertThat(told.lede()).contains("does not say whether join() threw.");
              assertThat(told.all(StepKind.CLOSED))
                  .allSatisfy(s -> assertThat(s).contains("does not say whether join() threw."));
            });
  }

  @Test
  void everyRecordingHasWordsForEveryStep() throws Exception {
    List<Path> files;
    try (var list = Files.list(recordings())) {
      files = list.filter(f -> f.toString().endsWith(".jfr")).toList();
    }
    assertThat(files).isNotEmpty();
    for (var file : files) {
      for (var run : Run.of(JfrParser.parse(file))) {
        var told = told(run);
        var sentences = new ArrayList<String>();
        sentences.add(told.headline());
        told.steps().forEach(s -> sentences.add(text(told.words().step(s))));

        assertThat(sentences)
            .as("%s %s", file.getFileName(), run.root().name())
            .allSatisfy(s -> assertThat(s).isNotBlank().doesNotContain("null"));
        assertThat(told.lede()).doesNotContain("null");
      }
    }
  }

  // ── an empty anySuccessfulOrThrow scope (#397) ─────────────────────────────

  @Test
  void anEmptyAnySuccessfulRootFailed() {
    var told = told(s(1).joiner(ANY).of());

    assertThat(told.headline()).isEqualTo("s1 failed");
    assertThat(told.lede())
        .isEqualTo("It forked no tasks, so join() had no result to return and threw.");
    assertThat(told.step(StepKind.CLOSED, 1)).isEqualTo("s1 closes after 1.000s. join() threw.");
  }

  @Test
  void anEmptyAnySuccessfulScopeBelowFailedTheRun() {
    var told =
        told(
            s(1).joiner(AWAIT_ALL).of(failed(1, 30)),
            s(2).joiner(ANY).under(1, 1).open(2).close(25).of());

    assertThat(told.headline())
        .isEqualTo("s1 failed because s2, a scope inside it, forked no tasks");
    assertThat(told.lede()).isEmpty();
    assertThat(told.step(StepKind.RETHROWN, 1))
        .isEqualTo("s2 forked no tasks, so join() inside t1 throws and t1 fails.");
  }

  @Test
  void anEmptyAnySuccessfulScopeTwoLevelsDownWithASharedName() {
    var told =
        told(
            s(1).name("a").joiner(AWAIT_ALL).of(failed(1, 90)),
            s(2).name("b").joiner(AWAIT_ALL).under(1, 1).close(80).of(failed(1, 70)),
            s(3).name("b").joiner(ANY).under(2, 1).close(50).of());

    assertThat(told.headline())
        .isEqualTo("a failed because b (2), a scope inside it, forked no tasks");
    assertThat(told.all(StepKind.RETHROWN))
        .first()
        .isEqualTo("b (2) forked no tasks, so join() inside t1 throws and t1 fails.");
  }

  @Test
  void anEmptyAnySuccessfulScopeRethrownAfterTheParentsCancel() {
    var told =
        told(
            s(1).cancel(28, JOINER).of(failed(1, 30)),
            s(2).joiner(ANY).under(1, 1).open(2).close(25).of());

    assertThat(told.step(StepKind.RETHROWN, 1))
        .isEqualTo(
            "s2 forked no tasks, so join() inside t1 throws and t1 fails after s1 was cancelled,"
                + " so s1 ignores it.");
  }
}
