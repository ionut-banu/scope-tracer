package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.analyzer.HtmlRenderer;
import com.ionutbanu.scopetracer.analyzer.JfrParser;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The {@code close()} causes of {@code ScopeCancelled} (#250) from both producers, against the
 * JDK's own {@code isCancelled()}. Runs {@link ProducerCloseCauseSubject} in three child JVMs: with
 * {@code -javaagent} on plain scopes, with {@code TracedScope} and no agent, and with plain scopes
 * and no agent. The first two record, {@value ProducerCloseCauseSubject#RUNS} scopes for each of
 * the measurement's rows (a) to (d) and one for each other case; per scope they must hold the same
 * {@code ScopeCancelled} with the same {@code cause}, the plain run none, and all three must print
 * the same behaviour line for every scope.
 *
 * <p>The oracle: per scope, the number of {@code ScopeCancelled} with cause {@code
 * owner-interrupted} or {@code close} is the number of the owner's {@code close()} calls around
 * which the program saw {@code isCancelled()} go from {@code false} to {@code true}.
 */
class ProducerCloseCauseIT {

  private static final String SUBJECT = ProducerCloseCauseSubject.class.getName();
  private static final String PREFIX = "com.ionutbanu.scopetracer.";
  private static final String SCOPE_CANCELLED = PREFIX + "ScopeCancelled";
  private static final String SCOPE_OPENED = PREFIX + "ScopeOpened";
  private static final String TASK_CANCELLED = PREFIX + "TaskCancelled";
  private static final List<String> CLOSE_CAUSES = List.of("owner-interrupted", "close");
  private static final int RUNS = ProducerCloseCauseSubject.RUNS;

  private static List<RecordedEvent> agent;
  private static List<RecordedEvent> traced;
  private static List<RecordedEvent> plain;
  private static TraceModel agentModel;
  private static TraceModel tracedModel;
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

    Path agentJfr = Files.createTempFile("close-cause-agent-", ".jfr");
    Path tracedJfr = Files.createTempFile("close-cause-traced-", ".jfr");
    Path plainJfr = Files.createTempFile("close-cause-plain-", ".jfr");
    try {
      agentOut = run(List.of("-javaagent:" + agentJar, "-cp", testClassesDir), agentJfr, "agent");
      tracedOut = run(List.of("-cp", withCore), tracedJfr, "traced");
      plainOut = run(List.of("-cp", withCore), plainJfr, "plain");
      agent = RecordingFile.readAllEvents(agentJfr);
      traced = RecordingFile.readAllEvents(tracedJfr);
      plain = RecordingFile.readAllEvents(plainJfr);
      agentModel = JfrParser.parse(agentJfr);
      tracedModel = JfrParser.parse(tracedJfr);
    } finally {
      Files.deleteIfExists(agentJfr);
      Files.deleteIfExists(tracedJfr);
      Files.deleteIfExists(plainJfr);
    }
  }

  // --- the same events from both producers, none plain ---

  @Test
  void bothProducersRecordTheSameCausesPerScopeNameAndPlainNone() {
    var fromAgent = causesByName(agent);
    assertThat(fromAgent).isEqualTo(causesByName(traced));
    for (int i = 1; i <= RUNS; i++) {
      String n = String.format("-%02d", i);
      assertThat(fromAgent)
          .containsEntry("a" + n, List.of("owner-interrupted"))
          .containsEntry("b2" + n, List.of("owner-interrupted"))
          .containsEntry("c" + n, List.of("close"))
          .containsEntry("d" + n, List.of());
    }
    assertThat(fromAgent)
        .containsEntry("b1", List.of("joiner"))
        .containsEntry("b1-interrupted", List.of("joiner"))
        .containsEntry("c-joiner", List.of("close"))
        .containsEntry("second-close", List.of("close"))
        .containsEntry("not-owner", List.of("close"))
        .containsEntry(ProducerCloseCauseSubject.NESTED_A, List.of("joiner"))
        .containsEntry(ProducerCloseCauseSubject.NESTED_B, List.of("owner-interrupted"))
        .containsEntry(ProducerCloseCauseSubject.SAME, List.of("close"));
    assertThat(fromAgent.get("timeout")).doesNotContainAnyElementsOf(CLOSE_CAUSES);
    assertThat(fromAgent.get("timeout-no-join")).doesNotContainAnyElementsOf(CLOSE_CAUSES);
    assertThat(plain).noneMatch(e -> e.getEventType().getName().startsWith(PREFIX));
  }

  /** The oracle, for every scope of both recordings, the extra cases included. */
  @Test
  void aCloseCauseIsRecordedExactlyWhenTheJdkCancelledInClose() {
    var flips = flipsByName(lines(tracedOut));
    assertThat(flips).isEqualTo(flipsByName(lines(agentOut)));
    for (var events : List.of(agent, traced)) {
      var closeCauses = new TreeMap<String, Integer>();
      flips.keySet().forEach(n -> closeCauses.put(n, 0));
      for (var e : ofType(events, SCOPE_CANCELLED)) {
        if (CLOSE_CAUSES.contains(e.getString("cause"))) {
          closeCauses.merge(e.getString("scopeName"), 1, Integer::sum);
        }
      }
      assertThat(closeCauses).isEqualTo(flips);
    }
    // rows (a) to (c) flip, row (d) does not: the oracle is not vacuous
    assertThat(flips).containsEntry("a-01", 1).containsEntry("c-01", 1).containsEntry("d-01", 0);
    // cancelled before close() by the timeout, join() never called: no flip, so no close cause
    assertThat(flips).containsEntry("timeout-no-join", 0);
  }

  /**
   * Every {@code owner-interrupted} and {@code close} event, in every run of both producers: on the
   * thread of its scope's {@code ScopeOpened}, at or before the scope's first {@code
   * TaskCancelled}, and for {@code owner-interrupted} at or after the program's mark that {@code
   * join()} threw.
   */
  @Test
  void closeCausesAreOnTheOwnerThreadBetweenJoinThrowingAndTheFirstTaskCancelled() {
    for (var entry : Map.of("agent", agent, "TracedScope", traced).entrySet()) {
      String producer = entry.getKey();
      var events = entry.getValue();
      var opened = byScopeId(ofType(events, SCOPE_OPENED));
      int checked = 0;
      for (var cancel : ofType(events, SCOPE_CANCELLED)) {
        if (!CLOSE_CAUSES.contains(cancel.getString("cause"))) continue;
        long id = cancel.getLong("scopeId");
        String name = cancel.getString("scopeName");
        assertThat(cancel.getThread().getJavaThreadId())
            .as("%s: %s on the owner thread", producer, name)
            .isEqualTo(opened.get(id).getThread().getJavaThreadId());
        assertThat(cancel.getString("threadName"))
            .isEqualTo(opened.get(id).getString("threadName"));
        ofType(events, TASK_CANCELLED).stream()
            .filter(t -> t.getLong("scopeId") == id)
            .map(RecordedEvent::getStartTime)
            .min(Comparator.naturalOrder())
            .ifPresent(
                first ->
                    assertThat(cancel.getStartTime())
                        .as("%s: %s against its first TaskCancelled", producer, name)
                        .isBeforeOrEqualTo(first));
        if (cancel.getString("cause").equals("owner-interrupted")) {
          var threw =
              ofType(events, ProducerCloseCauseSubject.JOIN_THREW).stream()
                  .filter(j -> name.equals(j.getString("scopeName")))
                  .toList();
          assertThat(threw).as("%s: %s join() threw", producer, name).hasSize(1);
          assertThat(cancel.getStartTime())
              .as("%s: %s against join() throwing", producer, name)
              .isAfterOrEqualTo(threw.get(0).getStartTime());
        }
        checked++;
      }
      // rows (a), (b2), (c) in every run, and the extra cases
      assertThat(checked).as(producer).isEqualTo(3 * RUNS + 6);
      ProducerCancelIT.assertInvariants(events, producer);
    }
  }

  // --- tracing changes nothing ---

  @Test
  void everyScopeBehavesTheSamePlainTracedAndUnderTheAgent() {
    var plainLines = lines(plainOut);
    assertThat(plainLines).hasSize(4 * RUNS + 12);
    assertThat(lines(tracedOut)).isEqualTo(plainLines);
    assertThat(lines(agentOut)).isEqualTo(plainLines);
    assertThat(plainLines)
        .contains(
            "scope=a-01 join=java.lang.InterruptedException owner=false close=returned owner=false"
                + " cancelled=false/true interrupted=2",
            "scope=b2-01 join=java.lang.InterruptedException owner=false close=returned"
                + " owner=false cancelled=false/true interrupted=2",
            "scope=c-01 close=java.lang.IllegalStateException owner=false cancelled=false/true"
                + " interrupted=2",
            "scope=d-01 join=returned owner=false close=returned owner=false cancelled=false/false"
                + " interrupted=0");
  }

  // --- once per scope, whatever reaches it ---

  @Test
  void oneEventPerScopeCarryingTheFirstCause() {
    for (var events : List.of(agent, traced)) {
      var byId = new TreeMap<Long, Integer>();
      ofType(events, SCOPE_CANCELLED)
          .forEach(e -> byId.merge(e.getLong("scopeId"), 1, Integer::sum));
      assertThat(byId.values()).allMatch(n -> n == 1);
    }
  }

  // --- two levels deep ---

  /**
   * A's joiner cancels on a failure while its task T is blocked in {@code B.join()}: A has a {@code
   * joiner} event, B an {@code owner-interrupted} one on T's thread, after A's and at or before B's
   * first {@code TaskCancelled}, and the task of B that ignored the interrupt gets its after-cancel
   * text in the report.
   */
  @Test
  void nestedScopeClosedByItsInterruptedOwnerTask() {
    for (var entry : Map.of("agent", agent, "TracedScope", traced).entrySet()) {
      String producer = entry.getKey();
      var events = entry.getValue();
      var a = only(named(ofType(events, SCOPE_CANCELLED), ProducerCloseCauseSubject.NESTED_A));
      var b = only(named(ofType(events, SCOPE_CANCELLED), ProducerCloseCauseSubject.NESTED_B));
      var bOpened = only(named(ofType(events, SCOPE_OPENED), ProducerCloseCauseSubject.NESTED_B));
      assertThat(a.getString("cause")).isEqualTo("joiner");
      assertThat(b.getString("cause")).isEqualTo("owner-interrupted");
      assertThat(b.getThread().getJavaThreadId())
          .as(producer)
          .isEqualTo(bOpened.getThread().getJavaThreadId());
      assertThat(b.getStartTime()).as(producer).isAfterOrEqualTo(a.getStartTime());
      named(ofType(events, TASK_CANCELLED), ProducerCloseCauseSubject.NESTED_B)
          .forEach(t -> assertThat(t.getStartTime()).isAfterOrEqualTo(b.getStartTime()));
    }
    for (var model : List.of(agentModel, tracedModel)) {
      var b = scopeNamed(model, ProducerCloseCauseSubject.NESTED_B);
      assertThat(b.cancelCause()).isEqualTo("owner-interrupted");
      assertThat(b.parent()).isNotNull();
      String html = HtmlRenderer.render(model);
      // task 2 of B returned once interrupted
      assertThat(row(html, b, 2)).containsPattern("returned \\+[^<]* after cancel");
      assertThat(row(html, b, 2)).doesNotContain("cancelled ←");
      assertThat(html).contains("(close() after interrupted join())");
    }
  }

  /** Two scopes named alike, one cancelled by {@code close()} and one not, told apart by id. */
  @Test
  void twoScopesWithTheSameNameAreToldApartByScopeId() {
    for (var events : List.of(agent, traced)) {
      var opened =
          named(ofType(events, SCOPE_OPENED), ProducerCloseCauseSubject.SAME).stream()
              .sorted(Comparator.comparing(RecordedEvent::getStartTime))
              .toList();
      assertThat(opened).hasSize(2);
      long first = opened.get(0).getLong("scopeId");
      assertThat(opened.get(1).getLong("scopeId")).isNotEqualTo(first);
      var cancel = only(named(ofType(events, SCOPE_CANCELLED), ProducerCloseCauseSubject.SAME));
      assertThat(cancel.getLong("scopeId")).isEqualTo(first);
    }
    for (var model : List.of(agentModel, tracedModel)) {
      var same =
          model.scopes().stream()
              .filter(s -> ProducerCloseCauseSubject.SAME.equals(s.name()))
              .sorted(Comparator.comparing(ScopeRecord::openTime))
              .toList();
      assertThat(same).extracting(ScopeRecord::cancelCause).containsExactly("close", null);
    }
  }

  // --- scopes the agent dropped ---

  /**
   * A scope the agent's filter dropped has no state, so neither its {@code join()} nor its {@code
   * close()} advice emits anything for it; the other scopes are traced as before.
   */
  @Test
  void aScopeTheFilterDroppedEmitsNoScopeCancelled() throws Exception {
    Path jfr = Files.createTempFile("close-cause-filtered-", ".jfr");
    try {
      String out =
          run(
              List.of(
                  "-javaagent:" + ChildJvm.agentJar() + "=exclude.name=c-*",
                  "-cp",
                  ChildJvm.testClassesDir()),
              jfr,
              "agent");
      assertThat(lines(out)).isEqualTo(lines(plainOut));
      var events = RecordingFile.readAllEvents(jfr);
      assertThat(events)
          .filteredOn(e -> e.getEventType().getName().startsWith(PREFIX))
          .noneMatch(e -> e.getString("scopeName").startsWith("c-"));
      var causes = causesByName(events);
      assertThat(causes).containsEntry("a-01", List.of("owner-interrupted"));
      assertThat(causes).doesNotContainKey("c-01");
    } finally {
      Files.deleteIfExists(jfr);
    }
  }

  // --- helpers ---

  private static final Pattern CLOSE_FLAGS =
      Pattern.compile("(?<!other-)close=\\S+ owner=\\S+ cancelled=(true|false)/(true|false)");

  /** Per scope name, the owner's {@code close()} calls around which isCancelled() went true. */
  private static Map<String, Integer> flipsByName(List<String> lines) {
    var flips = new TreeMap<String, Integer>();
    for (String line : lines) {
      String name = line.substring("scope=".length(), line.indexOf(' '));
      int n = 0;
      Matcher m = CLOSE_FLAGS.matcher(line);
      while (m.find()) {
        if (m.group(1).equals("false") && m.group(2).equals("true")) n++;
      }
      flips.merge(name, n, Integer::sum);
    }
    return flips;
  }

  /** Per scope name (from its {@code ScopeOpened}), the causes of its {@code ScopeCancelled}. */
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
    // #66: the agent also records a timeout cause, which TracedScope cannot; not a close cause
    byName.values().forEach(causes -> causes.remove("timeout"));
    return byName;
  }

  private static Map<Long, RecordedEvent> byScopeId(List<RecordedEvent> events) {
    var map = new TreeMap<Long, RecordedEvent>();
    events.forEach(e -> map.put(e.getLong("scopeId"), e));
    return map;
  }

  private static List<String> lines(String out) {
    return out.lines().filter(l -> l.startsWith("scope=")).toList();
  }

  private static List<RecordedEvent> named(List<RecordedEvent> events, String name) {
    return events.stream().filter(e -> name.equals(e.getString("scopeName"))).toList();
  }

  private static RecordedEvent only(List<RecordedEvent> events) {
    assertThat(events).hasSize(1);
    return events.get(0);
  }

  private static ScopeRecord scopeNamed(TraceModel model, String name) {
    var scopes = model.scopes().stream().filter(s -> name.equals(s.name())).toList();
    assertThat(scopes).as(name).hasSize(1);
    return scopes.get(0);
  }

  /** The task table row of {@code taskId} in {@code scope}. */
  private static String row(String html, ScopeRecord scope, long taskId) {
    int at =
        html.indexOf(
            "<tr data-scope-id=\"" + scope.scopeId() + "\" data-task-id=\"" + taskId + "\">");
    assertThat(at).isNotNegative();
    return html.substring(at, html.indexOf("</tr>", at));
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
      fail("ProducerCloseCauseSubject (" + mode + ") exited with " + exitCode + ":\n" + output);
    }
    return output;
  }
}
