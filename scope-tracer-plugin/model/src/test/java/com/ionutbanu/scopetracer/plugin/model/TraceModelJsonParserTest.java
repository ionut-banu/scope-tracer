package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.gson.JsonParseException;
import java.time.Instant;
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
