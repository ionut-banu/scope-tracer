package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.LOAD;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.PAY;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.durations;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.ok;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.scope;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.task;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The report's repeated-scopes section (#67), rendered by {@link HtmlRenderer#render}. */
class HtmlRendererRepeatedScopesTest {

  private static final String OPEN = "<section id=\"repeated-scopes\">";

  /** The section, from its opening tag to its closing one; fails when there is none. */
  private static String section(String html) {
    int start = html.indexOf(OPEN);
    assertThat(start).as("repeated-scopes section").isNotNegative();
    return html.substring(start, html.indexOf("</section>", start) + "</section>".length());
  }

  private static int count(String text, String sub) {
    int n = 0;
    for (int at = text.indexOf(sub); at >= 0; at = text.indexOf(sub, at + sub.length())) n++;
    return n;
  }

  // ── absence ────────────────────────────────────────────────────────────────

  @Test
  void theCommittedRecordingsHaveNoSectionAndNoItsCss() throws Exception {
    for (var name :
        List.of(
            "v0.1.0-nested-failed-cancelled",
            "v0.2.0-nested-and-failed",
            "v0.6.0-contract",
            "v0.7.0-cancelled")) {
      var model = JfrParser.parse(TestRecordings.resource("recordings/" + name + ".jfr"));
      assertThat(model.scopes()).as(name).isNotEmpty();
      assertThat(RepeatedScopeStats.of(model)).as(name).isEmpty();

      var html = ClassicReport.render(model);

      assertThat(html).as(name).doesNotContain("repeated-").doesNotContain("Repeated scopes");
    }
  }

  @Test
  void aModelWithNoRepeatedKeyHasNoSectionAndNoCss() {
    var html =
        ClassicReport.render(
            new TraceModel(
                List.of(
                    scope(1, "a-1", 0, 10, ok(1, "t", LOAD, 0, 5)),
                    scope(2, "b-1", 20, 30, ok(1, "t", LOAD, 20, 25)))));

    assertThat(html).doesNotContain(OPEN).doesNotContain(RepeatedScopesSection.STYLESHEET);
    assertThat(html).doesNotContain("repeated-");
  }

  @Test
  void theCssIsInTheStylesheetOnlyWithTheSection() {
    var html = ClassicReport.render(durations("order-ORD", 10, 20));
    var style = html.substring(html.indexOf("<style>"), html.indexOf("</style>"));

    assertThat(style).contains(RepeatedScopesSection.STYLESHEET);
    assertThat(count(html, RepeatedScopesSection.STYLESHEET)).isEqualTo(1);
  }

  /** The ten-column table scrolls in its own box, so a narrow window keeps the page's width. */
  @Test
  void theTaskTableScrollsInsideItsOwnContainer() {
    var html = ClassicReport.render(RepeatedScopeStatsTest.criticalModel());
    var style = html.substring(html.indexOf("<style>"), html.indexOf("</style>"));
    var s = section(html);

    assertThat(style).contains(".repeated-scroll { overflow-x: auto;");
    assertThat(count(s, "<div class=\"repeated-scroll\">\n<table class=\"repeated-tasks\">"))
        .isEqualTo(count(s, "<table"))
        .isEqualTo(1);
    assertThat(s).contains("</table>\n</div>\n</div>\n");
  }

  // ── embedded JSON (#263) ───────────────────────────────────────────────────

  /** The {@code trace-data} script, from its opening tag to its closing one. */
  private static String traceData(String html) {
    int start = html.indexOf("<script type=\"application/json\" id=\"trace-data\">");
    assertThat(start).as("trace-data script").isNotNegative();
    return html.substring(start, html.indexOf("</script>", start));
  }

  /**
   * The embedded JSON is {@code TraceModelJson}'s, so it carries {@code repeatedScopes}: the groups
   * when there are any, {@code []} when there are none.
   */
  @Test
  void theEmbeddedTraceDataCarriesTheRepeatedScopes() {
    var withGroup = durations("order-ORD", 10, 20, 30, 40, 50);
    var withoutGroup =
        new TraceModel(
            List.of(
                scope(1, "a-1", 0, 10, ok(1, "t", LOAD, 0, 5)),
                scope(2, "b-1", 20, 30, ok(1, "t", LOAD, 20, 25))));

    assertThat(traceData(ClassicReport.render(withGroup)))
        .contains("\"repeatedScopes\":[{\"key\":\"order-ORD\"")
        .endsWith(TraceModelJson.toJson(withGroup));
    assertThat(traceData(ClassicReport.render(withoutGroup)))
        .contains("\"repeatedScopes\":[]")
        .endsWith(TraceModelJson.toJson(withoutGroup));
  }

  // ── numbers ────────────────────────────────────────────────────────────────

  @Test
  void fiveInstancesShowCountP50P95AndMaxAndNoP99() {
    var s = section(ClassicReport.render(durations("order-ORD", 10, 20, 30, 40, 50)));

    assertThat(count(s, "<h3>")).isEqualTo(1);
    assertThat(s)
        .contains("<h3>order-ORD</h3>")
        .contains("5 instances")
        .contains(
            "duration over 5 closed: p50 30.00ms &nbsp;·&nbsp; p95 50.00ms &nbsp;·&nbsp; p99 —"
                + " &nbsp;·&nbsp; max 50.00ms");
  }

  @Test
  void fourInstancesShowNoP95() {
    var s = section(ClassicReport.render(durations("order-ORD", 10, 20, 30, 40)));

    assertThat(s).contains("p50 25.00ms &nbsp;·&nbsp; p95 — &nbsp;·&nbsp; p99 —");
  }

  @Test
  void hundredInstancesShowTheMeanMedianAndP99() {
    var ms = new int[100];
    for (int i = 0; i < 100; i++) ms[i] = i + 1;

    var s = section(ClassicReport.render(durations("req", ms)));

    assertThat(s)
        .contains(
            "p50 50.50ms &nbsp;·&nbsp; p95 95.00ms &nbsp;·&nbsp; p99 99.00ms &nbsp;·&nbsp; max"
                + " 100.00ms");
  }

  @Test
  void theGroupLineShowsRatesWithOneDecimal() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 10; i++) {
      int open = i * 1000;
      TaskRecord t =
          switch (i) {
            case 0, 1 ->
                task(1, "a", LOAD, open, open + 5, new TaskOutcome.Failed("E", null, null));
            case 2 -> task(1, "a", LOAD, open, open + 5, new TaskOutcome.Cancelled());
            case 3 -> task(1, "a", LOAD, open, null, null);
            default -> ok(1, "a", LOAD, open, open + 5);
          };
      scopes.add(scope(i + 1, "s", open, i == 3 ? null : open + 10, t));
    }

    var s = section(ClassicReport.render(new TraceModel(scopes)));

    assertThat(s)
        .contains(
            "10 instances &nbsp;·&nbsp; success 6 &nbsp;·&nbsp; failed 2 (20.0%) &nbsp;·&nbsp;"
                + " cancelled 1 (10.0%) &nbsp;·&nbsp; incomplete 1")
        .contains("duration over 9 closed");
  }

  @Test
  void theTaskRowShowsCountsPercentilesAndShare() {
    var s = section(ClassicReport.render(RepeatedScopeStatsTest.criticalModel()));

    assertThat(s).contains("4 of 5 instances have a critical path");
    assertThat(s)
        .contains(
            "<tr><td class=\"repeated-task\">A</td><td class=\"num\">5</td><td"
                + " class=\"num\">0</td><td class=\"num\">0</td><td class=\"num\">0</td><td"
                + " class=\"num\">9.00ms</td><td class=\"num\">9.00ms</td><td class=\"num\">—</td><td"
                + " class=\"num\">9.00ms</td><td class=\"num\">3 of 4 (75.0%)</td></tr>")
        .contains(
            "<tr><td class=\"repeated-task\">B</td><td class=\"num\">5</td><td"
                + " class=\"num\">1</td><td class=\"num\">0</td><td class=\"num\">0</td><td"
                + " class=\"num\">5.00ms</td><td class=\"num\">—</td><td class=\"num\">—</td><td"
                + " class=\"num\">9.00ms</td><td class=\"num\">1 of 4 (25.0%)</td></tr>");
  }

  @Test
  void withNoCriticalPathTheShareIsADashAndTheLineSaysZero() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "s", 0, 10, task(1, "A", LOAD, 0, 5, new TaskOutcome.Cancelled())),
                scope(2, "s", 20, 30, task(1, "A", LOAD, 20, 25, new TaskOutcome.Cancelled())),
                scope(3, "s", 40, 50, task(1, "A", LOAD, 40, 45, new TaskOutcome.Cancelled()))));

    var s = section(ClassicReport.render(model));

    assertThat(s).contains("0 of 3 instances have a critical path");
    assertThat(s).endsWith("<td class=\"num\">—</td></tr>\n</table>\n</div>\n</div>\n</section>");
    assertThat(s).doesNotContain(" of 0");
  }

  @Test
  void percentagesAlwaysHaveOneDecimal() {
    assertThat(RepeatedScopesSection.percent(0, 3)).isEqualTo("0.0%");
    assertThat(RepeatedScopesSection.percent(1, 3)).isEqualTo("33.3%");
    assertThat(RepeatedScopesSection.percent(2, 3)).isEqualTo("66.7%");
    assertThat(RepeatedScopesSection.percent(3, 3)).isEqualTo("100.0%");
  }

  // ── the critical task is the outlined one ──────────────────────────────────

  private static final Pattern CRITICAL_ROW =
      Pattern.compile(
          "<tr data-scope-id=\"(\\d+)\" data-task-id=\"(\\d+)\">[^\\n]*← critical path");

  /**
   * Five instances, one with two tasks ending at the same instant: for each, the task the section
   * counts is the one whose row in the instance's own section says {@code ← critical path}.
   */
  @Test
  void theTaskCountedCriticalIsTheTaskOutlinedInItsSection() {
    var scopes = new ArrayList<ScopeRecord>();
    int[][] ends = {{9, 5, 3}, {4, 8, 3}, {7, 7, 2}, {1, 2, 9}, {6, 6, 6}};
    for (int i = 0; i < 5; i++) {
      int open = i * 1000;
      scopes.add(
          scope(
              i + 1,
              "s-" + i,
              open,
              open + 10,
              ok(1, "A", LOAD, open, open + ends[i][0]),
              ok(2, "B", PAY, open, open + ends[i][1]),
              ok(3, "C", new CallSite("com.acme.C", "c", 3), open, open + ends[i][2])));
    }
    var model = new TraceModel(scopes);
    var html = ClassicReport.render(model);

    var outlined = new HashMap<Long, Long>();
    var m = CRITICAL_ROW.matcher(html);
    while (m.find()) outlined.put(Long.parseLong(m.group(1)), Long.parseLong(m.group(2)));
    assertThat(outlined).hasSize(5);

    var expected = new HashMap<String, Integer>();
    for (var scope : scopes) {
      long id = HtmlRenderer.criticalTaskId(scope);
      assertThat(id).isEqualTo(outlined.get(scope.scopeId()));
      var task = scope.tasks().stream().filter(t -> t.taskId() == id).findFirst().orElseThrow();
      expected.merge(task.taskName(), 1, Integer::sum);
    }
    var group = RepeatedScopeStatsTest.only(model);
    for (var row : group.tasks()) {
      assertThat(row.critical()).as(row.label()).isEqualTo(expected.getOrDefault(row.label(), 0));
    }
  }

  // ── what the section says and does not say ─────────────────────────────────

  @Test
  void theSampleSentenceIsTheSameForEveryRecording() {
    var a = section(ClassicReport.render(durations("x", 1, 2)));
    var b = section(ClassicReport.render(RepeatedScopeStatsTest.criticalModel()));
    var note = "<p class=\"repeated-note\">" + RepeatedScopesSection.NOTE + "</p>";

    assertThat(a).contains(note).contains("sample.rate");
    assertThat(b).contains(note);
  }

  @Test
  void theSectionDoesNotRepeatTheRecordingNotice() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "s", 0, null, task(1, "A", LOAD, 0, null, null)),
                scope(2, "s", 100, null, task(1, "A", LOAD, 100, null, null))));

    var html = ClassicReport.render(model);
    var s = section(html);

    assertThat(count(html, "recording-notice")).isEqualTo(1);
    assertThat(s).doesNotContain("recording-notice").doesNotContain("missing");
    assertThat(s).contains("duration over 0 closed: p50 —").contains("incomplete 2");
  }

  // ── placement and shape ────────────────────────────────────────────────────

  @Test
  void theSectionIsAfterTheRecordingTimelineAndBeforeTheFirstScope() {
    var html = ClassicReport.render(durations("order-ORD", 10, 20, 30));

    int overview = html.indexOf("recording timeline");
    int overviewEnd = html.indexOf("</svg>", overview);
    int section = html.indexOf(OPEN);
    int firstScope = html.indexOf("<section id=\"scope-0\"");

    assertThat(overviewEnd).isPositive().isLessThan(section);
    assertThat(section).isLessThan(firstScope);
  }

  @Test
  void theSectionCarriesNoDataAttributesNoSvgAndNoScopeGroup() {
    var model = RepeatedScopeStatsTest.criticalModel();
    var html = ClassicReport.render(model);
    var s = section(html);

    assertThat(s)
        .doesNotContain("data-scope")
        .doesNotContain("data-task-id")
        .doesNotContain("data-outcome")
        .doesNotContain("scope-group")
        .doesNotContain("<details")
        .doesNotContain("<svg")
        .doesNotContain("fill=\"");
    int tasks = model.scopes().stream().mapToInt(x -> x.tasks().size()).sum();
    assertThat(count(html, "data-scope-id=")).isEqualTo(2 * tasks);
  }

  /** The gallery's report reader takes every section with a bare {@code <h2>} for a scope. */
  @Test
  void theGalleryReaderDoesNotTakeTheSectionForAScopeOrItsRowsForTasks() {
    var s = section(ClassicReport.render(RepeatedScopeStatsTest.criticalModel()));

    assertThat(Pattern.compile("<section[^>]*>\\s*<h2>").matcher(s).find()).isFalse();
    assertThat(Pattern.compile("<tr[^>]*><td>").matcher(s).find()).isFalse();
    assertThat(s).doesNotContain("critical-path-note").doesNotContain("<table>");
  }

  @Test
  void theSummaryLineAndGroupSummaryAreUnchanged() {
    var html = ClassicReport.render(durations("order-ORD", 10, 20, 30, 40, 50));

    assertThat(html)
        .contains(
            "5 scope(s) &nbsp;|&nbsp; <span class=\"count-success\">5 success</span> &nbsp;|&nbsp;"
                + " median: 30.00ms &nbsp;|&nbsp; p95: 50.00ms")
        .contains("(5 scopes &nbsp;·&nbsp; 5/5 success · median 30.00ms)");
  }

  @Test
  void namesAreEscaped() {
    var site = new CallSite("com.<evil>&\"Co", "run", 1);
    var model =
        new TraceModel(
            List.of(
                scope(
                    1,
                    "<script>alert(1)</script>&\"",
                    0,
                    10,
                    ok(1, "<script>x</script>", LOAD, 0, 5),
                    ok(2, null, site, 0, 6)),
                scope(
                    2,
                    "<script>alert(1)</script>&\"",
                    20,
                    30,
                    ok(1, "<script>x</script>", LOAD, 20, 25),
                    ok(2, null, site, 20, 26))));

    var s = section(ClassicReport.render(model));

    assertThat(s).doesNotContain("<script").doesNotContain("<evil>");
    assertThat(s)
        .contains("<h3>&lt;script&gt;alert(1)&lt;/script&gt;&amp;&quot;</h3>")
        .contains(">&lt;script&gt;x&lt;/script&gt;</td>")
        .contains(">&lt;evil&gt;&amp;&quot;Co#run:1</td>");
  }

  // ── determinism and size ───────────────────────────────────────────────────

  private static final Pattern DURATION = Pattern.compile("\\d+(?:\\.\\d+)?(?:µs|ms|ns|s)\\b");
  private static final Pattern DIGITS = Pattern.compile("\\d+");

  /** As GalleryMain --check compares: durations, then digits, dropped. */
  private static String skeleton(String text) {
    return DIGITS.matcher(DURATION.matcher(text).replaceAll("T")).replaceAll("#");
  }

  private static TraceModel timed(int seed) {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 6; i++) {
      int open = i * 10_000;
      int a = 1 + (i * 7 + seed * 13) % 900;
      int b = 1 + (i * 11 + seed * 5) % 900;
      scopes.add(
          scope(
              i + 1,
              "order-" + i,
              open,
              open + 1000 + seed * (i + 1),
              ok(1, "a", LOAD, open, open + a),
              ok(2, "b", PAY, open, open + b)));
    }
    return new TraceModel(scopes);
  }

  @Test
  void identicalStructureWithOtherTimingsGivesTheSameSkeleton() {
    var first = section(ClassicReport.render(timed(1)));
    var second = section(ClassicReport.render(timed(42)));

    assertThat(first).isNotEqualTo(second);
    assertThat(skeleton(first)).isEqualTo(skeleton(second));
  }

  @Test
  void theSectionHasAsManyRowsForTenThousandInstancesAsForTen() {
    var small = section(ClassicReport.render(RepeatedScopeStatsTest.manyInstances(10)));
    var large = section(ClassicReport.render(RepeatedScopeStatsTest.manyInstances(10_000)));

    assertThat(count(large, "<tr>")).isEqualTo(count(small, "<tr>")).isEqualTo(4);
  }

  @Test
  void aSimpleNestedModelShowsBothGroups() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= 2; i++) {
      int open = i * 1000;
      scopes.add(scope(i, "request-" + i, open, open + 100, ok(1, "h", LOAD, open, open + 90)));
      scopes.add(
          RepeatedScopeStatsTest.child(
              10 + i,
              "fetch",
              open + 1,
              open + 50,
              new ScopeRecord.ParentRef(i, "request-" + i, 1),
              ok(1, "f", PAY, open + 1, open + 40)));
    }

    var s = section(ClassicReport.render(new TraceModel(scopes)));

    assertThat(s).contains("<h3>request</h3>").contains("<h3>request › fetch</h3>");
    assertThat(s.indexOf("<h3>request</h3>")).isLessThan(s.indexOf("<h3>request › fetch</h3>"));
  }

  // ── a scope with no ScopeClosed has no critical path (#269) ────────────────

  @Test
  void aScopeWithNoCloseHasNoCriticalTaskAndTheReportOutlinesNothing() {
    var noClose = scope(1, "orphan", 0, null, ok(1, "a", LOAD, 1, 5), ok(2, "b", PAY, 1, 9));
    var closed = scope(2, "orphan", 20, 40, ok(3, "a", LOAD, 21, 25), ok(4, "b", PAY, 21, 29));

    assertThat(HtmlRenderer.criticalTaskId(noClose)).isEqualTo(-1L);
    assertThat(HtmlRenderer.criticalTaskId(closed)).isEqualTo(4L);

    var html = ClassicReport.render(new TraceModel(List.of(noClose, closed)));
    var outlined = new HashMap<Long, Long>();
    var m = CRITICAL_ROW.matcher(html);
    while (m.find()) outlined.put(Long.parseLong(m.group(1)), Long.parseLong(m.group(2)));
    assertThat(outlined).containsOnlyKeys(2L).containsEntry(2L, 4L);
    // the stats denominator and the outlines agree: one instance with a critical path
    assertThat(RepeatedScopeStats.of(new TraceModel(List.of(noClose, closed))))
        .singleElement()
        .satisfies(g -> assertThat(g.withCriticalPath()).isEqualTo(1));
  }

  @Test
  void aSingleScopeWithNoCloseIsNotOutlinedInTheDetailView() {
    var html =
        ClassicReport.render(
            new TraceModel(List.of(scope(1, "solo", 0, null, ok(1, "a", LOAD, 1, 5)))));
    assertThat(html).doesNotContain("← critical path");
  }
}
