package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class AnalyzerMainTest {

  @TempDir Path tempDir;

  @Test
  void wrongArgCountExitsOne() {
    var err = new ByteArrayOutputStream();
    int code = AnalyzerMain.run(new String[] {}, nullStream(), new PrintStream(err));
    assertThat(code).isEqualTo(1);
    assertThat(err.toString()).contains("Usage:");
  }

  @Test
  void missingInputFileExitsTwo() {
    var err = new ByteArrayOutputStream();
    var missing = tempDir.resolve("nope.jfr");
    var output = tempDir.resolve("out.html");
    int code =
        AnalyzerMain.run(
            new String[] {missing.toString(), output.toString()},
            nullStream(),
            new PrintStream(err));
    assertThat(code).isEqualTo(2);
    assertThat(err.toString()).contains("not found");
  }

  @Test
  void corruptJfrFileExitsFour() throws Exception {
    var jfr = tempDir.resolve("bad.jfr");
    Files.writeString(jfr, "this is not a JFR file");
    var html = tempDir.resolve("out.html");
    var err = new ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            new String[] {jfr.toString(), html.toString()}, nullStream(), new PrintStream(err));
    // Corrupt JFR triggers either an IOException (exit 3) or a RuntimeException (exit 4)
    // depending on the JDK's RecordingFile internals — accept either.
    assertThat(code).isIn(3, 4);
    assertThat(err.toString()).startsWith("analyzer:");
  }

  @Test
  void helpFlagExitsZero() {
    var out = new ByteArrayOutputStream();
    int code = AnalyzerMain.run(new String[] {"--help"}, new PrintStream(out), nullStream());
    assertThat(code).isZero();
    assertThat(out.toString()).contains("Usage:");
  }

  @Test
  void invalidFormatFlagExitsOne() throws Exception {
    var jfr = tempDir.resolve("unused.jfr");
    Files.writeString(jfr, "placeholder");
    var output = tempDir.resolve("out.txt");
    var err = new ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            new String[] {jfr.toString(), output.toString(), "--format=xml"},
            nullStream(),
            new PrintStream(err));
    assertThat(code).isEqualTo(1);
    assertThat(err.toString()).contains("Usage:");
  }

  @Test
  void jsonFormatWritesTraceModelJson() throws Exception {
    var jfr = tempDir.resolve("trace.jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try (var scope =
          TracedScope.open(
              "json-format-test", cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
        scope.fork(() -> "result");
        scope.join();
      } finally {
        recording.stop();
      }
      recording.dump(jfr);
    }

    var output = tempDir.resolve("out.json");
    var out = new ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            new String[] {jfr.toString(), output.toString(), "--format=json"},
            new PrintStream(out),
            nullStream());

    assertThat(code).isZero();
    assertThat(out.toString()).contains("Report written to");
    var json = Files.readString(output);
    assertThat(json).startsWith("{\"scopes\":[");
    assertThat(json).contains("\"json-format-test\"");
  }

  // --- #58: arguments ---

  private static final String USAGE_LINE =
      "Usage: analyzer <input.jfr> <output> [--format=json] [--slow-cancel=<duration>] [--max-scopes=<n>|unlimited] [--verbose]";

  private static final String URL =
      "https://github.com/ionut-banu/scope-tracer/blob/main/docs/jfr-events.md"
          + "#high-volume-recordings-jfr-buffer-tuning";

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "IN OUT",
        "IN OUT --verbose",
        "--verbose IN OUT",
        "IN --verbose OUT",
        "IN OUT --format=json --verbose",
        "--format=json --verbose IN OUT",
        "--verbose --format=json IN OUT",
        "IN --format=json OUT --verbose",
        "--format=json IN OUT"
      })
  void optionsAreAcceptedInAnyPosition(String line) throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("any.jfr"), "cli-any-position", 1);
    var output = tempDir.resolve("any.out");
    var run = run(line.replace("IN", jfr.toString()).replace("OUT", output.toString()).split(" "));

    assertThat(run.code()).as(run.err()).isZero();
    assertThat(run.out()).isEqualTo("Report written to " + output.toAbsolutePath() + "\n");
    assertThat(run.err()).isEmpty();
    String content = Files.readString(output);
    if (line.contains("--format=json")) {
      assertThat(content).startsWith("{\"scopes\":[");
    } else {
      assertThat(content).startsWith("<!DOCTYPE html>");
    }
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "IN OUT --verbose --verbose",
        "--verbose IN --verbose OUT",
        "IN OUT --format=json --format=json",
        "IN OUT --verbos",
        "IN OUT -v",
        "IN OUT --format=html",
        "IN OUT --format=xml",
        "IN OUT THIRD",
        "IN OUT THIRD --format=json",
        "IN",
        "--verbose",
        "--verbose IN",
        "--help IN OUT",
        "IN OUT -h",
        "-h --verbose"
      })
  void wrongCommandLinesPrintTheUsageOnStderrAndExitOne(String line) throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("wrong.jfr"), "cli-wrong", 1);
    var output = tempDir.resolve("wrong.out");
    var run =
        run(
            line.replace("IN", jfr.toString())
                .replace("OUT", output.toString())
                .replace("THIRD", tempDir.resolve("third").toString())
                .split(" "));

    assertThat(run.code()).isEqualTo(1);
    assertThat(run.out()).isEmpty();
    assertThat(run.err()).isEqualTo(USAGE_LINE + "\n");
    assertThat(output).doesNotExist();
  }

  @Test
  void noArgumentsPrintsTheUsageOnStderrAndExitsOne() {
    var run = run();
    assertThat(run.code()).isEqualTo(1);
    assertThat(run.out()).isEmpty();
    assertThat(run.err()).isEqualTo(USAGE_LINE + "\n");
  }

  @ParameterizedTest
  @ValueSource(strings = {"-h", "--help"})
  void helpAlonePrintsTheUsageOnStdoutAndExitsZero(String flag) {
    var run = run(flag);
    assertThat(run.code()).isZero();
    assertThat(run.out()).isEqualTo(USAGE_LINE + "\n");
    assertThat(run.err()).isEmpty();
  }

  // --- #58: exit codes are what they were ---

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void missingInputExitsTwoWithTheSameLine(boolean verbose) {
    var missing = tempDir.resolve("nope.jfr");
    var run = run(withVerbose(verbose, missing.toString(), tempDir.resolve("o.html").toString()));
    assertThat(run.code()).isEqualTo(2);
    assertThat(run.out()).isEmpty();
    assertThat(run.err()).isEqualTo("analyzer: input.jfr not found: " + missing + "\n");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void outputInAMissingDirectoryExitsTwoWithTheSameLine(boolean verbose) throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-missing-dir", 1);
    var output = tempDir.resolve("no-such-dir").resolve("o.html");
    var run = run(withVerbose(verbose, jfr.toString(), output.toString()));
    assertThat(run.code()).isEqualTo(2);
    assertThat(run.out()).isEmpty();
    assertThat(run.err()).isEqualTo("analyzer: file not found: " + output + "\n");
  }

  @Test
  void notAJfrFileExitsThreeWithOneLine() throws Exception {
    var jfr = tempDir.resolve("bad.jfr");
    Files.writeString(jfr, "this is not a JFR file");
    var run = run(jfr.toString(), tempDir.resolve("o.html").toString());
    assertThat(run.code()).isEqualTo(3);
    assertThat(run.out()).isEmpty();
    assertThat(run.err()).isEqualTo("analyzer: I/O error: Not a complete Chunk header\n");
  }

  @Test
  void notAJfrFileWithVerboseAddsTheStackTraceAfterTheLine() throws Exception {
    var jfr = tempDir.resolve("bad.jfr");
    Files.writeString(jfr, "this is not a JFR file");
    var run = run(jfr.toString(), tempDir.resolve("o.html").toString(), "--verbose");
    assertThat(run.code()).isEqualTo(3);
    assertThat(run.out()).isEmpty();
    var lines = run.err().lines().toList();
    assertThat(lines.get(0)).isEqualTo("analyzer: I/O error: Not a complete Chunk header");
    assertThat(lines.get(1)).startsWith("java.io.IOException: Not a complete Chunk header");
    assertThat(lines.subList(2, lines.size())).isNotEmpty().allMatch(l -> l.startsWith("\tat "));
  }

  /**
   * A known scope-tracer event type without {@code scopeId}: the parser throws, which exits 4. (An
   * unknown type is skipped instead, #147.)
   */
  @Name("com.ionutbanu.scopetracer.ScopeOpened")
  static final class WithoutScopeId extends Event {}

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void parserFailureExitsFourAndOnlyVerboseAddsTheStackTrace(boolean verbose) throws Exception {
    var jfr =
        TestRecordings.record(tempDir.resolve("four.jfr"), (r, f) -> new WithoutScopeId().commit());
    var run = run(withVerbose(verbose, jfr.toString(), tempDir.resolve("o.html").toString()));
    assertThat(run.code()).isEqualTo(4);
    assertThat(run.out()).isEmpty();
    var lines = run.err().lines().toList();
    assertThat(lines.get(0)).startsWith("analyzer: failed to parse JFR recording " + jfr + ": ");
    if (verbose) {
      assertThat(lines.get(1)).startsWith("java.lang.IllegalArgumentException");
      assertThat(lines.subList(2, lines.size())).isNotEmpty().anyMatch(l -> l.startsWith("\tat "));
    } else {
      assertThat(lines).hasSize(1);
    }
  }

  // --- #138: every row of the exit code table in spec section 3 ---

  private enum Row {
    SUCCESS_HTML(0, null) {
      String[] args(Path dir) throws Exception {
        return new String[] {recording(dir).toString(), dir.resolve("o.html").toString()};
      }
    },
    SUCCESS_JSON(0, null) {
      String[] args(Path dir) throws Exception {
        return new String[] {
          recording(dir).toString(), dir.resolve("o.json").toString(), "--format=json"
        };
      }
    },
    NO_ARGUMENTS(1, "Usage: analyzer") {
      String[] args(Path dir) {
        return new String[] {};
      }
    },
    UNKNOWN_OPTION(1, "Usage: analyzer") {
      String[] args(Path dir) {
        return new String[] {"a.jfr", "o.html", "--nope"};
      }
    },
    THIRD_POSITIONAL(1, "Usage: analyzer") {
      String[] args(Path dir) {
        return new String[] {"a.jfr", "o.html", "extra"};
      }
    },
    INPUT_MISSING(2, "analyzer: input.jfr not found: ") {
      String[] args(Path dir) {
        return new String[] {dir.resolve("nope.jfr").toString(), dir.resolve("o.html").toString()};
      }
    },
    OUTPUT_DIRECTORY_MISSING(2, "analyzer: file not found: ") {
      String[] args(Path dir) throws Exception {
        return new String[] {recording(dir).toString(), dir.resolve("no/such/o.html").toString()};
      }
    },
    INPUT_IS_TEXT(3, "analyzer: I/O error: Not a complete Chunk header") {
      String[] args(Path dir) throws Exception {
        return new String[] {text(dir, "this is not a JFR file"), dir.resolve("o.html").toString()};
      }
    },
    INPUT_IS_EMPTY(
        3, "analyzer: I/O error: Not a valid Flight Recorder file. File length is only") {
      String[] args(Path dir) throws Exception {
        return new String[] {text(dir, ""), dir.resolve("o.html").toString()};
      }
    },
    INPUT_CUT_AT_5000_BYTES(3, "analyzer: I/O error: ") {
      String[] args(Path dir) throws Exception {
        var jfr = recording(dir);
        var bytes = Files.readAllBytes(jfr);
        assertThat(bytes.length).isGreaterThan(5000);
        Files.write(jfr, java.util.Arrays.copyOf(bytes, 5000));
        return new String[] {jfr.toString(), dir.resolve("o.html").toString()};
      }
    },
    INPUT_IS_DIRECTORY(3, "analyzer: I/O error: ") {
      String[] args(Path dir) throws Exception {
        return new String[] {
          Files.createDirectory(dir.resolve("in-dir")).toString(), dir.resolve("o.html").toString()
        };
      }
    },
    OUTPUT_IS_DIRECTORY(3, "analyzer: I/O error: ") {
      String[] args(Path dir) throws Exception {
        return new String[] {
          recording(dir).toString(), Files.createDirectory(dir.resolve("out-dir")).toString()
        };
      }
    },
    TEXT_INPUT_AND_OUTPUT_DIRECTORY_MISSING(3, "analyzer: I/O error: Not a complete Chunk header") {
      String[] args(Path dir) throws Exception {
        return new String[] {
          text(dir, "this is not a JFR file"), dir.resolve("no/such/o.html").toString()
        };
      }
    },
    PARSER_THROWS(4, "analyzer: failed to parse JFR recording ") {
      String[] args(Path dir) throws Exception {
        var jfr =
            TestRecordings.record(dir.resolve("four.jfr"), (r, f) -> new WithoutScopeId().commit());
        return new String[] {jfr.toString(), dir.resolve("o.html").toString()};
      }
    };

    final int code;
    final String firstStderrLine;

    Row(int code, String firstStderrLine) {
      this.code = code;
      this.firstStderrLine = firstStderrLine;
    }

    abstract String[] args(Path dir) throws Exception;

    static Path recording(Path dir) throws Exception {
      return TestRecordings.complete(dir.resolve("in.jfr"), "cli-table", 1);
    }

    static String text(Path dir, String content) throws Exception {
      return Files.writeString(dir.resolve("in.txt"), content).toString();
    }
  }

  @ParameterizedTest(name = "{0}")
  @EnumSource(Row.class)
  void everyRowOfTheExitCodeTableGivesItsCodeAndFirstStderrLine(Row row) throws Exception {
    var run = run(row.args(tempDir));
    assertThat(run.code()).isEqualTo(row.code);
    if (row.firstStderrLine == null) {
      assertThat(run.err()).isEmpty();
    } else {
      assertThat(run.err().lines().findFirst().orElse("")).startsWith(row.firstStderrLine);
    }
  }

  // --- #138: nothing after "Report written" may change the exit code ---

  private static Stream<Arguments> postReportFailures() {
    return Stream.of(
        Arguments.of(
            "RuntimeException", (Supplier<Exception>) () -> new IllegalStateException("boom")),
        Arguments.of(
            "IOException", (Supplier<Exception>) () -> new java.io.IOException("disk gone")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("postReportFailures")
  void aFailureAfterTheReportIsWrittenStillExitsZero(String name, Supplier<Exception> failure)
      throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-post-report", 1);
    var output = tempDir.resolve("o.html");
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            new String[] {jfr.toString(), output.toString()},
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8),
            (path, model, events) -> {
              throw failure.get();
            });
    assertThat(code).isZero();
    assertThat(output).isNotEmptyFile();
    assertThat(out.toString(StandardCharsets.UTF_8))
        .isEqualTo("Report written to " + output.toAbsolutePath() + System.lineSeparator());
    assertThat(err.toString(StandardCharsets.UTF_8))
        .doesNotContain("I/O error")
        .doesNotContain("failed to parse");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("postReportFailures")
  void aFailureAfterTheReportIsWrittenPrintsTheCouldNotCheckLineExactly(
      String name, Supplier<Exception> failure) throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-post-report-line", 1);
    var exception = failure.get();
    var err = new ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            new String[] {jfr.toString(), tempDir.resolve("o.html").toString()},
            nullStream(),
            new PrintStream(err, true, StandardCharsets.UTF_8),
            (path, model, events) -> {
              throw exception;
            });
    assertThat(code).isZero();
    // #149: the exception by its simple name, as CliText.reason gives it, not by its toString()
    String reason =
        Map.of(
                "RuntimeException", "IllegalStateException: boom",
                "IOException", "IOException: disk gone")
            .get(name);
    assertThat(err.toString(StandardCharsets.UTF_8).replace(System.lineSeparator(), "\n"))
        .isEqualTo("analyzer: warning: could not check " + jfr + " for problems: " + reason + "\n");
  }

  // --- #149: stderr lines are one line, escaped and bounded ---

  /**
   * {@code err} is {@code lines} lines, and between the line terminators it holds no code point
   * that {@link CliText#escape} would escape other than a backslash.
   */
  private static void assertSafeLines(String err, int lines) {
    String text = err.replace(System.lineSeparator(), "\n");
    assertThat(text.chars().filter(c -> c == '\n').count()).as(text).isEqualTo(lines);
    CliTextTest.assertSafe(text.replace("\n", ""));
  }

  @Test
  void errorLineEscapesAMissingFile() {
    assertThat(AnalyzerMain.errorLine(Path.of("in.jfr"), new NoSuchFileException("/o/a\nb/o.html")))
        .isEqualTo("analyzer: file not found: /o/a\\nb/o.html");
  }

  @Test
  void errorLineOfAMissingFileWithNoNameSaysUnknown() {
    assertThat(AnalyzerMain.errorLine(Path.of("in.jfr"), new NoSuchFileException(null)))
        .isEqualTo("analyzer: file not found: <unknown>");
  }

  @Test
  void errorLineOfAnIoErrorWithNoMessageNamesItsType() {
    assertThat(AnalyzerMain.errorLine(Path.of("in.jfr"), new IOException()))
        .isEqualTo("analyzer: I/O error: IOException");
  }

  @Test
  void errorLineOfAnIoErrorIsItsMessageAlone() {
    assertThat(
            AnalyzerMain.errorLine(
                Path.of("in.jfr"), new IOException("Not a complete Chunk header")))
        .isEqualTo("analyzer: I/O error: Not a complete Chunk header");
  }

  @Test
  void errorLineOfAParserFailureEscapesThePath() {
    assertThat(AnalyzerMain.errorLine(Path.of("/r/a\nb.jfr"), new IllegalArgumentException("x")))
        .isEqualTo("analyzer: failed to parse JFR recording /r/a\\nb.jfr: x");
  }

  @Test
  void errorLineCutsALongHostileMessage() {
    var jfr = Path.of("/r/in.jfr");
    for (Exception e :
        List.<Exception>of(
            new IOException(CliTextTest.HOSTILE), new IllegalStateException(CliTextTest.HOSTILE))) {
      String line = AnalyzerMain.errorLine(jfr, e);
      assertThat(line).endsWith(CliTextTest.HOSTILE_ESCAPED).doesNotContain("\n");
      assertSafeLines(line + "\n", 1);
    }
    assertThat(AnalyzerMain.errorLine(jfr, new IOException(CliTextTest.HOSTILE)))
        .isEqualTo("analyzer: I/O error: " + CliTextTest.HOSTILE_ESCAPED);
    assertThat(AnalyzerMain.errorLine(jfr, new IllegalStateException(CliTextTest.HOSTILE)))
        .isEqualTo(
            "analyzer: failed to parse JFR recording /r/in.jfr: " + CliTextTest.HOSTILE_ESCAPED);
  }

  @Test
  void aMissingInputWithControlCharactersInItsNameIsOneSafeLine() {
    var missing = tempDir.resolve("a\nb\u001b[31m\\c.jfr");
    var run = run(missing.toString(), tempDir.resolve("o.html").toString());
    assertThat(run.code()).isEqualTo(2);
    assertThat(run.out()).isEmpty();
    assertThat(run.err())
        .isEqualTo("analyzer: input.jfr not found: " + tempDir + "/a\\nb\\u001b[31m\\\\c.jfr\n");
    assertSafeLines(run.err(), 1);
  }

  @Test
  void aFiveThousandCharacterMissingInputIsPrintedWhole() {
    var missing = tempDir;
    for (int i = 0; i < 25; i++)
      missing = missing.resolve(String.valueOf((char) ('a' + i)).repeat(200));
    assertThat(missing.toString().length()).isGreaterThan(5000);
    var run = run(missing.toString(), tempDir.resolve("o.html").toString());
    assertThat(run.code()).isEqualTo(2);
    assertThat(run.out()).isEmpty();
    assertThat(run.err()).isEqualTo("analyzer: input.jfr not found: " + missing + "\n");
  }

  @Test
  void anOutputInAMissingDirectoryWithControlCharactersIsOneSafeLine() throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-escaped-dir", 1);
    var output = tempDir.resolve("no\nsuch\u001b").resolve("o.html");
    var run = run(jfr.toString(), output.toString());
    assertThat(run.code()).isEqualTo(2);
    assertThat(run.out()).isEmpty();
    assertThat(run.err())
        .isEqualTo("analyzer: file not found: " + tempDir + "/no\\nsuch\\u001b/o.html\n");
    assertSafeLines(run.err(), 1);
  }

  @Test
  void anInputDirectoryWithControlCharactersIsOneSafeLine() throws Exception {
    var input = Files.createDirectory(tempDir.resolve("in\ndir\u001b[31m"));
    var run = run(input.toString(), tempDir.resolve("o.html").toString());
    assertThat(run.code()).isEqualTo(3);
    assertThat(run.out()).isEmpty();
    assertThat(run.err()).startsWith("analyzer: I/O error: ").contains("in\\ndir\\u001b[31m");
    assertSafeLines(run.err(), 1);
  }

  @Test
  void anOutputDirectorySixLevelsDeepKeepsTheWholePathAndTheReason() throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-deep-output", 1);
    var output = tempDir;
    for (int i = 0; i < 6; i++) output = output.resolve(String.valueOf(i).repeat(60));
    Files.createDirectories(output);
    var run = run(jfr.toString(), output.toString());
    assertThat(run.code()).isEqualTo(3);
    assertThat(run.out()).isEmpty();
    assertThat(run.err())
        .startsWith("analyzer: I/O error: ")
        .contains(output.toString())
        .endsWith(": Is a directory\n")
        .doesNotContain("...");
    assertSafeLines(run.err(), 1);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aParserFailureOnAPathWithALineFeedIsOneSafeLine(boolean verbose) throws Exception {
    var jfr =
        TestRecordings.record(
            tempDir.resolve("four\n.jfr"), (r, f) -> new WithoutScopeId().commit());
    var run = run(withVerbose(verbose, jfr.toString(), tempDir.resolve("o.html").toString()));
    assertThat(run.code()).isEqualTo(4);
    assertThat(run.out()).isEmpty();
    var lines = run.err().lines().toList();
    assertThat(lines.get(0))
        .startsWith("analyzer: failed to parse JFR recording " + tempDir + "/four\\n.jfr: ");
    if (verbose) {
      assertThat(lines.get(1)).startsWith("java.lang.IllegalArgumentException");
      assertThat(lines.subList(2, lines.size())).isNotEmpty().anyMatch(l -> l.startsWith("\tat "));
    } else {
      assertSafeLines(run.err(), 1);
    }
  }

  @Test
  void warningsEscapeTheInputAndKeepTheirText() throws Exception {
    var weird = Path.of("/r/a\nb\u001b\\c.jfr");
    String shown = "/r/a\\nb\\u001b\\\\c.jfr";
    var open = JfrParser.parse(TestRecordings.leftOpen(tempDir.resolve("o.jfr"), "cli-w", 1, 1));
    var empty = new TraceModel(List.of());

    assertThat(AnalyzerMain.warnings(weird, open, -1))
        .containsExactly(
            "analyzer: warning: "
                + shown
                + " has 1 scope without a close event and 1 task without a completion event;"
                + " the report draws them as incomplete. Either they were still running when the"
                + " recording was written, or JFR dropped their events (see "
                + URL
                + ")");
    assertThat(AnalyzerMain.warnings(weird, empty, 0))
        .containsExactly(
            "analyzer: warning: "
                + shown
                + " contains no scope-tracer events: the program was not run with the"
                + " scope-tracer agent or TracedScope, or the recording did not enable"
                + " com.ionutbanu.scopetracer.* events");
    assertThat(AnalyzerMain.warnings(weird, empty, 3))
        .containsExactly(
            "analyzer: warning: "
                + shown
                + " holds 3 scope-tracer events but no ScopeOpened event, so the report shows no"
                + " scopes. Their scopes were opened before the recording started, or JFR dropped"
                + " the events; see "
                + URL);
  }

  @Test
  void aScopeLeftOpenInAFileWithALineFeedWarnsOnOneSafeLine() throws Exception {
    var jfr = TestRecordings.leftOpen(tempDir.resolve("open\n.jfr"), "cli-open-lf", 1, 1);
    var run = run(jfr.toString(), tempDir.resolve("open.html").toString());
    assertThat(run.code()).isZero();
    assertThat(run.err())
        .startsWith(
            "analyzer: warning: " + tempDir + "/open\\n.jfr has 1 scope without a close event ");
    assertSafeLines(run.err(), 1);
  }

  /** Runs the CLI on a complete recording at {@code jfr}, with a post-report step that throws. */
  private Run runFailingAfterTheReport(Path jfr, Path output, Exception failure) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            new String[] {jfr.toString(), output.toString()},
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8),
            (path, model, events) -> {
              throw failure;
            });
    return new Run(
        code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  @Test
  void theCouldNotCheckLineOfAHostileMessageIsOneSafeLine() throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-hostile", 1);
    var output = tempDir.resolve("o.html");
    var run = runFailingAfterTheReport(jfr, output, new IllegalStateException(CliTextTest.HOSTILE));
    assertThat(run.code()).isZero();
    assertThat(output).isNotEmptyFile();
    assertThat(run.out())
        .isEqualTo("Report written to " + output.toAbsolutePath() + System.lineSeparator());
    assertThat(run.err())
        .isEqualTo(
            "analyzer: warning: could not check "
                + jfr
                + " for problems: IllegalStateException: "
                + CliTextTest.HOSTILE_ESCAPED
                + System.lineSeparator());
    assertSafeLines(run.err(), 1);
  }

  @Test
  void theCouldNotCheckLineNamesAnAnonymousExceptionWhoseMessageThrows() throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-anonymous", 1);
    var failure =
        new IllegalStateException("hidden") {
          @Override
          public String getMessage() {
            throw new UnsupportedOperationException();
          }
        };
    var run = runFailingAfterTheReport(jfr, tempDir.resolve("o.html"), failure);
    assertThat(run.code()).isZero();
    assertThat(run.err().replace(System.lineSeparator(), "\n"))
        .isEqualTo(
            "analyzer: warning: could not check "
                + jfr
                + " for problems: "
                + failure.getClass().getName()
                + "\n");
  }

  @Test
  void theCouldNotCheckLineShowsTheCause() throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-cause", 1);
    var run =
        runFailingAfterTheReport(
            jfr, tempDir.resolve("o.html"), new RuntimeException(new IOException("disk gone")));
    assertThat(run.code()).isZero();
    assertThat(run.err().replace(System.lineSeparator(), "\n"))
        .isEqualTo(
            "analyzer: warning: could not check "
                + jfr
                + " for problems: RuntimeException; caused by IOException: disk gone\n");
  }

  @Test
  void theCouldNotCheckLineEscapesTheInput() throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in\n.jfr"), "cli-lf", 1);
    var run =
        runFailingAfterTheReport(jfr, tempDir.resolve("o.html"), new IllegalStateException("boom"));
    assertThat(run.code()).isZero();
    assertThat(run.err().replace(System.lineSeparator(), "\n"))
        .isEqualTo(
            "analyzer: warning: could not check "
                + tempDir
                + "/in\\n.jfr for problems: IllegalStateException: boom\n");
    assertSafeLines(run.err(), 1);
  }

  // --- #253: the stdout path is escaped only when it would break the line ---

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "a\\b.html",
        "caf\u00e9.html",
        "\ud83d\ude00.html",
        "C:\\new\\x.html",
      })
  void aPlainOutputPathIsPrintedRawOnStdout(String name) throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-stdout-raw", 1);
    var output = outputNamed(name);
    var run = run(jfr.toString(), output.toString());
    assertThat(run.code()).isZero();
    assertThat(output).isNotEmptyFile();
    assertThat(run.out()).isEqualTo("Report written to " + output.toAbsolutePath() + "\n");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "a\nb.html",
        "a\rb.html",
        "a\u001b[31mb.html",
        "a\u007fb.html",
        "a\u200eb.html",
        "a\u2028b.html",
        "a\tb.html",
        "a\\\nb.html",
        "a\udb80\udc00b.html",
      })
  void anOutputPathThatWouldBreakTheLineIsEscapedOnStdout(String name) throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-stdout-esc", 1);
    var output = outputNamed(name);
    for (var json : List.of(false, true)) {
      var run = run(withJson(json, jfr.toString(), output.toString()));
      assertThat(run.code()).isZero();
      assertThat(output).isNotEmptyFile();
      assertThat(run.out())
          .isEqualTo(
              "Report written to " + CliText.escape(output.toAbsolutePath().toString()) + "\n");
      assertThat(run.out().lines().count()).isEqualTo(1);
      assertThat(run.out().chars().filter(c -> c < 0x20 && c != '\n')).isEmpty();
      assertThat(run.out()).doesNotContain("\u001b", "\u007f", "\u200e", "\u2028", "\r");
      assertThat(run.err()).isEmpty();
    }
  }

  @Test
  void anEscapedStdoutPathDoublesItsBackslashesToo() throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("in.jfr"), "cli-stdout-bs", 1);
    var output = outputNamed("a\\b\nc.html");
    var run = run(jfr.toString(), output.toString());
    assertThat(run.out()).contains("a\\\\b\\nc.html").doesNotContain("a\\b\\nc");
  }

  /** A file name in the temp dir; the test is skipped when this filesystem cannot hold it. */
  private Path outputNamed(String name) {
    try {
      var path = tempDir.resolve(name);
      Files.writeString(path, "x");
      Files.delete(path);
      return path;
    } catch (java.nio.file.InvalidPathException | IOException e) {
      org.junit.jupiter.api.Assumptions.abort("filesystem refuses the name " + name);
      throw new AssertionError(e);
    }
  }

  // --- #58: warnings a user can act on ---

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void completeNestedRecordingPrintsOneLineAndNoWarning(boolean json) throws Exception {
    var jfr = TestRecordings.nested(tempDir.resolve("nested.jfr"));
    var output = tempDir.resolve(json ? "nested.json" : "nested.html");
    var run = run(withJson(json, jfr.toString(), output.toString()));
    assertThat(run.code()).isZero();
    assertThat(run.out()).isEqualTo("Report written to " + output.toAbsolutePath() + "\n");
    assertThat(run.err()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "recordings/v0.1.0-nested-failed-cancelled.jfr",
        "recordings/v0.2.0-nested-and-failed.jfr"
      })
  void releasedRecordingsWithFailedAndCancelledTasksPrintNoWarning(String name) throws Exception {
    var jfr = TestRecordings.resource(name);
    for (boolean json : List.of(false, true)) {
      var output = tempDir.resolve(json ? "old.json" : "old.html");
      var run = run(withJson(json, jfr.toString(), output.toString()));
      assertThat(run.code()).isZero();
      assertThat(run.out()).isEqualTo("Report written to " + output.toAbsolutePath() + "\n");
      assertThat(run.err()).isEmpty();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void oneScopeLeftOpenWarnsInTheSingular(boolean json) throws Exception {
    var jfr = TestRecordings.leftOpen(tempDir.resolve("open.jfr"), "cli-open", 1, 1);
    var output = tempDir.resolve(json ? "open.json" : "open.html");
    var run = run(withJson(json, jfr.toString(), output.toString()));

    assertThat(run.code()).isZero();
    assertThat(run.out()).isEqualTo("Report written to " + output.toAbsolutePath() + "\n");
    assertThat(run.err())
        .isEqualTo(
            "analyzer: warning: "
                + jfr
                + " has 1 scope without a close event and 1 task without a completion event;"
                + " the report draws them as incomplete. Either they were still running when the"
                + " recording was written, or JFR dropped their events (see "
                + URL
                + ")\n");
    assertThat(run.err()).doesNotContain("cut short").doesNotContain("truncated");
  }

  @Test
  void scopesSharingANameCountByScopeIdInThePlural() throws Exception {
    var jfr = TestRecordings.leftOpen(tempDir.resolve("twins.jfr"), "cli-same-name", 2, 1);
    var run = run(jfr.toString(), tempDir.resolve("twins.html").toString());
    assertThat(run.code()).isZero();
    assertThat(run.err())
        .startsWith(
            "analyzer: warning: "
                + jfr
                + " has 2 scopes without a close event and 2 tasks without a completion event;")
        .hasLineCount(1);
  }

  /**
   * Three scopes, each opened by the task of the one before, all left open. The model cannot link
   * them as parent and child (nesting is matched on a task's completion, and none completed), so
   * they are three scopes of the flat list, each counted.
   */
  @Test
  void scopesNestedTwoLevelsDeepAreCounted() throws Exception {
    var jfr = TestRecordings.leftOpen(tempDir.resolve("deep.jfr"), "cli-deep", 1, 3);
    assertThat(JfrParser.parse(jfr).scopes())
        .filteredOn(s -> s.name().equals("cli-deep"))
        .hasSize(3);

    var run = run(jfr.toString(), tempDir.resolve("deep.html").toString());
    assertThat(run.err())
        .startsWith(
            "analyzer: warning: "
                + jfr
                + " has 3 scopes without a close event and 3 tasks without a completion event;")
        .hasLineCount(1);
  }

  @Test
  void onlyScopesIncompleteNamesOnlyScopes() throws Exception {
    var jfr = TestRecordings.scopeWithoutTasksLeftOpen(tempDir.resolve("scope-only.jfr"));
    var run = run(jfr.toString(), tempDir.resolve("scope-only.html").toString());
    assertThat(run.code()).isZero();
    assertThat(run.err())
        .startsWith(
            "analyzer: warning: "
                + jfr
                + " has 1 scope without a close event; the report draws them as incomplete.")
        .doesNotContain("task without")
        .hasLineCount(1);
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 3})
  void onlyTasksIncompleteNamesOnlyTasks(int tasks) throws Exception {
    var jfr = TestRecordings.tasksWithoutCompletion(tempDir.resolve("tasks-only.jfr"), tasks);
    var run = run(jfr.toString(), tempDir.resolve("tasks-only.html").toString());
    assertThat(run.code()).isZero();
    assertThat(run.err())
        .startsWith(
            "analyzer: warning: "
                + jfr
                + " is missing events: "
                + (tasks == 1 ? "1 task" : tasks + " tasks")
                + " without a completion event in a closed scope, drawn as incomplete.")
        .doesNotContain("still running")
        .doesNotContain("scope without")
        .hasLineCount(1);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void recordingWithoutScopeTracerEventsWarnsAndStillWritesTheReport(boolean json)
      throws Exception {
    var jfr = TestRecordings.empty(tempDir.resolve("empty.jfr"));
    var output = tempDir.resolve(json ? "empty.json" : "empty.html");
    var run = run(withJson(json, jfr.toString(), output.toString()));

    assertThat(run.code()).isZero();
    assertThat(output).exists();
    assertThat(run.out()).isEqualTo("Report written to " + output.toAbsolutePath() + "\n");
    assertThat(run.err())
        .isEqualTo(
            "analyzer: warning: "
                + jfr
                + " contains no scope-tracer events: the program was not run with the"
                + " scope-tracer agent or TracedScope, or the recording did not enable"
                + " com.ionutbanu.scopetracer.* events\n");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void recordingWithOnlyOrphanEventsSaysWhatItHolds(boolean json) throws Exception {
    var jfr = TestRecordings.orphans(tempDir.resolve("orphans.jfr"), 0, true, 2);
    var output = tempDir.resolve(json ? "orphans.json" : "orphans.html");
    var run = run(withJson(json, jfr.toString(), output.toString()));

    assertThat(run.code()).isZero();
    assertThat(output).exists();
    assertThat(run.out()).isEqualTo("Report written to " + output.toAbsolutePath() + "\n");
    assertThat(run.err())
        .isEqualTo(
            "analyzer: warning: "
                + jfr
                + " holds 3 scope-tracer events but no ScopeOpened event, so the report shows no"
                + " scopes. Their scopes were opened before the recording started, or JFR dropped"
                + " the events; see "
                + URL
                + "\n");
  }

  @Test
  void oneOrphanEventIsSingular() throws Exception {
    var jfr = TestRecordings.orphans(tempDir.resolve("orphan.jfr"), 0, false, 1);
    var run = run(jfr.toString(), tempDir.resolve("orphan.html").toString());
    assertThat(run.code()).isZero();
    assertThat(run.err())
        .startsWith(
            "analyzer: warning: " + jfr + " holds 1 scope-tracer event but no ScopeOpened event,")
        .hasLineCount(1);
  }

  @Test
  void completeScopesPlusOrphanEventsGetAMissingLine() throws Exception {
    var jfr = TestRecordings.orphans(tempDir.resolve("mixed.jfr"), 2, true, 2);
    var run = run(jfr.toString(), tempDir.resolve("mixed.html").toString());
    assertThat(run.code()).isZero();
    assertThat(run.out()).hasLineCount(1);
    assertThat(run.err())
        .isEqualTo(
            missingLine(
                    jfr.toString(),
                    "1 scope without a ScopeOpened event, holding 3 events, left out of the report"
                        + " (a scope opened before the recording started has none either)")
                + "\n");
  }

  // --- #245: missing events and scopes that had not finished are separate lines ---

  private static String missingLine(String input, String items) {
    return "analyzer: warning: "
        + input
        + " is missing events: "
        + items
        + ". JFR drops events when a thread's buffer fills (see "
        + URL
        + ")";
  }

  private static String unfinishedLine(String input, String counts) {
    return "analyzer: warning: "
        + input
        + " has "
        + counts
        + "; the report draws them as incomplete. Either they were still running when the recording"
        + " was written, or JFR dropped their events (see "
        + URL
        + ")";
  }

  /** A scope with {@code unfinished} tasks that have no completion, closed or not. */
  private static ScopeRecord scope(long id, boolean closed, int unfinished) {
    var tasks = new ArrayList<TaskRecord>();
    for (int t = 1; t <= unfinished; t++) {
      tasks.add(new TaskRecord(t, null, null, -1, null, null, null));
    }
    return new ScopeRecord(
        id,
        "s" + id,
        "main",
        1,
        Instant.EPOCH,
        closed ? Instant.EPOCH.plusSeconds(1) : null,
        tasks,
        null);
  }

  @Test
  void allSixCountsGiveTheMissingLineThenTheUnfinishedLine() {
    // 2 scopes without close, 3 tasks in them, 4 in a closed scope, then 5, 6 and 7 left out
    var model =
        new TraceModel(
            List.of(scope(1, false, 3), scope(2, false, 0), scope(3, true, 4)),
            new TraceModel.LeftOut(5, 6, 7));

    assertThat(AnalyzerMain.warnings(Path.of("in.jfr"), model, -1))
        .containsExactly(
            missingLine(
                "in.jfr",
                "4 tasks without a completion event in a closed scope, drawn as incomplete;"
                    + " 5 completion events without a TaskForked event, left out of the report;"
                    + " 6 scopes without a ScopeOpened event, holding 7 events, left out of the"
                    + " report (a scope opened before the recording started has none either)"),
            unfinishedLine(
                "in.jfr", "2 scopes without a close event and 3 tasks without a completion event"));
  }

  private static Stream<Arguments> oneMissingItem() {
    return Stream.of(
        Arguments.of(
            "task",
            1,
            TraceModel.LeftOut.NONE,
            "1 task without a completion event in a closed scope, drawn as incomplete"),
        Arguments.of(
            "completion",
            0,
            new TraceModel.LeftOut(1, 0, 0),
            "1 completion event without a TaskForked event, left out of the report"),
        Arguments.of(
            "scope",
            0,
            new TraceModel.LeftOut(0, 1, 1),
            "1 scope without a ScopeOpened event, holding 1 event, left out of the report (a scope"
                + " opened before the recording started has none either)"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("oneMissingItem")
  void eachMissingItemAloneIsTheOnlyLine(
      String name, int tasks, TraceModel.LeftOut leftOut, String item) {
    var model = new TraceModel(List.of(scope(1, true, tasks)), leftOut);

    assertThat(AnalyzerMain.warnings(Path.of("in.jfr"), model, -1))
        .containsExactly(missingLine("in.jfr", item));
  }

  @Test
  void aTaskIsCountedInOnlyOneOfTheTwoLines() {
    var model = new TraceModel(List.of(scope(1, true, 1), scope(2, false, 1)));

    assertThat(AnalyzerMain.warnings(Path.of("in.jfr"), model, -1))
        .containsExactly(
            missingLine(
                "in.jfr",
                "1 task without a completion event in a closed scope, drawn as incomplete"),
            unfinishedLine(
                "in.jfr", "1 scope without a close event and 1 task without a completion event"));
  }

  @Test
  void bothLinesStayOneLineEachWithALineFeedInTheInputName() {
    var model = new TraceModel(List.of(scope(1, true, 1), scope(2, false, 0)));

    var lines = AnalyzerMain.warnings(Path.of("/r/a\nb.jfr"), model, -1);

    assertThat(lines).hasSize(2).allSatisfy(line -> assertSafeLines(line + "\n", 1));
    assertThat(lines.get(0)).startsWith("analyzer: warning: /r/a\\nb.jfr is missing events: ");
    assertThat(lines.get(1)).startsWith("analyzer: warning: /r/a\\nb.jfr has 1 scope without ");
  }

  @Test
  void everyKeptRecordingPrintsTheLinesItsCountsAskFor() throws Exception {
    var dir = TestRecordings.resource("recordings/v0.6.0-contract.jfr").getParent();
    List<Path> recordings;
    try (var files = Files.list(dir)) {
      recordings = files.filter(f -> f.toString().endsWith(".jfr")).sorted().toList();
    }
    assertThat(recordings).hasSizeGreaterThanOrEqualTo(7);

    for (var jfr : recordings) {
      var run = run(jfr.toString(), tempDir.resolve("kept.html").toString());
      assertThat(run.code()).as(run.err()).isZero();

      var parsed = JfrParser.parseCounting(jfr);
      assertThat(parsed.model().scopes()).isNotEmpty();
      var missing = parsed.model().missingEvents();
      var lines = AnalyzerMain.warnings(jfr, parsed.model(), parsed.scopeTracerEvents());
      assertThat(lines.stream().filter(l -> l.contains(" is missing events: ")).count())
          .as(jfr.toString())
          .isEqualTo(missing.anyMissing() ? 1 : 0);
      assertThat(
              lines.stream()
                  .filter(
                      l ->
                          l.contains(" without a close event")
                              || l.contains(" without a completion event; the report"))
                  .count())
          .as(jfr.toString())
          .isEqualTo(missing.anyUnfinished() ? 1 : 0);
    }

    var contract = dir.resolve("v0.6.0-contract.jfr");
    assertThat(AnalyzerMain.warnings(contract, JfrParser.parse(contract), -1))
        .containsExactly(
            unfinishedLine(
                contract.toString(),
                "1 scope without a close event and 1 task without a completion event"));
  }

  /**
   * An event of a scope-tracer type this version does not know, with the fields every reader needs.
   */
  @Name("com.ionutbanu.scopetracer.Future")
  static final class FutureEvent extends Event {
    long scopeId;
    String scopeName;
    long taskId;
    String threadName;
  }

  /** What happens to the input when the report line reaches stdout. */
  private enum Change {
    DELETE,
    TRUNCATE,
    OVERWRITE
  }

  /** Runs the CLI on {@code jfr}, changing the input as soon as "Report written" is printed. */
  private Run runChangingInputAfterReport(Path jfr, Change change, String output) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var outStream =
        new PrintStream(
            new java.io.FilterOutputStream(out) {
              private final StringBuilder seen = new StringBuilder();
              private boolean done;

              @Override
              public void write(int b) throws java.io.IOException {
                out.write(b);
                seen.append((char) b);
                if (!done && seen.toString().contains("Report written")) {
                  done = true;
                  try {
                    switch (change) {
                      case DELETE -> Files.delete(jfr);
                      case TRUNCATE -> Files.write(jfr, new byte[0]);
                      case OVERWRITE -> Files.writeString(jfr, "not a recording");
                    }
                  } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                  }
                }
              }

              @Override
              public void write(byte[] b, int off, int len) throws java.io.IOException {
                for (int i = 0; i < len; i++) write(b[off + i]);
              }
            },
            true,
            StandardCharsets.UTF_8);
    int code =
        AnalyzerMain.run(
            new String[] {jfr.toString(), output},
            outStream,
            new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Run(
        code,
        out.toString(StandardCharsets.UTF_8).replace(System.lineSeparator(), "\n"),
        err.toString(StandardCharsets.UTF_8).replace(System.lineSeparator(), "\n"));
  }

  @ParameterizedTest
  @EnumSource(Change.class)
  void orphanOnlyRecordingChangedAfterTheReportStillExitsZeroWithTheCount(Change change)
      throws Exception {
    var jfr = TestRecordings.orphans(tempDir.resolve("changed.jfr"), 0, true, 2);
    var output = tempDir.resolve("changed.html");
    var run = runChangingInputAfterReport(jfr, change, output.toString());

    assertThat(run.code()).isZero();
    assertThat(output).exists();
    assertThat(run.out()).startsWith("Report written to ");
    assertThat(run.err())
        .startsWith("analyzer: warning: " + jfr + " holds 3 scope-tracer events but no ScopeOpened")
        .doesNotContain("I/O error")
        .hasLineCount(1);
  }

  @Test
  void scopedRecordingDeletedAfterTheReportStillExitsZeroWithNoWarning() throws Exception {
    var jfr = TestRecordings.complete(tempDir.resolve("scoped.jfr"), "scoped", 1);
    var run =
        runChangingInputAfterReport(jfr, Change.DELETE, tempDir.resolve("scoped.html").toString());
    assertThat(run.code()).isZero();
    assertThat(run.err()).isEmpty();
  }

  @Test
  void emptyRecordingDeletedAfterTheReportStillWarnsOfNoEvents() throws Exception {
    var jfr = TestRecordings.empty(tempDir.resolve("none.jfr"));
    var run =
        runChangingInputAfterReport(jfr, Change.DELETE, tempDir.resolve("none.html").toString());
    assertThat(run.code()).isZero();
    assertThat(run.err()).contains("contains no scope-tracer events").doesNotContain("I/O error");
  }

  @Test
  void eventsOfAnUnknownScopeTracerTypeAreNotCounted() throws Exception {
    var jfr =
        TestRecordings.record(
            tempDir.resolve("future.jfr"),
            (r, f) -> {
              var e = new FutureEvent();
              e.scopeId = 7_000_000_009L;
              e.scopeName = "future";
              e.taskId = 1;
              e.threadName = "t";
              e.commit();
            });
    var run = run(jfr.toString(), tempDir.resolve("future.html").toString());
    assertThat(run.code()).isZero();
    assertThat(run.err()).contains("contains no scope-tracer events").doesNotContain("holds");
  }

  @Test
  void configureLoggingRemovesLogbackAndSlf4jPropertiesAndSetsTheLevel() {
    var names =
        List.of(
            "logback.configurationFile",
            "logback.debug",
            "logback.statusListenerClass",
            "logback.ContextSelector",
            "slf4j.internal.verbosity",
            "slf4j.provider");
    var before = new java.util.HashMap<String, String>();
    for (var name : names) before.put(name, System.getProperty(name));
    String level = System.getProperty(AnalyzerMain.LOG_LEVEL_PROPERTY);
    try {
      for (var name : names) System.setProperty(name, "set-by-test");
      System.setProperty(AnalyzerMain.LOG_LEVEL_PROPERTY, "DEBUG");

      AnalyzerMain.configureLogging(false);
      for (var name : names) assertThat(System.getProperty(name)).as(name).isNull();
      assertThat(System.getProperty(AnalyzerMain.LOG_LEVEL_PROPERTY)).isEqualTo("OFF");

      AnalyzerMain.configureLogging(true);
      assertThat(System.getProperty(AnalyzerMain.LOG_LEVEL_PROPERTY)).isEqualTo("DEBUG");
    } finally {
      before.forEach(
          (name, value) -> {
            if (value == null) System.clearProperty(name);
            else System.setProperty(name, value);
          });
      if (level == null) System.clearProperty(AnalyzerMain.LOG_LEVEL_PROPERTY);
      else System.setProperty(AnalyzerMain.LOG_LEVEL_PROPERTY, level);
    }
  }

  @Test
  void cliLogbackConfigurationIsOnlyFoundInsideAJarThatCarriesIt() throws Exception {
    assertThat(AnalyzerMain.cliLogbackConfiguration(null)).isNull();
    // a class directory (the unit tests) and a jar without the entry: Logback is left alone
    assertThat(
            AnalyzerMain.cliLogbackConfiguration(
                AnalyzerMain.class.getResource("AnalyzerMain.class")))
        .isNull();
    var jar = tempDir.resolve("cli.jar");
    try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
      zip.putNextEntry(new java.util.zip.ZipEntry("a/Main.class"));
      zip.closeEntry();
    }
    var plain = java.net.URI.create("jar:" + jar.toUri() + "!/a/Main.class").toURL();
    assertThat(AnalyzerMain.cliLogbackConfiguration(plain)).isNull();

    var withConfig = tempDir.resolve("cli-config.jar");
    try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(withConfig))) {
      zip.putNextEntry(new java.util.zip.ZipEntry("a/Main.class"));
      zip.closeEntry();
      zip.putNextEntry(new java.util.zip.ZipEntry(AnalyzerMain.CLI_LOGBACK_ENTRY));
      zip.write("<configuration/>".getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    var url = java.net.URI.create("jar:" + withConfig.toUri() + "!/a/Main.class").toURL();
    assertThat(AnalyzerMain.cliLogbackConfiguration(url))
        .isEqualTo("jar:" + withConfig.toUri() + "!/" + AnalyzerMain.CLI_LOGBACK_ENTRY);
  }

  private record Run(int code, String out, String err) {}

  private static Run run(String... args) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            args,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Run(
        code,
        out.toString(StandardCharsets.UTF_8).replace(System.lineSeparator(), "\n"),
        err.toString(StandardCharsets.UTF_8).replace(System.lineSeparator(), "\n"));
  }

  private static String[] withVerbose(boolean verbose, String... args) {
    var list = new ArrayList<>(List.of(args));
    if (verbose) list.add("--verbose");
    return list.toArray(String[]::new);
  }

  private static String[] withJson(boolean json, String... args) {
    var list = new ArrayList<>(List.of(args));
    if (json) list.add("--format=json");
    return list.toArray(String[]::new);
  }

  private static PrintStream nullStream() {
    return new PrintStream(java.io.OutputStream.nullOutputStream());
  }
}
