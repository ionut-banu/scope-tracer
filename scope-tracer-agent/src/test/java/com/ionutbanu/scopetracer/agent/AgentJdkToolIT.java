package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code JAVA_TOOL_OPTIONS} with the agent's {@code record}, as a service has it, is inherited by
 * the JDK's tools: they start no recording of the agent's, every other JVM still does (#365). Each
 * test runs real programs from {@code java.home/bin}.
 */
class AgentJdkToolIT {

  private static final String NOTHING =
      ChildJvm.AGENT_PREFIX + " nothing is recorded: this is a JDK tool (module ";
  private static final String RECORDING_TO = ChildJvm.AGENT_PREFIX + " recording to ";
  private static final String SCOPE = "launched";

  private static String agent;

  @BeforeAll
  static void requireFatJar() {
    agent = ChildJvm.agentJar();
    assumeTrue(
        agent != null && ChildJvm.testClassesDir() != null,
        "Skipping agent IT: run 'mvn verify' to build the fat-jar and execute these tests.");
  }

  /** The five tools of the issue, and the module each is launched from. */
  private static Map<List<String>, String> tools(Path recording) {
    var tools = new LinkedHashMap<List<String>, String>();
    tools.put(List.of("jcmd", "-l"), "jdk.jcmd");
    tools.put(List.of("jps"), "jdk.jcmd");
    tools.put(List.of("jfr", "summary", recording.toString()), "jdk.jfr");
    tools.put(List.of("javac", "-version"), "jdk.compiler");
    tools.put(List.of("keytool", "-help"), "java.base");
    return tools;
  }

  @Test
  void toolsLeaveARecordingAsItIsAndSayOnceThatTheyRecordNothing(@TempDir Path dir)
      throws Exception {
    Path jfr = completeRecording(dir);
    byte[] before = Files.readAllBytes(jfr);

    for (var tool : tools(jfr).entrySet()) {
      var with = tool(dir, "record=" + jfr, tool.getKey());

      assertNothingRecorded(with, tool.getValue());
      assertThat(Files.readAllBytes(jfr)).as("after %s", tool.getKey()).isEqualTo(before);
      assertSameAsWithoutAgent(dir, tool.getKey(), with);
    }
    var summary = tool(dir, "record=" + jfr, List.of("jfr", "summary", jfr.toString()));
    assertThat(summary.exitCode()).as(summary.stderr()).isZero();
    assertThat(summary.stdout())
        .containsPattern("com\\.ionutbanu\\.scopetracer\\.ScopeOpened +1 ")
        .containsPattern("com\\.ionutbanu\\.scopetracer\\.TaskForked +1 ")
        .containsPattern("com\\.ionutbanu\\.scopetracer\\.ScopeClosed +1 ");
  }

  @Test
  void toolsCreateNeitherAMissingFileNorItsDirectory(@TempDir Path dir) throws Exception {
    Path input = completeRecording(dir);
    Path missing = dir.resolve("missing");
    Path jfr = missing.resolve("trace.jfr");

    for (var tool : tools(input).entrySet()) {
      assertNothingRecorded(tool(dir, "record=" + jfr, tool.getKey()), tool.getValue());
      assertThat(missing).as("after %s", tool.getKey()).doesNotExist();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void toolsLeaveNoDefaultNamedFile(boolean intoDirectory, @TempDir Path dir) throws Exception {
    Path input = completeRecording(Files.createDirectory(dir.resolve("input")));
    Path work = Files.createDirectory(dir.resolve("work"));
    Path target = Files.createDirectory(dir.resolve("target"));
    String args = intoDirectory ? "record=" + target : "record";

    for (var tool : tools(input).entrySet()) {
      assertNothingRecorded(tool(work, args, tool.getKey()), tool.getValue());
      assertThat(work).as("after %s", tool.getKey()).isEmptyDirectory();
      assertThat(target).as("after %s", tool.getKey()).isEmptyDirectory();
    }
  }

  @Test
  void toolsGiveNoCannotRecordWarningForAnUnwritableLocation(@TempDir Path dir) throws Exception {
    Path input = completeRecording(dir);
    // under a regular file: unwritable for root too
    Path jfr = Files.createFile(dir.resolve("plain-file")).resolve("trace.jfr");

    for (var tool : tools(input).entrySet()) {
      assertNothingRecorded(tool(dir, "record=" + jfr, tool.getKey()), tool.getValue());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "record=false"})
  void toolsSayNothingWithoutRecord(String args, @TempDir Path dir) throws Exception {
    Path input = completeRecording(dir);

    for (List<String> tool : tools(input).keySet()) {
      var run = tool(dir, args, tool);

      assertThat(run.exitCode()).as(run.stderr()).isZero();
      assertThat(run.agentLines()).as("%s", tool).isEmpty();
    }
  }

  /** The loss the issue is about: a tool run after the service's recording has been written. */
  @Test
  void jcmdKeepsWhatItsJfrStopWroteForTheService(@TempDir Path dir) throws Exception {
    Path jfr = dir.resolve("service.jfr");
    String args = "record=" + jfr;
    try (var service = ChildJvm.start(dir, toolEnvironment(args), List.of(), List.of(), "stdin")) {
      service.awaitStdout(ExitSubject.READY);
      String pid = Long.toString(service.pid());

      var stop = tool(dir, args, List.of("jcmd", pid, "JFR.stop", "name=" + AgentRecording.NAME));

      assertNothingRecorded(stop, "jdk.jcmd");
      service.awaitStderrStartingWith(ChildJvm.WRITTEN);
      assertThat(ScopeEvents.read(jfr).opened(ExitSubject.EXIT_SCOPE)).hasSize(1);
      byte[] written = Files.readAllBytes(jfr);

      assertNothingRecorded(tool(dir, args, List.of("jcmd", "-l")), "jdk.jcmd");

      assertThat(Files.readAllBytes(jfr)).isEqualTo(written);
      service.writeStdin("go");
      var run = service.finish();
      assertThat(run.exitCode()).as(run.stderr()).isZero();
    }
  }

  @Test
  void classPathApplicationStillRecords(@TempDir Path dir) throws Exception {
    Path traces = Files.createDirectory(dir.resolve("traces"));
    try (var child =
        ChildJvm.start(
            dir, toolEnvironment("record=" + traces), List.of(), List.of(), "scopes", SCOPE)) {
      assertRecorded(child.finish(), traces);
    }
  }

  @Test
  void jarAndSourceFileAndUserModuleStillRecord(@TempDir Path dir) throws Exception {
    Path sources = Files.createDirectories(dir.resolve("src").resolve("demo"));
    Path main = sources.resolve("Main.java");
    Files.writeString(main, "package demo;\n" + program("Main"));
    Path moduleInfo = sources.getParent().resolve("module-info.java");
    Files.writeString(moduleInfo, "module demo.app {}\n");
    Path mods = dir.resolve("mods");
    Path module = mods.resolve("demo.app");
    var javac = new ArrayList<>(List.of("javac"));
    javac.addAll(ChildJvm.previewFlags());
    if (!ChildJvm.previewFlags().isEmpty()) {
      javac.addAll(List.of("--release", Integer.toString(Runtime.version().feature())));
    }
    javac.addAll(List.of("-d", module.toString(), moduleInfo.toString(), main.toString()));
    var compiled = run(dir, Map.of(), javac);
    assertThat(compiled.exitCode()).as(compiled.stderr()).isZero();

    Path jar = dir.resolve("app.jar");
    var manifest = new Manifest();
    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "demo.Main");
    try (OutputStream out = Files.newOutputStream(jar);
        var entries = new JarOutputStream(out, manifest)) {
      entries.putNextEntry(new JarEntry("demo/Main.class"));
      Files.copy(module.resolve("demo").resolve("Main.class"), entries);
    }
    Path source = dir.resolve("Source.java");
    Files.writeString(source, program("Source"));
    var sourceLaunch = new ArrayList<>(List.of("java"));
    if (!ChildJvm.previewFlags().isEmpty()) {
      sourceLaunch.addAll(List.of("--source", Integer.toString(Runtime.version().feature())));
    }
    sourceLaunch.add(source.toString());

    var launches =
        Map.of(
            "jar", List.of("java", "-jar", jar.toString()),
            "source", List.<String>copyOf(sourceLaunch),
            "module", List.of("java", "-p", mods.toString(), "-m", "demo.app/demo.Main"));
    for (var launch : launches.entrySet()) {
      Path traces = Files.createDirectory(dir.resolve("traces-" + launch.getKey()));
      assertRecorded(tool(dir, "record=" + traces, launch.getValue()), traces);
    }
  }

  @Test
  void jshellItselfRecordsNothingAndTheJvmRunningTheSnippetRecords(@TempDir Path dir)
      throws Exception {
    Path traces = Files.createDirectory(dir.resolve("traces"));
    var command = new ArrayList<>(List.of("jshell", "-q"));
    command.addAll(ChildJvm.previewFlags());
    command.add("-");
    String snippet =
        "try (var scope = java.util.concurrent.StructuredTaskScope.open("
            + "java.util.concurrent.StructuredTaskScope.Joiner.awaitAllSuccessfulOrThrow(), "
            + "c -> c.withName(\""
            + SCOPE
            + "\"))) { scope.fork(() -> 1); scope.join(); }\n/exit\n";

    ChildJvm.Result run;
    try (var jshell =
        ChildJvm.startCommand(dir, toolEnvironment("record=" + traces), resolve(command))) {
      jshell.writeStdin(snippet);
      jshell.closeStdin();
      run = jshell.finish();
    }

    assertThat(run.exitCode()).as(run.stderr()).isZero();
    // jshell does not relay what the snippet JVM prints while it starts (not even the JVM's own
    // "Picked up" line), so its "recording to" is not seen here. The report it writes at exit is,
    // and only a recording gives one.
    assertThat(run.agentLines())
        .contains(NOTHING + "jdk.jshell)")
        .filteredOn(l -> l.startsWith(NOTHING))
        .hasSize(1);
    assertThat(run.writtenReports()).hasSize(1);
    List<Path> jfrs = AgentReportAtExitIT.filesEndingWith(traces, ".jfr");
    assertThat(jfrs).hasSize(1);
    assertThat(ScopeEvents.read(jfrs.get(0)).opened(SCOPE)).hasSize(1);
  }

  // --- helpers ---

  private static String program(String className) {
    return """
        import java.util.concurrent.StructuredTaskScope;
        import java.util.concurrent.StructuredTaskScope.Joiner;

        public class %s {
          public static void main(String[] args) throws Exception {
            try (var scope =
                StructuredTaskScope.open(
                    Joiner.awaitAllSuccessfulOrThrow(), c -> c.withName("%s"))) {
              scope.fork(() -> 1);
              scope.join();
            }
          }
        }
        """
        .formatted(className, SCOPE);
  }

  private static Path completeRecording(Path dir) throws Exception {
    Path jfr = dir.resolve("complete.jfr");
    var run =
        ChildJvm.run(
            dir, List.of("-javaagent:" + agent + "=html=false,record=" + jfr), "scopes", SCOPE);
    assertThat(run.exitCode()).as(run.stderr()).isZero();
    assertThat(ScopeEvents.read(jfr).opened(SCOPE)).hasSize(1);
    return jfr;
  }

  /** {@code JAVA_TOOL_OPTIONS} with the agent and {@code agentArgs}; {@code null}: no agent. */
  private static Map<String, String> toolEnvironment(String agentArgs) {
    var options = new ArrayList<>(ChildJvm.previewFlags());
    if (agentArgs != null) {
      options.add("-javaagent:" + agent + (agentArgs.isEmpty() ? "" : "=" + agentArgs));
    }
    return Map.of("JAVA_TOOL_OPTIONS", String.join(" ", options));
  }

  private static List<String> resolve(List<String> command) {
    var resolved = new ArrayList<>(command);
    resolved.set(0, ChildJvm.javaHome().resolve("bin").resolve(command.get(0)).toString());
    return resolved;
  }

  private static ChildJvm.Result run(Path dir, Map<String, String> env, List<String> command)
      throws Exception {
    try (var child = ChildJvm.startCommand(dir, env, resolve(command))) {
      child.closeStdin();
      return child.finish();
    }
  }

  private static ChildJvm.Result tool(Path dir, String agentArgs, List<String> command)
      throws Exception {
    return run(dir, toolEnvironment(agentArgs), command);
  }

  private static void assertNothingRecorded(ChildJvm.Result run, String module) {
    assertThat(run.exitCode()).as(run.stderr()).isZero();
    assertThat(run.agentLines()).containsExactly(NOTHING + module + ")");
    assertThat(run.stdout()).doesNotContain(ChildJvm.AGENT_PREFIX);
  }

  /** Exit code, stdout and the JVM's own stderr as with {@code JAVA_TOOL_OPTIONS} agent-free. */
  private static void assertSameAsWithoutAgent(Path dir, List<String> command, ChildJvm.Result with)
      throws Exception {
    var without = tool(dir, null, command);
    assertThat(with.exitCode()).isEqualTo(without.exitCode());
    if (command.get(0).equals("jps") || command.get(0).equals("jcmd")) {
      // these list the running JVMs, so only the shape of a line can be compared
      for (var result : List.of(with, without)) {
        assertThat(result.stdout().lines()).isNotEmpty().allMatch(l -> l.matches("\\d+( .*)?"));
      }
    } else {
      assertThat(with.stdout()).isEqualTo(without.stdout());
    }
    assertThat(withoutPickedUp(with)).isEqualTo(withoutPickedUp(without));
  }

  private static List<String> withoutPickedUp(ChildJvm.Result run) {
    return run.stderrWithoutAgent().lines().filter(l -> !l.startsWith("Picked up ")).toList();
  }

  private static void assertRecorded(ChildJvm.Result run, Path traces) throws Exception {
    assertThat(run.exitCode()).as(run.stderr()).isZero();
    assertThat(run.stderr()).doesNotContain(NOTHING);
    assertThat(run.agentLines()).anyMatch(l -> l.startsWith(RECORDING_TO));
    List<Path> jfrs = AgentReportAtExitIT.filesEndingWith(traces, ".jfr");
    assertThat(jfrs).hasSize(1);
    assertThat(ScopeEvents.read(jfrs.get(0)).opened(SCOPE)).hasSize(1);
  }
}
