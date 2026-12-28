package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.LOAD;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.PAY;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.cancelled;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.child;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.failure;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.ok;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.scope;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.task;
import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The {@code kinds}, their {@code findings} and {@code slowCancelNanos} keys of {@link
 * TraceModelJson}.
 */
class TraceModelJsonKindsTest {

  private static TraceModel fixture;
  private static List<String> source;

  @BeforeAll
  static void parseTheFixture() throws Exception {
    fixture = JfrParser.parse(resource("recordings/v0.8.0-findings.jfr"));
    source = Files.readAllLines(resource("recordings/v0.8.0-findings.java.txt"));
  }

  // ── keys and layout ────────────────────────────────────────────────────────

  @Test
  void kindsFollowRecordingEndAndSlowCancelIsLast() {
    var root = TestJson.object(TraceModelJson.toJson(fixture));

    assertThat(root.keySet())
        .containsExactly(
            "scopes", "missing", "repeatedScopes", "recordingEnd", "kinds", "slowCancelNanos");
    assertThat(root.get("slowCancelNanos")).isEqualTo(100_000_000L);
    for (var kind : kinds(fixture)) {
      assertThat(kind.keySet())
          .containsExactly(
              "key",
              "runs",
              "verdicts",
              "durationNanos",
              "endedBy",
              "setters",
              "deepestSetters",
              "shape",
              "findings");
      for (var share : objects(kind.get("setters"))) {
        assertThat(share.keySet()).containsExactly("label", "callSite", "count", "of");
      }
      for (var scope : objects(kind.get("shape"))) {
        assertThat(scope.keySet())
            .containsExactly(
                "parentScope",
                "parentTask",
                "key",
                "joiner",
                "instances",
                "p50Nanos",
                "threw",
                "ownerCancelled",
                "tasks");
        for (var task : objects(scope.get("tasks"))) {
          assertThat(task.keySet())
              .containsExactly(
                  "label",
                  "callSite",
                  "runs",
                  "p50Nanos",
                  "rootCauses",
                  "cancelled",
                  "setter",
                  "setterEligible",
                  "stuck");
        }
      }
    }
  }

  @Test
  void emptyModelHasNoKinds() {
    assertThat(TraceModelJson.toJson(new TraceModel(List.of())))
        .endsWith(",\"recordingEnd\":null,\"kinds\":[],\"slowCancelNanos\":100000000}");
  }

  @Test
  void theThresholdMustNotBeNull() {
    var empty = new TraceModel(List.of());

    assertThatNullPointerException().isThrownBy(() -> TraceModelJson.toJson(empty, null));
  }

  @Test
  void everyVerdictAndEndedByIsWrittenWithZeros() {
    var order = kind(fixture, "order");

    assertThat(TestJson.object(order.get("verdicts")))
        .containsExactly(
            Map.entry("succeeded", 24L),
            Map.entry("failed", 6L),
            Map.entry("failedWithoutThrowing", 0L),
            Map.entry("failedThrowUnknown", 0L),
            Map.entry("timedOut", 0L),
            Map.entry("cancelled", 0L),
            Map.entry("cancelledCauseUnknown", 0L),
            Map.entry("unfinished", 0L));
    assertThat(TestJson.object(order.get("endedBy")))
        .containsExactly(
            Map.entry("setter", 24L),
            Map.entry("deadline", 0L),
            Map.entry("failure", 6L),
            Map.entry("owner", 0L),
            Map.entry("unattributed", 0L),
            Map.entry("unfinished", 0L));
  }

  @Test
  void aValueThatIsNotThereIsNullAndAnUnnamedKeyIsEmpty() {
    var model = new TraceModel(List.of(scope(1, null, 0, null, task(1, "t", null, 0, null, null))));

    var kind = kinds(model).get(0);

    assertThat(kind.get("key")).isEqualTo("");
    assertThat(TestJson.object(kind.get("durationNanos")))
        .isEqualTo(
            TestJson.object("{\"n\":0,\"p50\":null,\"p95\":null,\"p99\":null,\"max\":null}"));
    assertThat(TestJson.list(kind.get("setters"))).isEmpty();
    assertThat(TestJson.list(kind.get("deepestSetters"))).isEmpty();
    var shape = objects(kind.get("shape")).get(0);
    assertThat(shape.get("key")).isEqualTo("");
    assertThat(shape.get("joiner")).isNull();
    assertThat(shape.get("p50Nanos")).isNull();
    var row = objects(shape.get("tasks")).get(0);
    assertThat(row.get("callSite")).isNull();
    assertThat(row.get("p50Nanos")).isNull();
  }

  // ── shape ──────────────────────────────────────────────────────────────────

  @Test
  void shapeIsFlatAndPointsToItsParents() {
    var shape = objects(kind(fixture, "order").get("shape"));

    assertThat(shape)
        .extracting(s -> s.get("key"))
        .containsExactlyInAnyOrder("order", "payment", "inventory");
    assertThat(shape.get(0)).containsEntry("key", "order");
    assertThat(shape.get(0).get("parentScope")).isNull();
    assertThat(shape.get(0).get("parentTask")).isNull();
    assertThat(shape.subList(1, 3)).allSatisfy(s -> assertThat(s).containsEntry("parentScope", 0L));
    assertThat(shape.get(1).get("parentTask")).isNotEqualTo(shape.get(2).get("parentTask"));
  }

  /** A scope is followed by everything under it, before the next scope beside it. */
  @Test
  void shapeIsDepthFirst() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "root", 0, 100, ok(1, "a", LOAD, 0, 90), ok(2, "b", PAY, 10, 90)),
                child(2, "a1", 5, 80, under(1, 1), ok(1, "c", null, 5, 70)),
                child(3, "a2", 6, 80, under(1, 1)),
                child(4, "b1", 15, 80, under(1, 2)),
                child(5, "c1", 7, 60, under(2, 1))));

    assertThat(objects(kinds(model).get(0).get("shape")))
        .extracting(s -> s.get("key") + " " + s.get("parentScope") + " " + s.get("parentTask"))
        .containsExactly("root null null", "a1 0 0", "c1 1 0", "a2 0 0", "b1 0 1");
  }

  @Test
  void deepShapeIsWrittenFlat() throws Exception {
    int depth = 10_000;
    var deep = nested(depth);
    var json = new AtomicReference<String>();
    var failure = new AtomicReference<Throwable>();
    // A stack too small for one frame per level: a recursive writer would overflow
    var thread = new Thread(null, () -> json.set(TraceModelJson.toJson(deep)), "deep", 256 * 1024);
    thread.setUncaughtExceptionHandler((t, e) -> failure.set(e));
    thread.start();
    thread.join();
    assertThat(failure.get()).isNull();

    var shape = objects(kinds(json.get()).get(0).get("shape"));
    assertThat(shape).hasSize(depth);
    assertThat(shape.get(depth - 1))
        .containsEntry("parentScope", depth - 2L)
        .containsEntry("parentTask", 0L);
    assertThat(nesting(json.get())).isEqualTo(nesting(TraceModelJson.toJson(nested(2))));
  }

  // ── values ─────────────────────────────────────────────────────────────────

  @Test
  void everyKindEqualsItsSummary() {
    for (var model :
        List.of(
            fixture,
            TraceModelJsonTest.mixedModel(),
            everyFindingType(),
            new TraceModel(nestedDeadline()))) {
      var summary = summaries(model, SlowCancel.DEFAULT_THRESHOLD);
      var expected = summary.kinds();
      var actual = kinds(model);
      assertThat(actual).hasSameSizeAs(expected);
      for (int i = 0; i < expected.size(); i++) {
        assertSameKind(actual.get(i), expected.get(i));
        assertSameFindings(
            objects(actual.get(i).get("findings")), summary.findings().get(expected.get(i).key()));
      }
    }
  }

  @Test
  void kindsUseTheGivenThreshold() {
    var json = TraceModelJson.toJson(fixture, Duration.ofSeconds(1));

    assertThat(TestJson.object(json).get("slowCancelNanos")).isEqualTo(1_000_000_000L);
    assertThat(stuck(kinds(json))).isZero();
    assertThat(stuck(kinds(fixture))).isEqualTo(2);
    assertThat(findingTypes(kinds(json))).isNotEmpty().doesNotContain("ignoredCancel");
    assertThat(findingTypes(kinds(fixture))).contains("ignoredCancel");
    assertThat(kinds(json))
        .extracting(k -> k.get("key"))
        .containsExactly("order", "audit", "ship", "quote");
  }

  // ── findings ───────────────────────────────────────────────────────────────

  @Test
  void eachFindingTypeHasItsKeysInOrder() {
    var json = TraceModelJson.toJson(everyFindingType());

    assertThat(findingsJson(json, "fail"))
        .isEqualTo(
            "{\"type\":\"failedSameWay\",\"runs\":[1],"
                + checkout(1)
                + ",\"exceptionType\":\"java.lang.IllegalStateException\",\"message\":\"x\"}");
    // Two occurrences in one run: "after" is longer than "runs"
    assertThat(findingsJson(json, "ignore"))
        .isEqualTo(
            "{\"type\":\"ignoredCancel\",\"runs\":[2],"
                + checkout(2)
                + ",\"after\":[{\"nanos\":490000000,\"stillRunning\":false},"
                + "{\"nanos\":190000000,\"stillRunning\":false}]}");
    assertThat(findingsJson(json, "late"))
        .isEqualTo(
            "{\"type\":\"hitDeadline\",\"runs\":[3],\"timeoutNanos\":50000000,"
                + checkout(3)
                + ",\"count\":1}");
    assertThat(findingsJson(json, "hide"))
        .isEqualTo("{\"type\":\"hiddenFailure\",\"runs\":[4]," + checkout(4) + "}");
    assertThat(findingsJson(json, "open")).isEqualTo("{\"type\":\"unfinished\",\"runs\":[5]}");
    assertThat(findingsJson(json, "slow"))
        .isEqualTo(
            "{\"type\":\"slowest\",\"runs\":[120],\"overNanos\":19000000,"
                + checkout(7)
                + ",\"count\":1}");
    assertThat(findingsJson(json, "answer"))
        .isEqualTo("{\"type\":\"failedButAnswered\",\"runs\":[6]}");
    assertThat(findingsJson(json, "calm")).isEmpty();
  }

  /** The recording ended before the task did: the time is a lower bound. */
  @Test
  void aStuckTaskWithNoCompletionIsStillRunning() {
    var model =
        new TraceModel(
            List.of(
                FindingTest.s(1, "a")
                    .close(null)
                    .cancel(10, FindingTest.JOINER)
                    .of(FindingTest.running(1, 2, 0))),
            TraceModel.LeftOut.NONE,
            T0.plusMillis(2000));

    assertThat(findingsJson(TraceModelJson.toJson(model), "a"))
        .isEqualTo(
            "{\"type\":\"ignoredCancel\",\"runs\":[1],"
                + checkout(2)
                + ",\"after\":[{\"nanos\":1990000000,\"stillRunning\":true}]},"
                + "{\"type\":\"unfinished\",\"runs\":[1]}");
  }

  /** The deadline and the task of a finding are {@code null} when there is none to name. */
  @Test
  void aDeadlineWithNoKnownTimeoutAndNothingRunningHasNulls() {
    var unknown =
        new TraceModel(List.of(FindingTest.s(1, "a").cancel(10, FindingTest.TIMEOUT).of()));
    var zero =
        new TraceModel(
            List.of(FindingTest.s(1, "a").timeout(0).cancel(10, FindingTest.TIMEOUT).of()));

    assertThat(findingsJson(TraceModelJson.toJson(unknown), "a"))
        .isEqualTo(
            "{\"type\":\"hitDeadline\",\"runs\":[1],\"timeoutNanos\":null,"
                + "\"label\":null,\"callSite\":null,\"count\":0}");
    assertThat(findingsJson(TraceModelJson.toJson(zero), "a")).contains("\"timeoutNanos\":0,");
  }

  @Test
  void failedRunWithNoRootCauseHasNullFacts() {
    var json = TraceModelJson.toJson(new TraceModel(nestedDeadline()));

    assertThat(findingsJson(json, "root"))
        .startsWith(
            "{\"type\":\"failedSameWay\",\"runs\":[1],\"label\":null,\"callSite\":null,"
                + "\"exceptionType\":null,\"message\":null},{\"type\":\"hitDeadline\",");
  }

  // ── the fixture ────────────────────────────────────────────────────────────

  @Test
  void fixtureKindsAreInSummaryOrder() {
    assertThat(kinds(fixture))
        .extracting(k -> k.get("key") + " " + k.get("runs"))
        .containsExactly("order 30", "audit 5", "ship 30", "quote 30");
  }

  @Test
  void fixtureOrder() {
    var order = kind(fixture, "order");

    assertThat(nonZero(order.get("verdicts"))).isEqualTo(Map.of("succeeded", 24L, "failed", 6L));
    assertThat(nonZero(order.get("endedBy"))).isEqualTo(Map.of("setter", 24L, "failure", 6L));
    assertThat(shares(order.get("setters")))
        .containsExactly(line("stock(") + ": 16 of 24", line("pay(") + ": 8 of 24");
    assertThat(shares(order.get("deepestSetters")))
        .containsExactly(line("warehouseB(") + ": 16 of 24", line("auth(") + ": 8 of 24");

    var shape = objects(order.get("shape"));
    assertThat(shape)
        .extracting(s -> s.get("key") + " " + s.get("parentScope") + " " + s.get("threw"))
        .containsExactly("order null 6", "payment 0 6", "inventory 0 0");
    assertThat(shape.get(0).get("parentTask")).isNull();
    var root = objects(shape.get(0).get("tasks"));
    assertThat(root.get(Math.toIntExact((Long) shape.get(1).get("parentTask"))))
        .isEqualTo(shapeTask(shape.get(0), "pay("));
    assertThat(root.get(Math.toIntExact((Long) shape.get(2).get("parentTask"))))
        .isEqualTo(shapeTask(shape.get(0), "stock("));
    assertThat(shape.get(2)).containsEntry("ownerCancelled", 6L);
    assertThat(shapeTask(shape.get(1), "fraud(")).containsEntry("rootCauses", 6L);
    assertThat(shapeTask(shape.get(2), "warehouseB(")).containsEntry("stuck", 2L);

    var findings = objects(order.get("findings"));
    assertThat(findings)
        .extracting(f -> f.get("type"))
        .containsExactly("failedSameWay", "ignoredCancel", "slowest");
    assertThat(names(findings.get(0)))
        .containsExactly("order-5", "order-10", "order-15", "order-20", "order-25", "order-30");
    assertThat(lineOf(findings.get(0))).isEqualTo(line("fraud("));
    assertThat(findings.get(0))
        .containsEntry("exceptionType", "java.lang.RuntimeException")
        .containsEntry("message", "declined for ORD-…");
    assertThat(names(findings.get(1))).containsExactly("order-10", "order-20");
    assertThat(lineOf(findings.get(1))).isEqualTo(line("warehouseB("));
    assertThat(objects(findings.get(1).get("after")))
        .hasSize(2)
        .allSatisfy(
            a -> {
              assertThat((Long) a.get("nanos")).isGreaterThanOrEqualTo(300_000_000L);
              assertThat(a.get("stillRunning")).isEqualTo(false);
            });
    assertThat(names(findings.get(2))).containsExactly("order-10");
    assertNoSetter(findings.get(2));
  }

  @Test
  void fixtureAudit() {
    var audit = kind(fixture, "audit");

    assertThat(nonZero(audit.get("verdicts"))).isEqualTo(Map.of("failedWithoutThrowing", 5L));
    assertThat(nonZero(audit.get("endedBy"))).isEqualTo(Map.of("failure", 5L));
    assertThat(TestJson.list(audit.get("setters"))).isEmpty();
    var findings = objects(audit.get("findings"));
    assertThat(findings).extracting(f -> f.get("type")).containsExactly("hiddenFailure");
    assertThat(names(findings.get(0)))
        .containsExactly("audit-1", "audit-2", "audit-3", "audit-4", "audit-5");
    assertThat(lineOf(findings.get(0))).isEqualTo(line("badRow("));
  }

  @Test
  void fixtureShip() {
    var ship = kind(fixture, "ship");

    assertThat(nonZero(ship.get("verdicts"))).isEqualTo(Map.of("succeeded", 27L, "timedOut", 3L));
    assertThat(nonZero(ship.get("endedBy"))).isEqualTo(Map.of("setter", 27L, "deadline", 3L));
    var findings = objects(ship.get("findings"));
    assertThat(findings).extracting(f -> f.get("type")).containsExactly("hitDeadline", "slowest");
    assertThat(names(findings.get(0))).containsExactly("ship-7", "ship-14", "ship-21");
    assertThat(findings.get(0))
        .containsEntry("timeoutNanos", 50_000_000L)
        .containsEntry("count", 3L);
    assertThat(lineOf(findings.get(0))).isEqualTo(line("book("));
    assertThat(names(findings.get(1))).containsExactly("ship-7");
    assertNoSetter(findings.get(1));
  }

  @Test
  void fixtureQuote() {
    var quote = kind(fixture, "quote");

    assertThat(nonZero(quote.get("endedBy"))).isEqualTo(Map.of("setter", 30L));
    assertThat(shares(quote.get("setters")))
        .containsExactly(line("mirrorOne(") + ": 27 of 30", line("mirrorTwo(") + ": 3 of 30");
    var findings = objects(quote.get("findings"));
    assertThat(findings)
        .extracting(f -> f.get("type"))
        .containsExactly("slowest", "failedButAnswered");
    assertThat(names(findings.get(0))).containsExactly("quote-1");
    assertThat(lineOf(findings.get(0))).isEqualTo(line("mirrorOne("));
    assertThat(findings.get(0)).containsEntry("count", 1L);
    assertThat(names(findings.get(1))).containsExactly("quote-3", "quote-6", "quote-9");
  }

  // ── missing events ─────────────────────────────────────────────────────────

  @Test
  void anUnclosedScopeIsUnfinishedAndHasNoDuration() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "s-1", 0, 10, ok(1, "t", LOAD, 0, 5)),
                scope(2, "s-2", 20, null, ok(1, "t", LOAD, 20, 25))));

    var kind = kinds(model).get(0);

    assertThat(kind).containsEntry("runs", 2L);
    assertThat(TestJson.object(kind.get("verdicts"))).containsEntry("unfinished", 1L);
    assertThat(TestJson.object(kind.get("endedBy"))).containsEntry("unfinished", 1L);
    assertThat(TestJson.object(kind.get("durationNanos"))).containsEntry("n", 1L);
  }

  @Test
  void aScopeWhoseOpenerIsMissingIsInNoShapeEntryAndItsRunCounts() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "s", 0, 10, ok(1, "t", LOAD, 0, 5)),
                child(2, "lost", 1, 4, under(1, 99))));

    var kind = kinds(model).get(0);

    assertThat(kind).containsEntry("runs", 1L);
    assertThat(objects(kind.get("shape"))).extracting(s -> s.get("key")).containsExactly("s");
  }

  // ── strings ────────────────────────────────────────────────────────────────

  @Test
  void kindStringsAreEscaped() {
    var bad = "a \"b\" </script>\nc";
    var named =
        new ScopeRecord(
            1,
            bad,
            "main",
            1,
            T0,
            T0.plusMillis(10),
            List.of(ok(1, bad, null, 0, 9), ok(2, "t", new CallSite("com.\"x\"/Y", bad, 1), 0, 5)),
            null,
            null,
            null,
            bad);

    var failing =
        FindingTest.s(2, "failing")
            .joiner(FindingTest.AWAIT_ALL)
            .of(
                task(
                    1,
                    bad,
                    new CallSite(bad, bad, 1),
                    0,
                    5,
                    new TaskOutcome.Failed(bad, bad, null)));
    var model = new TraceModel(List.of(named, failing));

    var json = TraceModelJson.toJson(model);

    assertThat(json).doesNotContain("</").doesNotContain("\n");
    var finding = objects(kind(model, "failing").get("findings")).get(0);
    assertThat(finding)
        .containsEntry("label", bad)
        .containsEntry("exceptionType", bad)
        .containsEntry("message", bad);
    assertThat(TestJson.object(finding.get("callSite"))).containsEntry("className", bad);
    var kind = kind(model, bad);
    assertThat(kind).containsEntry("key", bad);
    assertThat(objects(kind.get("setters")).get(0)).containsEntry("label", bad);
    var shape = objects(kind.get("shape")).get(0);
    assertThat(shape).containsEntry("key", bad).containsEntry("joiner", bad);
    assertThat(objects(shape.get("tasks")))
        .anySatisfy(t -> assertThat(t).containsEntry("label", bad))
        .anySatisfy(
            t ->
                assertThat(TestJson.object(t.get("callSite")))
                    .containsEntry("className", "com.\"x\"/Y")
                    .containsEntry("methodName", bad));
  }

  @Test
  void internalTaskKeysAreNotWritten() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "s-1", 0, 10, ok(1, "a", LOAD, 0, 9), ok(2, "b", null, 0, 5)),
                scope(2, "s-2", 20, 30, ok(1, "a", LOAD, 20, 24), ok(2, "b", null, 20, 29)),
                scope(3, "s-3", 40, 50, task(1, "a", LOAD, 40, 45, failure())),
                cancelled(4, "s-4", 60, 900, 70, ok(1, "b", null, 60, 890))));

    for (var each : List.of(model, everyFindingType())) {
      assertThat(TraceModelJson.toJson(each))
          .contains("\"kinds\":[{")
          .contains("\"type\":\"ignoredCancel\"")
          .doesNotContainIgnoringCase("taskKey")
          .doesNotContain("\"kind\"")
          .doesNotContain("\"site:")
          .doesNotContain("\"name:");
    }
  }

  // ── older recordings ───────────────────────────────────────────────────────

  @Test
  void everyRecordingIsWritten() throws Exception {
    try (var files = Files.list(resource("recordings/v0.8.0-findings.jfr").getParent())) {
      var recordings = files.filter(f -> f.toString().endsWith(".jfr")).toList();
      assertThat(recordings).isNotEmpty();
      for (var jfr : recordings) {
        var model = JfrParser.parse(jfr);
        assertThat(kinds(model))
            .as(jfr.toString())
            .hasSameSizeAs(summaries(model, SlowCancel.DEFAULT_THRESHOLD).kinds());
      }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"v0.1.0-nested-failed-cancelled", "v0.2.0-nested-and-failed"})
  void anOldRecordingHasNoCallSiteAndNoJoiner(String recording) throws Exception {
    var kinds = kinds(JfrParser.parse(resource("recordings/" + recording + ".jfr")));

    assertThat(kinds).isNotEmpty();
    for (var kind : kinds) {
      for (var scope : objects(kind.get("shape"))) {
        assertThat(scope.get("joiner")).isNull();
        assertThat(objects(scope.get("tasks")))
            .isNotEmpty()
            .allSatisfy(t -> assertThat(t.get("callSite")).isNull());
      }
    }
  }

  // ── harness ────────────────────────────────────────────────────────────────

  private static RecordingSummary summaries(TraceModel model, Duration slowCancel) {
    return RecordingSummary.of(model, slowCancel);
  }

  /** One kind per finding type, each with that finding only, and {@code calm} with none. */
  private static TraceModel everyFindingType() {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(
        FindingTest.s(1, "fail").joiner(FindingTest.AWAIT_ALL).of(FindingTest.failed(1, 1, 0, 5)));
    scopes.add(
        FindingTest.s(2, "ignore")
            .cancel(10, FindingTest.JOINER)
            .of(FindingTest.cancelled(1, 2, 0, 500), FindingTest.cancelled(2, 2, 0, 200)));
    scopes.add(
        FindingTest.s(3, "late")
            .timeout(50)
            .cancel(50, FindingTest.TIMEOUT)
            .of(FindingTest.cancelled(1, 3, 0, 60)));
    scopes.add(
        FindingTest.s(4, "hide").joiner(FindingTest.ALL_UNTIL).of(FindingTest.failed(1, 4, 0, 5)));
    scopes.add(FindingTest.s(5, "open").close(null).of());
    scopes.add(
        FindingTest.s(6, "answer")
            .joiner(FindingTest.ANY)
            .cancel(5, FindingTest.JOINER)
            .of(FindingTest.failed(1, 5, 0, 2), FindingTest.ok(2, 6, 0, 5)));
    scopes.add(FindingTest.s(7, "calm").of(FindingTest.ok(1, 8, 0, 5)));
    for (int i = 1; i <= 20; i++) {
      scopes.add(FindingTest.s(100 + i, "slow").close(i).of(FindingTest.ok(1, 7, 0, i)));
    }
    return new TraceModel(scopes);
  }

  /** A run that failed with a nested scope's deadline, so with no cause to name (#375). */
  private static List<ScopeRecord> nestedDeadline() {
    return List.of(
        FindingTest.s(1, "root").joiner(FindingTest.AWAIT_ALL).of(FindingTest.failed(1, 1, 0, 100)),
        FindingTest.s(2, "in")
            .under(1, 1)
            .joiner(FindingTest.ANY)
            .close(60)
            .cancel(50, FindingTest.TIMEOUT)
            .of(FindingTest.failed(1, 2, 0, 10), FindingTest.cancelled(2, 3, 0, 55)));
  }

  /** The text between the brackets of the {@code findings} of the kind {@code key}. */
  private static String findingsJson(String json, String key) {
    int kind = json.indexOf("{\"key\":\"" + key + "\"", json.indexOf(",\"kinds\":["));
    assertThat(kind).as(key).isPositive();
    var start = "\"findings\":[";
    int from = json.indexOf(start, kind) + start.length();
    // The next kind, or the end of the kinds
    int next = json.indexOf("]},{\"key\":", from);
    return json.substring(from, next < 0 ? json.indexOf("]}],\"slowCancelNanos\"", from) : next);
  }

  private static String checkout(int line) {
    return "\"label\":\"Checkout#run:"
        + line
        + "\",\"callSite\":{\"className\":\"com.acme.Checkout\",\"methodName\":\"run\",\"line\":"
        + line
        + "}";
  }

  private static List<Object> findingTypes(List<Map<String, Object>> kinds) {
    return kinds.stream()
        .flatMap(k -> objects(k.get("findings")).stream())
        .map(f -> f.get("type"))
        .toList();
  }

  /** The line of the fixture's one fork call whose task is {@code body}. */
  private static long line(String body) {
    var call = "scope.fork(() -> " + body;
    var found =
        IntStream.range(0, source.size()).filter(i -> source.get(i).contains(call)).toArray();
    assertThat(found).as(call).hasSize(1);
    return found[0] + 1L;
  }

  private static long lineOf(Map<String, Object> withCallSite) {
    return (Long) TestJson.object(withCallSite.get("callSite")).get("line");
  }

  private static List<String> shares(Object array) {
    return objects(array).stream()
        .map(s -> lineOf(s) + ": " + s.get("count") + " of " + s.get("of"))
        .toList();
  }

  private static Map<String, Object> shapeTask(Map<String, Object> scope, String body) {
    return objects(scope.get("tasks")).stream()
        .filter(t -> lineOf(t) == line(body))
        .findFirst()
        .orElseThrow();
  }

  /** The names of the fixture runs a finding covers, in its order. */
  private static List<String> names(Map<String, Object> finding) {
    return TestJson.list(finding.get("runs")).stream()
        .map(
            id ->
                fixture.scopes().stream()
                    .filter(s -> id.equals(s.scopeId()))
                    .findFirst()
                    .orElseThrow()
                    .name())
        .toList();
  }

  private static void assertNoSetter(Map<String, Object> slowest) {
    assertThat(slowest).containsEntry("count", 0L).containsKeys("label", "callSite");
    assertThat(slowest.get("label")).isNull();
    assertThat(slowest.get("callSite")).isNull();
  }

  private static Map<String, Object> nonZero(Object counts) {
    var map = new HashMap<>(TestJson.object(counts));
    map.values().removeIf(v -> v.equals(0L));
    return map;
  }

  private static List<Map<String, Object>> kinds(TraceModel model) {
    return kinds(TraceModelJson.toJson(model));
  }

  private static List<Map<String, Object>> kinds(String json) {
    return objects(TestJson.object(json).get("kinds"));
  }

  private static Map<String, Object> kind(TraceModel model, String key) {
    return kinds(model).stream().filter(k -> key.equals(k.get("key"))).findFirst().orElseThrow();
  }

  private static List<Map<String, Object>> objects(Object array) {
    return TestJson.list(array).stream().map(TestJson::object).toList();
  }

  private static ScopeRecord.ParentRef under(long scopeId, long taskId) {
    return new ScopeRecord.ParentRef(scopeId, "p", taskId);
  }

  /** The sum of {@code stuck} over every shape task. */
  private static long stuck(List<Map<String, Object>> kinds) {
    return kinds.stream()
        .flatMap(k -> objects(k.get("shape")).stream())
        .flatMap(s -> objects(s.get("tasks")).stream())
        .mapToLong(t -> (Long) t.get("stuck"))
        .sum();
  }

  /** One run of {@code depth} scopes, each opened by the one task of the scope before it. */
  private static TraceModel nested(int depth) {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= depth; i++) {
      scopes.add(child(i, "d", 0, 10, i == 1 ? null : under(i - 1, 1), ok(1, null, LOAD, 0, 5)));
    }
    return new TraceModel(scopes);
  }

  /** How deep the objects and arrays of {@code json} nest; its strings hold no bracket. */
  private static int nesting(String json) {
    int depth = 0;
    int deepest = 0;
    for (int i = 0; i < json.length(); i++) {
      char c = json.charAt(i);
      if (c == '{' || c == '[') deepest = Math.max(deepest, ++depth);
      if (c == '}' || c == ']') depth--;
    }
    return deepest;
  }

  private static void assertSameKind(Map<String, Object> actual, KindSummary expected) {
    assertThat(actual).containsEntry("key", expected.key());
    assertThat(actual).containsEntry("runs", (long) expected.runs().size());
    var verdicts = TestJson.object(actual.get("verdicts"));
    assertThat(verdicts).hasSize(RunVerdict.values().length);
    for (var v : RunVerdict.values()) {
      assertThat(verdicts)
          .containsEntry(jsonName(v), (long) expected.verdicts().getOrDefault(v, 0));
    }
    var endedBy = TestJson.object(actual.get("endedBy"));
    assertThat(endedBy).hasSize(RunFacts.EndedBy.values().length);
    for (var e : RunFacts.EndedBy.values()) {
      assertThat(endedBy).containsEntry(jsonName(e), (long) expected.endedBy().getOrDefault(e, 0));
    }
    var duration = TestJson.object(actual.get("durationNanos"));
    assertThat(duration.get("n")).isEqualTo((long) expected.duration().n());
    assertThat(duration.get("p50")).isEqualTo(expected.duration().p50());
    assertThat(duration.get("p95")).isEqualTo(expected.duration().p95());
    assertThat(duration.get("p99")).isEqualTo(expected.duration().p99());
    assertThat(duration.get("max")).isEqualTo(expected.duration().max());
    assertSameShares(actual.get("setters"), expected.setterShares());
    assertSameShares(actual.get("deepestSetters"), expected.deepestSetterShares());

    var shape = objects(actual.get("shape"));
    assertSameScope(shape, 0, expected.shape());
    assertThat(shape).hasSize(size(expected.shape()));
  }

  /** The entry at {@code index} is {@code expected}, and so is everything that points to it. */
  private static void assertSameScope(
      List<Map<String, Object>> shape, int index, KindSummary.ShapeScope expected) {
    var actual = shape.get(index);
    assertThat(actual.get("key")).isEqualTo(expected.key());
    assertThat(actual.get("joiner")).isEqualTo(expected.joiner());
    assertThat(actual.get("instances")).isEqualTo((long) expected.instances());
    assertThat(actual.get("p50Nanos")).isEqualTo(expected.p50Nanos());
    assertThat(actual.get("threw")).isEqualTo((long) expected.threw());
    assertThat(actual.get("ownerCancelled")).isEqualTo((long) expected.ownerCancelled());
    var tasks = objects(actual.get("tasks"));
    assertThat(tasks).hasSameSizeAs(expected.tasks());
    for (int t = 0; t < tasks.size(); t++) {
      var a = tasks.get(t);
      var e = expected.tasks().get(t);
      assertThat(a.get("label")).isEqualTo(e.label());
      assertSameCallSite(a.get("callSite"), e.callSite());
      assertThat(a.get("runs")).isEqualTo((long) e.runs());
      assertThat(a.get("p50Nanos")).isEqualTo(e.p50Nanos());
      assertThat(a.get("rootCauses")).isEqualTo((long) e.rootCauses());
      assertThat(a.get("cancelled")).isEqualTo((long) e.cancelled());
      assertThat(a.get("setter")).isEqualTo((long) e.setterCount());
      assertThat(a.get("setterEligible")).isEqualTo((long) e.setterEligible());
      assertThat(a.get("stuck")).isEqualTo((long) e.stuck());

      var children = new ArrayList<Integer>();
      for (int i = 0; i < shape.size(); i++) {
        var s = shape.get(i);
        if (Long.valueOf(index).equals(s.get("parentScope"))
            && Long.valueOf(t).equals(s.get("parentTask"))) {
          children.add(i);
        }
      }
      assertThat(children).hasSameSizeAs(e.children());
      for (int c = 0; c < children.size(); c++) {
        assertSameScope(shape, children.get(c), e.children().get(c));
      }
    }
  }

  private static int size(KindSummary.ShapeScope scope) {
    return 1
        + scope.tasks().stream()
            .flatMap(t -> t.children().stream())
            .mapToInt(TraceModelJsonKindsTest::size)
            .sum();
  }

  private static void assertSameShares(Object actual, List<KindSummary.Share> expected) {
    var shares = objects(actual);
    assertThat(shares).hasSameSizeAs(expected);
    for (int i = 0; i < shares.size(); i++) {
      assertThat(shares.get(i).get("label")).isEqualTo(expected.get(i).label());
      assertSameCallSite(shares.get(i).get("callSite"), expected.get(i).callSite());
      assertThat(shares.get(i).get("count")).isEqualTo((long) expected.get(i).count());
      assertThat(shares.get(i).get("of")).isEqualTo((long) expected.get(i).of());
    }
  }

  private static void assertSameFindings(List<Map<String, Object>> actual, List<Finding> expected) {
    assertThat(actual).hasSameSizeAs(expected);
    for (int i = 0; i < actual.size(); i++) {
      var a = actual.get(i);
      assertThat(TestJson.list(a.get("runs"))).isEqualTo(expected.get(i).runs());
      switch (expected.get(i)) {
        case Finding.FailedSameWay e -> {
          assertThat(a).hasSize(6).containsEntry("type", "failedSameWay");
          assertSameTask(a, e.label(), e.callSite());
          assertThat(a).containsEntry("exceptionType", e.exceptionType());
          assertThat(a).containsEntry("message", e.message());
        }
        case Finding.IgnoredCancel e -> {
          assertThat(a).hasSize(5).containsEntry("type", "ignoredCancel");
          assertSameTask(a, e.label(), e.callSite());
          assertThat(objects(a.get("after")))
              .isEqualTo(
                  e.after().stream()
                      .map(
                          x ->
                              Map.<String, Object>of(
                                  "nanos", x.time().toNanos(), "stillRunning", x.stillRunning()))
                      .toList());
        }
        case Finding.HitDeadline e -> {
          assertThat(a).hasSize(6).containsEntry("type", "hitDeadline");
          assertThat(a)
              .containsEntry("timeoutNanos", e.timeout() == null ? null : e.timeout().toNanos());
          assertSameTask(a, e.stillRunningLabel(), e.stillRunningCallSite());
          assertThat(a).containsEntry("count", (long) e.stillRunningCount());
        }
        case Finding.HiddenFailure e -> {
          assertThat(a).hasSize(4).containsEntry("type", "hiddenFailure");
          assertSameTask(a, e.label(), e.callSite());
        }
        case Finding.Unfinished e -> assertThat(a).hasSize(2).containsEntry("type", "unfinished");
        case Finding.Slowest e -> {
          assertThat(a).hasSize(6).containsEntry("type", "slowest");
          assertThat(a).containsEntry("overNanos", e.over().toNanos());
          assertSameTask(a, e.label(), e.callSite());
          assertThat(a).containsEntry("count", (long) e.count());
        }
        case Finding.FailedButAnswered e ->
            assertThat(a).hasSize(2).containsEntry("type", "failedButAnswered");
      }
    }
  }

  private static void assertSameTask(Map<String, Object> actual, String label, CallSite site) {
    assertThat(actual).containsEntry("label", label).containsKey("callSite");
    assertSameCallSite(actual.get("callSite"), site);
  }

  private static void assertSameCallSite(Object actual, CallSite expected) {
    if (expected == null) {
      assertThat(actual).isNull();
      return;
    }
    var site = TestJson.object(actual);
    assertThat(site.get("className")).isEqualTo(expected.className());
    assertThat(site.get("methodName")).isEqualTo(expected.methodName());
    assertThat(site.get("line"))
        .isEqualTo(expected.line() == null ? null : expected.line().longValue());
  }

  private static String jsonName(RunVerdict verdict) {
    return switch (verdict) {
      case SUCCEEDED -> "succeeded";
      case FAILED -> "failed";
      case FAILED_WITHOUT_THROWING -> "failedWithoutThrowing";
      case FAILED_THROW_UNKNOWN -> "failedThrowUnknown";
      case TIMED_OUT -> "timedOut";
      case CANCELLED -> "cancelled";
      case CANCELLED_CAUSE_UNKNOWN -> "cancelledCauseUnknown";
      case UNFINISHED -> "unfinished";
    };
  }

  private static String jsonName(RunFacts.EndedBy endedBy) {
    return switch (endedBy) {
      case SETTER -> "setter";
      case DEADLINE -> "deadline";
      case FAILURE -> "failure";
      case OWNER -> "owner";
      case UNATTRIBUTED -> "unattributed";
      case UNFINISHED -> "unfinished";
    };
  }
}
