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
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The task wrapper of both producers changes nothing a task does (#90; spec §1, "Tracing never
 * changes behaviour"): an exception whose {@code getMessage()} or {@code toString()} throws reaches
 * the scope as itself, and {@code Joiner.onComplete} sees the task thread's interrupt flag as the
 * task left it.
 *
 * <p>Runs {@link ProducerWrapperSubject} three times, each in its own child JVM: with {@code
 * -javaagent} on plain scopes, with {@code TracedScope} and no agent, and plain with neither. The
 * plain run is the oracle: what {@code join()} returned or threw, and what the {@code onComplete}
 * of a recording joiner saw, must be the same in all three.
 */
class ProducerWrapperIT {

  private static final String SUBJECT = ProducerWrapperSubject.class.getName();
  private static final String FAILED = "com.ionutbanu.scopetracer.TaskFailed";

  /** What one run printed and, for the two producers, recorded per scope name. */
  record Run(List<String> outcomes, TreeMap<String, List<RecordedEvent>> completions) {}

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

  /** Every scope's {@code join()} outcome, and every {@code onComplete} flag, as untraced. */
  @Test
  void tracingChangesNoOutcome() {
    assertThat(plain.outcomes()).hasSize(10);
    assertThat(agent.outcomes()).isEqualTo(plain.outcomes());
    assertThat(traced.outcomes()).isEqualTo(plain.outcomes());
  }

  /** The subtask's exception is the task's own, though its {@code getMessage()} throws. */
  @Test
  void anExceptionWhoseMessageThrowsReachesTheScopeAsItself() {
    String p = SUBJECT + "$";
    assertThat(plain.outcomes())
        .contains(
            "bad-BadMessage-allUntil=returned [subtask:FAILED:" + p + "BadMessage]",
            "bad-BadMessageError-allUntil=returned [subtask:FAILED:" + p + "BadMessageError]",
            "bad-BadToString-allUntil=returned [subtask:FAILED:" + p + "BadToString]");
  }

  /**
   * {@code onComplete} runs on the task's thread right after the task; a task's own {@code
   * InterruptedException} reaches it with the flag as the task left it, clear or set.
   */
  @Test
  void onCompleteSeesTheInterruptFlagAsTheTaskLeftIt() {
    assertThat(plain.outcomes())
        .contains(
            "own-interrupt=returned [a:FAILED:false]",
            "own-interrupt-flag-set=returned [a:FAILED:true]",
            "succeeds-flag-set=returned [a:SUCCESS:true]");
  }

  /** Both producers still record the failure, with what could be read of it. */
  @Test
  void bothProducersRecordTheFailureWithWhatCouldBeRead() {
    for (var run : List.of(agent, traced)) {
      for (String bad : List.of("BadMessage", "BadMessageError", "BadToString")) {
        for (String scope : List.of("bad-" + bad, "bad-" + bad + "-allUntil")) {
          var events = run.completions().get(scope);
          assertThat(events).as(scope).hasSize(1);
          var e = events.get(0);
          assertThat(e.getEventType().getName()).isEqualTo(FAILED);
          assertThat(e.getString("exceptionType")).isEqualTo(SUBJECT + "$" + bad);
          assertThat(e.getString("exceptionMessage"))
              .as(scope)
              .isEqualTo(bad.equals("BadToString") ? "fine" : null);
          assertThat(e.getString("exceptionStackTrace")).as(scope).isNull();
        }
      }
    }
  }

  /** The two producers emit the same completion events for every scope. */
  @Test
  void bothProducersEmitTheSameCompletions() {
    assertThat(agent.completions()).hasSize(10);
    assertThat(types(agent)).isEqualTo(types(traced));
  }

  // --- harness ---

  private static TreeMap<String, List<String>> types(Run run) {
    var types = new TreeMap<String, List<String>>();
    run.completions()
        .forEach(
            (scope, events) ->
                types.put(
                    scope, events.stream().map(e -> e.getEventType().getName()).sorted().toList()));
    return types;
  }

  private static Run run(List<String> jvmArgs, String mode)
      throws IOException, InterruptedException {
    Path jfr = Files.createTempFile("producer-wrapper-" + mode + "-", ".jfr");
    try {
      var command = new ArrayList<String>();
      command.add(ChildJvm.javaHome().resolve("bin").resolve("java").toString());
      command.addAll(ChildJvm.previewFlags());
      command.addAll(jvmArgs);
      command.add(SUBJECT);
      command.add(jfr.toString());
      command.add(mode);
      var proc = new ProcessBuilder(command).redirectErrorStream(true).start();
      String output = new String(proc.getInputStream().readAllBytes());
      int exitCode = proc.waitFor();
      if (exitCode != 0) {
        fail("ProducerWrapperSubject (" + mode + ") exited with " + exitCode + ":\n" + output);
      }
      var outcomes = new ArrayList<String>();
      for (String line : output.lines().toList()) {
        if (line.startsWith("outcome ")) outcomes.add(line.substring("outcome ".length()));
      }
      var completions = new TreeMap<String, List<RecordedEvent>>();
      if (!mode.equals("plain")) {
        for (var e : RecordingFile.readAllEvents(jfr)) {
          String type = e.getEventType().getName();
          if (type.endsWith(".TaskSucceeded")
              || type.endsWith(".TaskFailed")
              || type.endsWith(".TaskCancelled")) {
            completions.computeIfAbsent(e.getString("scopeName"), k -> new ArrayList<>()).add(e);
          }
        }
      }
      return new Run(outcomes, completions);
    } finally {
      Files.deleteIfExists(jfr);
    }
  }
}
