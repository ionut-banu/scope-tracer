package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Stream;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The plugin's half of the JSON contract with the analyzer (#94, spec §3 "Plugin"). The golden
 * files are the analyzer's real {@code TraceModelJson} output for its fixture recordings; the
 * analyzer's {@code TraceModelJsonContractTest} checks them byte for byte in {@code mvn verify},
 * and this test parses the same files, found through the {@value #GOLDEN_DIR_PROPERTY} system
 * property that {@code model/build.gradle.kts} sets to {@code
 * scope-tracer-analyzer/src/test/resources/contract}. One copy only.
 *
 * <p>A key renamed by the analyzer parses silently as {@code null} or {@code 0} (Gson ignores keys
 * it does not know), so the values are asserted field by field against what the golden holds, and
 * every key path in a golden must be one the parser maps or one listed as ignored.
 */
class AnalyzerJsonContractTest {

  static final String GOLDEN_DIR_PROPERTY = "scopetracer.contractGoldens";

  /**
   * Every key path {@link TraceModelJsonParser} maps onto a plugin record. {@code []} marks an
   * array element.
   */
  private static final Set<String> MAPPED_PATHS =
      Set.of(
          "scopes",
          "scopes[].scopeId",
          "scopes[].name",
          "scopes[].ownerThreadName",
          "scopes[].ownerThreadId",
          "scopes[].joiner",
          "scopes[].openTime",
          "scopes[].closeTime",
          "scopes[].cancelTime",
          "scopes[].cancelCause",
          "scopes[].timeoutNanos",
          "scopes[].joinOutcome",
          "scopes[].joinExceptionType",
          "scopes[].joinTimedOut",
          "scopes[].parent",
          "scopes[].parent.parentScopeId",
          "scopes[].parent.scopeName",
          "scopes[].parent.taskId",
          "scopes[].tasks",
          "scopes[].tasks[].taskId",
          "scopes[].tasks[].taskName",
          "scopes[].tasks[].threadName",
          "scopes[].tasks[].threadId",
          "scopes[].tasks[].forkTime",
          "scopes[].tasks[].completionTime",
          "scopes[].tasks[].outcome",
          "scopes[].tasks[].outcome.type",
          "scopes[].tasks[].outcome.exceptionType",
          "scopes[].tasks[].outcome.exceptionMessage",
          "scopes[].tasks[].outcome.stackTrace",
          "scopes[].tasks[].callSite",
          "scopes[].tasks[].callSite.className",
          "scopes[].tasks[].callSite.methodName",
          "scopes[].tasks[].callSite.line",
          "missing",
          "missing.scopesWithoutClose",
          "missing.tasksWithoutCompletionInOpenScopes",
          "missing.tasksWithoutCompletionInClosedScopes",
          "missing.completionsWithoutFork",
          "missing.scopesWithoutOpen",
          "missing.eventsWithoutOpen",
          "repeatedScopes",
          "recordingEnd",
          "repeatedScopes[].key",
          "repeatedScopes[].instances",
          "repeatedScopes[].success",
          "repeatedScopes[].failed",
          "repeatedScopes[].cancelled",
          "repeatedScopes[].incomplete",
          "repeatedScopes[].durationNanos",
          "repeatedScopes[].durationNanos.n",
          "repeatedScopes[].durationNanos.p50",
          "repeatedScopes[].durationNanos.p95",
          "repeatedScopes[].durationNanos.p99",
          "repeatedScopes[].durationNanos.max",
          "repeatedScopes[].withCriticalPath",
          "repeatedScopes[].tasks",
          "repeatedScopes[].tasks[].label",
          "repeatedScopes[].tasks[].runs",
          "repeatedScopes[].tasks[].failed",
          "repeatedScopes[].tasks[].cancelled",
          "repeatedScopes[].tasks[].unfinished",
          "repeatedScopes[].tasks[].durationNanos",
          "repeatedScopes[].tasks[].durationNanos.n",
          "repeatedScopes[].tasks[].durationNanos.p50",
          "repeatedScopes[].tasks[].durationNanos.p95",
          "repeatedScopes[].tasks[].durationNanos.p99",
          "repeatedScopes[].tasks[].durationNanos.max",
          "repeatedScopes[].tasks[].critical",
          "repeatedScopes[].tasks[].callSite",
          "repeatedScopes[].tasks[].callSite.className",
          "repeatedScopes[].tasks[].callSite.methodName",
          "repeatedScopes[].tasks[].callSite.line",
          "kinds",
          "kinds[].key",
          "kinds[].runs",
          "kinds[].verdicts",
          "kinds[].verdicts.succeeded",
          "kinds[].verdicts.failed",
          "kinds[].verdicts.failedWithoutThrowing",
          "kinds[].verdicts.failedThrowUnknown",
          "kinds[].verdicts.timedOut",
          "kinds[].verdicts.cancelled",
          "kinds[].verdicts.cancelledCauseUnknown",
          "kinds[].verdicts.unfinished",
          "kinds[].durationNanos",
          "kinds[].durationNanos.n",
          "kinds[].durationNanos.p50",
          "kinds[].durationNanos.p95",
          "kinds[].durationNanos.p99",
          "kinds[].durationNanos.max",
          "kinds[].endedBy",
          "kinds[].endedBy.setter",
          "kinds[].endedBy.deadline",
          "kinds[].endedBy.failure",
          "kinds[].endedBy.owner",
          "kinds[].endedBy.unattributed",
          "kinds[].endedBy.unfinished",
          "kinds[].setters",
          "kinds[].setters[].label",
          "kinds[].setters[].callSite",
          "kinds[].setters[].callSite.className",
          "kinds[].setters[].callSite.methodName",
          "kinds[].setters[].callSite.line",
          "kinds[].setters[].count",
          "kinds[].setters[].of",
          "kinds[].deepestSetters",
          "kinds[].deepestSetters[].label",
          "kinds[].deepestSetters[].callSite",
          "kinds[].deepestSetters[].callSite.className",
          "kinds[].deepestSetters[].callSite.methodName",
          "kinds[].deepestSetters[].callSite.line",
          "kinds[].deepestSetters[].count",
          "kinds[].deepestSetters[].of",
          "kinds[].shape",
          "kinds[].shape[].parentScope",
          "kinds[].shape[].parentTask",
          "kinds[].shape[].key",
          "kinds[].shape[].joiner",
          "kinds[].shape[].instances",
          "kinds[].shape[].p50Nanos",
          "kinds[].shape[].threw",
          "kinds[].shape[].ownerCancelled",
          "kinds[].shape[].tasks",
          "kinds[].shape[].tasks[].label",
          "kinds[].shape[].tasks[].callSite",
          "kinds[].shape[].tasks[].callSite.className",
          "kinds[].shape[].tasks[].callSite.methodName",
          "kinds[].shape[].tasks[].callSite.line",
          "kinds[].shape[].tasks[].runs",
          "kinds[].shape[].tasks[].p50Nanos",
          "kinds[].shape[].tasks[].rootCauses",
          "kinds[].shape[].tasks[].cancelled",
          "kinds[].shape[].tasks[].setter",
          "kinds[].shape[].tasks[].setterEligible",
          "kinds[].shape[].tasks[].stuck",
          "kinds[].findings",
          "kinds[].findings[].type",
          "kinds[].findings[].runs",
          "kinds[].findings[].label",
          "kinds[].findings[].callSite",
          "kinds[].findings[].callSite.className",
          "kinds[].findings[].callSite.methodName",
          "kinds[].findings[].callSite.line",
          "kinds[].findings[].exceptionType",
          "kinds[].findings[].message",
          "kinds[].findings[].after",
          "kinds[].findings[].after[].nanos",
          "kinds[].findings[].after[].stillRunning",
          "kinds[].findings[].timeoutNanos",
          "kinds[].findings[].count",
          "kinds[].findings[].overNanos",
          "slowCancelNanos");

  /**
   * Key paths the plugin deliberately does not read, each with the reason. A new analyzer key goes
   * either into the parser and {@link #MAPPED_PATHS}, or here.
   */
  private static final Map<String, String> IGNORED_PATHS = Map.of();

  /** The JSON types a value can have. */
  private enum Json {
    STRING,
    NUMBER,
    BOOLEAN,
    OBJECT,
    ARRAY,
    NULL
  }

  private static final Set<Json> STRING = EnumSet.of(Json.STRING);
  private static final Set<Json> NUMBER = EnumSet.of(Json.NUMBER);
  private static final Set<Json> NUMBER_OR_NULL = EnumSet.of(Json.NUMBER, Json.NULL);
  private static final Set<Json> STRING_OR_NULL = EnumSet.of(Json.STRING, Json.NULL);
  private static final Set<Json> BOOLEAN_OR_NULL = EnumSet.of(Json.BOOLEAN, Json.NULL);
  private static final Set<Json> OBJECT_OR_NULL = EnumSet.of(Json.OBJECT, Json.NULL);

  /**
   * The JSON type each mapped path may have. Gson converts a string {@code "12"} to the number 12
   * and the number 3 to the string {@code "3"} without a word, so a field that changes type would
   * pass the value tests; this table is what catches it. A path in {@link #MAPPED_PATHS} with no
   * entry fails the type check, as an unmapped path fails the key check.
   */
  private static final Map<String, Set<Json>> EXPECTED_TYPES =
      Map.ofEntries(
          Map.entry("scopes", EnumSet.of(Json.ARRAY)),
          Map.entry("scopes[].scopeId", NUMBER),
          Map.entry("scopes[].name", STRING),
          Map.entry("scopes[].ownerThreadName", STRING),
          Map.entry("scopes[].ownerThreadId", NUMBER),
          Map.entry("scopes[].joiner", STRING_OR_NULL),
          Map.entry("scopes[].openTime", STRING),
          Map.entry("scopes[].closeTime", STRING_OR_NULL),
          Map.entry("scopes[].cancelTime", STRING_OR_NULL),
          Map.entry("scopes[].cancelCause", STRING_OR_NULL),
          Map.entry("scopes[].timeoutNanos", NUMBER_OR_NULL),
          Map.entry("scopes[].joinOutcome", STRING_OR_NULL),
          Map.entry("scopes[].joinExceptionType", STRING_OR_NULL),
          Map.entry("scopes[].joinTimedOut", BOOLEAN_OR_NULL),
          Map.entry("scopes[].parent", OBJECT_OR_NULL),
          Map.entry("scopes[].parent.parentScopeId", NUMBER),
          Map.entry("scopes[].parent.scopeName", STRING),
          Map.entry("scopes[].parent.taskId", NUMBER),
          Map.entry("scopes[].tasks", EnumSet.of(Json.ARRAY)),
          Map.entry("scopes[].tasks[].taskId", NUMBER_OR_NULL),
          Map.entry("scopes[].tasks[].taskName", STRING),
          Map.entry("scopes[].tasks[].threadName", STRING_OR_NULL),
          Map.entry("scopes[].tasks[].threadId", NUMBER),
          Map.entry("scopes[].tasks[].forkTime", STRING),
          Map.entry("scopes[].tasks[].completionTime", STRING_OR_NULL),
          Map.entry("scopes[].tasks[].outcome", OBJECT_OR_NULL),
          Map.entry("scopes[].tasks[].outcome.type", STRING),
          Map.entry("scopes[].tasks[].outcome.exceptionType", STRING_OR_NULL),
          Map.entry("scopes[].tasks[].outcome.exceptionMessage", STRING_OR_NULL),
          Map.entry("scopes[].tasks[].outcome.stackTrace", STRING_OR_NULL),
          Map.entry("scopes[].tasks[].callSite", OBJECT_OR_NULL),
          Map.entry("scopes[].tasks[].callSite.className", STRING),
          Map.entry("scopes[].tasks[].callSite.methodName", STRING_OR_NULL),
          Map.entry("scopes[].tasks[].callSite.line", NUMBER_OR_NULL),
          Map.entry("missing", EnumSet.of(Json.OBJECT)),
          Map.entry("missing.scopesWithoutClose", NUMBER),
          Map.entry("missing.tasksWithoutCompletionInOpenScopes", NUMBER),
          Map.entry("missing.tasksWithoutCompletionInClosedScopes", NUMBER),
          Map.entry("missing.completionsWithoutFork", NUMBER),
          Map.entry("missing.scopesWithoutOpen", NUMBER),
          Map.entry("missing.eventsWithoutOpen", NUMBER),
          Map.entry("repeatedScopes", EnumSet.of(Json.ARRAY)),
          Map.entry("recordingEnd", STRING_OR_NULL),
          Map.entry("repeatedScopes[].key", STRING),
          Map.entry("repeatedScopes[].instances", NUMBER),
          Map.entry("repeatedScopes[].success", NUMBER),
          Map.entry("repeatedScopes[].failed", NUMBER),
          Map.entry("repeatedScopes[].cancelled", NUMBER),
          Map.entry("repeatedScopes[].incomplete", NUMBER),
          Map.entry("repeatedScopes[].durationNanos", EnumSet.of(Json.OBJECT)),
          Map.entry("repeatedScopes[].durationNanos.n", NUMBER),
          Map.entry("repeatedScopes[].durationNanos.p50", NUMBER_OR_NULL),
          Map.entry("repeatedScopes[].durationNanos.p95", NUMBER_OR_NULL),
          Map.entry("repeatedScopes[].durationNanos.p99", NUMBER_OR_NULL),
          Map.entry("repeatedScopes[].durationNanos.max", NUMBER_OR_NULL),
          Map.entry("repeatedScopes[].withCriticalPath", NUMBER),
          Map.entry("repeatedScopes[].tasks", EnumSet.of(Json.ARRAY)),
          Map.entry("repeatedScopes[].tasks[].label", STRING),
          Map.entry("repeatedScopes[].tasks[].runs", NUMBER),
          Map.entry("repeatedScopes[].tasks[].failed", NUMBER),
          Map.entry("repeatedScopes[].tasks[].cancelled", NUMBER),
          Map.entry("repeatedScopes[].tasks[].unfinished", NUMBER),
          Map.entry("repeatedScopes[].tasks[].durationNanos", EnumSet.of(Json.OBJECT)),
          Map.entry("repeatedScopes[].tasks[].durationNanos.n", NUMBER),
          Map.entry("repeatedScopes[].tasks[].durationNanos.p50", NUMBER_OR_NULL),
          Map.entry("repeatedScopes[].tasks[].durationNanos.p95", NUMBER_OR_NULL),
          Map.entry("repeatedScopes[].tasks[].durationNanos.p99", NUMBER_OR_NULL),
          Map.entry("repeatedScopes[].tasks[].durationNanos.max", NUMBER_OR_NULL),
          Map.entry("repeatedScopes[].tasks[].critical", NUMBER),
          Map.entry("repeatedScopes[].tasks[].callSite", OBJECT_OR_NULL),
          Map.entry("repeatedScopes[].tasks[].callSite.className", STRING),
          Map.entry("repeatedScopes[].tasks[].callSite.methodName", STRING_OR_NULL),
          Map.entry("repeatedScopes[].tasks[].callSite.line", NUMBER_OR_NULL),
          Map.entry("kinds", EnumSet.of(Json.ARRAY)),
          Map.entry("kinds[].key", STRING),
          Map.entry("kinds[].runs", NUMBER),
          Map.entry("kinds[].verdicts", EnumSet.of(Json.OBJECT)),
          Map.entry("kinds[].verdicts.succeeded", NUMBER),
          Map.entry("kinds[].verdicts.failed", NUMBER),
          Map.entry("kinds[].verdicts.failedWithoutThrowing", NUMBER),
          Map.entry("kinds[].verdicts.failedThrowUnknown", NUMBER),
          Map.entry("kinds[].verdicts.timedOut", NUMBER),
          Map.entry("kinds[].verdicts.cancelled", NUMBER),
          Map.entry("kinds[].verdicts.cancelledCauseUnknown", NUMBER),
          Map.entry("kinds[].verdicts.unfinished", NUMBER),
          Map.entry("kinds[].durationNanos", EnumSet.of(Json.OBJECT)),
          Map.entry("kinds[].durationNanos.n", NUMBER),
          Map.entry("kinds[].durationNanos.p50", NUMBER_OR_NULL),
          Map.entry("kinds[].durationNanos.p95", NUMBER_OR_NULL),
          Map.entry("kinds[].durationNanos.p99", NUMBER_OR_NULL),
          Map.entry("kinds[].durationNanos.max", NUMBER_OR_NULL),
          Map.entry("kinds[].endedBy", EnumSet.of(Json.OBJECT)),
          Map.entry("kinds[].endedBy.setter", NUMBER),
          Map.entry("kinds[].endedBy.deadline", NUMBER),
          Map.entry("kinds[].endedBy.failure", NUMBER),
          Map.entry("kinds[].endedBy.owner", NUMBER),
          Map.entry("kinds[].endedBy.unattributed", NUMBER),
          Map.entry("kinds[].endedBy.unfinished", NUMBER),
          Map.entry("kinds[].setters", EnumSet.of(Json.ARRAY)),
          Map.entry("kinds[].setters[].label", STRING),
          Map.entry("kinds[].setters[].callSite", OBJECT_OR_NULL),
          Map.entry("kinds[].setters[].callSite.className", STRING),
          Map.entry("kinds[].setters[].callSite.methodName", STRING_OR_NULL),
          Map.entry("kinds[].setters[].callSite.line", NUMBER_OR_NULL),
          Map.entry("kinds[].setters[].count", NUMBER),
          Map.entry("kinds[].setters[].of", NUMBER),
          Map.entry("kinds[].deepestSetters", EnumSet.of(Json.ARRAY)),
          Map.entry("kinds[].deepestSetters[].label", STRING),
          Map.entry("kinds[].deepestSetters[].callSite", OBJECT_OR_NULL),
          Map.entry("kinds[].deepestSetters[].callSite.className", STRING),
          Map.entry("kinds[].deepestSetters[].callSite.methodName", STRING_OR_NULL),
          Map.entry("kinds[].deepestSetters[].callSite.line", NUMBER_OR_NULL),
          Map.entry("kinds[].deepestSetters[].count", NUMBER),
          Map.entry("kinds[].deepestSetters[].of", NUMBER),
          Map.entry("kinds[].shape", EnumSet.of(Json.ARRAY)),
          Map.entry("kinds[].shape[].parentScope", NUMBER_OR_NULL),
          Map.entry("kinds[].shape[].parentTask", NUMBER_OR_NULL),
          Map.entry("kinds[].shape[].key", STRING),
          Map.entry("kinds[].shape[].joiner", STRING_OR_NULL),
          Map.entry("kinds[].shape[].instances", NUMBER),
          Map.entry("kinds[].shape[].p50Nanos", NUMBER_OR_NULL),
          Map.entry("kinds[].shape[].threw", NUMBER),
          Map.entry("kinds[].shape[].ownerCancelled", NUMBER),
          Map.entry("kinds[].shape[].tasks", EnumSet.of(Json.ARRAY)),
          Map.entry("kinds[].shape[].tasks[].label", STRING),
          Map.entry("kinds[].shape[].tasks[].callSite", OBJECT_OR_NULL),
          Map.entry("kinds[].shape[].tasks[].callSite.className", STRING),
          Map.entry("kinds[].shape[].tasks[].callSite.methodName", STRING_OR_NULL),
          Map.entry("kinds[].shape[].tasks[].callSite.line", NUMBER_OR_NULL),
          Map.entry("kinds[].shape[].tasks[].runs", NUMBER),
          Map.entry("kinds[].shape[].tasks[].p50Nanos", NUMBER_OR_NULL),
          Map.entry("kinds[].shape[].tasks[].rootCauses", NUMBER),
          Map.entry("kinds[].shape[].tasks[].cancelled", NUMBER),
          Map.entry("kinds[].shape[].tasks[].setter", NUMBER),
          Map.entry("kinds[].shape[].tasks[].setterEligible", NUMBER),
          Map.entry("kinds[].shape[].tasks[].stuck", NUMBER),
          Map.entry("kinds[].findings", EnumSet.of(Json.ARRAY)),
          Map.entry("kinds[].findings[].type", STRING),
          Map.entry("kinds[].findings[].runs", EnumSet.of(Json.ARRAY)),
          Map.entry("kinds[].findings[].label", STRING_OR_NULL),
          Map.entry("kinds[].findings[].callSite", OBJECT_OR_NULL),
          Map.entry("kinds[].findings[].callSite.className", STRING),
          Map.entry("kinds[].findings[].callSite.methodName", STRING_OR_NULL),
          Map.entry("kinds[].findings[].callSite.line", NUMBER_OR_NULL),
          Map.entry("kinds[].findings[].exceptionType", STRING_OR_NULL),
          Map.entry("kinds[].findings[].message", STRING_OR_NULL),
          Map.entry("kinds[].findings[].after", EnumSet.of(Json.ARRAY)),
          Map.entry("kinds[].findings[].after[].nanos", NUMBER),
          Map.entry("kinds[].findings[].after[].stillRunning", EnumSet.of(Json.BOOLEAN)),
          Map.entry("kinds[].findings[].timeoutNanos", NUMBER_OR_NULL),
          Map.entry("kinds[].findings[].count", NUMBER),
          Map.entry("kinds[].findings[].overNanos", NUMBER),
          Map.entry("slowCancelNanos", NUMBER));

  /** The {@code missing} object of a recording with nothing missing: six zeros. */
  private static final PluginMissingEvents NOTHING_MISSING =
      new PluginMissingEvents(0, 0, 0, 0, 0, 0);

  /** The {@code repeatedScopes} of a recording with no scope key twice: an empty list (#263). */
  private static final List<PluginRepeatedScope> NO_GROUPS = List.of();

  /** The {@code slowCancelNanos} of every golden: the analyzer's default, 100 ms (#393). */
  private static final Long DEFAULT_SLOW_CANCEL = 100_000_000L;

  /**
   * The goldens that have a value test in this class: {@code v0.1.0}, {@code v0.2.0}, {@code
   * v0.6.0}, {@code v0.7.0-cancelled}, {@code v0.7.0-repeated}, {@code v0.7.0-joiners}, {@code
   * v0.7.0-cancel-cause}, {@code v0.8.0-findings}, {@code v0.8.0-join-outcome}. A golden in the
   * directory that is not listed fails {@link #everyGoldenHasAValueTest}.
   */
  private static final Set<String> GOLDENS_WITH_A_VALUE_TEST =
      Set.of(
          "v0.1.0-nested-failed-cancelled",
          "v0.2.0-nested-and-failed",
          "v0.6.0-contract",
          "v0.7.0-cancelled",
          "v0.7.0-repeated",
          "v0.7.0-joiners",
          "v0.7.0-cancel-cause",
          "v0.8.0-findings",
          "v0.8.0-join-outcome");

  @Test
  void v010GoldenParsesToItsValues() throws IOException {
    var model = parse("v0.1.0-nested-failed-cancelled");

    var expected =
        new PluginTraceModel(
            List.of(
                new PluginScopeRecord(
                    1L,
                    "v010-outer",
                    "main",
                    3L,
                    Instant.parse("2026-11-13T06:22:08.061760541Z"),
                    Instant.parse("2026-11-13T06:22:08.066060291Z"),
                    null,
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "inner-runner",
                            "Thread-0",
                            34L,
                            Instant.parse("2026-11-13T06:22:08.062903916Z"),
                            Instant.parse("2026-11-13T06:22:08.066020708Z"),
                            new PluginTaskOutcome.Success(),
                            null))),
                new PluginScopeRecord(
                    2L,
                    "v010-inner",
                    "Thread-0",
                    34L,
                    Instant.parse("2026-11-13T06:22:08.063809750Z"),
                    Instant.parse("2026-11-13T06:22:08.065998Z"),
                    new PluginParentRef(1L, "v010-outer", 1L),
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "ok",
                            "Thread-1",
                            35L,
                            Instant.parse("2026-11-13T06:22:08.063922875Z"),
                            Instant.parse("2026-11-13T06:22:08.064990583Z"),
                            new PluginTaskOutcome.Success(),
                            null))),
                new PluginScopeRecord(
                    3L,
                    "v010-failing",
                    "main",
                    3L,
                    Instant.parse("2026-11-13T06:22:08.066170708Z"),
                    Instant.parse("2026-11-13T06:22:08.069614083Z"),
                    null,
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "slow",
                            "Thread-2",
                            36L,
                            Instant.parse("2026-11-13T06:22:08.066334166Z"),
                            Instant.parse("2026-11-13T06:22:08.069573375Z"),
                            new PluginTaskOutcome.Cancelled(),
                            null),
                        new PluginTaskRecord(
                            2L,
                            "boom",
                            "Thread-3",
                            37L,
                            Instant.parse("2026-11-13T06:22:08.066485958Z"),
                            Instant.parse("2026-11-13T06:22:08.068230541Z"),
                            new PluginTaskOutcome.Failed(
                                "java.lang.IllegalStateException",
                                "v0.1.0 failure",
                                "java.lang.IllegalStateException: v0.1.0 failure\n"
                                    + "\tat Record010.lambda$main$3(Record010.java:40)\n"
                                    + "\tat com.ionutbanu.scopetracer.core.TracedScope"
                                    + ".lambda$fork$0(TracedScope.java:267)\n"
                                    + "\tat java.base/java.util.concurrent.StructuredTaskScopeImpl"
                                    + "$SubtaskImpl.run(StructuredTaskScopeImpl.java:350)\n"
                                    + "\tat java.base/java.lang.Thread.run(Thread.java:1516)\n"),
                            null)))),
            NOTHING_MISSING,
            NO_GROUPS,
            null,
            List.of(
                new PluginKind(
                    "v010-failing",
                    1,
                    verdicts(Map.of("failedThrowUnknown", 1)),
                    new PluginPercentiles(1, 3443375L, null, null, 3443375L),
                    endedBy(Map.of("failure", 1)),
                    List.of(),
                    List.of(),
                    List.of(
                        new PluginShapeScope(
                            null,
                            null,
                            "v010-failing",
                            null,
                            1,
                            3443375L,
                            0,
                            0,
                            List.of(
                                new PluginShapeTask("slow", null, 1, null, 0, 1, 0, 0, 0),
                                new PluginShapeTask("boom", null, 1, null, 1, 0, 0, 0, 0)))),
                    List.of(
                        new PluginFinding.FailedSameWay(
                            List.of(3L),
                            "boom",
                            null,
                            "java.lang.IllegalStateException",
                            "v0.1.0 failure"))),
                new PluginKind(
                    "v010-outer",
                    1,
                    verdicts(Map.of("succeeded", 1)),
                    new PluginPercentiles(1, 4299750L, null, null, 4299750L),
                    endedBy(Map.of("setter", 1)),
                    List.of(new PluginShare("inner-runner", null, 1, 1)),
                    List.of(new PluginShare("ok", null, 1, 1)),
                    List.of(
                        new PluginShapeScope(
                            null,
                            null,
                            "v010-outer",
                            null,
                            1,
                            4299750L,
                            0,
                            0,
                            List.of(
                                new PluginShapeTask(
                                    "inner-runner", null, 1, 3116792L, 0, 0, 1, 1, 0))),
                        new PluginShapeScope(
                            0,
                            0,
                            "v010-inner",
                            null,
                            1,
                            2188250L,
                            0,
                            0,
                            List.of(new PluginShapeTask("ok", null, 1, 1067708L, 0, 0, 1, 1, 0)))),
                    List.of())),
            DEFAULT_SLOW_CANCEL);

    assertSameModel(model, expected, Instant.parse("2026-11-13T06:22:08.069614083Z"));
  }

  @Test
  void v020GoldenParsesToItsValues() throws IOException {
    var model = parse("v0.2.0-nested-and-failed");

    var expected =
        new PluginTraceModel(
            List.of(
                new PluginScopeRecord(
                    1L,
                    "legacy-outer",
                    "main",
                    3L,
                    Instant.parse("2026-11-08T10:15:20.517371209Z"),
                    Instant.parse("2026-11-08T10:15:20.521800917Z"),
                    null,
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "inner-runner",
                            "Thread-0",
                            34L,
                            Instant.parse("2026-11-08T10:15:20.518561625Z"),
                            Instant.parse("2026-11-08T10:15:20.521708792Z"),
                            new PluginTaskOutcome.Success(),
                            null))),
                new PluginScopeRecord(
                    2L,
                    "legacy-inner",
                    "Thread-0",
                    34L,
                    Instant.parse("2026-11-08T10:15:20.519401125Z"),
                    Instant.parse("2026-11-08T10:15:20.521685334Z"),
                    new PluginParentRef(1L, "legacy-outer", 1L),
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "ok",
                            "Thread-1",
                            35L,
                            Instant.parse("2026-11-08T10:15:20.519618334Z"),
                            Instant.parse("2026-11-08T10:15:20.520695459Z"),
                            new PluginTaskOutcome.Success(),
                            null))),
                new PluginScopeRecord(
                    3L,
                    "legacy-failing",
                    "main",
                    3L,
                    Instant.parse("2026-11-08T10:15:20.521837542Z"),
                    Instant.parse("2026-11-08T10:15:20.524468375Z"),
                    null,
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "boom",
                            "Thread-2",
                            36L,
                            Instant.parse("2026-11-08T10:15:20.522003250Z"),
                            Instant.parse("2026-11-08T10:15:20.524035250Z"),
                            new PluginTaskOutcome.Failed(
                                "java.lang.IllegalStateException",
                                "boom",
                                "java.lang.IllegalStateException: boom\n"
                                    + "\tat Gen020.lambda$main$2(Gen020.java:22)\n"
                                    + "\tat com.ionutbanu.scopetracer.core.TracedScope"
                                    + ".lambda$fork$0(TracedScope.java:267)\n"
                                    + "\tat java.base/java.util.concurrent.StructuredTaskScopeImpl"
                                    + "$SubtaskImpl.run(StructuredTaskScopeImpl.java:350)\n"
                                    + "\tat java.base/java.lang.Thread.run(Thread.java:1516)\n"),
                            null)))),
            NOTHING_MISSING,
            NO_GROUPS,
            null,
            List.of(
                new PluginKind(
                    "legacy-failing",
                    1,
                    verdicts(Map.of("failedThrowUnknown", 1)),
                    new PluginPercentiles(1, 2630833L, null, null, 2630833L),
                    endedBy(Map.of("failure", 1)),
                    List.of(),
                    List.of(),
                    List.of(
                        new PluginShapeScope(
                            null,
                            null,
                            "legacy-failing",
                            null,
                            1,
                            2630833L,
                            0,
                            0,
                            List.of(new PluginShapeTask("boom", null, 1, null, 1, 0, 0, 0, 0)))),
                    List.of(
                        new PluginFinding.FailedSameWay(
                            List.of(3L), "boom", null, "java.lang.IllegalStateException", "boom"))),
                new PluginKind(
                    "legacy-outer",
                    1,
                    verdicts(Map.of("succeeded", 1)),
                    new PluginPercentiles(1, 4429708L, null, null, 4429708L),
                    endedBy(Map.of("setter", 1)),
                    List.of(new PluginShare("inner-runner", null, 1, 1)),
                    List.of(new PluginShare("ok", null, 1, 1)),
                    List.of(
                        new PluginShapeScope(
                            null,
                            null,
                            "legacy-outer",
                            null,
                            1,
                            4429708L,
                            0,
                            0,
                            List.of(
                                new PluginShapeTask(
                                    "inner-runner", null, 1, 3147167L, 0, 0, 1, 1, 0))),
                        new PluginShapeScope(
                            0,
                            0,
                            "legacy-inner",
                            null,
                            1,
                            2284209L,
                            0,
                            0,
                            List.of(new PluginShapeTask("ok", null, 1, 1077125L, 0, 0, 1, 1, 0)))),
                    List.of())),
            DEFAULT_SLOW_CANCEL);

    assertSameModel(model, expected, Instant.parse("2026-11-08T10:15:20.524468375Z"));
  }

  /**
   * The fixture made by tag v0.6.0 with the agent; the program is {@code
   * recordings/v0.6.0-contract.java.txt} in the analyzer's test resources, and the call-site lines
   * are that file's.
   */
  @Test
  void v060GoldenParsesToItsValues() throws IOException {
    var model = parse("v0.6.0-contract");

    String fixture = "com.acme.contract.ContractFixture";
    var expected =
        new PluginTraceModel(
            List.of(
                new PluginScopeRecord(
                    1L,
                    "contract-root",
                    "main",
                    3L,
                    Instant.parse("2026-11-24T08:56:02.867539625Z"),
                    Instant.parse("2026-11-24T08:56:02.881623625Z"),
                    null,
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "ContractFixture#forkProfile:12",
                            "",
                            38L,
                            Instant.parse("2026-11-24T08:56:02.872770125Z"),
                            Instant.parse("2026-11-24T08:56:02.877176875Z"),
                            new PluginTaskOutcome.Success(),
                            CallSite.exact(fixture + "$Forks", "forkProfile", 12)),
                        new PluginTaskRecord(
                            2L,
                            "Inventory",
                            "",
                            40L,
                            Instant.parse("2026-11-24T08:56:02.877020Z"),
                            Instant.parse("2026-11-24T08:56:02.877287584Z"),
                            new PluginTaskOutcome.Success(),
                            CallSite.exact(fixture + "$Inventory", null, null)),
                        new PluginTaskRecord(
                            3L,
                            "ContractFixture#main:29",
                            "",
                            42L,
                            Instant.parse("2026-11-24T08:56:02.877952792Z"),
                            Instant.parse("2026-11-24T08:56:02.881507875Z"),
                            new PluginTaskOutcome.Success(),
                            CallSite.exact(fixture, "main", 29)))),
                new PluginScopeRecord(
                    2L,
                    "contract-child",
                    "",
                    42L,
                    Instant.parse("2026-11-24T08:56:02.878468417Z"),
                    Instant.parse("2026-11-24T08:56:02.881496167Z"),
                    new PluginParentRef(1L, "contract-root", 3L),
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "ContractFixture#main:32",
                            "",
                            43L,
                            Instant.parse("2026-11-24T08:56:02.878853042Z"),
                            Instant.parse("2026-11-24T08:56:02.881418667Z"),
                            new PluginTaskOutcome.Success(),
                            CallSite.exact(fixture, "main", 32)))),
                new PluginScopeRecord(
                    3L,
                    "contract-grandchild",
                    "",
                    43L,
                    Instant.parse("2026-11-24T08:56:02.879216667Z"),
                    Instant.parse("2026-11-24T08:56:02.881386084Z"),
                    new PluginParentRef(2L, "contract-child", 1L),
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "ContractFixture#main:36",
                            "",
                            44L,
                            Instant.parse("2026-11-24T08:56:02.879471084Z"),
                            Instant.parse("2026-11-24T08:56:02.879547625Z"),
                            new PluginTaskOutcome.Success(),
                            CallSite.exact(fixture, "main", 36)))),
                new PluginScopeRecord(
                    4L,
                    "contract-failing",
                    "main",
                    3L,
                    Instant.parse("2026-11-24T08:56:02.882105792Z"),
                    Instant.parse("2026-11-24T08:56:02.887363167Z"),
                    null,
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "ContractFixture#main:51",
                            "",
                            45L,
                            Instant.parse("2026-11-24T08:56:02.882418084Z"),
                            Instant.parse("2026-11-24T08:56:02.886506667Z"),
                            new PluginTaskOutcome.Cancelled(),
                            CallSite.exact(fixture, "main", 51)),
                        new PluginTaskRecord(
                            2L,
                            "ContractFixture#main:56",
                            "",
                            46L,
                            Instant.parse("2026-11-24T08:56:02.882668750Z"),
                            Instant.parse("2026-11-24T08:56:02.884684167Z"),
                            new PluginTaskOutcome.Failed(
                                "java.lang.IllegalStateException",
                                "contract failure",
                                "java.lang.IllegalStateException: contract failure\n"
                                    + "\tat com.acme.contract.ContractFixture"
                                    + ".lambda$main$8(ContractFixture.java:58)\n"
                                    + "\tat com.ionutbanu.scopetracer.agent.TracingCallable"
                                    + ".call(TracingCallable.java:50)\n"
                                    + "\tat java.base/java.util.concurrent.StructuredTaskScopeImpl"
                                    + "$SubtaskImpl.run(StructuredTaskScopeImpl.java:345)\n"
                                    + "\tat java.base/java.lang.VirtualThread"
                                    + ".run(VirtualThread.java:470)\n"),
                            CallSite.exact(fixture, "main", 56)))),
                new PluginScopeRecord(
                    5L,
                    "quote\" back\\slash /path\nnext-line ünïcødé €",
                    "main",
                    3L,
                    Instant.parse("2026-11-24T08:56:02.887876584Z"),
                    Instant.parse("2026-11-24T08:56:02.888552500Z"),
                    null,
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "ContractFixture#main:68",
                            "",
                            47L,
                            Instant.parse("2026-11-24T08:56:02.888314875Z"),
                            Instant.parse("2026-11-24T08:56:02.888456167Z"),
                            new PluginTaskOutcome.Success(),
                            CallSite.exact(fixture, "main", 68)))),
                // Dumped while open: no close, and the running task has no completion and no
                // outcome. A task's thread comes from its completion only, so its thread is
                // unknown: name null, id -1 (#203).
                new PluginScopeRecord(
                    6L,
                    "contract-open",
                    "contract-open-owner",
                    48L,
                    Instant.parse("2026-11-24T08:56:02.890810542Z"),
                    null,
                    null,
                    List.of(
                        new PluginTaskRecord(
                            1L,
                            "ContractFixture#main:76",
                            null,
                            -1L,
                            Instant.parse("2026-11-24T08:56:02.890995584Z"),
                            null,
                            null,
                            CallSite.exact(fixture, "main", 76))))),
            // contract-open had not finished: one scope with no close, one task with no
            // completion; nothing is missing.
            new PluginMissingEvents(1, 1, 0, 0, 0, 0),
            NO_GROUPS,
            null,
            List.of(
                new PluginKind(
                    "contract-failing",
                    1,
                    verdicts(Map.of("failedThrowUnknown", 1)),
                    new PluginPercentiles(1, 5257375L, null, null, 5257375L),
                    endedBy(Map.of("failure", 1)),
                    List.of(),
                    List.of(),
                    List.of(
                        new PluginShapeScope(
                            null,
                            null,
                            "contract-failing",
                            null,
                            1,
                            5257375L,
                            0,
                            0,
                            List.of(
                                new PluginShapeTask(
                                    "ContractFixture#main:51",
                                    CallSite.exact(fixture, "main", 51),
                                    1,
                                    null,
                                    0,
                                    1,
                                    0,
                                    0,
                                    0),
                                new PluginShapeTask(
                                    "ContractFixture#main:56",
                                    CallSite.exact(fixture, "main", 56),
                                    1,
                                    null,
                                    1,
                                    0,
                                    0,
                                    0,
                                    0)))),
                    List.of(
                        new PluginFinding.FailedSameWay(
                            List.of(4L),
                            "ContractFixture#main:56",
                            CallSite.exact(fixture, "main", 56),
                            "java.lang.IllegalStateException",
                            "contract failure"))),
                new PluginKind(
                    "contract-open",
                    1,
                    verdicts(Map.of("unfinished", 1)),
                    new PluginPercentiles(0, null, null, null, null),
                    endedBy(Map.of("unfinished", 1)),
                    List.of(),
                    List.of(),
                    List.of(
                        new PluginShapeScope(
                            null,
                            null,
                            "contract-open",
                            null,
                            1,
                            null,
                            0,
                            0,
                            List.of(
                                new PluginShapeTask(
                                    "ContractFixture#main:76",
                                    CallSite.exact(fixture, "main", 76),
                                    1,
                                    null,
                                    0,
                                    0,
                                    0,
                                    0,
                                    0)))),
                    List.of(new PluginFinding.Unfinished(List.of(6L)))),
                new PluginKind(
                    "contract-root",
                    1,
                    verdicts(Map.of("succeeded", 1)),
                    new PluginPercentiles(1, 14084000L, null, null, 14084000L),
                    endedBy(Map.of("setter", 1)),
                    List.of(
                        new PluginShare(
                            "ContractFixture#main:29", CallSite.exact(fixture, "main", 29), 1, 1)),
                    List.of(
                        new PluginShare(
                            "ContractFixture#main:36", CallSite.exact(fixture, "main", 36), 1, 1)),
                    List.of(
                        new PluginShapeScope(
                            null,
                            null,
                            "contract-root",
                            null,
                            1,
                            14084000L,
                            0,
                            0,
                            List.of(
                                new PluginShapeTask(
                                    "ContractFixture#forkProfile:12",
                                    CallSite.exact(fixture + "$Forks", "forkProfile", 12),
                                    1,
                                    4406750L,
                                    0,
                                    0,
                                    0,
                                    1,
                                    0),
                                new PluginShapeTask(
                                    "Inventory",
                                    CallSite.exact(fixture + "$Inventory", null, null),
                                    1,
                                    267584L,
                                    0,
                                    0,
                                    0,
                                    1,
                                    0),
                                new PluginShapeTask(
                                    "ContractFixture#main:29",
                                    CallSite.exact(fixture, "main", 29),
                                    1,
                                    3555083L,
                                    0,
                                    0,
                                    1,
                                    1,
                                    0))),
                        new PluginShapeScope(
                            0,
                            2,
                            "contract-child",
                            null,
                            1,
                            3027750L,
                            0,
                            0,
                            List.of(
                                new PluginShapeTask(
                                    "ContractFixture#main:32",
                                    CallSite.exact(fixture, "main", 32),
                                    1,
                                    2565625L,
                                    0,
                                    0,
                                    1,
                                    1,
                                    0))),
                        new PluginShapeScope(
                            1,
                            0,
                            "contract-grandchild",
                            null,
                            1,
                            2169417L,
                            0,
                            0,
                            List.of(
                                new PluginShapeTask(
                                    "ContractFixture#main:36",
                                    CallSite.exact(fixture, "main", 36),
                                    1,
                                    76541L,
                                    0,
                                    0,
                                    1,
                                    1,
                                    0)))),
                    List.of()),
                new PluginKind(
                    "quote\" back\\slash /path\nnext-line ünïcødé €",
                    1,
                    verdicts(Map.of("succeeded", 1)),
                    new PluginPercentiles(1, 675916L, null, null, 675916L),
                    endedBy(Map.of("setter", 1)),
                    List.of(
                        new PluginShare(
                            "ContractFixture#main:68", CallSite.exact(fixture, "main", 68), 1, 1)),
                    List.of(
                        new PluginShare(
                            "ContractFixture#main:68", CallSite.exact(fixture, "main", 68), 1, 1)),
                    List.of(
                        new PluginShapeScope(
                            null,
                            null,
                            "quote\" back\\slash /path\nnext-line ünïcødé €",
                            null,
                            1,
                            675916L,
                            0,
                            0,
                            List.of(
                                new PluginShapeTask(
                                    "ContractFixture#main:68",
                                    CallSite.exact(fixture, "main", 68),
                                    1,
                                    141292L,
                                    0,
                                    0,
                                    1,
                                    1,
                                    0)))),
                    List.of())),
            DEFAULT_SLOW_CANCEL);

    assertSameModel(model, expected, Instant.parse("2026-11-24T08:56:02.890995584Z"));
  }

  /** The structured call sites are exact; the nested and named-Callable forms are both present. */
  @Test
  void v060CallSitesAreExact() throws IOException {
    var tasks =
        parse("v0.6.0-contract").scopes().stream().flatMap(s -> s.tasks().stream()).toList();

    assertThat(tasks)
        .hasSize(9)
        .allSatisfy(
            t -> {
              assertThat(t.callSite()).isNotNull();
              assertThat(t.callSite().exact()).isTrue();
            });
    var nested = tasks.get(0).callSite();
    assertThat(nested.className()).isEqualTo("com.acme.contract.ContractFixture$Forks");
    assertThat(nested.methodName()).isEqualTo("forkProfile");
    assertThat(nested.line()).isEqualTo(12);
    var namedCallable = tasks.get(1).callSite();
    assertThat(namedCallable.className()).isEqualTo("com.acme.contract.ContractFixture$Inventory");
    assertThat(namedCallable.methodName()).isNull();
    assertThat(namedCallable.line()).isNull();
  }

  /**
   * Old recordings: 0.1.0 and 0.2.0 have no {@code callSite*} fields, so every task's {@code
   * callSite} is null and the plugin falls back to parsing {@code taskName} (spec §3, Plugin).
   */
  @ParameterizedTest
  @ValueSource(strings = {"v0.1.0-nested-failed-cancelled", "v0.2.0-nested-and-failed"})
  void recordingsBeforeCallSiteHaveNoCallSite(String golden) throws IOException {
    var tasks = parse(golden).scopes().stream().flatMap(s -> s.tasks().stream()).toList();

    assertThat(tasks).isNotEmpty().allSatisfy(t -> assertThat(t.callSite()).isNull());
  }

  /**
   * #251: every golden's top-level {@code recordingEnd} is mapped, an instant, after its scopes.
   */
  @ParameterizedTest
  @MethodSource("goldens")
  void everyGoldenParsesItsRecordingEnd(String golden) throws IOException {
    var raw = JsonParser.parseString(read(golden)).getAsJsonObject().get("recordingEnd");

    assertThat(raw.isJsonNull()).isFalse();
    assertThat(parse(golden).recordingEnd()).isEqualTo(Instant.parse(raw.getAsString()));
  }

  /**
   * The golden of the first fixture with {@code ScopeCancelled} (#65): {@code fail-fast} and {@code
   * race} have the {@code cancelTime} the golden holds, {@code calm} none, and the "Tasks" texts
   * follow. Its instants are those of one recording, so they are read from the golden itself and
   * compared with what the parser maps. Needs {@code contract/v0.7.0-cancelled.json}, which the
   * analyzer's {@code TraceModelJsonContractTest} regenerates from a fixture only a JDK 27 can
   * record: it fails until both are committed.
   */
  @Test
  void v070GoldenParsesItsCancelTimes() throws IOException {
    var golden = "v0.7.0-cancelled";
    var model = parse(golden);
    var raw = JsonParser.parseString(read(golden)).getAsJsonObject().getAsJsonArray("scopes");

    assertThat(model.scopes())
        .extracting(PluginScopeRecord::name)
        .containsExactly("fail-fast", "race", "calm");
    for (int i = 0; i < raw.size(); i++) {
      var cancelTime = raw.get(i).getAsJsonObject().get("cancelTime");
      var scope = model.scopes().get(i);
      if (scope.name().equals("calm")) {
        assertThat(cancelTime.isJsonNull()).as("calm's cancelTime is null").isTrue();
        assertThat(scope.cancelTime()).isNull();
        assertThat(scope.cancelCause()).isNull();
        assertThat(AfterCancel.scope(scope)).isNull();
      } else {
        assertThat(scope.cancelTime()).isEqualTo(Instant.parse(cancelTime.getAsString()));
        assertThat(scope.cancelCause()).as("#250: recorded before the cause").isEqualTo("joiner");
        assertThat(AfterCancel.scope(scope)).matches("cancelled \\+\\d+ms");
      }
    }
    var failFast = model.scopes().get(0);
    var race = model.scopes().get(1);
    assertThat(AfterCancel.task(failFast, task(failFast, "Stubborn")))
        .matches("returned \\+\\d+ms after cancel");
    assertThat(AfterCancel.task(failFast, task(failFast, "Interrupted")))
        .matches("stopped \\+\\d+ms after cancel");
    assertThat(AfterCancel.task(race, task(race, "Loser")))
        .matches("stopped \\+\\d+ms after cancel");
    assertThat(model.missing()).isEqualTo(NOTHING_MISSING);

    assertKindsAreTheGoldens(model, golden);
    assertThat(model.kinds())
        .extracting(PluginKind::key)
        .containsExactly("fail-fast", "calm", "race");
    // Recorded before the joiner: whether join() threw is not known
    assertThat(model.kinds().get(0).verdicts())
        .isEqualTo(verdicts(Map.of("failedThrowUnknown", 1)));
    assertThat(model.kinds().get(0).findings())
        .containsExactly(
            new PluginFinding.FailedSameWay(
                List.of(1L),
                "Fails",
                CallSite.exact("com.acme.cancelled.CancelledFixture$Fails", null, null),
                "java.lang.IllegalStateException",
                "fail-fast failure"));
    assertThat(model.kinds().get(1).findings()).isEmpty();
    assertThat(model.kinds().get(2).findings()).isEmpty();
    assertThat(model.kinds().get(2).setters())
        .extracting(PluginShare::label)
        .containsExactly("Winner");
  }

  /**
   * The first fixture whose {@code ScopeCancelled} events carry a {@code cause} (#250), {@code
   * recordings/v0.7.0-cancel-cause.java.txt} in the analyzer's test resources: {@code fail-fast},
   * cancelled by its joiner; {@code interrupted-owner}, whose owner was interrupted in {@code
   * join()}; {@code no-join}, closed without {@code join()}; and {@code calm}, not cancelled. Each
   * scope's {@code cancelCause} is the one its program gives, and the "Tasks" view's scope text
   * ends with the cause's text for {@code owner-interrupted} and {@code close}. Needs {@code
   * contract/v0.7.0-cancel-cause.json}, which the analyzer's {@code TraceModelJsonContractTest}
   * regenerates from a fixture only a JDK 27 can record: it fails until both are committed.
   */
  @Test
  void v070CancelCauseGoldenParsesEveryScopesCause() throws IOException {
    var golden = "v0.7.0-cancel-cause";
    var model = parse(golden);
    var raw = JsonParser.parseString(read(golden)).getAsJsonObject().getAsJsonArray("scopes");

    assertThat(model.scopes())
        .extracting(PluginScopeRecord::name, PluginScopeRecord::cancelCause)
        .containsExactly(
            tuple("fail-fast", "joiner"),
            tuple("interrupted-owner", "owner-interrupted"),
            tuple("no-join", "close"),
            tuple("calm", null));
    for (int i = 0; i < raw.size(); i++) {
      var json = raw.get(i).getAsJsonObject();
      var scope = model.scopes().get(i);
      assertThat(json.has("cancelCause")).as("%s has the key", scope.name()).isTrue();
      var cancelTime = json.get("cancelTime");
      assertThat(scope.cancelTime())
          .isEqualTo(cancelTime.isJsonNull() ? null : Instant.parse(cancelTime.getAsString()));
    }
    var failFast = model.scopes().get(0);
    var interrupted = model.scopes().get(1);
    var noJoin = model.scopes().get(2);
    assertThat(AfterCancel.scope(failFast)).matches("cancelled \\+\\d+ms");
    assertThat(AfterCancel.scope(interrupted))
        .matches("cancelled \\+\\d+ms \\(close\\(\\) after interrupted join\\(\\)\\)");
    assertThat(AfterCancel.scope(noJoin))
        .matches("cancelled \\+\\d+ms \\(close\\(\\) before join\\(\\)\\)");
    assertThat(AfterCancel.scope(model.scopes().get(3))).isNull();
    assertThat(AfterCancel.task(failFast, task(failFast, "Blocked")))
        .matches("stopped \\+\\d+ms after cancel");
    assertThat(AfterCancel.task(interrupted, task(interrupted, "Blocked")))
        .matches("stopped \\+\\d+ms after cancel");
    assertThat(AfterCancel.task(interrupted, task(interrupted, "Stubborn")))
        .matches("returned \\+\\d+ms after cancel");
    assertThat(AfterCancel.task(noJoin, task(noJoin, "Blocked")))
        .matches("stopped \\+\\d+ms after cancel");
    assertThat(model.missing()).isEqualTo(NOTHING_MISSING);

    assertKindsAreTheGoldens(model, golden);
    assertThat(model.kinds())
        .extracting(PluginKind::key, PluginKind::verdicts, PluginKind::endedBy)
        .containsExactly(
            tuple("fail-fast", verdicts(Map.of("failed", 1)), endedBy(Map.of("failure", 1))),
            tuple("calm", verdicts(Map.of("succeeded", 1)), endedBy(Map.of("setter", 1))),
            tuple(
                "interrupted-owner", verdicts(Map.of("cancelled", 1)), endedBy(Map.of("owner", 1))),
            tuple("no-join", verdicts(Map.of("cancelled", 1)), endedBy(Map.of("owner", 1))));
    assertThat(model.kinds())
        .extracting(k -> k.shape().get(0).ownerCancelled())
        .containsExactly(0, 0, 1, 1);
    assertThat(model.kinds().get(0).findings())
        .containsExactly(
            new PluginFinding.FailedSameWay(
                List.of(1L),
                "Fails",
                CallSite.exact("com.acme.cancelcause.CancelCauseFixture$Fails", null, null),
                "java.lang.IllegalStateException",
                "fail-fast failure"));
    assertThat(model.kinds().subList(1, 4)).allSatisfy(k -> assertThat(k.findings()).isEmpty());
  }

  /**
   * The first fixture with repeated scopes (#263), {@code recordings/v0.7.0-repeated.java.txt} in
   * the analyzer's test resources: roots {@code order-1} to {@code order-5}, each forking {@code
   * load} (which opens {@code fetch}), two shards from one fork call and {@code price}, which fails
   * {@code order-5}; then {@code once}. Every group and row value is asserted against what the
   * golden holds (its durations are those of one recording, so they are read from the golden), and
   * the counts that follow from the program are asserted as numbers. Needs {@code
   * contract/v0.7.0-repeated.json}, which the analyzer's {@code TraceModelJsonContractTest}
   * regenerates from a fixture only a JDK 27 can record: it fails until both are committed.
   */
  @Test
  void v070RepeatedGoldenParsesToItsValues() throws IOException {
    var golden = "v0.7.0-repeated";
    var model = parse(golden);
    var raw =
        JsonParser.parseString(read(golden)).getAsJsonObject().getAsJsonArray("repeatedScopes");

    assertRepeatedScopesAreTheGoldens(model, raw);

    // What the program makes: two groups, none for "once".
    assertThat(model.repeatedScopes())
        .extracting(PluginRepeatedScope::key)
        .containsExactly("order", "order › fetch");
    var order = model.repeatedScopes().get(0);
    assertThat(order.instances()).isEqualTo(5);
    assertThat(order.success()).isEqualTo(4);
    assertThat(order.failed()).isEqualTo(1);
    assertThat(order.cancelled()).isZero();
    assertThat(order.incomplete()).isZero();
    assertThat(order.withCriticalPath()).isEqualTo(4);
    assertThat(order.durationNanos().n()).isEqualTo(5);
    assertThat(order.durationNanos().p50()).isNotNull();
    assertThat(order.durationNanos().p95()).as("p95 from 5 values").isNotNull();
    assertThat(order.durationNanos().p99()).as("p99 needs 100 values").isNull();
    assertThat(order.durationNanos().max()).isNotNull();
    String fixture = "RepeatedFixture#";
    assertThat(order.tasks())
        .extracting(PluginRepeatedTask::label, PluginRepeatedTask::runs, PluginRepeatedTask::failed)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(fixture + "order:47", 5, 0),
            org.assertj.core.groups.Tuple.tuple(fixture + "order:49", 10, 0),
            org.assertj.core.groups.Tuple.tuple(fixture + "order:51", 5, 1));
    assertThat(order.tasks()).allSatisfy(t -> assertThat(t.unfinished()).isZero());
    assertThat(order.tasks().stream().mapToInt(PluginRepeatedTask::critical).sum()).isEqualTo(4);
    var fetch = model.repeatedScopes().get(1);
    assertThat(fetch.instances()).isEqualTo(5);
    assertThat(fetch.success()).isEqualTo(5);
    assertThat(fetch.withCriticalPath()).isEqualTo(5);
    assertThat(fetch.tasks())
        .singleElement()
        .satisfies(
            t -> {
              assertThat(t.label()).isEqualTo(fixture + "load:61");
              assertThat(t.runs()).isEqualTo(5);
              assertThat(t.critical()).isEqualTo(5);
            });
    assertThat(model.scopes()).extracting(PluginScopeRecord::name).contains("once");
    assertThat(model.missing()).isEqualTo(NOTHING_MISSING);
    // The "Tasks" block shows one row per group and per task row.
    assertThat(RepeatedScopesTable.rows(model.repeatedScopes())).hasSize(2 + 3 + 1);

    assertKindsAreTheGoldens(model, golden);
    assertThat(model.kinds())
        .extracting(PluginKind::key, PluginKind::runs)
        .containsExactly(tuple("order", 5), tuple("once", 1));
    var kind = model.kinds().get(0);
    assertThat(kind.verdicts())
        .isEqualTo(verdicts(Map.of("succeeded", 4, "failedThrowUnknown", 1)));
    assertThat(kind.endedBy()).isEqualTo(endedBy(Map.of("setter", 4, "failure", 1)));
    assertThat(kind.shape())
        .extracting(
            PluginShapeScope::key, PluginShapeScope::parentScope, PluginShapeScope::parentTask)
        .containsExactly(tuple("order", null, null), tuple("fetch", 0, 0));
    assertThat(kind.shape().get(0).tasks())
        .extracting(PluginShapeTask::label, PluginShapeTask::runs, PluginShapeTask::rootCauses)
        .containsExactly(
            tuple(fixture + "order:47", 5, 0),
            tuple(fixture + "order:49", 10, 0),
            tuple(fixture + "order:51", 5, 1));
    assertThat(kind.findings())
        .containsExactly(
            new PluginFinding.FailedSameWay(
                List.of(9L),
                fixture + "order:51",
                CallSite.exact("com.acme.repeated.RepeatedFixture", "order", 51),
                "java.lang.IllegalStateException",
                "declined"));
    assertThat(model.kinds().get(1).findings()).isEmpty();
  }

  /**
   * The first fixture whose {@code ScopeClosed} events say what {@code join()} did (#399), {@code
   * recordings/v0.8.0-join-outcome.java.txt} in the analyzer's test resources: one scope for each
   * way it can end. Every older golden has the three keys with {@code null}.
   */
  @Test
  void v080JoinOutcomeGoldenParsesEveryScopesJoin() throws IOException {
    var golden = "v0.8.0-join-outcome";
    var model = parse(golden);
    var raw = JsonParser.parseString(read(golden)).getAsJsonObject().getAsJsonArray("scopes");

    assertThat(model.scopes())
        .extracting(
            PluginScopeRecord::name,
            PluginScopeRecord::joinOutcome,
            PluginScopeRecord::joinExceptionType,
            PluginScopeRecord::joinTimedOut)
        .containsExactly(
            tuple("returned", "returned", null, false),
            tuple("task-failed", "threw", "java.util.concurrent.ExecutionException", false),
            tuple("no-quorum", "threw", "java.lang.IllegalStateException", false),
            tuple("deadline", "threw", "java.util.concurrent.ExecutionException", true),
            tuple("partial", "returned", null, true),
            tuple("interrupted", "interrupted", null, false),
            tuple("retried", "returned", null, false),
            tuple("not-joined", "not-called", null, false));
    for (int i = 0; i < raw.size(); i++) {
      var scope = model.scopes().get(i);
      var json = raw.get(i).getAsJsonObject();
      assertThat(scope.scopeId()).isEqualTo(json.get("scopeId").getAsLong());
      assertThat(scope.cancelCause()).isEqualTo(stringOrNull(json.get("cancelCause")));
      assertThat(scope.timeoutNanos()).isEqualTo(longOrNull(json.get("timeoutNanos")));
    }
    assertThat(model.missing()).isEqualTo(NOTHING_MISSING);

    assertKindsAreTheGoldens(model, golden);
    assertThat(model.kinds())
        .extracting(PluginKind::key, PluginKind::verdicts)
        .containsExactlyInAnyOrder(
            tuple("returned", verdicts(Map.of("succeeded", 1))),
            tuple("task-failed", verdicts(Map.of("failed", 1))),
            tuple("no-quorum", verdicts(Map.of("failed", 1))),
            tuple("deadline", verdicts(Map.of("timedOut", 1))),
            tuple("partial", verdicts(Map.of("timedOut", 1))),
            tuple("interrupted", verdicts(Map.of("cancelled", 1))),
            tuple("retried", verdicts(Map.of("succeeded", 1))),
            tuple("not-joined", verdicts(Map.of("cancelled", 1))));

    for (var older : GOLDENS_WITH_A_VALUE_TEST) {
      if (older.equals(golden)) continue;
      assertThat(parse(older).scopes())
          .as(older)
          .allSatisfy(
              s -> {
                assertThat(s.joinOutcome()).isNull();
                assertThat(s.joinExceptionType()).isNull();
                assertThat(s.joinTimedOut()).isNull();
              });
    }
  }

  /**
   * The first fixture with many runs, {@code recordings/v0.8.0-findings.java.txt} in the analyzer's
   * test resources: 30 {@code order} runs (nested {@code payment} and {@code inventory}; six fail
   * in {@code payment}), 30 {@code quote} races, 30 {@code ship} runs with a 50 ms timeout that
   * three of them miss, and 5 {@code audit} runs with a failure {@code join()} does not throw.
   * Every scope, task and group is asserted against what the golden holds, and the counts that
   * follow from the program are asserted as numbers.
   */
  @Test
  void v080FindingsGoldenParsesToItsValues() throws IOException {
    var golden = "v0.8.0-findings";
    var model = parse(golden);
    var json = JsonParser.parseString(read(golden)).getAsJsonObject();

    var expected = new ArrayList<PluginScopeRecord>();
    json.getAsJsonArray("scopes").forEach(s -> expected.add(scopeRecord(s.getAsJsonObject())));
    assertThat(model.scopes())
        .usingRecursiveFieldByFieldElementComparator(
            RecursiveComparisonConfiguration.builder().withStrictTypeChecking(true).build())
        .containsExactlyElementsOf(expected);
    assertThat(model.recordingEnd())
        .isEqualTo(Instant.parse(json.get("recordingEnd").getAsString()));
    assertThat(model.missing()).isEqualTo(NOTHING_MISSING);
    assertRepeatedScopesAreTheGoldens(model, json.getAsJsonArray("repeatedScopes"));

    assertThat(model.scopes()).hasSize(155);
    var tasks = model.scopes().stream().flatMap(s -> s.tasks().stream()).toList();
    assertThat(tasks).hasSize(370);
    assertThat(tasks)
        .extracting(t -> t.outcome().getClass().getSimpleName())
        .containsOnly("Success", "Failed", "Cancelled")
        .filteredOn("Failed"::equals)
        .hasSize(20);
    assertThat(model.scopes())
        .filteredOn(s -> s.cancelCause() != null)
        .extracting(PluginScopeRecord::cancelCause)
        .containsOnly("joiner", "owner-interrupted", "timeout")
        .hasSize(51);
    assertThat(model.scopes())
        .filteredOn(s -> "timeout".equals(s.cancelCause()))
        .extracting(PluginScopeRecord::name, PluginScopeRecord::timeoutNanos)
        .containsExactly(
            tuple("ship-7", 50_000_000L),
            tuple("ship-14", 50_000_000L),
            tuple("ship-21", 50_000_000L));
    assertThat(model.repeatedScopes())
        .extracting(PluginRepeatedScope::key, PluginRepeatedScope::instances)
        .containsExactlyInAnyOrder(
            tuple("order", 30),
            tuple("order › payment", 30),
            tuple("order › inventory", 30),
            tuple("quote", 30),
            tuple("ship", 30),
            tuple("audit", 5));

    assertKindsAreTheGoldens(model, golden);
    assertThat(model.kinds())
        .extracting(PluginKind::key, PluginKind::runs, PluginKind::verdicts, PluginKind::endedBy)
        .containsExactly(
            tuple(
                "order",
                30,
                verdicts(Map.of("succeeded", 24, "failed", 6)),
                endedBy(Map.of("setter", 24, "failure", 6))),
            tuple(
                "audit",
                5,
                verdicts(Map.of("failedWithoutThrowing", 5)),
                endedBy(Map.of("failure", 5))),
            tuple(
                "ship",
                30,
                verdicts(Map.of("succeeded", 27, "timedOut", 3)),
                endedBy(Map.of("setter", 27, "deadline", 3))),
            tuple("quote", 30, verdicts(Map.of("succeeded", 30)), endedBy(Map.of("setter", 30))));
    assertThat(model.kinds()).extracting(k -> k.durationNanos().n()).containsExactly(30, 5, 30, 30);
    var order = model.kinds().get(0);
    var audit = model.kinds().get(1);
    var ship = model.kinds().get(2);
    var quote = model.kinds().get(3);

    // The call sites are the lines of the fork calls in recordings/v0.8.0-findings.java.txt
    assertThat(order.setters())
        .containsExactly(findingsShare("order", 43, 16, 24), findingsShare("order", 42, 8, 24));
    assertThat(order.deepestSetters())
        .containsExactly(findingsShare("stock", 79, 16, 24), findingsShare("pay", 56, 8, 24));
    assertThat(audit.setters()).isEmpty();
    assertThat(audit.deepestSetters()).isEmpty();
    assertThat(quote.setters())
        .containsExactly(findingsShare("quote", 117, 27, 30), findingsShare("quote", 118, 3, 30));

    assertThat(order.shape())
        .extracting(
            PluginShapeScope::key,
            PluginShapeScope::parentScope,
            PluginShapeScope::parentTask,
            PluginShapeScope::joiner,
            PluginShapeScope::instances,
            PluginShapeScope::threw,
            PluginShapeScope::ownerCancelled)
        .containsExactly(
            tuple("order", null, null, "Joiner.awaitAllSuccessfulOrThrow", 30, 6, 0),
            tuple("payment", 0, 1, "Joiner.awaitAllSuccessfulOrThrow", 30, 6, 0),
            tuple("inventory", 0, 2, "Joiner.awaitAllSuccessfulOrThrow", 30, 0, 6));
    assertThat(order.shape().get(1).tasks())
        .extracting(PluginShapeTask::callSite, PluginShapeTask::rootCauses)
        .containsExactly(tuple(findingsSite("pay", 55), 6), tuple(findingsSite("pay", 56), 0));
    assertThat(order.shape().get(2).tasks())
        .extracting(PluginShapeTask::callSite, PluginShapeTask::stuck)
        .containsExactly(tuple(findingsSite("stock", 78), 0), tuple(findingsSite("stock", 79), 2));
    for (var kind : List.of(audit, ship, quote)) {
      assertThat(kind.shape())
          .extracting(PluginShapeScope::key, PluginShapeScope::parentScope)
          .containsExactly(tuple(kind.key(), null));
    }

    assertThat(order.findings()).hasSize(3);
    assertThat(order.findings().get(0))
        .isEqualTo(
            new PluginFinding.FailedSameWay(
                ids(model, "order-5", "order-10", "order-15", "order-20", "order-25", "order-30"),
                findingsLabel("pay", 55),
                findingsSite("pay", 55),
                "java.lang.RuntimeException",
                "declined for ORD-…"));
    var ignored = (PluginFinding.IgnoredCancel) order.findings().get(1);
    assertThat(ignored.runs()).isEqualTo(ids(model, "order-10", "order-20"));
    assertThat(ignored.label()).isEqualTo(findingsLabel("stock", 79));
    assertThat(ignored.callSite()).isEqualTo(findingsSite("stock", 79));
    assertThat(ignored.after())
        .hasSize(2)
        .allSatisfy(
            a -> {
              assertThat(a.nanos()).isGreaterThanOrEqualTo(300_000_000L);
              assertThat(a.stillRunning()).isFalse();
            });
    assertThat(order.findings().get(2))
        .isEqualTo(
            new PluginFinding.Slowest(
                ids(model, "order-10"), order.durationNanos().p95(), null, null, 0));

    assertThat(audit.findings())
        .containsExactly(
            new PluginFinding.HiddenFailure(
                ids(model, "audit-1", "audit-2", "audit-3", "audit-4", "audit-5"),
                findingsLabel("audit", 178),
                findingsSite("audit", 178)));
    assertThat(ship.findings())
        .containsExactly(
            new PluginFinding.HitDeadline(
                ids(model, "ship-7", "ship-14", "ship-21"),
                50_000_000L,
                findingsLabel("ship", 157),
                findingsSite("ship", 157),
                3),
            new PluginFinding.Slowest(
                ids(model, "ship-7"), ship.durationNanos().p95(), null, null, 0));
    assertThat(quote.findings())
        .containsExactly(
            new PluginFinding.Slowest(
                ids(model, "quote-1"),
                quote.durationNanos().p95(),
                findingsLabel("quote", 117),
                findingsSite("quote", 117),
                1),
            new PluginFinding.FailedButAnswered(ids(model, "quote-3", "quote-6", "quote-9")));
  }

  private static String findingsLabel(String method, int line) {
    return "FindingsFixture#" + method + ":" + line;
  }

  private static CallSite findingsSite(String method, int line) {
    return CallSite.exact("com.acme.findings.FindingsFixture", method, line);
  }

  private static PluginShare findingsShare(String method, int line, int count, int of) {
    return new PluginShare(findingsLabel(method, line), findingsSite(method, line), count, of);
  }

  /** The {@code scopeId}s of the scopes of these names, which are unique, in this order. */
  private static List<Long> ids(PluginTraceModel model, String... names) {
    return Stream.of(names)
        .map(
            name ->
                model.scopes().stream()
                    .filter(s -> s.name().equals(name))
                    .findFirst()
                    .orElseThrow()
                    .scopeId())
        .toList();
  }

  /** All eight {@code verdicts}, zero but for these. */
  private static Map<String, Integer> verdicts(Map<String, Integer> nonZero) {
    return counts(
        nonZero,
        "succeeded",
        "failed",
        "failedWithoutThrowing",
        "failedThrowUnknown",
        "timedOut",
        "cancelled",
        "cancelledCauseUnknown",
        "unfinished");
  }

  /** All six {@code endedBy} counts, zero but for these. */
  private static Map<String, Integer> endedBy(Map<String, Integer> nonZero) {
    return counts(nonZero, "setter", "deadline", "failure", "owner", "unattributed", "unfinished");
  }

  private static Map<String, Integer> counts(Map<String, Integer> nonZero, String... keys) {
    assertThat(keys).containsAll(nonZero.keySet());
    var all = new LinkedHashMap<String, Integer>();
    for (var key : keys) all.put(key, nonZero.getOrDefault(key, 0));
    return all;
  }

  /**
   * Every value the parser mapped under {@code kinds} is the one the golden holds, and so is {@code
   * slowCancelNanos}. The expected records are built here from the golden's own keys, by finding
   * type, so a key the analyzer renames for one type is missing here and fails.
   */
  private static void assertKindsAreTheGoldens(PluginTraceModel model, String golden)
      throws IOException {
    var json = JsonParser.parseString(read(golden)).getAsJsonObject();
    var expected = each(json.get("kinds"), AnalyzerJsonContractTest::kind);
    assertThat(expected).isNotEmpty();
    assertThat(model.kinds()).hasSameSizeAs(expected);
    for (int i = 0; i < expected.size(); i++) {
      assertThat(model.kinds().get(i))
          .usingRecursiveComparison()
          .withStrictTypeChecking()
          .isEqualTo(expected.get(i));
      assertThat(model.kinds().get(i)).isEqualTo(expected.get(i));
    }
    assertThat(json.get("slowCancelNanos").getAsLong()).isEqualTo(DEFAULT_SLOW_CANCEL);
    assertThat(model.slowCancelNanos()).isEqualTo(DEFAULT_SLOW_CANCEL);
  }

  private static <T> List<T> each(JsonElement array, Function<JsonObject, T> read) {
    var all = new ArrayList<T>();
    array.getAsJsonArray().forEach(e -> all.add(read.apply(e.getAsJsonObject())));
    return all;
  }

  private static PluginKind kind(JsonObject raw) {
    return new PluginKind(
        raw.get("key").getAsString(),
        raw.get("runs").getAsInt(),
        intsByKey(raw.getAsJsonObject("verdicts")),
        percentiles(raw.getAsJsonObject("durationNanos")),
        intsByKey(raw.getAsJsonObject("endedBy")),
        each(raw.get("setters"), AnalyzerJsonContractTest::share),
        each(raw.get("deepestSetters"), AnalyzerJsonContractTest::share),
        each(raw.get("shape"), AnalyzerJsonContractTest::shapeScope),
        each(raw.get("findings"), AnalyzerJsonContractTest::finding));
  }

  private static Map<String, Integer> intsByKey(JsonObject raw) {
    var all = new LinkedHashMap<String, Integer>();
    raw.entrySet().forEach(e -> all.put(e.getKey(), e.getValue().getAsInt()));
    return all;
  }

  private static PluginShare share(JsonObject raw) {
    return new PluginShare(
        raw.get("label").getAsString(),
        callSiteOrNull(raw.get("callSite")),
        raw.get("count").getAsInt(),
        raw.get("of").getAsInt());
  }

  private static PluginShapeScope shapeScope(JsonObject raw) {
    return new PluginShapeScope(
        intOrNull(raw.get("parentScope")),
        intOrNull(raw.get("parentTask")),
        raw.get("key").getAsString(),
        stringOrNull(raw.get("joiner")),
        raw.get("instances").getAsInt(),
        longOrNull(raw.get("p50Nanos")),
        raw.get("threw").getAsInt(),
        raw.get("ownerCancelled").getAsInt(),
        each(raw.get("tasks"), AnalyzerJsonContractTest::shapeTask));
  }

  private static PluginShapeTask shapeTask(JsonObject raw) {
    return new PluginShapeTask(
        raw.get("label").getAsString(),
        callSiteOrNull(raw.get("callSite")),
        raw.get("runs").getAsInt(),
        longOrNull(raw.get("p50Nanos")),
        raw.get("rootCauses").getAsInt(),
        raw.get("cancelled").getAsInt(),
        raw.get("setter").getAsInt(),
        raw.get("setterEligible").getAsInt(),
        raw.get("stuck").getAsInt());
  }

  private static PluginFinding finding(JsonObject raw) {
    var runs = new ArrayList<Long>();
    for (var run : raw.getAsJsonArray("runs")) {
      // An array's elements have no key path, so the type table does not check them
      assertThat(jsonType(run)).isEqualTo(Json.NUMBER);
      runs.add(run.getAsLong());
    }
    return switch (raw.get("type").getAsString()) {
      case "failedSameWay" ->
          new PluginFinding.FailedSameWay(
              runs,
              stringOrNull(raw.get("label")),
              callSiteOrNull(raw.get("callSite")),
              stringOrNull(raw.get("exceptionType")),
              stringOrNull(raw.get("message")));
      case "ignoredCancel" ->
          new PluginFinding.IgnoredCancel(
              runs,
              raw.get("label").getAsString(),
              callSiteOrNull(raw.get("callSite")),
              each(
                  raw.get("after"),
                  a ->
                      new PluginFinding.IgnoredCancel.After(
                          a.get("nanos").getAsLong(), a.get("stillRunning").getAsBoolean())));
      case "hitDeadline" ->
          new PluginFinding.HitDeadline(
              runs,
              longOrNull(raw.get("timeoutNanos")),
              stringOrNull(raw.get("label")),
              callSiteOrNull(raw.get("callSite")),
              raw.get("count").getAsInt());
      case "hiddenFailure" ->
          new PluginFinding.HiddenFailure(
              runs, raw.get("label").getAsString(), callSiteOrNull(raw.get("callSite")));
      case "unfinished" -> new PluginFinding.Unfinished(runs);
      case "slowest" ->
          new PluginFinding.Slowest(
              runs,
              raw.get("overNanos").getAsLong(),
              stringOrNull(raw.get("label")),
              callSiteOrNull(raw.get("callSite")),
              raw.get("count").getAsInt());
      case "failedButAnswered" -> new PluginFinding.FailedButAnswered(runs);
      default -> throw new AssertionError("unknown finding " + raw);
    };
  }

  private static CallSite callSiteOrNull(JsonElement element) {
    if (element.isJsonNull()) return null;
    var raw = element.getAsJsonObject();
    return CallSite.exact(
        raw.get("className").getAsString(),
        stringOrNull(raw.get("methodName")),
        intOrNull(raw.get("line")));
  }

  private static Integer intOrNull(JsonElement element) {
    return element.isJsonNull() ? null : element.getAsInt();
  }

  private static PluginScopeRecord scopeRecord(JsonObject raw) {
    PluginParentRef parent = null;
    if (!raw.get("parent").isJsonNull()) {
      var p = raw.getAsJsonObject("parent");
      parent =
          new PluginParentRef(
              p.get("parentScopeId").getAsLong(),
              p.get("scopeName").getAsString(),
              p.get("taskId").getAsLong());
    }
    var tasks = new ArrayList<PluginTaskRecord>();
    raw.getAsJsonArray("tasks").forEach(t -> tasks.add(taskRecord(t.getAsJsonObject())));
    return new PluginScopeRecord(
        raw.get("scopeId").getAsLong(),
        raw.get("name").getAsString(),
        raw.get("ownerThreadName").getAsString(),
        raw.get("ownerThreadId").getAsLong(),
        instantOrNull(raw.get("openTime")),
        instantOrNull(raw.get("closeTime")),
        parent,
        tasks,
        instantOrNull(raw.get("cancelTime")),
        stringOrNull(raw.get("joiner")),
        stringOrNull(raw.get("cancelCause")),
        longOrNull(raw.get("timeoutNanos")),
        stringOrNull(raw.get("joinOutcome")),
        stringOrNull(raw.get("joinExceptionType")),
        raw.get("joinTimedOut").isJsonNull() ? null : raw.get("joinTimedOut").getAsBoolean());
  }

  private static PluginTaskRecord taskRecord(JsonObject raw) {
    var outcome = raw.getAsJsonObject("outcome");
    var site = raw.getAsJsonObject("callSite");
    return new PluginTaskRecord(
        raw.get("taskId").getAsLong(),
        raw.get("taskName").getAsString(),
        raw.get("threadName").getAsString(),
        raw.get("threadId").getAsLong(),
        instantOrNull(raw.get("forkTime")),
        instantOrNull(raw.get("completionTime")),
        switch (outcome.get("type").getAsString()) {
          case "success" -> new PluginTaskOutcome.Success();
          case "cancelled" -> new PluginTaskOutcome.Cancelled();
          case "failed" ->
              new PluginTaskOutcome.Failed(
                  outcome.get("exceptionType").getAsString(),
                  stringOrNull(outcome.get("exceptionMessage")),
                  stringOrNull(outcome.get("stackTrace")));
          default -> throw new AssertionError("unknown outcome " + outcome);
        },
        CallSite.exact(
            site.get("className").getAsString(),
            site.get("methodName").getAsString(),
            site.get("line").getAsInt()));
  }

  private static String stringOrNull(JsonElement element) {
    return element.isJsonNull() ? null : element.getAsString();
  }

  private static Instant instantOrNull(JsonElement element) {
    return element.isJsonNull() ? null : Instant.parse(element.getAsString());
  }

  /** Every value the parser mapped under {@code repeatedScopes} is the one the golden holds. */
  private static void assertRepeatedScopesAreTheGoldens(PluginTraceModel model, JsonArray raw) {
    assertThat(model.repeatedScopes()).hasSize(raw.size());
    for (int g = 0; g < raw.size(); g++) {
      var rawGroup = raw.get(g).getAsJsonObject();
      var rawTasks = rawGroup.getAsJsonArray("tasks");
      var tasks = new ArrayList<PluginRepeatedTask>();
      for (var t : rawTasks) {
        var rawTask = t.getAsJsonObject();
        tasks.add(
            new PluginRepeatedTask(
                rawTask.get("label").getAsString(),
                rawTask.get("runs").getAsInt(),
                rawTask.get("failed").getAsInt(),
                rawTask.get("cancelled").getAsInt(),
                rawTask.get("unfinished").getAsInt(),
                percentiles(rawTask.getAsJsonObject("durationNanos")),
                rawTask.get("critical").getAsInt(),
                rawTask.get("callSite").isJsonNull()
                    ? null
                    : CallSite.exact(
                        rawTask.getAsJsonObject("callSite").get("className").getAsString(),
                        rawTask.getAsJsonObject("callSite").get("methodName").getAsString(),
                        rawTask.getAsJsonObject("callSite").get("line").getAsInt())));
      }
      var expected =
          new PluginRepeatedScope(
              rawGroup.get("key").getAsString(),
              rawGroup.get("instances").getAsInt(),
              rawGroup.get("success").getAsInt(),
              rawGroup.get("failed").getAsInt(),
              rawGroup.get("cancelled").getAsInt(),
              rawGroup.get("incomplete").getAsInt(),
              percentiles(rawGroup.getAsJsonObject("durationNanos")),
              rawGroup.get("withCriticalPath").getAsInt(),
              tasks);
      assertThat(model.repeatedScopes().get(g))
          .usingRecursiveComparison()
          .withStrictTypeChecking()
          .isEqualTo(expected);
      assertThat(model.repeatedScopes().get(g)).isEqualTo(expected);
    }
  }

  private static PluginPercentiles percentiles(com.google.gson.JsonObject raw) {
    return new PluginPercentiles(
        raw.get("n").getAsInt(),
        longOrNull(raw.get("p50")),
        longOrNull(raw.get("p95")),
        longOrNull(raw.get("p99")),
        longOrNull(raw.get("max")));
  }

  private static Long longOrNull(JsonElement element) {
    return element.isJsonNull() ? null : element.getAsLong();
  }

  /**
   * The four fixtures without a repeated scope: their goldens carry {@code "repeatedScopes":[]},
   * which parses as an empty list, and "Tasks" shows no block.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "v0.1.0-nested-failed-cancelled",
        "v0.2.0-nested-and-failed",
        "v0.6.0-contract",
        "v0.7.0-cancelled"
      })
  void goldensWithoutARepeatedScopeHaveAnEmptyList(String golden) throws IOException {
    var model = parse(golden);

    assertThat(model.repeatedScopes()).isNotNull().isEmpty();
    assertThat(RepeatedScopesTable.shown(model)).isFalse();
  }

  /**
   * The first fixture whose scopes name their joiner (#156), {@code
   * recordings/v0.7.0-joiners.java.txt} in the analyzer's test resources: one scope per public
   * {@code Joiner} factory of JDK 27, the function-taking {@code allSuccessfulOrThrow} overload, an
   * unnamed {@code open()}, a static nested, an anonymous and a local record joiner class, the
   * {@code outer} › {@code inner} › {@code leaf} nesting and two {@code twin} scopes. Every scope's
   * joiner is asserted, with the "Tasks" row text that shows it. Needs {@code
   * contract/v0.7.0-joiners.json}, which the analyzer's {@code TraceModelJsonContractTest}
   * regenerates from a fixture only a JDK 27 can record: it fails until both are committed.
   */
  @Test
  void v070JoinersGoldenParsesEveryScopesJoiner() throws IOException {
    var golden = "v0.7.0-joiners";
    var model = parse(golden);
    var raw = JsonParser.parseString(read(golden)).getAsJsonObject().getAsJsonArray("scopes");
    String fixture = "com.acme.joiners.JoinersFixture";

    assertThat(model.scopes())
        .extracting(PluginScopeRecord::name, PluginScopeRecord::joiner)
        .containsExactly(
            tuple("awaitAllSuccessfulOrThrow", "Joiner.awaitAllSuccessfulOrThrow"),
            tuple("anySuccessfulOrThrow", "Joiner.anySuccessfulOrThrow"),
            tuple("allSuccessfulOrThrow", "Joiner.allSuccessfulOrThrow"),
            tuple("allUntil", "Joiner.allUntil"),
            tuple("allSuccessfulOrThrow-mapped", "Joiner.allSuccessfulOrThrow"),
            tuple("JoinersFixture#unnamed", "Joiner.awaitAllSuccessfulOrThrow"),
            tuple("first-wins", fixture + "$FirstWins"),
            tuple("anonymous", fixture + "$1"),
            tuple("outer", "Joiner.anySuccessfulOrThrow"),
            tuple("inner", fixture + "$1Quorum"),
            tuple("leaf", "Joiner.awaitAllSuccessfulOrThrow"),
            tuple("twin", "Joiner.allSuccessfulOrThrow"),
            tuple("twin", fixture + "$FirstWins"));
    for (int i = 0; i < raw.size(); i++) {
      var scope = model.scopes().get(i);
      assertThat(raw.get(i).getAsJsonObject().get("joiner").getAsString())
          .isEqualTo(scope.joiner());
      assertThat(scope.rowText()).isEqualTo(scope.name() + " · " + scope.joiner());
    }
    var inner = model.scopes().get(9);
    var leaf = model.scopes().get(10);
    assertThat(inner.parent().parentScopeId()).isEqualTo(model.scopes().get(8).scopeId());
    assertThat(leaf.parent().parentScopeId()).isEqualTo(inner.scopeId());
    assertThat(model.scopes().get(11).scopeId()).isNotEqualTo(model.scopes().get(12).scopeId());
    assertThat(model.missing()).isEqualTo(NOTHING_MISSING);
    assertThat(model.repeatedScopes())
        .singleElement()
        .satisfies(
            g -> {
              assertThat(g.key()).isEqualTo("twin");
              assertThat(g.instances()).isEqualTo(2);
            });

    assertKindsAreTheGoldens(model, golden);
    // The kind with two runs first, then by key; no run has anything to say
    assertThat(model.kinds())
        .extracting(PluginKind::key, PluginKind::runs, k -> k.shape().get(0).joiner())
        .containsExactly(
            tuple("twin", 2, "Joiner.allSuccessfulOrThrow"),
            tuple("JoinersFixture#unnamed", 1, "Joiner.awaitAllSuccessfulOrThrow"),
            tuple("allSuccessfulOrThrow", 1, "Joiner.allSuccessfulOrThrow"),
            tuple("allSuccessfulOrThrow-mapped", 1, "Joiner.allSuccessfulOrThrow"),
            tuple("allUntil", 1, "Joiner.allUntil"),
            tuple("anonymous", 1, fixture + "$1"),
            tuple("anySuccessfulOrThrow", 1, "Joiner.anySuccessfulOrThrow"),
            tuple("awaitAllSuccessfulOrThrow", 1, "Joiner.awaitAllSuccessfulOrThrow"),
            tuple("first-wins", 1, fixture + "$FirstWins"),
            tuple("outer", 1, "Joiner.anySuccessfulOrThrow"));
    assertThat(model.kinds()).allSatisfy(k -> assertThat(k.findings()).isEmpty());
    assertThat(model.kinds().getLast().shape())
        .extracting(
            PluginShapeScope::key, PluginShapeScope::parentScope, PluginShapeScope::parentTask)
        .containsExactly(tuple("outer", null, null), tuple("inner", 0, 0), tuple("leaf", 1, 0));
  }

  /**
   * The five fixtures recorded before {@code ScopeOpened} named its joiner: the analyzer writes
   * {@code "joiner":null} for every scope, and the "Tasks" row is the scope name alone.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "v0.1.0-nested-failed-cancelled",
        "v0.2.0-nested-and-failed",
        "v0.6.0-contract",
        "v0.7.0-cancelled",
        "v0.7.0-repeated"
      })
  void recordingsBeforeTheJoinerHaveNone(String golden) throws IOException {
    var raw = JsonParser.parseString(read(golden)).getAsJsonObject().getAsJsonArray("scopes");
    var scopes = parse(golden).scopes();

    assertThat(raw).isNotEmpty();
    for (var element : raw) {
      var joiner = element.getAsJsonObject().get("joiner");
      assertThat(joiner).as("the key is written").isNotNull();
      assertThat(joiner.isJsonNull()).isTrue();
    }
    assertThat(scopes)
        .allSatisfy(
            s -> {
              assertThat(s.joiner()).isNull();
              assertThat(s.rowText()).isEqualTo(s.name());
            });
  }

  /** Gson reads {@code "5"} as 5; the type check must not, for the new keys either. */
  @Test
  void aRepeatedCountThatBecomesAStringFailsTheTypeCheck() throws IOException {
    var doctored = read("v0.7.0-repeated").replace("\"instances\":5", "\"instances\":\"5\"");

    assertThat(doctored).isNotEqualTo(read("v0.7.0-repeated"));
    assertThat(typeViolations(JsonParser.parseString(doctored), "doctored"))
        .isNotEmpty()
        .allSatisfy(v -> assertThat(v).contains("STRING"))
        .extracting(v -> v.split(" ")[1])
        .containsOnly("repeatedScopes[].instances", "kinds[].shape[].instances");
  }

  private static PluginTaskRecord task(PluginScopeRecord scope, String name) {
    return scope.tasks().stream()
        .filter(t -> name.equals(t.taskName()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no task " + name + " in " + scope.name()));
  }

  /**
   * Recordings before {@code ScopeCancelled} (#65): the analyzer writes {@code "cancelTime":null}
   * for every scope, and the "Tasks" view shows no after-cancel text.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {"v0.1.0-nested-failed-cancelled", "v0.2.0-nested-and-failed", "v0.6.0-contract"})
  void recordingsBeforeScopeCancelledHaveNoCancelTime(String golden) throws IOException {
    var scopes = parse(golden).scopes();

    assertThat(scopes)
        .isNotEmpty()
        .allSatisfy(
            s -> {
              assertThat(s.cancelTime()).isNull();
              assertThat(s.cancelCause()).isNull();
              assertThat(AfterCancel.scope(s)).isNull();
              assertThat(s.tasks()).allSatisfy(t -> assertThat(AfterCancel.task(s, t)).isNull());
            });
  }

  /** Missing events: a scope still open and a task still running when the recording was dumped. */
  @Test
  void openScopeAndRunningTaskHaveNoEnd() throws IOException {
    var open =
        parse("v0.6.0-contract").scopes().stream()
            .filter(s -> s.name().equals("contract-open"))
            .findFirst()
            .orElseThrow();

    assertThat(open.closeTime()).isNull();
    assertThat(open.tasks()).hasSize(1);
    assertThat(open.tasks().get(0).completionTime()).isNull();
    assertThat(open.tasks().get(0).outcome()).isNull();
  }

  /** Every key in the analyzer's JSON is one the parser maps, or one listed as ignored. */
  @ParameterizedTest
  @MethodSource("goldens")
  void everyKeyInTheGoldenIsMappedOrIgnored(String golden) throws IOException {
    var paths = new TreeSet<String>();
    collectKeyPaths(JsonParser.parseString(read(golden)), "", paths);

    assertThat(paths)
        .as(
            "key paths in %s.json that TraceModelJsonParser does not map: map them, or list them"
                + " in IGNORED_PATHS with the reason",
            golden)
        .isNotEmpty()
        .allSatisfy(
            path ->
                assertThat(MAPPED_PATHS.contains(path) || IGNORED_PATHS.containsKey(path))
                    .as("unknown key path %s", path)
                    .isTrue());
  }

  /** Every value in the analyzer's JSON has the JSON type the table says its path has. */
  @ParameterizedTest
  @MethodSource("goldens")
  void everyValueInTheGoldenHasItsExpectedType(String golden) throws IOException {
    assertThat(typeViolations(JsonParser.parseString(read(golden)), golden)).isEmpty();
  }

  /** Every mapped path has a type entry, so a new key cannot skip the type check. */
  @Test
  void everyMappedPathHasAnExpectedType() {
    assertThat(EXPECTED_TYPES.keySet()).containsExactlyInAnyOrderElementsOf(MAPPED_PATHS);
  }

  /** Gson reads {@code "12"} as 12; the type check must not. */
  @Test
  void aLineThatBecomesAStringFailsTheTypeCheck() throws IOException {
    var doctored = read("v0.6.0-contract").replace("\"line\":12", "\"line\":\"12\"");

    assertThat(doctored).isNotEqualTo(read("v0.6.0-contract"));
    assertThat(typeViolations(JsonParser.parseString(doctored), "doctored"))
        .allSatisfy(v -> assertThat(v).contains("STRING"))
        .extracting(v -> v.split(" ")[1])
        .containsExactly("scopes[].tasks[].callSite.line", "kinds[].shape[].tasks[].callSite.line");
    assertThat(TraceModelJsonParser.parse(doctored)).as("Gson converts it silently").isNotNull();
  }

  /** Gson reads {@code "3"} as 3; the type check must not. */
  @Test
  void aTaskIdThatBecomesAStringFailsTheTypeCheck() throws IOException {
    var doctored = read("v0.6.0-contract").replace("\"taskId\":3", "\"taskId\":\"3\"");

    assertThat(doctored).isNotEqualTo(read("v0.6.0-contract"));
    assertThat(typeViolations(JsonParser.parseString(doctored), "doctored"))
        .isNotEmpty()
        .allSatisfy(v -> assertThat(v).contains("taskId").contains("STRING"));
    assertThat(TraceModelJsonParser.parse(doctored)).as("Gson converts it silently").isNotNull();
  }

  /**
   * A path the table does not know fails the type check, as an unmapped path fails the key walk.
   */
  @Test
  void aPathWithNoExpectedTypeFailsTheTypeCheck() {
    var json = JsonParser.parseString("{\"scopes\":[{\"brandNew\":1}]}");

    assertThat(typeViolations(json, "doctored"))
        .anySatisfy(v -> assertThat(v).contains("scopes[].brandNew").contains("no expected type"));
  }

  /** A golden added to the directory needs a value test here before it counts as covered. */
  @Test
  void everyGoldenHasAValueTest() throws IOException {
    assertThat(goldens().toList())
        .as(
            "golden files in %s with no per-golden value test in AnalyzerJsonContractTest: add"
                + " one, then list the golden in GOLDENS_WITH_A_VALUE_TEST",
            System.getProperty(GOLDEN_DIR_PROPERTY))
        .isNotEmpty()
        .allSatisfy(
            golden ->
                assertThat(GOLDENS_WITH_A_VALUE_TEST)
                    .as("golden %s.json has no value test", golden)
                    .contains(golden));
  }

  /** The "What to Look At" tab for this recording (#445): its line, its name and all its rows. */
  @Test
  void v080FindingsGoldenShowsWhatToLookAt() throws IOException {
    var model = parse("v0.8.0-findings");
    var table = FindingsTable.of(model);

    assertThat(table.line())
        .isEqualTo("4 things to look at in 95 runs. Double-click a row to go to its code.");
    assertThat(table.tabName()).isEqualTo("What to Look At (4)");
    assertThat(table.rows())
        .extracting(r -> String.join(" | ", r.cells()), FindingsTable.Row::problem)
        .containsExactly(
            tuple(
                "order | 6 of 30 runs failed the same way: pay:55 threw RuntimeException:"
                    + " \"declined for ORD-…\" | FindingsFixture:55",
                true),
            tuple(
                "order | stock:79 kept running after a cancel in 2 runs, up to 300.27ms"
                    + " | FindingsFixture:79",
                true),
            tuple(
                "audit | audit:178 failed in 5 of 5 runs and join() did not throw"
                    + " | FindingsFixture:178",
                true),
            tuple(
                "ship | 3 of 30 runs reached the 50.00ms deadline; most often still running then:"
                    + " ship:157 (3 tasks) | FindingsFixture:157",
                true),
            tuple("order | The slowest run took over 302.61ms | ", false),
            tuple("ship | The slowest run took over 50.84ms | ", false),
            tuple(
                "quote | The slowest run took over 1.10ms; the time came down to quote:117 in it"
                    + " | FindingsFixture:117",
                false),
            tuple("quote | 3 of 30 runs had a task fail and another answer | ", false));
    // order-5 is the fifth root: its scope, of 13, comes after the nested ones of the first four
    assertThat(table.rows().get(0).runNumbers()).containsExactly(5, 10, 15, 20, 25, 30);
  }

  /** Recordings of every released version give rows, without a hole in a sentence (#445). */
  @ParameterizedTest
  @MethodSource("goldens")
  void everyGoldenGivesRowsWithoutTheWordNull(String golden) throws IOException {
    var model = parse(golden);
    var table = FindingsTable.of(model);

    assertThat(model.kinds()).isNotEmpty();
    int findings = model.kinds().stream().mapToInt(k -> k.findings().size()).sum();
    assertThat(table.rows()).hasSize(findings);
    assertThat(table.line()).isNotBlank().doesNotContain("null");
    assertThat(table.rows())
        .allSatisfy(
            row -> {
              assertThat(row.cells()).hasSize(3).noneMatch(c -> c.contains("null"));
              assertThat(row.cells().subList(0, 2)).noneMatch(String::isBlank);
              assertThat(row.tooltip()).doesNotContain("null");
              assertThat(row.runNumbers()).isNotEmpty();
            });
  }

  // --- harness ---

  /** {@code expected}, all of it, with the golden's top-level {@code recordingEnd} (#251). */
  private static void assertSameModel(
      PluginTraceModel actual, PluginTraceModel expected, Instant recordingEnd) {
    assertThat(actual.recordingEnd()).isEqualTo(recordingEnd);
    assertSameModel(
        actual,
        new PluginTraceModel(
            expected.scopes(),
            expected.missing(),
            expected.repeatedScopes(),
            recordingEnd,
            expected.kinds(),
            expected.slowCancelNanos()));
  }

  private static void assertSameModel(PluginTraceModel actual, PluginTraceModel expected) {
    // Strict types: Success and Cancelled have no fields, so only their type tells them apart.
    assertThat(actual).usingRecursiveComparison().withStrictTypeChecking().isEqualTo(expected);
    assertThat(actual).isEqualTo(expected);
  }

  private static void collectKeyPaths(JsonElement element, String path, Set<String> paths) {
    if (element.isJsonObject()) {
      for (var entry : element.getAsJsonObject().entrySet()) {
        String child = path.isEmpty() ? entry.getKey() : path + "." + entry.getKey();
        paths.add(child);
        collectKeyPaths(entry.getValue(), child, paths);
      }
    } else if (element.isJsonArray()) {
      for (var item : element.getAsJsonArray()) {
        collectKeyPaths(item, path + "[]", paths);
      }
    }
  }

  /** The names (without {@code .json}) of every golden in the golden directory, sorted. */
  static Stream<String> goldens() throws IOException {
    String dir = System.getProperty(GOLDEN_DIR_PROPERTY);
    assertThat(dir)
        .as("system property %s, set by model/build.gradle.kts", GOLDEN_DIR_PROPERTY)
        .isNotNull();
    try (var files = Files.list(Path.of(dir))) {
      return files
          .map(f -> f.getFileName().toString())
          .filter(n -> n.endsWith(".json"))
          .map(n -> n.substring(0, n.length() - ".json".length()))
          .sorted()
          .toList()
          .stream();
    }
  }

  private static Json jsonType(JsonElement element) {
    if (element.isJsonNull()) return Json.NULL;
    if (element.isJsonObject()) return Json.OBJECT;
    if (element.isJsonArray()) return Json.ARRAY;
    var primitive = element.getAsJsonPrimitive();
    if (primitive.isNumber()) return Json.NUMBER;
    return primitive.isBoolean() ? Json.BOOLEAN : Json.STRING;
  }

  /** One message per value whose JSON type the table does not allow for its path. */
  private static List<String> typeViolations(JsonElement root, String source) {
    var violations = new ArrayList<String>();
    collectTypeViolations(root, "", source, violations);
    return violations;
  }

  private static void collectTypeViolations(
      JsonElement element, String path, String source, List<String> violations) {
    if (!path.isEmpty() && !path.endsWith("[]")) {
      var allowed = EXPECTED_TYPES.get(path);
      if (allowed == null) {
        violations.add(source + ": " + path + " has no expected type");
      } else if (!allowed.contains(jsonType(element))) {
        violations.add(source + ": " + path + " is " + jsonType(element) + ", expected " + allowed);
      }
    }
    if (element.isJsonObject()) {
      for (var entry : element.getAsJsonObject().entrySet()) {
        String child = path.isEmpty() ? entry.getKey() : path + "." + entry.getKey();
        collectTypeViolations(entry.getValue(), child, source, violations);
      }
    } else if (element.isJsonArray()) {
      for (var item : element.getAsJsonArray()) {
        collectTypeViolations(item, path + "[]", source, violations);
      }
    }
  }

  private static PluginTraceModel parse(String golden) throws IOException {
    return TraceModelJsonParser.parse(read(golden));
  }

  private static String read(String golden) throws IOException {
    String dir = System.getProperty(GOLDEN_DIR_PROPERTY);
    assertThat(dir)
        .as("system property %s, set by model/build.gradle.kts", GOLDEN_DIR_PROPERTY)
        .isNotNull();
    return Files.readString(Path.of(dir, golden + ".json"), StandardCharsets.UTF_8);
  }
}
