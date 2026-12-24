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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
          "repeatedScopes[].tasks[].callSite.line");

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
          Map.entry("repeatedScopes[].tasks[].callSite.line", NUMBER_OR_NULL));

  /** The {@code missing} object of a recording with nothing missing: six zeros. */
  private static final PluginMissingEvents NOTHING_MISSING =
      new PluginMissingEvents(0, 0, 0, 0, 0, 0);

  /** The {@code repeatedScopes} of a recording with no scope key twice: an empty list (#263). */
  private static final List<PluginRepeatedScope> NO_GROUPS = List.of();

  /**
   * The goldens that have a value test in this class: {@code v0.1.0}, {@code v0.2.0}, {@code
   * v0.6.0}, {@code v0.7.0-cancelled}, {@code v0.7.0-repeated}, {@code v0.7.0-joiners}, {@code
   * v0.7.0-cancel-cause}, {@code v0.8.0-findings}. A golden in the directory that is not listed
   * fails {@link #everyGoldenHasAValueTest}.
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
          "v0.8.0-findings");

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
            NO_GROUPS);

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
            NO_GROUPS);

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
            NO_GROUPS);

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
        longOrNull(raw.get("timeoutNanos")));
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
        .allSatisfy(v -> assertThat(v).contains("repeatedScopes[].instances").contains("STRING"));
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
        .singleElement()
        .asString()
        .contains("scopes[].tasks[].callSite.line")
        .contains("STRING");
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

  // --- harness ---

  /** {@code expected} with the golden's top-level {@code recordingEnd} (#251). */
  private static void assertSameModel(
      PluginTraceModel actual, PluginTraceModel expected, Instant recordingEnd) {
    assertThat(actual.recordingEnd()).isEqualTo(recordingEnd);
    assertSameModel(
        actual,
        new PluginTraceModel(
            expected.scopes(), expected.missing(), expected.repeatedScopes(), recordingEnd));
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
