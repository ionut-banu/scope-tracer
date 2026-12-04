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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A scope opened inside a task names that task on its {@code ScopeOpened}, from the agent and from
 * {@code TracedScope} alike (#241; spec §1, "The agent and TracedScope emit the same events"), even
 * though the task has no completion event: the recording is dumped while it runs. A scope opened
 * outside any task names none.
 *
 * <p>Runs {@link ProducerNestingSubject} in a child JVM per producer and reads the events.
 */
class ProducerNestingIT {

  private static final String OPENED = "com.ionutbanu.scopetracer.ScopeOpened";
  private static final String FORKED = "com.ionutbanu.scopetracer.TaskForked";

  private static Map<String, List<RecordedEvent>> agent;
  private static Map<String, List<RecordedEvent>> traced;

  @BeforeAll
  static void runBoth() throws Exception {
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
  }

  @Test
  void agentNamesTheTaskThatOpenedAScope() {
    assertOpenerNamed(agent);
  }

  @Test
  void tracedScopeNamesTheTaskThatOpenedAScope() {
    assertOpenerNamed(traced);
  }

  private static void assertOpenerNamed(Map<String, List<RecordedEvent>> events) {
    var opened = new HashMap<String, RecordedEvent>();
    for (var e : events.get(OPENED)) opened.put(e.getString("scopeName"), e);
    assertThat(opened).containsKeys("nesting-outer", "nesting-inner", "nesting-sibling");
    long outerId = opened.get("nesting-outer").getLong("scopeId");
    var outerFork =
        events.get(FORKED).stream().filter(e -> e.getLong("scopeId") == outerId).toList();
    assertThat(outerFork).hasSize(1);

    var inner = opened.get("nesting-inner");
    assertThat(inner.hasField("parentScopeId")).isTrue();
    assertThat(inner.getLong("parentScopeId")).isEqualTo(outerId);
    assertThat(inner.getLong("parentTaskId")).isEqualTo(outerFork.get(0).getLong("taskId"));

    assertThat(opened.get("nesting-outer").getLong("parentScopeId")).isZero();
    assertThat(opened.get("nesting-outer").getLong("parentTaskId")).isZero();
    assertThat(opened.get("nesting-sibling").getLong("parentScopeId")).isZero();
    assertThat(opened.get("nesting-sibling").getLong("parentTaskId")).isZero();
  }

  private static Map<String, List<RecordedEvent>> run(List<String> jvmArgs, String mode)
      throws IOException, InterruptedException {
    Path jfr = Files.createTempFile("producer-nesting-" + mode + "-", ".jfr");
    try {
      var command = new ArrayList<String>();
      command.add(ChildJvm.javaHome().resolve("bin").resolve("java").toString());
      command.addAll(ChildJvm.previewFlags());
      command.addAll(jvmArgs);
      command.add(ProducerNestingSubject.class.getName());
      command.add(jfr.toString());
      command.add(mode);
      var proc = new ProcessBuilder(command).redirectErrorStream(true).start();
      String output = new String(proc.getInputStream().readAllBytes());
      int exitCode = proc.waitFor();
      if (exitCode != 0) {
        fail("ProducerNestingSubject (" + mode + ") exited with " + exitCode + ":\n" + output);
      }
      var byType = new HashMap<String, List<RecordedEvent>>();
      for (var e : RecordingFile.readAllEvents(jfr)) {
        byType.computeIfAbsent(e.getEventType().getName(), k -> new ArrayList<>()).add(e);
      }
      return byType;
    } finally {
      Files.deleteIfExists(jfr);
    }
  }
}
