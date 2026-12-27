package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.count;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.detailTitle;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.tableRow;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.treeTitle;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord.ParentRef;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The slow-cancel marker and the lower bound for a task still running at the end of the recording
 * (#251), from hand-built models.
 */
class HtmlRendererSlowCancelTest {

  private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
  private static final Instant CANCEL = T0.plusMillis(100);
  private static final String SLOW = "<span class=\"slow-cancel\">slow</span>";

  private static TaskRecord task(long id, Instant fork, Instant done, TaskOutcome outcome) {
    return new TaskRecord(id, "t" + id, done == null ? null : "w", -1L, fork, done, outcome);
  }

  private static ScopeRecord scope(long id, String name, Instant close, TaskRecord... tasks) {
    return new ScopeRecord(id, name, "main", 1, T0, close, List.of(tasks), null, CANCEL);
  }

  /** A closed scope cancelled at 100 ms with a slow cancelled, a slow success, a quick failure. */
  static TraceModel slowModel() {
    return new TraceModel(
        List.of(
            scope(
                1,
                "slow",
                T0.plusSeconds(5),
                task(1, T0, CANCEL.plusMillis(2500), new TaskOutcome.Cancelled()),
                task(2, T0, CANCEL.plusMillis(1500), new TaskOutcome.Success()),
                task(3, T0, CANCEL.plusMillis(20), new TaskOutcome.Failed("E", "m", null)))));
  }

  @Test
  void aSlowTaskOfEachOutcomeGetsTheMarkerInItsCellAndItsBarTitle() {
    var html = ClassicReport.render(slowModel());

    assertThat(tableRow(html, 1, 1))
        .contains(
            "<span class=\"after-cancel\">stopped +2.500s after cancel</span> " + SLOW + "</td>");
    assertThat(tableRow(html, 1, 2))
        .contains(
            "<span class=\"after-cancel\">returned +1.500s after cancel</span> " + SLOW + "</td>");
    assertThat(detailTitle(html, 1, 1)).endsWith("stopped +2.500s after cancel · slow");
    assertThat(detailTitle(html, 1, 2)).endsWith("returned +1.500s after cancel · slow");
    // a quick task keeps its ordinary text and no marker
    assertThat(tableRow(html, 1, 3))
        .contains("threw +20.00ms after cancel</span></td>")
        .doesNotContain("slow-cancel");
    assertThat(detailTitle(html, 1, 3)).endsWith("threw +20.00ms after cancel");
    assertThat(count(html, "class=\"slow-cancel\"")).isEqualTo(2);
  }

  @Test
  void aSlowFailureIsMarkedToo() {
    var model =
        new TraceModel(
            List.of(
                scope(
                    1,
                    "s",
                    T0.plusSeconds(5),
                    task(1, T0, CANCEL.plusSeconds(2), new TaskOutcome.Failed("E", null, null)))));

    assertThat(tableRow(ClassicReport.render(model), 1, 1))
        .contains("threw +2.000s after cancel</span> " + SLOW);
  }

  @Test
  void theTreeViewSaysTheSameAsTheDetailView() {
    var outer =
        new ScopeRecord(
            1,
            "outer",
            "main",
            1,
            T0,
            T0.plusSeconds(5),
            List.of(task(1, T0, T0.plusSeconds(4), new TaskOutcome.Success())),
            null);
    var inner =
        new ScopeRecord(
            2,
            "inner",
            "main",
            1,
            T0.plusMillis(1),
            T0.plusSeconds(4),
            List.of(task(1, T0.plusMillis(1), CANCEL.plusSeconds(2), new TaskOutcome.Success())),
            new ParentRef(1, "outer", 1),
            CANCEL);
    var html = ClassicReport.render(new TraceModel(List.of(outer, inner)));

    assertThat(treeTitle(html, 2, 1))
        .isEqualTo(detailTitle(html, 2, 1))
        .endsWith("returned +2.000s after cancel · slow");
  }

  @Test
  void aTaskAtExactlyTheThresholdOrBelowOrNotRunningAtTheCancelHasNoMarker() {
    var model =
        new TraceModel(
            List.of(
                scope(
                    1,
                    "s",
                    T0.plusSeconds(9),
                    task(1, T0, CANCEL.plusMillis(100), new TaskOutcome.Success()),
                    task(2, T0, CANCEL.minusMillis(1), new TaskOutcome.Success()),
                    task(3, T0, CANCEL, new TaskOutcome.Success()),
                    task(4, CANCEL.plusMillis(1), CANCEL.plusSeconds(8), new TaskOutcome.Success()),
                    task(5, T0, null, null))));
    var html = ClassicReport.render(model);

    assertThat(html).doesNotContain("slow-cancel").doesNotContain(" · slow");
    assertThat(tableRow(html, 1, 1)).contains("returned +100.00ms after cancel</span></td>");
    for (int id : new int[] {2, 3, 4, 5}) assertThat(tableRow(html, 1, id)).doesNotContain("after");
  }

  @Test
  void aTaskJustAboveTheDefaultThresholdHasTheMarker() {
    var done = CANCEL.plusMillis(100).plusNanos(1);
    var model =
        new TraceModel(
            List.of(
                scope(1, "s", T0.plusSeconds(9), task(1, T0, done, new TaskOutcome.Success()))));

    assertThat(tableRow(ClassicReport.render(model), 1, 1)).contains(SLOW);
  }

  @Test
  void theThresholdGivenToTheRendererDecidesWhichTasksAreSlow() {
    var model = slowModel();

    var strict = ClassicReport.render(model, Duration.ofSeconds(2));
    var loose = ClassicReport.render(model, Duration.ofMillis(10));

    assertThat(count(strict, "class=\"slow-cancel\"")).isEqualTo(1);
    assertThat(tableRow(strict, 1, 1)).contains(SLOW);
    assertThat(count(loose, "class=\"slow-cancel\"")).isEqualTo(3);
  }

  @Test
  void theRendererWithoutAThresholdUses100ms() {
    var model =
        new TraceModel(
            List.of(
                scope(
                    1,
                    "s",
                    T0.plusSeconds(5),
                    task(1, T0, CANCEL.plusMillis(500), new TaskOutcome.Success()))));

    var html = ClassicReport.render(model);

    assertThat(html).isEqualTo(ClassicReport.render(model, Duration.ofMillis(100)));
    assertThat(tableRow(html, 1, 1)).contains(SLOW);
    assertThat(ClassicReport.render(model, Duration.ofSeconds(1))).doesNotContain("slow-cancel");
  }

  // --- a task still running when the recording ended ---

  private static TraceModel stuckModel(Instant end, Instant close) {
    return new TraceModel(
        List.of(
            scope(
                1,
                "stuck",
                close,
                task(1, T0, CANCEL.plusMillis(30), new TaskOutcome.Cancelled()),
                task(2, T0, null, null),
                task(3, CANCEL.plusMillis(1), null, null))),
        null,
        end);
  }

  @Test
  void aTaskWithNoCompletionInAnUnclosedScopeIsALowerBoundToTheEndOfTheRecording() {
    var html = ClassicReport.render(stuckModel(CANCEL.plusMillis(4200), null));

    assertThat(tableRow(html, 1, 2))
        .contains(
            "<span class=\"outcome-unknown\">—</span>"
                + " <span class=\"after-cancel\">still running at least +4.200s after cancel</span>"
                + " "
                + SLOW
                + "</td>");
    assertThat(detailTitle(html, 1, 2))
        .endsWith("still running at least +4.200s after cancel · slow");
    // forked after the cancel: not running at it
    assertThat(tableRow(html, 1, 3)).doesNotContain("after-cancel");
    // the task that completed keeps its ordinary text
    assertThat(tableRow(html, 1, 1)).contains("stopped +30.00ms after cancel</span></td>");
  }

  @Test
  void aLowerBoundBelowTheThresholdIsShownWithoutTheMarker() {
    var html = ClassicReport.render(stuckModel(CANCEL.plusMillis(50), null));

    assertThat(tableRow(html, 1, 2))
        .contains("still running at least +50.00ms after cancel</span></td>");
    assertThat(html).doesNotContain("slow-cancel");
  }

  @Test
  void aLowerBoundAtExactlyTheThresholdHasNoMarkerAndJustAboveHasOne() {
    var at = ClassicReport.render(stuckModel(CANCEL.plusMillis(100), null));
    var above = ClassicReport.render(stuckModel(CANCEL.plusMillis(100).plusNanos(1), null));

    assertThat(tableRow(at, 1, 2)).contains("still running at least").doesNotContain("slow-cancel");
    assertThat(tableRow(above, 1, 2)).contains(SLOW);
  }

  @Test
  void noLowerBoundWithoutAnEndAfterTheCancelOrInAClosedScope() {
    for (var model :
        List.of(
            stuckModel(null, null),
            stuckModel(CANCEL, null),
            stuckModel(CANCEL.minusMillis(1), null),
            stuckModel(CANCEL.plusSeconds(9), T0.plusSeconds(10)))) {
      assertThat(tableRow(ClassicReport.render(model), 1, 2)).doesNotContain("after cancel");
    }
  }

  @Test
  void aScopeWithNoCancelTimeGetsNoLowerBound() {
    var uncancelled =
        new ScopeRecord(1, "u", "main", 1, T0, null, List.of(task(1, T0, null, null)), null);
    var html = ClassicReport.render(new TraceModel(List.of(uncancelled), null, T0.plusSeconds(9)));

    assertThat(html).doesNotContain("after cancel").doesNotContain("slow-cancel");
  }

  // --- nested and same-named scopes ---

  @Test
  void aNestedScopeMeasuresAgainstItsOwnCancelNotItsParents() {
    var late = CANCEL.plusSeconds(3);
    var parent =
        new ScopeRecord(
            1, "outer", "main", 1, T0, null, List.of(task(1, T0, null, null)), null, CANCEL);
    var child =
        new ScopeRecord(
            2,
            "inner",
            "main",
            1,
            T0.plusMillis(1),
            null,
            List.of(task(1, T0.plusMillis(1), null, null)),
            new ParentRef(1, "outer", 1),
            late);
    var html =
        ClassicReport.render(new TraceModel(List.of(parent, child), null, late.plusMillis(50)));

    assertThat(detailTitle(html, 1, 1))
        .endsWith("still running at least +3.050s after cancel · slow");
    assertThat(detailTitle(html, 2, 1)).endsWith("still running at least +50.00ms after cancel");
    assertThat(detailTitle(html, 2, 1)).doesNotContain("slow");
  }

  @Test
  void ofTwoRootScopesWithTheSameNameOnlyTheCancelledOneGetsTheTexts() {
    var cancelled =
        scope(
            1,
            "same",
            T0.plusSeconds(9),
            task(1, T0, CANCEL.plusSeconds(2), new TaskOutcome.Success()));
    var plain =
        new ScopeRecord(
            2,
            "same",
            "main",
            1,
            T0,
            T0.plusSeconds(9),
            List.of(task(1, T0, CANCEL.plusSeconds(2), new TaskOutcome.Success())),
            null);
    var html = ClassicReport.render(new TraceModel(List.of(cancelled, plain)));

    assertThat(tableRow(html, 1, 1)).contains(SLOW);
    assertThat(tableRow(html, 2, 1)).doesNotContain("after-cancel").doesNotContain("slow");
  }

  @Test
  void aScopeCancelledByCloseIsCalledOutLikeAJoinersCancel() {
    var scope =
        new ScopeRecord(
            1,
            "s",
            "main",
            1,
            T0,
            T0.plusSeconds(9),
            List.of(task(1, T0, CANCEL.plusSeconds(2), new TaskOutcome.Cancelled())),
            null,
            CANCEL,
            null,
            null,
            "close");

    assertThat(tableRow(ClassicReport.render(new TraceModel(List.of(scope))), 1, 1)).contains(SLOW);
  }

  // --- the report around it ---

  @Test
  void theStylesheetHoldsTheRuleOnlyWhenSomeTaskIsSlowAndItsColourIsThePalettes() {
    var slow = ClassicReport.render(slowModel());
    var quick = ClassicReport.render(HtmlRendererTest.modelWithACancelledScope());

    assertThat(slow).contains(".slow-cancel { color: var(--failed-text);");
    assertThat(quick).doesNotContain("slow-cancel").doesNotContain(" · slow");
  }

  @Test
  void aReportWithNoCancelledScopeHasNoSlowTextOrRule() {
    var scope =
        new ScopeRecord(
            1,
            "s",
            "main",
            1,
            T0,
            T0.plusSeconds(9),
            List.of(task(1, T0, T0.plusSeconds(8), new TaskOutcome.Success())),
            null);

    assertThat(ClassicReport.render(new TraceModel(List.of(scope))))
        .doesNotContain("slow-cancel")
        .doesNotContain("after-cancel")
        .doesNotContain("cancel-marker");
  }
}
