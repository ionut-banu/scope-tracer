package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.JoinFact;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What the analyzer makes of a recorded {@code join()} (#399): it answers where it is recorded, and
 * the inference that {@link RunVerdictTest} pins answers where it is not.
 */
class RecordedJoinTest {

  private static final String ANY = "Joiner.anySuccessfulOrThrow";
  private static final String AWAIT_ALL = "Joiner.awaitAllSuccessfulOrThrow";
  private static final String ALL_UNTIL = "Joiner.allUntil";
  private static final String CUSTOM = "com.acme.MyJoiner";

  private static final String JOINER = ScopeCancelledEvent.CAUSE_JOINER;
  private static final String TIMEOUT = ScopeCancelledEvent.CAUSE_TIMEOUT;
  private static final String INTERRUPT = ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED;
  private static final String CLOSE = ScopeCancelledEvent.CAUSE_CLOSE;

  private static final JoinFact RETURNED = new JoinFact("returned", null, false);
  private static final JoinFact RETURNED_LATE = new JoinFact("returned", null, true);
  private static final JoinFact THREW = new JoinFact("threw", "com.acme.Quorum$Missing", false);
  private static final JoinFact THREW_LATE =
      new JoinFact("threw", "java.util.concurrent.ExecutionException", true);
  private static final JoinFact INTERRUPTED = new JoinFact("interrupted", null, false);
  private static final JoinFact NOT_CALLED = new JoinFact("not-called", null, false);
  private static final List<JoinFact> ALL =
      List.of(RETURNED, RETURNED_LATE, THREW, THREW_LATE, INTERRUPTED, NOT_CALLED);

  // ── builders: a scope opens at 0 and closes at 100 ms; a cancel is at 10 ms ─

  private static TaskRecord task(long id, Integer endMs, TaskOutcome outcome) {
    return RepeatedScopeStatsTest.task(id, "t" + id, null, 1, endMs, outcome);
  }

  private static TaskRecord ok(long id, int endMs) {
    return task(id, endMs, new TaskOutcome.Success());
  }

  private static TaskRecord failed(long id, int endMs) {
    return task(id, endMs, RepeatedScopeStatsTest.failure());
  }

  private static TaskRecord cancelledTask(long id) {
    return task(id, 12, new TaskOutcome.Cancelled());
  }

  private static ScopeRecord scope(JoinFact join, String joiner, TaskRecord... tasks) {
    return scope(1, null, join, joiner, 100, null, tasks);
  }

  private static ScopeRecord cancelled(
      JoinFact join, String joiner, String cause, TaskRecord... tasks) {
    return scope(1, null, join, joiner, 100, cause, tasks);
  }

  private static ScopeRecord scope(
      long id,
      ScopeRecord.ParentRef parent,
      JoinFact join,
      String joiner,
      Integer closeMs,
      String cause,
      TaskRecord... tasks) {
    return new ScopeRecord(
        id,
        "s-" + id,
        "main",
        1L,
        T0,
        closeMs == null ? null : T0.plusMillis(closeMs),
        List.of(tasks),
        parent,
        cause == null ? null : T0.plusMillis(10),
        null,
        joiner,
        cause,
        null,
        join);
  }

  private static ScopeRecord child(JoinFact join, TaskRecord... tasks) {
    return scope(2, new ScopeRecord.ParentRef(1, "s-1", 1), join, CUSTOM, 50, null, tasks);
  }

  private static Run run(ScopeRecord root, ScopeRecord... others) {
    var scopes = new ArrayList<>(List.of(root));
    scopes.addAll(Arrays.asList(others));
    return Run.of(new TraceModel(scopes)).get(0);
  }

  private static JoinThrow join(ScopeRecord scope) {
    return JoinThrow.of(run(scope), scope);
  }

  private static RunVerdict verdict(ScopeRecord scope) {
    return RunVerdict.of(run(scope), scope);
  }

  private static RunVerdict childVerdict(TaskRecord parentTask, ScopeRecord child) {
    return RunVerdict.of(run(scope(RETURNED, null, parentTask), child), child);
  }

  private static String lede(ScopeRecord root, ScopeRecord... others) {
    return text(words(run(root, others)).lede());
  }

  private static String headline(ScopeRecord root, ScopeRecord... others) {
    return text(words(run(root, others)).headline());
  }

  private static List<String> steps(ScopeRecord root, ScopeRecord... others) {
    var run = run(root, others);
    var words = words(run);
    return RunStory.of(run, context(run)).stream().map(s -> text(words.step(s))).toList();
  }

  private static SlowCancel.Context context(Run run) {
    return SlowCancel.Context.of(new TraceModel(run.scopes()));
  }

  private static RunWords words(Run run) {
    return new RunWords(run, RunStory.of(run, context(run)), context(run));
  }

  private static String text(String html) {
    return html.replaceAll("<[^>]*>", "").replace("&#39;", "'").replace("&quot;", "\"");
  }

  // ── JoinThrow ──────────────────────────────────────────────────────────────

  @Test
  void theRecordAnswersWhateverTheJoinerAndTheTasks() {
    for (var joiner : Arrays.asList(AWAIT_ALL, ALL_UNTIL, ANY, CUSTOM, null)) {
      for (var tasks : List.of(new TaskRecord[] {failed(1, 5)}, new TaskRecord[] {ok(1, 5)})) {
        for (var fact : ALL) {
          assertThat(join(scope(fact, joiner, tasks)))
              .as("%s %s", joiner, fact)
              .isEqualTo(fact.threw() ? JoinThrow.YES : JoinThrow.NO);
        }
      }
    }
  }

  @Test
  void aChildWhoseExceptionItsParentCaughtReadsFailed() {
    assertThat(childVerdict(ok(1, 60), child(THREW, failed(1, 20)))).isEqualTo(RunVerdict.FAILED);
    assertThat(childVerdict(ok(1, 60), child(null, failed(1, 20))))
        .isEqualTo(RunVerdict.FAILED_WITHOUT_THROWING);
  }

  @Test
  void aChildThatClosedAfterItsParentTaskFailedIsKnown() {
    var parentFailedFirst = failed(1, 40);
    assertThat(childVerdict(parentFailedFirst, child(null, failed(1, 20))))
        .isEqualTo(RunVerdict.FAILED_THROW_UNKNOWN);
    assertThat(childVerdict(parentFailedFirst, child(THREW, failed(1, 20))))
        .isEqualTo(RunVerdict.FAILED);
    assertThat(childVerdict(parentFailedFirst, child(RETURNED, failed(1, 20))))
        .isEqualTo(RunVerdict.FAILED_WITHOUT_THROWING);
  }

  // ── RunVerdict ─────────────────────────────────────────────────────────────

  @Test
  void theVerdictOrder() {
    var expected = new LinkedHashMap<JoinFact, RunVerdict>();
    expected.put(RETURNED, RunVerdict.SUCCEEDED);
    expected.put(RETURNED_LATE, RunVerdict.TIMED_OUT);
    expected.put(THREW, RunVerdict.FAILED);
    expected.put(THREW_LATE, RunVerdict.TIMED_OUT);
    expected.put(INTERRUPTED, RunVerdict.CANCELLED);
    expected.put(NOT_CALLED, RunVerdict.CANCELLED);
    expected.forEach(
        (fact, verdict) -> {
          assertThat(verdict(scope(fact, null, ok(1, 5)))).as("%s", fact).isEqualTo(verdict);
          // The joiner had cancelled the scope, and join() was then interrupted or never called
          assertThat(verdict(cancelled(fact, CUSTOM, JOINER, ok(1, 5), cancelledTask(2))))
              .as("%s", fact)
              .isEqualTo(verdict);
          // A cause that a producer recorded comes with the same answer
          assertThat(verdict(cancelled(fact, CUSTOM, TIMEOUT, ok(1, 5))))
              .isEqualTo(RunVerdict.TIMED_OUT);
          if (!fact.timedOut()) {
            assertThat(verdict(cancelled(fact, CUSTOM, INTERRUPT, ok(1, 5))))
                .isEqualTo(RunVerdict.CANCELLED);
            assertThat(verdict(cancelled(fact, CUSTOM, CLOSE, ok(1, 5))))
                .isEqualTo(RunVerdict.CANCELLED);
          }
          // Unfinished comes first
          assertThat(verdict(scope(fact, null, ok(1, 5), task(2, null, null))))
              .isEqualTo(RunVerdict.UNFINISHED);
        });
  }

  @Test
  void aFailedTaskFollowsTheRecord() {
    assertThat(verdict(scope(THREW, CUSTOM, failed(1, 5)))).isEqualTo(RunVerdict.FAILED);
    assertThat(verdict(scope(RETURNED, CUSTOM, failed(1, 5))))
        .isEqualTo(RunVerdict.FAILED_WITHOUT_THROWING);
    assertThat(verdict(scope(null, CUSTOM, failed(1, 5))))
        .isEqualTo(RunVerdict.FAILED_THROW_UNKNOWN);
  }

  /** "task failed" is only for scopes that recorded no {@code join()}. */
  @Test
  void theThrowIsNeverUnknownWhereItIsRecorded() {
    var tasks = List.of(failed(1, 5), failed(1, 15), ok(1, 5), cancelledTask(1));
    for (var fact : ALL) {
      for (var joiner : Arrays.asList(AWAIT_ALL, ALL_UNTIL, ANY, CUSTOM, null)) {
        for (var cause : Arrays.asList(null, JOINER, TIMEOUT, INTERRUPT, CLOSE, "later")) {
          for (var a : tasks) {
            var scope = cancelled(fact, joiner, cause, a, ok(2, 20));
            assertThat(verdict(scope))
                .as("%s", scope)
                .isNotEqualTo(RunVerdict.FAILED_THROW_UNKNOWN);
          }
        }
      }
    }
  }

  @Test
  void anAnswerNobodyGotIsNoAnswer() {
    for (var fact : Arrays.asList(null, RETURNED)) {
      assertThat(RunVerdict.answered(cancelled(fact, ANY, JOINER, failed(1, 5), ok(2, 10))))
          .isTrue();
    }
    for (var fact : List.of(RETURNED_LATE, THREW, THREW_LATE, INTERRUPTED, NOT_CALLED)) {
      assertThat(RunVerdict.answered(cancelled(fact, ANY, JOINER, failed(1, 5), ok(2, 10))))
          .as("%s", fact)
          .isFalse();
    }
  }

  // ── scopeOutcome and what counts it ────────────────────────────────────────

  @Test
  void scopeOutcomeIsNeverASuccessAgainstTheRecord() {
    var expected =
        Map.of(
            RETURNED, "success",
            RETURNED_LATE, "failed",
            THREW, "failed",
            THREW_LATE, "failed",
            INTERRUPTED, "cancelled",
            NOT_CALLED, "cancelled");
    expected.forEach(
        (fact, outcome) -> {
          assertThat(HtmlRenderer.scopeOutcome(scope(fact, null, ok(1, 5))))
              .as("%s", fact)
              .isEqualTo(outcome);
          assertThat(HtmlRenderer.scopeOutcome(cancelled(fact, ANY, JOINER, ok(1, 10))))
              .as("%s", fact)
              .isEqualTo(outcome);
          // Its other answers are those of a scope that recorded nothing
          for (var other : List.of(failed(2, 6), cancelledTask(2), task(2, null, null))) {
            assertThat(HtmlRenderer.scopeOutcome(scope(fact, null, ok(1, 5), other)))
                .isEqualTo(HtmlRenderer.scopeOutcome(scope(null, null, ok(1, 5), other)));
          }
          assertThat(HtmlRenderer.scopeOutcome(scope(fact, null))).isEqualTo("incomplete");
        });
  }

  /** The run view, the overview and the condensed one: the summary and {@code repeatedScopes}. */
  @Test
  void everyCountOfScopesFollowsTheRecord() {
    var model = twelfths(1);
    assertThat(TraceModelJson.toJson(model))
        .contains("\"instances\":12,\"success\":2,\"failed\":6,\"cancelled\":4,\"incomplete\":0")
        .contains("\"succeeded\":2,\"failed\":2")
        .contains("\"timedOut\":4,\"cancelled\":4");
    var runView = HtmlRenderer.render(model);
    assertThat(runView)
        .contains("count-success\">2 success<", "count-failed\">6 failed<")
        .contains("count-cancelled\">4 cancelled<")
        .contains("success 2 &nbsp;·&nbsp; failed 6 (50.0%) &nbsp;·&nbsp; cancelled 4 (33.3%)");
    assertThat(runView.split("data-outcome=\"success\"", -1)).hasSize(3);
    assertThat(HtmlRenderer.render(twelfths(2)))
        .contains("<div id=\"overview\">")
        .contains("success 4 &nbsp;·&nbsp; failed 12 (50.0%) &nbsp;·&nbsp; cancelled 8 (33.3%)");
    assertThat(HtmlRenderer.render(twelfths(30), SlowCancel.DEFAULT_THRESHOLD, 5))
        .contains("This report is condensed.")
        .contains(
            "success 60 &nbsp;·&nbsp; failed 180 (50.0%) &nbsp;·&nbsp; cancelled 120 (33.3%)");
  }

  /** {@code n} times two scopes of each of the six recorded ends. */
  private static TraceModel twelfths(int n) {
    var scopes = new ArrayList<ScopeRecord>();
    for (var fact : ALL) {
      for (int i = 0; i < 2 * n; i++) {
        scopes.add(scope(scopes.size() + 1, null, fact, null, 100, null, ok(1, 5)));
      }
    }
    return new TraceModel(scopes);
  }

  @Test
  void onlyAJoinThatWaitedForItsLastTaskHasACriticalPath() {
    assertThat(HtmlRenderer.criticalTaskId(scope(RETURNED, null, ok(1, 5)))).isEqualTo(1);
    for (var fact : List.of(RETURNED_LATE, THREW_LATE, INTERRUPTED, NOT_CALLED)) {
      assertThat(HtmlRenderer.criticalTaskId(scope(fact, null, ok(1, 5))))
          .as("%s", fact)
          .isEqualTo(-1);
      assertThat(steps(scope(fact, null, ok(1, 5)))).noneMatch(s -> s.contains("finishes last"));
    }
  }

  // ── words ──────────────────────────────────────────────────────────────────

  @Test
  void aThrowOfNoRecordedClassEndsAtThrew() {
    var unnamed = new JoinFact("threw", null, false);

    var root = scope(unnamed, CUSTOM, ok(1, 5));
    assertThat(headline(root)).isEqualTo("s-1 failed because join() threw");
    assertThat(lede(root)).isEqualTo("No task of s-1 failed; join() itself threw.");

    var parent = scope(THREW, AWAIT_ALL, failed(1, 60));
    var child = child(unnamed, ok(1, 20));
    assertThat(headline(parent, child))
        .isEqualTo("s-1 failed because join() of s-2, a scope inside it, threw");
    assertThat(steps(parent, child))
        .contains(
            "join() of s-2 threw with no failed task, so join() inside t1 throws and t1 fails.");
  }

  /** The class name comes from the recorded application: it is escaped. */
  @Test
  void theClassIsItsSimpleNameEscaped() {
    var html =
        words(run(scope(new JoinFact("threw", "com.acme.<b>X", false), CUSTOM, ok(1, 5))))
            .headline();

    assertThat(html).contains("&lt;b&gt;X").doesNotContain("<b>X", "com.acme");
  }

  @Test
  void anIncompleteJoinWithoutACancelCauseSaysWhich() {
    for (var cause : Arrays.asList(null, JOINER)) {
      var interrupted = cancelled(INTERRUPTED, CUSTOM, cause, ok(1, 5));
      assertThat(headline(interrupted)).isEqualTo("s-1 was cancelled");
      assertThat(lede(interrupted)).isEqualTo("Its owner was interrupted.");
      assertThat(lede(cancelled(NOT_CALLED, CUSTOM, cause, ok(1, 5))))
          .isEqualTo("It was closed before join().");
    }
  }

  /** What the agent records at a deadline: its cancel event keeps the words, with or without. */
  @Test
  void aRecordedDeadlineCancelKeepsItsWords() {
    var tasks = new TaskRecord[] {cancelledTask(1), ok(2, 5)};
    var before = cancelled(null, AWAIT_ALL, TIMEOUT, tasks);
    var after = cancelled(THREW_LATE, AWAIT_ALL, TIMEOUT, tasks);

    assertThat(headline(after)).isEqualTo(headline(before)).contains("reached its deadline");
    assertThat(lede(after)).isEqualTo(lede(before)).doesNotContain("does not say when");
    assertThat(steps(after)).isEqualTo(steps(before));
  }

  // ── the root cause ─────────────────────────────────────────────────────────

  @Test
  void aChildExplainsItsParentTasksFailureOnlyWhenItThrew() {
    for (var fact : List.of(THREW, THREW_LATE)) {
      var run = run(scope(THREW, AWAIT_ALL, failed(1, 60)), child(fact, ok(1, 20)));
      assertThat(RunFacts.rootCause(run)).as("%s", fact).isEmpty();
    }
    for (var fact : List.of(RETURNED, RETURNED_LATE)) {
      var run = run(scope(THREW, AWAIT_ALL, failed(1, 60)), child(fact, failed(1, 20)));
      assertThat(RunFacts.rootCause(run))
          .as("%s", fact)
          .hasValueSatisfying(
              t -> {
                assertThat(t.scope().scopeId()).isEqualTo(1);
                assertThat(t.task().taskId()).isEqualTo(1);
              });
    }
  }

  /** The root's own deadline clears the root cause, for every joiner but {@code allUntil}. */
  @Test
  void theRootsOwnDeadlineClearsTheRootCause() {
    assertThat(RunFacts.rootCause(run(scope(THREW_LATE, AWAIT_ALL, failed(1, 5))))).isEmpty();
    assertThat(RunFacts.rootCause(run(scope(RETURNED_LATE, ALL_UNTIL, failed(1, 5))))).isPresent();
  }
}
