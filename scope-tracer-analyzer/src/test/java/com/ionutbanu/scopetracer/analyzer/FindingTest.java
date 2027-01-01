package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.ionutbanu.scopetracer.analyzer.Finding.FailedButAnswered;
import com.ionutbanu.scopetracer.analyzer.Finding.FailedSameWay;
import com.ionutbanu.scopetracer.analyzer.Finding.HiddenFailure;
import com.ionutbanu.scopetracer.analyzer.Finding.HitDeadline;
import com.ionutbanu.scopetracer.analyzer.Finding.IgnoredCancel;
import com.ionutbanu.scopetracer.analyzer.Finding.IgnoredCancel.After;
import com.ionutbanu.scopetracer.analyzer.Finding.Slowest;
import com.ionutbanu.scopetracer.analyzer.Finding.Unfinished;
import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** What went differently in one kind of run, on hand-built models. */
class FindingTest {

  static final String AWAIT_ALL = "Joiner.awaitAllSuccessfulOrThrow";
  static final String ALL_UNTIL = "Joiner.allUntil";
  static final String ANY = "Joiner.anySuccessfulOrThrow";
  private static final String CUSTOM = "com.acme.Mine";

  static final String JOINER = ScopeCancelledEvent.CAUSE_JOINER;
  static final String TIMEOUT = ScopeCancelledEvent.CAUSE_TIMEOUT;

  // ── builders ───────────────────────────────────────────────────────────────

  static CallSite site(int line) {
    return new CallSite("com.acme.Checkout", "run", line);
  }

  private static String key(int line) {
    return "site:com.acme.Checkout#run:" + line;
  }

  /** A task; line 0 is no call site, a null {@code endMs} no completion. */
  static TaskRecord task(
      long id, String name, int line, int forkMs, Integer endMs, TaskOutcome outcome) {
    return RepeatedScopeStatsTest.task(
        id, name, line == 0 ? null : site(line), forkMs, endMs, outcome);
  }

  static TaskRecord ok(long id, int line, int forkMs, int endMs) {
    return task(id, null, line, forkMs, endMs, new TaskOutcome.Success());
  }

  static TaskRecord failed(long id, int line, int forkMs, int endMs) {
    return task(id, null, line, forkMs, endMs, RepeatedScopeStatsTest.failure());
  }

  private static TaskRecord failed(long id, int line, String type, String message) {
    return task(id, null, line, 0, 5, new TaskOutcome.Failed(type, message, null));
  }

  static TaskRecord cancelled(long id, int line, int forkMs, int endMs) {
    return task(id, null, line, forkMs, endMs, new TaskOutcome.Cancelled());
  }

  static TaskRecord running(long id, int line, int forkMs) {
    return task(id, null, line, forkMs, null, null);
  }

  static final class Scope {
    final long id;
    final String name;
    int openMs;
    Integer closeMs = 1000;
    Integer cancelMs;
    String cause;
    String joiner;
    Duration timeout;
    ScopeRecord.ParentRef parent;

    Scope(long id, String name) {
      this.id = id;
      this.name = name;
    }

    Scope close(Integer closeMs) {
      this.closeMs = closeMs;
      return this;
    }

    Scope joiner(String joiner) {
      this.joiner = joiner;
      return this;
    }

    Scope cancel(int cancelMs, String cause) {
      this.cancelMs = cancelMs;
      this.cause = cause;
      return this;
    }

    Scope timeout(int ms) {
      this.timeout = Duration.ofMillis(ms);
      return this;
    }

    Scope under(long parentId, long taskId) {
      this.parent = new ScopeRecord.ParentRef(parentId, "p", taskId);
      return this;
    }

    ScopeRecord of(TaskRecord... tasks) {
      return new ScopeRecord(
          id,
          name,
          "main",
          1,
          T0.plusMillis(openMs),
          closeMs == null ? null : T0.plusMillis(closeMs),
          List.of(tasks),
          parent,
          cancelMs == null ? null : T0.plusMillis(cancelMs),
          null,
          joiner,
          cause,
          timeout);
    }
  }

  static Scope s(long id) {
    return new Scope(id, "a-" + id);
  }

  static Scope s(long id, String name) {
    return new Scope(id, name);
  }

  /** The findings of the one kind of {@code scopes}, with a recording that ended at 2 s. */
  private static List<Finding> findings(Duration threshold, List<ScopeRecord> scopes) {
    var context = new SlowCancel.Context(T0.plusMillis(2000), threshold);
    var kinds = KindSummary.of(Run.of(new TraceModel(scopes)), context);
    assertThat(kinds).hasSize(1);
    return Finding.of(kinds.get(0), context);
  }

  private static List<Finding> findings(ScopeRecord... scopes) {
    return findings(SlowCancel.DEFAULT_THRESHOLD, Arrays.asList(scopes));
  }

  private static <T extends Finding> List<T> only(Class<T> type, List<Finding> findings) {
    return findings.stream().filter(type::isInstance).map(type::cast).toList();
  }

  private static <T extends Finding> T one(Class<T> type, List<Finding> findings) {
    var found = only(type, findings);
    assertThat(found).as("%s in %s", type.getSimpleName(), findings).hasSize(1);
    return found.get(0);
  }

  // ── types and order ────────────────────────────────────────────────────────

  @Test
  void findingsAreInRecordOrderAndNameTheirKind() {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(s(1).joiner(ANY).cancel(5, JOINER).of(failed(1, 1, 0, 2), ok(2, 2, 0, 5)));
    scopes.add(s(2).close(null).of());
    scopes.add(s(3).joiner(ALL_UNTIL).of(failed(1, 3, 0, 5)));
    scopes.add(s(4).cancel(50, TIMEOUT).of(cancelled(1, 4, 0, 500)));
    scopes.add(s(5).joiner(AWAIT_ALL).of(failed(1, 5, 0, 5)));
    for (int i = 6; i <= 25; i++) scopes.add(s(i).close(10).of());
    // The 95th percentile of the 24 closed durations is 1000 ms
    scopes.add(s(26).close(3000).of());

    var findings = findings(SlowCancel.DEFAULT_THRESHOLD, scopes);

    assertThat(findings)
        .extracting(f -> f.getClass().getSimpleName())
        .containsExactly(
            "FailedSameWay",
            "IgnoredCancel",
            "HitDeadline",
            "HiddenFailure",
            "Unfinished",
            "Slowest",
            "FailedButAnswered");
    assertThat(findings).extracting(Finding::kind).containsOnly("a");
    assertThat(findings).allSatisfy(f -> assertThat(f.runs()).isNotEmpty());
  }

  @Test
  void aKindWithNothingToSayHasNoFindings() {
    assertThat(findings(s(1).of(ok(1, 1, 0, 5)), s(2).of())).isEmpty();
  }

  // ── failures grouped by cause ──────────────────────────────────────────────

  @Test
  void onlyFailedAndFailedThrowUnknownRunsAreFailedTheSameWay() {
    var scopes =
        List.of(
            s(1).joiner(AWAIT_ALL).of(failed(1, 1, 0, 5)),
            // A custom joiner on a root: the recording cannot say whether join() threw
            s(2).joiner(CUSTOM).of(failed(1, 1, 0, 5)),
            // rootCause names a task for both of these
            s(3).joiner(ALL_UNTIL).of(failed(1, 1, 0, 5)),
            s(4).joiner(ALL_UNTIL).cancel(10, TIMEOUT).of(failed(1, 1, 0, 5)),
            // Unfinished
            s(5).close(null).joiner(AWAIT_ALL).of(failed(1, 1, 0, 5)));
    var runs = Run.of(new TraceModel(scopes));
    assertThat(runs)
        .extracting(r -> RunVerdict.of(r, r.root()))
        .containsExactly(
            RunVerdict.FAILED,
            RunVerdict.FAILED_THROW_UNKNOWN,
            RunVerdict.FAILED_WITHOUT_THROWING,
            RunVerdict.TIMED_OUT,
            RunVerdict.UNFINISHED);
    assertThat(RunFacts.rootCause(runs.get(2))).isPresent();
    assertThat(RunFacts.rootCause(runs.get(3))).isPresent();

    var findings = findings(SlowCancel.DEFAULT_THRESHOLD, scopes);

    assertThat(one(FailedSameWay.class, findings).runs()).containsExactly(1L, 2L);
    assertThat(one(HiddenFailure.class, findings).runs()).containsExactly(3L);
    assertThat(one(HitDeadline.class, findings).runs()).containsExactly(4L);
  }

  @Test
  void messagesThatDifferOnlyInAsciiDigitsGroupTogether() {
    var found =
        one(
            FailedSameWay.class,
            findings(
                s(1).joiner(AWAIT_ALL).of(failed(1, 1, "E", "declined for ORD-17")),
                s(2).joiner(AWAIT_ALL).of(failed(1, 1, "E", "declined for ORD-204"))));

    assertThat(found)
        .isEqualTo(
            new FailedSameWay(
                "a",
                List.of(1L, 2L),
                key(1),
                "Checkout#run:1",
                site(1),
                "E",
                "declined for ORD-…"));
  }

  @Test
  void aMessageEveryRunHasIsUnchanged() {
    var message = "v0.1.0 failure";
    var one = findings(s(1).joiner(AWAIT_ALL).of(failed(1, 1, "E", message)));
    var two =
        findings(
            s(1).joiner(AWAIT_ALL).of(failed(1, 1, "E", message)),
            s(2).joiner(AWAIT_ALL).of(failed(1, 1, "E", message)));

    assertThat(one(FailedSameWay.class, one).message()).isEqualTo(message);
    assertThat(one(FailedSameWay.class, two).message()).isEqualTo(message);
  }

  @Test
  void eachRunOfDigitsIsReplacedAndOtherDigitsAreKept() {
    assertThat(
            one(
                    FailedSameWay.class,
                    findings(
                        s(1).joiner(AWAIT_ALL).of(failed(1, 1, "E", "1 of 23: ٤")),
                        s(2).joiner(AWAIT_ALL).of(failed(1, 1, "E", "2 of 5: ٤"))))
                .message())
        .isEqualTo("… of …: ٤");
  }

  @Test
  void typeTaskAndNullMessageSeparateCauses() {
    var findings =
        findings(
            s(1).joiner(AWAIT_ALL).of(failed(1, 1, "E", "m")),
            s(2).joiner(AWAIT_ALL).of(failed(1, 1, "F", "m")),
            s(3).joiner(AWAIT_ALL).of(failed(1, 2, "E", "m")),
            s(4).joiner(AWAIT_ALL).of(failed(1, 1, "E", null)),
            s(5).joiner(AWAIT_ALL).of(failed(1, 1, "E", "null")),
            s(6).joiner(AWAIT_ALL).of(failed(1, 1, "E", "n")),
            s(7).joiner(AWAIT_ALL).of(failed(1, 1, "E", null)));

    assertThat(only(FailedSameWay.class, findings))
        .extracting(
            FailedSameWay::runs,
            FailedSameWay::taskKey,
            FailedSameWay::exceptionType,
            FailedSameWay::message)
        .containsExactly(
            tuple(List.of(4L, 7L), key(1), "E", null),
            tuple(List.of(1L), key(1), "E", "m"),
            tuple(List.of(2L), key(1), "F", "m"),
            tuple(List.of(3L), key(2), "E", "m"),
            tuple(List.of(5L), key(1), "E", "null"),
            tuple(List.of(6L), key(1), "E", "n"));
  }

  /**
   * A run whose cause cannot be named: its root task rethrew a nested scope's deadline, after a
   * task in that scope failed (#375).
   */
  private static List<ScopeRecord> nestedDeadline(long root) {
    return List.of(
        s(root).joiner(AWAIT_ALL).of(failed(1, 1, 0, 100)),
        s(root + 1, "in")
            .under(root, 1)
            .joiner(ANY)
            .close(60)
            .cancel(50, TIMEOUT)
            .of(failed(1, 2, 0, 10), cancelled(2, 3, 0, 55)));
  }

  @Test
  void runsWithNoRootCauseAreOneFindingListedLast() {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.addAll(nestedDeadline(10));
    scopes.addAll(nestedDeadline(20));
    scopes.addAll(nestedDeadline(30));
    scopes.add(s(40).joiner(AWAIT_ALL).of(failed(1, 1, 0, 5)));

    var findings = findings(SlowCancel.DEFAULT_THRESHOLD, scopes);

    assertThat(only(FailedSameWay.class, findings))
        .containsExactly(
            new FailedSameWay(
                "a",
                List.of(40L),
                key(1),
                "Checkout#run:1",
                site(1),
                "java.lang.IllegalStateException",
                "x"),
            new FailedSameWay("a", List.of(10L, 20L, 30L), null, null, null, null, null));
  }

  @Test
  void aNestedDeadlineAfterAFailureNamesNoCauseAndHitsTheDeadline() {
    var findings = findings(SlowCancel.DEFAULT_THRESHOLD, nestedDeadline(1));

    assertThat(only(FailedSameWay.class, findings))
        .containsExactly(new FailedSameWay("a", List.of(1L), null, null, null, null, null));
    assertThat(one(HitDeadline.class, findings).runs()).containsExactly(1L);
  }

  @Test
  void aRootThatTimedOutAfterAFailureOnlyHitTheDeadline() {
    for (var joiner : List.of(AWAIT_ALL, ALL_UNTIL)) {
      var findings =
          findings(s(1).joiner(joiner).cancel(10, TIMEOUT).of(failed(1, 1, 0, 5), ok(2, 2, 0, 20)));

      assertThat(findings).as(joiner).hasSize(1).first().isInstanceOf(HitDeadline.class);
    }
  }

  @Test
  void moreRunsFirstThenFirstAppearance() {
    var findings =
        findings(
            s(1).joiner(AWAIT_ALL).of(failed(1, 3, 0, 5)),
            s(2).joiner(AWAIT_ALL).of(failed(1, 2, 0, 5)),
            s(3).joiner(AWAIT_ALL).of(failed(1, 4, 0, 5)),
            s(4).joiner(AWAIT_ALL).of(failed(1, 4, 0, 5)));

    assertThat(only(FailedSameWay.class, findings))
        .extracting(FailedSameWay::taskKey)
        .containsExactly(key(4), key(3), key(2));
  }

  @Test
  void theLabelIsFromTheTasksOfTheFindingInTheOrderCounted() {
    var failure = RepeatedScopeStatsTest.failure();
    var found =
        one(
            FailedSameWay.class,
            findings(
                // Succeeded, so not one of the finding's tasks
                s(1).of(task(1, "other", 1, 0, 5, new TaskOutcome.Success())),
                s(2).joiner(AWAIT_ALL).of(task(1, " ", 1, 0, 5, failure)),
                s(3).joiner(AWAIT_ALL).of(task(1, "first", 1, 0, 5, failure)),
                s(4).joiner(AWAIT_ALL).of(task(1, "second", 1, 0, 5, failure))));

    assertThat(found.label()).isEqualTo("first");
    assertThat(found.callSite()).isEqualTo(site(1));
  }

  @Test
  void aCauseKeyedByNameOrNothingHasNoCallSite() {
    var failure = RepeatedScopeStatsTest.failure();
    var findings =
        findings(
            s(1).joiner(AWAIT_ALL).of(task(1, "n", 0, 0, 5, failure)),
            s(2).joiner(AWAIT_ALL).of(task(1, null, 0, 0, 5, failure)));

    assertThat(only(FailedSameWay.class, findings))
        .extracting(FailedSameWay::taskKey, FailedSameWay::label, FailedSameWay::callSite)
        .containsExactly(tuple("name:n", "n", null), tuple("unnamed", "(unnamed)", null));
  }

  // ── ignored cancels ────────────────────────────────────────────────────────

  @Test
  void ignoredCancelIsOnePerTaskKeyWithAnEntryPerOccurrence() {
    var findings =
        findings(
            // Line 1 three times in one run; line 2 in two runs, so it comes first
            s(1).cancel(10, JOINER)
                .of(cancelled(1, 1, 0, 210), cancelled(2, 1, 0, 310), cancelled(3, 1, 0, 410)),
            s(2).cancel(10, JOINER).of(cancelled(1, 2, 0, 510)),
            s(3).cancel(10, JOINER).of(cancelled(1, 2, 0, 610)));

    assertThat(only(IgnoredCancel.class, findings))
        .containsExactly(
            new IgnoredCancel(
                "a",
                List.of(2L, 3L),
                key(2),
                "Checkout#run:2",
                site(2),
                List.of(after(500), after(600))),
            new IgnoredCancel(
                "a",
                List.of(1L),
                key(1),
                "Checkout#run:1",
                site(1),
                List.of(after(200), after(300), after(400))));
  }

  private static After after(int ms) {
    return new After(Duration.ofMillis(ms), false);
  }

  @Test
  void ignoredCancelTiesAreByFirstAppearanceInScopeThenForkOrder() {
    var findings =
        findings(
            s(1).cancel(10, JOINER).of(cancelled(1, 9, 0, 500), ok(2, 1, 0, 5)),
            s(2, "in").under(1, 2).cancel(3, JOINER).of(cancelled(1, 8, 0, 500)),
            s(3).cancel(10, JOINER).of(cancelled(1, 7, 0, 500), cancelled(2, 6, 0, 500)));

    assertThat(only(IgnoredCancel.class, findings))
        .extracting(IgnoredCancel::taskKey)
        .containsExactly(key(9), key(8), key(7), key(6));
  }

  @Test
  void ignoredCancelUsesTheThreshold() {
    var scope = s(1).cancel(10, JOINER).of(cancelled(1, 1, 0, 210));

    assertThat(findings(Duration.ofMillis(199), List.of(scope))).hasSize(1);
    assertThat(findings(Duration.ofMillis(200), List.of(scope))).isEmpty();
  }

  @Test
  void aTaskStillRunningWhenTheRecordingEndedHasALowerBound() {
    var findings = findings(s(1).close(null).cancel(10, JOINER).of(running(1, 1, 0)));

    assertThat(one(IgnoredCancel.class, findings).after())
        .containsExactly(new After(Duration.ofMillis(1990), true));
  }

  // ── deadlines ──────────────────────────────────────────────────────────────

  @Test
  void oneDeadlineFindingCoversRootAndNestedTimeouts() {
    var findings =
        findings(
            s(1).cancel(50, TIMEOUT).timeout(40).of(),
            s(2).of(ok(1, 1, 0, 90)),
            s(3, "in").under(2, 1).cancel(50, TIMEOUT).timeout(40).of(),
            s(4, "in2").under(2, 1).cancel(50, TIMEOUT).timeout(40).of(),
            s(5).of(ok(1, 1, 0, 90)));

    var found = one(HitDeadline.class, findings);
    assertThat(found.runs()).containsExactly(1L, 2L);
    assertThat(found.timeout()).isEqualTo(Duration.ofMillis(40));
  }

  private static Duration timeoutOf(Integer... timeouts) {
    var scopes =
        IntStream.range(0, timeouts.length)
            .mapToObj(
                i -> {
                  var scope = s(i + 1).cancel(50, TIMEOUT);
                  if (timeouts[i] != null) scope.timeout(timeouts[i]);
                  return scope.of();
                })
            .toList();
    return one(HitDeadline.class, findings(SlowCancel.DEFAULT_THRESHOLD, scopes)).timeout();
  }

  @Test
  void timeoutIsKnownOnlyWhenAllAreTheSame() {
    assertThat(timeoutOf(40, 40)).isEqualTo(Duration.ofMillis(40));
    assertThat(timeoutOf(40, 41)).isNull();
    assertThat(timeoutOf(40, 41, 40)).isNull();
    assertThat(timeoutOf(null, 40)).isNull();
    assertThat(timeoutOf(40, null)).isNull();
    assertThat(timeoutOf(40, null, 40)).isNull();
    assertThat(timeoutOf((Integer) null)).isNull();
  }

  @Test
  void stillRunningCountsTasksForkedByTheCancelAndNotCompletedBeforeIt() {
    var found =
        one(
            HitDeadline.class,
            findings(
                s(1).cancel(50, TIMEOUT)
                    .of(
                        // Completed before: not counted
                        ok(1, 1, 0, 49),
                        ok(2, 1, 0, 49),
                        ok(3, 1, 0, 49),
                        // Forked after: not counted
                        cancelled(4, 1, 51, 60),
                        cancelled(8, 1, 51, 60),
                        cancelled(9, 1, 51, 60),
                        // Forked at the cancel and never started: not counted
                        running(5, 1, 50),
                        // Forked at the cancel, and completed at it: counted
                        cancelled(6, 2, 50, 60),
                        cancelled(7, 2, 0, 50))));

    assertThat(found.stillRunningTaskKey()).isEqualTo(key(2));
    assertThat(found.stillRunningCount()).isEqualTo(2);
    assertThat(found.stillRunningLabel()).isEqualTo("Checkout#run:2");
    assertThat(found.stillRunningCallSite()).isEqualTo(site(2));
  }

  @Test
  void theMostOccurrencesOverAllScopesWinsThenFirstAppearance() {
    var more =
        one(
            HitDeadline.class,
            findings(
                s(1).cancel(50, TIMEOUT).of(cancelled(1, 1, 0, 60), cancelled(2, 2, 0, 60)),
                s(2).cancel(50, TIMEOUT).of(task(1, "late", 2, 0, 60, new TaskOutcome.Success()))));
    assertThat(more.stillRunningTaskKey()).isEqualTo(key(2));
    assertThat(more.stillRunningCount()).isEqualTo(2);
    assertThat(more.stillRunningLabel()).isEqualTo("late");

    var tie =
        one(
            HitDeadline.class,
            findings(s(1).cancel(50, TIMEOUT).of(cancelled(1, 3, 0, 60), cancelled(2, 2, 0, 60))));
    assertThat(tie.stillRunningTaskKey()).isEqualTo(key(3));
    assertThat(tie.stillRunningCount()).isEqualTo(1);
  }

  @Test
  void nothingStillRunningHasNoTask() {
    var found =
        one(HitDeadline.class, findings(s(1).cancel(50, TIMEOUT).timeout(5).of(ok(1, 1, 0, 9))));

    assertThat(found)
        .isEqualTo(new HitDeadline("a", List.of(1L), Duration.ofMillis(5), null, null, null, 0));
  }

  @Test
  void aTimeoutWithNoCancelTimeHasNoStillRunningTask() {
    var scope =
        new ScopeRecord(
            1,
            "a",
            "main",
            1,
            T0,
            T0.plusMillis(9),
            List.of(ok(1, 1, 0, 5)),
            null,
            null,
            null,
            null,
            TIMEOUT);

    assertThat(one(HitDeadline.class, findings(scope)).stillRunningCount()).isZero();
  }

  // ── hidden failures, unfinished runs ───────────────────────────────────────

  @Test
  void hiddenFailureIsOnePerTaskKeyAndARunCanBeInSeveral() {
    var findings =
        findings(
            s(1).joiner(ALL_UNTIL).of(failed(1, 1, 0, 5)),
            s(2).joiner(ALL_UNTIL).of(failed(1, 2, 0, 5), failed(2, 2, 0, 6)),
            // Nested, in a run that succeeded
            s(3).of(ok(1, 9, 0, 9)),
            s(4, "in").under(3, 1).joiner(ALL_UNTIL).of(failed(1, 1, 0, 5), failed(2, 2, 0, 6)),
            s(5, "in2").under(3, 1).joiner(ALL_UNTIL).of(failed(1, 2, 0, 5)),
            // A failure join() threw for is not hidden
            s(6).joiner(AWAIT_ALL).of(failed(1, 3, 0, 5)));

    assertThat(only(HiddenFailure.class, findings))
        .containsExactly(
            new HiddenFailure("a", List.of(1L, 3L), key(1), "Checkout#run:1", site(1)),
            new HiddenFailure("a", List.of(2L, 3L), key(2), "Checkout#run:2", site(2)));
  }

  @Test
  void hiddenFailuresWithMoreRunsComeFirst() {
    var findings =
        findings(
            s(1).joiner(ALL_UNTIL).of(failed(1, 1, 0, 5), failed(2, 2, 0, 5)),
            s(2).joiner(ALL_UNTIL).of(failed(1, 2, 0, 5)));

    assertThat(only(HiddenFailure.class, findings))
        .extracting(HiddenFailure::taskKey)
        .containsExactly(key(2), key(1));
  }

  @Test
  void onlyACountedFailureIsHidden() {
    // Task 2 threw after the joiner cancelled, so it does not count
    var findings =
        findings(
            s(1).joiner(ALL_UNTIL).cancel(10, JOINER).of(failed(1, 1, 0, 5), failed(2, 2, 0, 20)));

    assertThat(only(HiddenFailure.class, findings))
        .extracting(HiddenFailure::taskKey)
        .containsExactly(key(1));
  }

  @Test
  void unfinishedCoversRootsWithThatVerdict() {
    var findings =
        findings(
            s(1).close(null).of(),
            // Closed, but a task has no completion
            s(2).of(running(1, 1, 0)),
            // Only a nested scope is unfinished
            s(3).of(ok(1, 1, 0, 9)),
            s(4, "in").under(3, 1).close(null).of());

    assertThat(one(Unfinished.class, findings)).isEqualTo(new Unfinished("a", List.of(1L, 2L)));
  }

  // ── slowest runs ───────────────────────────────────────────────────────────

  /** Runs {@code 1..n}, the run {@code i} taking {@code i} ms. */
  private static List<ScopeRecord> ramp(int n) {
    return new ArrayList<>(IntStream.rangeClosed(1, n).mapToObj(i -> s(i).close(i).of()).toList());
  }

  private static List<Finding> findings(List<ScopeRecord> scopes) {
    return findings(SlowCancel.DEFAULT_THRESHOLD, scopes);
  }

  @Test
  void slowestNeedsTwentyClosedRuns() {
    var nineteen = ramp(19);
    nineteen.add(s(20).close(null).of());
    assertThat(only(Slowest.class, findings(nineteen))).isEmpty();

    assertThat(one(Slowest.class, findings(ramp(20))))
        .isEqualTo(new Slowest("a", List.of(20L), Duration.ofMillis(19), null, null, null, 0));
  }

  @Test
  void aRunThatNeverClosedIsNotAmongTheSlowest() {
    var scopes = ramp(20);
    scopes.add(s(21).close(null).of());

    assertThat(one(Slowest.class, findings(scopes)).runs()).containsExactly(20L);
  }

  @Test
  void slowestRunsAreSlowestFirstWithTiesInRunOrder() {
    var scopes = ramp(57);
    scopes.add(s(58).close(100).of());
    scopes.add(s(59).close(200).of());
    scopes.add(s(60).close(100).of());

    // The 57th of 60 values
    var found = one(Slowest.class, findings(scopes));
    assertThat(found.over()).isEqualTo(Duration.ofMillis(57));
    assertThat(found.runs()).containsExactly(59L, 58L, 60L);
  }

  @Test
  void noSlowestWhenNoRunIsStrictlyLonger() {
    var scopes = IntStream.rangeClosed(1, 20).mapToObj(i -> s(i).close(5).of()).toList();

    assertThat(findings(scopes)).isEmpty();
  }

  private static ScopeRecord timed(int id, int ms, String name, int line) {
    return s(id).close(ms).of(task(1, name, line, 0, 1, new TaskOutcome.Success()));
  }

  @Test
  void slowestNamesTheMostCommonDeepestSetterOfThoseRuns() {
    var scopes = ramp(57);
    // Run 58 ends its chain in a nested scope
    scopes.add(s(58).close(100).of(ok(1, 1, 0, 9)));
    scopes.add(s(61, "in").under(58, 1).of(task(1, "deep", 2, 0, 5, new TaskOutcome.Success())));
    scopes.add(timed(59, 200, "other", 3));
    scopes.add(timed(60, 90, "shallow", 2));

    var found = one(Slowest.class, findings(scopes));

    assertThat(found.runs()).containsExactly(59L, 58L, 60L);
    assertThat(found.taskKey()).isEqualTo(key(2));
    assertThat(found.label()).isEqualTo("deep");
    assertThat(found.callSite()).isEqualTo(site(2));
    assertThat(found.count()).isEqualTo(2);
  }

  @Test
  void slowestSetterTiesGoToTheSlowestRun() {
    var scopes = ramp(38);
    scopes.add(timed(39, 100, "x", 4));
    scopes.add(timed(40, 200, "y", 5));

    var found = one(Slowest.class, findings(scopes));

    assertThat(found.runs()).containsExactly(40L, 39L);
    assertThat(found.taskKey()).isEqualTo(key(5));
    assertThat(found.count()).isEqualTo(1);
  }

  // ── answered runs ──────────────────────────────────────────────────────────

  @Test
  void failedButAnsweredNeedsAnAnswerAndACountedFailureOfTheRootBeforeTheCancel() {
    var findings =
        findings(
            s(1).joiner(ANY).cancel(10, JOINER).of(failed(1, 1, 0, 5), ok(2, 2, 0, 10)),
            // The loser threw after the joiner cancelled it
            s(2).joiner(ANY).cancel(10, JOINER).of(failed(1, 1, 0, 20), ok(2, 2, 0, 10)),
            // It threw after a cancel of a cause this version does not know: counted, yet after
            s(3).joiner(ANY).cancel(10, "new").of(failed(1, 1, 0, 20), ok(2, 2, 0, 10)),
            // No failure
            s(4).joiner(ANY).cancel(10, JOINER).of(ok(1, 2, 0, 10)),
            // A mirror failed in a nested scope only
            s(5).joiner(ANY).cancel(10, JOINER).of(ok(1, 1, 0, 10)),
            s(6, "in")
                .under(5, 1)
                .joiner(ANY)
                .cancel(8, JOINER)
                .of(failed(1, 1, 0, 5), ok(2, 2, 0, 8)),
            // Not an anySuccessfulOrThrow root
            s(7).joiner(ALL_UNTIL).of(failed(1, 1, 0, 5), ok(2, 2, 0, 10)),
            // Not answered: the deadline passed
            s(8).joiner(ANY).cancel(10, TIMEOUT).of(failed(1, 1, 0, 5), ok(2, 2, 0, 9)));

    assertThat(one(FailedButAnswered.class, findings))
        .isEqualTo(new FailedButAnswered("a", List.of(1L)));
  }

  @Test
  void anEmptyAnySuccessfulScopeFailsItsRunWithNoNamedCause() {
    var findings =
        findings(
            s(1).joiner(ANY).of(),
            s(10).joiner(AWAIT_ALL).of(failed(1, 1, 0, 100)),
            s(11, "in").under(10, 1).joiner(ANY).close(60).of());

    assertThat(only(FailedSameWay.class, findings))
        .extracting(FailedSameWay::label, FailedSameWay::exceptionType)
        .containsOnly(tuple(null, null));
    assertThat(only(FailedSameWay.class, findings).stream().flatMap(f -> f.runs().stream()))
        .containsExactlyInAnyOrder(1L, 10L);
  }
}
