package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.CancelFactsTest.joined;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.ALL_UNTIL;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.ANY;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.AWAIT_ALL;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.JOINER;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.TIMEOUT;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.cancelled;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.failed;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.ok;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.running;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.s;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.task;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.ionutbanu.scopetracer.analyzer.FindingTest.Scope;
import com.ionutbanu.scopetracer.analyzer.OverviewWords.Flag;
import com.ionutbanu.scopetracer.analyzer.RepeatedScopeStats.Percentiles;
import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The sentences of the overview, each asserted whole, on hand-built models and recordings. */
class OverviewWordsTest {

  private static final String CLOSE = ScopeCancelledEvent.CAUSE_CLOSE;
  private static final String INTERRUPTED = ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED;
  private static final String CUSTOM = "com.acme.Quorum";

  // ── builders ───────────────────────────────────────────────────────────────

  /** The words for a recording, with those of its first kind asked for by name. */
  private record Told(RecordingSummary summary, OverviewWords words) {

    KindSummary kind() {
      return summary.kinds().get(0);
    }

    List<String> flags() {
      return words.standsOut(kind()).stream().map(f -> f.css() + " " + f.text()).toList();
    }

    String line() {
      return text(words.summary(kind()));
    }

    String time() {
      return text(words.whatSetsTheTime(kind()));
    }

    String cancelling() {
      return text(words.didCancellingWork(kind()));
    }

    String lede() {
      return text(words.lede());
    }

    /** The sentence of the one finding of {@code type}. */
    String finding(Class<? extends Finding> type) {
      return text(findingHtml(type));
    }

    String findingHtml(Class<? extends Finding> type) {
      var found = summary.findings().get(kind().key()).stream().filter(type::isInstance).toList();
      assertThat(found).hasSize(1);
      return words.finding(found.get(0));
    }

    /** Everything the words say. */
    List<String> all() {
      var all = new ArrayList<String>(List.of(words.headline(), words.lede()));
      for (var kind : summary.kinds()) {
        words.standsOut(kind).forEach(f -> all.add(f.text()));
        all.add(words.summary(kind));
        all.add(words.whatSetsTheTime(kind));
        all.add(words.didCancellingWork(kind));
        summary.findings().get(kind.key()).forEach(f -> all.add(words.finding(f)));
      }
      return all;
    }
  }

  private static Told told(TraceModel model) {
    var summary = RecordingSummary.of(model, SlowCancel.DEFAULT_THRESHOLD);
    return new Told(summary, new OverviewWords(summary, SlowCancel.Context.of(model)));
  }

  /** Of a recording that ended at 2 s. */
  private static Told told(ScopeRecord... scopes) {
    return told(new TraceModel(List.of(scopes), TraceModel.LeftOut.NONE, T0.plusMillis(2000)));
  }

  @SafeVarargs
  private static Told told(Stream<ScopeRecord>... scopes) {
    return told(Stream.of(scopes).flatMap(s -> s).toArray(ScopeRecord[]::new));
  }

  /** {@code n} scopes with the ids from {@code first}. */
  private static Stream<ScopeRecord> many(int n, int first, IntFunction<ScopeRecord> scope) {
    return IntStream.range(first, first + n).mapToObj(scope);
  }

  private static String text(String html) {
    return html.replaceAll("<[^>]*>", "")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&amp;", "&");
  }

  private static TaskRecord named(long id, String name, CallSite site) {
    return RepeatedScopeStatsTest.ok(id, name, site, 0, 5);
  }

  private static TaskRecord threw(int line, String type, String message) {
    return task(1, null, line, 0, 5, new TaskOutcome.Failed(type, message, null));
  }

  /** {@code s}, cancelled on the thread of its task {@code taskId}, as its joiner would. */
  private static ScopeRecord by(long taskId, ScopeRecord s) {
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
        100 + taskId,
        s.joiner(),
        s.cancelCause(),
        s.timeout());
  }

  /** An {@code anySuccessfulOrThrow} run answered by the task on {@code line}, 1 or 2. */
  private static ScopeRecord answered(long id, int line) {
    return by(
        1, s(id).joiner(ANY).cancel(5, JOINER).of(ok(1, line, 0, 5), cancelled(2, 3 - line, 0, 6)));
  }

  /** Two tasks of which the one on {@code line}, 1 or 2, finished last. */
  private static ScopeRecord last(long id, int line) {
    return s(id).of(ok(1, line, 0, 9), ok(2, 3 - line, 0, 5));
  }

  private static ScopeRecord failedRun(long id) {
    return s(id).joiner(AWAIT_ALL).of(failed(1, 1, 0, 5));
  }

  private static ScopeRecord lateRun(long id) {
    return s(id).cancel(50, TIMEOUT).timeout(50).of();
  }

  private static ScopeRecord stuckRun(long id, int line, int afterMs) {
    return s(id).cancel(10, JOINER).of(cancelled(1, line, 0, 10 + afterMs));
  }

  /** Whose failure is known to come from a nested scope that does not say what it threw. */
  private static Stream<ScopeRecord> noNamedCause(long id) {
    return Stream.of(
        s(id).of(failed(1, 1, 0, 10)),
        s(id + 1000, "x").under(id, 1).close(null).of(failed(1, 2, 0, 5)));
  }

  // ── headline ───────────────────────────────────────────────────────────────

  @Test
  void anEmptyRecordingHasNoHeadlineAndNoLede() {
    var words = told(new ScopeRecord[0]).words();

    assertThat(words.headline()).isEmpty();
    assertThat(words.lede()).isEmpty();
  }

  @Test
  void headlineSpansTheFirstOpenToTheLastClose() {
    var first = s(1, "a");
    first.openMs = 500;
    var second = s(2, "a").close(3000);
    second.openMs = 600;
    assertThat(told(first.of(), second.of(), s(3, "b").close(700).of()).words().headline())
        .isEqualTo("3 runs of 2 kinds over 3.000s");
    assertThat(told(first.of()).words().headline()).isEqualTo("1 run of 1 kind over 500.00ms");
    assertThat(told(many(1496, 1, i -> s(i).of())).words().headline())
        .isEqualTo("1,496 runs of 1 kind over 1.000s");
  }

  @Test
  void headlineHasNoSpanWhenARootHasNoClose() {
    assertThat(told(s(1, "a").of(), s(2, "b").close(null).of()).words().headline())
        .isEqualTo("2 runs of 2 kinds");
  }

  // ── lede ───────────────────────────────────────────────────────────────────

  @Test
  void ledeSaysEveryRunSucceeded() {
    assertThat(told(s(1).of()).lede()).isEqualTo("The one run succeeded.");
    assertThat(told(s(1, "a").of(), s(2, "b").of()).lede()).isEqualTo("Every run succeeded.");
  }

  @Test
  void ledeCountsTheRunsThatDidNotSucceedWithoutAFinding() {
    assertThat(
            told(
                    s(1, "a").of(),
                    s(2, "a").cancel(5, CLOSE).of(),
                    s(3, "a").of(cancelled(1, 1, 0, 5)),
                    s(4, "b").cancel(5, INTERRUPTED).of(),
                    s(5, "b").cancel(5, CLOSE).of())
                .lede())
        .isEqualTo(
            "No finding stands out, but not every run succeeded: 3 cancelled, 1 with tasks"
                + " cancelled.");
  }

  @Test
  void ledeClauseOfEveryProblemFinding() {
    assertThat(told(failedRun(1)).lede()).isEqualTo("Worth a look: 1 a run failed at run:1.");
    assertThat(told(failedRun(1), failedRun(2)).lede())
        .isEqualTo("Worth a look: 2 a runs failed at run:1.");

    // One of the two does not say whether join() threw
    var unknown = s(1).of(failed(1, 1, 0, 5));
    assertThat(told(unknown).lede()).isEqualTo("Worth a look: 1 a run had a task fail at run:1.");
    assertThat(told(unknown, failedRun(2)).lede())
        .isEqualTo("Worth a look: 2 a runs had a task fail at run:1.");

    var empty = s(1).joiner(ANY).of();
    assertThat(told(empty).lede()).isEqualTo("Worth a look: 1 a run failed.");
    assertThat(told(empty, s(2).joiner(ANY).of()).lede())
        .isEqualTo("Worth a look: 2 a runs failed.");
    assertThat(told(noNamedCause(1)).lede()).isEqualTo("Worth a look: 1 a run had a task fail.");
    assertThat(told(noNamedCause(1), noNamedCause(2)).lede())
        .isEqualTo("Worth a look: 2 a runs had a task fail.");

    assertThat(told(stuckRun(1, 1, 500)).lede())
        .isEqualTo("Worth a look: run:1 in a kept running after a cancel in 1 run.");
    assertThat(told(stuckRun(1, 1, 500), stuckRun(2, 1, 500)).lede())
        .isEqualTo("Worth a look: run:1 in a kept running after a cancel in 2 runs.");

    assertThat(told(lateRun(1)).lede()).isEqualTo("Worth a look: 1 a run hit a deadline.");
    assertThat(told(lateRun(1), lateRun(2)).lede())
        .isEqualTo("Worth a look: 2 a runs hit a deadline.");

    IntFunction<ScopeRecord> hidden = i -> s(i).joiner(ALL_UNTIL).of(failed(1, 1, 0, 5));
    assertThat(told(many(1, 1, hidden)).lede())
        .isEqualTo("Worth a look: run:1 in a failed in 1 run without join() throwing.");
    assertThat(told(many(2, 1, hidden)).lede())
        .isEqualTo("Worth a look: run:1 in a failed in 2 runs without join() throwing.");

    assertThat(told(s(1).close(null).of()).lede())
        .isEqualTo("Worth a look: 1 a run is not shown finishing.");
    assertThat(told(s(1).close(null).of(), s(2).close(null).of()).lede())
        .isEqualTo("Worth a look: 2 a runs are not shown finishing.");
  }

  /** A run of kind {@code kind} failing on {@code line}. */
  private static ScopeRecord fails(long id, String kind, int line) {
    return s(id, kind).joiner(AWAIT_ALL).of(failed(1, line, 0, 5));
  }

  @Test
  void ledeTakesOneFindingOfEachKindInTurn() {
    // a has three, b two, and a comes first with more runs in problem findings
    var five =
        List.of(
            fails(1, "a", 1),
            fails(2, "a", 1),
            fails(3, "a", 2),
            fails(4, "a", 3),
            fails(5, "b", 4),
            fails(6, "b", 5));

    assertThat(told(five.subList(0, 4).stream()).lede())
        .isEqualTo(
            "Worth a look: 2 a runs failed at run:1; 1 a run failed at run:2; 1 a run failed at"
                + " run:3.");
    assertThat(told(five.stream()).lede())
        .isEqualTo(
            "Worth a look: 2 a runs failed at run:1; 1 b run failed at run:4; 1 a run failed at"
                + " run:2; 1 b run failed at run:5. 1 more finding is listed below.");
    assertThat(told(five.stream(), Stream.of(fails(7, "c", 6))).lede())
        .isEqualTo(
            "Worth a look: 2 a runs failed at run:1; 1 b run failed at run:4; 1 c run failed at"
                + " run:6; 1 a run failed at run:2. 2 more findings are listed below.");
  }

  // ── flags ──────────────────────────────────────────────────────────────────

  @Test
  void everyFlagInOrder() {
    var told =
        told(
            failedRun(1),
            failedRun(2),
            s(3).of(failed(1, 1, 0, 5)),
            // One run in two findings about an ignored cancel, and two tasks that hid a failure
            s(4).cancel(10, JOINER).of(ok(1, 1, 0, 500), ok(2, 2, 0, 500)),
            lateRun(5),
            s(6).joiner(ALL_UNTIL).of(failed(1, 1, 0, 5), failed(2, 2, 0, 5)),
            s(7).close(null).of(),
            s(8).cancel(5, CLOSE).of(),
            s(9).of(cancelled(1, 1, 0, 5)));

    assertThat(told.flags())
        .containsExactly(
            "f-fail 2 failed",
            "f-fail 1 with a task failed",
            "f-warn 1 ignored a cancel",
            "f-cancel 1 hit a deadline",
            "f-cancel 1 with failure ignored",
            "f-cancel 1 unfinished",
            "f-cancel 1 cancelled",
            "f-cancel 1 with tasks cancelled");
  }

  @Test
  void aKindCancelledOnPurposeIsNothingUnusual() {
    var withAFailedMirror =
        by(
            2,
            s(2).joiner(ANY)
                .cancel(5, JOINER)
                .of(failed(1, 1, 0, 2), ok(2, 2, 0, 5), cancelled(3, 3, 0, 6)));

    var told = told(answered(1, 1), withAFailedMirror);

    assertThat(told.words().standsOut(told.kind()))
        .containsExactly(new Flag("f-ok", "nothing unusual"));
    assertThat(told.lede()).isEqualTo("Every run succeeded.");
    assertThat(told.cancelling())
        .isEqualTo(
            "All 2 runs cancelled whatever was still running once one task answered; that is what"
                + " anySuccessfulOrThrow does. Tasks still running at a cancel (2 of them) ended"
                + " within 1.00ms.");
  }

  // ── a kind's summary line ──────────────────────────────────────────────────

  @Test
  void everyVerdictOfTheSummaryLine() {
    var tookOneSecond = " It took 1.000s.";
    assertThat(told(s(1).of()).line()).isEqualTo("1 run: succeeded." + tookOneSecond);
    assertThat(told(failedRun(1)).line()).isEqualTo("1 run: failed." + tookOneSecond);
    assertThat(told(s(1).joiner(ALL_UNTIL).of(failed(1, 1, 0, 5))).line())
        .isEqualTo("1 run: with failure ignored." + tookOneSecond);
    assertThat(told(s(1).of(failed(1, 1, 0, 5))).line())
        .isEqualTo("1 run: with a task failed." + tookOneSecond);
    assertThat(told(lateRun(1)).line()).isEqualTo("1 run: timed out." + tookOneSecond);
    assertThat(told(s(1).cancel(5, CLOSE).of()).line())
        .isEqualTo("1 run: cancelled." + tookOneSecond);
    assertThat(told(s(1).of(cancelled(1, 1, 0, 5))).line())
        .isEqualTo("1 run: with tasks cancelled." + tookOneSecond);
    assertThat(told(s(1).close(null).of()).line())
        .isEqualTo("1 run: unfinished. No run has a recorded end.");
  }

  @Test
  void summaryLineOfOneAndOfSeveralVerdicts() {
    assertThat(told(s(1).close(100).of(), s(2).close(300).of()).line())
        .isEqualTo("2 runs: all succeeded. Usually 200.00ms; the slowest took 300.00ms.");
    // Most runs first, a tie in the order of the verdicts
    assertThat(
            told(lateRun(1), failedRun(2), s(3).cancel(5, CLOSE).of(), s(4).cancel(5, CLOSE).of())
                .line())
        .isEqualTo(
            "4 runs: 2 cancelled, 1 failed, 1 timed out. Usually 1.000s; the slowest took 1.000s.");
  }

  @Test
  void summaryLineSaysWhichRunsTheTimesAreOf() {
    IntFunction<ScopeRecord> open = i -> s(i).close(null).of();
    IntFunction<ScopeRecord> closed = i -> s(i).close(i * 10).of();

    assertThat(told(many(2, 1, open)).line())
        .isEqualTo("2 runs: all unfinished. No run has a recorded end.");
    assertThat(told(many(1, 1, closed), many(1, 9, open)).line())
        .isEqualTo(
            "2 runs: 1 succeeded, 1 unfinished. The one run with a recorded end took 10.00ms.");
    assertThat(told(many(4, 1, closed), many(1, 9, open)).line())
        .isEqualTo(
            "5 runs: 4 succeeded, 1 unfinished. Usually 25.00ms; the slowest took 40.00ms. These"
                + " times are of the 4 runs with a recorded end.");
    assertThat(told(many(5, 1, closed)).line())
        .isEqualTo("5 runs: all succeeded. Usually 30.00ms; the slowest took 50.00ms.");
    // From 20 runs the 95th percentile is no longer the slowest
    assertThat(told(many(19, 1, closed)).line())
        .isEqualTo("19 runs: all succeeded. Usually 100.00ms; the slowest took 190.00ms.");
    assertThat(told(many(20, 1, closed)).line())
        .isEqualTo(
            "20 runs: all succeeded. Usually 105.00ms; 95% took at most 190.00ms, the slowest"
                + " 200.00ms.");
    assertThat(told(many(40, 1, closed), many(1, 99, open)).line())
        .isEqualTo(
            "41 runs: 40 succeeded, 1 unfinished. Usually 205.00ms; 95% took at most 380.00ms, the"
                + " slowest 400.00ms. These times are of the 40 runs with a recorded end.");
  }

  // ── what sets the time ─────────────────────────────────────────────────────

  @Test
  void theTaskThatFinishedLast() {
    assertThat(told(last(1, 1)).time()).isEqualTo("run:1 finished last in the one run.");
    assertThat(told(last(1, 1), last(2, 1)).time()).isEqualTo("run:1 finished last in all 2 runs.");
    assertThat(told(last(1, 1), last(2, 1), last(3, 2)).time())
        .isEqualTo("run:1 finished last in 2 of the 3 runs, run:2 in 1.");
  }

  @Test
  void sharesAreCountsUnderTwentyRunsAndPercentagesFromThere() {
    assertThat(told(many(18, 1, i -> last(i, 1)), many(1, 19, i -> last(i, 2))).time())
        .isEqualTo("run:1 finished last in 18 of the 19 runs, run:2 in 1.");
    assertThat(told(many(19, 1, i -> last(i, 1)), many(1, 20, i -> last(i, 2))).time())
        .isEqualTo("run:1 finished last in 95% of the runs, run:2 in 5%.");
    assertThat(told(many(20, 1, i -> last(i, 1))).time())
        .isEqualTo("run:1 finished last in all 20 runs.");
    // 0.5% rounds up to 1, 99.5% to 100
    assertThat(told(many(199, 1, i -> last(i, 1)), many(1, 200, i -> last(i, 2))).time())
        .isEqualTo("run:1 finished last in over 99% of the runs, run:2 in 1%.");
    assertThat(told(many(399, 1, i -> last(i, 1)), many(1, 400, i -> last(i, 2))).time())
        .isEqualTo("run:1 finished last in over 99% of the runs, run:2 in under 1%.");
  }

  @Test
  void theTaskThatAnsweredFirst() {
    assertThat(told(answered(1, 1), answered(2, 1), answered(3, 2)).time())
        .isEqualTo("run:1 answered first in 2 of the 3 runs, run:2 in 1.");
  }

  @Test
  void theTaskAfterWhichAQuorumStoppedWaiting() {
    IntFunction<ScopeRecord> quorum =
        i ->
            by(
                1,
                s(i).joiner(CUSTOM)
                    .cancel(5, JOINER)
                    .of(ok(1, 1, 0, 5), ok(2, 2, 0, 3), cancelled(3, 3, 0, 6)));
    assertThat(told(many(2, 1, quorum)).time())
        .isEqualTo("join() stopped waiting when run:1 succeeded in all 2 runs.");
    // A mix: one run waited for all
    assertThat(told(answered(1, 1), last(2, 2)).time())
        .isEqualTo("join() stopped waiting when run:1 succeeded in 1 of the 2 runs, run:2 in 1.");
  }

  @Test
  void anOlderRecordingDoesNotSayWhichAnswerWasTaken() {
    var older = s(1).joiner(ANY).of(ok(1, 1, 0, 5), ok(2, 2, 0, 9));
    assertThat(told(older).time())
        .isEqualTo(
            "The recording holds no cancel event, so it does not say which answer join() took.");
    // With one task there is no question
    assertThat(told(s(1).joiner(ANY).of(ok(1, 1, 0, 5))).time())
        .isEqualTo("run:1 finished last in the one run.");
  }

  @Test
  void aRunWhoseAnswerIsNotRecordedCountsForNoTask() {
    var older = s(1).joiner(ANY).of(ok(1, 1, 0, 5), ok(2, 2, 0, 9));
    var told = told(older);
    assertThat(told.kind().setterShares()).isEmpty();
    assertThat(told.kind().deepestSetterShares()).isEmpty();
    assertThat(told.kind().endedBy()).containsOnly(Map.entry(RunFacts.EndedBy.UNATTRIBUTED, 1));
    assertThat(told.kind().shape().tasks()).allMatch(t -> t.setterCount() == 0);
    assertThat(told.kind().shape().tasks()).allMatch(t -> t.setterEligible() == 0);
    assertThat(told.summary().findings().get(told.kind().key()))
        .filteredOn(Finding.Slowest.class::isInstance)
        .allMatch(f -> ((Finding.Slowest) f).taskKey() == null);
    // Beside a run that names no task for another reason
    var late = s(2).joiner(ANY).cancel(50, TIMEOUT).timeout(50).of();
    assertThat(told(older, late).time())
        .isEqualTo(
            "The recording holds no cancel event, so it does not say which answer join() took."
                + " The other run names no task: it reached a deadline.");
  }

  /** The scopes {@code task} of {@code parent} opened, whose task on {@code line} was last. */
  private static ScopeRecord under(long id, String name, long parent, long task, int line) {
    return s(id, name).under(parent, task).close(8).of(ok(1, line, 0, 7));
  }

  @Test
  void theScopesASetterOpensAreNamedWhenAllItsTasksOpenedThem() {
    assertThat(told(last(1, 1), under(11, "load", 1, 1, 5)).time())
        .isEqualTo(
            "run:1 (which opens load) finished last in the one run. Followed down through the"
                + " nested scopes, it was run:5 in the one run.");
    assertThat(
            told(
                    last(1, 1),
                    last(2, 1),
                    last(3, 2),
                    under(11, "load", 1, 1, 5),
                    under(12, "check", 1, 1, 6),
                    under(21, "load", 2, 1, 5),
                    under(22, "check", 2, 1, 6),
                    under(31, "load", 3, 2, 5),
                    under(32, "check", 3, 2, 5))
                .time())
        .isEqualTo(
            "run:1 (which opens check and load) finished last in 2 of the 3 runs, run:2 in 1."
                + " Followed down through the nested scopes, it was run:6 in 2 of the 3 runs, run:2"
                + " in 1.");
    // Only one of the two opened one
    assertThat(told(last(1, 1), last(2, 1), under(11, "load", 1, 1, 5)).time())
        .startsWith("run:1 finished last in all 2 runs.");
    // Both opened one scope, only one of the two opened the other
    assertThat(
            told(
                    last(1, 1),
                    last(2, 1),
                    under(11, "load", 1, 1, 5),
                    under(12, "check", 1, 1, 6),
                    under(21, "load", 2, 1, 5))
                .time())
        .startsWith("run:1 finished last in all 2 runs.");
  }

  @Test
  void aScopeIsNamedOnlyWhenEveryTaskOpenedItHoweverOften() {
    assertThat(
            told(last(1, 1), last(2, 1), under(11, "load", 1, 1, 5), under(12, "load", 1, 1, 5))
                .time())
        .startsWith("run:1 finished last in all 2 runs.");
    assertThat(
            told(
                    last(1, 1),
                    last(2, 1),
                    under(11, "load", 1, 1, 5),
                    under(12, "load", 1, 1, 5),
                    under(21, "load", 2, 1, 5),
                    under(22, "load", 2, 1, 5))
                .time())
        .startsWith("run:1 (which opens load) finished last in all 2 runs.");
  }

  /** An {@code anySuccessfulOrThrow} scope of two successes under task 1 of {@code parent}. */
  private static ScopeRecord unrecordedAnswer(long id, long parent, int first) {
    return s(id, "pick")
        .under(parent, 1)
        .joiner(ANY)
        .close(8)
        .of(ok(1, first, 0, 3), ok(2, first + 1, 0, 7));
  }

  @Test
  void followingDownStopsAtAScopeWhoseAnswerIsNotRecorded() {
    var one = told(last(1, 1), unrecordedAnswer(11, 1, 7));
    assertThat(one.time()).isEqualTo("run:1 (which opens pick) finished last in the one run.");
    assertThat(one.kind().deepestSetterShares()).isEqualTo(one.kind().setterShares());

    var two = told(last(1, 1), under(11, "load", 1, 1, 5), unrecordedAnswer(111, 11, 7));
    assertThat(two.time())
        .isEqualTo(
            "run:1 (which opens load) finished last in the one run. Followed down through the"
                + " nested scopes, it was run:5 in the one run.");
    assertThat(two.kind().deepestSetterShares())
        .extracting(KindSummary.Share::label)
        .containsExactly("Checkout#run:5");
  }

  @Test
  void aRecordedNestedAnswerIsFollowedAndAnUnrecordedOneIsNot() {
    IntFunction<ScopeRecord> recorded =
        root ->
            by(
                1,
                s(10 + root, "pick")
                    .under(root, 1)
                    .joiner(ANY)
                    .close(8)
                    .cancel(3, JOINER)
                    .of(ok(1, 7, 0, 3), cancelled(2, 8, 0, 4)));
    var told =
        told(
            last(1, 1),
            last(2, 1),
            last(3, 1),
            recorded.apply(1),
            recorded.apply(2),
            unrecordedAnswer(13, 3, 7));
    assertThat(told.time())
        .isEqualTo(
            "run:1 (which opens pick) finished last in all 3 runs. Followed down through the"
                + " nested scopes, it was run:7 in 2 of the 3 runs, run:1 in 1.");
  }

  @Test
  void theOtherRunsNameNoTask() {
    assertThat(told(last(1, 1), last(2, 1), lateRun(3)).time())
        .isEqualTo(
            "run:1 finished last in all 2 runs where one task set the time. The other run names no"
                + " task: it reached a deadline.");
    assertThat(told(last(1, 1), last(2, 2), failedRun(3), failedRun(4)).time())
        .isEqualTo(
            "run:1 finished last in 1 of the 2 runs where one task set the time, run:2 in 1. The"
                + " other 2 runs name no task: each had a failed task or a join() that threw.");
    assertThat(told(last(1, 1), lateRun(2)).time())
        .isEqualTo(
            "run:1 finished last in the one run where one task set the time. The other run names"
                + " no task: it reached a deadline.");
    assertThat(told(many(20, 1, i -> last(i, 1 + i % 2)), many(1, 21, i -> lateRun(i))).time())
        .isEqualTo(
            "run:1 finished last in 50% of the runs where one task set the time, run:2 in 50%. The"
                + " other run names no task: it reached a deadline.");
  }

  @Test
  void noRunNamesATask() {
    String no = "No run's time can be put down to one task. ";
    assertThat(told(lateRun(1)).time())
        .isEqualTo(no + "The one run names no task: it reached a deadline.");
    assertThat(told(failedRun(1), failedRun(2)).time())
        .isEqualTo(no + "The 2 runs name no task: each had a failed task or a join() that threw.");
    assertThat(told(s(1).cancel(5, CLOSE).of()).time())
        .isEqualTo(no + "The one run names no task: it was ended by its owner.");
    assertThat(told(s(1).of()).time())
        .isEqualTo(
            no + "The one run names no task: it ended without the recording saying by which task.");
    assertThat(told(s(1).close(null).of()).time())
        .isEqualTo(no + "The one run names no task: it is not shown finishing.");
  }

  @Test
  void severalReasonsForNoTaskEachHaveTheirCount() {
    IntFunction<Stream<ScopeRecord>> each =
        i ->
            Stream.of(
                s(10 * i + 4).close(null).of(),
                s(10 * i + 3).of(),
                s(10 * i + 2).cancel(5, CLOSE).of(),
                failedRun(10 * i + 1),
                lateRun(10 * i));
    String no = "No run's time can be put down to one task. ";
    assertThat(told(each.apply(1)).time())
        .isEqualTo(
            no
                + "The 5 runs name no task: 1 reached a deadline, 1 had a failed task or a join()"
                + " that threw, 1 was ended by its owner, 1 ended without the recording saying by"
                + " which task, 1 is not shown finishing.");
    assertThat(told(each.apply(1), each.apply(2)).time())
        .isEqualTo(
            no
                + "The 10 runs name no task: 2 reached a deadline, 2 had a failed task or a join()"
                + " that threw, 2 were ended by their owner, 2 ended without the recording saying"
                + " by which task, 2 are not shown finishing.");
  }

  // ── did cancelling work ────────────────────────────────────────────────────

  @Test
  void noCancel() {
    assertThat(told(s(1).of(ok(1, 1, 0, 5))).cancelling())
        .isEqualTo("No cancel was recorded in any run.");
  }

  @Test
  void everyCauseOfACancel() {
    String none = " No task was still running at a cancel.";
    IntFunction<String> cancelledBy =
        i ->
            told(s(1).cancel(5, List.of(JOINER, TIMEOUT, INTERRUPTED, CLOSE, "x").get(i)).of())
                .cancelling();
    String in = "A cancel was recorded in the one run, ";
    assertThat(cancelledBy.apply(0)).isEqualTo(in + "by the joiner." + none);
    assertThat(cancelledBy.apply(1)).isEqualTo(in + "at a deadline." + none);
    assertThat(cancelledBy.apply(2)).isEqualTo(in + "because an owner was interrupted." + none);
    assertThat(cancelledBy.apply(3)).isEqualTo(in + "by close() before join()." + none);
    assertThat(cancelledBy.apply(4))
        .isEqualTo(in + "for a reason this version does not know." + none);

    assertThat(told(s(1).cancel(5, JOINER).of(), s(2).cancel(5, JOINER).of()).cancelling())
        .isEqualTo("A cancel was recorded in all 2 runs, by the joiner." + none);
    assertThat(
            told(s(1).cancel(5, JOINER).of(), s(2).cancel(5, JOINER).of(), lateRun(3), s(4).of())
                .cancelling())
        .isEqualTo(
            "A cancel was recorded in 3 of the 4 runs: by the joiner in 2, at a deadline in 1. A"
                + " run can have more than one."
                + none);
  }

  @Test
  void cancelledOnPurpose() {
    String that =
        " cancelled whatever was still running once one task answered; that is what"
            + " anySuccessfulOrThrow does.";
    String one = " The one task still running at a cancel ended 1.00ms after it.";
    assertThat(told(answered(1, 1)).cancelling()).isEqualTo("The one run" + that + one);
    // A count at any size
    assertThat(told(many(1, 1, i -> answered(i, 1)), many(24, 2, i -> s(i).of())).cancelling())
        .isEqualTo("1 of the 25 runs" + that + one);
    // The answering task was the only one left
    assertThat(told(s(1).joiner(ANY).cancel(5, JOINER).of(ok(1, 1, 0, 5))).cancelling())
        .isEqualTo("The one run" + that + " No task was still running at a cancel.");
  }

  @Test
  void howSoonTasksEnded() {
    IntFunction<String> ended =
        tasks ->
            told(s(1).cancel(10, JOINER)
                    .of(
                        IntStream.rangeClosed(1, tasks)
                            .mapToObj(i -> cancelled(i, 1, 0, 10 + i))
                            .toArray(TaskRecord[]::new)))
                .cancelling();
    String cancel = "A cancel was recorded in the one run, by the joiner. ";
    assertThat(ended.apply(1))
        .isEqualTo(cancel + "The one task still running at a cancel ended 1.00ms after it.");
    assertThat(ended.apply(2))
        .isEqualTo(cancel + "Tasks still running at a cancel (2 of them) ended within 2.00ms.");
    assertThat(ended.apply(19))
        .isEqualTo(cancel + "Tasks still running at a cancel (19 of them) ended within 19.00ms.");
    assertThat(ended.apply(20))
        .isEqualTo(
            cancel
                + "Tasks still running at a cancel ended within 19.00ms in 95% of cases, 20.00ms at"
                + " worst.");
  }

  @Test
  void aTaskThatKeptRunningStartsTheAnswer() {
    String cancel = "Not always. A cancel was recorded in the one run, by the joiner. ";
    assertThat(told(stuckRun(1, 1, 500)).cancelling())
        .isEqualTo(cancel + "In 1 run, run:1 kept running after the cancel, for up to 500.00ms.");
    // The recording ends at 2 s
    assertThat(told(s(1).close(null).cancel(10, JOINER).of(running(1, 1, 0))).cancelling())
        .isEqualTo(
            cancel
                + "In 1 run, run:1 kept running after the cancel, the longest for at least 1.990s.");

    String apart = " Apart from those that kept running and any waiting on them, ";
    var tasks = new ArrayList<TaskRecord>(List.of(cancelled(1, 1, 0, 510)));
    IntFunction<String> withOthers =
        others -> {
          for (int i = tasks.size(); i <= others; i++) tasks.add(ok(i + 1, 2, 0, 10 + i));
          return told(s(1).cancel(10, JOINER).of(tasks.toArray(TaskRecord[]::new))).cancelling();
        };
    String stuck = cancel + "In 1 run, run:1 kept running after the cancel, for up to 500.00ms.";
    assertThat(withOthers.apply(1))
        .isEqualTo(
            stuck + apart + "one task was still running at a cancel and ended 1.00ms after it.");
    assertThat(withOthers.apply(2))
        .isEqualTo(
            stuck + apart + "tasks still running at a cancel (2 of them) ended within 2.00ms.");
    assertThat(withOthers.apply(20))
        .isEqualTo(
            stuck
                + apart
                + "tasks still running at a cancel ended within 19.00ms in 95% of cases, 20.00ms at"
                + " worst.");
  }

  @Test
  void atMostThreeTasksThatKeptRunningAreNamed() {
    IntFunction<String> stuck =
        tasks ->
            told(
                    many(tasks, 1, i -> stuckRun(i, i, 200 + i)),
                    // The first task is in a second run, so its finding is the first
                    many(1, 50, i -> stuckRun(i, 1, 200)))
                .cancelling();
    String all = "Not always. A cancel was recorded in all ";
    assertThat(stuck.apply(2))
        .isEqualTo(
            all
                + "3 runs, by the joiner. In 3 runs, run:1 and run:2 kept running after the cancel,"
                + " for up to 202.00ms.");
    assertThat(stuck.apply(3))
        .isEqualTo(
            all
                + "4 runs, by the joiner. In 4 runs, run:1, run:2 and run:3 kept running after the"
                + " cancel, for up to 203.00ms.");
    assertThat(stuck.apply(5))
        .isEqualTo(
            all
                + "6 runs, by the joiner. In 6 runs, run:1, run:2, run:3 and 2 more kept running"
                + " after the cancel, for up to 205.00ms.");
  }

  @Test
  void endsTheRecordingDoesNotShow() {
    String cancel = "A cancel was recorded in the one run, by close() before join(). ";
    assertThat(told(s(1).cancel(10, CLOSE).of(running(1, 1, 0))).cancelling())
        .isEqualTo(
            cancel + "The recording does not show when 1 task still running at a cancel ended.");
    assertThat(
            told(s(1).cancel(10, CLOSE).of(running(1, 1, 0), running(2, 1, 0), ok(3, 1, 0, 11)))
                .cancelling())
        .isEqualTo(
            cancel
                + "The one task still running at a cancel ended 1.00ms after it. The recording does"
                + " not show when 2 tasks still running at a cancel ended.");
  }

  @Test
  void cancelsWithNoEvent() {
    var unrecorded = s(1).of(cancelled(1, 1, 0, 5));
    String so =
        " something was cancelled with no cancel event, so the recording does not say how long"
            + " tasks ran on.";
    assertThat(told(unrecorded).cancelling()).isEqualTo("In 1 run" + so);
    assertThat(told(unrecorded, joined(s(2).of(), "threw", null, true)).cancelling())
        .isEqualTo("In 2 runs" + so);
    assertThat(told(unrecorded, s(2).cancel(5, CLOSE).of()).cancelling())
        .isEqualTo(
            "A cancel was recorded in 1 of the 2 runs, by close() before join(). No task was still"
                + " running at a cancel. In 1 run"
                + so);
  }

  // ── findings ───────────────────────────────────────────────────────────────

  private static String failure(ScopeRecord... scopes) {
    return told(scopes).finding(Finding.FailedSameWay.class);
  }

  private static String failure(Stream<ScopeRecord> scopes) {
    return failure(scopes.toArray(ScopeRecord[]::new));
  }

  private static ScopeRecord throwing(long id, String type, String message) {
    return s(id).joiner(AWAIT_ALL).of(threw(1, type, message));
  }

  @Test
  void failedTheSameWay() {
    assertThat(failure(throwing(1, "com.acme.Bad$Row", "no row")))
        .isEqualTo("1 run failed: run:1 threw Bad$Row: \"no row\".");
    assertThat(failure(throwing(1, "com.acme.Bad", "row 1"), throwing(2, "com.acme.Bad", "row 27")))
        .isEqualTo("2 runs failed the same way: run:1 threw Bad: \"row …\".");
    assertThat(failure(throwing(1, "com.acme.Bad", null)))
        .isEqualTo("1 run failed: run:1 threw Bad.");
    assertThat(failure(throwing(1, "com.acme.Bad", " ")))
        .isEqualTo("1 run failed: run:1 threw Bad.");
    assertThat(failure(throwing(1, null, null)))
        .isEqualTo("1 run failed: run:1 threw an exception.");
    assertThat(failure(throwing(1, "", "no row")))
        .isEqualTo("1 run failed: run:1 threw an exception: \"no row\".");
    assertThat(failure(throwing(1, "Bad", "one\r\ntwo" + "x".repeat(300))))
        .isEqualTo("1 run failed: run:1 threw Bad: \"one two" + "x".repeat(193) + "…\".");
  }

  @Test
  void failedWithoutTheRecordingSayingThatJoinThrew() {
    assertThat(failure(s(1).of(threw(1, "Bad", "no"))))
        .isEqualTo("1 run had a task fail: run:1 threw Bad: \"no\".");
    assertThat(failure(s(1).of(threw(1, "Bad", "no")), throwing(2, "Bad", "no")))
        .isEqualTo("2 runs had a task fail the same way: run:1 threw Bad: \"no\".");
  }

  /** A run whose cause is the task on line 2 of a nested scope. */
  private static Stream<ScopeRecord> failsBelow(long id, String nested) {
    return Stream.of(
        s(id).joiner(AWAIT_ALL).of(failed(1, 1, 0, 10)),
        s(id + 100, nested)
            .under(id, 1)
            .close(9)
            .joiner(AWAIT_ALL)
            .of(task(1, null, 2, 0, 5, new TaskOutcome.Failed("Bad", "no", null))));
  }

  @Test
  void theNestedScopeOfTheCauseIsNamedWhenEveryRunHasTheSame() {
    assertThat(failure(Stream.concat(failsBelow(1, "load-1"), failsBelow(2, "load-2"))))
        .isEqualTo("2 runs failed the same way: run:2 in load threw Bad: \"no\".");
    assertThat(failure(Stream.concat(failsBelow(1, "load"), failsBelow(2, "check"))))
        .isEqualTo("2 runs failed the same way: run:2 threw Bad: \"no\".");
    assertThat(failure(failsBelow(1, ""))).isEqualTo("1 run failed: run:2 threw Bad: \"no\".");
    // In one of them the cause is in the root
    assertThat(
            failure(
                Stream.concat(
                    failsBelow(1, "load"),
                    Stream.of(s(2).joiner(AWAIT_ALL).of(threw(2, "Bad", "no"))))))
        .isEqualTo("2 runs failed the same way: run:2 threw Bad: \"no\".");
  }

  @Test
  void failedWithNoTaskToName() {
    IntFunction<ScopeRecord> bad = i -> joined(s(i).of(), "threw", "com.acme.Bad", false);
    IntFunction<ScopeRecord> untyped = i -> joined(s(i).of(), "threw", null, false);
    IntFunction<ScopeRecord> empty = i -> s(i).joiner(ANY).of();
    String blameless = ", with no failed task to blame.";

    assertThat(failure(many(1, 1, bad))).isEqualTo("join() threw Bad in 1 run" + blameless);
    assertThat(failure(many(2, 1, bad))).isEqualTo("join() threw Bad in 2 runs" + blameless);
    assertThat(failure(many(1, 1, untyped))).isEqualTo("join() threw in 1 run" + blameless);
    assertThat(failure(many(2, 1, untyped))).isEqualTo("join() threw in 2 runs" + blameless);

    assertThat(failure(many(1, 1, empty))).isEqualTo("1 run forked no tasks, so join() threw.");
    assertThat(failure(many(2, 1, empty))).isEqualTo("2 runs forked no tasks, so join() threw.");

    assertThat(failure(noNamedCause(1)))
        .isEqualTo("1 run had a task fail, with no first failure that can be named.");
    assertThat(failure(Stream.concat(noNamedCause(1), many(1, 2, empty))))
        .isEqualTo("2 runs had a task fail, with no first failure that can be named.");

    assertThat(failure(bad.apply(1), untyped.apply(2)))
        .isEqualTo(
            "2 runs failed with no first failure that can be named, so they may not have failed"
                + " alike.");
    // Its nested scope reached a deadline, so nothing below is to blame
    assertThat(
            failure(
                s(1).joiner(AWAIT_ALL).of(failed(1, 1, 0, 60)),
                s(11, "x").under(1, 1).close(55).cancel(50, TIMEOUT).of()))
        .isEqualTo("1 run failed, and no first failure can be named.");
  }

  @Test
  void ignoredACancel() {
    String end = ". A scope does not close before its tasks end.";
    IntFunction<String> ignored =
        n -> told(many(n, 1, i -> stuckRun(i, 1, 200 + i))).finding(Finding.IgnoredCancel.class);
    assertThat(ignored.apply(1))
        .isEqualTo("run:1 kept running after the cancel in 1 run, for 201.00ms" + end);
    assertThat(ignored.apply(2))
        .isEqualTo(
            "run:1 kept running after the cancel in 2 runs, for 202.00ms and 201.00ms" + end);
    assertThat(ignored.apply(3))
        .isEqualTo(
            "run:1 kept running after the cancel in 3 runs, for 203.00ms, 202.00ms and 201.00ms"
                + end);
    assertThat(ignored.apply(4))
        .isEqualTo(
            "run:1 kept running after the cancel in 4 runs, for 204.00ms, 203.00ms, 202.00ms and"
                + " 201.00ms"
                + end);
    assertThat(ignored.apply(5))
        .isEqualTo(
            "run:1 kept running after the cancel in 5 runs, for 205.00ms, 204.00ms, 203.00ms,"
                + " 202.00ms and 1 more time"
                + end);
    assertThat(ignored.apply(6))
        .isEqualTo(
            "run:1 kept running after the cancel in 6 runs, for 206.00ms, 205.00ms, 204.00ms,"
                + " 203.00ms and 2 more times"
                + end);
    assertThat(
            told(
                    stuckRun(1, 1, 200),
                    s(2).close(null)
                        .cancel(10, JOINER)
                        .of(running(1, 1, 0), cancelled(2, 1, 0, 310)))
                .finding(Finding.IgnoredCancel.class))
        .isEqualTo(
            "run:1 kept running after the cancel in 2 runs, for at least 1.990s, 300.00ms and"
                + " 200.00ms"
                + end);
  }

  @Test
  void hitADeadline() {
    IntFunction<IntFunction<String>> late =
        n ->
            of ->
                told(many(n, 1, i -> lateRun(i)), many(of - n, 100, i -> s(i).of()))
                    .finding(Finding.HitDeadline.class);
    assertThat(late.apply(1).apply(1)).isEqualTo("The one run reached the 50.00ms deadline.");
    assertThat(late.apply(2).apply(2)).isEqualTo("All 2 runs reached the 50.00ms deadline.");
    assertThat(late.apply(20).apply(20)).isEqualTo("All 20 runs reached the 50.00ms deadline.");
    assertThat(late.apply(1).apply(19)).isEqualTo("1 of the 19 runs reached the 50.00ms deadline.");
    assertThat(late.apply(1).apply(20))
        .isEqualTo("1 run reached the 50.00ms deadline, 5% of the runs.");
    assertThat(late.apply(3).apply(20))
        .isEqualTo("3 runs reached the 50.00ms deadline, 15% of the runs.");
    assertThat(late.apply(1).apply(201))
        .isEqualTo("1 run reached the 50.00ms deadline, under 1% of the runs.");
  }

  @Test
  void hitADeadlineWithOrWithoutItsLengthAndATask() {
    var unknown = s(1).cancel(50, TIMEOUT);
    assertThat(told(unknown.of()).finding(Finding.HitDeadline.class))
        .isEqualTo("The one run reached a deadline.");
    assertThat(told(unknown.of(cancelled(1, 1, 0, 51))).finding(Finding.HitDeadline.class))
        .isEqualTo(
            "The one run reached a deadline. Most often still running then: run:1 (1 task).");
    assertThat(
            told(s(1).cancel(50, TIMEOUT)
                    .timeout(50)
                    .of(cancelled(1, 1, 0, 51), cancelled(2, 1, 0, 51)))
                .finding(Finding.HitDeadline.class))
        .isEqualTo(
            "The one run reached the 50.00ms deadline. Most often still running then: run:1 (2"
                + " tasks).");
    // How a recording says that the timeout was not positive
    assertThat(told(s(1).cancel(0, TIMEOUT).timeout(0).of()).finding(Finding.HitDeadline.class))
        .isEqualTo("The one run reached a deadline.");
  }

  @Test
  void hidAFailure() {
    IntFunction<String> hidden =
        n ->
            told(many(n, 1, i -> s(i).joiner(ALL_UNTIL).of(failed(1, 1, 0, 5))))
                .finding(Finding.HiddenFailure.class);
    String so = " and join() did not throw, so the code has to check the subtask to see it.";
    assertThat(hidden.apply(1)).isEqualTo("run:1 failed in 1 run" + so);
    assertThat(hidden.apply(3)).isEqualTo("run:1 failed in 3 runs" + so);
  }

  @Test
  void unfinished() {
    IntFunction<String> open =
        n -> told(many(n, 1, i -> s(i).close(null).of())).finding(Finding.Unfinished.class);
    String why =
        " not shown finishing: the recording has no end for the root scope or for one of its"
            + " tasks.";
    assertThat(open.apply(1)).isEqualTo("1 run is" + why);
    assertThat(open.apply(2)).isEqualTo("2 runs are" + why);
  }

  /** {@code fast} runs of 10 ms, then {@code slow}; the task on line 1 is last in each. */
  private static String slowest(int fast, ScopeRecord... slow) {
    return told(many(fast, 1, i -> s(i).close(10).of(ok(1, 1, 0, 9))), Stream.of(slow))
        .finding(Finding.Slowest.class);
  }

  @Test
  void theSlowestRuns() {
    var setter = s(101).close(500).of(ok(1, 2, 0, 9));
    var other = s(102).close(600).of(ok(1, 2, 0, 9));
    var none = s(103).close(700).of();
    assertThat(slowest(19, setter))
        .isEqualTo("The slowest run took over 10.00ms. In it the time came down to run:2.");
    assertThat(slowest(19, none)).isEqualTo("The slowest run took over 10.00ms.");
    assertThat(slowest(60, setter, other))
        .isEqualTo("The 2 slowest runs took over 10.00ms. In all 2 the time came down to run:2.");
    assertThat(slowest(60, setter, other, none))
        .isEqualTo(
            "The 3 slowest runs took over 10.00ms. In 2 of them the time came down to run:2.");
  }

  @Test
  void failedButAnswered() {
    IntFunction<String> mirrors =
        n ->
            told(many(
                    n,
                    1,
                    i -> s(i).joiner(ANY).cancel(5, JOINER).of(failed(1, 1, 0, 2), ok(2, 2, 0, 5))))
                .finding(Finding.FailedButAnswered.class);
    String that = " still succeeded. That is what anySuccessfulOrThrow is for.";
    assertThat(mirrors.apply(1))
        .isEqualTo("1 run had a task fail and another answer, so it" + that);
    assertThat(mirrors.apply(2))
        .isEqualTo("2 runs had a task fail and another answer, so they" + that);
  }

  // ── names ──────────────────────────────────────────────────────────────────

  /** The label, with its tags, of the last of {@code tasks} to end. */
  private static String label(TaskRecord... tasks) {
    var told = told(s(1).of(tasks));
    return told.words()
        .whatSetsTheTime(told.kind())
        .replaceFirst(" finished last in the one run\\.$", "");
  }

  private static CallSite site(String type, String method, Integer line) {
    return new CallSite(type, method, line);
  }

  @Test
  void aTaskIsNamedByItsOneName() {
    assertThat(label(named(1, "load", null))).isEqualTo("<b class=\"task\">load</b>");
    assertThat(label(named(1, "load", site("com.acme.Shop", "run", 3))))
        .isEqualTo("<b class=\"task\">load</b>");
    assertThat(label(named(1, "Shop#run:3", site("com.acme.Shop", "run", 3))))
        .isEqualTo("<b class=\"task\" title=\"Shop#run:3\">run:3</b>");
    assertThat(label(named(1, " ", null))).isEqualTo("<b class=\"task\">(unnamed)</b>");
  }

  @Test
  void aTaskIsNamedByItsCallSiteWhenItsNamesDiffer() {
    var run = site("com.acme.Shop", "run", 3);
    String shown = "<b class=\"task\" title=\"com.acme.Shop#run:3\">run:3</b>";
    assertThat(label(named(1, "warehouse-1", run), named(2, "warehouse-2", run))).isEqualTo(shown);
    assertThat(label(named(1, null, run))).isEqualTo(shown);
    assertThat(label(named(1, null, site("com.acme.Load", null, null))))
        .isEqualTo("<b class=\"task\" title=\"com.acme.Load\">Load</b>");
  }

  /** The labels of {@code tasks}, which all have different keys, as the lede shows them. */
  private static List<String> labels(TaskRecord... tasks) {
    var scopes = new ArrayList<ScopeRecord>();
    for (var t : tasks) {
      scopes.add(
          s(t.taskId())
              .joiner(AWAIT_ALL)
              .of(
                  new TaskRecord(
                      1,
                      t.taskName(),
                      "",
                      -1,
                      T0.plusMillis(t.taskId()),
                      T0.plusMillis(100),
                      RepeatedScopeStatsTest.failure(),
                      t.callSite())));
    }
    var told = told(scopes.stream());
    return told.summary().findings().get("a").stream()
        .filter(Finding.FailedSameWay.class::isInstance)
        .map(told.words()::finding)
        .map(text -> text(text).replaceAll("1 run failed: (.*) threw .*", "$1"))
        .toList();
  }

  @Test
  void sharedLabelsAreToldApart() {
    // By the class
    assertThat(
            labels(
                named(1, null, site("com.acme.Shop", "run", 3)),
                named(2, null, site("com.acme.Depot", "run", 3)),
                named(3, null, site("com.acme.Depot", "run", 4))))
        .containsExactly("Shop#run:3", "Depot#run:3", "run:4");
    // By the call site, where there is one
    assertThat(
            labels(
                named(1, "load", site("com.acme.Shop", "run", 3)),
                named(2, "load", site("com.acme.Shop", "run", 4)),
                named(3, "load", null)))
        .containsExactly("load (Shop#run:3)", "load (Shop#run:4)", "load");
    // By a number, in the order of the shape: that of the forks
    assertThat(
            labels(
                named(1, null, site("com.acme.Shop", "run", 3)),
                named(2, null, site("org.acme.Shop", "run", 3)),
                named(3, "load", site("com.acme.Shop", "go", 3)),
                named(4, "load", site("org.acme.Shop", "go", 3))))
        .containsExactly(
            "Shop#run:3 (1)", "Shop#run:3 (2)", "load (Shop#go:3) (1)", "load (Shop#go:3) (2)");
  }

  @Test
  void sharedLabelsAreNumberedInTheOrderOfTheShape() {
    var first = s(11, "first").under(1, 1).close(900).cancel(10, JOINER);
    first.openMs = 1;
    var second = s(12, "second").under(1, 1).close(900).cancel(10, JOINER);
    second.openMs = 2;
    var com = site("com.acme.Shop", "run", 3);
    var org = site("org.acme.Shop", "run", 3);
    var stopped = new TaskOutcome.Cancelled();
    var told =
        told(
            s(1).of(ok(1, 1, 0, 950)),
            first.of(RepeatedScopeStatsTest.task(1, null, com, 3, 500, stopped)),
            second.of(RepeatedScopeStatsTest.task(1, null, org, 3, 500, stopped)));

    assertThat(told.lede())
        .isEqualTo(
            "Worth a look: Shop#run:3 (1) in a kept running after a cancel in 1 run; Shop#run:3 (2)"
                + " in a kept running after a cancel in 1 run.");
  }

  // ── the shape ──────────────────────────────────────────────────────────────

  /** The labels of the drawing for a width of 26 characters. */
  private static List<String> drawn(TaskRecord... tasks) {
    var told = told(s(1).of(tasks));
    int font = 10;
    return told.words().labels(told.kind(), 26 * 6, font).values().stream()
        .map(OverviewWords.Label::text)
        .toList();
  }

  @Test
  void theDrawingAndTheSentencesHaveOneLabelForAForkPoint() {
    var told =
        told(
            s(1).of(
                    named(1, "load", site("com.acme.Shop", "run", 3)),
                    named(2, "load", site("com.acme.Shop", "run", 4)),
                    named(3, null, site("com.acme.Shop", "go", 5))));

    var labels = told.words().labels(told.kind()).values();
    assertThat(labels)
        .extracting(OverviewWords.Label::text)
        .containsExactlyInAnyOrder("load (Shop#run:3)", "load (Shop#run:4)", "go:5");
    assertThat(labels).anyMatch(label -> told.time().startsWith(label.text() + " finished last"));
    assertThat(labels)
        .extracting(OverviewWords.Label::full)
        .containsExactlyInAnyOrder("load", "load", "com.acme.Shop#go:5");
  }

  @Test
  void aLabelIsCutBeforeWhatTellsItApart() {
    var shop = "com.acme.Shop";
    assertThat(
            drawn(
                named(1, "load-the-whole-shop", site(shop, "run", 3)),
                named(2, "load-the-whole-shop", site(shop, "run", 4))))
        .containsExactly("load-the-who… (Shop#run:3)", "load-the-who… (Shop#run:4)");
    // Different names, the same once cut
    assertThat(drawn(named(1, "x".repeat(40) + "a", null), named(2, "x".repeat(40) + "b", null)))
        .containsExactly("x".repeat(21) + "… (1)", "x".repeat(21) + "… (2)");
  }

  /** A number never makes the text another fork point already has. */
  @Test
  void aNumberThatIsTakenIsPassedOver() {
    assertThat(
            drawn(
                named(1, "load", site("com.acme.Shop", "go", 3)),
                named(2, "load", site("org.acme.Shop", "go", 3)),
                named(3, "load (Shop#go:3) (1)", null)))
        .containsExactlyInAnyOrder(
            "load (Shop#go:3) (1)", "load (Shop#go:3) (2)", "load (Shop#go:3) (3)");
  }

  @Test
  void theLinesOfTheShape() {
    var told =
        told(
            many(
                25,
                1,
                i ->
                    i <= 2
                        ? failedRun(i)
                        : s(i).joiner(AWAIT_ALL).of(ok(1, 1, 0, 5), ok(2, 2, 0, 9))));
    var kind = told.kind();
    var shape = kind.shape();

    assertThat(OverviewWords.shapeName(kind)).isEqualTo("Shape of the runs of a");
    assertThat(OverviewWords.scopeName(shape)).isEqualTo("a");
    assertThat(OverviewWords.scopeLines(kind, shape))
        .containsExactly("usually 1.000s", "join() threw in 8%");
    assertThat(told.words().boxLines(kind, shape, shape.tasks().get(0)))
        .containsExactly(
            new OverviewWords.Line("about", "usually 5.00ms"),
            new OverviewWords.Line("failed", "fails in 8%"));
    assertThat(told.words().boxLines(kind, shape, shape.tasks().get(1)))
        .containsExactly(
            new OverviewWords.Line("about", "usually 9.00ms"),
            new OverviewWords.Line("about", "in 23 of 25 runs"),
            new OverviewWords.Line("critical", "finishes last in 100%"));
    assertThat(OverviewWords.caption(kind))
        .isEqualTo(
            "Not every run of <b class=\"kind\">a</b> has all of this: what is not in every run"
                + " says how many it is in. Each box is one fork point in the code. Its time is the"
                + " median of the tasks that succeeded.");
  }

  @Test
  void longNamesAreCutAtSixtyCodePoints() {
    String sixty = "n".repeat(60);
    assertThat(label(named(1, sixty, null))).isEqualTo("<b class=\"task\">" + sixty + "</b>");
    assertThat(label(named(1, sixty + "n", null)))
        .isEqualTo("<b class=\"task\" title=\"" + sixty + "n\">" + "n".repeat(59) + "…</b>");
    // A surrogate pair is one code point and is never split
    String wide = "😀".repeat(61);
    assertThat(label(named(1, wide, null)))
        .isEqualTo("<b class=\"task\" title=\"" + wide + "\">" + "😀".repeat(59) + "…</b>");

    var told =
        told(
            s(1, sixty + "kind").joiner(AWAIT_ALL).of(failed(1, 1, 0, 10)),
            s(2, sixty + "scope").under(1, 1).close(9).joiner(AWAIT_ALL).of(threw(2, "Bad", null)));
    assertThat(told.words().lede())
        .contains("<b class=\"kind\" title=\"" + sixty + "kind\">" + "n".repeat(59) + "…</b>");
    assertThat(told.findingHtml(Finding.FailedSameWay.class))
        .contains("<b class=\"scope\" title=\"" + sixty + "scope\">" + "n".repeat(59) + "…</b>");
    // Cut to the same text
    assertThat(labels(named(1, sixty + "a", null), named(2, sixty + "b", null)))
        .containsExactly("n".repeat(59) + "… (1)", "n".repeat(59) + "… (2)");
  }

  @Test
  void anUnnamedKindSaysSo() {
    assertThat(told(s(1, "").close(null).of()).words().lede())
        .isEqualTo("Worth a look: 1 <b class=\"kind\">(unnamed)</b> run is not shown finishing.");
  }

  @Test
  void everyRecordedStringIsEscaped() {
    String bad = "<b>&\"";
    var tagged = named(1, bad + "task", new CallSite("com." + bad, bad + "site", 1));
    TaskRecord fails =
        new TaskRecord(
            1,
            null,
            "",
            -1,
            T0,
            T0.plusMillis(10),
            new TaskOutcome.Failed(bad + "type", bad + "message", null),
            new CallSite("com." + bad, bad + "other", 2));
    var told =
        told(
            s(1, bad + "kind").of(tagged),
            s(11, bad + "opened").under(1, 1).close(4).of(ok(1, 1, 0, 3)),
            s(2, bad + "kind").joiner(AWAIT_ALL).of(failed(1, 1, 0, 20)),
            s(12, bad + "scope").under(2, 1).close(19).joiner(AWAIT_ALL).of(fails),
            joined(s(3, bad + "kind").of(), "threw", bad + "thrown", false));
    var all = String.join("\n", told.all());

    assertThat(all).doesNotContain(bad);
    String good = "&lt;b&gt;&amp;&quot;";
    for (var word :
        List.of("kind", "task", "type", "message", "opened", "scope", "thrown", "other")) {
      assertThat(all).contains(good + word);
    }
    assertThat(all).contains("title=\"com." + good + "#" + good + "other:2\"");
  }

  // ── size, old recordings and missing events ────────────────────────────────

  @Test
  void aKindOfOneRunHasNoPercentage() {
    assertThat(told(answered(1, 1)).all()).noneMatch(text -> text.contains("%"));
  }

  @Test
  void fiveHundredKindsOfOneRun() {
    var told = told(many(500, 1, i -> fails(i, "kind" + (char) ('A' + i % 26) + i, 1)));

    assertThat(told.words().headline()).isEqualTo("500 runs of 500 kinds over 1.000s");
    assertThat(told.lede())
        .isEqualTo(
            "Worth a look: 1 kindA104 run failed at run:1; 1 kindA130 run failed at run:1; 1"
                + " kindA156 run failed at run:1; 1 kindA182 run failed at run:1. 496 more findings"
                + " are listed below.");
  }

  @Test
  void aKindOfUnfinishedRuns() {
    var open = told(many(3, 1, i -> s(i).close(null).of(running(1, 1, 0))));
    assertThat(open.flags()).containsExactly("f-cancel 3 unfinished");
    assertThat(open.line()).isEqualTo("3 runs: all unfinished. No run has a recorded end.");
    assertThat(open.time())
        .isEqualTo(
            "No run's time can be put down to one task. The 3 runs name no task: each is not shown"
                + " finishing.");

    var closed = told(many(3, 1, i -> s(i).of(running(1, 1, 0))));
    assertThat(closed.flags()).containsExactly("f-cancel 3 unfinished");
    assertThat(closed.line())
        .isEqualTo("3 runs: all unfinished. Usually 1.000s; the slowest took 1.000s.");
  }

  @Test
  void tenThousandNestedScopes() throws Exception {
    int depth = 10_000;
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= depth; i++) {
      Scope scope = s(i, "deep").joiner(AWAIT_ALL).cancel(2000, JOINER);
      if (i > 1) scope.under(i - 1, 1);
      scopes.add(scope.of(failed(1, i, 0, 1000 + depth - i)));
    }
    // A stack too small for one frame per level
    var all = new AtomicReference<List<String>>();
    var thread = new Thread(null, () -> all.set(told(scopes.stream()).all()), "deep", 256 * 1024);
    thread.start();
    thread.join();

    assertThat(all.get()).isNotNull().noneMatch(String::isEmpty);
  }

  @Test
  void tenThousandRunsAreWordedInTenSeconds() {
    var told =
        told(
            many(
                10_000,
                1,
                i ->
                    s(i).joiner(AWAIT_ALL)
                        .cancel(5, JOINER)
                        .of(
                            failed(1, 1, 0, 5),
                            cancelled(2, 2, 0, 6 + i % 20),
                            cancelled(3, 3, 0, 500))));

    var all = assertTimeoutPreemptively(Duration.ofSeconds(10), told::all);

    assertThat(all)
        .contains("10,000 failed", "10,000 ignored a cancel")
        .anyMatch(
            text ->
                text.contains(
                    "in 10,000 runs, for 495.00ms, 495.00ms, 495.00ms, 495.00ms and 9,996"
                        + " more times."));
  }

  // ── how long the runs took ─────────────────────────────────────────────────

  @Test
  void theNameOfTheDrawingOfTheTimes() {
    var few = Percentiles.of(List.of(1_000_000L, 2_000_000L, 9_000_000L));
    assertThat(OverviewWords.timesName("a", few))
        .isEqualTo("How long 3 runs of a took: usually 2.00ms, the slowest 9.00ms.");
    assertThat(OverviewWords.timesName(" ", few)).startsWith("How long 3 runs of (unnamed) took: ");

    var many = Percentiles.of(LongStream.rangeClosed(1, 1200).boxed().toList());
    assertThat(OverviewWords.timesName("<b>", many))
        .isEqualTo(
            "How long 1,200 runs of <b> took: usually 600ns, 95% took at most 1.14µs, the slowest"
                + " 1.20µs.");
  }

  @Test
  void theWordsOfABar() {
    var verdicts = new EnumMap<RunVerdict, Integer>(RunVerdict.class);
    verdicts.put(RunVerdict.FAILED, 2);
    verdicts.put(RunVerdict.TIMED_OUT, 1039);
    assertThat(OverviewWords.bar(0, 50_000, verdicts, 0))
        .isEqualTo("1,041 runs took 0 or more and under 50µs: 1,039 timed out, 2 failed.");
    assertThat(OverviewWords.bar(1_050_000, 1_100_000, verdicts, 1002))
        .isEqualTo(
            "1,041 runs took 1.05ms or more and under 1.10ms: 1,039 timed out, 2 failed; 1,002"
                + " ignored a cancel.");
    assertThat(OverviewWords.lastBar(200_000_000, 100_000_000_000L, verdicts, 1))
        .isEqualTo(
            "1,041 runs took 200ms or more, the slowest 100.000s: 1,039 timed out, 2 failed; 1"
                + " ignored a cancel.");
    var one = Map.of(RunVerdict.SUCCEEDED, 1);
    assertThat(OverviewWords.bar(10, 20, one, 0))
        .isEqualTo("1 run took 10ns or more and under 20ns: 1 succeeded.");
    assertThat(OverviewWords.lastBar(10, 200, one, 0))
        .isEqualTo("1 run took 10ns or more, the slowest 200ns: 1 succeeded.");
  }

  @Test
  void whatABarOpens() {
    assertThat(OverviewWords.opens(2, true, true)).isEqualTo("Opens the slowest.");
    assertThat(OverviewWords.opens(2, true, false))
        .isEqualTo("Opens the slowest that is in this page.");
    assertThat(OverviewWords.opens(2, false, false)).isEqualTo("None of them is in this page.");
    assertThat(OverviewWords.opens(1, false, false)).isEqualTo("It is not in this page.");
  }

  @Test
  void whatThePartsOfABarAre() {
    assertThat(DurationHistogram.Outcome.values())
        .extracting(OverviewWords::outcome)
        .containsExactly("ignored a cancel", "did not succeed", "succeeded");
  }

  // ── the lists of runs and the page (#432) ──────────────────────────────────

  /** One kind with a finding of every type, 1 to 5 and 26 with one each, and 27 with no cause. */
  private static Told everyFinding() {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(s(1).joiner(ANY).cancel(5, JOINER).of(failed(1, 1, 0, 2), ok(2, 2, 0, 5)));
    scopes.add(s(2).close(null).of());
    scopes.add(s(3).joiner(ALL_UNTIL).of(failed(1, 3, 0, 5)));
    scopes.add(s(4).cancel(50, TIMEOUT).of(cancelled(1, 4, 0, 500)));
    scopes.add(s(5).joiner(AWAIT_ALL).of(failed(1, 5, 0, 5)));
    for (int i = 6; i <= 25; i++) scopes.add(s(i).close(10).of());
    scopes.add(s(26).close(3000).of());
    scopes.add(s(27).joiner(ANY).of());
    return told(scopes.toArray(ScopeRecord[]::new));
  }

  @Test
  void theListOfEachFindingHasAName() {
    var told = everyFinding();
    var findings = told.summary().findings().get("a");

    assertThat(findings)
        .extracting(told.words()::listName)
        .containsExactly(
            "failed at run:5",
            "failed",
            "run:4 kept running after a cancel",
            "hit a deadline",
            "run:3 failed without join() throwing",
            "not shown finishing",
            "the slowest runs",
            "a task failed and another answered");
    assertThat(findings)
        .extracting(OverviewWords::css)
        .containsExactly(
            "f-fail", "f-fail", "f-warn", "f-cancel", "f-cancel", "f-cancel", "f-ok", "f-ok");
    assertThat(OverviewWords.listsOf(told.kind())).isEqualTo("a: ");
    assertThat(OverviewWords.listsOf(told(s(1, " ").of()).kind())).isEqualTo("(unnamed): ");
    assertThat(OverviewWords.listsOf(told(s(1, "n".repeat(61)).of()).kind()))
        .isEqualTo("n".repeat(59) + "…: ");
  }

  @Test
  void aRunInAListHasItsNumberItsTimeAndHowItEnded() {
    var runs = everyFinding().kind().runs();
    assertThat(runs.subList(0, 5))
        .extracting(OverviewWords::runAndVerdict)
        .containsExactly(
            "#1, 1.000s",
            "#2, no recorded end, unfinished",
            "#3, 1.000s, failure ignored",
            "#4, 1.000s, timed out",
            "#5, 1.000s, failed");
    assertThat(OverviewWords.run(runs.get(4))).isEqualTo("#5, 1.000s");
    assertThat(OverviewWords.runName(runs.get(4))).isEqualTo("a-5");
    assertThat(OverviewWords.runName(Run.of(new TraceModel(List.of(s(1, "").of()))).get(0)))
        .isEqualTo("(unnamed)");
  }

  @Test
  void theWordsAroundAList() {
    assertThat(OverviewWords.more(1)).isEqualTo("1 more");
    assertThat(OverviewWords.notNamed(1200)).isEqualTo("and 1,200 more, not in this page");
    assertThat(OverviewWords.backToAll(1474)).isEqualTo("‹ All 1,474 runs");
    assertThat(OverviewWords.backToAll(1)).isEqualTo("‹ Overview");
  }

  @Test
  void theTimesInTheTable() {
    assertThat(OverviewWords.usual(took(0))).isEqualTo("—");
    assertThat(OverviewWords.usual(took(1))).isEqualTo("took 1.00ms");
    assertThat(OverviewWords.usual(took(3))).isEqualTo("2.00ms");
    assertThat(OverviewWords.most(took(0))).isEqualTo("—");
    assertThat(OverviewWords.most(took(19))).isEqualTo("—");
    assertThat(OverviewWords.most(took(20))).isEqualTo("19.00ms");
  }

  /** 1 to {@code n} ms. */
  private static Percentiles took(int n) {
    return Percentiles.of(LongStream.rangeClosed(1, n).map(i -> i * 1_000_000).boxed().toList());
  }

  /** The runs the parts of the bars count are those of the flag. */
  @Test
  void aRunInTwoFindingsIgnoredACancelOnce() {
    var told =
        told(
            s(1).cancel(10, JOINER).of(ok(1, 1, 0, 500), ok(2, 2, 0, 500)),
            stuckRun(2, 1, 500),
            s(3).of());

    assertThat(told.words().ignoredCancel(told.kind())).containsExactlyInAnyOrder(1L, 2L);
    assertThat(told.flags()).contains("f-warn 2 ignored a cancel");
  }

  private static List<Path> recordings() throws Exception {
    try (var files = Files.list(resource("recordings"))) {
      return files.filter(f -> f.toString().endsWith(".jfr")).sorted().toList();
    }
  }

  @Test
  void everyRecordingIsWorded() throws Exception {
    var recordings = recordings();
    assertThat(recordings).hasSizeGreaterThanOrEqualTo(8);
    for (var recording : recordings) {
      assertThat(told(JfrParser.parse(recording)).all())
          .as(recording.toString())
          .allSatisfy(text -> assertThat(text).isNotBlank().doesNotContain("null"));
    }
  }

  @Test
  void aRecordingWithoutCancelsOrJoinersSaysWhatItCannotTell() throws Exception {
    var told = told(JfrParser.parse(resource("recordings/v0.2.0-nested-and-failed.jfr")));
    assertThat(told.all()).noneMatch(text -> text.contains("answered first"));
  }

  @Test
  void theFindingsRecording() throws Exception {
    var told = told(JfrParser.parse(resource("recordings/v0.8.0-findings.jfr")));
    var quote = told.summary().kinds().get(3);

    assertThat(quote.key()).isEqualTo("quote");
    assertThat(told.words().standsOut(quote)).containsExactly(new Flag("f-ok", "nothing unusual"));
    assertThat(told.words().whatSetsTheTime(quote)).contains("answered first in");
    assertThat(told.words().didCancellingWork(quote))
        .contains(" cancelled whatever was still running once one task answered;");
  }
}
