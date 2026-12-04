package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The agent attached more than once to one JVM (issue #124): every scope is still instrumented
 * once, the jar is appended to the bootstrap class path at most once, and each later {@code
 * -javaagent} prints one warning and does nothing else. Each test runs {@link ExitSubject} in a
 * child JVM with the fat-jar copied into a fresh temporary directory, under its original name or as
 * {@code agent.jar}.
 */
class AgentDoubleAttachIT {

  private static final String ALREADY_ATTACHED =
      ": the agent is already attached, and the first one's arguments apply";
  private static final String IGNORING =
      ChildJvm.AGENT_PREFIX + " WARN ignoring another -javaagent";
  private static final String APPENDED = " to the bootstrap class path, because the jar is not";

  private static Path fatJar;
  private static String originalName;

  @BeforeAll
  static void requireFatJar() {
    String agent = ChildJvm.agentJar();
    assumeTrue(
        agent != null && ChildJvm.testClassesDir() != null,
        "Skipping agent IT: run 'mvn verify' to build the fat-jar and execute these tests.");
    fatJar = Path.of(agent);
    originalName = fatJar.getFileName().toString();
  }

  private static Path copyAs(Path dir, String relative) throws Exception {
    Path target = dir.resolve(relative).toAbsolutePath();
    Files.createDirectories(target.getParent());
    Files.copy(fatJar, target, StandardCopyOption.REPLACE_EXISTING);
    return target;
  }

  private static String javaagent(Path jar, String args) {
    return "-javaagent:" + jar + (args.isEmpty() ? "" : "=" + args);
  }

  /** The two jars a test attaches: {@code original} under the manifest's name, or renamed. */
  private static Path jar(Path dir, String kind) throws Exception {
    return kind.equals("original")
        ? copyAs(dir, "original/" + originalName)
        : copyAs(dir, kind + "/agent.jar");
  }

  /** Exactly the seven events of {@link ExitSubject}'s {@code mixed} scope, each scope once. */
  private static void assertMixedScopeTracedOnce(Path jfr) throws Exception {
    var events = ScopeEvents.read(jfr);
    assertThat(events.opened(ExitSubject.MIXED_SCOPE)).hasSize(1);
    long id = events.opened(ExitSubject.MIXED_SCOPE).get(0).scopeId();
    assertThat(events.scopeIdsNamed(ExitSubject.MIXED_SCOPE)).containsExactly(id);
    assertThat(events.events().stream().filter(e -> e.scopeId() == id).map(e -> e.type()))
        .containsExactlyInAnyOrder(
            "ScopeOpened",
            "TaskForked",
            "TaskForked",
            "TaskSucceeded",
            "TaskFailed",
            "ScopeCancelled",
            "ScopeClosed");
  }

  private static List<String> ignoringLines(ChildJvm.Result run) {
    return run.stderr().lines().filter(l -> l.startsWith(IGNORING)).toList();
  }

  private static long appendedLines(ChildJvm.Result run) {
    return run.stderr().lines().filter(l -> l.contains(APPENDED)).count();
  }

  // --- criteria 1 to 3: one jar twice, or the original and a renamed copy in either order ---

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {"original,original", "renamed,renamed", "original,renamed", "renamed,original"})
  void agentGivenTwiceTracesEveryScopeOnce(String kinds, @TempDir Path dir) throws Exception {
    String[] kind = kinds.split(",");
    Path first = jar(dir, kind[0]);
    // the same file when both are the same kind, as -javaagent:a.jar -javaagent:a.jar
    Path second = kind[0].equals(kind[1]) ? first : jar(dir, kind[1]);
    Path jfr = dir.resolve("t.jfr");
    var run =
        ChildJvm.run(
            dir, List.of(javaagent(first, "record=" + jfr), javaagent(second, "")), "mixed");

    assertThat(run.exitCode()).as(run.stderr()).isZero();
    assertMixedScopeTracedOnce(jfr);
    assertThat(ignoringLines(run)).as(run.stderr()).containsExactly(IGNORING + ALREADY_ATTACHED);
    // The JVM reads every -javaagent jar's manifest, and appends its Boot-Class-Path, before it
    // calls the first premain: with the original name anywhere on the command line the bootstrap
    // loader already has the agent, and nothing is appended at run time, in either order.
    assertThat(appendedLines(run))
        .as("added lines in%n%s", run.stderr())
        .isEqualTo(kinds.contains("original") ? 0 : 1);
    assertThat(run.writtenReports()).hasSize(1);
  }

  @Test
  void twoCopiesOfARenamedJarAtDifferentPathsTraceOnce(@TempDir Path dir) throws Exception {
    Path a = copyAs(dir, "a/agent.jar");
    Path b = copyAs(dir, "b/other.jar");
    Path jfr = dir.resolve("t.jfr");
    var run = ChildJvm.run(dir, List.of(javaagent(a, "record=" + jfr), javaagent(b, "")), "mixed");

    assertThat(run.exitCode()).as(run.stderr()).isZero();
    assertMixedScopeTracedOnce(jfr);
    assertThat(ignoringLines(run)).containsExactly(IGNORING + ALREADY_ATTACHED);
    assertThat(appendedLines(run)).isEqualTo(1);
  }

  // --- criterion 4: one warning per later -javaagent ---

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"original", "renamed"})
  void threeTimesGiveTwoWarnings(String kind, @TempDir Path dir) throws Exception {
    Path jar = jar(dir, kind);
    Path jfr = dir.resolve("t.jfr");
    var run =
        ChildJvm.run(
            dir,
            List.of(javaagent(jar, "record=" + jfr), javaagent(jar, ""), javaagent(jar, "")),
            "mixed");

    assertThat(run.exitCode()).as(run.stderr()).isZero();
    assertMixedScopeTracedOnce(jfr);
    assertThat(ignoringLines(run))
        .containsExactly(IGNORING + ALREADY_ATTACHED, IGNORING + ALREADY_ATTACHED);
  }

  // --- criterion 5: the later -javaagent's arguments are neither applied nor parsed ---

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"original", "renamed"})
  void laterArgumentsAreNamedAndIgnored(String kind, @TempDir Path dir) throws Exception {
    Path jar = jar(dir, kind);
    Path a = dir.resolve("a.jfr");
    Path b = dir.resolve("b.jfr");
    String later = "record=" + b + ",bogus";
    var run =
        ChildJvm.run(dir, List.of(javaagent(jar, "record=" + a), javaagent(jar, later)), "mixed");

    assertThat(run.exitCode()).as(run.stderr()).isZero();
    assertMixedScopeTracedOnce(a);
    assertThat(b).doesNotExist();
    assertThat(dir.resolve("b.html")).doesNotExist();
    assertThat(run.writtenReports()).hasSize(1);
    assertThat(ignoringLines(run))
        .containsExactly(IGNORING + " (arguments '" + later + "')" + ALREADY_ATTACHED);
    assertThat(run.stderr()).doesNotContain("unknown agent argument");
    assertThat(run.agentLines().stream().filter(l -> l.contains("WARN")))
        .as("WARN lines")
        .hasSize(1);
  }

  // --- criterion 6: the program is unchanged ---

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"return", "exit"})
  void programIsUnchangedWithTheAgentGivenTwice(String mode, @TempDir Path dir) throws Exception {
    Path original = jar(dir, "original");
    Path renamed = jar(dir, "renamed");
    var without = ChildJvm.run(dir, List.of(), mode);
    var runs = new ArrayList<ChildJvm.Result>();
    runs.add(ChildJvm.run(dir, List.of(javaagent(original, ""), javaagent(original, "")), mode));
    runs.add(ChildJvm.run(dir, List.of(javaagent(renamed, ""), javaagent(renamed, "")), mode));

    for (var with : runs) {
      assertThat(with.exitCode())
          .as("exit code; stderr:%n%s", with.stderr())
          .isEqualTo(without.exitCode());
      assertThat(with.stdout()).as("stdout").isEqualTo(without.stdout());
      assertThat(withoutAgentOrCds(with.stderr()))
          .as("stderr without [scope-tracer] and CDS lines")
          .isEqualTo(withoutAgentOrCds(without.stderr()));
      assertThat(ignoringLines(with)).hasSize(1);
    }
  }

  private static List<String> withoutAgentOrCds(String stderr) {
    return stderr
        .lines()
        .filter(l -> !l.startsWith(ChildJvm.AGENT_PREFIX))
        .filter(l -> !l.contains(AgentRenamedJarIT.CDS_WARNING))
        .toList();
  }
}
