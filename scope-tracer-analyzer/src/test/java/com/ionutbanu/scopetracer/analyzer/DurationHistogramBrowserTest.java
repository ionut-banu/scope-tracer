package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.DurationHistogramTest.html;
import static com.ionutbanu.scopetracer.analyzer.DurationHistogramTest.sixtyBins;
import static com.ionutbanu.scopetracer.analyzer.DurationHistogramTest.times;
import static com.ionutbanu.scopetracer.analyzer.DurationHistogramTest.took;
import static com.ionutbanu.scopetracer.analyzer.DurationHistogramTest.withOutlier;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The drawing of how long runs took in headless Chrome (#430), on a page of 400 and one of 1200
 * pixels, in both themes. Needs Chrome as {@link RunPageBrowserTest} does.
 */
class DurationHistogramBrowserTest {

  private static final long HOUR = 3600 * 1_000_000_000L;

  @TempDir Path tmp;

  @Test
  void nothingScrollsAndNoTextIsOverAnotherOrOutside() throws Exception {
    var chrome = RunPageBrowserTest.chrome();
    var frames = new StringBuilder();
    var expected = new ArrayList<String>();
    for (var theme : List.of("light", "dark")) {
      Files.writeString(tmp.resolve(theme + ".html"), page(theme));
      for (int width : List.of(400, 1200)) {
        frames.append(
            "<iframe src=\"%s.html\" title=\"%s %d\" width=\"%d\" height=\"900\"></iframe>\n"
                .formatted(theme, theme, width, width));
        expected.add(
            theme
                + " "
                + width
                + ": 5 figures, scrolls false, texts of 10px over another 0, outside 0,"
                + " bars hit 98 of 98, stripes true, halo true, focus true, hover true");
      }
    }
    Files.writeString(
        tmp.resolve("all.html"),
        "<!DOCTYPE html><meta charset=\"UTF-8\"><body>\n"
            + frames
            + "<script>"
            + Files.readString(TestRecordings.resource("run-page/times.js"))
            + "</script></body>");

    assertThat(lines(dump(chrome, "all.html"))).containsExactlyElementsOf(expected);
  }

  /** 60 bins, a cut axis, one bar only, the widest labels, and those with the axis cut. */
  private static String page(String theme) {
    return "<!DOCTYPE html><html lang=\"en\" data-theme=\""
        + theme
        + "\"><head><meta charset=\"UTF-8\">\n"
        + ReportStyles.HEAD
        + RunTimeline.STYLESHEET
        + DurationHistogram.STYLESHEET
        + "</style></head><body>\n"
        + RunTimeline.DEFS
        + html(sixtyBins(1000))
        + html(withOutlier())
        + html(took(times(30, 100_000_000)))
        + html(took(LongStream.rangeClosed(1, 30).map(i -> i * HOUR / 10)))
        + html(
            took(
                LongStream.concat(
                    LongStream.rangeClosed(1, 30).map(i -> 2 * HOUR), LongStream.of(50 * HOUR))))
        + "</body></html>";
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
