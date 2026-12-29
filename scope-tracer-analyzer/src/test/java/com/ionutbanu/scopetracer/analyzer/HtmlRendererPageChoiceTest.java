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

/** Which recordings {@link HtmlRenderer} gives the run view and which {@link ClassicReport}. */
class HtmlRendererPageChoiceTest {

  private static final Duration SLOW = SlowCancel.DEFAULT_THRESHOLD;
  private static final int DEFAULT = HtmlRenderer.DEFAULT_MAX_SCOPES;
  private static final int UNLIMITED = HtmlRenderer.UNLIMITED;
  private static final String RUN = "<article class=\"run\"";
  private static final String CONDENSED = "id=\"condensed-notice\"";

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

  private static void assertRunView(TraceModel model, int maxScopes, int runs) {
    var html = HtmlRenderer.render(model, SLOW, maxScopes);

    assertThat(html.split(RUN, -1)).hasSize(runs + 1);
    assertThat(html).isEqualTo(RunPage.render(model, Run.of(model), SLOW));
  }

  private static String assertClassic(TraceModel model, int maxScopes) {
    var html = HtmlRenderer.render(model, SLOW, maxScopes);

    assertThat(html).doesNotContain(RUN).isEqualTo(ClassicReport.render(model, SLOW, maxScopes));
    return html;
  }

  @Test
  void aRecordingWithNoScopesKeepsTheEmptyPage() {
    assertClassic(model(), DEFAULT);
  }

  @Test
  void oneToTwelveRunsAreTheRunViewAndThirteenAreNot() {
    assertRunView(roots(1), DEFAULT, 1);
    assertRunView(roots(12), DEFAULT, 12);
    assertClassic(roots(13), DEFAULT);
  }

  @Test
  void aRunWithMoreScopesThanTheLimitIsCondensed() {
    var model = runs(1, 5);

    assertRunView(model, 5, 1);
    assertThat(assertClassic(model, 4)).contains(CONDENSED);
  }

  @Test
  void withoutALimitTheRunsAloneDecide() {
    assertRunView(runs(1, 2001), UNLIMITED, 1);
    assertThat(assertClassic(runs(13, 2001), UNLIMITED)).doesNotContain(CONDENSED);
  }

  @Test
  void aNestedScopeWhoseParentIsMissingIsARun() {
    assertRunView(orphans(12), DEFAULT, 12);
    assertClassic(orphans(13), DEFAULT);
    assertRunView(model(root(1), nested(2, in(1002))), DEFAULT, 2);
  }

  @Test
  void aRecordingWithAScopeThatNoRunHoldsKeepsEveryScope() {
    var one = nested(1, in(2));
    var two = nested(2, in(1));
    assertClassic(model(one, two), DEFAULT);
    assertThat(assertClassic(model(one, two, root(3)), DEFAULT)).contains("data-scope=\"s3\"");

    var again = scope(1, "again", 100, 120, ok(1, "a", 101, 110));
    assertThat(assertClassic(model(root(1), again), DEFAULT))
        .contains("data-scope=\"s1\"")
        .contains("data-scope=\"again\"");
  }

  @Test
  void theShorterFormsHaveTheDefaultLimitAndThreshold() {
    for (var model : List.of(runs(1, 2000), runs(1, 2001), roots(13), model())) {
      var html = HtmlRenderer.render(model, SLOW, DEFAULT);

      assertThat(HtmlRenderer.render(model)).isEqualTo(html);
      assertThat(HtmlRenderer.render(model, SLOW)).isEqualTo(html);
    }
    assertThat(HtmlRenderer.render(runs(1, 2000))).contains(RUN);
    assertThat(HtmlRenderer.render(runs(1, 2001))).contains(CONDENSED);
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
    for (var model : List.of(roots(1), roots(13), model())) {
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
      assertClassic(model, DEFAULT);
    } else {
      assertRunView(model, DEFAULT, Run.of(model).size());
    }
    assertThat(model.scopes()).hasSizeGreaterThan(1);
    assertThat(assertClassic(model, 1)).contains(CONDENSED);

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
    for (var name : List.of("endless", "running")) {
      int row = html.indexOf("<td>" + name + "</td>");
      assertThat(row).as(name).isPositive();
      assertThat(html.substring(row, html.indexOf("</tr>", row)))
          .as(name)
          .contains("</td><td>—</td><td><span class=\"outcome-unknown\">");
    }
  }
}
