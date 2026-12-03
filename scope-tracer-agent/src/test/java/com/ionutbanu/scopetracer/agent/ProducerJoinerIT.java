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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The agent and {@code TracedScope} name the same joiner on every {@code ScopeOpened} (#156; spec
 * §1, "The agent and TracedScope emit the same events"), and tracing changes nothing a scope does.
 *
 * <p>Runs {@link ProducerJoinerSubject} three times, each in its own child JVM: with {@code
 * -javaagent} on plain scopes, with {@code TracedScope} and no agent, and plain with neither. The
 * first two record; the joiner of each {@code ScopeOpened} is compared by {@code scopeName}, and
 * the factory scopes against the names the subject worked out from the running JDK's own factories,
 * so no JDK class name is written here and the JDK 28 early-access job checks the same rule. {@code
 * join()}'s outcome of every scope is compared across all three.
 */
class ProducerJoinerIT {

  private static final String SUBJECT = ProducerJoinerSubject.class.getName();
  private static final String OPENED = "com.ionutbanu.scopetracer.ScopeOpened";

  /** What one run printed and, for the two producers, recorded. */
  record Run(
      Map<String, String> joiners,
      int opened,
      Map<String, String> printed,
      Map<String, String> expected,
      List<String> outcomes) {}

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
    // core on the class path too, so the subject links as in the traced run; plain mode never
    // calls it, so nothing is emitted
    plain = run(List.of("-cp", testClassesDir + File.pathSeparator + core), "plain");
  }

  @Test
  void bothProducersNameTheSameJoinerForEveryScope() {
    var agentJoiners = new LinkedHashMap<>(agent.joiners());
    var tracedJoiners = new LinkedHashMap<>(traced.joiners());
    // The caller's own proxy class is numbered per JVM: each run's is checked against itself.
    assertThat(agentJoiners.remove("caller-proxy")).isEqualTo(agent.printed().get("proxyClass"));
    assertThat(tracedJoiners.remove("caller-proxy")).isEqualTo(traced.printed().get("proxyClass"));

    assertThat(agentJoiners).isEqualTo(tracedJoiners).isNotEmpty();
  }

  @Test
  void bothProducersOpenEveryScopeOnce() {
    int scopes = Integer.parseInt(plain.printed().get("scopes"));
    assertThat(agent.opened()).isEqualTo(scopes);
    assertThat(traced.opened()).isEqualTo(scopes);
    assertThat(agent.joiners()).hasSize(scopes);
    assertThat(traced.joiners()).hasSize(scopes);
  }

  /** Every factory of the running JDK, overloads included, is {@code Joiner.<factory>}. */
  @Test
  void everyFactoryIsNamedByItsFactory() {
    for (var run : List.of(agent, traced)) {
      assertThat(run.expected())
          .containsKeys(
              "factory-awaitAllSuccessfulOrThrow-0",
              "factory-anySuccessfulOrThrow-0",
              "factory-allSuccessfulOrThrow-0")
          .anySatisfy((scope, name) -> assertThat(scope).doesNotEndWith("-0"));
      run.expected()
          .forEach(
              (scope, name) -> {
                String factory = scope.substring("factory-".length(), scope.lastIndexOf('-'));
                assertThat(name).contains("Joiner." + factory);
                assertThat(run.joiners()).as("joiner of %s", scope).containsEntry(scope, name);
              });
    }
  }

  @Test
  void theDefaultJoinerIsAwaitAllSuccessfulOrThrow() {
    for (var run : List.of(agent, traced)) {
      String want = run.expected().get("factory-awaitAllSuccessfulOrThrow-0");
      assertThat(want).contains("Joiner.awaitAllSuccessfulOrThrow");
      assertThat(run.joiners())
          .containsEntry(ProducerJoinerSubject.DEFAULT_PLAIN, want)
          .containsEntry("default-config", want)
          .containsEntry("race-a", want)
          .containsEntry("race-b", want)
          .containsEntry("fail-default", want);
    }
  }

  @Test
  void otherJoinersAreNamedByTheirBinaryClassName() {
    for (var run : List.of(agent, traced)) {
      assertThat(run.joiners())
          .containsEntry("first-wins", SUBJECT + "$FirstWins")
          .containsEntry("quorum", SUBJECT + "$1Quorum")
          .containsEntry("delegating", SUBJECT + "$Delegating");
      assertThat(run.joiners().get("anonymous")).matches("\\Q" + SUBJECT + "\\E\\$\\d+");
      assertThat(run.joiners().get("caller-proxy")).contains("$Proxy");
    }
  }

  /** Never the producer's own forwarding joiner, nor a proxy the caller did not pass. */
  @Test
  void neverTheProducersOwnJoiner() {
    for (var run : List.of(agent, traced)) {
      run.joiners()
          .forEach(
              (scope, joiner) -> {
                assertThat(joiner).as("joiner of %s", scope).isNotNull();
                assertThat(joiner).doesNotContain("CancelRecordingJoiner");
                if (!scope.equals("caller-proxy")) assertThat(joiner).doesNotContain("$Proxy");
              });
    }
  }

  /** {@code join()} returns and throws the same under the agent, {@code TracedScope} and plain. */
  @Test
  void tracingChangesNoOutcome() {
    assertThat(plain.outcomes()).isNotEmpty();
    assertThat(agent.outcomes()).isEqualTo(plain.outcomes());
    assertThat(traced.outcomes()).isEqualTo(plain.outcomes());
    assertThat(plain.outcomes())
        .contains(
            "fail-default=threw java.util.concurrent.ExecutionException caused by"
                + " java.lang.IllegalStateException: boom",
            "fail-all=threw java.util.concurrent.ExecutionException caused by"
                + " java.lang.IllegalStateException: boom",
            "first-wins=returned ok");
  }

  /** Discovery runs on the first scope open, not before, and once although two opens race. */
  @Test
  void discoveryRunsOnceFromTheFirstOpen() {
    for (var run : List.of(agent, traced)) {
      assertThat(run.printed()).containsEntry("discoveriesBefore", "0");
      assertThat(run.printed()).containsEntry("discoveriesAfter", "1");
    }
  }

  // --- harness ---

  private static Run run(List<String> jvmArgs, String mode)
      throws IOException, InterruptedException {
    Path jfr = Files.createTempFile("producer-joiner-" + mode + "-", ".jfr");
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
        fail("ProducerJoinerSubject (" + mode + ") exited with " + exitCode + ":\n" + output);
      }
      var printed = new LinkedHashMap<String, String>();
      var expected = new LinkedHashMap<String, String>();
      var outcomes = new ArrayList<String>();
      for (String line : output.lines().toList()) {
        if (line.startsWith("expected ")) {
          String kv = line.substring("expected ".length());
          expected.put(kv.substring(0, kv.indexOf('=')), kv.substring(kv.indexOf('=') + 1));
        } else if (line.startsWith("outcome ")) {
          outcomes.add(line.substring("outcome ".length()));
        } else if (line.contains("=") && !line.startsWith("[")) {
          printed.put(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1));
        }
      }
      // the two racing scopes may finish in either order
      outcomes.sort(null);
      var joiners = new LinkedHashMap<String, String>();
      int opened = 0;
      if (!mode.equals("plain")) {
        for (var e : RecordingFile.readAllEvents(jfr)) {
          if (!e.getEventType().getName().equals(OPENED)) continue;
          opened++;
          String scope = e.getString("scopeName");
          assertThat(joiners).as("one scope per name in %s", mode).doesNotContainKey(scope);
          joiners.put(scope, e.hasField("joiner") ? e.getString("joiner") : "<no field>");
        }
      }
      return new Run(joiners, opened, printed, expected, outcomes);
    } finally {
      Files.deleteIfExists(jfr);
    }
  }
}
