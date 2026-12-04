package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A recording concatenated from two JVMs repeats every {@code scopeId} (#197): the analyzer says
 * so. The second JVM is stood in for by the same file twice, which repeats exactly the ids two JVMs
 * running one program would.
 */
class ReusedScopeIdTest {

  @TempDir Path tempDir;

  private Path merged() throws Exception {
    var one = TestRecordings.complete(tempDir.resolve("one.jfr"), "reused", 3);
    var merged = tempDir.resolve("merged.jfr");
    byte[] bytes = Files.readAllBytes(one);
    try (OutputStream out = Files.newOutputStream(merged)) {
      out.write(bytes);
      out.write(bytes);
    }
    return merged;
  }

  private record Run(int code, String err) {}

  private Run run(Path jfr, String... extra) {
    var err = new ByteArrayOutputStream();
    var args = new java.util.ArrayList<String>(java.util.List.of(extra));
    args.add(jfr.toString());
    args.add(
        tempDir.resolve("out." + (args.contains("--format=json") ? "json" : "html")).toString());
    int code =
        AnalyzerMain.run(
            args.toArray(String[]::new),
            new PrintStream(OutputStream.nullOutputStream()),
            new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Run(code, err.toString(StandardCharsets.UTF_8));
  }

  @Test
  void parserCountsTheRepeatedScopeIds() throws Exception {
    var parsed = JfrParser.parseCounting(merged());
    assertThat(parsed.reusedScopeIds()).isEqualTo(3);
    assertThat(parsed.model().scopes()).hasSize(3);
  }

  @Test
  void aSingleRecordingRepeatsNothing() throws Exception {
    var one = TestRecordings.complete(tempDir.resolve("one.jfr"), "single", 3);
    assertThat(JfrParser.parseCounting(one).reusedScopeIds()).isZero();
    var run = run(one);
    assertThat(run.code()).isZero();
    assertThat(run.err()).isEmpty();
  }

  @Test
  void cliWarnsOnceAndStillExitsZero() throws Exception {
    var merged = merged();
    var run = run(merged);
    assertThat(run.code()).isZero();
    assertThat(run.err().lines().toList())
        .singleElement()
        .satisfies(
            line ->
                assertThat(line)
                    .startsWith("analyzer: warning: " + merged)
                    .contains("opens 3 scope ids more than once")
                    .contains("concatenated"));
  }

  @Test
  void cliWarnsForJsonToo() throws Exception {
    var run = run(merged(), "--format=json");
    assertThat(run.code()).isZero();
    assertThat(run.err()).contains("opens 3 scope ids more than once");
  }

  @Test
  void warningIsPrintedEvenWhenThePostReportCheckThrows() throws Exception {
    var err = new ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            new String[] {merged().toString(), tempDir.resolve("o.html").toString()},
            new PrintStream(OutputStream.nullOutputStream()),
            new PrintStream(err, true, StandardCharsets.UTF_8),
            (jfr, model, events) -> {
              throw new IllegalStateException("boom");
            });
    assertThat(code).isZero();
    var text = err.toString(StandardCharsets.UTF_8);
    assertThat(text).contains("opens 3 scope ids more than once").contains("could not check");
  }

  @Test
  void reusedIdsAndNoEndEventsBothWarn() throws Exception {
    var open = TestRecordings.leftOpen(tempDir.resolve("open.jfr"), "reused-open", 1, 1);
    var merged = tempDir.resolve("merged-open.jfr");
    byte[] bytes = Files.readAllBytes(open);
    try (OutputStream out = Files.newOutputStream(merged)) {
      out.write(bytes);
      out.write(bytes);
    }
    var run = run(merged);
    assertThat(run.code()).isZero();
    assertThat(run.err())
        .contains("more than once")
        .contains("without a close event")
        .contains("without a completion event");
  }

  @Test
  void releasedRecordingsRepeatNoScopeId() throws Exception {
    var dir = TestRecordings.resource("recordings/v0.6.0-contract.jfr").getParent();
    try (var files = Files.list(dir)) {
      var jfrs = files.filter(f -> f.toString().endsWith(".jfr")).toList();
      assertThat(jfrs).isNotEmpty();
      for (var jfr : jfrs) {
        assertThat(JfrParser.parseCounting(jfr).reusedScopeIds()).as(jfr.toString()).isZero();
      }
    }
  }
}
