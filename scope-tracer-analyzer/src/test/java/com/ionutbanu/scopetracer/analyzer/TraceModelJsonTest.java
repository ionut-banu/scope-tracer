package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TraceModelJsonTest {

  private static final Instant T0 = Instant.parse("2024-01-01T10:00:00.000Z");
  private static final Instant T1 = T0.plusMillis(10);
  private static final Instant T2 = T0.plusMillis(20);

  @Test
  void emptyModelProducesScopesArrayAndSixZeroCounts() {
    var json = TraceModelJson.toJson(new TraceModel(List.of()));
    assertThat(json)
        .isEqualTo(
            "{\"scopes\":[],\"missing\":{\"scopesWithoutClose\":0,"
                + "\"tasksWithoutCompletionInOpenScopes\":0,"
                + "\"tasksWithoutCompletionInClosedScopes\":0,\"completionsWithoutFork\":0,"
                + "\"scopesWithoutOpen\":0,\"eventsWithoutOpen\":0},\"repeatedScopes\":[],"
                + "\"recordingEnd\":null,\"kinds\":[],\"slowCancelNanos\":100000000}");
  }

  /**
   * {@code missing} comes after {@code scopes}, its six keys in a fixed order, each with its own
   * count: distinct values, so a key written with another key's count fails.
   */
  @Test
  void missingHoldsEachCountUnderItsOwnKeyInOrder() {
    var model = HtmlRendererTest.modelWithEveryCountNonZero();
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(2, 3, 1, 4, 5, 6));

    var json = TraceModelJson.toJson(model);

    assertThat(json)
        .contains(
            "],\"missing\":{\"scopesWithoutClose\":2,"
                + "\"tasksWithoutCompletionInOpenScopes\":3,"
                + "\"tasksWithoutCompletionInClosedScopes\":1,\"completionsWithoutFork\":4,"
                + "\"scopesWithoutOpen\":5,\"eventsWithoutOpen\":6},\"repeatedScopes\":[],"
                + "\"recordingEnd\":null,\"kinds\":[{")
        .endsWith("}],\"slowCancelNanos\":100000000}");
    assertThat(json).startsWith("{\"scopes\":[");
  }

  @Test
  void successOutcomeSerialisedAsTypeSuccess() {
    var json = TraceModelJson.toJson(singleTaskModel(new TaskOutcome.Success()));
    assertThat(json).contains("\"outcome\":{\"type\":\"success\"}");
  }

  @Test
  void failedOutcomeIncludesExceptionFields() {
    var json =
        TraceModelJson.toJson(
            singleTaskModel(
                new TaskOutcome.Failed(
                    "java.io.IOException", "disk full", "  at Foo.bar(Foo.java:1)\n")));
    assertThat(json).contains("\"type\":\"failed\"");
    assertThat(json).contains("\"exceptionType\":\"java.io.IOException\"");
    assertThat(json).contains("\"exceptionMessage\":\"disk full\"");
  }

  @Test
  void nullFieldsAreSerialisedAsJsonNull() {
    var tasks = List.of(new TaskRecord(1, null, "worker", -1L, T1, null, null));
    var scope = new ScopeRecord(1L, "scope", "main", -1L, T0, null, tasks, null);
    var json = TraceModelJson.toJson(new TraceModel(List.of(scope)));
    assertThat(json).contains("\"taskName\":null");
    assertThat(json).contains("\"completionTime\":null");
    assertThat(json).contains("\"outcome\":null");
    assertThat(json).contains("\"closeTime\":null");
    assertThat(json).contains("\"parent\":null");
    assertThat(json).contains("\"callSite\":null");
  }

  /**
   * A task with no completion event has an unknown thread (#203): the {@code threadName} key is
   * written with the value {@code null}, not omitted, next to {@code threadId} {@code -1}.
   */
  @Test
  void unknownThreadNameIsWrittenAsJsonNull() {
    var tasks = List.of(new TaskRecord(1, "running", null, -1L, T1, null, null));
    var scope = new ScopeRecord(1L, "scope", "owner", 9L, T0, null, tasks, null);
    var json = TraceModelJson.toJson(new TraceModel(List.of(scope)));
    assertThat(json)
        .contains("\"taskName\":\"running\",\"threadName\":null,\"threadId\":-1,")
        .contains("\"ownerThreadName\":\"owner\"");
  }

  @Test
  void callSiteSerialisedWhenPresent() {
    var tasks =
        List.of(
            new TaskRecord(
                1,
                "findUser",
                "worker",
                -1L,
                T1,
                T2,
                new TaskOutcome.Success(),
                new CallSite("OrderService", "checkout", 42)));
    var scope = new ScopeRecord(1L, "scope", "main", -1L, T0, T2, tasks, null);
    var json = TraceModelJson.toJson(new TraceModel(List.of(scope)));
    assertThat(json).contains("\"callSite\":{\"className\":\"OrderService\"");
    assertThat(json).contains("\"methodName\":\"checkout\"");
    assertThat(json).contains("\"line\":42");
  }

  /**
   * {@code className} is the binary name as recorded, {@code $} and all, and a named {@code
   * Callable}'s call site has a {@code null} method and line: the shape is the one the plugin's
   * {@code :model} parser already reads.
   */
  @Test
  void callSiteWithBinaryClassNameIsWrittenAsRecorded() {
    var tasks =
        List.of(
            new TaskRecord(
                1,
                "Named",
                "worker",
                -1L,
                T1,
                T2,
                new TaskOutcome.Success(),
                new CallSite("com.acme.Plain$Named", null, null)));
    var scope = new ScopeRecord(1L, "scope", "main", -1L, T0, T2, tasks, null);
    var json = TraceModelJson.toJson(new TraceModel(List.of(scope)));
    assertThat(json)
        .contains(
            "\"callSite\":{\"className\":\"com.acme.Plain$Named\",\"methodName\":null,\"line\":null}");
  }

  @Test
  void scriptTerminatorIsEscapedToPreventInlineBreakout() {
    // A naïve embedding would allow exceptionMessage to break out of <script> via "</script>".
    // The escaper escapes forward slashes so the embedded JSON cannot terminate its host script.
    var json =
        TraceModelJson.toJson(
            singleTaskModel(
                new TaskOutcome.Failed("X", "boom</script><script>alert(1)</script>", null)));
    assertThat(json).doesNotContain("</script>");
  }

  @Test
  void parentRefSerialisedWhenPresent() {
    var parentRef = new ScopeRecord.ParentRef(7L, "outer", 3L);
    var scope = new ScopeRecord(2L, "inner", "vt-1", 1L, T0, T2, List.of(), parentRef);
    var json = TraceModelJson.toJson(new TraceModel(List.of(scope)));
    assertThat(json).contains("\"parent\":{\"parentScopeId\":7");
    assertThat(json).contains("\"scopeName\":\"outer\"");
    assertThat(json).contains("\"taskId\":3");
  }

  /**
   * {@code cancelTime} follows {@code closeTime} in every scope, {@code null} when absent (#65).
   */
  @Test
  void cancelTimeIsWrittenRightAfterCloseTimeAsNull() {
    var json = TraceModelJson.toJson(singleTaskModel(new TaskOutcome.Success()));
    assertThat(json)
        .contains(
            "\"openTime\":\"2024-01-01T10:00:00Z\",\"closeTime\":\"2024-01-01T10:00:00.020Z\","
                + "\"cancelTime\":null,\"cancelCause\":null,\"timeoutNanos\":null,"
                + "\"joinOutcome\":null,\"joinExceptionType\":null,\"joinTimedOut\":null,\"parent\":null,");
  }

  @Test
  void cancelTimeIsWrittenRightAfterCloseTimeAsAnInstant() {
    var tasks =
        List.of(new TaskRecord(1, "doWork", "worker", -1L, T1, T2, new TaskOutcome.Cancelled()));
    var cancelled =
        new ScopeRecord(1L, "scope", "main", -1L, T0, T2, tasks, null, T0.plusMillis(15));
    var open = new ScopeRecord(2L, "open", "main", -1L, T0, null, List.of(), null, T1);

    var json = TraceModelJson.toJson(new TraceModel(List.of(cancelled, open)));

    assertThat(json)
        .contains(
            "\"closeTime\":\"2024-01-01T10:00:00.020Z\",\"cancelTime\":\"2024-01-01T10:00:00.015Z\","
                + "\"cancelCause\":null,\"timeoutNanos\":null,"
                + "\"joinOutcome\":null,\"joinExceptionType\":null,\"joinTimedOut\":null,\"parent\":null,")
        .contains(
            "\"closeTime\":null,\"cancelTime\":\"2024-01-01T10:00:00.010Z\",\"cancelCause\":null,"
                + "\"timeoutNanos\":null,"
                + "\"joinOutcome\":null,\"joinExceptionType\":null,\"joinTimedOut\":null,\"parent\":null,");
  }

  // ── recordingEnd (#251) ────────────────────────────────────────────────────

  /** {@code recordingEnd} is between {@code repeatedScopes} and {@code kinds}, null unknown. */
  @Test
  void recordingEndIsFollowedByKindsAndNullWhenUnknown() {
    var json = TraceModelJson.toJson(singleTaskModel(new TaskOutcome.Success()));

    assertThat(json).contains("],\"recordingEnd\":null,\"kinds\":[{");
    assertThat(TestJson.object(json).keySet())
        .containsExactly(
            "scopes", "missing", "repeatedScopes", "recordingEnd", "kinds", "slowCancelNanos");
  }

  @Test
  void recordingEndIsAnInstantWhenTheModelHasOne() {
    var json = TraceModelJson.toJson(new TraceModel(List.of(), null, T2));

    assertThat(json)
        .isEqualTo(
            "{\"scopes\":[],\"missing\":{\"scopesWithoutClose\":0,"
                + "\"tasksWithoutCompletionInOpenScopes\":0,\"tasksWithoutCompletionInClosedScopes\":0,"
                + "\"completionsWithoutFork\":0,\"scopesWithoutOpen\":0,\"eventsWithoutOpen\":0},"
                + "\"repeatedScopes\":[],\"recordingEnd\":\"2024-01-01T10:00:00.020Z\","
                + "\"kinds\":[],\"slowCancelNanos\":100000000}");
  }

  // ── repeatedScopes (#263) ──────────────────────────────────────────────────

  /** None of the committed fixtures has a repeated scope: the array is there, empty. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "v0.1.0-nested-failed-cancelled",
        "v0.2.0-nested-and-failed",
        "v0.6.0-contract",
        "v0.7.0-cancelled"
      })
  void aCommittedFixtureWithNoGroupHasAnEmptyArrayAfterMissing(String fixture) throws Exception {
    var json =
        TraceModelJson.toJson(
            JfrParser.parse(TestRecordings.resource("recordings/" + fixture + ".jfr")));

    assertThat(json)
        .containsPattern(
            ",\"eventsWithoutOpen\":0\\},\"repeatedScopes\":\\[\\],\"recordingEnd\":\"[^\"]+\","
                + "\"kinds\":\\[\\{.*\\}\\],\"slowCancelNanos\":100000000\\}$");
    assertThat(TestJson.list(TestJson.object(json).get("repeatedScopes"))).isEmpty();
  }

  /** The issue's example: 5 roots of 10 to 50 ms give p50 30 ms, p95 and max 50 ms, no p99. */
  @Test
  void fiveOrdersGiveOneGroupWithTheirPercentilesInNanoseconds() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 5; i++) {
      int open = i * 1000;
      scopes.add(
          RepeatedScopeStatsTest.scope(
              i + 1,
              "order-ORD-00" + (i + 1),
              open,
              open + (i + 1) * 10,
              RepeatedScopeStatsTest.ok(1, "load", RepeatedScopeStatsTest.LOAD, open, open + 5)));
    }
    var model = new TraceModel(scopes);

    var json = TraceModelJson.toJson(model);

    assertThat(json)
        .contains(
            ",\"repeatedScopes\":[{\"key\":\"order-ORD\",\"instances\":5,\"success\":5,"
                + "\"failed\":0,\"cancelled\":0,\"incomplete\":0,\"durationNanos\":{\"n\":5,"
                + "\"p50\":30000000,\"p95\":50000000,\"p99\":null,\"max\":50000000},"
                + "\"withCriticalPath\":5,\"tasks\":[{\"label\":\"load\",\"runs\":5,"
                + "\"failed\":0,\"cancelled\":0,\"unfinished\":0,\"durationNanos\":{\"n\":5,"
                + "\"p50\":5000000,\"p95\":5000000,\"p99\":null,\"max\":5000000},"
                + "\"critical\":5,\"callSite\":{\"className\":\"com.acme.Checkout\","
                + "\"methodName\":\"load\",\"line\":12}}]}],\"recordingEnd\":null,\"kinds\":[{")
        .endsWith("}],\"slowCancelNanos\":100000000}");
    assertSameAsStats(json, model);
  }

  /**
   * Two groups, one nested ({@code request › fetch}); a failed, a cancelled and an unclosed
   * instance; a fork in a loop pooled into one row; an unnamed task; a task forked after the cancel
   * that never ran; and a group whose {@code withCriticalPath} is 0. Every value of every group and
   * row is the one {@link RepeatedScopeStats#of} gives, so the JSON cannot drift from the HTML
   * section, which is written from the same values.
   */
  @Test
  void everyGroupAndRowEqualsRepeatedScopeStatsFieldByField() {
    var model = mixedModel();
    var groups = RepeatedScopeStats.of(model);
    // The model has what the doc comment says, so the comparison below covers each case.
    assertThat(groups)
        .extracting(RepeatedScopeStats.Group::key)
        .containsExactly("request", "request › fetch");
    var request = groups.get(0);
    assertThat(request.failed()).isEqualTo(1);
    assertThat(request.cancelled()).isEqualTo(1);
    assertThat(request.incomplete()).isEqualTo(1);
    assertThat(request.tasks())
        .extracting(RepeatedScopeStats.TaskRow::label)
        .contains("(unnamed)", "shard-a");
    assertThat(RepeatedScopeStatsTest.row(request, "shard-a").runs())
        .isGreaterThan(request.instances());
    assertThat(groups.get(1).withCriticalPath()).isZero();

    assertSameAsStats(TraceModelJson.toJson(model), model);
  }

  /** Groups and rows come out in {@code of}'s order: count, then key; rows by first appearance. */
  @Test
  void groupsAndRowsAreInTheOrderOfRepeatedScopeStats() {
    var model =
        new TraceModel(
            List.of(
                RepeatedScopeStatsTest.scope(
                    1, "zeta-1", 0, 10, RepeatedScopeStatsTest.ok(1, "late", null, 0, 9)),
                RepeatedScopeStatsTest.scope(
                    2, "beta-1", 10, 20, RepeatedScopeStatsTest.ok(1, "x", null, 10, 19)),
                RepeatedScopeStatsTest.scope(
                    3,
                    "zeta-2",
                    20,
                    30,
                    RepeatedScopeStatsTest.ok(1, "first", null, 20, 21),
                    RepeatedScopeStatsTest.ok(2, "late", null, 20, 29)),
                RepeatedScopeStatsTest.scope(
                    4, "alpha-1", 30, 40, RepeatedScopeStatsTest.ok(1, "x", null, 30, 39)),
                RepeatedScopeStatsTest.scope(
                    5, "zeta-3", 40, 50, RepeatedScopeStatsTest.ok(1, "late", null, 40, 49)),
                RepeatedScopeStatsTest.scope(
                    6, "alpha-2", 50, 60, RepeatedScopeStatsTest.ok(1, "x", null, 50, 59)),
                RepeatedScopeStatsTest.scope(
                    7, "beta-2", 60, 70, RepeatedScopeStatsTest.ok(1, "x", null, 60, 69))));

    var groups = repeatedScopes(TraceModelJson.toJson(model));

    assertThat(groups).extracting(g -> g.get("key")).containsExactly("zeta", "alpha", "beta");
    assertThat(TestJson.list(groups.get(0).get("tasks")))
        .extracting(r -> TestJson.object(r).get("label"))
        .containsExactly("late", "first");
  }

  /** Every key of a group, a row and their durations is written, in the documented order. */
  @Test
  void everyKeyIsWrittenInItsOrderAndTheInternalTaskKeyIsNot() {
    var groups = repeatedScopes(TraceModelJson.toJson(mixedModel()));

    for (var group : groups) {
      assertThat(group.keySet())
          .containsExactly(
              "key",
              "instances",
              "success",
              "failed",
              "cancelled",
              "incomplete",
              "durationNanos",
              "withCriticalPath",
              "tasks");
      assertThat(TestJson.object(group.get("durationNanos")).keySet())
          .containsExactly("n", "p50", "p95", "p99", "max");
      for (var r : TestJson.list(group.get("tasks"))) {
        var row = TestJson.object(r);
        assertThat(row.keySet())
            .containsExactly(
                "label",
                "runs",
                "failed",
                "cancelled",
                "unfinished",
                "durationNanos",
                "critical",
                "callSite");
        assertThat(TestJson.object(row.get("durationNanos")).keySet())
            .containsExactly("n", "p50", "p95", "p99", "max");
      }
    }
    assertThat(TraceModelJson.toJson(mixedModel()))
        .doesNotContain("site:")
        .doesNotContain("name:")
        .doesNotContain("\"unnamed\"");
  }

  /**
   * A key and a label with a quote, a backslash and {@code </script>} are valid JSON, every {@code
   * /} is {@code \/}, they read back to the original text, and no raw {@code </script>} is left.
   */
  @Test
  void keysAndLabelsAreEscapedAndReadBackToTheOriginal() {
    String taskName = "<x>/\"y\"";
    var model =
        new TraceModel(
            List.of(
                RepeatedScopeStatsTest.scope(
                    1,
                    "a\"b\\c</script>-1",
                    0,
                    10,
                    RepeatedScopeStatsTest.ok(1, taskName, null, 0, 5)),
                RepeatedScopeStatsTest.scope(
                    2,
                    "a\"b\\c</script>-2",
                    20,
                    30,
                    RepeatedScopeStatsTest.ok(1, taskName, null, 20, 25))));

    var json = TraceModelJson.toJson(model);
    var repeated = json.substring(json.indexOf(",\"repeatedScopes\":"));

    assertThat(json).doesNotContain("</script>");
    assertThat(repeated)
        .contains("\"key\":\"a\\\"b\\\\c<\\/script>\"")
        .contains("\"label\":\"<x>\\/\\\"y\\\"\"")
        .doesNotContainPattern("[^\\\\]/");
    var group = repeatedScopes(json).get(0);
    assertThat(group.get("key")).isEqualTo("a\"b\\c</script>");
    assertThat(TestJson.object(TestJson.list(group.get("tasks")).get(0)).get("label"))
        .isEqualTo(taskName);
  }

  /** The nested key's separator is written as the character, as other non-ASCII text is. */
  @Test
  void theNestedSeparatorIsWrittenAsTheCharacter() {
    var json = TraceModelJson.toJson(mixedModel());

    assertThat(json).contains("\"key\":\"request › fetch\"");
  }

  /** 10,000 instances of one scope with 3 tasks give 1 group of 3 rows, as 10 instances do. */
  @Test
  void theArrayDoesNotGrowWithTheNumberOfInstances() {
    var few = repeatedScopes(TraceModelJson.toJson(RepeatedScopeStatsTest.manyInstances(10)));
    var many = repeatedScopes(TraceModelJson.toJson(RepeatedScopeStatsTest.manyInstances(10_000)));

    assertThat(many).hasSize(1).hasSameSizeAs(few);
    assertThat(TestJson.list(many.get(0).get("tasks")))
        .hasSize(3)
        .hasSameSizeAs(TestJson.list(few.get(0).get("tasks")));
    assertThat(many.get(0).get("instances")).isEqualTo(10_000L);
  }

  /** A group none of whose instances closed: counts, all-null durations, no critical path. */
  @Test
  void aGroupWithNoClosedInstanceHasAllNullDurationsAndNoCriticalPath() {
    var model =
        new TraceModel(
            List.of(
                RepeatedScopeStatsTest.scope(
                    1, "s", 0, null, RepeatedScopeStatsTest.task(1, "A", null, 0, null, null)),
                RepeatedScopeStatsTest.scope(
                    2,
                    "s",
                    100,
                    null,
                    RepeatedScopeStatsTest.task(1, "A", null, 100, null, null))));

    var json = TraceModelJson.toJson(model);

    assertThat(json)
        .contains(
            "\"incomplete\":2,\"durationNanos\":{\"n\":0,\"p50\":null,\"p95\":null,\"p99\":null,"
                + "\"max\":null},\"withCriticalPath\":0,")
        .contains(
            "\"unfinished\":2,\"durationNanos\":{\"n\":0,\"p50\":null,\"p95\":null,\"p99\":null,"
                + "\"max\":null},\"critical\":0,\"callSite\":null}");
  }

  /** A row with no succeeded run has all-null durations, beside its failed and cancelled counts. */
  @Test
  void aTaskRowWithNoSucceededRunHasAllNullDurations() {
    var model =
        new TraceModel(
            List.of(
                RepeatedScopeStatsTest.scope(
                    1,
                    "s",
                    0,
                    10,
                    RepeatedScopeStatsTest.task(1, "a", null, 0, 5, new TaskOutcome.Cancelled())),
                RepeatedScopeStatsTest.scope(
                    2,
                    "s",
                    20,
                    30,
                    RepeatedScopeStatsTest.task(
                        1, "a", null, 20, 25, RepeatedScopeStatsTest.failure()))));

    var json = TraceModelJson.toJson(model);

    assertThat(json)
        .contains(
            "{\"label\":\"a\",\"runs\":2,\"failed\":1,\"cancelled\":1,\"unfinished\":0,"
                + "\"durationNanos\":{\"n\":0,\"p50\":null,\"p95\":null,\"p99\":null,"
                + "\"max\":null},\"critical\":0,\"callSite\":null}");
  }

  /**
   * A task forked after the cancel that never ran ({@code notStartedAfterCancel}) is in no count.
   */
  @Test
  void aTaskThatNeverRanAfterTheCancelIsInNoCount() {
    var model =
        new TraceModel(
            List.of(
                RepeatedScopeStatsTest.scope(
                    1, "s", 0, 10, RepeatedScopeStatsTest.ok(1, "A", null, 0, 9)),
                RepeatedScopeStatsTest.cancelled(
                    2,
                    "s",
                    100,
                    110,
                    105,
                    RepeatedScopeStatsTest.ok(1, "A", null, 100, 104),
                    RepeatedScopeStatsTest.task(2, "Never", null, 106, null, null))));
    assertThat(model.scopes().get(1).notStartedAfterCancel(model.scopes().get(1).tasks().get(1)))
        .isTrue();

    var groups = repeatedScopes(TraceModelJson.toJson(model));

    assertThat(TestJson.list(groups.get(0).get("tasks")))
        .extracting(r -> TestJson.object(r).get("label"))
        .containsExactly("A");
    assertThat(TraceModelJson.toJson(model)).doesNotContain("\"label\":\"Never\"");
  }

  /**
   * Request roots and nested fetch scopes, as described on {@link
   * #everyGroupAndRowEqualsRepeatedScopeStatsFieldByField}.
   */
  static TraceModel mixedModel() {
    CallSite shard = new CallSite("com.acme.Req", "shards", 30);
    var scopes = new ArrayList<ScopeRecord>();
    // request-1: closed, every task succeeds; its "load" task opens fetch (closed, a failed task)
    scopes.add(
        RepeatedScopeStatsTest.scope(
            1,
            "request-1",
            0,
            40,
            RepeatedScopeStatsTest.ok(1, "load", RepeatedScopeStatsTest.LOAD, 0, 30),
            RepeatedScopeStatsTest.ok(2, "shard-a", shard, 1, 12),
            RepeatedScopeStatsTest.ok(3, "shard-b", shard, 1, 14),
            RepeatedScopeStatsTest.ok(4, null, null, 2, 8)));
    scopes.add(
        RepeatedScopeStatsTest.child(
            11,
            "fetch",
            5,
            25,
            new ScopeRecord.ParentRef(1, "request-1", 1),
            RepeatedScopeStatsTest.task(
                1, "get", RepeatedScopeStatsTest.PAY, 6, 20, RepeatedScopeStatsTest.failure())));
    // request-2: failed (a shard throws); closed
    scopes.add(
        RepeatedScopeStatsTest.scope(
            2,
            "request-2",
            100,
            150,
            RepeatedScopeStatsTest.ok(1, "load", RepeatedScopeStatsTest.LOAD, 100, 120),
            RepeatedScopeStatsTest.task(
                2, "shard-a", shard, 101, 110, RepeatedScopeStatsTest.failure()),
            RepeatedScopeStatsTest.ok(3, "shard-b", shard, 101, 115),
            RepeatedScopeStatsTest.ok(4, null, null, 102, 109)));
    // request-3: cancelled; a shard is cancelled, and one forked after the cancel never ran
    scopes.add(
        RepeatedScopeStatsTest.cancelled(
            3,
            "request-3",
            200,
            260,
            230,
            RepeatedScopeStatsTest.ok(1, "load", RepeatedScopeStatsTest.LOAD, 200, 225),
            RepeatedScopeStatsTest.task(2, "shard-a", shard, 201, 235, new TaskOutcome.Cancelled()),
            RepeatedScopeStatsTest.task(3, "shard-b", shard, 240, null, null)));
    // request-4: still open; its load task opened a fetch that is still open too
    scopes.add(
        RepeatedScopeStatsTest.scope(
            4,
            "request-4",
            300,
            null,
            RepeatedScopeStatsTest.task(1, "load", RepeatedScopeStatsTest.LOAD, 300, null, null),
            RepeatedScopeStatsTest.ok(2, "shard-a", shard, 301, 333)));
    scopes.add(
        RepeatedScopeStatsTest.child(
            41,
            "fetch",
            305,
            null,
            new ScopeRecord.ParentRef(4, "request-4", 1),
            RepeatedScopeStatsTest.task(1, "get", RepeatedScopeStatsTest.PAY, 306, null, null)));
    // a scope that occurs once forms no group
    scopes.add(
        RepeatedScopeStatsTest.scope(
            5, "once", 400, 410, RepeatedScopeStatsTest.ok(1, "x", null, 400, 405)));
    return new TraceModel(scopes);
  }

  /** A row's call site is written as a task's is, with a missing method or line as null (#274). */
  @Test
  void aRowsCallSiteIsWrittenLikeATasksAndNullForANameKeyedRow() {
    var scopes = new ArrayList<com.ionutbanu.scopetracer.analyzer.model.ScopeRecord>();
    for (int i = 0; i < 2; i++) {
      int open = i * 1000;
      scopes.add(
          RepeatedScopeStatsTest.scope(
              i + 1,
              "s",
              open,
              open + 10,
              RepeatedScopeStatsTest.ok(
                  1, "a", new CallSite("com.acme.Plain$Named", null, null), open, open + 5),
              RepeatedScopeStatsTest.ok(2, "b", RepeatedScopeStatsTest.LOAD, open, open + 5),
              RepeatedScopeStatsTest.ok(3, "c", null, open, open + 5)));
    }

    var json = TraceModelJson.toJson(new TraceModel(scopes));

    var rows = TestJson.list(repeatedScopes(json).get(0).get("tasks"));
    assertThat(rows).hasSize(3);
    var bare = TestJson.object(TestJson.object(rows.get(0)).get("callSite"));
    assertThat(bare.keySet()).containsExactly("className", "methodName", "line");
    assertThat(bare.get("className")).isEqualTo("com.acme.Plain$Named");
    assertThat(bare.get("methodName")).isNull();
    assertThat(bare.get("line")).isNull();
    var full = TestJson.object(TestJson.object(rows.get(1)).get("callSite"));
    assertThat(full.get("className")).isEqualTo("com.acme.Checkout");
    assertThat(full.get("methodName")).isEqualTo("load");
    assertThat(full.get("line")).isEqualTo(12L);
    assertThat(TestJson.object(rows.get(2)).get("callSite")).isNull();
  }

  /** The {@code repeatedScopes} array of {@code json}, each group a map in document order. */
  private static List<Map<String, Object>> repeatedScopes(String json) {
    return TestJson.list(TestJson.object(json).get("repeatedScopes")).stream()
        .map(TestJson::object)
        .toList();
  }

  /**
   * Every group and row of {@code json} has exactly {@code RepeatedScopeStats.of(model)}'s values.
   */
  private static void assertSameAsStats(String json, TraceModel model) {
    var expected = RepeatedScopeStats.of(model);
    var actual = repeatedScopes(json);
    assertThat(actual).hasSameSizeAs(expected);
    for (int g = 0; g < expected.size(); g++) {
      var e = expected.get(g);
      var a = actual.get(g);
      String at = "group " + g + " (" + e.key() + ")";
      assertThat(a.get("key")).as(at).isEqualTo(e.key());
      assertThat(a.get("instances")).as(at).isEqualTo((long) e.instances());
      assertThat(a.get("success")).as(at).isEqualTo((long) e.success());
      assertThat(a.get("failed")).as(at).isEqualTo((long) e.failed());
      assertThat(a.get("cancelled")).as(at).isEqualTo((long) e.cancelled());
      assertThat(a.get("incomplete")).as(at).isEqualTo((long) e.incomplete());
      assertSamePercentiles(a.get("durationNanos"), e.duration(), at);
      assertThat(a.get("withCriticalPath")).as(at).isEqualTo((long) e.withCriticalPath());
      var rows = TestJson.list(a.get("tasks"));
      assertThat(rows).as(at).hasSameSizeAs(e.tasks());
      for (int r = 0; r < rows.size(); r++) {
        var er = e.tasks().get(r);
        var ar = TestJson.object(rows.get(r));
        String rowAt = at + " row " + r + " (" + er.label() + ")";
        assertThat(ar.get("label")).as(rowAt).isEqualTo(er.label());
        assertThat(ar.get("runs")).as(rowAt).isEqualTo((long) er.runs());
        assertThat(ar.get("failed")).as(rowAt).isEqualTo((long) er.failed());
        assertThat(ar.get("cancelled")).as(rowAt).isEqualTo((long) er.cancelled());
        assertThat(ar.get("unfinished")).as(rowAt).isEqualTo((long) er.unfinished());
        assertSamePercentiles(ar.get("durationNanos"), er.duration(), rowAt);
        assertThat(ar.get("critical")).as(rowAt).isEqualTo((long) er.critical());
        if (er.callSite() == null) {
          assertThat(ar.get("callSite")).as(rowAt).isNull();
        } else {
          var site = TestJson.object(ar.get("callSite"));
          assertThat(site.get("className")).as(rowAt).isEqualTo(er.callSite().className());
          assertThat(site.get("methodName")).as(rowAt).isEqualTo(er.callSite().methodName());
          assertThat(site.get("line"))
              .as(rowAt)
              .isEqualTo(er.callSite().line() == null ? null : (long) er.callSite().line());
        }
      }
    }
  }

  private static void assertSamePercentiles(
      Object actual, RepeatedScopeStats.Percentiles expected, String at) {
    var d = TestJson.object(actual);
    assertThat(d.get("n")).as(at + " n").isEqualTo((long) expected.n());
    assertThat(d.get("p50")).as(at + " p50").isEqualTo(expected.p50());
    assertThat(d.get("p95")).as(at + " p95").isEqualTo(expected.p95());
    assertThat(d.get("p99")).as(at + " p99").isEqualTo(expected.p99());
    assertThat(d.get("max")).as(at + " max").isEqualTo(expected.max());
  }

  /**
   * {@code joiner} (#156) is written right after {@code ownerThreadId}, before {@code openTime}.
   */
  @Test
  void joinerFollowsOwnerThreadIdAndIsEscaped() {
    var scope =
        new ScopeRecord(
            1L,
            "scope",
            "main",
            7L,
            T0,
            T2,
            List.of(),
            null,
            null,
            null,
            "com.acme.\"Odd\"/Joiner$1");
    var json = TraceModelJson.toJson(new TraceModel(List.of(scope)));
    assertThat(json)
        .contains(
            "\"ownerThreadId\":7,\"joiner\":\"com.acme.\\\"Odd\\\"\\/Joiner$1\",\"openTime\":");
    assertThat(
            TestJson.object(TestJson.list(TestJson.object(json).get("scopes")).get(0))
                .get("joiner"))
        .isEqualTo("com.acme.\"Odd\"/Joiner$1");
  }

  /** A scope with no joiner still has the key, with {@code null}, in the same place. */
  @Test
  void aScopeWithNoJoinerHasTheKeyWithNull() {
    var json = TraceModelJson.toJson(singleTaskModel(new TaskOutcome.Success()));
    assertThat(json).contains("\"ownerThreadId\":-1,\"joiner\":null,\"openTime\":");
  }

  private static TraceModel singleTaskModel(TaskOutcome outcome) {
    var tasks = List.of(new TaskRecord(1, "doWork", "worker", -1L, T1, T2, outcome));
    var scope = new ScopeRecord(1L, "scope", "main", -1L, T0, T2, tasks, null);
    return new TraceModel(List.of(scope));
  }
}
