package com.ionutbanu.scopetracer.stress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.analyzer.JfrParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Forks a child JVM with the scope-tracer agent attached that calls {@code System.exit(7)} while
 * {@link AgentExitStressSubject}'s virtual threads still have scopes running, and checks the
 * at-exit report: the exit code, an {@code .html} report next to the {@code .jfr}, no temporary
 * file left, one {@code HTML report written to} line and no {@code [scope-tracer] WARN} line. The
 * three other stress subjects end with a programmatic {@code Recording.dump(path)}, which has no
 * destination and so never reaches the at-exit report (#118).
 *
 * <p>Two routes, each a fresh child JVM per repetition: the agent's own recording ({@code
 * record=<file>}) and {@code -XX:StartFlightRecording=filename=<file>,dumponexit=true}. Tuned by
 * {@code stress.exitThreads} (default 32) and {@code stress.repetitions} (default 1). A failure
 * keeps the child's directory, with the {@code .jfr}, the {@code .html} and the child's output.
 */
class AgentExitStressIT {

  private static final int THREADS = Integer.getInteger("stress.exitThreads", 32);
  private static final int REPETITIONS = Integer.getInteger("stress.repetitions", 1);
  private static final long CHILD_TIMEOUT_SECONDS = 120;

  @ParameterizedTest
  @ValueSource(strings = {"record", "dumponexit"})
  @Timeout(value = 90, unit = TimeUnit.MINUTES)
  void exitWithScopesRunningLeavesAReportAndNoWarning(String route) throws Exception {
    String agentJar = System.getProperty("agentJar", "");
    assumeTrue(
        !agentJar.isBlank() && Files.exists(Path.of(agentJar)),
        "Skipping agent stress IT: build the agent fat-jar first (mvn -DskipTests package).");
    String testClassesDir = System.getProperty("testClassesDir", "");
    assumeTrue(!testClassesDir.isBlank(), "testClassesDir system property not set.");

    for (int repetition = 1; repetition <= REPETITIONS; repetition++) {
      runRepetition(route, agentJar, testClassesDir, repetition);
    }
  }

  private static void runRepetition(
      String route, String agentJar, String testClassesDir, int repetition) throws Exception {
    Path dir = Files.createTempDirectory("stress-exit-" + route + "-");
    Path jfr = dir.resolve("exit.jfr");
    Path html = dir.resolve("exit.html");
    Path stdout = dir.resolve("stdout.txt");
    Path stderr = dir.resolve("stderr.txt");
    boolean passed = false;
    try {
      String agent = "-javaagent:" + agentJar + (route.equals("record") ? "=record=" + jfr : "");
      var args = new ArrayList<String>();
      if (route.equals("dumponexit")) {
        args.add("-XX:StartFlightRecording=filename=" + jfr + ",dumponexit=true");
      }
      int exit = runSubject(agent, args, testClassesDir, dir, stdout, stderr);

      String context =
          "route %s, repetition %d of %d, kept at %s%nstdout:%n%s%nstderr:%n%s"
              .formatted(
                  route,
                  repetition,
                  REPETITIONS,
                  dir,
                  Files.readString(stdout),
                  Files.readString(stderr));
      assertThat(exit).as("exit code%n%s", context).isEqualTo(AgentExitStressSubject.EXIT_CODE);
      assertThat(html).as("report%n%s", context).exists();
      assertThat(jfr).as("recording%n%s", context).exists();
      try (Stream<Path> files = Files.list(dir)) {
        assertThat(files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".tmp")))
            .as("temporary files left%n%s", context)
            .isEmpty();
      }
      List<String> agentLines =
          Files.readAllLines(stderr).stream().filter(l -> l.startsWith("[scope-tracer]")).toList();
      assertThat(agentLines.stream().filter(l -> l.contains("WARN")))
          .as("warnings%n%s", context)
          .isEmpty();
      assertThat(agentLines.stream().filter(l -> l.contains("HTML report written to")))
          .as("report lines%n%s", context)
          .hasSize(1);

      var scopes = JfrParser.parse(jfr).scopes();
      long held =
          scopes.stream()
              .filter(s -> AgentExitStressSubject.HELD_SCOPE.equals(s.name()))
              .filter(s -> s.closeTime() == null)
              .count();
      long looped =
          scopes.stream()
              .filter(s -> AgentExitStressSubject.LOOP_SCOPE.equals(s.name()))
              .filter(s -> s.closeTime() != null)
              .count();
      assertThat(held).as("held scopes without a close time%n%s", context).isEqualTo(THREADS);
      assertThat(looped).as("closed looping scopes%n%s", context).isGreaterThanOrEqualTo(THREADS);
      assertThat(Files.readString(html))
          .as("report content%n%s", context)
          .contains(AgentExitStressSubject.HELD_SCOPE)
          .contains(AgentExitStressSubject.LOOP_SCOPE);
      passed = true;
    } finally {
      if (passed) {
        try (Stream<Path> files = Files.walk(dir)) {
          for (Path p : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
            Files.deleteIfExists(p);
          }
        }
      } else {
        System.err.println("Keeping child directory for diagnosis: " + dir);
      }
    }
  }

  private static int runSubject(
      String agent, List<String> jvmArgs, String testClassesDir, Path dir, Path stdout, Path stderr)
      throws IOException, InterruptedException {
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var command = new ArrayList<String>();
    command.add(java);
    if (Boolean.parseBoolean(System.getProperty("scopetracer.test.preview", "true"))) {
      command.add("--enable-preview");
    }
    command.add("-Xlog:jfr+startup=off");
    command.add(agent);
    command.addAll(jvmArgs);
    command.addAll(
        List.of(
            "-cp",
            testClassesDir,
            AgentExitStressSubject.class.getName(),
            Integer.toString(THREADS)));
    // Output goes to files, so the child never blocks on a full pipe and a failure keeps it.
    var proc =
        new ProcessBuilder(command)
            .directory(dir.toFile())
            .redirectOutput(stdout.toFile())
            .redirectError(stderr.toFile())
            .start();
    if (!proc.waitFor(CHILD_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
      proc.destroyForcibly();
      fail(
          "AgentExitStressSubject did not exit within %d s (kept at %s)",
          CHILD_TIMEOUT_SECONDS, dir);
    }
    return proc.exitValue();
  }
}
