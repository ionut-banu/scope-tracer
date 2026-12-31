package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.FindingTest.ANY;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.AWAIT_ALL;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.JOINER;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.cancelled;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.failed;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.ok;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.running;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.s;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.count;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The page of the overview (#432): what is in it, in what order, and which runs it names and links
 * to. What it does in a browser is in {@link OverviewPageBrowserTest}.
 */
class OverviewPageTest {

  private static final Duration SLOW = SlowCancel.DEFAULT_THRESHOLD;
  private static final Pattern ID = Pattern.compile("\\sid=\"([^\"]*)\"");
  private static final Pattern HREF = Pattern.compile("\\shref=\"#([^\"]*)\"");

  // ── models, also those of the browser test ─────────────────────────────────

  static String render(int maxScopes, List<ScopeRecord> scopes) {
    return render(maxScopes, new TraceModel(scopes));
  }

  private static String render(int maxScopes, TraceModel model) {
    return OverviewPage.render(model, Run.of(model), SLOW, maxScopes).html();
  }

  private static String render(ScopeRecord... scopes) {
    return render(Integer.MAX_VALUE, List.of(scopes));
  }

  @SafeVarargs
  static List<ScopeRecord> all(Stream<ScopeRecord>... scopes) {
    return Stream.of(scopes).flatMap(s -> s).toList();
  }

  /** Runs that succeeded, the later the longer. */
  static Stream<ScopeRecord> good(String name, int from, int to) {
    return IntStream.rangeClosed(from, to)
        .mapToObj(i -> s(i, name + "-" + i).close(10 + i).of(ok(1, 1, 0, 1)));
  }

  static Stream<ScopeRecord> failing(String name, int from, int to) {
    return IntStream.rangeClosed(from, to)
        .mapToObj(i -> s(i, name + "-" + i).close(20).joiner(AWAIT_ALL).of(failed(1, 1, 0, 5)));
  }

  // ── reading the page ───────────────────────────────────────────────────────

  private static String text(String html) {
    return html.replaceAll("(?s)<(svg|script|style).*?</\\1>", " ")
        .replaceAll("</(li|td|th|summary|h[1-4]|p)>", " | ")
        .replaceAll("<[^>]*>", "")
        .replaceAll("\\s+", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&amp;", "&")
        .strip();
  }

  /** The one match of {@code regex}, its first group. */
  private static String one(String html, String regex) {
    var m = Pattern.compile(regex, Pattern.DOTALL).matcher(html);
    assertThat(m.find()).as(regex).isTrue();
    String found = m.group(1);
    assertThat(m.find()).as("a second " + regex).isFalse();
    return found;
  }

  private static List<String> each(String html, Pattern pattern) {
    return pattern.matcher(html).results().map(r -> r.group(1)).toList();
  }

  private static List<String> each(String html, String regex) {
    return each(html, Pattern.compile(regex, Pattern.DOTALL));
  }

  private static String section(String html, int kind) {
    return one(html, "(<section class=\"kind-section\" id=\"kind-" + kind + "\".*?</section>)");
  }

  private static String overview(String html) {
    return html.substring(
        html.indexOf("<div id=\"overview\">"), html.indexOf("class=\"open-run\""));
  }

  private static List<String> cells(String html, int row) {
    var rows = each(one(html, "<table class=\"kinds\">(.*?)</table>"), "<tr>(.*?)</tr>");
    return each(rows.get(row), "<t[hd][^>]*>(.*?)</t[hd]>").stream()
        .map(OverviewPageTest::text)
        .toList();
  }

  private static void inOrder(String html, String... parts) {
    int at = 0;
    for (var part : parts) {
      int next = html.indexOf(part, at);
      assertThat(next).as("%s, after what is before it", part).isGreaterThanOrEqualTo(at);
      at = next + part.length();
    }
  }

  /** What holds for every page. */
  private static void check(String html) {
    var ids = each(html, ID);
    assertThat(ids).doesNotHaveDuplicates();
    assertThat(new HashSet<>(ids)).as("targets").containsAll(each(html, HREF));
    var overview = overview(html);
    assertThat(overview).doesNotContain("data-scope-id").doesNotContain("data-task-id");
    assertThat(text(overview)).doesNotContain("null").doesNotContain("..").doesNotContain("| . ");
    // One script, and the policy lets only it run
    var script = one(html, "<script>(.*?)</script>");
    assertThat(html.indexOf("Content-Security-Policy")).isLessThan(html.indexOf("<style>"));
    assertThat(html).contains("script-src 'sha256-" + sha256(script) + "'");
    assertThat(each(html, "\\ssrc=\"([^\"]*)\"")).isEmpty();
  }

  private static String sha256(String text) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      return Base64.getEncoder()
          .encodeToString(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  // ── the order ──────────────────────────────────────────────────────────────

  @Test
  void thePartsAreInOrder() {
    var html = render(Integer.MAX_VALUE, all(good("calm", 1, 30), failing("bad", 31, 50)));

    check(html);
    inOrder(
        html,
        "id=\"cause-opens\"",
        "id=\"clock-hatch\"",
        "<main>",
        "<h1>50 runs of 2 kinds over 40.00ms</h1>",
        "<p class=\"lede\">Worth a look: ",
        "Find a kind or run",
        "<table class=\"kinds\">",
        "id=\"kind-1\"",
        "id=\"kind-2\"",
        "Export JSON",
        "All 50 runs",
        "<article class=\"run\" id=\"run-1\"",
        "<article class=\"run\" id=\"run-50\"",
        "</main>",
        "id=\"trace-data\"",
        "<script>");
    inOrder(
        section(html, 1),
        "<h2><b class=\"kind\">bad</b></h2>",
        "20 runs: all failed.",
        "class=\"kind-times\"",
        "class=\"kind-shape\"",
        "<h3>What sets the time?</h3>",
        "<h3>Did cancelling work?</h3>",
        "<h3>Runs that went differently</h3>",
        "<summary>All runs</summary>",
        "<summary>Exact numbers</summary>");
    assertThat(count(html, "<defs>")).isEqualTo(2);
    assertThat(html).contains("<title>scope-tracer report</title>").doesNotContain("<details open");
    assertThat(html).doesNotContain("scope-tracer report</h1>").doesNotContain("condensed-notice");
  }

  @Test
  void theRecordingNoticeIsUnderTheLede() {
    var html = render(s(1).close(null).of(running(1, 1, 0)), s(2).of(ok(1, 1, 0, 5)));
    check(html);
    inOrder(html, "class=\"lede\"", "id=\"recording-notice\"", "id=\"find\"", "class=\"kinds\"");
    assertThat(section(html, 1)).contains(">#1, no recorded end</a>");
  }

  @Test
  void aCalmKindHasNoFindings() {
    var html = render(s(1).of(ok(1, 1, 0, 5)), s(2).of(ok(1, 1, 0, 5)));
    assertThat(html).doesNotContain("Runs that went differently");
  }

  /** The very article of the run view, but for which run that shows first. */
  @Test
  void aRunIsWrittenAsInTheRunView() {
    var scopes = new ArrayList<>(RunPageTest.failingRun(1, "order", 0));
    scopes.addAll(RunPageTest.failingRun(4, "order", 1000));
    var articles = Pattern.compile("(<article.*?</article>)", Pattern.DOTALL);
    var expected = each(RunPageTest.render(new TraceModel(scopes)), articles);

    var html = render(Integer.MAX_VALUE, scopes);

    assertThat(each(html, articles))
        .hasSize(2)
        .isEqualTo(expected.stream().map(a -> a.replace("\" data-first>", "\">")).toList());
    assertThat(html).contains("id=\"scope-0\"").contains("id=\"scope-1\"");
  }

  // ── the table ──────────────────────────────────────────────────────────────

  @Test
  void theTableSaysWhatIsUsualAndWhatStandsOut() {
    var html =
        render(Integer.MAX_VALUE, all(failing("bad", 1, 1), good("n", 2, 21), good("m", 22, 40)));

    assertThat(cells(html, 0))
        .containsExactly("Kind of run", "Runs", "Usually", "95% took at most", "What stands out");
    assertThat(cells(html, 1)).containsExactly("bad", "1", "took 20.00ms", "—", "1 failed");
    assertThat(cells(html, 2)).containsExactly("n", "20", "21.50ms", "30.00ms", "nothing unusual");
    assertThat(cells(html, 3)).containsExactly("m", "19", "41.00ms", "—", "nothing unusual");
    assertThat(html)
        .contains("<a href=\"#kind-1\"><b class=\"kind\">bad</b></a>")
        .contains("<span class=\"f-fail\">1 failed</span>")
        .contains("<span class=\"f-ok\">nothing unusual</span>");
  }

  @Test
  void aKindWithNoRecordedEndHasNoTimes() {
    var html = render(s(1).close(null).of());
    assertThat(cells(html, 1)).containsExactly("a", "1", "—", "—", "1 unfinished");
  }

  @Test
  void cancelledOnPurposeIsNothingUnusual() {
    var html =
        render(
            IntStream.rangeClosed(1, 5)
                .mapToObj(
                    i ->
                        s(i).joiner(ANY)
                            .cancel(5, JOINER)
                            .of(ok(1, 1, 0, 5), cancelled(2, 2, 0, 6)))
                .toArray(ScopeRecord[]::new));
    assertThat(cells(html, 1)).endsWith("nothing unusual");
  }

  // ── the lists of runs ──────────────────────────────────────────────────────

  @Test
  void aListShowsFourteenRunsAndHasTheRestClosed() {
    var fourteen = section(render(Integer.MAX_VALUE, all(failing("a", 1, 14))), 1);
    assertThat(fourteen).doesNotContain(" more</summary>");

    var fifteen = section(render(Integer.MAX_VALUE, all(failing("a", 1, 15))), 1);
    var finding = one(fifteen, "<li class=\"finding (.*?)</details>");
    inOrder(
        finding,
        ">#14, 20.00ms</a>",
        "<details class=\"more\"><summary>1 more</summary>",
        ">#15, 20.00ms<");
    assertThat(finding).contains("<a href=\"#run-1\" title=\"a-1\">#1, 20.00ms</a>");
  }

  @Test
  void aFindingSaysWhatItIsAndWhatItsListIsCalled() {
    var html = render(Integer.MAX_VALUE, all(failing("a", 1, 3)));
    assertThat(html)
        .contains("<li class=\"finding f-fail\" data-list=\"failed at run:1\" data-more=\"0\">")
        .contains("data-list=\"all runs\" data-more=\"0\"");
    assertThat(text(section(html, 1))).contains("3 runs failed the same way: ");
  }

  @Test
  void allRunsAreInOrderAndSayHowTheyEnded() {
    var html =
        render(
            s(1, "x-1").close(9).of(ok(1, 1, 0, 5)),
            s(2, "x-2").joiner(AWAIT_ALL).close(8).of(failed(1, 1, 0, 5)),
            s(3, "x-3").close(null).of());
    var list = one(section(html, 1), "<summary>All runs</summary>\n(.*?)</details>");
    assertThat(text(list))
        .isEqualTo("#1, 9.00ms | #2, 8.00ms, failed | #3, no recorded end, unfinished |");
    assertThat(list).startsWith("<ul class=\"runs\" role=\"list\">");
  }

  @Test
  void aRunWithoutANameSaysSo() {
    var html = render(s(1, "").of(), s(2, " ").of());
    assertThat(html).contains("title=\"(unnamed)\">#1, ");
    assertThat(cells(html, 1).get(0)).isEqualTo("(unnamed)");
    check(html);
  }

  // ── exact numbers ──────────────────────────────────────────────────────────

  @Test
  void onlyTheFirstExactNumbersHaveTheId() {
    var html =
        render(Integer.MAX_VALUE, all(good("one", 1, 1), good("two", 2, 4), good("three", 5, 9)));

    check(html);
    assertThat(count(html, " id=\"repeated-scopes\"")).isEqualTo(1);
    assertThat(section(html, 1)).contains("<section id=\"repeated-scopes\">");
    assertThat(section(html, 2)).contains("<summary>Exact numbers</summary>\n<section>");
    assertThat(section(html, 3)).doesNotContain("Exact numbers");
    assertThat(html).doesNotContain("Repeated scopes");
  }

  /** The numbers are of the kind's runs, those the page does not hold included. */
  @Test
  void theExactNumbersAreOfAllRuns() {
    var html = render(5, all(good("a", 1, 400)));
    assertThat(section(html, 1)).contains("400 instances");
  }

  // ── many kinds ─────────────────────────────────────────────────────────────

  @Test
  void fromThirtyOneKindsTheCalmOnesAreClosed() {
    for (int calm : new int[] {29, 30}) {
      var scopes = new ArrayList<>(all(failing("bad", 1, 2)));
      for (int i = 0; i < calm; i++)
        scopes.add(s(100 + i, "k" + (char) ('A' + i)).of(ok(1, 1, 0, 1)));
      var html = render(Integer.MAX_VALUE, scopes);
      check(html);
      assertThat(count(html, "<details class=\"calm\">")).isEqualTo(calm == 30 ? 30 : 0);
      assertThat(section(html, 1)).doesNotContain("class=\"calm\"");
      if (calm == 30) {
        inOrder(section(html, 2), "</h2>", "1 run: ", "<details class=\"calm\">", "kind-shape");
      }
    }
  }

  @Test
  void fiveHundredKindsOfOneRun() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 500; i++) {
      String name = "k" + (char) ('A' + i / 26) + (char) ('A' + i % 26);
      scopes.add(s(i + 1, name).of(ok(1, 1, 0, 1)));
    }
    var html = render(Integer.MAX_VALUE, scopes);
    check(html);
    assertThat(count(html, "<section class=\"kind-section\"")).isEqualTo(500);
    assertThat(count(html, "<details class=\"calm\">")).isEqualTo(500);
    assertThat(html).doesNotContain("class=\"kind-times\"").contains("The shape of the one run of");
  }

  // ── above the limit ────────────────────────────────────────────────────────

  @Test
  void atTheLimitEverythingIsThere() {
    for (int limit : new int[] {40, 41, Integer.MAX_VALUE}) {
      var html = render(limit, all(good("a", 1, 40)));
      assertThat(html).contains("id=\"trace-data\"").contains("id=\"export-json\"");
      assertThat(html).doesNotContain("condensed-notice");
    }
  }

  @Test
  void aboveTheLimitWithFewRunsOnlyTheDataIsLeftOut() {
    var html = render(39, all(good("a", 1, 40)));
    check(html);
    assertThat(html).doesNotContain("id=\"trace-data\"").doesNotContain("id=\"export-json\"");
    assertThat(html).doesNotContain("condensed-notice");
    assertThat(count(html, "<article ")).isEqualTo(40);
  }

  @Test
  void aboveTheLimitTheNoticeSaysWhatIsHeld() {
    var html = render(1000, all(failing("bad", 1, 250), good("a", 251, 1200)));

    check(html);
    assertThat(count(html, "<article ")).isEqualTo(300);
    assertThat(text(one(html, "(<div class=\"notice\" id=\"condensed-notice\">.*?</div>)")))
        .isEqualTo(
            "This report is condensed. The recording has 1,200 scopes, more than the limit of"
                + " 1,000, so this page holds 300 of its 1,200 runs: up to 200 of those that"
                + " failed, ignored a cancel, hit a deadline, hid a failure or were not shown"
                + " finishing, then up to 100 others, the slowest of each kind. The counts and times on this"
                + " page are of all 1,200 runs. Run the analyzer on the .jfr with"
                + " --max-scopes=unlimited for every run, or with --format=json for the data. |");
    assertThat(cells(html, 1)).startsWith("bad", "250");
  }

  @Test
  void aRunThatIsNotHeldIsNamedButNotLinkedTo() {
    var html = render(1000, all(failing("bad", 1, 300), good("a", 301, 1250)));

    // 300 failed: 200 of them held as problems, and 50 as the slowest others of their kind
    var finding = one(section(html, 1), "(<li class=\"finding f-fail\".*?</details>)");
    assertThat(finding)
        .contains("data-more=\"50\"")
        .contains("<summary>286 more</summary>")
        .contains("<li><span title=\"bad-300\">#300, 20.00ms</span></li>")
        .doesNotContain("not in this page</li>");
    assertThat(count(finding, "<a href=\"#run-")).isEqualTo(250);

    // 950 good ones, the 50 slowest held: 100 others are named, and the rest counted
    var all = one(section(html, 2), "(<details class=\"all-runs\".*?</details>)");
    assertThat(count(all, "<a href=\"#run-")).isEqualTo(50);
    assertThat(count(all, "<span title=")).isEqualTo(100);
    assertThat(all)
        .contains("#400, ")
        .doesNotContain("#401, ")
        .contains("<li>and 800 more, not in this page</li>")
        .contains("data-more=\"900\"");

    // The bars count all of them
    var bars = one(section(html, 2), "(<figure class=\"kind-times\".*?</figure>)");
    var linked = each(bars, "data-runs=\"([^\"]*)\"");
    assertThat(linked.stream().mapToInt(r -> r.split(" ").length).sum()).isEqualTo(50);
    assertThat(bars).contains("None of them is in this page.");
  }

  @Test
  void tenTimesTheRunsDoNotMakeThePageLarger() {
    var sizes = new ArrayList<Integer>();
    for (int n : new int[] {1000, 10_000}) {
      var html = render(500, all(failing("bad", 1, n / 4), good("a", n / 4 + 1, n)));
      assertThat(count(html, "<article ")).isEqualTo(300);
      sizes.add(html.replaceAll("(?s)<article.*?</article>", "").length());
    }
    assertThat(sizes.get(1) - sizes.get(0)).isLessThan(50_000);
  }

  // ── names ──────────────────────────────────────────────────────────────────

  @Test
  void everyNameIsEscaped() {
    for (var bad : List.of("<b>&\"", "</script>", "<!--", "a\nb", "\uD800")) {
      var scopes =
          IntStream.rangeClosed(1, 25)
              .mapToObj(
                  i ->
                      s(i, bad)
                          .joiner(AWAIT_ALL)
                          .close(i)
                          .of(
                              RepeatedScopeStatsTest.task(
                                  1, bad, null, 0, 5, new TaskOutcome.Failed(bad, bad, bad))))
              .toList();
      for (int limit : new int[] {1, 1000}) {
        var html = render(limit, scopes);
        check(html);
        assertThat(html).doesNotContain("<b>&").doesNotContain("\uD800");
        assertThat(count(html, "</script>")).isEqualTo(limit == 1 ? 1 : 2);
        // The policy's own page has none, and no attribute ends early
        assertThat(html).doesNotContain("<!--").doesNotContain("&\"\"");
      }
    }
  }

  @Test
  void aLongNameIsCutWithTheWholeInTheTitle() {
    String name = "n".repeat(300);
    var html = render(s(1, name).of(), s(2, name).of());
    assertThat(html)
        .contains("<h2><b class=\"kind\" title=\"" + name + "\">" + "n".repeat(59) + "…</b></h2>")
        .contains("data-lists=\"" + "n".repeat(59) + "…: \"")
        .contains("data-name=\"" + name + "\"");
  }

  // ── recordings ─────────────────────────────────────────────────────────────

  @Test
  void everyRecordingGivesAPage() throws Exception {
    try (var files = Files.list(TestRecordings.resource("recordings"))) {
      var recordings = files.filter(f -> f.toString().endsWith(".jfr")).toList();
      assertThat(recordings).hasSizeGreaterThanOrEqualTo(9);
      for (var file : recordings) {
        var model = JfrParser.parse(file);
        for (int limit : new int[] {1, HtmlRenderer.DEFAULT_MAX_SCOPES}) {
          var html = render(limit, model);
          check(html);
          assertThat(count(html, "<article ")).as(file.toString()).isEqualTo(Run.of(model).size());
        }
      }
    }
  }

  @Test
  void theStylesheetUsesOnlyThePalettes() {
    var css = one(render(s(1).of()), "<style>(.*?)</style>");
    var palettes = Matcher.quoteReplacement("");
    var rules = css.replaceAll(":root[^{]*\\{[^}]*}", palettes);
    assertThat(rules).doesNotContainPattern(":\\s*#[0-9a-fA-F]{3,8}\\b");
    var defined = new HashSet<>(each(css, "(--[a-z0-9-]+):"));
    assertThat(defined).containsAll(each(css, "var\\((--[a-z0-9-]+)\\)"));
  }
}
