package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class HtmlRendererTest {

  private static final Instant T0 = Instant.parse("2024-01-01T10:00:00.000Z");
  private static final Instant T1 = T0.plusMillis(10);
  private static final Instant T2 = T0.plusMillis(20);
  private static final Instant T3 = T0.plusMillis(30);
  private static final Instant T4 = T0.plusMillis(40);

  // --- empty model ---

  @Test
  void emptyModelRendersWithoutThrowing() {
    assertThatNoException().isThrownBy(() -> ClassicReport.render(new TraceModel(List.of())));
  }

  @Test
  void emptyModelContainsNoScopesMessage() {
    var html = ClassicReport.render(new TraceModel(List.of()));
    assertThat(html).contains("No scopes found");
  }

  // --- scope name appears in output ---

  @Test
  void scopeNameAppearsInOutput() {
    var model = modelWithSingleSuccessTask("my-checkout-flow");
    var html = ClassicReport.render(model);
    assertThat(html).contains("my-checkout-flow");
  }

  // --- task count ---

  @Test
  void eachTaskProducesATableRow() {
    var tasks =
        List.of(
            task(1, T1, T2, new TaskOutcome.Success()),
            task(2, T2, T3, new TaskOutcome.Success()),
            task(3, T3, T4, new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "multi", "main", -1L, T0, T4, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    // one <tr> per task plus the header row
    var rowCount = countOccurrences(html, "<tr");
    assertThat(rowCount).isGreaterThanOrEqualTo(3);
  }

  // --- outcome colors ---

  @Test
  void successTaskRendersGreenColor() {
    var html = ClassicReport.render(modelWithSingleTask(new TaskOutcome.Success()));
    assertThat(html).contains("#4caf50");
  }

  @Test
  void failedTaskRendersRedColor() {
    var html =
        ClassicReport.render(
            modelWithSingleTask(new TaskOutcome.Failed("java.lang.RuntimeException", null, null)));
    assertThat(html).contains("#e53935");
  }

  @Test
  void cancelledTaskRendersAmberColor() {
    var html = ClassicReport.render(modelWithSingleTask(new TaskOutcome.Cancelled()));
    assertThat(html).contains("#fb8c00");
  }

  // --- exception type and message in failed output ---

  @Test
  void failedTaskExceptionTypeAppearsInOutput() {
    var html =
        ClassicReport.render(
            modelWithSingleTask(
                new TaskOutcome.Failed("java.lang.IllegalStateException", null, null)));
    assertThat(html).contains("java.lang.IllegalStateException");
  }

  @Test
  void failedTaskExceptionMessageAppearsInOutput() {
    var html =
        ClassicReport.render(
            modelWithSingleTask(
                new TaskOutcome.Failed(
                    "java.lang.IllegalStateException", "userId must not be null", null)));
    assertThat(html).contains("java.lang.IllegalStateException");
    assertThat(html).contains("userId must not be null");
  }

  @Test
  void failedTaskNullMessageShowsOnlyType() {
    var withMessage =
        ClassicReport.render(
            modelWithSingleTask(new TaskOutcome.Failed("java.lang.RuntimeException", null, null)));
    var withoutMessage =
        ClassicReport.render(
            modelWithSingleTask(new TaskOutcome.Failed("java.lang.RuntimeException", "", null)));
    // Neither null nor blank message should add a colon separator after the type
    assertThat(withMessage).doesNotContain("RuntimeException:");
    assertThat(withoutMessage).doesNotContain("RuntimeException:");
  }

  // --- HTML structure ---

  @Test
  void outputIsValidHtmlShell() {
    var html = ClassicReport.render(modelWithSingleSuccessTask("scope"));
    assertThat(html).startsWith("<!DOCTYPE html>");
    assertThat(html).contains("<html");
    assertThat(html).contains("</html>");
  }

  @Test
  void outputContainsSvgTimeline() {
    var html = ClassicReport.render(modelWithSingleSuccessTask("scope"));
    assertThat(html).contains("<svg");
    assertThat(html).contains("</svg>");
  }

  // --- locale safety ---

  @Test
  void svgCoordinatesUsePeriodsNotCommasAsSeparator() {
    // SVG attribute values must use '.' as decimal separator regardless of JVM locale.
    // A comma causes browsers to silently ignore the attribute and render nothing.
    var html = ClassicReport.render(modelWithSingleSuccessTask("scope"));
    var svgBlock = html.substring(html.indexOf("<svg"), html.indexOf("</svg>") + 6);
    assertThat(svgBlock).doesNotContainPattern("x=\"[^\"]*,[^\"]*\"");
    assertThat(svgBlock).doesNotContainPattern("width=\"[^\"]*,[^\"]*\"");
  }

  // --- thread label fallback ---

  @Test
  void blankThreadNameWithUnknownIdRendersAsUnknown() {
    var tasks = List.of(new TaskRecord(1, null, "", -1L, T1, T2, new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "s", "main", -1L, T0, T3, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    assertThat(html).contains("<td>&lt;unknown&gt;</td>").doesNotContain("&lt;virtual&gt;");
  }

  /** A task with no completion event: its thread is unknown (#203). */
  @Test
  void nullThreadNameWithUnknownIdRendersAsUnknown() {
    var tasks = List.of(new TaskRecord(1, null, null, -1L, T1, null, null));
    var scope = new ScopeRecord(1L, "s", "owner", 9L, T0, null, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    assertThat(html)
        .contains("<td>&lt;unknown&gt;</td>")
        .contains("| &lt;unknown&gt; |")
        .doesNotContain("&lt;virtual&gt;")
        .doesNotContain("<td>owner</td>");
  }

  @Test
  void namedThreadWithKnownIdRendersItsName() {
    var tasks = List.of(new TaskRecord(1, null, "worker", 7L, T1, T2, new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "s", "main", 3L, T0, T3, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    assertThat(html)
        .contains("<td>worker</td>")
        .contains("| worker |")
        .doesNotContain("&lt;unknown&gt;");
  }

  @Test
  void blankThreadNameWithKnownIdRendersAsVtId() {
    var tasks = List.of(new TaskRecord(1, null, "", 7L, T1, T2, new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "s", "main", 3L, T0, T3, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    assertThat(html)
        .contains("<td>vt-7</td>")
        .contains("| vt-7 |")
        .doesNotContain("&lt;unknown&gt;");
  }

  // --- nesting ---

  @Test
  void childScopeRendersWithBreadcrumb() {
    var parentScope =
        new ScopeRecord(
            1L,
            "order-processing",
            "main",
            -1L,
            T0,
            T4,
            List.of(task(1, T1, T3, new TaskOutcome.Success())),
            null);
    var childScope =
        new ScopeRecord(
            2L,
            "payment-steps",
            "worker-1",
            -1L,
            T1,
            T3,
            List.of(task(2, T1, T2, new TaskOutcome.Success())),
            new ScopeRecord.ParentRef(1L, "order-processing", 1));
    var html = ClassicReport.render(new TraceModel(List.of(parentScope, childScope)));
    assertThat(html).contains("payment-steps");
    assertThat(html).contains("↳ task 1 of order-processing");
    assertThat(html).contains("child-scope");
  }

  /**
   * Regression test for the same-named scope collision bug. Two root scopes share the same name
   * ("payment") but have different scopeIds. Each has its own distinct child. The renderer must not
   * fuse their children — each parent should show only its own child, not both.
   */
  @Test
  void sameNamedScopesGetDistinctChildren() {
    // Parent A (scopeId=1) has child C (scopeId=3, name "child-a")
    // Parent B (scopeId=2) has child D (scopeId=4, name "child-b")
    // Both parents share the name "payment".
    var parentA =
        new ScopeRecord(
            1L,
            "payment",
            "main",
            -1L,
            T0,
            T4,
            List.of(task(1, T1, T3, new TaskOutcome.Success())),
            null);
    var parentB =
        new ScopeRecord(
            2L,
            "payment",
            "main",
            -1L,
            T0,
            T4,
            List.of(task(1, T1, T3, new TaskOutcome.Success())),
            null);
    var childOfA =
        new ScopeRecord(
            3L,
            "child-a",
            "worker-1",
            -1L,
            T1,
            T3,
            List.of(task(1, T1, T2, new TaskOutcome.Success())),
            new ScopeRecord.ParentRef(1L, "payment", 1));
    var childOfB =
        new ScopeRecord(
            4L,
            "child-b",
            "worker-2",
            -1L,
            T1,
            T3,
            List.of(task(1, T1, T2, new TaskOutcome.Success())),
            new ScopeRecord.ParentRef(2L, "payment", 1));

    var html = ClassicReport.render(new TraceModel(List.of(parentA, parentB, childOfA, childOfB)));

    // Both child sections must appear somewhere in the output.
    assertThat(html).contains("child-a");
    assertThat(html).contains("child-b");

    // The "↳ child-X" annotation in a task table row must appear exactly once per child:
    // parentA's task row gets "↳ child-a", parentB's task row gets "↳ child-b".
    // Before the fix (name-keyed maps) the wrong child would bleed into both parents, making
    // each annotation appear twice.
    assertThat(countOccurrences(html, "↳ child-a")).isEqualTo(1);
    assertThat(countOccurrences(html, "↳ child-b")).isEqualTo(1);
  }

  // --- critical path highlighting ---

  @Test
  void criticalPathTaskRendersGoldOutline() {
    // Task 2 completes last (T1→T4 = 30 ms) and is the critical path
    var tasks =
        List.of(
            task(1, T1, T2, new TaskOutcome.Success()), // 10 ms
            task(2, T1, T4, new TaskOutcome.Success()), // 30 ms — latest
            task(3, T1, T3, new TaskOutcome.Success())); // 20 ms
    var scope = new ScopeRecord(1L, "cp-scope", "main", -1L, T0, T4, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    // The critical task bar has a gold stroke outline
    assertThat(html).contains("stroke=\"#d97706\"");
  }

  @Test
  void onlyCriticalTaskHasGoldOutline() {
    var tasks =
        List.of(
            task(1, T1, T2, new TaskOutcome.Success()), // 10 ms
            task(2, T1, T4, new TaskOutcome.Success()), // 30 ms — latest
            task(3, T1, T3, new TaskOutcome.Success())); // 20 ms
    var scope = new ScopeRecord(1L, "cp-scope", "main", -1L, T0, T4, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    // Gold stroke appears exactly once (task 2); all three bars use the green fill
    assertThat(countOccurrences(html, "stroke=\"#d97706\"")).isEqualTo(1);
    assertThat(countOccurrences(html, "fill=\"#4caf50\"")).isEqualTo(3);
  }

  @Test
  void criticalPathAnnotationAppearsInTable() {
    var tasks =
        List.of(
            task(1, T1, T2, new TaskOutcome.Success()),
            task(2, T1, T4, new TaskOutcome.Success()),
            task(3, T1, T3, new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "cp-scope", "main", -1L, T0, T4, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    assertThat(html).contains("critical path");
  }

  @Test
  void failedScopeHasNoCriticalPathHighlight() {
    // One success, one failed — critical path undefined for non-all-success scopes
    var tasks =
        List.of(
            task(1, T1, T2, new TaskOutcome.Success()),
            task(2, T1, T3, new TaskOutcome.Failed("java.lang.RuntimeException", null, null)));
    var scope = new ScopeRecord(1L, "fail-scope", "main", -1L, T0, T3, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    // No gold stroke on any task bar (the CSS class definition is always present, but not the attr)
    assertThat(html).doesNotContain("stroke=\"#d97706\"");
    // No critical path annotation text in the table
    assertThat(html).doesNotContain("← critical path");
  }

  // --- chronological rendering order ---

  /**
   * When scopes of different names interleave in time, the rendered DOM must follow strict
   * open-time order. The old group-all-same-name approach broke this by rendering every scope of
   * group A before any scope of group B, even when B's scopes interleave with A's in time.
   *
   * <p>Setup: {@code checkout} and {@code payment} alternate — checkout(T0), payment(T1),
   * checkout(T2), payment(T3). Under the old approach these would form two groups of 2 → {@code
   * <details>} wrappers appear and checkout(T2) is rendered before payment(T1). Under the
   * consecutive-run approach each scope is its own run of 1 → zero {@code <details>} wrappers, and
   * the DOM order is strictly T0, T1, T2, T3.
   */
  @Test
  void interleavedScopeNamesRenderInChronologicalOrder() {
    List<ScopeRecord> scopes =
        List.of(
            scopeWithSuccess(1L, "checkout", T0, T1),
            new ScopeRecord(
                2L,
                "payment",
                "main",
                -1L,
                T1,
                T2,
                List.of(task(1, T1, T2, new TaskOutcome.Failed("E", "fail", null))),
                null),
            scopeWithSuccess(3L, "checkout", T2, T3),
            new ScopeRecord(
                4L,
                "payment",
                "main",
                -1L,
                T3,
                T4,
                List.of(task(1, T3, T4, new TaskOutcome.Failed("E", "fail", null))),
                null));
    var html = ClassicReport.render(new TraceModel(scopes));

    // Four interleaved scopes → four runs of 1 each → no <details> grouping at all.
    assertThat(countOccurrences(html, "<details")).isEqualTo(0);

    // Strict DOM order: checkout(T0) before payment(T1) before checkout(T2) before payment(T3).
    // We verify relative positions via indexOf on the unique scope-N anchor IDs.
    assertThat(html.indexOf("scope-0")).isLessThan(html.indexOf("scope-1"));
    assertThat(html.indexOf("scope-1")).isLessThan(html.indexOf("scope-2"));
    assertThat(html.indexOf("scope-2")).isLessThan(html.indexOf("scope-3"));
  }

  // --- groupScopes correlated-suffix path ---

  /**
   * When a numeric suffix (e.g. {@code "001"}) appears across ≥2 distinct base names (e.g. {@code
   * "payment"} and {@code "dispatch"}), all scopes sharing that suffix are placed in one group
   * keyed by the suffix. The rendered HTML must contain a single {@code <details>} block for the
   * suffix rather than separate per-name groups.
   *
   * <p>Setup: four scopes — {@code payment-001}, {@code dispatch-001}, {@code payment-002}, {@code
   * dispatch-002}. The suffix {@code "001"} and {@code "002"} each appear across two base names, so
   * both are correlated. The output should contain exactly two group headers (one per suffix) and
   * all four scope names inside them.
   */
  @Test
  void correlatedSuffixScopesAreGroupedBySuffix() {
    var t5 = T0.plusMillis(50);
    List<ScopeRecord> scopes =
        List.of(
            scopeWithSuccess(1L, "payment-001", T0, T2),
            scopeWithSuccess(2L, "dispatch-001", T0, T2),
            scopeWithSuccess(3L, "payment-002", T2, T4),
            scopeWithSuccess(4L, "dispatch-002", T2, t5));
    var html = ClassicReport.render(new TraceModel(scopes));

    // All four scope names must appear in the output.
    assertThat(html).contains("payment-001");
    assertThat(html).contains("dispatch-001");
    assertThat(html).contains("payment-002");
    assertThat(html).contains("dispatch-002");

    // The correlated suffixes become group keys — two <details> blocks, one per suffix.
    // Each suffix group contains two scopes, so the summary stat shows "2/" counts.
    assertThat(countOccurrences(html, "<details")).isEqualTo(2);
  }

  // --- scopeOutcome "incomplete" data-outcome attribute ---

  /**
   * A {@link ScopeRecord} whose tasks have {@code null} outcome (e.g. truncated recording) must
   * produce {@code data-outcome="incomplete"} on its {@code <section>} element. This drives the JS
   * filter and must not fall through to {@code "success"} or {@code "failed"}.
   */
  @Test
  void scopeWithNullOutcomeTaskHasIncompleteDataOutcomeAttribute() {
    // TaskRecord with null outcome simulates a truncated recording (no completion event).
    var tasks = List.of(new TaskRecord(1, null, "worker-1", -1L, T1, null, null));
    var scope = new ScopeRecord(1L, "incomplete-scope", "main", -1L, T0, null, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(html).contains("data-outcome=\"incomplete\"");
    assertThat(html).doesNotContain("data-outcome=\"success\"");
    assertThat(html).doesNotContain("data-outcome=\"failed\"");
  }

  @Test
  void unclosedScopeWithAllSuccessfulTasksIsIncompleteInTheFilterBar() {
    var tasks =
        List.of(
            new TaskRecord(
                1, null, "worker-1", -1L, T1, T1.plusMillis(1), new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "unclosed", "main", -1L, T0, null, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(HtmlRenderer.scopeOutcome(scope)).isEqualTo("incomplete");
    assertThat(html).contains("data-outcome=\"incomplete\"");
    assertThat(html).doesNotContain("data-outcome=\"success\"");
  }

  @Test
  void cancelledScopeWhoseOnlyUnfinishedTaskNeverRanIsCancelledInTheFilterBar() {
    var ok =
        new TaskRecord(1, null, "worker-1", -1L, T1, T1.plusMillis(1), new TaskOutcome.Success());
    var neverRan = new TaskRecord(2, null, null, -1L, T1.plusMillis(3), null, null);
    var scope =
        new ScopeRecord(
            1L,
            "cancelled-scope",
            "main",
            -1L,
            T0,
            T1.plusMillis(10),
            List.of(ok, neverRan),
            null,
            T1.plusMillis(2));
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(HtmlRenderer.scopeOutcome(scope)).isEqualTo("cancelled");
    assertThat(html).contains("data-outcome=\"cancelled\"");
    assertThat(html).doesNotContain("data-outcome=\"incomplete\"");
  }

  // --- stack trace rendering ---

  @Test
  void stackTraceIsRenderedWhenNonNull() {
    var trace = "java.lang.IllegalStateException: boom\n\tat com.example.Foo.bar(Foo.java:42)\n";
    var html =
        ClassicReport.render(
            modelWithSingleTask(
                new TaskOutcome.Failed("java.lang.IllegalStateException", "boom", trace)));
    // The <pre> element with class "stack-trace-body" must be present in the body, not just in CSS.
    assertThat(html).contains("<pre class=\"stack-trace-body\">");
    assertThat(html).contains("Foo.java:42");
  }

  @Test
  void stackTraceIsNotRenderedWhenNull() {
    var html =
        ClassicReport.render(
            modelWithSingleTask(
                new TaskOutcome.Failed("java.lang.RuntimeException", "oops", null)));
    assertThat(html).doesNotContain("<pre class=\"stack-trace-body\">");
  }

  @Test
  void stackTraceIsNotRenderedWhenBlank() {
    var html =
        ClassicReport.render(
            modelWithSingleTask(
                new TaskOutcome.Failed("java.lang.RuntimeException", "oops", "   ")));
    assertThat(html).doesNotContain("<pre class=\"stack-trace-body\">");
  }

  @Test
  void stackTraceContentIsHtmlEscaped() {
    var trace = "<script>alert(1)</script>";
    var html =
        ClassicReport.render(
            modelWithSingleTask(
                new TaskOutcome.Failed("java.lang.RuntimeException", "oops", trace)));
    // The injected payload must not appear verbatim — it must be escaped.
    assertThat(html).doesNotContain("<script>alert(1)</script>");
    assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;");
  }

  // --- XSS safety ---

  @Test
  void scopeNameWithSpecialCharsIsEscaped() {
    var html = ClassicReport.render(modelWithSingleSuccessTask("<script>alert(1)</script>"));
    assertThat(html).doesNotContain("<script>alert(1)</script>");
    assertThat(html).contains("&lt;script&gt;");
  }

  // --- task identity attributes (#190) ---

  private static final Pattern TASK_ROW =
      Pattern.compile("<tr data-scope-id=\"(\\d+)\" data-task-id=\"(\\d+)\"><td>(\\d+)</td>");
  private static final Pattern TASK_BAR =
      Pattern.compile(
          "<svg data-scope-id=\"(\\d+)\" data-task-id=\"(\\d+)\" x=\"[^\"]*\" y=\"[^\"]*\""
              + " width=\"[^\"]*\" height=\"18\" overflow=\"hidden\">\n"
              + "<rect [^>]*>\n<title>task (\\d+)[ <]");

  /**
   * Every task bar and every task row carries its own scope's id and its own task id: for a root
   * scope, for a child scope drawn under a parent task, and for the scopes of a repeated-root
   * group. The task id an attribute names is the one the element shows ({@code <td>N} for a row,
   * {@code <title>task N} for a bar), and the scope id is the scope that owns the task, never its
   * parent.
   */
  @Test
  void taskBarsAndRowsCarryTheirOwnScopeAndTaskIds() {
    var root =
        new ScopeRecord(
            10L,
            "checkout",
            "main",
            -1L,
            T0,
            T4,
            List.of(
                task(1, T1, T3, new TaskOutcome.Success()),
                task(2, T1, T2, new TaskOutcome.Failed("java.lang.RuntimeException", null, null))),
            null);
    var child =
        new ScopeRecord(
            20L,
            "payment",
            "worker-1",
            -1L,
            T1,
            T3,
            List.of(task(3, T1, T2, new TaskOutcome.Success()), task(4, T1, null, null)),
            new ScopeRecord.ParentRef(10L, "checkout", 1));
    var t5 = T4.plusMillis(10);
    var t6 = T4.plusMillis(20);
    var groupFirst =
        new ScopeRecord(
            30L,
            "order-1",
            "main",
            -1L,
            T4,
            t5,
            List.of(task(5, T4.plusMillis(1), t5.minusMillis(1), new TaskOutcome.Cancelled())),
            null);
    var groupSecond =
        new ScopeRecord(
            31L,
            "order-2",
            "main",
            -1L,
            t5,
            t6,
            List.of(task(6, t5.plusMillis(1), t6.minusMillis(1), new TaskOutcome.Success())),
            null);
    // The detail view only: the tree view's bars carry the ids too (#69), counted in
    // HtmlRendererTreeTest
    var html =
        HtmlRendererTreeTest.withoutTrees(
            ClassicReport.render(new TraceModel(List.of(root, child, groupFirst, groupSecond))));
    assertThat(countOccurrences(html, "<details class=\"scope-group\"")).isEqualTo(1);

    var expected = Map.of(1L, 10L, 2L, 10L, 3L, 20L, 4L, 20L, 5L, 30L, 6L, 31L);
    var expectedPairs =
        expected.entrySet().stream().map(e -> e.getValue() + ":" + e.getKey()).toList();

    var rowPairs = new ArrayList<String>();
    var rows = TASK_ROW.matcher(html);
    while (rows.find()) {
      assertThat(rows.group(2)).as("row's data-task-id is its own task").isEqualTo(rows.group(3));
      assertThat(Long.parseLong(rows.group(1)))
          .as("row of task %s carries its own scope's id", rows.group(3))
          .isEqualTo(expected.get(Long.parseLong(rows.group(3))));
      rowPairs.add(rows.group(1) + ":" + rows.group(2));
    }
    var barPairs = new ArrayList<String>();
    var bars = TASK_BAR.matcher(html);
    while (bars.find()) {
      assertThat(bars.group(2)).as("bar's data-task-id is its own task").isEqualTo(bars.group(3));
      assertThat(Long.parseLong(bars.group(1)))
          .as("bar of task %s carries its own scope's id", bars.group(3))
          .isEqualTo(expected.get(Long.parseLong(bars.group(3))));
      barPairs.add(bars.group(1) + ":" + bars.group(2));
    }

    // One row and one bar per task, no pair repeated, none missing.
    assertThat(rowPairs).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(expectedPairs);
    assertThat(barPairs).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(expectedPairs);
    // The attributes appear on task bars and rows only, nowhere else.
    assertThat(countOccurrences(html, "data-scope-id=")).isEqualTo(2 * expected.size());
    assertThat(countOccurrences(html, "data-task-id=")).isEqualTo(2 * expected.size());
  }

  // --- helpers ---

  private static TraceModel modelWithSingleSuccessTask(String scopeName) {
    return modelWithSingleTask(scopeName, new TaskOutcome.Success());
  }

  private static TraceModel modelWithSingleTask(TaskOutcome outcome) {
    return modelWithSingleTask("test-scope", outcome);
  }

  private static TraceModel modelWithSingleTask(String scopeName, TaskOutcome outcome) {
    var tasks = List.of(task(1, T1, T2, outcome));
    var scope = new ScopeRecord(1L, scopeName, "main", -1L, T0, T3, tasks, null);
    return new TraceModel(List.of(scope));
  }

  private static TaskRecord task(long id, Instant fork, Instant completion, TaskOutcome outcome) {
    return new TaskRecord(id, null, "worker-" + id, -1L, fork, completion, outcome);
  }

  // --- task name rendering ---

  /** A non-null taskName appears in the table cell, and the SVG bar label includes it. */
  @Test
  void namedTaskAppearsInTableAndBarLabel() {
    var tasks =
        List.of(new TaskRecord(1, "findUser", "worker-1", -1L, T1, T2, new TaskOutcome.Success()));
    // Long enough scope window so the bar gets ≥ 80px and the inline SVG label includes the name.
    var scope = new ScopeRecord(1L, "s", "main", -1L, T0, T3, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(html).contains("findUser");
    // Both the table cell ("findUser") and the SVG label ("#1 findUser") should be present.
    assertThat(countOccurrences(html, "findUser")).isGreaterThanOrEqualTo(2);
  }

  /** A null taskName falls back to a placeholder em-dash in the table; the bar shows just "#N". */
  @Test
  void nullTaskNameFallsBackToPlaceholder() {
    var tasks =
        List.of(new TaskRecord(1, null, "worker-1", -1L, T1, T2, new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "s", "main", -1L, T0, T3, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    // The bar label must still render the index.
    assertThat(html).contains(">#1<");
  }

  /** Task name with HTML metacharacters is escaped, never injected raw into the document. */
  @Test
  void taskNameIsHtmlEscaped() {
    var tasks =
        List.of(
            new TaskRecord(
                1,
                "<script>alert(1)</script>",
                "worker-1",
                -1L,
                T1,
                T2,
                new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "s", "main", -1L, T0, T3, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(html).doesNotContain("<script>alert(1)</script>");
    assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;");
  }

  // --- bar-label width-aware fitting ---
  //
  // Bar width = (task duration / scope duration) * 800px (TIMELINE_W). The bar-label fit
  // logic uses a 7px/char monospace estimate with 8px of padding, so available chars =
  // (barWidth - 8) / 7. The four tests below pin each of the four tiers.

  /**
   * Tier 2: when the full {@code Class#method:line} label doesn't fit but the class-dropped form
   * ({@code method:line}) does, the bar text drops the class prefix.
   */
  @Test
  void barLabelDropsClassPrefixWhenFullNameDoesNotFit() {
    // scope = 100ms, task = 25ms → bar = 200px → ~27 chars budget.
    // Full label "#1 LiveOrderProcessingDemo#runFulfillment:160" = 45 chars → no fit.
    // Shortened "#1 runFulfillment:160" = 21 chars → fits.
    var open = T0;
    var close = T0.plusMillis(100);
    var fork = T0.plusMillis(10);
    var complete = fork.plusMillis(25);
    var tasks =
        List.of(
            new TaskRecord(
                1,
                "LiveOrderProcessingDemo#runFulfillment:160",
                "vt-95",
                -1L,
                fork,
                complete,
                new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "s", "main", -1L, open, close, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    // Bar text shows the class-dropped form.
    assertThat(html).contains(">#1 runFulfillment:160</text>");
    // The full class-prefixed name is NOT in the bar text — but still appears in the
    // table cell and the tooltip <title>.
    assertThat(html).doesNotContain(">#1 LiveOrderProcessingDemo#runFulfillment:160</text>");
    assertThat(html).contains("LiveOrderProcessingDemo#runFulfillment:160");
  }

  /**
   * Tier 3: when even the class-dropped form is too wide, truncate with an ellipsis. The truncation
   * point is deterministic given the 7px/char budget.
   */
  @Test
  void barLabelTruncatesWithEllipsisWhenEvenShortenedFormDoesNotFit() {
    // scope = 200ms, task = 25ms → bar = 100px → 13 chars budget.
    // Shortened "#1 runFulfillment:160" (21 chars) does not fit.
    // Truncated: substring(0,12) + "…" = "#1 runFulfil…" (13 chars).
    var open = T0;
    var close = T0.plusMillis(200);
    var fork = T0.plusMillis(10);
    var complete = fork.plusMillis(25);
    var tasks =
        List.of(
            new TaskRecord(
                1,
                "LiveOrderProcessingDemo#runFulfillment:160",
                "vt-95",
                -1L,
                fork,
                complete,
                new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "s", "main", -1L, open, close, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(html).contains(">#1 runFulfil…</text>");
    // The mid-word hard-clip artefact (a bare letter-tail with no ellipsis) must not appear.
    assertThat(html).doesNotContain(">#1 runFulfil</text>");
  }

  /**
   * Tier 4: when the bar is so narrow that not even {@code "#N x…"} fits, the bar shows the index
   * alone — never a fragment of the name.
   */
  @Test
  void barLabelFallsBackToIndexWhenNoNameCharsFit() {
    // scope = 320ms, task = 25ms → bar = 62.5px → 7 chars budget.
    // Tier 3 minimum is "#N " + 4 chars + "…" = 8 chars → 7 < 8, so falls through to tier 4.
    var open = T0;
    var close = T0.plusMillis(320);
    var fork = T0.plusMillis(10);
    var complete = fork.plusMillis(25);
    var tasks =
        List.of(
            new TaskRecord(
                1,
                "LiveOrderProcessingDemo#runFulfillment:160",
                "vt-95",
                -1L,
                fork,
                complete,
                new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "s", "main", -1L, open, close, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(html).contains(">#1</text>");
    // No name fragment leaks into the bar text.
    assertThat(html).doesNotContain(">#1 run");
    assertThat(html).doesNotContain(">#1 L");
  }

  /**
   * Tier 1: a wide bar shows the complete {@code Class#method:line} label inline — no truncation,
   * no class-prefix drop.
   */
  @Test
  void barLabelKeepsFullNameWhenBarIsWide() {
    // scope = 20ms, task = 18ms → bar = 720px → 101 chars budget.
    // Full "#1 LiveOrderProcessingDemo#runFulfillment:160" (45 chars) fits comfortably.
    var open = T0;
    var close = T0.plusMillis(20);
    var fork = T0.plusMillis(1);
    var complete = T0.plusMillis(19);
    var tasks =
        List.of(
            new TaskRecord(
                1,
                "LiveOrderProcessingDemo#runFulfillment:160",
                "vt-95",
                -1L,
                fork,
                complete,
                new TaskOutcome.Success()));
    var scope = new ScopeRecord(1L, "s", "main", -1L, open, close, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(html).contains(">#1 LiveOrderProcessingDemo#runFulfillment:160</text>");
  }

  private static ScopeRecord scopeWithSuccess(
      long scopeId, String name, Instant open, Instant close) {
    var tasks =
        List.of(task(1, open.plusMillis(1), close.minusMillis(1), new TaskOutcome.Success()));
    return new ScopeRecord(scopeId, name, "main", -1L, open, close, tasks, null);
  }

  private static int countOccurrences(String text, String sub) {
    int count = 0;
    int idx = 0;
    while ((idx = text.indexOf(sub, idx)) != -1) {
      count++;
      idx += sub.length();
    }
    return count;
  }

  // --- JSON export embed ---

  @Test
  void traceDataScriptTagIsEmbedded() {
    var html = ClassicReport.render(modelWithSingleSuccessTask("checkout-flow"));
    assertThat(html).contains("<script type=\"application/json\" id=\"trace-data\">");
  }

  @Test
  void embeddedJsonContainsScopeNames() {
    var html = ClassicReport.render(modelWithSingleSuccessTask("my-unique-scope"));
    // The escaped name appears both inside the JSON and inside the rendered DOM, so just
    // verifying the substring appears in the JSON script body is enough.
    int scriptStart = html.indexOf("id=\"trace-data\">");
    int scriptEnd = html.indexOf("</script>", scriptStart);
    var jsonBody = html.substring(scriptStart, scriptEnd);
    assertThat(jsonBody).contains("\"name\":\"my-unique-scope\"");
  }

  @Test
  void exportJsonButtonIsRendered() {
    var html = ClassicReport.render(modelWithSingleSuccessTask("scope"));
    assertThat(html).contains("id=\"export-json\"");
  }

  // --- errors-only filter button ---

  @Test
  void errorsOnlyButtonIsRendered() {
    var html = ClassicReport.render(modelWithSingleSuccessTask("scope"));
    assertThat(html).contains("id=\"errors-only\"");
  }

  // --- deep-link anchor ---

  @Test
  void rootScopeRendersDeepLinkAnchor() {
    var html = ClassicReport.render(modelWithSingleSuccessTask("scope"));
    // Each root scope gets an <a class="anchor-link" href="#scope-N">.
    assertThat(html).contains("class=\"anchor-link\" href=\"#scope-0\"");
  }

  @Test
  void anchorLinkOmittedForChildScope() {
    // Build a parent scope and a child scope. The child has parent != null and should
    // NOT receive an anchor link (only root scopes do).
    var parentTasks = List.of(task(1, T1, T2, new TaskOutcome.Success()));
    var parent = new ScopeRecord(1L, "parent", "main", -1L, T0, T3, parentTasks, null);
    var childParent = new ScopeRecord.ParentRef(1L, "parent", 1L);
    var child =
        new ScopeRecord(
            2L, "child", "vt-9", 9L, T1.plusMillis(1), T2.minusMillis(1), List.of(), childParent);
    var html = ClassicReport.render(new TraceModel(List.of(parent, child)));
    // anchor only for the root scope (scope-0); no anchor for child.
    assertThat(html).contains("class=\"anchor-link\" href=\"#scope-0\"");
    // The child renders inside the parent's section; its own <h2> must not include an anchor.
    int childIdx = html.indexOf("<h2>child");
    assertThat(childIdx).isPositive();
    int childH2End = html.indexOf("</h2>", childIdx);
    assertThat(html.substring(childIdx, childH2End)).doesNotContain("anchor-link");
  }

  // --- recording notice (#68) ---

  private static final String NOTICE_START = "<div id=\"recording-notice\"";
  private static final String NOTICE_END = "JFR buffer tuning</a>.</p>\n</div>\n";

  /**
   * A model with every count of {@code missingEvents()} non-zero and distinct: {@code (2, 3, 1, 4,
   * 5, 6)}. A closed scope with one task with no completion; an open scope with three; an open
   * scope with none; and {@code LeftOut(4, 5, 6)}.
   */
  static TraceModel modelWithEveryCountNonZero() {
    var closed =
        new ScopeRecord(
            1L,
            "closed",
            "main",
            -1L,
            T0,
            T4,
            List.of(task(1, T1, T2, new TaskOutcome.Success()), task(2, T1, null, null)),
            null);
    var open =
        new ScopeRecord(
            2L,
            "open",
            "main",
            -1L,
            T1,
            null,
            List.of(task(1, T1, null, null), task(2, T2, null, null), task(3, T3, null, null)),
            null);
    var empty = new ScopeRecord(3L, "empty-open", "main", -1L, T2, null, List.of(), null);
    return new TraceModel(List.of(closed, open, empty), new TraceModel.LeftOut(4, 5, 6));
  }

  private static String notice(String html) {
    int start = html.indexOf(NOTICE_START);
    assertThat(start).as("the report has a recording notice").isNotNegative();
    int end = html.indexOf(NOTICE_END, start);
    assertThat(end).as("the notice ends with the buffer-tuning link").isNotNegative();
    return html.substring(start, end + NOTICE_END.length());
  }

  @Test
  void completeModelHasNoRecordingNotice() {
    var html = ClassicReport.render(modelWithSingleSuccessTask("complete"));
    assertThat(html).doesNotContain("recording-notice").doesNotContain("data-kind=");
  }

  @Test
  void emptyModelWithNothingLeftOutHasNoRecordingNotice() {
    var html = ClassicReport.render(new TraceModel(List.of()));
    assertThat(html).doesNotContain("recording-notice");
  }

  /** Both tiers, missing first, every item, and the link once: the full text is pinned. */
  @Test
  void everyCountNonZeroRendersBothPartsMissingFirst() {
    var html = ClassicReport.render(modelWithEveryCountNonZero());

    assertThat(notice(html))
        .isEqualTo(
            """
            <div id="recording-notice" style="border:1px solid var(--border);background:var(--th-bg);color:var(--fg);padding:0.25rem 0.75rem;margin-bottom:1rem;font-size:0.85rem">
            <div data-kind="missing">
            <p><strong>Events are missing from this recording.</strong> The report cannot show what they recorded.</p>
            <ul>
            <li>Tasks with no completion event although their scope closed: 1. The report draws them as incomplete.</li>
            <li>Completion events with no TaskForked event: 4. They are left out of the report.</li>
            <li>Scopes with no ScopeOpened event: 5, holding 6 events. They are left out of the report. A scope opened before the recording started has no ScopeOpened event either.</li>
            </ul>
            </div>
            <div data-kind="unfinished">
            <p><strong>Some scopes had not finished when the recording ended.</strong> Scopes with no close event: 2; tasks in them with no completion event: 3. They were still running when the recording was written, as in a recording dumped from a running program, or JFR dropped their end events.</p>
            </div>
            <p>JFR drops events when a thread's buffer fills: see <a href="https://github.com/ionut-banu/scope-tracer/blob/main/docs/jfr-events.md#high-volume-recordings-jfr-buffer-tuning" target="_blank" rel="noopener" style="color:var(--link)">JFR buffer tuning</a>.</p>
            </div>
            """);
    assertThat(countOccurrences(html, "recording-notice")).isEqualTo(1);
    assertThat(countOccurrences(html, AnalyzerMain.BUFFER_TUNING_URL)).isEqualTo(1);
    assertThat(html.indexOf("data-kind=\"missing\""))
        .isLessThan(html.indexOf("data-kind=\"unfinished\""));
  }

  @Test
  void noticeIsAfterTheLegendAndBeforeTheSummary() {
    var html = ClassicReport.render(modelWithEveryCountNonZero());

    int legend = html.indexOf("<div class=\"legend\">");
    int notice = html.indexOf(NOTICE_START);
    int summary = html.indexOf("<p class=\"summary\">");
    assertThat(legend).isNotNegative();
    assertThat(notice).isGreaterThan(legend).isLessThan(summary);
  }

  @Test
  void onlyUnfinishedRendersTheUnfinishedPartAlone() {
    var tasks = List.of(task(1, T1, null, null));
    var scope = new ScopeRecord(1L, "running", "main", -1L, T0, null, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(notice(html))
        .contains(
            "<div data-kind=\"unfinished\">\n<p><strong>Some scopes had not finished when the"
                + " recording ended.</strong> Scopes with no close event: 1; tasks in them with no"
                + " completion event: 1. They were still running when the recording was written,"
                + " as in a recording dumped from a running program, or JFR dropped their end"
                + " events.</p>\n</div>\n")
        .doesNotContain("data-kind=\"missing\"")
        .contains("JFR buffer tuning</a>");
  }

  /** The unfinished part always shows both numbers, a 0 included. */
  @Test
  void openScopeWithNoTasksShowsZeroTasks() {
    var scope = new ScopeRecord(1L, "idle", "main", -1L, T0, null, List.of(), null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(notice(html))
        .contains("Scopes with no close event: 1; tasks in them with no completion event: 0.")
        .doesNotContain("data-kind=\"missing\"");
  }

  /** Each missing item appears only for its own non-zero count. */
  @Test
  void onlyCompletionsWithoutForkRendersThatOneItem() {
    var html =
        ClassicReport.render(
            new TraceModel(
                modelWithSingleSuccessTask("s").scopes(), new TraceModel.LeftOut(1, 0, 0)));

    var notice = notice(html);
    assertThat(notice)
        .contains(
            "<ul>\n<li>Completion events with no TaskForked event: 1. They are left out of the"
                + " report.</li>\n</ul>")
        .doesNotContain("data-kind=\"unfinished\"");
    assertThat(countOccurrences(notice, "<li>")).isEqualTo(1);
  }

  @Test
  void onlyTasksWithoutCompletionInAClosedScopeRendersThatOneItem() {
    var tasks = List.of(task(1, T1, T2, new TaskOutcome.Success()), task(2, T1, null, null));
    var scope = new ScopeRecord(1L, "closed", "main", -1L, T0, T3, tasks, null);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    var notice = notice(html);
    assertThat(notice)
        .contains(
            "<ul>\n<li>Tasks with no completion event although their scope closed: 1. The"
                + " report draws them as incomplete.</li>\n</ul>")
        .doesNotContain("data-kind=\"unfinished\"");
    assertThat(countOccurrences(notice, "<li>")).isEqualTo(1);
  }

  /** A model whose events all lack ScopeOpened: the notice comes before "No scopes found". */
  @Test
  void emptyModelWithLeftOutEventsHasTheNoticeBeforeNoScopesFound() {
    var html = ClassicReport.render(new TraceModel(List.of(), new TraceModel.LeftOut(0, 3, 9)));

    var notice = notice(html);
    assertThat(notice)
        .contains(
            "<li>Scopes with no ScopeOpened event: 3, holding 9 events. They are left out of the"
                + " report. A scope opened before the recording started has no ScopeOpened event"
                + " either.</li>")
        .doesNotContain("data-kind=\"unfinished\"");
    assertThat(html.indexOf(NOTICE_START))
        .isLessThan(html.indexOf("No scopes found in recording."));
  }

  // --- cancellation (#65) ---

  private static final Instant C = T0.plusMillis(15);

  private static ScopeRecord cancelledScope(
      long scopeId, String name, Instant close, List<TaskRecord> tasks) {
    return new ScopeRecord(scopeId, name, "main", -1L, T0, close, tasks, null, C);
  }

  private static String section(String html, String name) {
    int start = html.indexOf("<h2>" + name);
    assertThat(start).as("section " + name).isGreaterThanOrEqualTo(0);
    int end = html.indexOf("</section>", start);
    return html.substring(start, end);
  }

  @Test
  void scopeMetaEndsWithTheCancelOffsetAndHowLongCloseWaited() {
    var scope = cancelledScope(1L, "cancelled", T4, List.of(task(1, T1, T2, null)));

    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(html)
        .contains(
            "&nbsp;|&nbsp; tasks: 1 &nbsp;|&nbsp; cancelled: +15.00ms, closed 25.00ms later</div>");
  }

  @Test
  void scopeMetaWithoutCloseTimeEndsWithTheCancelOffsetOnly() {
    var scope = cancelledScope(1L, "still-open", null, List.of(task(1, T1, null, null)));

    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(html).contains("&nbsp;|&nbsp; tasks: 1 &nbsp;|&nbsp; cancelled: +15.00ms</div>");
    assertThat(html).doesNotContain(" later</div>");
  }

  /** No cancel thread is known here, so the cancelled task names no cancelling task (#252). */
  @Test
  void eachOutcomeOfATaskRunningAtCancellationGetsItsTextInTheCellAndTheBarTitle() {
    var tasks =
        List.of(
            task(1, T1, T0.plusMillis(17), new TaskOutcome.Cancelled()),
            task(2, T1, T0.plusMillis(25), new TaskOutcome.Success()),
            task(3, T1, T3, new TaskOutcome.Failed("java.lang.IllegalStateException", "x", null)));
    var html = ClassicReport.render(new TraceModel(List.of(cancelledScope(1L, "s", T4, tasks))));

    assertThat(html)
        .contains(
            "<span class=\"outcome-cancelled\">cancelled</span>"
                + " <span class=\"after-cancel\">stopped +2.00ms after cancel</span></td>")
        .contains(
            "<span class=\"outcome-success\">success</span>"
                + " <span class=\"after-cancel\">returned +10.00ms after cancel</span></td>")
        .contains(
            "<span class=\"outcome-failed\">failed: java.lang.IllegalStateException: x</span>"
                + " <span class=\"after-cancel\">threw +15.00ms after cancel</span></td>");
    assertThat(html)
        .contains("| cancelled · stopped +2.00ms after cancel</title>")
        .contains("| success · returned +10.00ms after cancel</title>")
        .contains(
            "| failed: java.lang.IllegalStateException: x · threw +15.00ms after cancel</title>");
    assertThat(countOccurrences(html, "class=\"after-cancel\"")).isEqualTo(3);
  }

  /** Completed at C, forked after C, or never completed: not running at cancellation. */
  @Test
  void noTextForATaskNotRunningAtCancellation() {
    var tasks =
        List.of(
            task(1, T1, C, new TaskOutcome.Failed("java.lang.RuntimeException", null, null)),
            task(2, T0.plusMillis(16), T3, new TaskOutcome.Success()),
            task(3, T1, null, null),
            task(4, T0, T1, new TaskOutcome.Success()));
    var html = ClassicReport.render(new TraceModel(List.of(cancelledScope(1L, "s", T4, tasks))));

    assertThat(html).doesNotContain("after-cancel\"").doesNotContain("after cancel");
  }

  @Test
  void aTaskForkedAtTheCancelTimeIsRunningAtCancellation() {
    var tasks = List.of(task(1, C, T2, new TaskOutcome.Success()));
    var html = ClassicReport.render(new TraceModel(List.of(cancelledScope(1L, "s", T4, tasks))));

    assertThat(html).contains("<span class=\"after-cancel\">returned +5.00ms after cancel</span>");
  }

  @Test
  void oneCancelMarkerWithItsTitleAndNoIds() {
    var tasks = List.of(task(1, T1, T2, new TaskOutcome.Cancelled()));
    var html = ClassicReport.render(new TraceModel(List.of(cancelledScope(7L, "s", T4, tasks))));

    assertThat(countOccurrences(html, "<line class=\"cancel-marker\"")).isEqualTo(1);
    // 15 ms into a 40 ms scope, on an 800-wide timeline; from the scope bar's top to the axis
    // (32 + 1 task * 26 + 6)
    assertThat(html)
        .contains(
            "<line class=\"cancel-marker\" x1=\"300.00\" y1=\"2\" x2=\"300.00\" y2=\"64\">\n"
                + "<title>scope cancelled +15.00ms</title>\n</line>\n");
    var marker = html.substring(html.indexOf("<line class=\"cancel-marker\""));
    marker = marker.substring(0, marker.indexOf("</line>"));
    assertThat(marker).doesNotContain("data-scope-id").doesNotContain("data-task-id");
    // the rows and bars still carry exactly one pair of ids each
    assertThat(countOccurrences(html, "data-scope-id=")).isEqualTo(2);
  }

  @Test
  void cancelledAllSuccessScopeHasNoCriticalPath() {
    var tasks =
        List.of(
            task(1, T1, T2, new TaskOutcome.Success()), task(2, T1, T3, new TaskOutcome.Success()));
    var cancelled =
        ClassicReport.render(new TraceModel(List.of(cancelledScope(1L, "s", T4, tasks))));
    var plain =
        ClassicReport.render(
            new TraceModel(List.of(new ScopeRecord(1L, "s", "main", -1L, T0, T4, tasks, null))));

    assertThat(plain).contains("stroke=\"#d97706\"").contains("critical-path-note\">");
    assertThat(cancelled)
        .doesNotContain("stroke=\"#d97706\"")
        .doesNotContain("critical-path-note\">")
        .doesNotContain("critical path +");
  }

  /**
   * The eight-argument constructor and a null cancelTime render byte for byte the same. A scope
   * with no cancelTime names no cancelling task, even with a failed task in it (#252): the earliest
   * failure is no longer guessed.
   */
  @Test
  void aScopeWithoutCancelTimeRendersAsBefore() {
    var tasks =
        List.of(
            task(1, T1, T2, new TaskOutcome.Failed("java.lang.RuntimeException", "boom", null)),
            task(2, T1, T3, new TaskOutcome.Cancelled()),
            task(3, T1, T4, new TaskOutcome.Success()));
    var eight = new ScopeRecord(1L, "s", "main", -1L, T0, T4, tasks, null);
    var nine = new ScopeRecord(1L, "s", "main", -1L, T0, T4, tasks, null, null);
    assertThat(nine).isEqualTo(eight);

    var html = ClassicReport.render(new TraceModel(List.of(eight)));

    assertThat(html)
        .doesNotContain("cancel-marker")
        .doesNotContain("after-cancel")
        .doesNotContain("cancelled: +")
        .contains("&nbsp;|&nbsp; tasks: 3</div>")
        .contains("<span class=\"outcome-cancelled\">cancelled</span></td>")
        .contains("| cancelled</title>")
        .doesNotContain("cancelled ← #");
    assertThat(ClassicReport.render(new TraceModel(List.of(nine)))).isEqualTo(html);
  }

  /** A nested scope measures its tasks against its own cancel time, not its parent's. */
  @Test
  void nestedScopeTwoLevelsDownUsesItsOwnCancelTime() {
    var rootTasks = List.of(task(1, T0, T4, new TaskOutcome.Success()));
    var root = new ScopeRecord(1L, "root", "main", 1L, T0, T4, rootTasks, null, null);
    var midTasks = List.of(task(1, T0.plusMillis(2), T4, new TaskOutcome.Success()));
    var mid =
        new ScopeRecord(
            2L,
            "mid",
            "worker-1",
            -1L,
            T0.plusMillis(1),
            T4,
            midTasks,
            new ScopeRecord.ParentRef(1L, "root", 1L),
            T0.plusMillis(5));
    var innerTasks =
        List.of(
            task(1, T0.plusMillis(3), T0.plusMillis(30), new TaskOutcome.Cancelled()),
            task(2, T0.plusMillis(3), T0.plusMillis(8), new TaskOutcome.Success()));
    var inner =
        new ScopeRecord(
            3L,
            "inner",
            "worker-2",
            -1L,
            T0.plusMillis(3),
            T0.plusMillis(31),
            innerTasks,
            new ScopeRecord.ParentRef(2L, "mid", 1L),
            T0.plusMillis(20));

    var html = ClassicReport.render(new TraceModel(List.of(root, mid, inner)));

    var innerSection = section(html, "inner");
    assertThat(innerSection)
        .contains("cancelled: +17.00ms, closed 11.00ms later")
        .contains("stopped +10.00ms after cancel")
        .doesNotContain("returned +")
        .contains("<title>scope cancelled +17.00ms</title>");
    var midSection = section(html, "mid");
    assertThat(midSection)
        .contains("cancelled: +4.00ms")
        .contains("returned +35.00ms after cancel")
        .doesNotContain("stopped +");
    // the root's section holds the tree view (#69), which draws mid's and inner's markers
    assertThat(HtmlRendererTreeTest.withoutTrees(section(html, "root")))
        .doesNotContain("cancel-marker")
        .doesNotContain("after-cancel");
  }

  /** Same-named root scopes: only the one with a cancelTime gets the marker and the spans. */
  @Test
  void ofTwoSameNamedScopesOnlyTheCancelledOneGetsMarkerAndSpans() {
    var tasks = List.of(task(1, T1, T2, new TaskOutcome.Cancelled()));
    var plain = new ScopeRecord(1L, "twin", "main", -1L, T0, T4, tasks, null);
    var cancelled = new ScopeRecord(2L, "twin", "main", -1L, T0.plusMillis(1), T4, tasks, null, C);

    var html = ClassicReport.render(new TraceModel(List.of(plain, cancelled)));

    int first = html.indexOf("<section id=\"scope-0\"");
    int second = html.indexOf("<section id=\"scope-1\"");
    assertThat(first).isPositive();
    assertThat(second).isGreaterThan(first);
    var firstSection = html.substring(first, second);
    var secondSection = html.substring(second, html.indexOf("</section>", second));
    assertThat(firstSection)
        .contains("data-scope-id=\"1\"")
        .doesNotContain("cancel-marker")
        .doesNotContain("after-cancel")
        .doesNotContain("cancelled: +");
    assertThat(secondSection)
        .contains("data-scope-id=\"2\"")
        .contains("<line class=\"cancel-marker\"")
        .contains("stopped +5.00ms after cancel")
        .contains("cancelled: +14.00ms");
  }

  // --- cancel attribution (#252) ---

  private static final Instant AFTER_C = C.plusMillis(1);

  private static TaskRecord on(
      long id, long thread, Instant fork, Instant completion, TaskOutcome outcome) {
    return new TaskRecord(id, null, "", thread, fork, completion, outcome);
  }

  private static ScopeRecord cancelledOn(
      long scopeId, String name, Long cancelThreadId, List<TaskRecord> tasks) {
    return new ScopeRecord(scopeId, name, "main", 1L, T0, T4, tasks, null, C, cancelThreadId);
  }

  private static TaskOutcome failure() {
    return new TaskOutcome.Failed("java.lang.IllegalStateException", "x", null);
  }

  private static final String CANCELLED_CELL = "<span class=\"outcome-cancelled\">cancelled</span>";

  private static String cancelledBy(long n) {
    return "<span class=\"outcome-cancelled\">cancelled ← #" + n + "</span>";
  }

  /** The Outcome cell of a task's row, from its opening tag to its closing one. */
  private static String row(String html, long scopeId, long taskId) {
    int at = html.indexOf("<tr data-scope-id=\"" + scopeId + "\" data-task-id=\"" + taskId + "\">");
    assertThat(at).as("row %d/%d", scopeId, taskId).isNotNegative();
    return html.substring(at, html.indexOf("</tr>", at));
  }

  /** The {@code <title>} of a task's bar. */
  private static String barTitle(String html, long scopeId, long taskId) {
    int at = html.indexOf("<svg data-scope-id=\"" + scopeId + "\" data-task-id=\"" + taskId + "\"");
    assertThat(at).as("bar %d/%d", scopeId, taskId).isNotNegative();
    int title = html.indexOf("<title>", at);
    return html.substring(title, html.indexOf("</title>", title));
  }

  /**
   * {@code anySuccessfulOrThrow}: a failure that cancels nothing, then the success the joiner
   * cancels on (its thread is the cancel event's), then the cancelled tasks.
   */
  @Test
  void aSuccessThatCancelsIsNamedAndTheEarlierFailureIsNot() {
    var tasks =
        List.of(
            on(1, 11, T0, T1, failure()),
            on(2, 12, T0, C, new TaskOutcome.Success()),
            on(3, 13, T0, AFTER_C, new TaskOutcome.Cancelled()),
            on(4, 14, T0, AFTER_C, new TaskOutcome.Cancelled()));
    var html = ClassicReport.render(new TraceModel(List.of(cancelledOn(1L, "any", 12L, tasks))));

    assertThat(row(html, 1, 3)).contains(cancelledBy(2));
    assertThat(row(html, 1, 4)).contains(cancelledBy(2));
    assertThat(barTitle(html, 1, 3)).contains("| cancelled ← #2 · stopped +1.00ms after cancel");
    assertThat(barTitle(html, 1, 4)).contains("| cancelled ← #2 · stopped +1.00ms after cancel");
    assertThat(html).doesNotContain("cancelled ← #1");
  }

  /** The default joiner: the failure is on the cancel event's thread, and is named as before. */
  @Test
  void aFailureThatCancelsIsNamed() {
    var tasks =
        List.of(
            on(1, 11, T0, T1, new TaskOutcome.Success()),
            on(2, 12, T0, C, failure()),
            on(3, 13, T0, AFTER_C, new TaskOutcome.Cancelled()));
    var html = ClassicReport.render(new TraceModel(List.of(cancelledOn(1L, "ff", 12L, tasks))));

    assertThat(row(html, 1, 3)).contains(cancelledBy(2));
    assertThat(barTitle(html, 1, 3)).contains("| cancelled ← #2 · ");
  }

  /**
   * Two failures: the one on the cancel event's thread is named, whichever completed first by the
   * clock. The time only rules out a task that completed after the cancel.
   */
  @Test
  void ofTwoFailuresTheOneOnTheCancelThreadIsNamed() {
    var tasks =
        List.of(
            on(1, 11, T0, T1, failure()),
            on(2, 12, T0, T0.plusMillis(12), failure()),
            on(3, 13, T0, AFTER_C, new TaskOutcome.Cancelled()));
    var onFirst = ClassicReport.render(new TraceModel(List.of(cancelledOn(1L, "two", 11L, tasks))));
    var onSecond =
        ClassicReport.render(new TraceModel(List.of(cancelledOn(1L, "two", 12L, tasks))));

    assertThat(row(onFirst, 1, 3)).contains(cancelledBy(1));
    assertThat(onFirst).doesNotContain("cancelled ← #2");
    assertThat(row(onSecond, 1, 3)).contains(cancelledBy(2));
    assertThat(onSecond).doesNotContain("cancelled ← #1");
  }

  /**
   * A quorum: the success that reached it is named, not an earlier success nor a failed replica.
   */
  @Test
  void theSuccessThatReachedAQuorumIsNamed() {
    var tasks =
        List.of(
            on(1, 11, T0, T1, failure()),
            on(2, 12, T0, T2.minusMillis(8), new TaskOutcome.Success()),
            on(3, 13, T0, C, new TaskOutcome.Success()),
            on(4, 14, T0, AFTER_C, new TaskOutcome.Cancelled()));
    var html = ClassicReport.render(new TraceModel(List.of(cancelledOn(1L, "quorum", 13L, tasks))));

    assertThat(row(html, 1, 4)).contains(cancelledBy(3));
    assertThat(html).doesNotContain("cancelled ← #1").doesNotContain("cancelled ← #2");
  }

  /**
   * A task that ended by its own {@code InterruptedException} before the cancel reads plain
   * cancelled; one that ended at the cancel time or after it names the cancelling task.
   */
  @Test
  void aTaskCancelledBeforeTheCancelTimeIsNotBlamedOnIt() {
    var tasks =
        List.of(
            on(1, 11, T0, C.minusMillis(1), new TaskOutcome.Cancelled()),
            on(2, 12, T0, C, failure()),
            on(3, 13, T0, C, new TaskOutcome.Cancelled()),
            on(4, 14, T0, AFTER_C, new TaskOutcome.Cancelled()));
    var html = ClassicReport.render(new TraceModel(List.of(cancelledOn(1L, "s", 12L, tasks))));

    assertThat(row(html, 1, 1)).contains(CANCELLED_CELL).doesNotContain("← #");
    assertThat(barTitle(html, 1, 1)).endsWith("| cancelled");
    assertThat(row(html, 1, 3)).contains(cancelledBy(2));
    assertThat(row(html, 1, 4)).contains(cancelledBy(2));
  }

  /**
   * The cancelling task is itself cancelled (its own {@code InterruptedException}, which the
   * default joiner cancels on) and completed exactly at the cancel time: it is never shown as
   * cancelled by itself, while a sibling cancelled after it names it.
   */
  @Test
  void theCancellingTaskIsNeverShownAsCancelledByItself() {
    var tasks =
        List.of(
            on(1, 11, T0, C, new TaskOutcome.Cancelled()),
            on(2, 12, T0, AFTER_C, new TaskOutcome.Cancelled()));
    var html = ClassicReport.render(new TraceModel(List.of(cancelledOn(1L, "self", 11L, tasks))));

    assertThat(HtmlRenderer.cancellingTaskId(cancelledOn(1L, "self", 11L, tasks))).isEqualTo(1L);
    assertThat(row(html, 1, 1)).contains(CANCELLED_CELL).doesNotContain("← #");
    assertThat(barTitle(html, 1, 1)).endsWith("| cancelled");
    assertThat(row(html, 1, 2)).contains(cancelledBy(1));
  }

  /**
   * No cancelTime: plain cancelled in the cell and the title, even with a failure and a thread that
   * would match.
   */
  @Test
  void aScopeWithNoCancelTimeNamesNoCancellingTaskEvenWithAFailure() {
    var tasks =
        List.of(on(1, 11, T0, T1, failure()), on(2, 12, T0, T3, new TaskOutcome.Cancelled()));
    var scope = new ScopeRecord(1L, "s", "main", 1L, T0, T4, tasks, null, null, 11L);

    var html = ClassicReport.render(new TraceModel(List.of(scope)));

    assertThat(row(html, 1, 2)).contains(CANCELLED_CELL);
    assertThat(barTitle(html, 1, 2)).endsWith("| cancelled");
    assertThat(html).doesNotContain("cancelled ← #");
    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(-1L);
  }

  /**
   * No task to name, and a report byte for byte that of an unknown cancel thread: the cancel was
   * asked for in {@code onFork} (the owner's thread), its thread ran no task of the scope, the task
   * on it completed after the cancel, or that task's completion event was dropped (its thread is
   * then unknown, and the missing-events notice is what it was). On the owner's thread the report
   * differs only by that notice and by the missing count in the embedded {@code trace-data} JSON:
   * task 4, the latest fork before the cancel, is then the fork whose own {@code onFork} cancelled,
   * which never ran and is not counted as missing (#260). With those two cut out, it is byte for
   * byte the same.
   */
  @Test
  void aCancelThreadWithNoMatchingTaskNamesNone() {
    var tasks =
        List.of(
            on(1, 11, T0, T1, failure()),
            on(2, 12, T0, T3, new TaskOutcome.Success()),
            on(3, 13, T0, AFTER_C, new TaskOutcome.Cancelled()),
            on(4, -1, T0, null, null));
    var unknown = ClassicReport.render(new TraceModel(List.of(cancelledOn(1L, "s", null, tasks))));
    assertThat(row(unknown, 1, 3)).contains(CANCELLED_CELL);
    assertThat(unknown).doesNotContain("cancelled ← #").contains("recording-notice");

    // 99 = no task's thread, 12 = completed after the cancel, -1 = the unknown thread of a task
    // whose completion is missing
    for (long thread : new long[] {99L, 12L, -1L}) {
      var scope = cancelledOn(1L, "s", thread, tasks);
      assertThat(HtmlRenderer.cancellingTaskId(scope)).as("thread %d", thread).isEqualTo(-1L);
      assertThat(ClassicReport.render(new TraceModel(List.of(scope))))
          .as("thread %d", thread)
          .isEqualTo(unknown);
    }

    // 1 = the owner (onFork)
    var onFork = cancelledOn(1L, "s", 1L, tasks);
    assertThat(onFork.cancelledByItsOwnFork(tasks.get(3))).isTrue();
    // the fork that never started is the cancelling task (#267)
    assertThat(HtmlRenderer.cancellingTaskId(onFork)).isEqualTo(4L);
    var html = ClassicReport.render(new TraceModel(List.of(onFork)));
    assertThat(html).doesNotContain("recording-notice");
    assertThat(row(html, 1, 3)).contains("cancelled ← #4</span>");
    assertThat(row(html, 1, 4)).contains("never started: its fork cancelled the scope");
    assertThat(traceData(html)).isNotEqualTo(traceData(unknown));
  }

  private static final String TRACE_DATA_OPEN =
      "<script type=\"application/json\" id=\"trace-data\">";

  /** The embedded {@code trace-data} JSON of a report. */
  private static String traceData(String html) {
    int from = html.indexOf(TRACE_DATA_OPEN);
    assertThat(from).as("trace-data script").isNotNegative();
    int start = from + TRACE_DATA_OPEN.length();
    return html.substring(start, html.indexOf("</script>", start));
  }

  /**
   * {@code html} with its {@code trace-data} script and its {@code recording-notice} div, if any,
   * cut out.
   */
  private static String withoutNoticeAndTraceData(String html) {
    int script = html.indexOf(TRACE_DATA_OPEN);
    assertThat(script).as("trace-data script").isNotNegative();
    String scriptEnd = "</script>\n";
    int afterScript = html.indexOf(scriptEnd, script) + scriptEnd.length();
    String cut = html.substring(0, script) + html.substring(afterScript);
    int notice = cut.indexOf("<div id=\"recording-notice\"");
    if (notice < 0) return cut;
    String noticeEnd = "tuning</a>.</p>\n</div>\n";
    int afterNotice = cut.indexOf(noticeEnd, notice);
    assertThat(afterNotice).as("end of the recording notice").isNotNegative();
    return cut.substring(0, notice) + cut.substring(afterNotice + noticeEnd.length());
  }

  /**
   * Two tasks on the cancel thread (a hand-made model): exactly one must match, so none is named.
   */
  @Test
  void twoTasksOnTheCancelThreadNameNone() {
    var tasks =
        List.of(
            on(1, 11, T0, T1, failure()),
            on(2, 11, T0, C, failure()),
            on(3, 13, T0, AFTER_C, new TaskOutcome.Cancelled()));
    var scope = cancelledOn(1L, "s", 11L, tasks);

    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(-1L);
    assertThat(row(ClassicReport.render(new TraceModel(List.of(scope))), 1, 3))
        .contains(CANCELLED_CELL);
  }

  /**
   * Two levels of nesting, each scope matched on its own tasks and cancel time. The root's failure
   * labels the root's cancelled task only; the middle scope's cancel event is on the thread of a
   * root task (its owner's), so nothing in it is named; the inner scope names its own task.
   */
  @Test
  void nestedScopesAreEachMatchedOnTheirOwnTasks() {
    // root: task 1 fails at C on thread 11 and cancels; task 2 (thread 12) opens mid; task 3 is
    // cancelled
    var root =
        new ScopeRecord(
            1L,
            "root",
            "main",
            1L,
            T0,
            T4,
            List.of(
                on(1, 11, T0, C, failure()),
                on(2, 12, T0, T3, new TaskOutcome.Cancelled()),
                on(3, 13, T0, AFTER_C, new TaskOutcome.Cancelled())),
            null,
            C,
            11L);
    // mid, owned by thread 12: cancelled on thread 12 (onFork, its owner) and also on a thread
    // where a root task completed before mid's cancel time; neither is one of mid's tasks
    var midTasks =
        List.of(on(1, 21, T1, T2, failure()), on(2, 22, T1, T3, new TaskOutcome.Cancelled()));
    var midParent = new ScopeRecord.ParentRef(1L, "root", 2L);
    var mid =
        new ScopeRecord(2L, "mid", "", 12L, T1, T3, midTasks, midParent, T2.plusMillis(1), 12L);
    var midOnRootThread =
        new ScopeRecord(2L, "mid", "", 12L, T1, T3, midTasks, midParent, T2.plusMillis(1), 11L);
    // inner, owned by thread 22: its task 1 succeeds on thread 31 and cancels (anySuccessful)
    var inner =
        new ScopeRecord(
            3L,
            "inner",
            "",
            22L,
            T1,
            T3,
            List.of(
                on(1, 31, T1, T2, new TaskOutcome.Success()),
                on(2, 32, T1, T3, new TaskOutcome.Cancelled())),
            new ScopeRecord.ParentRef(2L, "mid", 2L),
            T2,
            31L);

    for (var m : List.of(mid, midOnRootThread)) {
      var html = ClassicReport.render(new TraceModel(List.of(root, m, inner)));

      assertThat(row(html, 1, 2)).contains(cancelledBy(1));
      assertThat(row(html, 1, 3)).contains(cancelledBy(1));
      assertThat(row(html, 2, 2)).contains(CANCELLED_CELL).doesNotContain("← #");
      assertThat(barTitle(html, 2, 2)).doesNotContain("← #");
      assertThat(row(html, 3, 2)).contains(cancelledBy(1));
      assertThat(section(html, "mid")).doesNotContain("cancelled ← #");
    }
  }

  /** Two scopes with one name: each names its own task, from its own cancel thread. */
  @Test
  void twoSameNamedScopesEachNameTheirOwnTask() {
    var first =
        cancelledOn(
            1L,
            "twin",
            11L,
            List.of(
                on(1, 11, T0, C, failure()), on(2, 12, T0, AFTER_C, new TaskOutcome.Cancelled())));
    var second =
        new ScopeRecord(
            2L,
            "twin",
            "main",
            1L,
            T0.plusMillis(1),
            T4,
            List.of(
                on(1, 21, T0.plusMillis(1), T1, failure()),
                on(2, 22, T0.plusMillis(1), C, new TaskOutcome.Success()),
                on(3, 23, T0.plusMillis(1), AFTER_C, new TaskOutcome.Cancelled())),
            null,
            C,
            22L);

    var html = ClassicReport.render(new TraceModel(List.of(first, second)));

    assertThat(row(html, 1, 2)).contains(cancelledBy(1));
    assertThat(row(html, 2, 3)).contains(cancelledBy(2));
  }

  /**
   * The cancel thread is not in the JSON (#252): a model with one gives the JSON of one without.
   */
  @Test
  void theCancelThreadChangesNothingButTheLabels() {
    var tasks =
        List.of(on(1, 11, T0, C, failure()), on(2, 12, T0, AFTER_C, new TaskOutcome.Cancelled()));
    var known = new TraceModel(List.of(cancelledOn(1L, "s", 11L, tasks)));
    var unknown = new TraceModel(List.of(cancelledOn(1L, "s", null, tasks)));

    assertThat(TraceModelJson.toJson(known)).isEqualTo(TraceModelJson.toJson(unknown));
    assertThat(ClassicReport.render(known).replace("cancelled ← #1", "cancelled"))
        .isEqualTo(ClassicReport.render(unknown));
  }

  /** A cancelled scope in a model, for the theme test. */
  static TraceModel modelWithACancelledScope() {
    var tasks =
        List.of(
            task(1, T1, T2, new TaskOutcome.Cancelled()),
            task(2, T1, T3, new TaskOutcome.Success()),
            task(3, T1, C, new TaskOutcome.Failed("java.lang.RuntimeException", "x", null)));
    return new TraceModel(List.of(cancelledScope(1L, "cancelled", T4, tasks)));
  }
}
