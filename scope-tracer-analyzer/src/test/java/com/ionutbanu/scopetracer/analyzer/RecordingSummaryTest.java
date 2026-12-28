package com.ionutbanu.scopetracer.analyzer;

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
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.ionutbanu.scopetracer.analyzer.Finding.FailedButAnswered;
import com.ionutbanu.scopetracer.analyzer.Finding.FailedSameWay;
import com.ionutbanu.scopetracer.analyzer.Finding.HiddenFailure;
import com.ionutbanu.scopetracer.analyzer.Finding.HitDeadline;
import com.ionutbanu.scopetracer.analyzer.Finding.IgnoredCancel;
import com.ionutbanu.scopetracer.analyzer.Finding.Slowest;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The kinds of a recording with their findings, those that need attention first. */
class RecordingSummaryTest {

  private static RecordingSummary summary(ScopeRecord... scopes) {
    return RecordingSummary.of(new TraceModel(List.of(scopes)), SlowCancel.DEFAULT_THRESHOLD);
  }

  private static List<String> keys(RecordingSummary summary) {
    return summary.kinds().stream().map(KindSummary::key).toList();
  }

  @Test
  void emptyModelHasNoKinds() {
    var summary = summary();

    assertThat(summary.kinds()).isEmpty();
    assertThat(summary.findings()).isEmpty();
  }

  @Test
  void everyProblemFindingPutsItsKindBeforeOneWithout() {
    var problems =
        List.of(
            s(10, "problem").joiner(AWAIT_ALL).of(failed(1, 1, 0, 5)),
            s(10, "problem").cancel(10, JOINER).of(cancelled(1, 1, 0, 500)),
            s(10, "problem").cancel(10, TIMEOUT).of(),
            s(10, "problem").joiner(ALL_UNTIL).of(failed(1, 1, 0, 5)),
            s(10, "problem").close(null).of());
    var expected =
        List.of(
            FailedSameWay.class,
            IgnoredCancel.class,
            HitDeadline.class,
            HiddenFailure.class,
            Finding.Unfinished.class);

    for (int i = 0; i < problems.size(); i++) {
      // The other kind has more runs, a smaller key and a finding that is no problem
      var summary =
          summary(
              s(1, "calm").joiner(ANY).cancel(5, JOINER).of(failed(1, 1, 0, 2), ok(2, 2, 0, 5)),
              s(2, "calm").of(),
              problems.get(i));

      assertThat(summary.findings().get("problem"))
          .hasSize(1)
          .first()
          .isInstanceOf(expected.get(i));
      assertThat(summary.findings().get("calm"))
          .hasSize(1)
          .first()
          .isInstanceOf(FailedButAnswered.class);
      assertThat(keys(summary)).containsExactly("problem", "calm");
    }
  }

  @Test
  void aSlowestFindingIsNotAProblem() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= 20; i++) scopes.add(s(i, "slow").close(i).of());
    scopes.add(s(100, "bad").close(null).of());

    var summary = summary(scopes.toArray(ScopeRecord[]::new));

    assertThat(summary.findings().get("slow")).hasSize(1).first().isInstanceOf(Slowest.class);
    assertThat(keys(summary)).containsExactly("bad", "slow");
  }

  @Test
  void kindsAreOrderedByDistinctProblemRunsThenRunsThenKey() {
    var summary =
        summary(
            // One run in two problem findings counts once
            s(1, "twice").cancel(10, TIMEOUT).of(cancelled(1, 1, 0, 500)),
            s(2, "twice").of(),
            s(3, "twice").of(),
            s(4, "two").close(null).of(),
            s(5, "two").close(null).of(),
            s(6, "b").of(),
            s(7, "c").of(),
            s(8, "c").of(),
            s(9, "a").of());

    assertThat(summary.findings().get("twice")).hasSize(2);
    assertThat(keys(summary)).containsExactly("two", "twice", "c", "a", "b");
    assertThat(summary.findings().keySet()).containsExactlyElementsOf(keys(summary));
    assertThat(summary.findings().get("a")).isEmpty();
  }

  @Test
  void theThresholdAndTheRecordingEndReachKindsAndFindings() {
    var model =
        new TraceModel(
            List.of(s(1, "a").close(null).cancel(10, JOINER).of(running(1, 1, 0))),
            TraceModel.LeftOut.NONE,
            T0.plusMillis(60));

    var low = RecordingSummary.of(model, Duration.ofMillis(49));
    assertThat(low.findings().get("a")).filteredOn(IgnoredCancel.class::isInstance).hasSize(1);
    assertThat(low.kinds().get(0).shape().tasks().get(0).stuck()).isEqualTo(1);

    var high = RecordingSummary.of(model, Duration.ofMillis(50));
    assertThat(high.findings().get("a")).noneMatch(IgnoredCancel.class::isInstance);
    assertThat(high.kinds().get(0).shape().tasks().get(0).stuck()).isZero();
  }

  @Test
  void tenThousandNestedScopes() throws Exception {
    int depth = 10_000;
    // A failing chain, and a succeeding one slow enough to be among the slowest of 20 runs
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= depth; i++) {
      var scope = s(i, "deep-" + i).joiner(AWAIT_ALL);
      if (i > 1) scope.under(i - 1, 1);
      scopes.add(scope.of(failed(1, 1, 0, 1000 + depth - i)));
      var slow = s(depth + i, "slow-" + i).close(5000);
      if (i > 1) slow.under(depth + i - 1, 1);
      scopes.add(slow.of(ok(1, 2, 0, 5)));
    }
    for (int i = 1; i <= 19; i++) scopes.add(s(2 * depth + i, "slow-0").close(5).of());
    var model = new TraceModel(scopes);

    // A stack too small for one frame per level
    var result = new AtomicReference<RecordingSummary>();
    var failure = new AtomicReference<Throwable>();
    var thread =
        new Thread(
            null,
            () -> result.set(RecordingSummary.of(model, SlowCancel.DEFAULT_THRESHOLD)),
            "deep",
            256 * 1024);
    thread.setUncaughtExceptionHandler((t, e) -> failure.set(e));
    thread.start();
    thread.join();

    assertThat(failure.get()).isNull();
    assertThat(result.get().findings().get("deep"))
        .hasSize(1)
        .first()
        .isInstanceOf(FailedSameWay.class);
    assertThat(result.get().findings().get("slow")).hasSize(1).first().isInstanceOf(Slowest.class);
  }

  // ── recordings ─────────────────────────────────────────────────────────────

  private static TraceModel model;
  private static RecordingSummary fixture;
  private static List<String> source;

  @BeforeAll
  static void parseTheFixture() throws Exception {
    model = JfrParser.parse(resource("recordings/v0.8.0-findings.jfr"));
    fixture = RecordingSummary.of(model, SlowCancel.DEFAULT_THRESHOLD);
    source = Files.readAllLines(resource("recordings/v0.8.0-findings.java.txt"));
  }

  /** The line of the fixture's one fork call whose task is {@code body}. */
  private static int line(String body) {
    var call = "scope.fork(() -> " + body;
    var found =
        IntStream.range(0, source.size()).filter(i -> source.get(i).contains(call)).toArray();
    assertThat(found).as(call).hasSize(1);
    return found[0] + 1;
  }

  /** The names of the fixture runs a finding covers, in its order. */
  private static List<String> names(Finding finding) {
    return finding.runs().stream()
        .map(
            id ->
                model.scopes().stream()
                    .filter(s -> s.scopeId() == id)
                    .findFirst()
                    .orElseThrow()
                    .name())
        .toList();
  }

  private static <T extends Finding> T at(String kind, int index, Class<T> type) {
    var finding = fixture.findings().get(kind).get(index);
    assertThat(finding).isInstanceOf(type);
    return type.cast(finding);
  }

  private static List<String> problemRunCounts(RecordingSummary summary) {
    return summary.kinds().stream()
        .map(
            k ->
                k.key()
                    + " "
                    + summary.findings().get(k.key()).stream()
                        .filter(f -> !(f instanceof Slowest) && !(f instanceof FailedButAnswered))
                        .flatMap(f -> f.runs().stream())
                        .distinct()
                        .count())
        .toList();
  }

  @Test
  void fixtureKindsAreOrderedByAttention() {
    assertThat(problemRunCounts(fixture))
        .containsExactly("order 6", "audit 5", "ship 3", "quote 0");
  }

  @Test
  void fixtureOrder() {
    assertThat(fixture.findings().get("order")).hasSize(3);

    var failures = at("order", 0, FailedSameWay.class);
    assertThat(failures.runs()).hasSize(6);
    assertThat(failures.callSite().line()).isEqualTo(line("fraud("));
    assertThat(failures.exceptionType()).isEqualTo("java.lang.RuntimeException");
    assertThat(failures.message()).isEqualTo("declined for ORD-…");

    var ignored = at("order", 1, IgnoredCancel.class);
    assertThat(ignored.callSite().line()).isEqualTo(line("warehouseB("));
    assertThat(names(ignored)).containsExactly("order-10", "order-20");
    assertThat(ignored.after())
        .hasSize(2)
        .allSatisfy(
            a -> {
              assertThat(a.time()).isGreaterThanOrEqualTo(Duration.ofMillis(300));
              assertThat(a.stillRunning()).isFalse();
            });

    var slowest = at("order", 2, Slowest.class);
    assertThat(names(slowest)).containsExactly("order-10");
    assertThat(slowest)
        .extracting(Slowest::taskKey, Slowest::label, Slowest::callSite, Slowest::count)
        .containsExactly(null, null, null, 0);
  }

  @Test
  void fixtureAudit() {
    assertThat(fixture.findings().get("audit")).hasSize(1);
    var hidden = at("audit", 0, HiddenFailure.class);
    assertThat(hidden.callSite().line()).isEqualTo(line("badRow("));
    assertThat(names(hidden))
        .containsExactly("audit-1", "audit-2", "audit-3", "audit-4", "audit-5");
  }

  @Test
  void fixtureShip() {
    assertThat(fixture.findings().get("ship")).hasSize(2);

    var deadline = at("ship", 0, HitDeadline.class);
    assertThat(names(deadline)).containsExactly("ship-7", "ship-14", "ship-21");
    assertThat(deadline.timeout()).isEqualTo(Duration.ofMillis(50));
    assertThat(deadline.stillRunningCallSite().line()).isEqualTo(line("book("));
    assertThat(deadline.stillRunningCount()).isEqualTo(3);

    var slowest = at("ship", 1, Slowest.class);
    assertThat(names(slowest)).containsExactly("ship-7");
    assertThat(slowest)
        .extracting(Slowest::taskKey, Slowest::label, Slowest::callSite, Slowest::count)
        .containsExactly(null, null, null, 0);
  }

  @Test
  void fixtureQuote() {
    assertThat(fixture.findings().get("quote")).hasSize(2);

    var slowest = at("quote", 0, Slowest.class);
    assertThat(names(slowest)).containsExactly("quote-1");
    assertThat(slowest.callSite().line()).isEqualTo(line("mirrorOne("));
    assertThat(slowest.count()).isEqualTo(1);

    assertThat(names(at("quote", 1, FailedButAnswered.class)))
        .containsExactly("quote-3", "quote-6", "quote-9");
  }

  @Test
  void fixtureWithAOneSecondThreshold() {
    var summary = RecordingSummary.of(model, Duration.ofSeconds(1));

    assertThat(summary.findings().values())
        .allSatisfy(f -> assertThat(f).noneMatch(IgnoredCancel.class::isInstance));
    assertThat(keys(summary)).containsExactlyElementsOf(keys(fixture));
  }

  @Test
  void everyRecordingSummarises() throws Exception {
    List<Path> recordings;
    try (var files = Files.list(resource("recordings"))) {
      recordings = files.filter(f -> f.toString().endsWith(".jfr")).sorted().toList();
    }
    assertThat(recordings).hasSizeGreaterThanOrEqualTo(8);
    var old = new ArrayList<String>();
    for (var recording : recordings) {
      var parsed = JfrParser.parse(recording);
      var summary = RecordingSummary.of(parsed, SlowCancel.DEFAULT_THRESHOLD);
      assertThat(summary.kinds()).as(recording.toString()).isNotEmpty();
      var name = recording.getFileName().toString();
      if (!name.startsWith("v0.1.0") && !name.startsWith("v0.2.0")) continue;
      for (var run : Run.of(parsed)) {
        if (RunVerdict.of(run, run.root()) != RunVerdict.FAILED_THROW_UNKNOWN) continue;
        old.add(name);
        assertThat(summary.findings().values().stream().flatMap(List::stream))
            .filteredOn(FailedSameWay.class::isInstance)
            .anySatisfy(f -> assertThat(f.runs()).contains(run.root().scopeId()));
      }
    }
    assertThat(old).isNotEmpty();
  }

  @Test
  void findingsAreInTheOrderOfTheKinds() {
    assertThat(fixture.findings().keySet()).containsExactly("order", "audit", "ship", "quote");
    assertThat(fixture.kinds())
        .extracting(KindSummary::key, k -> k.runs().size())
        .containsExactly(
            tuple("order", 30), tuple("audit", 5), tuple("ship", 30), tuple("quote", 30));
  }
}
