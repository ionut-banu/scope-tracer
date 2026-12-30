package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The drawing of a shape in headless Chrome (#429), on a page of 400 and one of 1200 pixels, in
 * both themes. Needs Chrome as {@link RunPageBrowserTest} does.
 */
class ShapeDiagramBrowserTest {

  @TempDir Path tmp;

  @Test
  void thePageDoesNotScrollAndTheTextKeepsItsSize() throws Exception {
    var chrome = RunPageBrowserTest.chrome();
    var frames = new StringBuilder();
    for (var theme : List.of("light", "dark")) {
      write(theme + ".html", page(theme));
      for (int width : List.of(400, 1200)) {
        frames.append(
            "<iframe src=\"%s.html\" title=\"%s %d\" width=\"%d\" height=\"900\"></iframe>\n"
                .formatted(theme, theme, width, width));
      }
    }
    write(
        "all.html",
        "<!DOCTYPE html><meta charset=\"UTF-8\"><body>\n"
            + frames
            + "<script>"
            + Files.readString(TestRecordings.resource("run-page/shape.js"))
            + "</script></body>");

    var seen = lines(dump(chrome, "all.html"));

    var expected = new ArrayList<String>();
    for (var theme : List.of("light", "dark")) {
      for (int width : List.of(400, 1200)) {
        expected.add(theme + " " + width + ": page scrolls false, container scrolls true");
        expected.add("text 11.5px 13px, scale 1, texts outside 0, failed on the arrowhead true");
      }
    }
    assertThat(seen).containsExactlyElementsOf(expected);
  }

  /** The widest drawing there is, one with both arrows, and a name with no place to break. */
  private static String page(String theme) {
    return "<!DOCTYPE html><html lang=\"en\" data-theme=\""
        + theme
        + "\"><head><meta charset=\"UTF-8\">\n"
        + ReportStyles.HEAD
        + CauseDiagram.STYLESHEET
        + ShapeDiagram.STYLESHEET
        + "</style></head><body>\n"
        + CauseDiagram.DEFS
        + ShapeDiagramTest.html(ShapeDiagramTest.row(40))
        + ShapeDiagramTest.html(ShapeDiagramTest.busy(3))
        + ShapeDiagramTest.html(List.of(FindingTest.s(1, "w".repeat(200)).of()))
        + "</body></html>";
  }

  private void write(String name, String text) throws Exception {
    Files.writeString(tmp.resolve(name), text);
  }

  private String dump(String chrome, String page) throws Exception {
    var dom = tmp.resolve("dom.html");
    var process =
        new ProcessBuilder(
                chrome,
                "--headless",
                "--disable-gpu",
                "--no-sandbox",
                "--no-first-run",
                "--disable-background-networking",
                "--disable-component-update",
                "--allow-file-access-from-files",
                "--window-size=1300,900",
                "--user-data-dir=" + tmp.resolve("chrome-profile"),
                "--dump-dom",
                tmp.toUri() + page)
            .redirectOutput(dom.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    if (!process.waitFor(90, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new AssertionError("Chrome did not finish in 90 s");
    }
    return Files.readString(dom);
  }

  private static List<String> lines(String dom) {
    var result = Pattern.compile("(?s)<pre id=\"seen\">(.*?)</pre>").matcher(dom);
    assertThat(result.find()).as("Chrome dumped a result").isTrue();
    return result.group(1).strip().lines().toList();
  }
}
