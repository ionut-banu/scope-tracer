package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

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
                + "\"scopesWithoutOpen\":0,\"eventsWithoutOpen\":0}}");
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
        .endsWith(
            "],\"missing\":{\"scopesWithoutClose\":2,"
                + "\"tasksWithoutCompletionInOpenScopes\":3,"
                + "\"tasksWithoutCompletionInClosedScopes\":1,\"completionsWithoutFork\":4,"
                + "\"scopesWithoutOpen\":5,\"eventsWithoutOpen\":6}}");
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
                + "\"cancelTime\":null,\"parent\":null,");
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
                + "\"parent\":null,")
        .contains(
            "\"closeTime\":null,\"cancelTime\":\"2024-01-01T10:00:00.010Z\",\"parent\":null,");
  }

  private static TraceModel singleTaskModel(TaskOutcome outcome) {
    var tasks = List.of(new TaskRecord(1, "doWork", "worker", -1L, T1, T2, outcome));
    var scope = new ScopeRecord(1L, "scope", "main", -1L, T0, T2, tasks, null);
    return new TraceModel(List.of(scope));
  }
}
