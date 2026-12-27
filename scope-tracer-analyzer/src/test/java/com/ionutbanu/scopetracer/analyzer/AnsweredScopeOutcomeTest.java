package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope.Joiner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An {@code anySuccessfulOrThrow} scope that got its answer is a success wherever the report and
 * the JSON count or colour scopes (#383), although its other tasks failed or were cancelled.
 */
class AnsweredScopeOutcomeTest {

  private static final String ANY = "Joiner.anySuccessfulOrThrow";
  private static final String JOINER = ScopeCancelledEvent.CAUSE_JOINER;
  private static final Duration SLOW = Duration.ofMillis(100);

  @TempDir Path tempDir;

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

  private static TaskRecord neverStarted(long id) {
    return RepeatedScopeStatsTest.task(id, "t" + id, null, 20, null, null);
  }

  private static ScopeRecord scope(
      long id,
      ScopeRecord.ParentRef parent,
      String joiner,
      Integer closeMs,
      Integer cancelMs,
      String cause,
      TaskRecord... tasks) {
    return new ScopeRecord(
        id,
        "quote-" + id,
        "main",
        1L,
        T0,
        closeMs == null ? null : T0.plusMillis(closeMs),
        List.of(tasks),
        parent,
        cancelMs == null ? null : T0.plusMillis(cancelMs),
        null,
        joiner,
        cause);
  }

  private static ScopeRecord cancelledBy(String joiner, String cause, TaskRecord... tasks) {
    return scope(1, null, joiner, 100, 10, cause, tasks);
  }

  /** One mirror failed, one answered, one was cancelled. */
  private static ScopeRecord answered(long id) {
    return scope(id, null, ANY, 100, 10, JOINER, failed(1, 5), ok(2, 10), cancelledTask(3));
  }

  private static String outcome(ScopeRecord scope) {
    return HtmlRenderer.scopeOutcome(scope);
  }

  // ── the rule ───────────────────────────────────────────────────────────────

  @Test
  void answeredScopeIsASuccessWhateverItsOtherTasksDid() {
    assertThat(outcome(answered(1))).isEqualTo("success");
    for (var other :
        List.of(failed(1, 5), failed(1, 15), cancelledTask(1), neverStarted(1), ok(1, 12))) {
      assertThat(outcome(cancelledBy(ANY, JOINER, other, ok(2, 10))))
          .as("%s", other)
          .isEqualTo("success");
    }
  }

  @Test
  void scopeWithoutAnAnswerKeepsItsOutcome() {
    assertThat(outcome(scope(1, null, ANY, 100, null, null, failed(1, 5), failed(2, 6))))
        .isEqualTo("failed");
    assertThat(outcome(cancelledBy(ANY, JOINER, cancelledTask(1)))).isEqualTo("cancelled");
    for (var cause :
        List.of(
            ScopeCancelledEvent.CAUSE_TIMEOUT,
            ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED,
            ScopeCancelledEvent.CAUSE_CLOSE)) {
      assertThat(outcome(cancelledBy(ANY, cause, failed(1, 5), ok(2, 15))))
          .as(cause)
          .isEqualTo("failed");
      assertThat(outcome(cancelledBy(ANY, cause, cancelledTask(1), ok(2, 15))))
          .as(cause)
          .isEqualTo("cancelled");
    }
  }

  @Test
  void missingEventsKeepTheOutcome() {
    assertThat(outcome(scope(1, null, ANY, null, 10, JOINER, failed(1, 5), ok(2, 10))))
        .isEqualTo("incomplete");
    var noCompletion = task(3, null, null);
    assertThat(outcome(cancelledBy(ANY, JOINER, failed(1, 5), ok(2, 10), noCompletion)))
        .isEqualTo("failed");
    assertThat(outcome(cancelledBy(ANY, JOINER, ok(2, 10), noCompletion))).isEqualTo("incomplete");
  }

  @Test
  void otherJoinersKeepTheirOutcome() {
    for (var joiner :
        Arrays.asList(
            null,
            "Joiner.allUntil",
            "Joiner.awaitAllSuccessfulOrThrow",
            "Joiner.allSuccessfulOrThrow",
            "com.acme.Joiner.anySuccessfulOrThrow")) {
      assertThat(outcome(cancelledBy(joiner, JOINER, failed(1, 5), ok(2, 10))))
          .as("%s", joiner)
          .isEqualTo("failed");
      assertThat(outcome(cancelledBy(joiner, JOINER, ok(2, 10), cancelledTask(3))))
          .as("%s", joiner)
          .isEqualTo("cancelled");
    }
  }

  /** Every mix of the tasks below, cause and close: the outcome and the verdict never disagree. */
  @Test
  void outcomeIsASuccessExactlyWhenTheVerdictIs() {
    var others =
        List.of(
            failed(1, 5), failed(1, 15), cancelledTask(1), neverStarted(1), task(1, null, null));
    int succeeded = 0;
    int not = 0;
    for (var a : others) {
      for (var b : others) {
        var second =
            new TaskRecord(
                3, "t3", "w", 103, b.forkTime(), b.completionTime(), b.outcome(), b.callSite());
        for (var cause : Arrays.asList(null, "", "later", JOINER, "timeout", "close")) {
          for (var close : Arrays.asList(null, 100)) {
            for (var cancel : Arrays.asList(null, 10)) {
              var s = scope(1, null, ANY, close, cancel, cause, a, ok(2, 10), second);
              var run = Run.of(new TraceModel(List.of(s))).get(0);
              boolean verdict = RunVerdict.of(run, s) == RunVerdict.SUCCEEDED;
              assertThat("success".equals(outcome(s))).as("%s", s).isEqualTo(verdict);
              if (verdict) succeeded++;
              else not++;
            }
          }
        }
      }
    }
    assertThat(succeeded).isPositive();
    assertThat(not).isPositive();
  }

  @Test
  void nestedAnsweredScopeIsASuccessAndItsParentKeepsItsOwn() {
    var root = scope(1, null, null, 100, null, null, failed(1, 90));
    var middle =
        scope(2, new ScopeRecord.ParentRef(1, "quote-1", 1), null, 80, null, null, ok(1, 70));
    var leaf =
        scope(
            3,
            new ScopeRecord.ParentRef(2, "quote-2", 1),
            ANY,
            60,
            10,
            JOINER,
            failed(1, 5),
            ok(2, 10));
    var html = ClassicReport.render(new TraceModel(List.of(root, middle, leaf)));

    assertThat(outcome(leaf)).isEqualTo("success");
    assertThat(outcome(root)).isEqualTo("failed");
    assertThat(html).contains("data-outcome=\"failed\"");
  }

  // ── every place that uses it ───────────────────────────────────────────────

  @Test
  void repeatedScopesCountAnsweredScopesAsSuccess() {
    var model = new TraceModel(List.of(answered(1), answered(2), answered(3)));

    var group = RepeatedScopeStatsTest.only(model);
    assertThat(group.success()).isEqualTo(3);
    assertThat(group.failed()).isZero();
    assertThat(group.cancelled()).isZero();
    // The tasks are counted as before
    assertThat(group.tasks()).extracting(RepeatedScopeStats.TaskRow::failed).contains(3);
    assertThat(group.tasks()).extracting(RepeatedScopeStats.TaskRow::cancelled).contains(3);
    assertThat(group.withCriticalPath()).isZero();

    assertThat(TraceModelJson.toJson(model))
        .contains("\"instances\":3,\"success\":3,\"failed\":0,\"cancelled\":0,\"incomplete\":0");
  }

  @Test
  void summaryGroupFilterAndOverviewReadSuccess() {
    var html = ClassicReport.render(new TraceModel(List.of(answered(1), answered(2), answered(3))));

    assertThat(html)
        .contains("<span class=\"count-success\">3 success</span>")
        .contains("3/3 success")
        .contains("success 3 &nbsp;·&nbsp; failed 0 (0.0%) &nbsp;·&nbsp; cancelled 0 (0.0%)")
        .contains("data-outcome=\"success\"")
        .doesNotContain("data-outcome=\"failed\"")
        .doesNotContain("data-outcome=\"cancelled\"");
    // The mirrors' own rows still say what happened to them
    assertThat(html).contains("outcome-failed").contains("outcome-cancelled");
  }

  @Test
  void overviewBarHasTheSuccessColour() {
    var failing = scope(9, null, null, 100, null, null, failed(1, 5));
    String success = overviewFill(ClassicReport.render(new TraceModel(List.of(answered(1)))));

    assertThat(success)
        .isEqualTo(
            overviewFill(
                ClassicReport.render(
                    new TraceModel(List.of(scope(1, null, null, 100, null, null, ok(1, 5)))))))
        .isNotEqualTo(overviewFill(ClassicReport.render(new TraceModel(List.of(failing)))));
  }

  /** The first bar colour of the recording timeline: the only {@code style="fill:} on the page. */
  private static String overviewFill(String html) {
    int at = html.indexOf("style=\"fill:");
    assertThat(at).isPositive();
    return html.substring(at, html.indexOf('"', at + 7));
  }

  /** Answered scopes no longer take the condensed report's places for scopes that went wrong. */
  @Test
  void condensedReportDoesNotTakeAnsweredScopesForProblems() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= 20; i++) scopes.add(answered(i));
    scopes.add(scope(99, null, null, 100, null, null, failed(1, 5)));

    var html = ClassicReport.render(new TraceModel(scopes), SLOW, 5);

    assertThat(html).contains("20 success, 1 failed, 0 cancelled");
    var selection = CondensedReport.select(scopes, java.util.Map.of());
    assertThat(selection.problems()).extracting(ScopeRecord::scopeId).containsExactly(99L);
  }

  // ── a real recording ───────────────────────────────────────────────────────

  /** One mirror fails, then one answers, and the joiner cancels the third. */
  @Test
  void recordedRaceWithAFailedAndACancelledMirrorIsASuccess() throws Exception {
    var jfr = tempDir.resolve("race.jfr");
    var model =
        JfrParser.parse(
            TestRecordings.record(
                jfr,
                (r, f) -> {
                  for (int i = 1; i <= 2; i++) race("race-" + i);
                }));

    var group = RepeatedScopeStatsTest.only(model);
    assertThat(group.key()).isEqualTo("race");
    assertThat(group.success()).isEqualTo(2);
    for (var s : model.scopes()) {
      assertThat(s.tasks())
          .extracting(t -> t.outcome().getClass().getSimpleName())
          .containsExactly("Failed", "Success", "Cancelled");
    }
  }

  private static void race(String name) throws Exception {
    var blocked = new CountDownLatch(1);
    var failing = new CountDownLatch(1);
    try (var scope = TracedScope.open(name, Joiner.<String>anySuccessfulOrThrow())) {
      var failedThread = new Thread[1];
      scope.fork(
          "fails",
          () -> {
            failedThread[0] = Thread.currentThread();
            failing.countDown();
            throw new IllegalStateException("503");
          });
      scope.fork(
          "answers",
          () -> {
            failing.await();
            failedThread[0].join(); // its failure is recorded and seen by the joiner
            blocked.await();
            return "ok";
          });
      scope.fork(
          "blocks",
          () -> {
            blocked.countDown();
            new CountDownLatch(1).await();
            return "never";
          });
      scope.join();
    }
  }
}
