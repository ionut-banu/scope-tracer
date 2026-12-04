package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A {@code close()} the JDK refuses does not stop the owner's later {@code close()} from closing
 * the scope, and the close that the JDK completes is the one that emits {@code ScopeClosed}, under
 * the agent and {@code TracedScope} alike (#89, fixed by #250's owner-only close; spec §1, "Tracing
 * never changes behaviour" and "The agent and TracedScope emit the same events").
 *
 * <p>Runs {@link ProducerCloseSubject} in three child JVMs: with {@code -javaagent} on plain
 * scopes, with {@code TracedScope} and no agent, and with plain scopes and no agent. Each must exit
 * within {@link ChildJvm#TIMEOUT}: before #250 the {@code TracedScope} run never did. All three
 * must print the same outcome of every {@code close()}; the first two must record, per scope name,
 * one {@code ScopeClosed} on the owner thread and the same {@code TaskCancelled} count.
 */
class ProducerCloseIT {

  private static final String SUBJECT = ProducerCloseSubject.class.getName();
  private static final String PREFIX = "com.ionutbanu.scopetracer.";
  private static final String SCOPE_CLOSED = PREFIX + "ScopeClosed";
  private static final String TASK_CANCELLED = PREFIX + "TaskCancelled";
  private static final List<String> NAMES =
      List.of(
          ProducerCloseSubject.NON_OWNER,
          ProducerCloseSubject.JOINED,
          ProducerCloseSubject.UNJOINED);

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

    Path agentJfr = Files.createTempFile("producer-close-agent-", ".jfr");
    Path tracedJfr = Files.createTempFile("producer-close-traced-", ".jfr");
    Path plainJfr = Files.createTempFile("producer-close-plain-", ".jfr");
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

  /** Every close returns or throws the same under every producer, as the JDK decides. */
  @Test
  void everyCloseReturnsOrThrowsAsOnAPlainScope() {
    var plain = lines(plainOut);
    assertThat(plain).hasSize(3);
    String wrongThread = WrongThreadException.class.getName();
    String notJoined = IllegalStateException.class.getName();
    assertThat(plain.get(0))
        .startsWith(ProducerCloseSubject.NON_OWNER + ": " + wrongThread)
        .contains("| " + notJoined)
        .contains("| returned | " + wrongThread);
    assertThat(plain.get(1)).startsWith(ProducerCloseSubject.JOINED + ": " + wrongThread);
    assertThat(plain.get(1)).endsWith("| returned");
    assertThat(plain.get(2)).startsWith(ProducerCloseSubject.UNJOINED + ": " + notJoined);
    assertThat(plain.get(2)).endsWith("| returned");
    assertThat(lines(agentOut)).isEqualTo(plain);
    assertThat(lines(tracedOut)).isEqualTo(plain);
  }

  /** One {@code ScopeClosed} per scope, from the owner's close, never from the refused one. */
  @Test
  void bothProducersEmitOneScopeClosedOnTheOwnerThread() {
    for (var events : List.of(agent, traced)) {
      var closedThreads = closedThreadsByName(events);
      for (var name : NAMES) {
        assertThat(closedThreads.get(name)).as(name).containsExactly("main");
      }
    }
  }

  /** The owner's close cancelled the blocked task; nothing else in the subject is cancelled. */
  @Test
  void bothProducersRecordTheSameTaskCancelled() {
    var fromAgent = countByName(agent, TASK_CANCELLED);
    assertThat(fromAgent).isEqualTo(countByName(traced, TASK_CANCELLED));
    assertThat(fromAgent)
        .containsEntry(ProducerCloseSubject.NON_OWNER, 1)
        .containsEntry(ProducerCloseSubject.JOINED, 0)
        .containsEntry(ProducerCloseSubject.UNJOINED, 0);
  }

  // --- helpers ---

  private static List<String> lines(String out) {
    return out.lines().filter(l -> NAMES.stream().anyMatch(n -> l.startsWith(n + ": "))).toList();
  }

  /** Per scope name, the {@code threadName} of each of its {@code ScopeClosed}. */
  private static Map<String, List<String>> closedThreadsByName(List<RecordedEvent> events) {
    var byName = new TreeMap<String, List<String>>();
    for (var name : NAMES) byName.put(name, new ArrayList<>());
    for (var e : ofType(events, SCOPE_CLOSED)) {
      var threads = byName.get(e.getString("scopeName"));
      if (threads != null) threads.add(e.getString("threadName"));
    }
    return byName;
  }

  private static Map<String, Integer> countByName(List<RecordedEvent> events, String type) {
    var byName = new TreeMap<String, Integer>();
    for (var name : NAMES) byName.put(name, 0);
    for (var e : ofType(events, type)) {
      byName.computeIfPresent(e.getString("scopeName"), (k, n) -> n + 1);
    }
    return byName;
  }

  private static List<RecordedEvent> ofType(List<RecordedEvent> events, String type) {
    return events.stream().filter(e -> e.getEventType().getName().equals(type)).toList();
  }

  /**
   * Runs the subject, its output to a file so that a JVM that never exits is killed after {@link
   * ChildJvm#TIMEOUT} and fails the test instead of hanging the build.
   */
  private static String run(List<String> jvmArgs, Path jfrOut, String mode) throws Exception {
    var command = new ArrayList<String>();
    command.add(ChildJvm.javaHome().resolve("bin").resolve("java").toString());
    command.addAll(ChildJvm.previewFlags());
    command.addAll(jvmArgs);
    command.add(SUBJECT);
    command.add(jfrOut.toString());
    command.add(mode);
    Path log = Files.createTempFile("producer-close-" + mode + "-", ".out");
    try {
      var proc =
          new ProcessBuilder(command)
              .redirectErrorStream(true)
              .redirectOutput(log.toFile())
              .start();
      boolean exited = proc.waitFor(ChildJvm.TIMEOUT.toSeconds(), TimeUnit.SECONDS);
      if (!exited) {
        proc.destroyForcibly().waitFor();
      }
      String output = Files.readString(log, StandardCharsets.UTF_8);
      if (!exited) {
        fail("ProducerCloseSubject (" + mode + ") did not exit:\n" + output);
      }
      if (proc.exitValue() != 0) {
        fail(
            "ProducerCloseSubject (" + mode + ") exited with " + proc.exitValue() + ":\n" + output);
      }
      return output;
    } finally {
      Files.deleteIfExists(log);
    }
  }
}
