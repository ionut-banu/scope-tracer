package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The trace reports what the JDK did with a task that throws an {@link Error} or its own {@link
 * InterruptedException}, and with a {@code fork()} that throws (#91; spec §1, "The trace describes
 * what the JDK did"), the same under both producers, and tracing changes no outcome.
 *
 * <p>Runs {@link ProducerOutcomeSubject} three times, each in its own child JVM: with {@code
 * -javaagent} on plain scopes, with {@code TracedScope} and no agent, and plain with neither. The
 * plain run is the oracle for every outcome.
 */
class ProducerOutcomeIT {

  private static final String PREFIX = "com.ionutbanu.scopetracer.";
  private static final int SCOPES = 10;

  /** What one run printed and, for the two producers, recorded per scope name (task events). */
  record Run(List<String> outcomes, TreeMap<String, List<RecordedEvent>> events) {}

  private static Run agent;
  private static Run traced;
  private static Run plain;

  @BeforeAll
  static void runAllThree() throws Exception {
    String agentJar = ChildJvm.agentJar();
    String testClassesDir = ChildJvm.testClassesDir();
    assumeTrue(
        agentJar != null && testClassesDir != null,
        "Skipping agent IT: run 'mvn verify' to build the fat-jar and execute these tests.");
    String core =
        Path.of(TracedScope.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();

    agent = run(List.of("-javaagent:" + agentJar, "-cp", testClassesDir), "agent");
    traced = run(List.of("-cp", testClassesDir + File.pathSeparator + core), "traced");
    plain = run(List.of("-cp", testClassesDir + File.pathSeparator + core), "plain");
  }

  /** Every scope's outcome, every {@code fork()} that threw included, is the untraced one. */
  @Test
  void tracingChangesNoOutcome() {
    assertThat(plain.outcomes()).hasSize(SCOPES);
    assertThat(agent.outcomes()).isEqualTo(plain.outcomes());
    assertThat(traced.outcomes()).isEqualTo(plain.outcomes());
  }

  /** What the JDK did, from the plain run: the oracle the recorded events are checked against. */
  @Test
  void theJdkFailsAnErrorAndAnUncancelledInterruptAndRefusesTheForks() {
    assertThat(plain.outcomes())
        .contains(
            "error-default=threw java.util.concurrent.ExecutionException caused by"
                + " java.lang.AssertionError",
            "error-allUntil=returned FAILED:java.lang.AssertionError",
            "own-interrupt=returned FAILED:java.lang.InterruptedException",
            "own-interrupt-cancels=threw java.util.concurrent.ExecutionException caused by"
                + " java.lang.InterruptedException",
            "fork-after-join=threw java.lang.IllegalStateException",
            "fork-not-owner=threw java.lang.WrongThreadException",
            "fork-rejected=threw java.util.concurrent.RejectedExecutionException");
  }

  /** Per scope, the sorted task event types each producer recorded. */
  @Test
  void bothProducersRecordWhatTheJdkDid() {
    var expected =
        Map.ofEntries(
            Map.entry("error-default", List.of("TaskFailed", "TaskForked")),
            Map.entry("error-allUntil", List.of("TaskFailed", "TaskForked")),
            Map.entry("own-interrupt", List.of("TaskFailed", "TaskForked")),
            Map.entry(
                "own-interrupt-cancels",
                List.of("TaskCancelled", "TaskFailed", "TaskForked", "TaskForked")),
            Map.entry(
                "cancelled-by-sibling",
                List.of("TaskCancelled", "TaskFailed", "TaskForked", "TaskForked")),
            Map.entry(
                "wrapped-after-cancel",
                List.of("TaskFailed", "TaskFailed", "TaskForked", "TaskForked")),
            Map.entry("timeout", List.of("TaskCancelled", "TaskForked")),
            Map.entry("fork-after-join", List.of("TaskForked", "TaskSucceeded")),
            Map.entry(
                "fork-not-owner",
                List.of("TaskForked", "TaskForked", "TaskSucceeded", "TaskSucceeded")),
            Map.entry("fork-rejected", List.<String>of()));
    for (var run : List.of(agent, traced)) {
      for (var e : expected.entrySet()) {
        assertThat(types(run, e.getKey())).as(e.getKey()).isEqualTo(e.getValue());
      }
    }
    assertThat(types(agent)).isEqualTo(types(traced));
  }

  /** The failures carry the thrown class: an {@code Error}, or the task's own interrupt. */
  @Test
  void theFailuresCarryTheThrownClass() {
    for (var run : List.of(agent, traced)) {
      assertThat(failedTypes(run, "error-default")).containsExactly("java.lang.AssertionError");
      assertThat(failedTypes(run, "error-allUntil")).containsExactly("java.lang.AssertionError");
      assertThat(failedTypes(run, "own-interrupt"))
          .containsExactly("java.lang.InterruptedException");
      // Task 1 threw its own InterruptedException first, and that cancelled the scope.
      var own = failed(run, "own-interrupt-cancels");
      assertThat(own).hasSize(1);
      assertThat(own.get(0).getLong("taskId")).isEqualTo(1);
      assertThat(own.get(0).getString("exceptionType")).isEqualTo("java.lang.InterruptedException");
      assertThat(failedTypes(run, "wrapped-after-cancel"))
          .containsExactlyInAnyOrder(
              "java.lang.IllegalStateException", "java.lang.IllegalArgumentException");
    }
  }

  /** A refused fork leaves no gap: the owner's forks are 1..n. */
  @Test
  void aRefusedForkRecordsNoForkAndLeavesNoGap() {
    for (var run : List.of(agent, traced)) {
      assertThat(forkIds(run, "fork-after-join")).containsExactly(1L);
      assertThat(forkIds(run, "fork-not-owner")).containsExactly(1L, 2L);
      assertThat(forkIds(run, "fork-rejected")).isEmpty();
    }
  }

  // --- harness ---

  private static List<String> types(Run run, String scope) {
    return run.events().getOrDefault(scope, List.of()).stream()
        .map(e -> e.getEventType().getName().substring(PREFIX.length()))
        .sorted()
        .toList();
  }

  private static TreeMap<String, List<String>> types(Run run) {
    var types = new TreeMap<String, List<String>>();
    run.events().keySet().forEach(scope -> types.put(scope, types(run, scope)));
    return types;
  }

  private static List<RecordedEvent> failed(Run run, String scope) {
    return run.events().getOrDefault(scope, List.of()).stream()
        .filter(e -> e.getEventType().getName().equals(PREFIX + "TaskFailed"))
        .toList();
  }

  private static List<String> failedTypes(Run run, String scope) {
    return failed(run, scope).stream().map(e -> e.getString("exceptionType")).toList();
  }

  private static List<Long> forkIds(Run run, String scope) {
    return run.events().getOrDefault(scope, List.of()).stream()
        .filter(e -> e.getEventType().getName().equals(PREFIX + "TaskForked"))
        .map(e -> e.getLong("taskId"))
        .sorted()
        .toList();
  }

  private static Run run(List<String> jvmArgs, String mode)
      throws IOException, InterruptedException {
    Path jfr = Files.createTempFile("producer-outcome-" + mode + "-", ".jfr");
    try {
      var command = new ArrayList<String>();
      command.add(ChildJvm.javaHome().resolve("bin").resolve("java").toString());
      command.addAll(ChildJvm.previewFlags());
      command.addAll(jvmArgs);
      command.add(ProducerOutcomeSubject.class.getName());
      command.add(jfr.toString());
      command.add(mode);
      var proc = new ProcessBuilder(command).redirectErrorStream(true).start();
      String output = new String(proc.getInputStream().readAllBytes());
      int exitCode = proc.waitFor();
      if (exitCode != 0) {
        fail("ProducerOutcomeSubject (" + mode + ") exited with " + exitCode + ":\n" + output);
      }
      var outcomes = new ArrayList<String>();
      for (String line : output.lines().toList()) {
        if (line.startsWith("outcome ")) outcomes.add(line.substring("outcome ".length()));
      }
      var events = new TreeMap<String, List<RecordedEvent>>();
      if (!mode.equals("plain")) {
        for (var e : RecordingFile.readAllEvents(jfr)) {
          if (e.getEventType().getName().startsWith(PREFIX + "Task")) {
            events.computeIfAbsent(e.getString("scopeName"), k -> new ArrayList<>()).add(e);
          }
        }
      }
      return new Run(outcomes, events);
    } finally {
      Files.deleteIfExists(jfr);
    }
  }
}
