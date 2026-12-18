package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.gson.JsonParseException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TraceModelJsonParserTest {

  @ParameterizedTest
  @ValueSource(strings = {"", "   \n\t ", "null", "{}"})
  void noUsableTraceIsAFailureSayingTheAnalyzerWroteNone(String json) {
    assertThatThrownBy(() -> TraceModelJsonParser.parse(json))
        .isInstanceOf(JsonParseException.class)
        .hasMessageContaining("analyzer wrote no trace");
  }

  @Test
  void emptyScopesIsAnEmptyTraceNotAFailure() {
    assertThat(TraceModelJsonParser.parse("{\"scopes\":[]}").scopes()).isEmpty();
  }

  /** A JSON from an analyzer older than the {@code missing} key (#68) parses, without counts. */
  @Test
  void jsonWithoutMissingParsesWithMissingNull() {
    var model = TraceModelJsonParser.parse("{\"scopes\":[]}");

    assertThat(model.missing()).isNull();
    assertThat(RecordingNotice.text(model)).isNull();
  }

  @Test
  void missingCountsAreParsedEachUnderItsOwnKey() {
    var model =
        TraceModelJsonParser.parse(
            "{\"scopes\":[],\"missing\":{\"scopesWithoutClose\":1,"
                + "\"tasksWithoutCompletionInOpenScopes\":2,"
                + "\"tasksWithoutCompletionInClosedScopes\":3,\"completionsWithoutFork\":4,"
                + "\"scopesWithoutOpen\":5,\"eventsWithoutOpen\":6}}");

    assertThat(model.missing()).isEqualTo(new PluginMissingEvents(1, 2, 3, 4, 5, 6));
  }

  /**
   * A JSON from an analyzer older than the {@code repeatedScopes} key (#263) parses with {@code
   * null}, and the "Tasks" view shows no block for it.
   */
  @Test
  void jsonWithoutRepeatedScopesParsesWithRepeatedScopesNull() {
    var model =
        TraceModelJsonParser.parse(
            "{\"scopes\":[],\"missing\":{\"scopesWithoutClose\":0,"
                + "\"tasksWithoutCompletionInOpenScopes\":0,"
                + "\"tasksWithoutCompletionInClosedScopes\":0,\"completionsWithoutFork\":0,"
                + "\"scopesWithoutOpen\":0,\"eventsWithoutOpen\":0}}");

    assertThat(model.repeatedScopes()).isNull();
    assertThat(RepeatedScopesTable.shown(model)).isFalse();
    assertThat(RepeatedScopesTable.rows(model.repeatedScopes())).isEmpty();
  }

  @Test
  void anEmptyRepeatedScopesArrayParsesAsAnEmptyList() {
    var model = TraceModelJsonParser.parse("{\"scopes\":[],\"repeatedScopes\":[]}");

    assertThat(model.repeatedScopes()).isNotNull().isEmpty();
    assertThat(RepeatedScopesTable.shown(model)).isFalse();
  }

  /** Every key of a group, its durations and its task rows maps onto its own component. */
  @Test
  void repeatedScopesAreParsedEachValueUnderItsOwnKey() {
    var model =
        TraceModelJsonParser.parse(
            """
            {"scopes":[],"repeatedScopes":[
              {"key":"order \u203a fetch","instances":5,"success":4,"failed":1,"cancelled":2,
               "incomplete":3,
               "durationNanos":{"n":6,"p50":1234567,"p95":2345678,"p99":null,"max":3456789},
               "withCriticalPath":7,
               "tasks":[
                 {"label":"load","runs":8,"failed":9,"cancelled":10,"unfinished":11,
                  "durationNanos":{"n":12,"p50":1000,"p95":null,"p99":null,"max":2000},
                  "critical":13,
                  "callSite":{"className":"com.acme.Checkout$Inner","methodName":"load","line":12}},
                 {"label":"<\\/x>","runs":1,"failed":0,"cancelled":0,"unfinished":1,
                  "durationNanos":{"n":0,"p50":null,"p95":null,"p99":null,"max":null},
                  "critical":0}
               ]}
            ]}
            """);

    assertThat(model.repeatedScopes())
        .containsExactly(
            new PluginRepeatedScope(
                "order › fetch",
                5,
                4,
                1,
                2,
                3,
                new PluginPercentiles(6, 1_234_567L, 2_345_678L, null, 3_456_789L),
                7,
                java.util.List.of(
                    new PluginRepeatedTask(
                        "load",
                        8,
                        9,
                        10,
                        11,
                        new PluginPercentiles(12, 1000L, null, null, 2000L),
                        13,
                        CallSite.exact("com.acme.Checkout$Inner", "load", 12)),
                    new PluginRepeatedTask(
                        "</x>",
                        1,
                        0,
                        0,
                        1,
                        new PluginPercentiles(0, null, null, null, null),
                        0,
                        null))));
    assertThat(RepeatedScopesTable.shown(model)).isTrue();
  }

  /**
   * A row's {@code callSite} is null, or absent (an analyzer from #263), or read as exact (#274).
   */
  @Test
  void aRepeatedTaskRowsCallSiteIsNullWhenNullOrAbsent() {
    var model =
        TraceModelJsonParser.parse(
            """
            {"scopes":[],"repeatedScopes":[
              {"key":"k","instances":2,"success":2,"failed":0,"cancelled":0,"incomplete":0,
               "durationNanos":{"n":0,"p50":null,"p95":null,"p99":null,"max":null},
               "withCriticalPath":0,
               "tasks":[
                 {"label":"a","runs":2,"failed":0,"cancelled":0,"unfinished":0,
                  "durationNanos":{"n":0,"p50":null,"p95":null,"p99":null,"max":null},
                  "critical":0,"callSite":null},
                 {"label":"b","runs":2,"failed":0,"cancelled":0,"unfinished":0,
                  "durationNanos":{"n":0,"p50":null,"p95":null,"p99":null,"max":null},
                  "critical":0},
                 {"label":"c","runs":2,"failed":0,"cancelled":0,"unfinished":0,
                  "durationNanos":{"n":0,"p50":null,"p95":null,"p99":null,"max":null},
                  "critical":0,"callSite":{"className":"Top","methodName":null,"line":null}}
               ]}
            ]}
            """);

    var tasks = model.repeatedScopes().get(0).tasks();
    assertThat(tasks.get(0).callSite()).isNull();
    assertThat(tasks.get(1).callSite()).isNull();
    assertThat(tasks.get(2).callSite()).isEqualTo(CallSite.exact("Top", null, null));
  }

  @Test
  void parsesSuccessFailedAndCancelledOutcomes() {
    var json =
        """
        {"scopes":[
          {"scopeId":1,"name":"checkout","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z","parent":null,
           "tasks":[
             {"taskId":1,"taskName":"pricing","threadName":"vt-1","threadId":10,
              "forkTime":"2026-01-01T00:00:00.100Z","completionTime":"2026-01-01T00:00:00.300Z",
              "outcome":{"type":"success"}},
             {"taskId":2,"taskName":"inventory","threadName":"vt-2","threadId":11,
              "forkTime":"2026-01-01T00:00:00.100Z","completionTime":"2026-01-01T00:00:00.900Z",
              "outcome":{"type":"failed","exceptionType":"java.lang.RuntimeException",
                         "exceptionMessage":"out of stock","stackTrace":"..."}},
             {"taskId":3,"taskName":"fraudCheck","threadName":"vt-3","threadId":12,
              "forkTime":"2026-01-01T00:00:00.100Z","completionTime":"2026-01-01T00:00:00.910Z",
              "outcome":{"type":"cancelled"}}
           ]}
        ]}
        """;

    var model = TraceModelJsonParser.parse(json);

    assertThat(model.scopes()).hasSize(1);
    var scope = model.scopes().get(0);
    assertThat(scope.scopeId()).isEqualTo(1L);
    assertThat(scope.name()).isEqualTo("checkout");
    assertThat(scope.openTime()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
    assertThat(scope.parent()).isNull();
    assertThat(scope.tasks()).hasSize(3);

    assertThat(scope.tasks().get(0).outcome()).isEqualTo(new PluginTaskOutcome.Success());

    var failed = (PluginTaskOutcome.Failed) scope.tasks().get(1).outcome();
    assertThat(failed.exceptionType()).isEqualTo("java.lang.RuntimeException");
    assertThat(failed.exceptionMessage()).isEqualTo("out of stock");

    assertThat(scope.tasks().get(2).outcome()).isEqualTo(new PluginTaskOutcome.Cancelled());
  }

  @Test
  void parsesCallSiteWhenPresent() {
    var json =
        """
        {"scopes":[
          {"scopeId":1,"name":"checkout","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z","parent":null,
           "tasks":[
             {"taskId":1,"taskName":"findUser","threadName":"vt-1","threadId":10,
              "forkTime":"2026-01-01T00:00:00.100Z","completionTime":"2026-01-01T00:00:00.300Z",
              "outcome":{"type":"success"},
              "callSite":{"className":"OrderService","methodName":"checkout","line":42}}
           ]}
        ]}
        """;

    var model = TraceModelJsonParser.parse(json);

    var task = model.scopes().get(0).tasks().get(0);
    assertThat(task.callSite()).isEqualTo(CallSite.exact("OrderService", "checkout", 42));
  }

  @Test
  void treatsMissingCallSiteKeyAsNull() {
    // Recordings/JSON produced before the callSite field existed: the key is entirely absent.
    var json =
        """
        {"scopes":[
          {"scopeId":1,"name":"checkout","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z","parent":null,
           "tasks":[
             {"taskId":1,"taskName":"findUser","threadName":"vt-1","threadId":10,
              "forkTime":"2026-01-01T00:00:00.100Z","completionTime":"2026-01-01T00:00:00.300Z",
              "outcome":{"type":"success"}}
           ]}
        ]}
        """;

    var model = TraceModelJsonParser.parse(json);

    var task = model.scopes().get(0).tasks().get(0);
    assertThat(task.callSite()).isNull();
  }

  /** {@code cancelTime} (#65) is an instant when the joiner cancelled the scope. */
  @Test
  void parsesCancelTime() {
    var json =
        """
        {"scopes":[
          {"scopeId":1,"name":"fail-fast","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":"2026-01-01T00:00:00.250Z","parent":null,"tasks":[]}
        ]}
        """;

    var scope = TraceModelJsonParser.parse(json).scopes().get(0);

    assertThat(scope.cancelTime()).isEqualTo(Instant.parse("2026-01-01T00:00:00.250Z"));
    assertThat(scope.closeTime()).isEqualTo(Instant.parse("2026-01-01T00:00:01Z"));
  }

  /** {@code "cancelTime":null}, and JSON from an analyzer older than the key, give {@code null}. */
  @Test
  void treatsNullAndMissingCancelTimeAsNull() {
    var json =
        """
        {"scopes":[
          {"scopeId":1,"name":"calm","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":null,"parent":null,"tasks":[]},
          {"scopeId":2,"name":"older","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "parent":null,"tasks":[]}
        ]}
        """;

    var scopes = TraceModelJsonParser.parse(json).scopes();

    assertThat(scopes).hasSize(2).allSatisfy(s -> assertThat(s.cancelTime()).isNull());
  }

  /** {@code timeoutNanos} (#66): a number maps onto the record, {@code null} and no key to null. */
  @Test
  void timeoutNanosMapsByNameAndIsNullWhenAbsent() {
    var model =
        TraceModelJsonParser.parse(
            """
            {"scopes":[
             {"scopeId":1,"name":"a","ownerThreadName":"main","ownerThreadId":1,
              "openTime":"2026-01-01T00:00:00Z","closeTime":null,"cancelTime":null,
              "cancelCause":null,"timeoutNanos":2000000000,"parent":null,"tasks":[]},
             {"scopeId":2,"name":"b","ownerThreadName":"main","ownerThreadId":1,
              "openTime":"2026-01-01T00:00:00Z","closeTime":null,"cancelTime":null,
              "cancelCause":null,"timeoutNanos":0,"parent":null,"tasks":[]},
             {"scopeId":3,"name":"c","ownerThreadName":"main","ownerThreadId":1,
              "openTime":"2026-01-01T00:00:00Z","closeTime":null,"cancelTime":null,
              "cancelCause":null,"timeoutNanos":null,"parent":null,"tasks":[]},
             {"scopeId":4,"name":"d","ownerThreadName":"main","ownerThreadId":1,
              "openTime":"2026-01-01T00:00:00Z","closeTime":null,"cancelTime":null,
              "parent":null,"tasks":[]}
            ],"missing":null,"repeatedScopes":[]}
            """);

    assertThat(model.scopes())
        .extracting(PluginScopeRecord::timeoutNanos)
        .containsExactly(2_000_000_000L, 0L, null, null);
  }

  /** {@code cancelCause} (#250): each value maps onto the record verbatim, known or not. */
  @Test
  void parsesCancelCause() {
    var json =
        """
        {"scopes":[
          {"scopeId":1,"name":"a","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":"2026-01-01T00:00:00.250Z","cancelCause":"owner-interrupted",
           "parent":null,"tasks":[]},
          {"scopeId":2,"name":"b","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":"2026-01-01T00:00:00.250Z","cancelCause":"close",
           "parent":null,"tasks":[]},
          {"scopeId":3,"name":"c","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":"2026-01-01T00:00:00.250Z","cancelCause":"joiner",
           "parent":null,"tasks":[]},
          {"scopeId":4,"name":"d","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":"2026-01-01T00:00:00.250Z","cancelCause":"timeout",
           "parent":null,"tasks":[]}
        ]}
        """;

    var scopes = TraceModelJsonParser.parse(json).scopes();

    assertThat(scopes)
        .extracting(PluginScopeRecord::cancelCause)
        .containsExactly("owner-interrupted", "close", "joiner", "timeout");
  }

  /**
   * A scope with a {@code cancelTime} and no {@code cancelCause} key, from an analyzer older than
   * #250, was cancelled by its joiner, the only cause there was; a scope with no {@code cancelTime}
   * has no cause, with the key {@code null} or absent.
   */
  @Test
  void anAbsentCancelCauseIsTheJoinersOnlyWhenTheScopeWasCancelled() {
    var json =
        """
        {"scopes":[
          {"scopeId":1,"name":"older-cancelled","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":"2026-01-01T00:00:00.250Z","parent":null,"tasks":[]},
          {"scopeId":2,"name":"older-calm","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":null,"parent":null,"tasks":[]},
          {"scopeId":3,"name":"calm","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":null,"cancelCause":null,"parent":null,"tasks":[]},
          {"scopeId":4,"name":"oldest","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "parent":null,"tasks":[]}
        ]}
        """;

    var scopes = TraceModelJsonParser.parse(json).scopes();

    assertThat(scopes)
        .extracting(PluginScopeRecord::cancelCause)
        .containsExactly("joiner", null, null, null);
    assertThat(AfterCancel.scope(scopes.get(0))).isEqualTo("cancelled +250ms");
  }

  /** {@code joiner} (#156): a string maps onto the record and its row text. */
  @Test
  void parsesJoiner() {
    var json =
        """
        {"scopes":[
          {"scopeId":1,"name":"race","ownerThreadName":"main","ownerThreadId":1,
           "joiner":"Joiner.anySuccessfulOrThrow",
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":null,"parent":null,"tasks":[]}
        ]}
        """;

    var scope = TraceModelJsonParser.parse(json).scopes().get(0);

    assertThat(scope.joiner()).isEqualTo("Joiner.anySuccessfulOrThrow");
    assertThat(scope.rowText()).isEqualTo("race · Joiner.anySuccessfulOrThrow");
  }

  /**
   * {@code "joiner":null}, and JSON from an analyzer older than the key, give {@code null} and the
   * name alone as row text.
   */
  @Test
  void treatsNullAndMissingJoinerAsNull() {
    var json =
        """
        {"scopes":[
          {"scopeId":1,"name":"unnamed","ownerThreadName":"main","ownerThreadId":1,
           "joiner":null,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "cancelTime":null,"parent":null,"tasks":[]},
          {"scopeId":2,"name":"older","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z",
           "parent":null,"tasks":[]}
        ]}
        """;

    var scopes = TraceModelJsonParser.parse(json).scopes();

    assertThat(scopes).hasSize(2).allSatisfy(s -> assertThat(s.joiner()).isNull());
    assertThat(scopes).extracting(PluginScopeRecord::rowText).containsExactly("unnamed", "older");
  }

  /**
   * The joiner never starts the row text: a class name that looks like HTML follows the scope name,
   * so Swing does not render the cell as HTML; a blank joiner is no joiner.
   */
  @Test
  void rowTextPutsTheJoinerAfterTheName() {
    var scope =
        new PluginScopeRecord(1, "s", "main", 1, null, null, null, List.of(), null, "<html>X");
    var blank = new PluginScopeRecord(1, "s", "main", 1, null, null, null, List.of(), null, " ");

    assertThat(scope.rowText()).isEqualTo("s · <html>X").doesNotStartWith("<html>");
    assertThat(blank.rowText()).isEqualTo("s");
  }

  @Test
  void parsesNestedScopeWithParentRef() {
    var json =
        """
        {"scopes":[
          {"scopeId":2,"name":"payment","ownerThreadName":"vt-1","ownerThreadId":10,
           "openTime":"2026-01-01T00:00:00.150Z","closeTime":"2026-01-01T00:00:00.280Z",
           "parent":{"parentScopeId":1,"scopeName":"checkout","taskId":1},
           "tasks":[]}
        ]}
        """;

    var model = TraceModelJsonParser.parse(json);

    var scope = model.scopes().get(0);
    assertThat(scope.parent()).isEqualTo(new PluginParentRef(1L, "checkout", 1L));
    assertThat(scope.tasks()).isEmpty();
  }

  @Test
  void treatsNullOutcomeAndTimesAsIncompleteRecording() {
    var json =
        """
        {"scopes":[
          {"scopeId":3,"name":"truncated","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":null,"parent":null,
           "tasks":[
             {"taskId":1,"taskName":null,"threadName":"vt-1","threadId":10,
              "forkTime":"2026-01-01T00:00:00.100Z","completionTime":null,"outcome":null}
           ]}
        ]}
        """;

    var model = TraceModelJsonParser.parse(json);

    var scope = model.scopes().get(0);
    assertThat(scope.closeTime()).isNull();
    var task = scope.tasks().get(0);
    assertThat(task.taskName()).isNull();
    assertThat(task.completionTime()).isNull();
    assertThat(task.outcome()).isNull();
  }

  /**
   * A task with no completion event has an unknown thread: the analyzer writes {@code threadName}
   * as {@code null} next to {@code threadId} {@code -1} (#203).
   */
  @Test
  void parsesNullThreadNameOfATaskWithNoCompletion() {
    var json =
        """
        {"scopes":[
          {"scopeId":3,"name":"open","ownerThreadName":"owner","ownerThreadId":9,
           "openTime":"2026-01-01T00:00:00Z","closeTime":null,"parent":null,
           "tasks":[
             {"taskId":1,"taskName":"running","threadName":null,"threadId":-1,
              "forkTime":"2026-01-01T00:00:00.100Z","completionTime":null,"outcome":null,
              "callSite":null}
           ]}
        ]}
        """;

    var scope = TraceModelJsonParser.parse(json).scopes().get(0);

    assertThat(scope.ownerThreadName()).isEqualTo("owner");
    var task = scope.tasks().get(0);
    assertThat(task.threadName()).isNull();
    assertThat(task.threadId()).isEqualTo(-1L);
    assertThat(task.displayThread()).isEqualTo("<unknown>");
  }

  /**
   * The agent and {@code TracedScope} stamp the same call site (#86), so the analyzer's JSON of the
   * same fork from either producer parses to the same, exact call site with the binary name uncut.
   */
  @Test
  void agentAndTracedScopeJsonParseToTheSameExactCallSite() {
    var agentJson = taskJson("ProducerCallSiteSubject#fork:67", "agent-1");
    var tracedJson = taskJson("ProducerCallSiteSubject#fork:67", "producer-kinds");

    var fromAgent = TraceModelJsonParser.parse(agentJson).scopes().get(0).tasks().get(0);
    var fromTraced = TraceModelJsonParser.parse(tracedJson).scopes().get(0).tasks().get(0);

    assertThat(fromAgent.callSite()).isEqualTo(fromTraced.callSite());
    assertThat(CallSiteParser.forTask(fromAgent)).isEqualTo(CallSiteParser.forTask(fromTraced));
    assertThat(fromAgent.callSite())
        .isEqualTo(
            CallSite.exact(
                "com.ionutbanu.scopetracer.agent.ProducerCallSiteSubject$Inner", "fork", 67));
  }

  /** #251: a top-level {@code recordingEnd} is an instant, {@code null} or absent is null. */
  @Test
  void recordingEndIsParsedAndNullWhenNullOrAbsent() {
    assertThat(
            TraceModelJsonParser.parse(
                    "{\"scopes\":[],\"recordingEnd\":\"2026-01-01T00:00:09.500Z\"}")
                .recordingEnd())
        .isEqualTo(Instant.parse("2026-01-01T00:00:09.500Z"));
    assertThat(TraceModelJsonParser.parse("{\"scopes\":[],\"recordingEnd\":null}").recordingEnd())
        .isNull();
    assertThat(TraceModelJsonParser.parse("{\"scopes\":[]}").recordingEnd()).isNull();
  }

  /** The end survives the rewrite of a scope that gets the joiner cause (a JSON before #250). */
  @Test
  void recordingEndSurvivesTheJoinerCauseRewrite() {
    var model =
        TraceModelJsonParser.parse(
            """
            {"scopes":[{"scopeId":1,"name":"s","ownerThreadName":"main","ownerThreadId":1,
              "openTime":"2026-01-01T00:00:00Z","closeTime":null,
              "cancelTime":"2026-01-01T00:00:01Z","parent":null,"tasks":[]}],
             "recordingEnd":"2026-01-01T00:00:05Z"}
            """);

    assertThat(model.scopes().get(0).cancelCause()).isEqualTo("joiner");
    assertThat(model.recordingEnd()).isEqualTo(Instant.parse("2026-01-01T00:00:05Z"));
  }

  private static String taskJson(String taskName, String scopeName) {
    return """
        {"scopes":[
          {"scopeId":1,"name":"%s","ownerThreadName":"main","ownerThreadId":1,
           "openTime":"2026-01-01T00:00:00Z","closeTime":"2026-01-01T00:00:01Z","parent":null,
           "tasks":[
             {"taskId":1,"taskName":"%s","threadName":"","threadId":10,
              "forkTime":"2026-01-01T00:00:00.100Z","completionTime":"2026-01-01T00:00:00.300Z",
              "outcome":{"type":"success"},
              "callSite":{"className":"com.ionutbanu.scopetracer.agent.ProducerCallSiteSubject$Inner",
                          "methodName":"fork","line":67}}
           ]}
        ]}
        """
        .formatted(scopeName, taskName);
  }
}
