package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RunPageTest.ok;
import static com.ionutbanu.scopetracer.analyzer.RunPageTest.scope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import com.ionutbanu.scopetracer.core.events.TaskForkedEvent;
import com.ionutbanu.scopetracer.core.events.TaskSucceededEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Which recordings {@link HtmlRenderer} gives the run view, the overview or the small page. */
class HtmlRendererPageChoiceTest {

  private static final Duration SLOW = SlowCancel.DEFAULT_THRESHOLD;
  private static final int DEFAULT = HtmlRenderer.DEFAULT_MAX_SCOPES;
  private static final int UNLIMITED = HtmlRenderer.UNLIMITED;
  private static final String RUN = "<article class=\"run\"";
  private static final String OVERVIEW = "<div id=\"overview\">";
  private static final String CONDENSED = "id=\"condensed-notice\"";
  private static final String TRACE_DATA = "id=\"trace-data\"";
  private static final String NO_RUN = "id=\"no-run-notice\"";

  @TempDir Path dir;

  private static ScopeRecord root(long id) {
    return nested(id, null);
  }

  private static ScopeRecord nested(long id, ScopeRecord.ParentRef parent) {
    int at = (int) id * 10;
    return scope(
        id, "s" + id, at, at + 9, null, -1, parent, ok(1, "a", at + 1, at + 5), ok(2, "b", at, at));
  }

  private static ScopeRecord.ParentRef in(long scopeId) {
    return new ScopeRecord.ParentRef(scopeId, "s" + scopeId, 1);
  }

  private static TraceModel roots(int n) {
    return new TraceModel(
        IntStream.rangeClosed(1, n).mapToObj(HtmlRendererPageChoiceTest::root).toList());
  }

  /** {@code runs} runs of {@code scopes} scopes in all, those past the roots inside the first. */
  private static TraceModel runs(int runs, int scopes) {
    var all = new ArrayList<ScopeRecord>();
    for (int id = 1; id <= scopes; id++) all.add(id <= runs ? root(id) : nested(id, in(1)));
    return new TraceModel(all);
  }

  /** Nested scopes whose parents the recording does not have. */
  private static TraceModel orphans(int n) {
    return new TraceModel(
        IntStream.rangeClosed(1, n).mapToObj(id -> nested(id, in(1000 + id))).toList());
  }

  private static TraceModel model(ScopeRecord... scopes) {
    return new TraceModel(List.of(scopes));
  }

  private static String assertRunView(TraceModel model, int maxScopes, int runs) {
    var report = HtmlRenderer.report(model, SLOW, maxScopes);
    var html = report.html();

    assertThat(html.split(RUN, -1)).hasSize(runs + 1);
    assertThat(html)
        .contains(TRACE_DATA, "id=\"export-json\"")
        .doesNotContain(OVERVIEW, CONDENSED)
        .isEqualTo(RunPage.render(model, Run.of(model), SLOW))
        .isEqualTo(HtmlRenderer.render(model, SLOW, maxScopes));
    assertThat(report.runs()).isEqualTo(runs);
    assertThat(report.heldRuns()).isEqualTo(runs);
    assertThat(report.condensed()).isFalse();
    return html;
  }

  private static String assertOverview(TraceModel model, int maxScopes, int runs, int held) {
    var report = HtmlRenderer.report(model, SLOW, maxScopes);
    var html = report.html();

    assertThat(html.split(RUN, -1)).hasSize(held + 1);
    assertThat(html)
        .contains(OVERVIEW)
        .isEqualTo(OverviewPage.render(model, Run.of(model), SLOW, maxScopes).html())
        .isEqualTo(HtmlRenderer.render(model, SLOW, maxScopes));
    assertThat(html.contains(TRACE_DATA)).isEqualTo(model.scopes().size() <= maxScopes);
    assertThat(html.contains(CONDENSED)).isEqualTo(held < runs);
    assertThat(report.runs()).isEqualTo(runs);
    assertThat(report.heldRuns()).isEqualTo(held);
    assertThat(report.condensed()).isEqualTo(held < runs);
    return html;
  }

  /** Everything on the small page but {@code notes}, which stand under its heading. */
  private static void assertSmallPage(TraceModel model, String notes) {
    var page =
        """
        <!DOCTYPE html>
        <html lang="en">
        <head>
        <meta charset="UTF-8"/>
        <meta http-equiv="Content-Security-Policy" content="script-src 'none'"/>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        """
            + ReportStyles.HEAD
            + """
            </style>
            </head>
            <body>
            <h1>scope-tracer report</h1>
            """
            + notes
            + """
            </body>
            </html>
            """;

    for (int limit : new int[] {1, DEFAULT, UNLIMITED}) {
      var report = HtmlRenderer.report(model, SLOW, limit);
      assertThat(report.html())
          .isEqualTo(page)
          .isEqualTo(HtmlRenderer.render(model, SLOW, limit))
          .doesNotContain(RUN, OVERVIEW, CONDENSED, TRACE_DATA, "<script", "export-json")
          .doesNotContain("class=\"legend");
      assertThat(report.runs()).isZero();
      assertThat(report.heldRuns()).isZero();
      assertThat(report.condensed()).isFalse();
    }
  }

  /** The recording notice of {@code model}, whose text HtmlRendererTest pins. */
  private static String recordingNotice(TraceModel model) {
    var sb = new StringBuilder();
    ReportSummary.renderRecordingNotice(sb, model.missingEvents());
    assertThat(sb).startsWith("<div id=\"recording-notice\" ").endsWith("</div>\n");
    return sb.toString();
  }

  @Test
  void aRecordingWithNoScopesKeepsTheEmptyPage() {
    assertSmallPage(model(), "<p class=\"summary\">No scopes found in recording.</p>\n");
  }

  @Test
  void aRecordingWithNoScopesSaysFirstWhatIsMissing() {
    var model = new TraceModel(List.of(), new TraceModel.LeftOut(0, 3, 9));

    assertSmallPage(
        model, recordingNotice(model) + "<p class=\"summary\">No scopes found in recording.</p>\n");
  }

  @Test
  void oneToTwelveRunsAreTheRunViewAndThirteenAreNot() {
    assertRunView(roots(1), DEFAULT, 1);
    assertRunView(roots(12), DEFAULT, 12);
    assertOverview(roots(13), DEFAULT, 13, 13);
  }

  @Test
  void aRunWithMoreScopesThanTheLimitIsDrawnWhole() {
    for (var model : List.of(runs(1, 20), runs(12, 20))) {
      int runs = Run.of(model).size();
      var whole = assertRunView(model, UNLIMITED, runs);
      for (int limit : new int[] {1, 19, 20, 21}) {
        assertThat(assertRunView(model, limit, runs)).isEqualTo(whole);
      }
    }
  }

  @Test
  void anOverviewAboveTheLimitThatHoldsEveryRunOnlyLeavesOutTheData() {
    var model = runs(13, 20);

    for (int limit : new int[] {1, 19, 20, 21, UNLIMITED}) assertOverview(model, limit, 13, 13);
    assertThat(HtmlRenderer.render(model, SLOW, 19)).doesNotContain("id=\"export-json\"");
  }

  @Test
  void anOverviewAboveTheLimitHoldsASelectionAndSaysSo() {
    var model = roots(150);

    assertOverview(model, 150, 150, 150);
    assertThat(assertOverview(model, 149, 150, 100))
        .contains("this page holds 100 of its 150 runs");
  }

  @Test
  void withoutALimitTheRunsAloneDecide() {
    assertRunView(runs(1, 2001), UNLIMITED, 1);
    assertOverview(runs(13, 2001), UNLIMITED, 13, 13);
  }

  @Test
  void aNestedScopeWhoseParentIsMissingIsARun() {
    assertRunView(orphans(12), DEFAULT, 12);
    assertOverview(orphans(13), DEFAULT, 13, 13);
    assertRunView(model(root(1), nested(2, in(1002))), DEFAULT, 2);
  }

  private static String noRunText(String sentence) {
    return """
        <div id="no-run-notice" style="border:1px solid var(--border);background:var(--th-bg);\
        color:var(--fg);padding:0.25rem 0.75rem;margin-bottom:1rem;font-size:0.85rem">
        <p>%s</p>
        </div>
        """
        .formatted(sentence);
  }

  @Test
  void scopesInNoRunAreOnlyCounted() {
    assertSmallPage(
        model(nested(1, in(2)), nested(2, in(1))),
        noRunText("2 scopes are in no run and are not drawn."));
    assertSmallPage(model(nested(1, in(1))), noRunText("1 scope is in no run and is not drawn."));
  }

  @Test
  void scopesInNoRunAreCountedAfterWhatIsMissing() {
    var loop = List.of(nested(1, in(2)), nested(2, in(1)));
    var model = new TraceModel(loop, new TraceModel.LeftOut(0, 3, 9));

    assertSmallPage(
        model, recordingNotice(model) + noRunText("2 scopes are in no run and are not drawn."));
  }

  /** {@code runs} runs, one with a nested scope, a loop of two and a second scope with id 1. */
  private static TraceModel withStrays(int runs) {
    var scopes = new ArrayList<>(roots(runs).scopes());
    scopes.add(nested(100, in(2)));
    scopes.add(nested(101, in(102)));
    scopes.add(nested(102, in(101)));
    scopes.add(scope(1, "again", 2000, 2020, ok(1, "a", 2001, 2010)));
    return new TraceModel(scopes);
  }

  private static String noRunNotice(String html) {
    int at = html.indexOf("<p>", html.indexOf(NO_RUN));
    return html.substring(at, html.indexOf("</p>", at));
  }

  @Test
  void aRecordingWithAScopeThatNoRunHoldsSaysHowManyAreNotDrawn() {
    var some = "<p>3 scopes are in no run and are not drawn.";
    assertThat(noRunNotice(assertRunView(withStrays(12), DEFAULT, 12))).isEqualTo(some);
    assertThat(noRunNotice(assertOverview(withStrays(13), DEFAULT, 13, 13))).isEqualTo(some);
    assertThat(noRunNotice(assertOverview(withStrays(13), 1, 13, 13))).isEqualTo(some);

    var again = scope(1, "again", 100, 120, ok(1, "a", 101, 110));
    assertThat(noRunNotice(assertRunView(model(root(1), again), 1, 1)))
        .isEqualTo("<p>1 scope is in no run and is not drawn.");

    assertThat(HtmlRenderer.render(roots(12))).doesNotContain(NO_RUN);
    assertThat(HtmlRenderer.render(roots(13))).doesNotContain(NO_RUN);
  }

  @Test
  void theNoticeOfWhatIsNotDrawnIsUnderTheRecordingNotice() {
    for (int runs : new int[] {12, 13}) {
      var scopes = new ArrayList<>(withStrays(runs).scopes());
      scopes.set(0, scope(1, "open", 10, null, ok(1, "a", 11, 15)));
      assertThat(HtmlRenderer.render(new TraceModel(scopes)))
          .containsPattern("(?s)id=\"recording-notice\".*" + NO_RUN);
    }
  }

  @Test
  void theShorterFormsHaveTheDefaultLimitAndThreshold() {
    for (var model : List.of(runs(1, 2001), roots(13), roots(2000), roots(2001), model())) {
      var html = HtmlRenderer.render(model, SLOW, DEFAULT);

      assertThat(HtmlRenderer.render(model)).isEqualTo(html);
      assertThat(HtmlRenderer.render(model, SLOW)).isEqualTo(html);
      assertThat(HtmlRenderer.report(model).html()).isEqualTo(html);
    }
    assertThat(HtmlRenderer.render(roots(2000))).contains(OVERVIEW).doesNotContain(CONDENSED);
    assertThat(HtmlRenderer.render(roots(2001))).contains(OVERVIEW, CONDENSED);
  }

  @Test
  void theThresholdReachesTheRunView() {
    var model = new TraceModel(RunPageTest.failingRun(1, "order", 0));
    var marker = "<span class=\"slow-cancel\">";

    assertThat(HtmlRenderer.render(model)).contains(RUN, marker);
    assertThat(HtmlRenderer.render(model, Duration.ofSeconds(1)))
        .contains(RUN)
        .doesNotContain(marker);
  }

  @Test
  void onlyALimitBelowOneThrows() {
    for (var model : List.of(roots(1), roots(13), model(), model(nested(1, in(1))))) {
      assertThatThrownBy(() -> HtmlRenderer.render(model, SLOW, 0))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("maxScopes must be at least 1");
      assertThat(HtmlRenderer.render(model, SLOW, 1)).startsWith("<!DOCTYPE html>");
    }
  }

  private static List<Path> recordings() throws Exception {
    try (Stream<Path> files = Files.list(TestRecordings.resource("recordings"))) {
      return files.filter(f -> f.toString().endsWith(".jfr")).sorted().toList();
    }
  }

  @ParameterizedTest
  @MethodSource("recordings")
  void aRecordingOfEveryReleaseRenders(Path jfr) throws Exception {
    var model = JfrParser.parse(jfr);

    if (jfr.endsWith("v0.8.0-findings.jfr")) {
      assertOverview(model, DEFAULT, 95, 95);
      assertOverview(model, 1, 95, 95);
    } else {
      assertRunView(model, DEFAULT, Run.of(model).size());
      assertRunView(model, 1, Run.of(model).size());
    }
    assertThat(model.scopes()).hasSizeGreaterThan(1);

    var text =
        HtmlRendererEscapingTest.withoutTraceData(HtmlRenderer.render(model))
            .replaceAll("(?s)<(script|style)>.*?</\\1>", "");
    assertThat(text).doesNotContainPattern("\\bnull\\b");
  }

  // ── missing events ─────────────────────────────────────────────────────────

  private static void opened(long scopeId, String name) {
    var event = new ScopeOpenedEvent();
    event.scopeId = scopeId;
    event.scopeName = name;
    event.threadName = "main";
    event.commit();
  }

  private static void forked(long scopeId, long taskId, String name) {
    var event = new TaskForkedEvent();
    event.scopeId = scopeId;
    event.taskId = taskId;
    event.taskName = name;
    event.threadName = "main";
    event.commit();
  }

  private static void succeeded(long scopeId, long taskId) {
    var event = new TaskSucceededEvent();
    event.scopeId = scopeId;
    event.taskId = taskId;
    event.threadName = "worker";
    event.commit();
  }

  /** Of two runs one lacks a completion and a fork, the other its close. */
  @Test
  void aRecordingWithMissingEventsSaysSoAndInventsNoDuration() throws Exception {
    var jfr =
        TestRecordings.record(
            dir.resolve("lossy.jfr"),
            (recording, file) -> {
              opened(1, "lossy");
              forked(1, 1, "whole");
              succeeded(1, 1);
              forked(1, 2, "endless");
              succeeded(1, 3); // its fork was dropped
              var closed = new ScopeClosedEvent();
              closed.scopeId = 1;
              closed.commit();
              // on a thread of its own: on this one it would be nested in the first
              Thread.ofPlatform()
                  .start(
                      () -> {
                        opened(2, "unclosed");
                        forked(2, 1, "running");
                      })
                  .join();
            });

    var html = HtmlRenderer.render(JfrParser.parse(jfr));

    assertThat(html)
        .contains(
            "id=\"recording-notice\"",
            "data-kind=\"missing\"",
            "data-kind=\"unfinished\"",
            "</b> closed, but the recording is missing the end of 1 task</h2>",
            "The recording does not show <b class=\"scope\">unclosed</b> finishing</h2>");
    // one link, one closing step and one task end: those the recording has
    assertThat(html.split("<span class=\"took\">", -1)).hasSize(2);
    assertThat(html.split("</b> closes after ", -1)).hasSize(2);
    assertNoEnd(html, "endless", "running");
  }

  private static void assertNoEnd(String html, String... tasks) {
    for (var name : tasks) {
      int row = html.indexOf("<td>" + name + "</td>");
      assertThat(row).as(name).isPositive();
      assertThat(html.substring(row, html.indexOf("</tr>", row)))
          .as(name)
          .contains("</td><td>—</td><td><span class=\"outcome-unknown\">");
    }
  }

  /** The 12th lacks a completion, and the 13th its close, a completion and a fork. */
  private static void lossyRun(int id) {
    opened(id, "job");
    forked(id, 1, id < 13 ? "whole" : "running");
    if (id == 13) {
      succeeded(id, 3); // its fork was dropped
      return;
    }
    succeeded(id, 1);
    if (id == 12) forked(id, 2, "endless");
    var closed = new ScopeClosedEvent();
    closed.scopeId = id;
    closed.commit();
  }

  /** The same losses in two of 13 runs, on the overview. */
  @Test
  void anOverviewOfARecordingWithMissingEventsSaysSoAndInventsNoDuration() throws Exception {
    var jfr =
        TestRecordings.record(
            dir.resolve("lossy.jfr"),
            (recording, file) -> {
              for (int i = 1; i <= 13; i++) {
                int id = i;
                // each on a thread of its own: on one they would be nested
                Thread.ofPlatform().start(() -> lossyRun(id)).join();
              }
            });
    var model = JfrParser.parse(jfr);

    var html = assertOverview(model, DEFAULT, 13, 13);

    assertThat(html)
        .contains(
            "id=\"recording-notice\"",
            "data-kind=\"missing\"",
            "Completion events with no TaskForked event: 1.",
            "data-kind=\"unfinished\"",
            ">#13, no recorded end</a>",
            "</b> closed, but the recording is missing the end of 1 task</h2>",
            "The recording does not show <b class=\"scope\">job</b> finishing</h2>");
    assertThat(html.split("</b> closes after ", -1)).hasSize(13);
    assertNoEnd(html, "endless", "running");
  }
}
