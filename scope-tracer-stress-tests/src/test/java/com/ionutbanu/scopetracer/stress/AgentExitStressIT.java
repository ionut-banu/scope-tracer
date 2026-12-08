package com.ionutbanu.scopetracer.stress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.analyzer.JfrParser;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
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
 * <p>Each repetition ends one of two ways, and nothing else passes. Either the recording parses and
 * the report, the 32 unfinished held scopes and the closed looping scopes are all there with no
 * warning; or the recording is the known torn file of JFR on JDK 27.0.1.1 (about one run in four
 * here, #118: JFR's string pool, event strings over 16 characters, virtual threads still emitting
 * as the shutdown hook dumps), the parser fails with the JDK reader's message, the agent logs
 * exactly one {@code auto-HTML generation failed} warning with it and writes no {@code .html}. The
 * number of runs of the second kind is printed per route. The exit code, the timeout and "no
 * temporary file" hold either way.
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

  /**
   * What the JDK reader says about a recording whose event kept a size of 0 (#118): the zero size
   * itself, or, reading on from there, an unknown string encoding or a read past the end of the
   * file. All three were seen. The last two are what a truncated or overwritten file gives too, so
   * they count only together with {@link #assertWholeChunk}.
   */
  private static final Pattern TORN_RECORDING =
      Pattern.compile(
          ".*(Event can't have zero size|Unknown string encoding"
              + "|Trying to read at \\d+, but file is only \\d+ bytes).*",
          Pattern.DOTALL);

  /**
   * A torn recording is still a whole chunk. The smallest seen was 187 KB; below half of that the
   * file is a stub or was cut short, not the #118 case.
   */
  private static final long MIN_TORN_BYTES = 100_000;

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

    int truncatedRuns = 0;
    for (int repetition = 1; repetition <= REPETITIONS; repetition++) {
      if (runRepetition(route, agentJar, testClassesDir, repetition)) truncatedRuns++;
    }
    System.err.println(
        "AgentExitStressIT: route %s, %d of %d repetitions hit the known JDK JFR truncation (#118)"
            .formatted(route, truncatedRuns, REPETITIONS));
  }

  private static boolean runRepetition(
      String route, String agentJar, String testClassesDir, int repetition) throws Exception {
    Path dir = Files.createTempDirectory("stress-exit-" + route + "-");
    Path jfr = dir.resolve("exit.jfr");
    Path html = dir.resolve("exit.html");
    Path stdout = dir.resolve("stdout.txt");
    Path stderr = dir.resolve("stderr.txt");
    boolean passed = false;
    boolean truncated = false;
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
      assertThat(jfr).as("recording%n%s", context).exists();
      try (Stream<Path> files = Files.list(dir)) {
        assertThat(files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".tmp")))
            .as("temporary files left%n%s", context)
            .isEmpty();
      }
      List<String> agentLines =
          Files.readAllLines(stderr).stream().filter(l -> l.startsWith("[scope-tracer]")).toList();
      List<String> warnings = agentLines.stream().filter(l -> l.contains("WARN")).toList();
      List<String> written =
          agentLines.stream().filter(l -> l.contains("HTML report written to")).toList();

      TraceModel model = null;
      IOException unreadable = null;
      try {
        model = JfrParser.parse(jfr);
      } catch (IOException e) {
        unreadable = e;
      }

      if (unreadable == null) {
        assertThat(warnings).as("warnings%n%s", context).isEmpty();
        assertThat(written).as("report lines%n%s", context).hasSize(1);
        assertThat(html).as("report%n%s", context).exists();
        var scopes = model.scopes();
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
      } else {
        // The known JDK 27 JFR limitation (#118, _docs/decisions.md): see the class comment. Only
        // that family of failures is accepted, and the agent must have said so exactly once.
        assertThat(unreadable.getMessage())
            .as("a truncated recording must fail the known way%n%s", context)
            .matches(TORN_RECORDING);
        assertThat(html).as("no report for an unreadable recording%n%s", context).doesNotExist();
        assertThat(written).as("report lines%n%s", context).isEmpty();
        assertThat(warnings)
            .as("exactly one auto-HTML warning%n%s", context)
            .hasSize(1)
            .allSatisfy(
                w -> {
                  assertThat(w).contains("auto-HTML generation failed");
                  assertThat(w).matches(TORN_RECORDING);
                });
        assertWholeChunk(jfr, context);
        truncated = true;
        System.err.println(
            "AgentExitStressIT: route "
                + route
                + ", repetition "
                + repetition
                + " hit the known JDK JFR truncation ("
                + unreadable.getMessage()
                + ")");
      }
      passed = true;
      return truncated;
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

  /** The file starts with the JFR magic and its chunk header's size is the file's size. */
  private static void assertWholeChunk(Path jfr, String context) throws IOException {
    byte[] bytes = Files.readAllBytes(jfr);
    assertThat(bytes.length)
        .as("a torn recording is more than a stub%n%s", context)
        .isGreaterThanOrEqualTo((int) MIN_TORN_BYTES);
    var header = java.nio.ByteBuffer.wrap(bytes);
    assertThat(header.getInt()).as("chunk magic%n%s", context).isEqualTo(0x464c5200);
    header.getInt(); // version
    assertThat(header.getLong())
        .as("chunk size in the header is the file size%n%s", context)
        .isEqualTo(bytes.length);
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
