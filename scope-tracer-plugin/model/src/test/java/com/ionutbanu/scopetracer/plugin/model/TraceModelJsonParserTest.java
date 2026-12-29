package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.google.gson.JsonParseException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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

  /** The three {@code join()} keys (#399): values, {@code null}, and JSON without them. */
  @Test
  void theJoinKeysMapByNameAndAreNullWhenAbsent() {
    var scopes =
        TraceModelJsonParser.parse(
                """
                {"scopes":[
                 {"scopeId":1,"name":"a","timeoutNanos":null,"joinOutcome":"threw",
                  "joinExceptionType":"com.acme.Missing","joinTimedOut":true,"tasks":[]},
                 {"scopeId":2,"name":"b","timeoutNanos":null,"joinOutcome":"returned",
                  "joinExceptionType":null,"joinTimedOut":false,"tasks":[]},
                 {"scopeId":3,"name":"c","timeoutNanos":null,"joinOutcome":null,
                  "joinExceptionType":null,"joinTimedOut":null,"tasks":[]},
                 {"scopeId":4,"name":"d","tasks":[]}
                ]}
                """)
            .scopes();

    assertThat(scopes)
        .extracting(
            PluginScopeRecord::joinOutcome,
            PluginScopeRecord::joinExceptionType,
            PluginScopeRecord::joinTimedOut)
        .containsExactly(
            tuple("threw", "com.acme.Missing", true),
            tuple("returned", null, false),
            tuple(null, null, null),
            tuple(null, null, null));
  }

  /** The cause filled in for JSON from before #250 leaves the other components as they were. */
  @Test
  void aFilledInCancelCauseKeepsTheJoinKeys() {
    var scope =
        TraceModelJsonParser.parse(
                """
                {"scopes":[{"scopeId":1,"name":"a","cancelTime":"2026-01-01T00:00:00Z",
                  "joinOutcome":"threw","joinExceptionType":"X","joinTimedOut":false,"tasks":[]}]}
                """)
            .scopes()
            .get(0);

    assertThat(scope.cancelCause()).isEqualTo("joiner");
    assertThat(scope.joinOutcome()).isEqualTo("threw");
    assertThat(scope.joinExceptionType()).isEqualTo("X");
    assertThat(scope.joinTimedOut()).isFalse();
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

  // ── kinds (#393) ───────────────────────────────────────────────────────────

  /** A JSON from an analyzer older than the two keys: {@code null}, not an empty list. */
  @Test
  void jsonWithoutKindsParsesToNull() {
    var model = TraceModelJsonParser.parse("{\"scopes\":[],\"recordingEnd\":null}");

    assertThat(model.kinds()).isNull();
    assertThat(model.slowCancelNanos()).isNull();
  }

  @Test
  void emptyKindsParseToAnEmptyList() {
    var model =
        TraceModelJsonParser.parse(
            "{\"scopes\":[],\"recordingEnd\":null,\"kinds\":[],\"slowCancelNanos\":100000000}");

    assertThat(model.kinds()).isNotNull().isEmpty();
    assertThat(model.slowCancelNanos()).isEqualTo(100_000_000L);
  }

  /** Every key of a kind, its shares and its shape maps onto its own component. */
  @Test
  void kindsAreParsedEachValueUnderItsOwnKey() {
    var model =
        TraceModelJsonParser.parse(
            """
            {"scopes":[],"kinds":[
              {"key":"order","runs":30,
               "verdicts":{"succeeded":1,"failed":2,"failedWithoutThrowing":3,
                "failedThrowUnknown":4,"timedOut":5,"cancelled":6,"cancelledCauseUnknown":7,
                "unfinished":0},
               "durationNanos":{"n":30,"p50":11,"p95":12,"p99":null,"max":13},
               "endedBy":{"setter":21,"deadline":22,"failure":23,"owner":24,"unattributed":25,
                "unfinished":0},
               "setters":[
                 {"label":"pay","callSite":{"className":"com.acme.Checkout$Inner",
                  "methodName":"run","line":12},"count":16,"of":24}],
               "deepestSetters":[{"label":"auth","callSite":null,"count":8,"of":24}],
               "shape":[
                 {"parentScope":null,"parentTask":null,"key":"order",
                  "joiner":"Joiner.awaitAllSuccessfulOrThrow","instances":31,"p50Nanos":32,
                  "threw":33,"ownerCancelled":34,
                  "tasks":[
                    {"label":"pay","callSite":{"className":"com.acme.Checkout$Inner",
                      "methodName":"run","line":12},"runs":41,"p50Nanos":42,"rootCauses":43,
                     "cancelled":44,"setter":45,"setterEligible":46,"stuck":47}]},
                 {"parentScope":0,"parentTask":0,"key":"","joiner":null,"instances":1,
                  "p50Nanos":null,"threw":0,"ownerCancelled":0,
                  "tasks":[
                    {"label":"(unnamed)","callSite":null,"runs":1,"p50Nanos":null,"rootCauses":0,
                     "cancelled":0,"setter":0,"setterEligible":0,"stuck":0}]}],
               "findings":[]}
            ],"slowCancelNanos":100000000}
            """);

    var pay = CallSite.exact("com.acme.Checkout$Inner", "run", 12);
    assertThat(model.kinds())
        .containsExactly(
            new PluginKind(
                "order",
                30,
                Map.of(
                    "succeeded", 1,
                    "failed", 2,
                    "failedWithoutThrowing", 3,
                    "failedThrowUnknown", 4,
                    "timedOut", 5,
                    "cancelled", 6,
                    "cancelledCauseUnknown", 7,
                    "unfinished", 0),
                new PluginPercentiles(30, 11L, 12L, null, 13L),
                Map.of(
                    "setter", 21,
                    "deadline", 22,
                    "failure", 23,
                    "owner", 24,
                    "unattributed", 25,
                    "unfinished", 0),
                List.of(new PluginShare("pay", pay, 16, 24)),
                List.of(new PluginShare("auth", null, 8, 24)),
                List.of(
                    new PluginShapeScope(
                        null,
                        null,
                        "order",
                        "Joiner.awaitAllSuccessfulOrThrow",
                        31,
                        32L,
                        33,
                        34,
                        List.of(new PluginShapeTask("pay", pay, 41, 42L, 43, 44, 45, 46, 47))),
                    new PluginShapeScope(
                        0,
                        0,
                        "",
                        null,
                        1,
                        null,
                        0,
                        0,
                        List.of(new PluginShapeTask("(unnamed)", null, 1, null, 0, 0, 0, 0, 0)))),
                List.of()));
  }

  @Test
  void eachFindingTypeParsesToItsRecord() {
    var findings =
        findings(
            """
            {"type":"failedSameWay","runs":[1,2],"label":"fraud","callSite":%1$s,
             "exceptionType":"java.lang.RuntimeException","message":"declined for ORD-…"},
            {"type":"ignoredCancel","runs":[3],"label":"warehouseB","callSite":%1$s,
             "after":[{"nanos":300000000,"stillRunning":false},
                      {"nanos":400000000,"stillRunning":true}]},
            {"type":"hitDeadline","runs":[4],"timeoutNanos":50000000,"label":"book",
             "callSite":%1$s,"count":3},
            {"type":"hiddenFailure","runs":[5],"label":"badRow","callSite":%1$s},
            {"type":"unfinished","runs":[6]},
            {"type":"slowest","runs":[8,7],"overNanos":9000000000,"label":"mirrorOne",
             "callSite":%1$s,"count":1},
            {"type":"failedButAnswered","runs":[9]}
            """
                .formatted(
                    "{\"className\":\"com.acme.Checkout$Inner\",\"methodName\":\"run\",\"line\":12}"));

    var site = CallSite.exact("com.acme.Checkout$Inner", "run", 12);
    assertThat(findings)
        .containsExactly(
            new PluginFinding.FailedSameWay(
                List.of(1L, 2L), "fraud", site, "java.lang.RuntimeException", "declined for ORD-…"),
            new PluginFinding.IgnoredCancel(
                List.of(3L),
                "warehouseB",
                site,
                List.of(
                    new PluginFinding.IgnoredCancel.After(300_000_000L, false),
                    new PluginFinding.IgnoredCancel.After(400_000_000L, true))),
            new PluginFinding.HitDeadline(List.of(4L), 50_000_000L, "book", site, 3),
            new PluginFinding.HiddenFailure(List.of(5L), "badRow", site),
            new PluginFinding.Unfinished(List.of(6L)),
            new PluginFinding.Slowest(List.of(8L, 7L), 9_000_000_000L, "mirrorOne", site, 1),
            new PluginFinding.FailedButAnswered(List.of(9L)));
  }

  /** What a finding cannot name is {@code null}; a zero timeout is not an unknown one. */
  @Test
  void aFindingsNullsStayNull() {
    var findings =
        findings(
            """
            {"type":"failedSameWay","runs":[1],"label":null,"callSite":null,"exceptionType":null,
             "message":null},
            {"type":"hitDeadline","runs":[2],"timeoutNanos":null,"label":null,"callSite":null,
             "count":0},
            {"type":"hitDeadline","runs":[3],"timeoutNanos":0,"label":null,"callSite":null,
             "count":0},
            {"type":"slowest","runs":[4],"overNanos":5,"label":null,"callSite":null,"count":0}
            """);

    assertThat(findings)
        .containsExactly(
            new PluginFinding.FailedSameWay(List.of(1L), null, null, null, null),
            new PluginFinding.HitDeadline(List.of(2L), null, null, null, 0),
            new PluginFinding.HitDeadline(List.of(3L), 0L, null, null, 0),
            new PluginFinding.Slowest(List.of(4L), 5L, null, null, 0));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{\"type\":\"brandNew\",\"runs\":[1]}", "{\"runs\":[1]}"})
  void unknownFindingTypeIsRejected(String finding) {
    assertThatThrownBy(() -> findings(finding))
        .isInstanceOf(JsonParseException.class)
        .hasMessageContaining("Unknown finding type");
  }

  /** Both keys survive the rewrite of a scope that gets the joiner cause (a JSON before #250). */
  @Test
  void kindsSurviveTheJoinerCauseRebuild() {
    var model =
        TraceModelJsonParser.parse(
            """
            {"scopes":[{"scopeId":1,"name":"s","ownerThreadName":"main","ownerThreadId":1,
              "openTime":"2026-01-01T00:00:00Z","closeTime":null,
              "cancelTime":"2026-01-01T00:00:01Z","parent":null,"tasks":[]}],
             "kinds":[{"key":"s","runs":1,"findings":[{"type":"unfinished","runs":[1]}]}],
             "slowCancelNanos":7}
            """);

    assertThat(model.scopes().get(0).cancelCause()).isEqualTo("joiner");
    assertThat(model.kinds()).hasSize(1);
    assertThat(model.kinds().get(0).findings())
        .containsExactly(new PluginFinding.Unfinished(List.of(1L)));
    assertThat(model.slowCancelNanos()).isEqualTo(7L);
  }

  /** 10,000 nested scopes are 10,000 entries of one list, which Gson reads without recursion. */
  @Test
  void aDeepShapeParses() {
    var shape = new StringBuilder("{\"parentScope\":null,\"parentTask\":null,\"tasks\":[]}");
    for (int i = 1; i < 10_000; i++) {
      shape
          .append(",{\"parentScope\":")
          .append(i - 1)
          .append(",\"parentTask\":0,\"key\":\"d\",\"tasks\":[]}");
    }

    var model =
        TraceModelJsonParser.parse("{\"scopes\":[],\"kinds\":[{\"shape\":[" + shape + "]}]}");

    var parsed = model.kinds().get(0).shape();
    assertThat(parsed).hasSize(10_000);
    assertThat(parsed.get(9_999).parentScope()).isEqualTo(9_998);
  }

  /** The findings of a JSON whose one kind has {@code findings}, comma-separated objects. */
  private static List<PluginFinding> findings(String findings) {
    return TraceModelJsonParser.parse(
            "{\"scopes\":[],\"kinds\":[{\"key\":\"k\",\"findings\":[" + findings + "]}]}")
        .kinds()
        .get(0)
        .findings();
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
