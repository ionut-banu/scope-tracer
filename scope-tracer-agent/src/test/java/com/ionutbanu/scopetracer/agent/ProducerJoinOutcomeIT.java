package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.io.File;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.stream.Collectors;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * What {@code ScopeClosed} says the owner's {@code join()} did (#399), from both producers. Runs
 * {@link ProducerJoinOutcomeSubject} in three child JVMs: with {@code -javaagent} on plain scopes,
 * with {@code TracedScope} and no agent, and with plain scopes and no agent. The first two must
 * write the same three fields for every scope, those listed in {@link #EXPECTED}, and all three
 * must print the same behaviour line for every scope: the same objects returned and thrown, on the
 * same threads.
 */
class ProducerJoinOutcomeIT {

  private static final String SUBJECT = ProducerJoinOutcomeSubject.class.getName();
  private static final String PREFIX = "com.ionutbanu.scopetracer.";
  private static final String EXECUTION = "java.util.concurrent.ExecutionException";
  private static final String ILLEGAL_ARGUMENT = "java.lang.IllegalArgumentException";
  private static final String ILLEGAL_STATE = "java.lang.IllegalStateException";
  private static final String INTERRUPTED = "java.lang.InterruptedException";

  /** The three fields of one {@code ScopeClosed}. */
  record Join(String outcome, String exceptionType, boolean timedOut) {}

  private static final Join RETURNED = new Join("returned", null, false);
  private static final Join NOT_CALLED = new Join("not-called", null, false);
  private static final Join WAS_INTERRUPTED = new Join("interrupted", null, false);

  private static Join threw(String type) {
    return new Join("threw", type, false);
  }

  private static Join timedOut(String type) {
    return new Join("threw", type, true);
  }

  /** Per scope name, what its {@code ScopeClosed} events record, in the order they closed. */
  private static final Map<String, List<Join>> EXPECTED = expected();

  private static Map<String, List<Join>> expected() {
    var m = new TreeMap<String, List<Join>>();
    m.put("returned", List.of(RETURNED));
    m.put("failed", List.of(threw(EXECUTION)));
    m.put("any-empty", List.of(threw(EXECUTION)));
    m.put("mapped", List.of(threw(ILLEGAL_ARGUMENT)));
    m.put("result-exception", List.of(threw(ILLEGAL_STATE)));
    m.put("result-error", List.of(threw("java.lang.AssertionError")));
    m.put("result-interrupted", List.of(threw(INTERRUPTED)));
    m.put("task-timeout-exception", List.of(threw(EXECUTION)));
    m.put("not-called", List.of(NOT_CALLED));
    m.put("not-called-empty", List.of(NOT_CALLED));
    m.put("interrupted", List.of(WAS_INTERRUPTED));
    m.put("retry", List.of(RETURNED));
    m.put("second-join", List.of(RETURNED));
    m.put("second-join-after-throw", List.of(threw(EXECUTION)));
    m.put("join-other-thread", List.of(RETURNED));
    m.put("join-subtask", List.of(RETURNED));
    m.put("join-subtask-only", List.of(NOT_CALLED));
    m.put("onfork-throws", List.of(RETURNED));
    m.put("oncomplete-throws", List.of(RETURNED));
    for (String factory : ProducerJoinOutcomeSubject.FACTORIES) {
      m.put(
          "deadline-" + factory,
          List.of(
              factory.equals("allUntil")
                  ? new Join("returned", null, true)
                  : timedOut(factory.endsWith("-mapped") ? ILLEGAL_ARGUMENT : EXECUTION)));
    }
    m.put("deadline-custom-returns", List.of(new Join("returned", null, true)));
    m.put("deadline-custom-throws", List.of(timedOut(ILLEGAL_STATE)));
    m.put("deadline-custom-interrupted", List.of(timedOut(INTERRUPTED)));
    m.put("cancelled-before-deadline", List.of(threw(EXECUTION)));
    m.put("deadline-interrupted", List.of(WAS_INTERRUPTED));
    m.put("deadline-not-called", List.of(NOT_CALLED));
    m.put("deadline-after-return", List.of(timedOut(EXECUTION)));
    m.put("result-joins", List.of(RETURNED));
    // closed from inside its own join(): what that join() will do is not known yet
    m.put("result-closes", List.of(new Join(null, null, false)));
    m.put("outer", List.of(RETURNED));
    // the innermost closes first
    m.put("same", List.of(timedOut(EXECUTION), RETURNED));
    return m;
  }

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

    Path agentJfr = Files.createTempFile("join-outcome-agent-", ".jfr");
    Path tracedJfr = Files.createTempFile("join-outcome-traced-", ".jfr");
    Path plainJfr = Files.createTempFile("join-outcome-plain-", ".jfr");
    try {
      agentOut = run(List.of("-javaagent:" + agentJar, "-cp", testClassesDir), agentJfr, "agent");
      tracedOut = run(List.of("-cp", withCore), tracedJfr, "traced");
      plainOut = run(List.of("-cp", withCore), plainJfr, "plain");
      agent = RecordingFile.readAllEvents(agentJfr);
      traced = RecordingFile.readAllEvents(tracedJfr);
      assertThat(RecordingFile.readAllEvents(plainJfr))
          .noneMatch(e -> e.getEventType().getName().startsWith(PREFIX));
    } finally {
      Files.deleteIfExists(agentJfr);
      Files.deleteIfExists(tracedJfr);
      Files.deleteIfExists(plainJfr);
    }
  }

  @Test
  void theAgentRecordsWhatJoinDid() {
    assertThat(joinsByName(agent)).isEqualTo(EXPECTED);
  }

  @Test
  void tracedScopeRecordsWhatJoinDid() {
    assertThat(joinsByName(traced)).isEqualTo(EXPECTED);
  }

  /** The same return values, exception objects, threads and cancelled flags as with no tracing. */
  @Test
  void everyScopeBehavesTheSamePlainTracedAndUnderTheAgent() {
    var plain = lines(plainOut);
    assertThat(plain).hasSize(EXPECTED.values().stream().mapToInt(Collection::size).sum());
    assertThat(lines(tracedOut)).isEqualTo(plain);
    assertThat(lines(agentOut)).isEqualTo(plain);
    assertThat(plain).noneMatch(l -> l.contains("same=false"));
    assertThat(plain)
        .contains(
            "scope=retry join=java.lang.InterruptedException interrupted=false"
                + " cancelled=false join=returned same=true interrupted=false cancelled=false"
                + " close=returned",
            "scope=result-interrupted join=java.lang.InterruptedException same=true"
                + " interrupted=false cancelled=false close=returned",
            "scope=result-closes inner=returned join=returned same=true interrupted=false"
                + " cancelled=false close=returned",
            "scope=oncomplete-throws join=returned interrupted=false cancelled=false"
                + " close=returned uncaught=same=true/true");
  }

  /**
   * {@code ScopeCancelled} follows the JDK: none for an interrupted {@code join()} that a later one
   * completed, for a {@code result()} that threw {@code InterruptedException} or for a deadline of
   * a {@code TracedScope}; the two {@code close()} causes where the join stayed incomplete.
   */
  @Test
  void onlyAScopeTheJdkCancelledHasAScopeCancelled() {
    var fromTraced = causesByName(traced);
    var fromAgent = causesByName(agent);
    assertThat(fromAgent.get("deadline-awaitAllSuccessfulOrThrow")).containsExactly("timeout");
    fromAgent.values().forEach(causes -> causes.removeIf("timeout"::equals));
    fromAgent.values().removeIf(List::isEmpty);
    assertThat(fromTraced).isEqualTo(fromAgent);
    var expected = new TreeMap<String, List<String>>();
    expected.put("failed", List.of("joiner"));
    expected.put("mapped", List.of("joiner"));
    expected.put("task-timeout-exception", List.of("joiner"));
    expected.put("second-join-after-throw", List.of("joiner"));
    expected.put("cancelled-before-deadline", List.of("joiner"));
    expected.put("not-called", List.of("close"));
    expected.put("not-called-empty", List.of("close"));
    expected.put("join-subtask-only", List.of("close"));
    expected.put("interrupted", List.of("owner-interrupted"));
    expected.put("deadline-interrupted", List.of("owner-interrupted"));
    assertThat(fromTraced).isEqualTo(expected);
  }

  @Test
  void aTracedScopeStillRecordsNoTimeout() {
    assertThat(ofType(traced, "ScopeOpened")).allMatch(e -> e.getLong("timeoutNanos") == 0);
  }

  /** The deadline cases cover every factory of the running JDK's {@code Joiner}. */
  @Test
  void everyJdkFactoryIsAmongTheDeadlines() {
    var factories =
        Arrays.stream(Joiner.class.getMethods())
            .filter(m -> Modifier.isStatic(m.getModifiers()) && m.getReturnType() == Joiner.class)
            .map(m -> m.getName() + (takesAMapper(m.getParameterTypes()) ? "-mapped" : ""))
            .collect(Collectors.toCollection(TreeSet::new));
    assertThat(factories)
        .containsExactlyElementsOf(new TreeSet<>(ProducerJoinOutcomeSubject.FACTORIES));
  }

  private static boolean takesAMapper(Class<?>[] parameters) {
    return parameters.length == 1 && parameters[0] == java.util.function.Function.class;
  }

  /** A scope the agent's filter dropped emits nothing at all; the others record as before. */
  @Test
  void aScopeTheFilterDroppedEmitsNothing() throws Exception {
    Path jfr = Files.createTempFile("join-outcome-filtered-", ".jfr");
    try {
      String out =
          run(
              List.of(
                  "-javaagent:" + ChildJvm.agentJar() + "=exclude.name=deadline-*",
                  "-cp",
                  ChildJvm.testClassesDir()),
              jfr,
              "agent");
      assertThat(lines(out)).isEqualTo(lines(plainOut));
      var kept = new TreeMap<>(EXPECTED);
      kept.keySet().removeIf(name -> name.startsWith("deadline-"));
      var events = RecordingFile.readAllEvents(jfr);
      assertThat(joinsByName(events)).isEqualTo(kept);
      assertThat(events)
          .filteredOn(e -> e.getEventType().getName().startsWith(PREFIX))
          .noneMatch(e -> e.getString("scopeName").startsWith("deadline-"));
    } finally {
      Files.deleteIfExists(jfr);
    }
  }

  // --- helpers ---

  private static Map<String, List<Join>> joinsByName(List<RecordedEvent> events) {
    var byName = new TreeMap<String, List<Join>>();
    ofType(events, "ScopeClosed").stream()
        .sorted(java.util.Comparator.comparing(RecordedEvent::getStartTime))
        .forEach(
            e ->
                byName
                    .computeIfAbsent(e.getString("scopeName"), k -> new ArrayList<>())
                    .add(
                        new Join(
                            e.getString("joinOutcome"),
                            e.getString("joinExceptionType"),
                            e.getBoolean("joinTimedOut"))));
    return byName;
  }

  private static Map<String, List<String>> causesByName(List<RecordedEvent> events) {
    var byName = new TreeMap<String, List<String>>();
    for (var e : ofType(events, "ScopeCancelled")) {
      byName
          .computeIfAbsent(e.getString("scopeName"), k -> new ArrayList<>())
          .add(e.getString("cause"));
    }
    return byName;
  }

  private static List<RecordedEvent> ofType(List<RecordedEvent> events, String type) {
    return events.stream().filter(e -> e.getEventType().getName().equals(PREFIX + type)).toList();
  }

  private static List<String> lines(String out) {
    return out.lines().filter(l -> l.startsWith("scope=")).toList();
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
      fail("ProducerJoinOutcomeSubject (" + mode + ") exited with " + exitCode + ":\n" + output);
    }
    return output;
  }
}
