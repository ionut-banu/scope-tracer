package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The agent and {@code TracedScope} emit {@code ScopeCancelled} by the same rule (#65; spec §1,
 * "The agent and TracedScope emit the same events"), and neither changes what the joiner does.
 *
 * <p>Runs {@link ProducerCancelSubject} in three child JVMs: with {@code -javaagent} on plain
 * scopes, with {@code TracedScope} and no agent, and with plain scopes and no agent. The first two
 * record; per scope name they must hold the same number of {@code ScopeCancelled}, each the
 * expected one, and both recordings the two invariants: at most one {@code ScopeCancelled} per
 * {@code scopeId}, at or before every {@code TaskCancelled} the cancellation caused. No task of the
 * subject throws {@code InterruptedException} on its own, so here that is every {@code
 * TaskCancelled} of the scope. All three must print the same {@code counting=} and {@code
 * throwing=} lines.
 */
class ProducerCancelIT {

  private static final String SUBJECT = ProducerCancelSubject.class.getName();
  private static final String PREFIX = "com.ionutbanu.scopetracer.";
  private static final String SCOPE_CANCELLED = PREFIX + "ScopeCancelled";
  private static final String TASK_CANCELLED = PREFIX + "TaskCancelled";

  private static List<RecordedEvent> agent;
  private static List<RecordedEvent> traced;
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

    Path agentJfr = Files.createTempFile("producer-cancel-agent-", ".jfr");
    Path tracedJfr = Files.createTempFile("producer-cancel-traced-", ".jfr");
    Path plainJfr = Files.createTempFile("producer-cancel-plain-", ".jfr");
    try {
      agentOut = run(List.of("-javaagent:" + agentJar, "-cp", testClassesDir), agentJfr, "agent");
      tracedOut = run(List.of("-cp", withCore), tracedJfr, "traced");
      plainOut = run(List.of("-cp", withCore), plainJfr, "plain");
      agent = RecordingFile.readAllEvents(agentJfr);
      traced = RecordingFile.readAllEvents(tracedJfr);
    } finally {
      Files.deleteIfExists(agentJfr);
      Files.deleteIfExists(tracedJfr);
      Files.deleteIfExists(plainJfr);
    }
  }

  @Test
  void bothProducersRecordTheSameScopeCancelledPerScopeName() {
    var fromAgent = cancelsByName(agent);
    var fromTraced = cancelsByName(traced);
    assertThat(fromAgent).isEqualTo(fromTraced);
    assertThat(fromAgent)
        .containsEntry(ProducerCancelSubject.FAIL_FAST, 1)
        .containsEntry(ProducerCancelSubject.ANY, 1)
        .containsEntry(ProducerCancelSubject.QUORUM, 1)
        .containsEntry(ProducerCancelSubject.NONE, 0)
        .containsEntry(ProducerCancelSubject.TWO_FAILURES, 1)
        .containsEntry(ProducerCancelSubject.NESTED_OUTER, 0)
        .containsEntry(ProducerCancelSubject.NESTED_INNER, 1);
  }

  @Test
  void bothRecordingsKeepTheInvariants() {
    assertInvariants(agent, "agent");
    assertInvariants(traced, "TracedScope");
  }

  /** The scope's own name and taskId 0, on both producers. */
  @Test
  void scopeCancelledIsAScopeLevelEvent() {
    for (var events : List.of(agent, traced)) {
      assertThat(ofType(events, SCOPE_CANCELLED))
          .isNotEmpty()
          .allSatisfy(
              e -> {
                assertThat(e.getLong("taskId")).isZero();
                assertThat(e.getString("scopeName")).isNotBlank();
                assertThat(e.getString("threadName")).isNotNull();
              });
    }
  }

  /** A counting joiner and a throwing joiner see and do the same under every producer. */
  @Test
  void joinersBehaveTheSameUnderThePlainScopeTheAgentAndTracedScope() {
    var plain = lines(plainOut);
    assertThat(plain).hasSize(2);
    assertThat(plain.get(0)).contains("onFork=3").contains("FAILED");
    assertThat(lines(agentOut)).isEqualTo(plain);
    assertThat(lines(tracedOut)).isEqualTo(plain);
  }

  /** The throwing joiner's scope is not cancelled by its joiner: no event from either producer. */
  @Test
  void joinerWhoseOnCompleteThrowsEmitsNoScopeCancelled() {
    assertThat(cancelsByName(agent)).containsEntry("throwing", 0);
    assertThat(cancelsByName(traced)).containsEntry("throwing", 0);
  }

  // --- helpers ---

  /** The subject's {@code counting=} and {@code throwing=} lines, in order. */
  private static List<String> lines(String out) {
    return out.lines().filter(l -> l.startsWith("counting=") || l.startsWith("throwing=")).toList();
  }

  /** Per scope name (from its {@code ScopeOpened}), the number of {@code ScopeCancelled}. */
  private static Map<String, Integer> cancelsByName(List<RecordedEvent> events) {
    var byName = new TreeMap<String, Integer>();
    for (var e : ofType(events, PREFIX + "ScopeOpened")) {
      byName.putIfAbsent(e.getString("scopeName"), 0);
    }
    for (var e : ofType(events, SCOPE_CANCELLED)) {
      byName.merge(e.getString("scopeName"), 1, Integer::sum);
    }
    return byName;
  }

  /**
   * At most one {@code ScopeCancelled} per {@code scopeId}, at or before every {@code
   * TaskCancelled} of that scope: in this subject every one of them is caused by the cancel.
   */
  static void assertInvariants(List<RecordedEvent> events, String producer) {
    var cancels = new TreeMap<Long, List<Instant>>();
    for (var e : ofType(events, SCOPE_CANCELLED)) {
      cancels.computeIfAbsent(e.getLong("scopeId"), k -> new ArrayList<>()).add(e.getStartTime());
    }
    cancels.forEach(
        (id, times) ->
            assertThat(times).as("%s: ScopeCancelled of scope %d", producer, id).hasSize(1));
    for (var e : ofType(events, TASK_CANCELLED)) {
      var times = cancels.get(e.getLong("scopeId"));
      if (times == null) continue;
      assertThat(e.getStartTime())
          .as(
              "%s: TaskCancelled of scope %d task %d",
              producer, e.getLong("scopeId"), e.getLong("taskId"))
          .isAfterOrEqualTo(times.get(0));
    }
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
      fail("ProducerCancelSubject (" + mode + ") exited with " + exitCode + ":\n" + output);
    }
    return output;
  }
}
