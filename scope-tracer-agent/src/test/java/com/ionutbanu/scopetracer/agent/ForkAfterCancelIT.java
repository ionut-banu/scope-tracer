package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.analyzer.JfrParser;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A task forked into a scope its joiner already cancelled (#248), recorded by both producers: the
 * agent on plain scopes (no {@code TracedScope} in the JVM) and {@code TracedScope} without the
 * agent. {@link ForkAfterCancelSubject} runs each of its two programs {@value #RUNS} times per
 * producer, in four child JVMs.
 *
 * <p>This is the oracle of #248 kept as a test: in every run the after-cancel task (task 2) has a
 * {@code TaskForked} at or after its scope's {@code ScopeCancelled}, both producers hold the same
 * events, and the analyzer counts nothing missing for that program. For the fork whose own {@code
 * onFork} cancels, the facts CI recorded are pinned, including that the analyzer still counts it as
 * missing (a known false alarm, #260). Each run's {@code task2} line from the subject is logged, so
 * the oracle's numbers are in the build output.
 */
class ForkAfterCancelIT {

  private static final Logger log = LoggerFactory.getLogger(ForkAfterCancelIT.class);
  private static final int RUNS = 20;
  private static final String SUBJECT = ForkAfterCancelSubject.class.getName();
  private static final String PREFIX = "com.ionutbanu.scopetracer.";

  private static final Map<String, Path> recordings = new HashMap<>();

  @BeforeAll
  static void recordEveryProgramWithEveryProducer() throws Exception {
    String agentJar = ChildJvm.agentJar();
    String testClassesDir = ChildJvm.testClassesDir();
    assumeTrue(
        agentJar != null && testClassesDir != null,
        "Skipping agent IT: run 'mvn verify' to build the fat-jar and execute these tests.");
    String core =
        Path.of(TracedScope.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    String withCore = testClassesDir + File.pathSeparator + core;
    for (String program :
        List.of(ForkAfterCancelSubject.AFTER_CANCEL, ForkAfterCancelSubject.ON_FORK)) {
      record("agent", program, List.of("-javaagent:" + agentJar, "-cp", testClassesDir));
      record("traced", program, List.of("-cp", withCore));
    }
  }

  @AfterAll
  static void deleteRecordings() throws Exception {
    for (var jfr : recordings.values()) Files.deleteIfExists(jfr);
  }

  // --- after-cancel: A fails, the owner forks B once the scope is cancelled ---

  /** Per run: B has a {@code TaskForked} and no completion, under both producers alike. */
  @Test
  void bothProducersHoldTheSameEventsForEveryRun() throws Exception {
    var agent = eventsByScope(events("agent", ForkAfterCancelSubject.AFTER_CANCEL));
    var traced = eventsByScope(events("traced", ForkAfterCancelSubject.AFTER_CANCEL));
    assertThat(agent).hasSize(RUNS).isEqualTo(traced);
    agent.forEach(
        (scope, events) ->
            assertThat(events)
                .as(scope)
                .contains("TaskForked:2", "ScopeCancelled:0", "TaskFailed:1")
                .doesNotContain("TaskSucceeded:2", "TaskFailed:2", "TaskCancelled:2"));
  }

  /** The rule's premise, in every run of both producers: B is forked at or after the cancel. */
  @Test
  void theForkAfterCancelIsAtOrAfterTheScopeCancelledInEveryRun() throws Exception {
    for (String producer : List.of("agent", "traced")) {
      var events = events(producer, ForkAfterCancelSubject.AFTER_CANCEL);
      var cancels = timesOf(events, "ScopeCancelled", 0);
      var forks = timesOf(events, "TaskForked", 2);
      assertThat(forks.keySet()).hasSize(RUNS).isEqualTo(cancels.keySet());
      forks.forEach(
          (scopeId, fork) ->
              assertThat(fork)
                  .as("%s: scope %d, B's TaskForked against ScopeCancelled", producer, scopeId)
                  .isAfterOrEqualTo(cancels.get(scopeId)));
    }
  }

  /** The agent's recording, no {@code TracedScope} in its JVM, has nothing missing; nor has B's. */
  @Test
  void theAnalyzerFindsNothingMissingInEitherProducersRecording() throws Exception {
    for (String producer : List.of("agent", "traced")) {
      TraceModel model = JfrParser.parse(recording(producer, ForkAfterCancelSubject.AFTER_CANCEL));
      assertThat(model.scopes()).as(producer).hasSize(RUNS);
      assertThat(model.missingEvents().anyMissing()).as(producer).isFalse();
      assertThat(model.missingEvents().tasksWithoutCompletionInClosedScopes())
          .as(producer)
          .isZero();
      for (ScopeRecord scope : model.scopes()) {
        TaskRecord b = task2(scope);
        assertThat(b.completionTime()).isNull();
        assertThat(b.threadName()).isNull();
        assertThat(b.threadId()).isEqualTo(-1L);
        assertThat(scope.notStartedAfterCancel(b)).isTrue();
      }
    }
  }

  // --- on-fork: the joiner cancels in onFork for the second fork ---

  /** Both producers hold the same events for the fork whose own {@code onFork} cancels. */
  @Test
  void bothProducersHoldTheSameEventsForTheForkThatCancels() throws Exception {
    var agent = eventsByScope(events("agent", ForkAfterCancelSubject.ON_FORK));
    var traced = eventsByScope(events("traced", ForkAfterCancelSubject.ON_FORK));
    assertThat(agent).hasSize(RUNS).isEqualTo(traced);
    agent.forEach(
        (scope, events) ->
            assertThat(events).as(scope).contains("TaskForked:2", "ScopeCancelled:0"));
  }

  /**
   * The fork whose own {@code onFork} makes the joiner cancel, as CI recorded it under both
   * producers (40 of 40 runs, #248): it has a {@code TaskForked} and no completion, because the JDK
   * does not start it, and its {@code TaskForked} is before the {@code ScopeCancelled}, because
   * both producers emit it before the JDK calls {@code onFork}. So the analyzer counts it as
   * missing, one per run, although nothing was dropped. This pins today's known false alarm (#260);
   * a fix for it changes the count here.
   */
  @Test
  void theForkThatCancelsHasNoCompletionAndIsStillCountedAsMissing() throws Exception {
    for (String producer : List.of("agent", "traced")) {
      var events = events(producer, ForkAfterCancelSubject.ON_FORK);
      var cancels = timesOf(events, "ScopeCancelled", 0);
      var forks = timesOf(events, "TaskForked", 2);
      assertThat(forks).as("%s: task 2's TaskForked", producer).hasSize(RUNS);
      assertThat(cancels.keySet()).as(producer).isEqualTo(forks.keySet());
      for (String type : List.of("TaskSucceeded", "TaskFailed", "TaskCancelled")) {
        assertThat(timesOf(events, type, 2)).as("%s: task 2's %s", producer, type).isEmpty();
      }
      forks.forEach(
          (scopeId, fork) ->
              assertThat(fork)
                  .as("%s: scope %d, task 2's TaskForked against ScopeCancelled", producer, scopeId)
                  .isBefore(cancels.get(scopeId)));

      TraceModel model = JfrParser.parse(recording(producer, ForkAfterCancelSubject.ON_FORK));
      assertThat(model.missingEvents().tasksWithoutCompletionInClosedScopes())
          .as("%s: tasks counted missing", producer)
          .isEqualTo(RUNS);
    }
  }

  // --- helpers ---

  private static void record(String producer, String program, List<String> jvmArgs)
      throws Exception {
    Path jfr = Files.createTempFile("fork-after-cancel-" + producer + "-" + program + "-", ".jfr");
    recordings.put(producer + "/" + program, jfr);
    var command = new ArrayList<String>();
    command.add(ChildJvm.javaHome().resolve("bin").resolve("java").toString());
    command.addAll(ChildJvm.previewFlags());
    command.addAll(jvmArgs);
    command.addAll(List.of(SUBJECT, jfr.toString(), producer, program, String.valueOf(RUNS)));
    var proc = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(proc.getInputStream().readAllBytes());
    int exitCode = proc.waitFor();
    // The subject's per-run task2 lines are the oracle's numbers (#248): kept in the test output.
    output
        .lines()
        .filter(l -> l.startsWith("task2 "))
        .forEach(l -> log.info("{} {}: {}", producer, program, l));
    if (exitCode != 0) {
      fail(
          SUBJECT
              + " ("
              + producer
              + ", "
              + program
              + ") exited with "
              + exitCode
              + ":\n"
              + output);
    }
  }

  private static Path recording(String producer, String program) {
    return recordings.get(producer + "/" + program);
  }

  private static List<RecordedEvent> events(String producer, String program) throws Exception {
    return RecordingFile.readAllEvents(recording(producer, program)).stream()
        .filter(e -> e.getEventType().getName().startsWith(PREFIX))
        .toList();
  }

  /** Per scope name, its events as {@code Type:taskId}, sorted. */
  private static Map<String, List<String>> eventsByScope(List<RecordedEvent> events) {
    var byScope = new TreeMap<String, List<String>>();
    for (var e : events) {
      byScope
          .computeIfAbsent(e.getString("scopeName"), k -> new ArrayList<>())
          .add(e.getEventType().getName().substring(PREFIX.length()) + ":" + e.getLong("taskId"));
    }
    byScope.values().forEach(l -> l.sort(null));
    return byScope;
  }

  /** Per {@code scopeId}, the start time of its event of {@code type} for {@code taskId}. */
  private static Map<Long, Instant> timesOf(List<RecordedEvent> events, String type, long taskId) {
    var times = new TreeMap<Long, Instant>();
    for (var e : events) {
      if (e.getEventType().getName().equals(PREFIX + type) && e.getLong("taskId") == taskId) {
        times.put(e.getLong("scopeId"), e.getStartTime());
      }
    }
    return times;
  }

  private static TaskRecord task2(ScopeRecord scope) {
    return scope.tasks().stream()
        .filter(t -> t.taskId() == 2)
        .findFirst()
        .orElseThrow(() -> new AssertionError("no task 2 in " + scope.name()));
  }
}
