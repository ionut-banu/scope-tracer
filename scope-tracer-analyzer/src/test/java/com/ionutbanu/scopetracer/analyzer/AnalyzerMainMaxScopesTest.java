package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code --max-scopes} and the warning of a condensed report (#117). */
class AnalyzerMainMaxScopesTest {

  @TempDir Path tempDir;

  private record Result(int code, String out, String err) {}

  private static Result run(String... args) {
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

  private static String jfr() throws Exception {
    return TestRecordings.resource("recordings/v0.1.0-nested-failed-cancelled.jfr").toString();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "--max-scopes",
        "--max-scopes=",
        "--max-scopes=0",
        "--max-scopes=00",
        "--max-scopes=05",
        "--max-scopes=0005",
        "--max-scopes=00000000005",
        "--max-scopes=-1",
        "--max-scopes=+5",
        "--max-scopes=1.5",
        "--max-scopes=5k",
        "--max-scopes=Unlimited",
        "--max-scopes=2147483648",
        "--max-scopes=99999999999999999999",
        "--max-scopes=١٢"
      })
  void aMissingZeroNegativeOrMalformedValueIsUsageAndExitOne(String option) {
    var result = run("in.jfr", "out.html", option);

    assertThat(result.code()).isEqualTo(1);
    assertThat(result.err()).startsWith("Usage: analyzer").contains("[--max-scopes=<n>|unlimited]");
    assertThat(result.out()).isEmpty();
  }

  @Test
  void theOptionGivenTwiceIsUsageAndExitOne() {
    assertThat(run("in.jfr", "out.html", "--max-scopes=5", "--max-scopes=6").code()).isEqualTo(1);
    assertThat(run("in.jfr", "out.html", "--max-scopes=5", "--max-scopes=unlimited").code())
        .isEqualTo(1);
  }

  @Test
  void aNumberAndUnlimitedAreAcceptedAnywhereAmongTheArguments() {
    assertThat(AnalyzerMain.parse(new String[] {"--max-scopes=7", "IN", "OUT"}))
        .isEqualTo(new AnalyzerMain.Arguments.Analyze("IN", "OUT", false, false, null, 7));
    assertThat(AnalyzerMain.parse(new String[] {"IN", "OUT", "--max-scopes=unlimited"}))
        .isEqualTo(
            new AnalyzerMain.Arguments.Analyze(
                "IN", "OUT", false, false, null, HtmlRenderer.UNLIMITED));
    assertThat(AnalyzerMain.parse(new String[] {"IN", "OUT", "--max-scopes=2147483647"}))
        .isEqualTo(
            new AnalyzerMain.Arguments.Analyze("IN", "OUT", false, false, null, Integer.MAX_VALUE));
  }

  @Test
  void withoutTheOptionTheLimitIsTheRenderersDefault() {
    var args = (AnalyzerMain.Arguments.Analyze) AnalyzerMain.parse(new String[] {"IN", "OUT"});

    assertThat(args.maxScopes()).isNull();
    assertThat(args.maxScopesOrDefault()).isEqualTo(HtmlRenderer.DEFAULT_MAX_SCOPES);
  }

  @Test
  void aRecordingWithinTheLimitHasNoWarningAndNoCondensedReport() throws Exception {
    var out = tempDir.resolve("a.html");

    var result = run(jfr(), out.toString());

    assertThat(result.code()).isZero();
    assertThat(result.err()).doesNotContain("condensed");
    assertThat(Files.readString(out)).doesNotContain("condensed");
  }

  /** {@code n} runs of one scope each. */
  private Path runs(int n) throws Exception {
    return TestRecordings.complete(tempDir.resolve(n + ".jfr"), "job", n);
  }

  @Test
  void aLowLimitCondensesTheReportAndWarnsOnStderrOnlyWithExitZero() throws Exception {
    var out = tempDir.resolve("b.html");
    var jfr = runs(120);

    var result = run(jfr.toString(), out.toString(), "--max-scopes=50");

    assertThat(result.code()).isZero();
    assertThat(result.out()).isEqualTo("Report written to " + out.toAbsolutePath() + "\n");
    assertThat(result.err())
        .isEqualTo(
            "analyzer: warning: "
                + jfr
                + " has 120 scopes, more than the limit of 50: the report is condensed, it holds"
                + " 100 of its 120 runs. Run again with --max-scopes=unlimited for every run, or"
                + " --format=json for the data\n");
    assertThat(Files.readString(out))
        .contains("This report is condensed.")
        .contains("this page holds 100 of its 120 runs");
  }

  @Test
  void twelveRunsOrFewerAreNeverCondensed() throws Exception {
    var whole = tempDir.resolve("whole.html");
    var limited = tempDir.resolve("limited.html");
    for (var jfr : List.of(jfr(), runs(12).toString())) {
      run(jfr, whole.toString());
      var result = run(jfr, limited.toString(), "--max-scopes=1");

      assertThat(result.code()).isZero();
      assertThat(result.err()).isEmpty();
      assertThat(Files.readString(limited))
          .isEqualTo(Files.readString(whole))
          .doesNotContain("condensed");
    }
  }

  @Test
  void moreRunsThatAreAllHeldGetNoWarning() throws Exception {
    var out = tempDir.resolve("held.html");

    var result = run(runs(13).toString(), out.toString(), "--max-scopes=1");

    assertThat(result.code()).isZero();
    assertThat(result.err()).isEmpty();
    assertThat(Files.readString(out))
        .contains("<article class=\"run\" id=\"run-13\"")
        .doesNotContain("condensed-notice");
  }

  @Test
  void unlimitedDrawsEveryScopeWhateverTheCount() throws Exception {
    var out = tempDir.resolve("c.html");
    var plain = tempDir.resolve("d.html");

    var result = run(jfr(), out.toString(), "--max-scopes=unlimited");
    run(jfr(), plain.toString());

    assertThat(result.code()).isZero();
    assertThat(result.err()).doesNotContain("condensed");
    assertThat(Files.readString(out)).isEqualTo(Files.readString(plain));
  }

  @Test
  void jsonIsNeverCondensedAndGetsNoWarning() throws Exception {
    var full = tempDir.resolve("full.json");
    var limited = tempDir.resolve("limited.json");

    var jfr = runs(120).toString();

    run(jfr, full.toString(), "--format=json");
    var result = run(jfr, limited.toString(), "--format=json", "--max-scopes=1");

    assertThat(result.code()).isZero();
    assertThat(result.err()).isEmpty();
    assertThat(Files.readString(limited)).isEqualTo(Files.readString(full));
  }

  @Test
  void helpWithTheOptionIsUsageAndExitOne() {
    assertThat(run("--help", "--max-scopes=1").code()).isEqualTo(1);
  }

  @Test
  void aRecordingWithExactlyTheLimitIsNotCondensedAndOneFewerIs() throws Exception {
    int n = 101;
    var jfr = runs(n).toString();
    var at = tempDir.resolve("at.html");
    var below = tempDir.resolve("below.html");

    var atLimit = run(jfr, at.toString(), "--max-scopes=" + n);
    var oneFewer = run(jfr, below.toString(), "--max-scopes=" + (n - 1));

    assertThat(atLimit.err()).isEmpty();
    assertThat(Files.readString(at)).doesNotContain("condensed-notice");
    assertThat(oneFewer.err()).contains("has " + n + " scopes, more than the limit of " + (n - 1));
    assertThat(Files.readString(below)).contains("This report is condensed.");
  }
}
