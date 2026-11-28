package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The init script for Gradle-run tests (#193). Gradle is not run here; the properties the prototype
 * relied on (a real Gradle 9.6.1 with JDK 27 and JDK 21 toolchains) are asserted on the script's
 * text.
 */
class GradleTracingTest {

  private static final Path AGENT = Path.of("/tmp/agent dir/scope-tracer-agent-1.0-agent.jar");
  private static final Path DIR = Path.of("/tmp/scope-tracer-run-123");

  private final String script = GradleTracing.initScript(AGENT, DIR);

  @Test
  void everyPlaceholderIsFilledIn() {
    assertThat(GradleTracing.template()).contains("@AGENT_ARG@", "@RECORDING_ARG@");
    assertThat(script).doesNotContainPattern("@[A-Z_]+@");
  }

  @Test
  void theAgentAndTheRecordingAreTheArgumentsTracedLaunchAddsForAnIdeRun() {
    var apply =
        (TracedLaunch.Plan.Apply)
            TracedLaunch.plan(java.util.List.of(), TracedLaunch.MIN_JDK_MAJOR, AGENT, DIR);

    for (var arg : apply.extraVmArgs()) {
      if (!arg.equals("--enable-preview")) {
        assertThat(script).contains(GradleTracing.groovyString(arg));
      }
    }
    assertThat(script)
        .contains("'-javaagent:" + AGENT + "=html=false'")
        .contains("'-XX:StartFlightRecording=filename=" + DIR.resolve("scope-tracer-%p.jfr"));
  }

  @Test
  void enablePreviewIsAddedOnlyWhenTheTaskDoesNotAlreadyHaveIt() {
    assertThat(script).contains("if (!existing.contains(\"--enable-preview\"))");
  }

  @Test
  void eachRunGetsItsOwnRecordingPathSoASecondRunIsNotTheSameScript() {
    var other = GradleTracing.initScript(AGENT, Path.of("/tmp/scope-tracer-run-456"));

    assertThat(other).isNotEqualTo(script).contains("/tmp/scope-tracer-run-456");
    // %p: one recording per test JVM, which RunRecordings reads the pid back from.
    assertThat(RunRecordings.pidOf(DIR.resolve("scope-tracer-4242.jfr"))).isEqualTo(4242L);
  }

  @Test
  void itTouchesTestTasksOnlyAndCreatesNone() {
    assertThat(script).contains("tasks.withType(Test).configureEach");
    assertThat(Pattern.compile("withType\\(").matcher(script).results().count()).isEqualTo(1);
    assertThat(script)
        .doesNotContain("tasks.register")
        .doesNotContain("tasks.create")
        .doesNotContain("JavaExec")
        .doesNotContain("dependsOn")
        .doesNotContain("finalizedBy");
  }

  @Test
  void itReadsTheTasksOwnToolchainAndSkipsAJdkOlderThan27() {
    assertThat(script)
        .contains("test.javaLauncher.get()")
        .contains("launcher.metadata.languageVersion.asInt()")
        .contains("static final int MIN_JDK = " + TracedLaunch.MIN_JDK_MAJOR)
        .contains("if (major < ScopeTracerTestTasks.MIN_JDK)");
  }

  @Test
  void itLeavesATaskThatAlreadyAttachesTheAgentOrStartsARecordingAsItIs() {
    assertThat(script)
        .contains("arg.startsWith(\"-javaagent:\") && arg.contains(\"scope-tracer-agent\")")
        .contains("arg.startsWith(\"-XX:StartFlightRecording\")");
  }

  @Test
  void aTracedTaskIsNeverUpToDateNorTakenFromOrStoredInTheBuildCache() {
    assertThat(script)
        .contains("test.outputs.upToDateWhen(new ScopeTracerNever())")
        .containsPattern(
            "test\\.outputs\\.doNotCacheIf\\(\"[^\"]+\", new ScopeTracerAlways\\(\\)\\)")
        .doesNotContain("doNotCacheIf(\"it is traced by Scope Tracer\", new ScopeTracerNever");
    // The two specs mean what their names say.
    assertThat(script)
        .containsPattern(
            "class ScopeTracerAlways implements Spec<Task> \\{\\s*@Override\\s*boolean"
                + " isSatisfiedBy\\(Task task\\) \\{\\s*return true")
        .containsPattern(
            "class ScopeTracerNever implements Spec<Task> \\{\\s*@Override\\s*boolean"
                + " isSatisfiedBy\\(Task task\\) \\{\\s*return false");
  }

  @Test
  void aTaskTheScriptCannotPrepareIsNamedInTheNoteToo() {
    var configureEach = script.substring(script.indexOf("tasks.withType(Test).configureEach"));

    assertThat(configureEach).contains("ScopeTracerAttach.untraced(test, ");
  }

  @Test
  void theArgumentsAreAddedWhenTheTaskRunsSoTheyAreNotTaskInputs() {
    assertThat(script).contains("test.doFirst(new ScopeTracerAttach())");
    assertThat(script).doesNotContain("jvmArgumentProviders");
  }

  @Test
  void noFailureInTheScriptFailsTheBuild() {
    // Both places that run Gradle API calls catch everything and leave the task as it was.
    assertThat(Pattern.compile("catch \\(Throwable").matcher(script).results().count())
        .isGreaterThanOrEqualTo(3);
    assertThat(script).doesNotContain("throw ");
  }

  @Test
  void theUntracedNoteGoesInTheRunsOwnDirectory() {
    assertThat(script)
        .contains(GradleTracing.groovyString(GradleTracing.untracedFile(DIR).toString()));
    assertThat(GradleTracing.untracedFile(DIR))
        .isEqualTo(DIR.resolve("gradle").resolve("untraced-tasks.txt"));
  }

  /** In a subdirectory, so the glue's listing of the recording directory never takes it. */
  @Test
  void theScriptAndTheNoteAreInASubdirectoryOfTheRecordingDirectory() {
    assertThat(GradleTracing.initScriptFile(DIR).getParent()).isEqualTo(DIR.resolve("gradle"));
    assertThat(GradleTracing.untracedFile(DIR).getParent()).isEqualTo(DIR.resolve("gradle"));
  }

  @Test
  void groovyStringEscapesWhatWouldEndOrChangeTheLiteral() {
    assertThat(GradleTracing.groovyString("C:\\Users\\a b\\x.jar"))
        .isEqualTo("'C:\\\\Users\\\\a b\\\\x.jar'");
    assertThat(GradleTracing.groovyString("it's")).isEqualTo("'it\\'s'");
    assertThat(GradleTracing.groovyString("a\nb\tc\rd")).isEqualTo("'a\\nb\\tc\\rd'");
    assertThat(GradleTracing.groovyString("\u0001")).isEqualTo("'\\u0001'");
    // Single quotes: Groovy interpolates nothing, so $ stays as it is.
    assertThat(GradleTracing.groovyString("${x}")).isEqualTo("'${x}'");
  }

  @Test
  void aWindowsPathIsEscapedInTheScript() {
    var script =
        GradleTracing.initScript(
            Path.of("C:\\Temp\\scope-tracer-agent-1-agent.jar"), Path.of("C:\\Temp\\run"));

    assertThat(script).doesNotContain("'-javaagent:C:\\Temp");
  }

  @Test
  void noNoteMeansNoNotice() {
    assertThat(GradleTracing.untracedNotice(null)).isNull();
    assertThat(GradleTracing.untracedNotice("")).isNull();
    assertThat(GradleTracing.untracedNotice("\n  \n")).isNull();
  }

  @Test
  void oneUntracedTaskIsNamedWithItsReason() {
    assertThat(GradleTracing.untracedNotice(":app:test\tits JDK is 21, older than 27\n"))
        .isEqualTo("This test task ran without tracing:\n:app:test: its JDK is 21, older than 27.");
  }

  @Test
  void severalUntracedTasksAreNamedOnceEachInTheOrderTheyRan() {
    var notice =
        GradleTracing.untracedNotice(":b:test\treason b\n:a:test\treason a\n:b:test\treason b\n");

    assertThat(notice)
        .startsWith("These 2 test tasks ran without tracing:")
        .endsWith("\n:b:test: reason b.\n:a:test: reason a.");
  }

  @Test
  void aLineWithoutATabIsShownAsItIs() {
    assertThat(GradleTracing.untracedNotice("something odd")).endsWith("\nsomething odd.");
  }
}
