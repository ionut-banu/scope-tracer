package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The two analyzer runs behind one recording (#62): JSON, then HTML into a temp file. The runs are
 * stand-ins that record what they saw, so the order is checked, not assumed.
 */
class ReportAnalysisTest {

  @TempDir Path dir;

  private final List<String> calls = new ArrayList<>();

  private ReportAnalysis.HtmlFile htmlFile() {
    return () -> {
      calls.add("create html");
      return Files.createTempFile(dir, "scope-tracer-report-", ".html");
    };
  }

  private List<Path> htmlFilesLeft() throws IOException {
    try (var files = Files.list(dir)) {
      return files.filter(p -> p.getFileName().toString().endsWith(".html")).toList();
    }
  }

  @Test
  void bothRunsSucceedAndTheHtmlIsWrittenAfterTheJson() throws IOException {
    var result =
        ReportAnalysis.run(
            () -> {
              calls.add("json");
              return "model";
            },
            htmlFile(),
            html -> {
              calls.add("html");
              Files.writeString(html, "<html/>");
            });

    assertThat(calls).containsExactly("json", "create html", "html");
    assertThat(result.trace()).isEqualTo("model");
    assertThat(result.html()).isInstanceOf(HtmlReport.Written.class);
    var file = ((HtmlReport.Written) result.html()).file();
    assertThat(file).hasContent("<html/>");
  }

  @Test
  void aFailedJsonRunSkipsTheHtmlRun() throws IOException {
    assertThatThrownBy(
            () ->
                ReportAnalysis.<String>run(
                    () -> {
                      throw new IOException("Analyzer subprocess failed (exit 2)");
                    },
                    htmlFile(),
                    html -> calls.add("html")))
        .isInstanceOf(IOException.class)
        .hasMessageContaining("exit 2");

    assertThat(calls).isEmpty();
    assertThat(htmlFilesLeft()).isEmpty();
  }

  @Test
  void aCancelledJsonRunIsACancellationAndRunsNothingMore() throws IOException {
    assertThatThrownBy(
            () ->
                ReportAnalysis.<String>run(
                    () -> {
                      throw new CancellationException("cancelled");
                    },
                    htmlFile(),
                    html -> calls.add("html")))
        .isInstanceOf(CancellationException.class);

    assertThat(calls).isEmpty();
    assertThat(htmlFilesLeft()).isEmpty();
  }

  @Test
  void aFailedHtmlRunKeepsTheJsonResultDeletesItsFileAndCarriesTheMessage() throws IOException {
    var result =
        ReportAnalysis.run(
            () -> "model",
            htmlFile(),
            html -> {
              Files.writeString(html, "half a report");
              calls.add("html");
              throw new IOException("Analyzer subprocess failed (exit 3): error: cannot render");
            });

    assertThat(result.trace()).isEqualTo("model");
    assertThat(result.html())
        .isEqualTo(
            new HtmlReport.Failed("Analyzer subprocess failed (exit 3): error: cannot render"));
    assertThat(calls).containsExactly("create html", "html");
    assertThat(htmlFilesLeft()).isEmpty();
  }

  @Test
  void anUnexpectedExceptionInTheHtmlRunIsAFailedTimelineNotALostAnalysis() throws IOException {
    var result =
        ReportAnalysis.run(
            () -> "model",
            htmlFile(),
            html -> {
              throw new IllegalStateException("boom");
            });

    assertThat(result.trace()).isEqualTo("model");
    assertThat(result.html()).isEqualTo(new HtmlReport.Failed("boom"));
    assertThat(htmlFilesLeft()).isEmpty();
  }

  @Test
  void aCancelledHtmlRunCancelsTheWholeAnalysisAndDeletesItsFile() throws IOException {
    assertThatThrownBy(
            () ->
                ReportAnalysis.run(
                    () -> "model",
                    htmlFile(),
                    html -> {
                      throw new CancellationException("cancelled");
                    }))
        .isInstanceOf(CancellationException.class);

    assertThat(htmlFilesLeft()).isEmpty();
    assertThat(calls).containsExactly("create html");
  }

  @Test
  void anHtmlFileThatCannotBeMadeIsAFailedTimelineAndTheHtmlRunIsSkipped() throws IOException {
    var result =
        ReportAnalysis.run(
            () -> "model",
            () -> {
              throw new IOException("No space left on device");
            },
            html -> calls.add("html"));

    assertThat(result.html()).isEqualTo(new HtmlReport.Failed("No space left on device"));
    assertThat(calls).isEmpty();
  }

  @Test
  void aFailureWithNoMessageStillSaysWhatFailed() throws IOException {
    var result =
        ReportAnalysis.run(
            () -> "model",
            htmlFile(),
            html -> {
              throw new IOException();
            });

    assertThat(result.html()).isEqualTo(new HtmlReport.Failed("java.io.IOException"));
  }
}
