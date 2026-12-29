package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope.Joiner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --slow-cancel} and the summary line of the tasks that kept running (#251). */
class AnalyzerMainSlowCancelTest {

  @TempDir Path tempDir;

  private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
  private static final Instant CANCEL = T0.plusMillis(100);

  private record Result(int code, String out, String err) {}

  private Result run(String... args) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            args,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Result(
        code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  // --- the argument ---

  @ParameterizedTest
  @ValueSource(strings = {"500ms", "2s", "1m", "1h", "1d", "10ns", "10us"})
  void aJfrDurationIsAccepted(String duration) throws Exception {
    var out = tempDir.resolve("out.html");

    var result =
        run(
            TestRecordings.resource("recordings/v0.7.0-cancelled.jfr").toString(),
            out.toString(),
            "--slow-cancel=" + duration);

    assertThat(result.code()).isZero();
    assertThat(out).exists();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "--slow-cancel",
        "--slow-cancel=",
        "--slow-cancel=5",
        "--slow-cancel=5sec",
        "--slow-cancel=0s",
        "--slow-cancel=-1s",
        "--slow-cancel=9223372036854775808ns",
        "--slow-cancel=106752d"
      })
  void aMissingMalformedZeroOrTooLongDurationIsUsageAndExitOne(String option) {
    var result = run("in.jfr", "out.html", option);

    assertThat(result.code()).isEqualTo(1);
    assertThat(result.err()).startsWith("Usage: analyzer").contains("[--slow-cancel=<duration>]");
    assertThat(result.out()).isEmpty();
  }

  @Test
  void theOptionGivenTwiceIsUsageAndExitOne() {
    assertThat(run("in.jfr", "out.html", "--slow-cancel=1s", "--slow-cancel=2s").code())
        .isEqualTo(1);
  }

  @Test
  void theOptionMayComeBeforeBetweenOrAfterThePositionalArguments() {
    for (var args :
        List.of(
            new String[] {"--slow-cancel=2s", "IN", "OUT"},
            new String[] {"IN", "--slow-cancel=2s", "OUT"},
            new String[] {"IN", "OUT", "--slow-cancel=2s"})) {
      assertThat(AnalyzerMain.parse(args))
          .isEqualTo(
              new AnalyzerMain.Arguments.Analyze(
                  "IN", "OUT", false, false, Duration.ofSeconds(2), null));
    }
  }

  @Test
  void withoutTheOptionTheThresholdIsOneHundredMilliseconds() {
    var args = (AnalyzerMain.Arguments.Analyze) AnalyzerMain.parse(new String[] {"IN", "OUT"});

    assertThat(args.slowCancel()).isNull();
    assertThat(args.slowCancelOrDefault()).isEqualTo(Duration.ofMillis(100));
  }

  @Test
  void helpWithTheOptionIsUsageAndExitOne() {
    assertThat(run("--help", "--slow-cancel=1s").code()).isEqualTo(1);
  }

  // --- the line ---

  @Test
  void aRecordingWithNoSlowTaskPrintsNoSummary() throws Exception {
    var result =
        run(
            TestRecordings.resource("recordings/v0.7.0-cancelled.jfr").toString(),
            tempDir.resolve("a.html").toString());

    assertThat(result.code()).isZero();
    assertThat(result.err()).doesNotContain("after their scope was cancelled");
  }

  @Test
  void aLowThresholdPrintsOneLineNamingTheSlowestTaskAndLeavesTheExitCodeAndStdout()
      throws Exception {
    var jfr = TestRecordings.resource("recordings/v0.7.0-cancelled.jfr").toString();
    var plain = run(jfr, tempDir.resolve("a.html").toString());

    var result = run(jfr, tempDir.resolve("b.html").toString(), "--slow-cancel=1ns");

    assertThat(result.code()).isZero().isEqualTo(plain.code());
    assertThat(result.out()).isEqualTo(plain.out().replace("a.html", "b.html"));
    var lines =
        result.err().lines().filter(l -> l.contains("after their scope was cancelled")).toList();
    assertThat(lines).hasSize(1);
    assertThat(lines.get(0))
        .startsWith("analyzer: warning: ")
        .contains(
            " that kept running more than 1ns after their scope was cancelled; the slowest is task #")
        .contains(" of scope \"");
    assertThat(result.err().lines()).last().isEqualTo(lines.get(0));
  }

  @Test
  void theThresholdReachesTheRenderedReport() throws Exception {
    var jfr = TestRecordings.resource("recordings/v0.7.0-cancelled.jfr").toString();
    var low = tempDir.resolve("low.html");
    var high = tempDir.resolve("high.html");

    assertThat(run(jfr, low.toString(), "--slow-cancel=1ns").code()).isZero();
    assertThat(run(jfr, high.toString(), "--slow-cancel=1d").code()).isZero();

    assertThat(Files.readString(low)).contains("class=\"slow-cancel\"");
    assertThat(Files.readString(high)).doesNotContain("class=\"slow-cancel\"");
  }

  @Test
  void slowCancelOptionReachesTheJson() throws Exception {
    var jfr = TestRecordings.resource("recordings/v0.8.0-findings.jfr");
    var byDefault = tempDir.resolve("default.json");
    var oneSecond = tempDir.resolve("one.json");

    assertThat(run(jfr.toString(), byDefault.toString(), "--format=json").code()).isZero();
    assertThat(
            run(jfr.toString(), oneSecond.toString(), "--format=json", "--slow-cancel=1s").code())
        .isZero();

    var model = JfrParser.parse(jfr);
    assertThat(Files.readString(byDefault))
        .isEqualTo(TraceModelJson.toJson(model))
        .endsWith(",\"slowCancelNanos\":100000000}");
    assertThat(Files.readString(oneSecond))
        .isEqualTo(TraceModelJson.toJson(model, Duration.ofSeconds(1)))
        .endsWith(",\"slowCancelNanos\":1000000000}");
  }

  @Test
  void theEmbeddedJsonHasTheThresholdOfThePage() throws Exception {
    var jfr = TestRecordings.resource("recordings/v0.8.0-findings.jfr").toString();
    var byDefault = tempDir.resolve("default.html");
    var oneSecond = tempDir.resolve("one.html");

    assertThat(run(jfr, byDefault.toString()).code()).isZero();
    assertThat(run(jfr, oneSecond.toString(), "--slow-cancel=1s").code()).isZero();

    assertThat(Files.readString(byDefault)).contains(",\"slowCancelNanos\":100000000}</script>");
    assertThat(Files.readString(oneSecond)).contains(",\"slowCancelNanos\":1000000000}</script>");
  }

  @Test
  void theLineIsPrintedForJsonOutputToo() throws Exception {
    var jfr = TestRecordings.resource("recordings/v0.7.0-cancelled.jfr").toString();

    var result =
        run(jfr, tempDir.resolve("c.json").toString(), "--format=json", "--slow-cancel=1ns");

    assertThat(result.code()).isZero();
    assertThat(result.err()).contains("after their scope was cancelled");
  }

  @Test
  void aTaskStillRunningAtTheEndOfTheRecordingIsCountedAsALowerBound() throws Exception {
    var jfr = TestRecordings.stuckAfterCancel(tempDir.resolve("stuck.jfr"));

    var result = run(jfr.toString(), tempDir.resolve("d.html").toString(), "--slow-cancel=1ns");

    assertThat(result.code()).isZero();
    var line =
        result.err().lines().filter(l -> l.contains("kept running")).findFirst().orElseThrow();
    assertThat(line)
        .contains("has 2 tasks in 1 scope that kept running more than 1ns")
        .contains(" of scope \"cli-stuck\", ");
    // the scope with no close event and its task have their own warning as well, before this line
    assertThat(result.err()).contains("without a close event");
    assertThat(Files.readString(tempDir.resolve("d.html"))).contains("still running at least +");
  }

  /**
   * A loser of {@code anySuccessfulOrThrow} that ignores its interrupt and returns 300 ms after the
   * winner cancelled the scope.
   */
  private Path loserKeepsRunningFor300ms() throws Exception {
    return TestRecordings.record(
        tempDir.resolve("loser.jfr"),
        (recording, jfr) -> {
          var loserRunning = new CountDownLatch(1);
          var cancelled = new CountDownLatch(1);
          try (var scope = TracedScope.open("race", Joiner.<String>anySuccessfulOrThrow())) {
            scope.fork(
                "loser",
                () -> {
                  loserRunning.countDown();
                  while (cancelled.getCount() > 0) {
                    try {
                      cancelled.await();
                    } catch (InterruptedException e) {
                      cancelled.countDown(); // the scope is cancelled: keep running regardless
                    }
                  }
                  long until = System.nanoTime() + Duration.ofMillis(300).toNanos();
                  while (System.nanoTime() - until < 0) Thread.onSpinWait();
                  return "late";
                });
            scope.fork(
                "winner",
                () -> {
                  loserRunning.await();
                  return "first";
                });
            scope.join();
          }
        });
  }

  @ParameterizedTest
  @ValueSource(strings = {"--format=json", ""})
  void withoutTheOptionATaskMoreThan100msPastItsCancelIsWarnedAbout(String format)
      throws Exception {
    var jfr = loserKeepsRunningFor300ms().toString();
    var out = tempDir.resolve("default.out").toString();

    var result = format.isEmpty() ? run(jfr, out) : run(jfr, out, format);
    var oneSecond =
        format.isEmpty()
            ? run(jfr, out, "--slow-cancel=1s")
            : run(jfr, out, format, "--slow-cancel=1s");

    assertThat(result.code()).isZero();
    assertThat(result.err())
        .contains("analyzer: warning: ")
        .contains("kept running more than 100.00ms after their scope was cancelled")
        .contains(" of scope \"race\", returned +");
    assertThat(oneSecond.code()).isZero();
    assertThat(oneSecond.err()).doesNotContain("after their scope was cancelled");
  }

  @Test
  void theReportMarksThatTaskByDefaultAndNotAtOneSecond() throws Exception {
    var jfr = loserKeepsRunningFor300ms().toString();
    var byDefault = tempDir.resolve("default.html");
    var oneSecond = tempDir.resolve("one.html");

    assertThat(run(jfr, byDefault.toString()).code()).isZero();
    assertThat(run(jfr, oneSecond.toString(), "--slow-cancel=1s").code()).isZero();

    assertThat(Files.readString(byDefault)).contains("<span class=\"slow-cancel\">slow</span>");
    assertThat(Files.readString(oneSecond)).doesNotContain("class=\"slow-cancel\"");
  }

  @Test
  void theLineIsBuiltFromTheModelAndEscaped() {
    var hostile = "x\ny\u001b[31m";
    var task =
        new TaskRecord(3, hostile, "w", -1L, T0, CANCEL.plusSeconds(5), new TaskOutcome.Success());
    var scope =
        new ScopeRecord(1, hostile, "main", 1, T0, T0.plusSeconds(9), List.of(task), null, CANCEL);

    var line =
        AnalyzerMain.slowCancelLine(
            Path.of("in.jfr"), new TraceModel(List.of(scope)), Duration.ofSeconds(1));

    assertThat(line)
        .isEqualTo(
            "analyzer: warning: in.jfr has 1 task in 1 scope that kept running more than 1.000s"
                + " after their scope was cancelled; the slowest is task #3 \"x\\ny\\u001b[31m\""
                + " of scope \"x\\ny\\u001b[31m\", returned +5.000s after cancel");
    assertThat(line).doesNotContain("\n").doesNotContain("\u001b");
  }

  @Test
  void theSlowestOfSeveralIsNamedAndTheCountsArePlural() {
    var quick =
        new TaskRecord(1, null, "w", -1L, T0, CANCEL.plusSeconds(2), new TaskOutcome.Success());
    var slowest =
        new TaskRecord(2, "", "w", -1L, T0, CANCEL.plusSeconds(7), new TaskOutcome.Cancelled());
    var other =
        new TaskRecord(1, "o", "w", -1L, T0, CANCEL.plusSeconds(3), new TaskOutcome.Cancelled());
    var a =
        new ScopeRecord(
            1, "a", "main", 1, T0, T0.plusSeconds(9), List.of(quick, slowest), null, CANCEL);
    var b = new ScopeRecord(2, "b", "main", 1, T0, T0.plusSeconds(9), List.of(other), null, CANCEL);

    var line =
        AnalyzerMain.slowCancelLine(
            Path.of("in.jfr"), new TraceModel(List.of(a, b)), Duration.ofSeconds(1));

    assertThat(line)
        .contains("has 3 tasks in 2 scopes that kept running")
        .endsWith("the slowest is task #2 of scope \"a\", stopped +7.000s after cancel");
  }
}
