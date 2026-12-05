package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.analyzer.HtmlRenderer;
import com.ionutbanu.scopetracer.analyzer.JfrParser;
import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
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
import java.util.concurrent.TimeUnit;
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
 * onFork} cancels, the facts CI recorded are pinned, and the analyzer counts nothing missing for it
 * either (#260), whose rule's premise is checked here in every run: an {@code onFork} cancel is on
 * the owner's thread, an {@code onComplete} cancel is not. Each run's {@code task2} line from the
 * subject is logged, so the oracle's numbers are in the build output.
 */
class ForkAfterCancelIT {

  private static final Logger log = LoggerFactory.getLogger(ForkAfterCancelIT.class);
  private static final int RUNS = 20;
  private static final int RACE_RUNS = 256;
  private static final String SUBJECT = ForkAfterCancelSubject.class.getName();
  private static final String PREFIX = "com.ionutbanu.scopetracer.";

  private static final Map<String, Path> recordings = new HashMap<>();

  /** Per producer, the race program's scope name to whether task 2's body ran: the JDK's side. */
  private static final Map<String, Map<String, Boolean>> raceRan = new HashMap<>();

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
      record("agent", program, RUNS, List.of("-javaagent:" + agentJar, "-cp", testClassesDir));
      record("traced", program, RUNS, List.of("-cp", withCore));
    }
    record(
        "agent",
        ForkAfterCancelSubject.RACE,
        RACE_RUNS,
        List.of("-javaagent:" + agentJar, "-cp", testClassesDir));
    record("traced", ForkAfterCancelSubject.RACE, RACE_RUNS, List.of("-cp", withCore));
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
        assertThat(scope.tasks()).as(scope.name()).noneMatch(scope::cancelledByItsOwnFork);
      }
    }
  }

  // --- the premise of #260's rule, in both programs ---

  /**
   * In every run of both producers, the on-fork scope's {@code ScopeCancelled} is on the thread of
   * its {@code ScopeOpened}, the owner's, because the JDK calls {@code onFork} inside {@code
   * fork()}; the after-cancel scope's, an {@code onComplete} cancel under the default joiner, is on
   * the failing task's thread and not the owner's. Read from the raw events.
   */
  @Test
  void anOnForkCancelIsOnTheOwnersThreadAndAnOnCompleteCancelIsNot() throws Exception {
    for (String producer : List.of("agent", "traced")) {
      var onFork = events(producer, ForkAfterCancelSubject.ON_FORK);
      var onForkOpens = threadsOf(onFork, "ScopeOpened");
      var onForkCancels = threadsOf(onFork, "ScopeCancelled");
      assertThat(onForkCancels.keySet())
          .as("%s: on-fork scopes with a ScopeCancelled", producer)
          .hasSize(RUNS)
          .isEqualTo(onForkOpens.keySet());
      onForkCancels.forEach(
          (scopeId, thread) ->
              assertThat(thread)
                  .as("%s: on-fork scope %d, ScopeCancelled's thread", producer, scopeId)
                  .isEqualTo(onForkOpens.get(scopeId)));

      var afterCancel = events(producer, ForkAfterCancelSubject.AFTER_CANCEL);
      var afterCancelOpens = threadsOf(afterCancel, "ScopeOpened");
      var afterCancelCancels = threadsOf(afterCancel, "ScopeCancelled");
      assertThat(afterCancelCancels.keySet())
          .as("%s: after-cancel scopes with a ScopeCancelled", producer)
          .hasSize(RUNS)
          .isEqualTo(afterCancelOpens.keySet());
      afterCancelCancels.forEach(
          (scopeId, thread) ->
              assertThat(thread)
                  .as("%s: after-cancel scope %d, ScopeCancelled's thread", producer, scopeId)
                  .isNotEqualTo(afterCancelOpens.get(scopeId)));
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
            assertThat(events)
                .as(scope)
                .contains("TaskForked:1", "TaskCancelled:1", "TaskForked:2", "ScopeCancelled:0"));
  }

  /**
   * The fork whose own {@code onFork} makes the joiner cancel, as CI recorded it under both
   * producers (40 of 40 runs, #248): it has a {@code TaskForked} and no completion, because the JDK
   * does not start it, and its {@code TaskForked} is before the {@code ScopeCancelled}, because
   * both producers emit it before the JDK calls {@code onFork}. The analyzer takes it for the fork
   * that cancelled ({@code ScopeRecord.cancelledByItsOwnFork}, #260) and counts nothing missing,
   * the same for both producers.
   */
  @Test
  void theForkThatCancelsHasNoCompletionAndIsNotCountedAsMissing() throws Exception {
    var counts = new HashMap<String, MissingEvents>();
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
      assertThat(model.scopes()).as(producer).hasSize(RUNS);
      assertThat(model.missingEvents().tasksWithoutCompletionInClosedScopes())
          .as("%s: tasks counted missing", producer)
          .isZero();
      assertThat(model.missingEvents().anyMissing()).as(producer).isFalse();
      for (ScopeRecord scope : model.scopes()) {
        TaskRecord cancelling = task2(scope);
        assertThat(cancelling.completionTime()).as(scope.name()).isNull();
        assertThat(cancelling.threadId()).as(scope.name()).isEqualTo(-1L);
        assertThat(scope.cancelledByItsOwnFork(cancelling)).as(scope.name()).isTrue();
        assertThat(scope.tasks())
            .as(scope.name())
            .filteredOn(scope::cancelledByItsOwnFork)
            .containsExactly(cancelling);
      }
      counts.put(producer, model.missingEvents());
    }
    assertThat(counts.get("agent")).isEqualTo(counts.get("traced")).isEqualTo(MissingEvents.NONE);
  }

  /**
   * The on-fork recording of each producer, as the report and the CLI show it: no notice, no
   * warning about tasks without a completion event; task 2 drawn as before (no outcome, thread
   * {@code <unknown>}, no after-cancel text), and task 1 keeps its {@code TaskCancelled} and a
   * plain {@code cancelled}, naming no task (#267).
   */
  @Test
  void theOnForkReportHasNoNoticeAndTheCliNoWarning() throws Exception {
    String analyzerJar = System.getProperty("analyzerExecutableJar", "");
    assertThat(analyzerJar).as("the analyzerExecutableJar property").isNotBlank();
    assertThat(Path.of(analyzerJar)).as("the analyzer's -executable jar").exists();
    for (String producer : List.of("agent", "traced")) {
      Path jfr = recording(producer, ForkAfterCancelSubject.ON_FORK);
      TraceModel model = JfrParser.parse(jfr);
      String html = HtmlRenderer.render(model);
      assertThat(html)
          .as(producer)
          .doesNotContain("recording-notice")
          .doesNotContain("cancelled ← #1");
      for (ScopeRecord scope : model.scopes()) {
        assertThat(task1(scope).outcome())
            .as(scope.name())
            .isInstanceOf(TaskOutcome.Cancelled.class);
        assertThat(row(html, scope, 1)).as(scope.name()).contains("cancelled ← #2</span>");
        assertThat(row(html, scope, 2))
            .as(scope.name())
            .contains("<td>&lt;unknown&gt;</td>")
            .contains("never started: its fork cancelled the scope")
            .doesNotContain("outcome-cancelled")
            .doesNotContain("after-cancel");
      }

      Path out = Files.createTempFile("fork-after-cancel-" + producer + "-", ".html");
      Path err = Files.createTempFile("fork-after-cancel-" + producer + "-", ".err");
      try {
        var command =
            ChildJvm.javaCommand(
                ChildJvm.javaHome().resolve("bin").resolve("java").toString(),
                "-jar",
                analyzerJar,
                jfr.toString(),
                out.toString());
        var process =
            new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(err.toFile())
                .start();
        assertThat(process.waitFor(ChildJvm.TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        String stderr = Files.readString(err);
        assertThat(process.exitValue()).as(stderr).isZero();
        assertThat(stderr).as(producer).doesNotContain("analyzer: warning:");
        assertThat(Files.readString(out)).as(producer).doesNotContain("recording-notice");
      } finally {
        Files.deleteIfExists(out);
        Files.deleteIfExists(err);
      }
    }
  }

  // --- race: a non-polling owner forks while a subtask cancels the scope (#261) ---

  /**
   * An owner that does not poll {@code isCancelled()} forks task 2 at a different moment in every
   * run, from before task 1's failure cancels the scope to after it. Whatever the order of task 2's
   * {@code TaskForked} and the {@code ScopeCancelled}, the recording agrees with the JDK about
   * whether the task ran: a task whose body ran has a completion, one whose body did not has none.
   * The analyzer counts exactly the tasks with no completion whose fork is before the cancel, and
   * both producers hold the same kinds of event. How often the two orders disagree with the JDK is
   * logged, not asserted: that is the oracle's number (#261), a property of the machine's timing.
   */
  @Test
  void aRacedForkIsRecordedAsTheJdkRanIt() throws Exception {
    var allowed =
        List.of(
            "ScopeOpened:0",
            "ScopeCancelled:0",
            "ScopeClosed:0",
            "TaskForked:1",
            "TaskFailed:1",
            "TaskForked:2",
            "TaskSucceeded:2");
    for (String producer : List.of("agent", "traced")) {
      var ranByScope = raceRan.get(producer);
      assertThat(ranByScope).as(producer).hasSize(RACE_RUNS);
      eventsByScope(events(producer, ForkAfterCancelSubject.RACE))
          .forEach(
              (scope, events) ->
                  assertThat(events)
                      .as("%s %s", producer, scope)
                      .contains("TaskForked:2", "ScopeCancelled:0", "TaskFailed:1")
                      .containsOnlyOnce("ScopeCancelled:0")
                      .allMatch(allowed::contains));

      TraceModel model = JfrParser.parse(recording(producer, ForkAfterCancelSubject.RACE));
      assertThat(model.scopes()).as(producer).hasSize(RACE_RUNS);
      int ranAfterCancel = 0;
      int refusedBeforeCancel = 0;
      for (ScopeRecord scope : model.scopes()) {
        TaskRecord b = task2(scope);
        boolean ran = ranByScope.get(scope.name());
        assertThat(b.completionTime() != null)
            .as("%s %s: task 2 ran=%s", producer, scope.name(), ran)
            .isEqualTo(ran);
        boolean forkedBeforeCancel = b.forkTime().isBefore(scope.cancelTime());
        if (ran && !forkedBeforeCancel) ranAfterCancel++;
        if (!ran && forkedBeforeCancel) refusedBeforeCancel++;
      }
      long missing =
          model.scopes().stream()
              .filter(
                  s ->
                      task2(s).completionTime() == null
                          && task2(s).forkTime().isBefore(s.cancelTime()))
              .count();
      assertThat(model.missingEvents().tasksWithoutCompletionInClosedScopes())
          .as("%s: tasks counted missing", producer)
          .isEqualTo(missing)
          .isEqualTo(refusedBeforeCancel);
      log.info(
          "{} race: {} runs, ran with its fork recorded at or after the cancel: {}, refused with"
              + " its fork recorded before the cancel: {}",
          producer,
          RACE_RUNS,
          ranAfterCancel,
          refusedBeforeCancel);
    }
  }

  // --- helpers ---

  private static void record(String producer, String program, int runs, List<String> jvmArgs)
      throws Exception {
    Path jfr = Files.createTempFile("fork-after-cancel-" + producer + "-" + program + "-", ".jfr");
    recordings.put(producer + "/" + program, jfr);
    var command = new ArrayList<String>();
    command.add(ChildJvm.javaHome().resolve("bin").resolve("java").toString());
    command.addAll(ChildJvm.previewFlags());
    command.addAll(jvmArgs);
    command.addAll(List.of(SUBJECT, jfr.toString(), producer, program, String.valueOf(runs)));
    var proc = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(proc.getInputStream().readAllBytes());
    int exitCode = proc.waitFor();
    // The subject's per-run task2 lines are the oracle's numbers (#248): kept in the test output.
    if (!program.equals(ForkAfterCancelSubject.RACE)) {
      output
          .lines()
          .filter(l -> l.startsWith("task2 "))
          .forEach(l -> log.info("{} {}: {}", producer, program, l));
    } else {
      var ran = new HashMap<String, Boolean>();
      output
          .lines()
          .filter(l -> l.startsWith("task2 "))
          .map(l -> l.split(" "))
          .forEach(f -> ran.put(f[1], f[3].equals("ran=yes")));
      raceRan.put(producer, ran);
    }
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

  /** Per {@code scopeId}, the Java thread id of its event of {@code type}. */
  private static Map<Long, Long> threadsOf(List<RecordedEvent> events, String type) {
    var threads = new TreeMap<Long, Long>();
    for (var e : events) {
      if (!e.getEventType().getName().equals(PREFIX + type)) continue;
      assertThat(e.getThread())
          .as("%s of scope %d has a thread", type, e.getLong("scopeId"))
          .isNotNull();
      threads.put(e.getLong("scopeId"), e.getThread().getJavaThreadId());
    }
    return threads;
  }

  private static String row(String html, ScopeRecord scope, long taskId) {
    int at =
        html.indexOf(
            "<tr data-scope-id=\"" + scope.scopeId() + "\" data-task-id=\"" + taskId + "\">");
    assertThat(at).as("row %d of %s", taskId, scope.name()).isNotNegative();
    return html.substring(at, html.indexOf("</tr>", at));
  }

  private static TaskRecord task1(ScopeRecord scope) {
    return scope.tasks().stream()
        .filter(t -> t.taskId() == 1)
        .findFirst()
        .orElseThrow(() -> new AssertionError("no task 1 in " + scope.name()));
  }

  private static TaskRecord task2(ScopeRecord scope) {
    return scope.tasks().stream()
        .filter(t -> t.taskId() == 2)
        .findFirst()
        .orElseThrow(() -> new AssertionError("no task 2 in " + scope.name()));
  }
}
