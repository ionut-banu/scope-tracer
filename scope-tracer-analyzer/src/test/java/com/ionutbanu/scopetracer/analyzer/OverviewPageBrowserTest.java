package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.OverviewPageTest.all;
import static com.ionutbanu.scopetracer.analyzer.OverviewPageTest.failing;
import static com.ionutbanu.scopetracer.analyzer.OverviewPageTest.good;
import static com.ionutbanu.scopetracer.analyzer.OverviewPageTest.render;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The page of the overview in a browser (#432): {@code overview-page/harness.js} uses the pages in
 * headless Chrome, once, and each test reads its part of what was seen. Needs Chrome as {@link
 * RunPageBrowserTest} does, and has its pages in frames for the same reason.
 */
class OverviewPageBrowserTest {

  private static final int ALL = Integer.MAX_VALUE;

  /** Of the 400 runs of {@code condensed.html} the 300 slowest are not all held. */
  private static final int NOT_HELD = 1;

  @TempDir static Path tmp;

  private static Map<String, Object> seen;

  @BeforeAll
  static void useThePages() throws Exception {
    // Runs 1 to 20 failed, all in 20 ms; 21 to 50 took 31 to 60 ms
    var page = render(ALL, all(failing("bad", 1, 20), good("good", 21, 50)));
    write("page.html", page);
    write("plain.html", page.replaceAll("(?s)<script>.*?</script>", ""));
    write("condensed.html", render(1, all(good("Good", 1, 400))));
    var wide = "w".repeat(300);
    write("wide.html", render(ALL, all(failing(wide, 1, 20), good(wide + "x", 21, 50))));

    var dom = tmp.resolve("dom.html");
    // The image that never answers keeps the page loading until the harness is done
    try (var silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      write(
          "harness.html",
          "<!DOCTYPE html><meta charset=\"UTF-8\"><body><img id=\"hold\" alt=\"\""
              + " src=\"http://127.0.0.1:"
              + silent.getLocalPort()
              + "/\"><script>var NOT_HELD = "
              + NOT_HELD
              + ";\n"
              + Files.readString(TestRecordings.resource("overview-page/harness.js"))
              + "</script></body>");
      var process =
          new ProcessBuilder(
                  RunPageBrowserTest.chrome(),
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
                  tmp.toUri() + "harness.html")
              .redirectOutput(dom.toFile())
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      if (!process.waitFor(90, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        throw new AssertionError("Chrome did not finish in 90 s");
      }
    }
    var result =
        Pattern.compile("(?s)<pre id=\"overview-page-result\">(.*?)</pre>")
            .matcher(Files.readString(dom));
    assertThat(result.find()).as("Chrome dumped a result").isTrue();
    seen =
        TestJson.object(
            result
                .group(1)
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&amp;", "&"));
    assertThat(seen.get("error")).as("harness error").isNull();
  }

  private static void write(String name, String text) throws Exception {
    Files.writeString(tmp.resolve(name), text);
  }

  private static Map<String, Object> at(String... path) {
    var value = seen;
    for (var key : path) {
      assertThat(value).containsKey(key);
      value = TestJson.object(value.get(key));
    }
    return value;
  }

  // ── opening a run and coming back ──────────────────────────────────────────

  /**
   * A run opened from {@code how} with the link {@code link}.
   *
   * @param list what the bar calls the list.
   * @param next the run after it there, at {@code place}.
   */
  private static void assertVisit(
      String how, String link, String list, String place, String next, String nextPlace) {
    String bar = "‹ All 50 runs bad: " + list + " Run ";
    assertThat(at(how, "opened"))
        .as(how)
        .containsEntry("shown", link)
        .containsEntry("bar", bar + place + " Previous run Next run")
        .containsEntry("focus", "headline " + link);
    assertThat((Long) at(how).get("barTop")).as("top of the bar").isBetween(0L, 32L);
    assertThat(at(how, "next"))
        .as("%s, next", how)
        .containsEntry("shown", next)
        .containsEntry("hash", "#" + next)
        .containsEntry("bar", bar + nextPlace + " Previous run Next run")
        .containsEntry("focus", "Next run");
    var before = at(how, "before");
    assertThat(at(how, "back"))
        .as("%s, back", how)
        .containsEntry("shown", "overview")
        .containsEntry("bar", "")
        .containsEntry("focus", "#" + link)
        .containsEntry("top", before.get("top"))
        .containsEntry("open", before.get("open"));
    for (var later : List.of("forward", "reloaded")) {
      assertThat(at(how, later))
          .as("%s, %s", how, later)
          .containsEntry("shown", next)
          .containsEntry("bar", at(how, "next").get("bar"));
    }
    assertThat(at(how, "all"))
        .as("%s, all runs", how)
        .containsEntry("shown", "overview")
        .containsEntry("hash", "")
        .containsEntry("focus", "#" + link);
  }

  @Test
  void theOverviewIsShownFirst() {
    assertThat(at("start"))
        .containsEntry("shown", "overview")
        .containsEntry("bar", "")
        .containsEntry("focus", "none")
        .containsEntry("open", 0L);
  }

  @Test
  void aRunOpenedFromAFinding() {
    assertVisit("finding", "run-15", "failed at run:1", "15 of 20", "run-16", "16 of 20");
    assertThat((Long) at("finding", "before").get("top")).isPositive();
  }

  @Test
  void aRunOpenedFromABar() {
    assertVisit(
        "bar", "run-1", "took 20ms or more and under 20.50ms", "1 of 20", "run-2", "2 of 20");
  }

  @Test
  void aRunOpenedFromAllRuns() {
    assertVisit("allRuns", "run-1", "all runs", "1 of 20", "run-2", "2 of 20");
  }

  @Test
  void aRunOpenedByItsAddressIsInAllRunsOfItsKind() {
    assertThat(at("byAddress"))
        .containsEntry("shown", "run-1")
        .containsEntry("bar", "‹ All 50 runs bad: all runs Run 1 of 20 Previous run Next run")
        .containsEntry("off", "Previous run");
    assertThat(at("beforeFirst")).isEqualTo(at("byAddress"));
    assertThat(at("allByAddress"))
        .containsEntry("shown", "overview")
        .containsEntry("hash", "#overview")
        .containsEntry("top", 0L);
  }

  @Test
  void theAddressSaysWhatIsShown() {
    assertThat(at("addresses"))
        .containsOnly(
            entry("", "overview"),
            entry("#overview", "overview in view"),
            entry("#kind-2", "overview in view"),
            entry("#repeated-scopes", "overview in view"),
            entry("#run-3", "run-3 in view"),
            entry("#scope-1", "run-2 in view"),
            entry("#run-999", "overview"),
            entry("#scope-999", "overview"),
            entry("#nothing", "overview"),
            entry("#%zz", "overview"));
    assertThat(at("insideRun")).containsEntry("shown", "run-2").containsEntry("hash", "#scope-1");
  }

  @Test
  void aRunThatIsNotHeldIsSkippedAndSaid() {
    assertThat(at("notHeld")).containsEntry("shown", "overview");
    assertThat(at("condensed"))
        .containsEntry("shown", "run-301")
        .containsEntry(
            "bar",
            "‹ All 400 runs Good: all runs Run 1 of 100, 300 more not in this page Previous run"
                + " Next run");
  }

  @Test
  void aRunHasItsStepsAndRowsAndAPlayerOnlyOnceShown() {
    assertThat(seen)
        .containsEntry("players", 1L)
        .containsEntry("step", "Step 1 of 3")
        .containsEntry("row", "tr 1");
  }

  // ── the search ─────────────────────────────────────────────────────────────

  private static void assertFound(String text, int rows, String kinds, int runs, int open) {
    assertThat(at("search", text))
        .as(text)
        .containsEntry("rows", (long) rows)
        .containsEntry("kinds", kinds)
        .containsEntry("runs", (long) runs)
        .containsEntry("open", (long) open)
        .containsEntry("status", rows == 0 ? "No kind or run has that name." : "");
  }

  @Test
  void theSearchFindsKindsAndRuns() {
    assertFound("", 2, "bad,good", 0, 0);
    assertFound("BAD", 1, "bad", 0, 0);
    assertFound("good-33", 1, "good", 1, 1);
    assertFound("zzz", 0, "", 0, 0);
    assertFound("good", 1, "good", 0, 0);
    assertFound("  ", 2, "bad,good", 0, 0);
    // In the condensed page, whose list ends with "and 200 more, not in this page"
    assertFound("gOOD-333", 1, "Good", 1, 1);
  }

  @Test
  void theSearchAndTheBarTellAScreenReaderWhatChanged() {
    assertThat(seen).containsEntry("polite", 2L);
  }

  // ── without the script, by keyboard, in both widths and themes, on paper ───

  @Test
  void withoutTheScriptRunsOpenAndClose() {
    assertThat(at("plain")).containsEntry("shown", "overview");
    assertThat(seen).containsEntry("plainControls", 0L);
    assertThat(at("plainRun"))
        .containsEntry("shown", "run-1")
        .containsEntry("bar", "‹ All 50 runs");
    assertThat(at("plainBack")).containsEntry("shown", "overview");
  }

  @Test
  void theTabKeyGoesFromTopToBottom() {
    // The field, the table, then of each kind the bars, the shape, the runs and the blocks
    assertThat(TestJson.list(seen.get("tabs")))
        .containsExactly(
            "input", "a", "bar", "div", "run", "summary", "bar", "div", "run", "summary", "button");
  }

  @Test
  void nothingScrollsSidewaysAndAllTextIsReadable() {
    assertThat(at("layout")).hasSize(16);
    assertThat(at("layout"))
        .allSatisfy((where, how) -> assertThat(how).as(where).isEqualTo("fits"));
  }

  @Test
  void whatIsShownIsPrinted() {
    assertThat(at("printed")).containsOnly(entry("", "overview"), entry("#run-2", "run-2"));
  }
}
