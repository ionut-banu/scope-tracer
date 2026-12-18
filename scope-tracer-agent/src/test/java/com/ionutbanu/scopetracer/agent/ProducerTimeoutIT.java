package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.analyzer.HtmlRenderer;
import com.ionutbanu.scopetracer.analyzer.JfrParser;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Scope timeouts (#66) from both producers, against the JDK's own behaviour. Runs {@link
 * ProducerTimeoutSubject} in three child JVMs: with {@code -javaagent} on plain scopes, with {@code
 * TracedScope} and no agent, and with plain scopes and no agent. The agent records {@code
 * ScopeOpened.timeoutNanos} and a {@code ScopeCancelled} with cause {@code timeout} for every scope
 * the timeout cancelled, once, at or before the first {@code TaskCancelled}; {@code TracedScope}
 * records {@code timeoutNanos} 0 and no timeout cause (it has no way to see the timeout, spec §2);
 * the plain run records nothing; all three print the same behaviour.
 */
class ProducerTimeoutIT {

  private static final String SUBJECT = ProducerTimeoutSubject.class.getName();
  private static final String PREFIX = "com.ionutbanu.scopetracer.";
  private static final String SCOPE_CANCELLED = PREFIX + "ScopeCancelled";
  private static final String SCOPE_OPENED = PREFIX + "ScopeOpened";
  private static final String TASK_CANCELLED = PREFIX + "TaskCancelled";
  private static final int RUNS = ProducerTimeoutSubject.RUNS;
  private static final long TIMEOUT_NANOS = ProducerTimeoutSubject.TIMEOUT.toNanos();

  private static List<RecordedEvent> agent;
  private static List<RecordedEvent> traced;
  private static List<RecordedEvent> plain;
  private static TraceModel agentModel;
  private static String agentOut;
  private static String tracedOut;
  private static String plainOut;

  @BeforeAll
  static void runEveryProducer() throws Exception {
    String agentJar = ChildJvm.agentJar();
    String testClassesDir = ChildJvm.testClassesDir();
    assumeTrue(
        agentJar != null && testClassesDir != null,
        "Skipping agent IT: run 'mvn verify' to build the fat-jar and execute these tests.");
    String core =
        Path.of(TracedScope.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    String withCore = testClassesDir + File.pathSeparator + core;

    Path agentJfr = Files.createTempFile("timeout-agent-", ".jfr");
    Path tracedJfr = Files.createTempFile("timeout-traced-", ".jfr");
    Path plainJfr = Files.createTempFile("timeout-plain-", ".jfr");
    try {
      agentOut = run(List.of("-javaagent:" + agentJar, "-cp", testClassesDir), agentJfr, "agent");
      tracedOut = run(List.of("-cp", withCore), tracedJfr, "traced");
      plainOut = run(List.of("-cp", withCore), plainJfr, "plain");
      agent = RecordingFile.readAllEvents(agentJfr);
      traced = RecordingFile.readAllEvents(tracedJfr);
      plain = RecordingFile.readAllEvents(plainJfr);
      agentModel = JfrParser.parse(agentJfr);
    } finally {
      Files.deleteIfExists(agentJfr);
      Files.deleteIfExists(tracedJfr);
      Files.deleteIfExists(plainJfr);
    }
  }

  @Test
  void theThreeProducersBehaveTheSame() {
    assertThat(lines(tracedOut)).containsExactlyInAnyOrderElementsOf(lines(agentOut));
    assertThat(lines(plainOut)).containsExactlyInAnyOrderElementsOf(lines(agentOut));
    assertThat(lines(agentOut))
        .contains("scope=c cancelledBeforeClose=true close=IllegalStateException");
    assertThat(lines(agentOut)).contains("scope=a2 join=returned cancelled=true");
  }

  @Test
  void theAgentRecordsOneTimeoutCauseForEveryScopeTheTimeoutCancelled() {
    var causes = causesByName(agent);
    for (int i = 1; i <= RUNS; i++) {
      assertThat(causes).containsEntry(String.format("a-%02d", i), List.of("timeout"));
    }
    assertThat(causes)
        .containsEntry("a2", List.of("timeout"))
        .containsEntry("c", List.of("timeout"))
        .containsEntry("g0", List.of("timeout"))
        .containsEntry("gn", List.of("timeout"))
        // the joiner cancelled first: the timer never fires
        .containsEntry("d", List.of("joiner"))
        .containsEntry("none", List.of());
  }

  @Test
  void theTimeoutEventComesAtOrBeforeTheFirstTaskCancelled() {
    var firstTaskCancelled = new TreeMap<Long, RecordedEvent>();
    for (var e : ofType(agent, TASK_CANCELLED)) {
      firstTaskCancelled.merge(
          e.getLong("scopeId"), e, (x, y) -> x.getStartTime().isBefore(y.getStartTime()) ? x : y);
    }
    for (var cancelled : ofType(agent, SCOPE_CANCELLED)) {
      if (!"timeout".equals(cancelled.getString("cause"))) continue;
      var task = firstTaskCancelled.get(cancelled.getLong("scopeId"));
      if (task == null) continue;
      assertThat(cancelled.getStartTime())
          .as(cancelled.getString("scopeName"))
          .isBeforeOrEqualTo(task.getStartTime());
    }
  }

  @Test
  void timeoutNanosIsRecordedByTheAgentAndZeroByTracedScope() {
    var fromAgent = timeoutNanosByName(agent);
    for (int i = 1; i <= RUNS; i++) {
      assertThat(fromAgent).containsEntry(String.format("a-%02d", i), TIMEOUT_NANOS);
    }
    assertThat(fromAgent)
        .containsEntry("a2", TIMEOUT_NANOS)
        .containsEntry("c", TIMEOUT_NANOS)
        .containsEntry("d", ProducerTimeoutSubject.LONG.toNanos())
        .containsEntry("g0", -1L)
        .containsEntry("gn", -1L)
        .containsEntry("none", 0L);
    assertThat(timeoutNanosByName(traced).values()).containsOnly(0L);
    assertThat(causesByName(traced).values())
        .allSatisfy(c -> assertThat(c).doesNotContain("timeout"));
    assertThat(plain).noneMatch(e -> e.getEventType().getName().startsWith(PREFIX));
  }

  @Test
  void theAnalyzerAndTheReportShowTheTimeout() {
    var scope =
        agentModel.scopes().stream().filter(s -> "a-01".equals(s.name())).findFirst().orElseThrow();
    assertThat(scope.timeout()).isEqualTo(Duration.ofMillis(50));
    assertThat(scope.cancelCause()).isEqualTo("timeout");
    var zero =
        agentModel.scopes().stream().filter(s -> "g0".equals(s.name())).findFirst().orElseThrow();
    assertThat(zero.timeout()).isEqualTo(Duration.ZERO);
    var none =
        agentModel.scopes().stream().filter(s -> "none".equals(s.name())).findFirst().orElseThrow();
    assertThat(none.timeout()).isNull();

    var html = HtmlRenderer.render(agentModel);
    assertThat(html).contains("(timed out)");
    // a 60 s deadline of a scope that closed within a second is past its close: no marker
    assertThat(html).doesNotContain("deadline +1m");
  }

  // --- helpers ---

  private static Map<String, Long> timeoutNanosByName(List<RecordedEvent> events) {
    var byName = new TreeMap<String, Long>();
    for (var e : ofType(events, SCOPE_OPENED)) {
      assertThat(e.hasField("timeoutNanos")).isTrue();
      byName.put(e.getString("scopeName"), e.getLong("timeoutNanos"));
    }
    return byName;
  }

  private static Map<String, List<String>> causesByName(List<RecordedEvent> events) {
    var byName = new TreeMap<String, List<String>>();
    for (var e : ofType(events, SCOPE_OPENED)) {
      byName.putIfAbsent(e.getString("scopeName"), new ArrayList<>());
    }
    for (var e : ofType(events, SCOPE_CANCELLED)) {
      byName
          .computeIfAbsent(e.getString("scopeName"), k -> new ArrayList<>())
          .add(e.getString("cause"));
    }
    return byName;
  }

  private static List<String> lines(String out) {
    return out.lines().filter(l -> l.startsWith("scope=")).toList();
  }

  private static List<RecordedEvent> ofType(List<RecordedEvent> events, String type) {
    return events.stream().filter(e -> e.getEventType().getName().equals(type)).toList();
  }

  private static String run(List<String> jvmArgs, Path jfrOut, String mode) throws Exception {
    var command = new ArrayList<String>();
    command.add(ChildJvm.javaHome().resolve("bin").resolve("java").toString());
    command.addAll(ChildJvm.previewFlags());
    command.addAll(jvmArgs);
    command.add(SUBJECT);
    command.add(jfrOut.toString());
    command.add(mode);
    var proc = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(proc.getInputStream().readAllBytes());
    int exitCode = proc.waitFor();
    if (exitCode != 0) {
      fail("ProducerTimeoutSubject (" + mode + ") exited with " + exitCode + ":\n" + output);
    }
    return output;
  }
}
