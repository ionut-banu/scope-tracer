package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link AutoHtml} on its own, without a child JVM: where the report goes and what is left on disk.
 * The recording comes from {@link TracedScope}; no agent is attached to this JVM, so the events are
 * emitted once.
 */
class AutoHtmlTest {

  @Test
  void notShuttingDownWhileTheJvmRuns() {
    assertThat(AutoHtml.shuttingDown()).isFalse();
  }

  @Test
  void writesTheReportBesideTheRecordingAndNothingElse(@TempDir Path dir) throws Exception {
    Path jfr = record(dir.resolve("r.jfr"), "unit-scope");

    AutoHtml.write(jfr, AgentConfig.parse(null));

    assertThat(Files.readString(dir.resolve("r.html"))).contains("unit-scope");
    try (Stream<Path> files = Files.list(dir)) {
      assertThat(files.map(p -> p.getFileName().toString()))
          .containsExactlyInAnyOrder("r.jfr", "r.html");
    }
  }

  private static Path recordScopes(Path jfr, int scopes) throws Exception {
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      for (int i = 0; i < scopes; i++) {
        try (var scope = TracedScope.open("bulk-" + i)) {
          scope.fork(() -> "ok");
          scope.join();
        }
      }
      recording.stop();
      recording.dump(jfr);
    }
    return jfr;
  }

  @Test
  void aRecordingAboveTheLimitGetsACondensedOverviewAndOneInfoLineAfterTheWrittenLine(
      @TempDir Path dir) throws Exception {
    int scopes = com.ionutbanu.scopetracer.analyzer.HtmlRenderer.DEFAULT_MAX_SCOPES + 1;
    Path jfr = recordScopes(dir.resolve("big.jfr"), scopes);

    var lines = stderrOfWrite(jfr, null).lines().toList();

    String html = Files.readString(dir.resolve("big.html"));
    assertThat(html).contains("This report is condensed.");
    assertThat(html).contains("has 2,001 scopes, more than the limit of 2,000");
    assertThat(html).contains("this page holds 100 of its 2,001 runs");
    assertThat(html).doesNotContain("id=\"trace-data\"");
    assertThat(lines).hasSize(2);
    assertThat(lines.get(0)).startsWith("[scope-tracer] HTML report written to ");
    assertThat(lines.get(1))
        .isEqualTo(
            "[scope-tracer] the report is condensed: 2001 scopes is more than 2000, so it holds"
                + " 100 of its 2001 runs. Run the analyzer on "
                + jfr
                + " with --max-scopes=unlimited for every run");
  }

  @Test
  void aRecordingAtTheLimitGetsTheFullReportAndOnlyTheWrittenLine(@TempDir Path dir)
      throws Exception {
    int scopes = com.ionutbanu.scopetracer.analyzer.HtmlRenderer.DEFAULT_MAX_SCOPES;
    Path jfr = recordScopes(dir.resolve("edge.jfr"), scopes);

    var lines = stderrOfWrite(jfr, null).lines().toList();

    assertThat(Files.readString(dir.resolve("edge.html")))
        .doesNotContain("condensed-notice")
        .doesNotContain("This report is condensed");
    assertThat(lines).singleElement().asString().contains("HTML report written to ");
  }

  /** 12 runs or fewer are drawn whole, and 13 are all held, however many scopes they have. */
  @ParameterizedTest
  @ValueSource(ints = {12, 13})
  void aFewRunsOfManyScopesGetNoInfoLine(int runs, @TempDir Path dir) throws Exception {
    Path jfr = dir.resolve("deep.jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      for (int run = 0; run < runs; run++) {
        try (var root = TracedScope.open("root")) {
          root.fork(
              () -> {
                for (int i = 0; i < 170; i++) {
                  try (var scope = TracedScope.open("inner")) {
                    scope.join();
                  }
                }
                return "ok";
              });
          root.join();
        }
      }
      recording.stop();
      recording.dump(jfr);
    }

    var lines = stderrOfWrite(jfr, null).lines().toList();

    assertThat(Files.readString(dir.resolve("deep.html")))
        .contains("<article class=\"run\" id=\"run-" + runs + "\"")
        .doesNotContain("condensed-notice");
    assertThat(lines).singleElement().asString().contains("HTML report written to ");
  }

  private static Path aged(Path file, int hours) throws Exception {
    Files.writeString(file, "partial");
    Files.setLastModifiedTime(
        file,
        java.nio.file.attribute.FileTime.from(java.time.Instant.now().minusSeconds(hours * 3600L)));
    return file;
  }

  @Test
  void aStaleTempFileOfAKilledJvmIsRemovedWhenTheNextReportIsWritten(@TempDir Path dir)
      throws Exception {
    Path jfr = record(dir.resolve("r.jfr"), "cleanup-scope");
    Path stale = aged(dir.resolve(".old.html.1a2b3c.tmp"), 2);
    Path fresh = aged(dir.resolve(".live.html.ff00.tmp"), 0);
    Path visible = aged(dir.resolve("old.html.1a2b3c.tmp"), 2);
    Path noHex = aged(dir.resolve(".old.html.zz.tmp"), 2);
    Path otherSuffix = aged(dir.resolve(".old.txt.1a2b3c.tmp"), 2);
    Path directory = Files.createDirectory(dir.resolve(".dir.html.1a2b3c.tmp"));
    Files.setLastModifiedTime(
        directory,
        java.nio.file.attribute.FileTime.from(java.time.Instant.now().minusSeconds(7200)));

    AutoHtml.write(jfr, AgentConfig.parse(null));

    assertThat(stale).doesNotExist();
    assertThat(fresh).exists();
    assertThat(visible).exists();
    assertThat(noHex).exists();
    assertThat(otherSuffix).exists();
    assertThat(directory).isDirectory();
    assertThat(Files.readString(dir.resolve("r.html"))).contains("cleanup-scope");
  }

  @Test
  void aStaleTempFileFollowsTheConfiguredSuffix(@TempDir Path dir) throws Exception {
    Path jfr = record(dir.resolve("r.jfr"), "suffix-scope");
    Path mine = aged(dir.resolve(".old.report.html.1a.tmp"), 2);
    Path other = aged(dir.resolve(".old.html.1a.tmp"), 2);

    AutoHtml.write(jfr, AgentConfig.parse("output.suffix=.report.html"));

    assertThat(mine).doesNotExist();
    assertThat(other).exists();
  }

  @Test
  void aStaleTempFileThatCannotBeRemovedDoesNotStopTheReport(@TempDir Path dir) throws Exception {
    org.junit.jupiter.api.Assumptions.assumeTrue(
        !"root".equals(System.getProperty("user.name")), "root ignores directory permissions");
    Path jfr = record(dir.resolve("r.jfr"), "stuck-scope");
    Path outDir = Files.createDirectory(dir.resolve("out"));
    Path stale = aged(outDir.resolve(".old.html.1a.tmp"), 2);
    var config = AgentConfig.parse("output.dir=" + outDir);
    var perms = java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x");
    Files.setPosixFilePermissions(outDir, perms);
    try {
      AutoHtml.removeStaleTempFiles(outDir, ".html", java.time.Duration.ofHours(1));
      assertThat(stale).exists();
    } finally {
      Files.setPosixFilePermissions(
          outDir, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
    }
    AutoHtml.write(jfr, config);
    assertThat(Files.readString(outDir.resolve("r.html"))).contains("stuck-scope");
  }

  @Test
  void replacesAnExistingReport(@TempDir Path dir) throws Exception {
    Path jfr = record(dir.resolve("r.jfr"), "fresh-scope");
    Files.writeString(dir.resolve("r.html"), "stale");

    AutoHtml.write(jfr, AgentConfig.parse(null));

    assertThat(Files.readString(dir.resolve("r.html"))).contains("fresh-scope");
  }

  @Test
  void directoryAtTheReportPathIsLeftAloneAndNoReportIsWritten(@TempDir Path dir) throws Exception {
    Path jfr = record(dir.resolve("r.jfr"), "blocked-scope");
    Path inTheWay = Files.createDirectory(dir.resolve("r.html"));

    AutoHtml.write(jfr, AgentConfig.parse(null));

    assertThat(inTheWay).isEmptyDirectory();
    try (Stream<Path> files = Files.list(dir)) {
      assertThat(files.map(p -> p.getFileName().toString()))
          .containsExactlyInAnyOrder("r.jfr", "r.html");
    }
  }

  @Test
  void warningsEscapeThePathsTheyName(@TempDir Path dir) throws Exception {
    Path jfr = record(dir.resolve("r.jfr"), "escaped-scope");
    Path outDir = Files.createDirectory(dir.resolve("x\ny"));
    Files.createDirectory(outDir.resolve("r.html"));
    var config = AgentConfig.parse("output.dir=" + outDir);

    var captured = new java.io.ByteArrayOutputStream();
    var original = System.err;
    System.setErr(new java.io.PrintStream(captured, true, java.nio.charset.StandardCharsets.UTF_8));
    try {
      AutoHtml.write(jfr, config);
    } finally {
      System.setErr(original);
    }

    assertThat(captured.toString(java.nio.charset.StandardCharsets.UTF_8).lines().toList())
        .containsExactly(
            "[scope-tracer] WARN cannot write HTML report to "
                + dir
                + "/x\\ny/r.html: a directory is in the way");
  }

  @Test
  void aReportThatCannotBeWrittenNamesTheEscapedPathAndTheReason(@TempDir Path dir)
      throws Exception {
    Path jfr = record(dir.resolve("r.jfr"), "unwritable-scope");
    Path file = Files.writeString(dir.resolve("a\nfile"), "x");
    var config = AgentConfig.parse("output.dir=" + file.resolve("sub"));

    var captured = new java.io.ByteArrayOutputStream();
    var original = System.err;
    System.setErr(new java.io.PrintStream(captured, true, java.nio.charset.StandardCharsets.UTF_8));
    try {
      AutoHtml.write(jfr, config);
    } finally {
      System.setErr(original);
    }

    assertThat(captured.toString(java.nio.charset.StandardCharsets.UTF_8).lines().toList())
        .singleElement()
        .asString()
        .startsWith(
            "[scope-tracer] WARN cannot write HTML report to " + dir + "/a\\nfile/sub/r.html: ")
        .contains("FileSystemException: ")
        .contains("a\\nfile/sub");
  }

  @Test
  void emptyRecordingFileGivesNoReport(@TempDir Path dir) throws Exception {
    Path jfr = Files.createFile(dir.resolve("empty.jfr"));

    AutoHtml.write(jfr, AgentConfig.parse(null));

    assertThat(dir.resolve("empty.html")).doesNotExist();
  }

  @Test
  void awaitWritesWaitsForAWriteInFlight() throws Exception {
    var started = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var finished = new java.util.concurrent.atomic.AtomicBoolean();
    AutoHtml.startTracked(
        () -> {
          started.countDown();
          try {
            release.await();
          } catch (InterruptedException e) {
            return;
          }
          finished.set(true);
        });
    started.await();

    var waiter = new Thread(AutoHtml::awaitWrites);
    waiter.start();
    waiter.join(200);
    assertThat(waiter.isAlive()).isTrue();
    release.countDown();
    waiter.join(10_000);

    assertThat(waiter.isAlive()).isFalse();
    assertThat(finished).isTrue();
  }

  @Test
  void startingAWriteDoesNotWaitForIt() throws Exception {
    var release = new java.util.concurrent.CountDownLatch(1);
    Thread t = AutoHtml.startTracked(() -> awaitQuietly(release));

    assertThat(t.isAlive()).isTrue(); // returned while the write is still running
    release.countDown();
    t.join(10_000);
  }

  @Test
  void awaitWritesAlsoWaitsForAWriteStartedWhileItWaits() throws Exception {
    var releaseOuter = new java.util.concurrent.CountDownLatch(1);
    var releaseInner = new java.util.concurrent.CountDownLatch(1);
    var innerDone = new java.util.concurrent.atomic.AtomicBoolean();
    Thread outer = AutoHtml.startTracked(() -> awaitQuietly(releaseOuter));
    var waiter = new Thread(AutoHtml::awaitWrites);
    waiter.start();
    // the waiter has taken its view of what is in flight once it is parked joining the outer write
    long deadline = System.nanoTime() + 10_000_000_000L;
    while (waiter.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertThat(waiter.getState()).isEqualTo(Thread.State.WAITING);
    AutoHtml.startTracked(
        () -> {
          awaitQuietly(releaseInner);
          innerDone.set(true);
        });

    releaseOuter.countDown();
    outer.join(10_000);
    waiter.join(500);
    assertThat(waiter.isAlive()).as("still waiting for the write started meanwhile").isTrue();
    releaseInner.countDown();
    waiter.join(10_000);

    assertThat(waiter.isAlive()).isFalse();
    assertThat(innerDone).isTrue();
  }

  private static void awaitQuietly(java.util.concurrent.CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Test
  void htmlPathFollowsOutputDirAndSuffix() {
    Path jfr = Path.of("/rec/a.jfr");
    assertThat(AutoHtml.htmlPath(jfr, AgentConfig.parse(null))).isEqualTo(Path.of("/rec/a.html"));
    assertThat(AutoHtml.htmlPath(jfr, AgentConfig.parse("output.dir=/out,output.suffix=.r.html")))
        .isEqualTo(Path.of("/out/a.r.html"));
    assertThat(AutoHtml.htmlPath(Path.of("/rec/b.data"), AgentConfig.parse(null)))
        .isEqualTo(Path.of("/rec/b.data.html"));
  }

  private static Path record(Path jfr, String scopeName) throws Exception {
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try (var scope = TracedScope.open(scopeName)) {
        scope.fork(() -> "ok");
        scope.join();
      }
      recording.stop();
      recording.dump(jfr);
    }
    return jfr;
  }

  /**
   * What {@code AutoHtml.write} prints on stderr for {@code dest} with the gate set to {@code v}.
   */
  private static String stderrOfWrite(Path dest, Boolean v) {
    var captured = new java.io.ByteArrayOutputStream();
    var original = System.err;
    System.setErr(new java.io.PrintStream(captured, true, java.nio.charset.StandardCharsets.UTF_8));
    try {
      AgentLog.setVerbose(v);
      AutoHtml.write(dest, AgentConfig.parse(null));
    } finally {
      AgentLog.setVerbose(null);
      System.setErr(original);
    }
    return captured.toString(java.nio.charset.StandardCharsets.UTF_8);
  }

  @Test
  void nothingRecordedLineFollowsTheGateSetAfterAgentLogInitialised(@TempDir Path dir) {
    Path missing = dir.resolve("missing.jfr");
    String line = "[scope-tracer] DEBUG skipping auto-HTML: nothing recorded in " + missing;

    assertThat(stderrOfWrite(missing, true).strip()).isEqualTo(line);
    assertThat(stderrOfWrite(missing, false)).isEmpty();
    assertThat(stderrOfWrite(missing, true).strip()).isEqualTo(line);
  }

  /** #135: a newline in the path no longer splits the DEBUG line. */
  @Test
  void aNewlineInTheRecordingPathStaysOnOneDebugLine(@TempDir Path dir) {
    Path missing = dir.resolve("a\nb.jfr");

    assertThat(stderrOfWrite(missing, true).strip())
        .isEqualTo(
            "[scope-tracer] DEBUG skipping auto-HTML: nothing recorded in " + dir + "/a\\nb.jfr");
  }

  @Test
  void theGateOverridesTheProperty(@TempDir Path dir) {
    Path missing = dir.resolve("missing.jfr");
    // the property is not set in this JVM, so null (property) prints nothing; false stays quiet
    assertThat(stderrOfWrite(missing, null)).isEmpty();
    assertThat(stderrOfWrite(missing, false)).isEmpty();
  }

  @Test
  void aRecordingWithoutScopesSaysSoAndNotBelowMinScopes(@TempDir Path dir) throws Exception {
    Path jfr = dir.resolve("noscopes.jfr");
    try (var r = new Recording()) {
      r.setDestination(jfr);
      r.start();
      r.stop();
    }
    String err = stderrOfWrite(jfr, true);

    assertThat(err.strip())
        .isEqualTo("[scope-tracer] DEBUG skipping auto-HTML: no scopes recorded in " + jfr);
  }
}
