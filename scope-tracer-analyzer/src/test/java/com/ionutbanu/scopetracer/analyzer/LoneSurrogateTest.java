package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Half a surrogate pair in a name or message is written as U+FFFD (#435). */
class LoneSurrogateTest {

  private static final String HIGH = "\uD800";
  private static final String LOW = "\uDC00";
  private static final String EMOJI = "\uD83D\uDE00";

  @Test
  void everyPageCanBeWrittenAsUtf8() throws CharacterCodingException {
    for (int runs : new int[] {1, 12, 13}) {
      var html = HtmlRenderer.render(model(runs));

      encode(html);
      assertThat(html)
          .contains("scope\uFFFD" + EMOJI)
          .contains("task\uFFFD")
          .contains("thread\uFFFD")
          .contains("Type\uFFFD")
          .contains("message\uFFFD")
          .contains("at \uFFFD");
    }
  }

  @Test
  void theJsonCanBeWrittenAsUtf8() throws CharacterCodingException {
    var json = TraceModelJson.toJson(model(1));

    encode(json);
    assertThat(json)
        .contains("scope\uFFFD" + EMOJI)
        .contains("task\uFFFD")
        .contains("thread\uFFFD")
        .contains("message\uFFFD");
  }

  @Test
  void theCommandLineWritesBothForARecordingWithSuchAName(@TempDir Path dir) throws Exception {
    var jfr =
        TestRecordings.record(
            dir.resolve("r.jfr"),
            (r, f) -> {
              try (var scope = TracedScope.open("broken" + HIGH)) {
                scope.fork(() -> "ok");
                scope.join();
              }
            });
    var html = dir.resolve("r.html");
    var json = dir.resolve("r.json");

    assertThat(analyze(jfr.toString(), html.toString())).isZero();
    assertThat(analyze(jfr.toString(), json.toString(), "--format=json")).isZero();

    assertThat(Files.readString(html)).contains("broken\uFFFD");
    assertThat(Files.readString(json)).contains("broken\uFFFD");
  }

  private static int analyze(String... args) {
    var ignored = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    return AnalyzerMain.run(args, ignored, ignored);
  }

  private static void encode(String text) throws CharacterCodingException {
    // A new encoder reports malformed input instead of replacing it
    StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
  }

  private static TraceModel model(int runs) {
    var failure =
        new TaskOutcome.Failed("Type" + LOW, "message" + HIGH, "Type: x\n\tat " + LOW + "(A.java)");
    var task =
        new TaskRecord(
            1, "task" + HIGH, "thread" + LOW, 101, T0.plusMillis(1), T0.plusMillis(5), failure);
    List<ScopeRecord> scopes =
        LongStream.rangeClosed(1, runs)
            .mapToObj(
                id ->
                    new ScopeRecord(
                        id,
                        "scope" + HIGH + EMOJI,
                        "main",
                        1,
                        T0,
                        T0.plusMillis(9),
                        List.of(task),
                        null,
                        null,
                        null,
                        null))
            .toList();
    return new TraceModel(scopes);
  }
}
