package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A jar on the bootstrap class path that is not the {@code -javaagent} jar (issue #122): a
 * different file with the original name beside a renamed {@code agent.jar}, which the JVM adds
 * through the renamed jar's {@code Boot-Class-Path}, or a different agent jar on {@code
 * -Xbootclasspath/a:}. The agent refuses with one warning and traces nothing; a byte-identical copy
 * changes nothing.
 */
class AgentBootPathJarIT {

  private static final String RECORDING_TO = ChildJvm.AGENT_PREFIX + " recording to ";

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

  /**
   * Copies the fat-jar to {@code dir/relative}, creating directories; returns the absolute path.
   */
  private static Path copyAs(Path dir, String relative) throws Exception {
    Path target = dir.resolve(relative).toAbsolutePath();
    Files.createDirectories(target.getParent());
    Files.copy(fatJar, target, StandardCopyOption.REPLACE_EXISTING);
    return target;
  }

  /**
   * The fat-jar at {@code dir/relative} with one extra entry: the same agent classes, so it runs
   * this version's {@code premain}, but a different file, as another build of it would be.
   */
  private static Path differentCopyAs(Path dir, String relative) throws Exception {
    Path jar = copyAs(dir, relative);
    try (var zip = FileSystems.newFileSystem(URI.create("jar:" + jar.toUri()), Map.of())) {
      Files.writeString(zip.getPath("META-INF", "another-build.txt"), "not the javaagent jar");
    }
    assertThat(Files.mismatch(jar, fatJar)).isNotEqualTo(-1L);
    return jar;
  }

  private static String javaagent(Path jar, String args) {
    return "-javaagent:" + jar + "=" + args;
  }

  // --- criterion 1 ---

  @Test
  void differentJarWithTheOriginalNameBesideARenamedJarRefuses(@TempDir Path dir) throws Exception {
    Path agent = copyAs(dir, "lib/agent.jar");
    Path other = differentCopyAs(dir, "lib/" + originalName);
    Path jfr = dir.resolve("t.jfr");
    var run = ChildJvm.run(dir, List.of(javaagent(agent, "record=" + jfr)), "mixed");
    var without = ChildJvm.run(dir, List.of(), "mixed");

    assertSameProgram(run, without);
    assertThat(run.agentLines())
        .as(run.stderr())
        .containsExactly(
            ChildJvm.AGENT_PREFIX
                + " WARN not tracing: the JVM put "
                + other.toRealPath()
                + " on the bootstrap class path, because the Boot-Class-Path of the -javaagent"
                + " jar "
                + agent.toRealPath()
                + " names that file, and it is a different jar; remove "
                + other.toRealPath()
                + " or replace it with a copy of "
                + agent.toRealPath());
    assertThat(run.stderr()).doesNotContain("NoClassDefFoundError");
    assertThat(jfr).doesNotExist();
    assertThat(dir.resolve("t.html")).doesNotExist();
  }

  // --- criterion 2 ---

  @Test
  void identicalCopyWithTheOriginalNameBesideARenamedJarTraces(@TempDir Path dir) throws Exception {
    Path agent = copyAs(dir, "lib/agent.jar");
    copyAs(dir, "lib/" + originalName);
    Path jfr = dir.resolve("t.jfr");
    var run = ChildJvm.run(dir, List.of(javaagent(agent, "record=" + jfr)), "mixed");

    assertThat(run.exitCode()).as(run.stderr()).isZero();
    assertMixedScopeFullyTraced(jfr);
    assertThat(run.agentLines())
        .containsExactly(RECORDING_TO + jfr, ChildJvm.WRITTEN + dir.resolve("t.html"));
  }

  // --- criterion 3 ---

  @Test
  void differentJarOnXbootclasspathRefuses(@TempDir Path dir) throws Exception {
    Path agent = copyAs(dir, "lib/agent.jar");
    Path other = differentCopyAs(dir, "boot/other.jar");
    Path jfr = dir.resolve("t.jfr");
    var run =
        ChildJvm.run(
            dir, List.of("-Xbootclasspath/a:" + other, javaagent(agent, "record=" + jfr)), "mixed");
    var without = ChildJvm.run(dir, List.of(), "mixed");

    assertSameProgram(run, without);
    assertThat(run.agentLines())
        .as(run.stderr())
        .containsExactly(
            ChildJvm.AGENT_PREFIX
                + " WARN not tracing: the bootstrap class path holds the agent at "
                + other.toRealPath()
                + ", a different jar from the -javaagent jar "
                + agent.toRealPath()
                + "; remove "
                + other.toRealPath()
                + " from -Xbootclasspath/a, or put "
                + agent.toRealPath()
                + " there instead");
    assertThat(jfr).doesNotExist();
  }

  // --- criterion 5 ---

  /**
   * {@code -cp <original name>:<thin jar>} with the same original-name jar as {@code -javaagent}:
   * the JVM does not append the {@code -javaagent} jar, so the last copy is the thin jar. That is
   * not taken for the {@code -javaagent} jar: the agent traces and prints nothing new.
   */
  @Test
  void javaagentJarReachableFromTheClassPathBeforeTheThinJarTraces(@TempDir Path dir)
      throws Exception {
    Path agent = copyAs(dir, "lib/" + originalName);
    Path thin = fatJar.resolveSibling(originalName.replace("-agent.jar", ".jar"));
    assertThat(thin).as("the thin jar beside the fat-jar").exists();
    Path thinCopy = Files.copy(thin, dir.resolve("thin.jar"));
    Path jfr = dir.resolve("t.jfr");
    var run =
        ChildJvm.run(
            dir,
            List.of(javaagent(agent, "record=" + jfr)),
            List.of(agent.toString(), thinCopy.toString()),
            "mixed");

    assertThat(run.exitCode()).as(run.stderr()).isZero();
    assertMixedScopeFullyTraced(jfr);
    assertThat(run.agentLines())
        .containsExactly(RECORDING_TO + jfr, ChildJvm.WRITTEN + dir.resolve("t.html"));
  }

  // --- helpers ---

  /** Exactly the seven events of {@link ExitSubject}'s {@code mixed} scope. */
  private static void assertMixedScopeFullyTraced(Path jfr) throws Exception {
    var events = ScopeEvents.read(jfr);
    assertThat(events.opened(ExitSubject.MIXED_SCOPE)).hasSize(1);
    long id = events.opened(ExitSubject.MIXED_SCOPE).get(0).scopeId();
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

  /** Same exit code, stdout, and stderr once the agent's lines are removed. */
  private static void assertSameProgram(ChildJvm.Result with, ChildJvm.Result without) {
    assertThat(with.exitCode()).as(with.stderr()).isEqualTo(without.exitCode());
    assertThat(with.stdout()).isEqualTo(without.stdout());
    assertThat(withoutAgent(with.stderr())).isEqualTo(withoutAgent(without.stderr()));
  }

  private static List<String> withoutAgent(String stderr) {
    return stderr.lines().filter(l -> !l.startsWith(ChildJvm.AGENT_PREFIX)).toList();
  }
}
