package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.within;

import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord.ParentRef;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The tree view (#69): a root scope and every scope nested under it on one time axis. */
class HtmlRendererTreeTest {

  private static final Instant T0 = Instant.parse("2024-01-01T10:00:00.000Z");
  private static final String SUCCESS = "#4caf50";
  private static final String FAILED = "#e53935";
  private static final String CANCELLED = "#fb8c00";
  private static final String INCOMPLETE = "#9e9e9e";
  private static final String SCOPE_BAR = "#1565c0";
  private static final String OUTLINE = "stroke:#d97706";
  private static final String TREE_OPEN = "<div class=\"tree\">";

  // ── model builders ───────────────────────────────────────────────────────────

  private static Instant ms(long n) {
    return T0.plusMillis(n);
  }

  private static TaskOutcome ok() {
    return new TaskOutcome.Success();
  }

  private static TaskOutcome cancelled() {
    return new TaskOutcome.Cancelled();
  }

  private static TaskOutcome failure(String message) {
    return new TaskOutcome.Failed("java.lang.IllegalStateException", message, null);
  }

  private static TaskRecord task(long id, long fork, Long end, TaskOutcome outcome) {
    return new TaskRecord(
        id, null, "worker-" + id, -1L, ms(fork), end == null ? null : ms(end), outcome);
  }

  private static TaskRecord on(
      long id, String name, long thread, long fork, long end, TaskOutcome outcome) {
    return new TaskRecord(id, name, "", thread, ms(fork), ms(end), outcome);
  }

  private static ScopeRecord scope(
      long id, String name, long open, Long close, ParentRef parent, TaskRecord... tasks) {
    return new ScopeRecord(
        id, name, "main", -1L, ms(open), close == null ? null : ms(close), List.of(tasks), parent);
  }

  private static ScopeRecord cancelledScope(
      long id,
      String name,
      long open,
      long close,
      ParentRef parent,
      long cancel,
      Long cancelThread,
      TaskRecord... tasks) {
    return new ScopeRecord(
        id,
        name,
        "main",
        -1L,
        ms(open),
        ms(close),
        List.of(tasks),
        parent,
        ms(cancel),
        cancelThread);
  }

  private static ParentRef under(ScopeRecord parent, long taskId) {
    return new ParentRef(parent.scopeId(), parent.name(), taskId);
  }

  private static String render(ScopeRecord... scopes) {
    return ClassicReport.render(new TraceModel(List.of(scopes)));
  }

  /** Root (2 tasks), child under task 1, grandchild under the child's task 1, sibling under 2. */
  private static List<ScopeRecord> threeLevels() {
    var root = scope(1, "root", 0, 100L, null, task(1, 1, 90L, ok()), task(2, 1, 80L, ok()));
    var child = scope(2, "child", 2, 70L, under(root, 1), task(1, 3, 60L, ok()));
    var grandchild = scope(3, "grandchild", 4, 50L, under(child, 1), task(1, 5, 40L, ok()));
    var sibling =
        scope(4, "sibling", 2, 70L, under(root, 2), task(1, 3, 30L, ok()), task(2, 3, 60L, ok()));
    return List.of(root, child, grandchild, sibling);
  }

  // ── markup readers ───────────────────────────────────────────────────────────

  /** Every tree view in {@code html}, each from its opening {@code <div>} to its closing one. */
  static List<String> trees(String html) {
    var out = new ArrayList<String>();
    int at = html.indexOf(TREE_OPEN);
    while (at >= 0) {
      int end = closingDiv(html, at);
      out.add(html.substring(at, end));
      at = html.indexOf(TREE_OPEN, end);
    }
    return out;
  }

  /** {@code html} with every tree view taken out: the detail view and the rest of the page. */
  static String withoutTrees(String html) {
    var out = new StringBuilder();
    int copied = 0;
    int at = html.indexOf(TREE_OPEN);
    while (at >= 0) {
      out.append(html, copied, at);
      copied = closingDiv(html, at);
      at = html.indexOf(TREE_OPEN, copied);
    }
    return out.append(html, copied, html.length()).toString();
  }

  /** The index just past the {@code </div>} (and its newline) that closes the div at {@code at}. */
  private static int closingDiv(String html, int at) {
    var tags = Pattern.compile("<div\\b|</div>").matcher(html);
    int depth = 0;
    tags.region(at, html.length());
    while (tags.find()) {
      depth += tags.group().equals("</div>") ? -1 : 1;
      if (depth == 0) {
        int end = tags.end();
        return end < html.length() && html.charAt(end) == '\n' ? end + 1 : end;
      }
    }
    throw new AssertionError("unclosed div at " + at);
  }

  private static String onlyTree(String html) {
    var trees = trees(html);
    assertThat(trees).hasSize(1);
    return trees.get(0);
  }

  /**
   * One row of a tree: the axis ({@code scopeId} -1), a scope's lifetime row ({@code taskId} -1),
   * or a task's row. {@code x} and {@code width} are its bar's, in the track's units.
   */
  record Row(long scopeId, long taskId, String text, double x, double width) {
    boolean outlined() {
      return text.contains(OUTLINE);
    }

    String title() {
      int start = text.indexOf("<title>") + "<title>".length();
      return text.substring(start, text.indexOf("</title>", start));
    }
  }

  private static final Pattern TOKEN =
      Pattern.compile(
          "data-tree-scope=\"(\\d+)\"|<div class=\"tree-row\">(.*?)</svg></div>", Pattern.DOTALL);
  private static final Pattern TASK_BAR =
      Pattern.compile(
          "<svg data-scope-id=\"(\\d+)\" data-task-id=\"(\\d+)\" x=\"([^\"]+)\" y=\"2\""
              + " width=\"([^\"]+)\"");
  private static final Pattern SCOPE_BAR_RECT =
      Pattern.compile("<rect x=\"([^\"]+)\" y=\"2\" width=\"([^\"]+)\"");

  /** The rows of one tree, in document order. */
  static List<Row> rows(String tree) {
    var rows = new ArrayList<Row>();
    long pendingScope = -1L;
    var m = TOKEN.matcher(tree);
    while (m.find()) {
      if (m.group(1) != null) {
        pendingScope = Long.parseLong(m.group(1));
        continue;
      }
      var text = m.group(2);
      Matcher bar = TASK_BAR.matcher(text);
      if (bar.find()) {
        rows.add(
            new Row(
                Long.parseLong(bar.group(1)),
                Long.parseLong(bar.group(2)),
                text,
                Double.parseDouble(bar.group(3)),
                Double.parseDouble(bar.group(4))));
      } else if (pendingScope >= 0) {
        Matcher rect = SCOPE_BAR_RECT.matcher(text);
        assertThat(rect.find()).as("scope row %d has a bar", pendingScope).isTrue();
        rows.add(
            new Row(
                pendingScope,
                -1L,
                text,
                Double.parseDouble(rect.group(1)),
                Double.parseDouble(rect.group(2))));
        pendingScope = -1L;
      } else {
        rows.add(new Row(-1L, -1L, text, 0, 0));
      }
    }
    return rows;
  }

  private static Row scopeRow(List<Row> rows, long scopeId) {
    return rows.stream()
        .filter(r -> r.scopeId() == scopeId && r.taskId() == -1L)
        .findFirst()
        .orElseThrow(() -> new AssertionError("no row for scope " + scopeId));
  }

  private static Row taskRow(List<Row> rows, long scopeId, long taskId) {
    return rows.stream()
        .filter(r -> r.scopeId() == scopeId && r.taskId() == taskId)
        .findFirst()
        .orElseThrow(() -> new AssertionError("no row for task " + scopeId + "/" + taskId));
  }

  /** Each row as {@code S<scopeId>} or {@code T<scopeId>/<taskId>}, the axis left out. */
  private static List<String> order(List<Row> rows) {
    return rows.stream()
        .filter(r -> r.scopeId() >= 0)
        .map(r -> r.taskId() < 0 ? "S" + r.scopeId() : "T" + r.scopeId() + "/" + r.taskId())
        .toList();
  }

  /** The {@code <title>} of a task's bar in the detail view. */
  private static String detailTitle(String html, long scopeId, long taskId) {
    var detail = withoutTrees(html);
    int at =
        detail.indexOf("<svg data-scope-id=\"" + scopeId + "\" data-task-id=\"" + taskId + "\"");
    assertThat(at).as("detail bar %d/%d", scopeId, taskId).isNotNegative();
    int title = detail.indexOf("<title>", at) + "<title>".length();
    return detail.substring(title, detail.indexOf("</title>", title));
  }

  private static int count(String text, String token) {
    int n = 0;
    for (int at = text.indexOf(token); at >= 0; at = text.indexOf(token, at + token.length())) n++;
    return n;
  }

  // ── presence ─────────────────────────────────────────────────────────────────

  @Test
  void aRootWithANestedScopeHasOneTreeInsideItsSectionAfterItsMetadata() {
    var nested = threeLevels();
    var plain = scope(9, "plain", 200, 300L, null, task(1, 201, 299L, ok()));
    var scopes = new ArrayList<>(nested);
    scopes.add(plain);
    var html = ClassicReport.render(new TraceModel(scopes));

    assertThat(trees(html)).hasSize(1);
    int section = html.indexOf("<section id=\"scope-0\"");
    int meta = html.indexOf("<div class=\"scope-meta\">", section);
    int metaEnd = html.indexOf("</div>", meta);
    int tree = html.indexOf(TREE_OPEN);
    assertThat(tree).isGreaterThan(metaEnd).isLessThan(html.indexOf("<table>", meta));
    assertThat(tree).isLessThan(html.indexOf("</section>", section));
    int plainSection = html.indexOf("data-scope=\"plain\"");
    assertThat(html.substring(plainSection, html.indexOf("</section>", plainSection)))
        .doesNotContain("tree");
  }

  @Test
  void aReportWithNoNestedScopeHasNoTreeMarkupAndNoTreeCss() {
    var html =
        render(
            scope(1, "a", 0, 50L, null, task(1, 1, 40L, ok()), task(2, 1, 45L, failure("x"))),
            scope(2, "b", 60, 90L, null, task(1, 61, 80L, cancelled())));

    assertThat(html)
        .doesNotContain("tree-")
        .doesNotContain("class=\"tree")
        .doesNotContain(".tree")
        .doesNotContain("data-tree-scope");
  }

  // ── contents ─────────────────────────────────────────────────────────────────

  @Test
  void aThreeLevelTreeShowsEachScopeAndEachTaskOnce() {
    var scopes = threeLevels();
    var tree = onlyTree(ClassicReport.render(new TraceModel(scopes)));
    var rows = rows(tree);

    assertThat(order(rows))
        .containsExactlyInAnyOrder(
            "S1", "T1/1", "T1/2", "S2", "T2/1", "S3", "T3/1", "S4", "T4/1", "T4/2")
        .doesNotHaveDuplicates();
    assertThat(count(tree, "data-tree-scope=")).isEqualTo(4);
    for (var s : scopes) {
      assertThat(count(tree, "data-tree-scope=\"" + s.scopeId() + "\"")).isEqualTo(1);
      for (var t : s.tasks()) {
        assertThat(
                count(
                    tree,
                    "data-scope-id=\"" + s.scopeId() + "\" data-task-id=\"" + t.taskId() + "\""))
            .isEqualTo(1);
      }
    }
  }

  /** Table rows and detail bars, plus one tree bar per task of a tree. */
  @Test
  void dataTaskIdCountsTableRowsDetailBarsAndTreeBars() {
    var scopes = threeLevels();
    var html = ClassicReport.render(new TraceModel(scopes));
    int tasks = scopes.stream().mapToInt(s -> s.tasks().size()).sum();

    assertThat(count(html, "data-task-id=")).isEqualTo(3 * tasks);
    assertThat(count(html, "data-scope-id=")).isEqualTo(3 * tasks);
    assertThat(count(withoutTrees(html), "data-task-id=")).isEqualTo(2 * tasks);
    assertThat(count(html, "data-tree-scope=")).isEqualTo(scopes.size());
    assertThat(count(withoutTrees(html), "data-tree-scope=")).isZero();
  }

  // ── placement ────────────────────────────────────────────────────────────────

  @Test
  void eachNestedBlockFollowsTheRowOfTheTaskThatOpenedItInOpenOrder() {
    var root =
        scope(
            1,
            "root",
            0,
            100L,
            null,
            task(1, 1, 90L, ok()),
            task(2, 1, 50L, ok()),
            task(3, 1, 80L, ok()));
    // task 1 opens two scopes one after the other; listed in the model second-first
    var second = scope(3, "second", 30, 40L, under(root, 1), task(1, 31, 39L, ok()));
    var first = scope(2, "first", 10, 20L, under(root, 1), task(1, 11, 19L, ok()));
    var third = scope(4, "third", 5, 70L, under(root, 3), task(1, 6, 60L, ok()));

    var rows = rows(onlyTree(render(root, third, second, first)));

    assertThat(order(rows))
        .containsExactly("S1", "T1/1", "S2", "T2/1", "S3", "T3/1", "T1/2", "T1/3", "S4", "T4/1");
  }

  @Test
  void sameNamedScopesAreMatchedByScopeId() {
    var a = scope(1, "request", 0, 100L, null, task(1, 1, 90L, ok()));
    var b = scope(2, "request", 0, 100L, null, task(1, 1, 90L, ok()));
    var fetchA = scope(3, "fetch", 5, 50L, under(a, 1), task(1, 6, 40L, ok()));
    var fetchB = scope(4, "fetch", 5, 50L, under(b, 1), task(1, 6, 40L, ok()));
    var trees = trees(render(a, b, fetchA, fetchB));

    assertThat(trees).hasSize(2);
    assertThat(order(rows(trees.get(0)))).containsExactly("S1", "T1/1", "S3", "T3/1");
    assertThat(order(rows(trees.get(1)))).containsExactly("S2", "T2/1", "S4", "T4/1");

    // two children of one root with one name, opened by different tasks
    var root = scope(5, "root", 0, 100L, null, task(1, 1, 90L, ok()), task(2, 1, 95L, ok()));
    var twin2 = scope(7, "twin", 3, 60L, under(root, 2), task(1, 4, 50L, ok()));
    var twin1 = scope(6, "twin", 3, 60L, under(root, 1), task(1, 4, 50L, ok()));
    assertThat(order(rows(onlyTree(render(root, twin2, twin1)))))
        .containsExactly("S5", "T5/1", "S6", "T6/1", "T5/2", "S7", "T7/1");
  }

  // ── one axis ─────────────────────────────────────────────────────────────────

  @Test
  void everyRowIsScaledToTheOneAxisOfTheTree() {
    var root = scope(1, "root", 0, 100L, null, task(1, 0, 100L, ok()));
    var child = scope(2, "child", 20, 60L, under(root, 1), task(1, 30, 50L, ok()));
    var tree = onlyTree(render(root, child));
    var rows = rows(tree);

    assertThat(scopeRow(rows, 1).x()).isCloseTo(0, within(1.0));
    assertThat(scopeRow(rows, 1).width()).isCloseTo(800, within(1.0));
    assertThat(taskRow(rows, 1, 1).x()).isCloseTo(0, within(1.0));
    assertThat(taskRow(rows, 1, 1).width()).isCloseTo(800, within(1.0));
    assertThat(scopeRow(rows, 2).x()).isCloseTo(160, within(1.0));
    assertThat(scopeRow(rows, 2).width()).isCloseTo(320, within(1.0));
    assertThat(taskRow(rows, 2, 1).x()).isCloseTo(240, within(1.0));
    assertThat(taskRow(rows, 2, 1).width()).isCloseTo(160, within(1.0));
    // every row's track has the same viewBox
    var viewBoxes = Pattern.compile("<svg class=\"tree-track\" viewBox=\"([^\"]+)\"").matcher(tree);
    var distinct = new java.util.HashSet<String>();
    int tracks = 0;
    while (viewBoxes.find()) {
      distinct.add(viewBoxes.group(1));
      tracks++;
    }
    assertThat(distinct).hasSize(1);
    assertThat(tracks).isEqualTo(rows.size());
  }

  @Test
  void tickLabelsAreOffsetsFromTheRootsOpenDrawnOnce() {
    var root = scope(1, "root", 0, 100L, null, task(1, 0, 100L, ok()));
    var child = scope(2, "child", 20, 60L, under(root, 1), task(1, 30, 50L, ok()));
    var tree = onlyTree(render(root, child));

    var axisRows = rows(tree).stream().filter(r -> r.scopeId() < 0).toList();
    assertThat(axisRows).hasSize(1);
    assertThat(count(tree, "class=\"tick-label\""))
        .isEqualTo(count(axisRows.get(0).text(), "class=\"tick-label\""));
    assertThat(axisRows.get(0).text())
        .contains(">0</text>")
        .contains(">+20ms</text>")
        .contains(">+100ms</text>")
        .doesNotContain(">-");
  }

  // ── axis edges ───────────────────────────────────────────────────────────────

  @Test
  void anUnclosedScopeEndsAtTheRightEdgeAndATaskWithNoCompletionIsAStub() {
    var root = scope(1, "root", 0, 100L, null, task(1, 0, 100L, ok()));
    var child = scope(2, "child", 20, null, under(root, 1), task(1, 50, null, null));
    var rows = rows(onlyTree(render(root, child)));

    var open = scopeRow(rows, 2);
    assertThat(open.x() + open.width()).isCloseTo(800, within(1.0));
    assertThat(open.text()).contains("style=\"fill:" + INCOMPLETE).contains("not closed");
    var stub = taskRow(rows, 2, 1);
    assertThat(stub.x()).isCloseTo(400, within(1.0));
    assertThat(stub.width()).isEqualTo(4.0);
    assertThat(stub.text()).contains("style=\"fill:" + INCOMPLETE);
  }

  @Test
  void timesPastTheirParentsCloseWidenTheAxisAndAreNotClipped() {
    // the child closes at 150 after its parent's 100; its task completes at 200, after the child
    var root = scope(1, "root", 0, 100L, null, task(1, 0, 100L, ok()));
    var child = scope(2, "child", 50, 150L, under(root, 1), task(1, 60, 200L, ok()));
    var rows = rows(onlyTree(render(root, child)));

    assertThat(scopeRow(rows, 1).width()).isCloseTo(400, within(1.0));
    assertThat(scopeRow(rows, 2).x() + scopeRow(rows, 2).width()).isCloseTo(600, within(1.0));
    var late = taskRow(rows, 2, 1);
    assertThat(late.x() + late.width()).isCloseTo(800, within(1.0));
    for (var row : rows) {
      assertThat(row.x()).isGreaterThanOrEqualTo(0);
      assertThat(row.x() + row.width()).isLessThanOrEqualTo(TreeView.VIEW_W);
    }
  }

  @Test
  void aTreeWhoseTimesAreAllEqualHasNoNegativeOrNanWidth() {
    var root = scope(1, "root", 0, 0L, null, task(1, 0, 0L, ok()));
    var child = scope(2, "child", 0, 0L, under(root, 1), task(1, 0, 0L, ok()));
    var html = render(root, child);
    var tree = onlyTree(html);

    assertThat(tree).doesNotContain("NaN").doesNotContain("Infinity").doesNotContain("=\"-");
    for (var row : rows(tree)) {
      assertThat(row.width()).isGreaterThanOrEqualTo(0);
      assertThat(row.x()).isBetween(0.0, 800.0);
    }
  }

  // ── colours ──────────────────────────────────────────────────────────────────

  @Test
  void colorsAreTheDetailViewsWrittenAsStyleFills() {
    var root = scope(1, "root", 0, 100L, null, task(1, 0, 100L, ok()));
    var child =
        scope(
            2,
            "child",
            10,
            90L,
            under(root, 1),
            task(1, 11, 20L, ok()),
            task(2, 11, 30L, failure("x")),
            task(3, 11, 40L, cancelled()),
            task(4, 11, null, null));
    var html = render(root, child);
    var tree = onlyTree(html);
    var rows = rows(tree);

    assertThat(taskRow(rows, 2, 1).text()).contains("style=\"fill:" + SUCCESS);
    assertThat(taskRow(rows, 2, 2).text()).contains("style=\"fill:" + FAILED);
    assertThat(taskRow(rows, 2, 3).text()).contains("style=\"fill:" + CANCELLED);
    assertThat(taskRow(rows, 2, 4).text()).contains("style=\"fill:" + INCOMPLETE);
    assertThat(scopeRow(rows, 1).text()).contains("style=\"fill:" + SCOPE_BAR);
    assertThat(scopeRow(rows, 2).text()).contains("style=\"fill:" + SCOPE_BAR);
    assertThat(tree).doesNotContain(" fill=\"").doesNotContain(" stroke=\"");
    // the detail view's colour counts are what they were without the tree
    assertThat(count(html, "fill=\"" + SUCCESS + "\"")).isEqualTo(2);
    // the legend is the one of a report with no tree
    var plain = render(scope(1, "root", 0, 100L, null, task(1, 0, 100L, ok())));
    assertThat(legend(html)).isEqualTo(legend(plain));
  }

  private static String legend(String html) {
    int at = html.indexOf("<div class=\"legend\">");
    return html.substring(at, html.indexOf("</div>", at));
  }

  /** The tree's stylesheet and markup use the palette and the outcome fills, no other colour. */
  @Test
  void theTreeUsesNoColourOutsideThePaletteAndTheOutcomeFills() {
    var html = ClassicReport.render(new TraceModel(threeLevels()));
    assertThat(TreeView.STYLESHEET).doesNotContainPattern("#[0-9a-fA-F]{3,8}\\b");
    var m = Pattern.compile("#[0-9a-fA-F]{3,8}\\b").matcher(onlyTree(html));
    while (m.find()) {
      assertThat(List.of(SUCCESS, FAILED, CANCELLED, INCOMPLETE, SCOPE_BAR, "#d97706"))
          .as("literal colour " + m.group())
          .contains(m.group());
    }
    assertThat(html).contains(TreeView.STYLESHEET);
  }

  // ── critical path ────────────────────────────────────────────────────────────

  @Test
  void onlyTheScopesOnTheCriticalChainAreOutlined() {
    // root: A (task 1) ends last, B (task 2); each opens a child
    var root = scope(1, "root", 0, 100L, null, task(1, 1, 95L, ok()), task(2, 1, 80L, ok()));
    // A's child: its task 2 ends last and opens the grandchild
    var childA =
        scope(2, "child-a", 5, 90L, under(root, 1), task(1, 6, 40L, ok()), task(2, 6, 85L, ok()));
    var grandchild = scope(3, "grand", 10, 80L, under(childA, 2), task(1, 11, 70L, ok()));
    // a scope under A's child's task 1, which is not its critical task
    var offPath = scope(5, "off", 7, 30L, under(childA, 1), task(1, 8, 20L, ok()));
    var childB =
        scope(4, "child-b", 5, 75L, under(root, 2), task(1, 6, 70L, ok()), task(2, 6, 50L, ok()));
    var html = render(root, childA, childB, offPath, grandchild);
    var rows = rows(onlyTree(html));

    assertThat(scopeRow(rows, 1).outlined()).isFalse();
    assertThat(scopeRow(rows, 2).outlined()).isTrue();
    assertThat(scopeRow(rows, 3).outlined()).isTrue();
    assertThat(scopeRow(rows, 4).outlined()).isFalse();
    assertThat(scopeRow(rows, 5).outlined()).isFalse();
    // the critical task of every scope
    var outlinedTasks =
        rows.stream()
            .filter(r -> r.taskId() >= 0 && r.outlined())
            .map(r -> r.scopeId() + "/" + r.taskId())
            .toList();
    assertThat(outlinedTasks).containsExactlyInAnyOrder("1/1", "2/2", "3/1", "4/1", "5/1");
  }

  @Test
  void aFailureTurnsTheOutlineOffForItsScopeAndBelowAndNotForASibling() {
    var root = scope(1, "root", 0, 100L, null, task(1, 1, 95L, ok()), task(2, 1, 80L, ok()));
    var failing =
        scope(
            2,
            "failing",
            5,
            90L,
            under(root, 1),
            task(1, 6, 40L, failure("x")),
            task(2, 6, 85L, ok()));
    var below = scope(3, "below", 10, 80L, under(failing, 2), task(1, 11, 70L, ok()));
    var sibling =
        scope(4, "sibling", 5, 75L, under(root, 2), task(1, 6, 70L, ok()), task(2, 6, 50L, ok()));
    var rows = rows(onlyTree(render(root, failing, sibling, below)));

    assertThat(rows.stream().filter(r -> r.scopeId() == 2 || r.scopeId() == 3))
        .noneMatch(Row::outlined);
    assertThat(taskRow(rows, 1, 1).outlined()).isTrue();
    assertThat(taskRow(rows, 4, 1).outlined()).isTrue();
    assertThat(taskRow(rows, 4, 2).outlined()).isFalse();
    assertThat(scopeRow(rows, 4).outlined()).isFalse();
  }

  /** Which of two near-simultaneous tasks ends last changes the SVG only. */
  @Test
  void theCriticalStateIsWrittenOnlyInsideSvg() {
    var aLast = treeOfTwo(41, 40);
    var bLast = treeOfTwo(40, 41);

    assertThat(aLast).isNotEqualTo(bLast);
    assertThat(outsideSvg(aLast)).isEqualTo(outsideSvg(bLast));
    assertThat(outsideSvg(aLast)).doesNotContain("critical").doesNotContain("d97706");
  }

  private static String treeOfTwo(long aEnd, long bEnd) {
    var root = scope(1, "root", 0, 100L, null, task(1, 1, 95L, ok()));
    var child =
        scope(2, "child", 5, 90L, under(root, 1), task(1, 6, aEnd, ok()), task(2, 6, bEnd, ok()));
    var a = scope(3, "a", 7, 30L, under(child, 1), task(1, 8, 20L, ok()));
    var b = scope(4, "b", 7, 30L, under(child, 2), task(1, 8, 20L, ok()));
    return onlyTree(render(root, child, a, b));
  }

  /** The tree with each row's track taken out, durations and digits masked. */
  private static String outsideSvg(String tree) {
    return tree.replaceAll("(?s)<svg class=\"tree-track\".*?</svg></div>", "</div>")
        .replaceAll("\\d+(?:\\.\\d+)?(?:µs|ms|ns|s)\\b", "T")
        .replaceAll("\\d+", "#");
  }

  // ── a failure two levels down ────────────────────────────────────────────────

  /**
   * The shape of {@code v0.6.0-contract} with a failing leaf: the grandchild's task fails and
   * cancels its sibling, its failure fails the child's task and the root's task 3, which cancels
   * the root's other tasks; one of them returns after the cancel. A second child, under root task
   * 1, succeeded with a critical task.
   */
  private static List<ScopeRecord> failureTwoLevelsDown() {
    var root =
        cancelledScope(
            1,
            "contract-root",
            0,
            100,
            null,
            40,
            13L,
            on(1, "profile", 11, 1, 45, cancelled()),
            on(2, "Inventory", 12, 1, 60, ok()),
            on(3, "main", 13, 2, 40, failure("leaf failed")));
    var child =
        cancelledScope(
            2,
            "contract-child",
            3,
            39,
            under(root, 3),
            35,
            21L,
            on(1, "child-main", 21, 4, 35, failure("leaf failed")),
            on(2, "child-other", 22, 4, 37, cancelled()));
    var grandchild =
        cancelledScope(
            3,
            "contract-grandchild",
            5,
            34,
            under(child, 1),
            33,
            31L,
            on(1, "leaf", 31, 6, 33, failure("leaf failed")),
            on(2, "leaf-sibling", 32, 6, 34, cancelled()));
    var calm =
        new ScopeRecord(
            4,
            "calm",
            "",
            11L,
            ms(2),
            ms(20),
            List.of(on(1, "fast", 41, 3, 10, ok()), on(2, "slow", 42, 3, 18, ok())),
            under(root, 1));
    return List.of(root, child, grandchild, calm);
  }

  @Test
  void aFailureTwoLevelsDownIsShownOnEveryLevel() {
    var html = ClassicReport.render(new TraceModel(failureTwoLevelsDown()));
    var rows = rows(onlyTree(html));

    assertThat(taskRow(rows, 3, 1).text()).contains("fill:" + FAILED);
    assertThat(taskRow(rows, 3, 2).text()).contains("fill:" + CANCELLED);
    assertThat(taskRow(rows, 2, 1).text()).contains("fill:" + FAILED);
    assertThat(taskRow(rows, 2, 1).title())
        .contains("failed: java.lang.IllegalStateException: leaf failed");
    assertThat(taskRow(rows, 2, 2).text()).contains("fill:" + CANCELLED);
    assertThat(taskRow(rows, 1, 3).text()).contains("fill:" + FAILED);
    assertThat(taskRow(rows, 1, 1).text()).contains("fill:" + CANCELLED);
    assertThat(taskRow(rows, 1, 1).title()).contains("cancelled ← #3");
  }

  /** Every tree bar's title is the detail bar's, whatever the task's state. */
  @Test
  void everyTreeBarTitleEqualsItsDetailBarTitle() {
    var scopes = failureTwoLevelsDown();
    var html = ClassicReport.render(new TraceModel(scopes));
    var rows = rows(onlyTree(html));

    var titles = new ArrayList<String>();
    for (var s : scopes) {
      for (var t : s.tasks()) {
        var title = taskRow(rows, s.scopeId(), t.taskId()).title();
        assertThat(title)
            .as("task %d/%d", s.scopeId(), t.taskId())
            .isEqualTo(detailTitle(html, s.scopeId(), t.taskId()));
        titles.add(title);
      }
    }
    // the model has each kind of text the titles carry
    assertThat(titles)
        .anyMatch(t -> t.contains("cancelled ← #"))
        .anyMatch(t -> t.contains("critical path +"))
        .anyMatch(t -> t.contains("returned +") && t.contains(" after cancel"))
        .anyMatch(t -> t.contains("stopped +"))
        .anyMatch(t -> t.contains("failed: "));
  }

  // ── cancellation ─────────────────────────────────────────────────────────────

  @Test
  void aCancelledNestedScopesMarkerCoversItsOwnRowsOnly() {
    var root = scope(1, "root", 0, 100L, null, task(1, 1, 95L, ok()), task(2, 1, 90L, ok()));
    var cancelledChild =
        cancelledScope(
            2,
            "cancelled",
            10,
            80,
            under(root, 1),
            50,
            null,
            on(1, null, 21, 11, 50, failure("x")),
            on(2, null, 22, 11, 60, cancelled()));
    var grand = scope(4, "grand", 12, 40L, under(cancelledChild, 2), task(1, 13, 30L, ok()));
    var sibling = scope(3, "sibling", 10, 80L, under(root, 2), task(1, 11, 70L, ok()));
    var rows = rows(onlyTree(render(root, cancelledChild, sibling, grand)));

    for (var row : rows) {
      int markers = count(row.text(), "<line class=\"cancel-marker\"");
      if (row.scopeId() == 2) {
        assertThat(markers).as("row %d/%d", row.scopeId(), row.taskId()).isEqualTo(1);
        assertThat(row.text())
            .contains("<title>scope cancelled +40.00ms</title></line>")
            .contains("x1=\"400.00\"");
      } else {
        assertThat(markers).as("row %d/%d", row.scopeId(), row.taskId()).isZero();
      }
    }
  }

  @Test
  void aNestedScopeCancelledByAnySuccessfulShowsItsMarkerAndNoOutline() {
    var root = scope(1, "root", 0, 100L, null, task(1, 1, 95L, ok()));
    var race =
        cancelledScope(
            2,
            "race",
            10,
            80,
            under(root, 1),
            40,
            22L,
            on(1, "loser", 21, 11, 45, cancelled()),
            on(2, "winner", 22, 11, 40, ok()));
    var rows = rows(onlyTree(render(root, race)));

    assertThat(scopeRow(rows, 2).text()).contains("cancel-marker");
    assertThat(rows.stream().filter(r -> r.scopeId() == 2)).noneMatch(Row::outlined);
    // the root is all success: its task is still its critical task
    assertThat(taskRow(rows, 1, 1).outlined()).isTrue();
    assertThat(taskRow(rows, 2, 1).title()).contains("cancelled ← #2");
  }

  @Test
  void aRootCancelledByAFailureTwoLevelsDownHasItsMarkerAndTheFailedChildNone() {
    var scopes = new ArrayList<>(failureTwoLevelsDown());
    // the child and grandchild without a cancel time: the failure did not cancel them
    var child = scopes.get(1);
    var grand = scopes.get(2);
    scopes.set(
        1,
        new ScopeRecord(
            child.scopeId(),
            child.name(),
            "",
            -1L,
            child.openTime(),
            child.closeTime(),
            List.of(child.tasks().get(0)),
            child.parent()));
    scopes.set(
        2,
        new ScopeRecord(
            grand.scopeId(),
            grand.name(),
            "",
            -1L,
            grand.openTime(),
            grand.closeTime(),
            List.of(grand.tasks().get(0)),
            grand.parent()));
    var rows = rows(onlyTree(ClassicReport.render(new TraceModel(scopes))));

    assertThat(scopeRow(rows, 1).text()).contains("cancel-marker");
    assertThat(taskRow(rows, 1, 2).text()).contains("cancel-marker");
    assertThat(rows.stream().filter(r -> r.scopeId() == 2 || r.scopeId() == 3))
        .noneMatch(r -> r.text().contains("cancel-marker"));
  }

  // ── collapse and the plugin's click ──────────────────────────────────────────

  @Test
  void eachNestedScopeIsAnOpenDetailsWhoseSummaryIsItsLifetimeRow() {
    var html = ClassicReport.render(new TraceModel(threeLevels()));
    var tree = onlyTree(html);

    assertThat(count(tree, "<details class=\"tree-scope\"")).isEqualTo(3);
    assertThat(count(tree, "\" open>\n<summary>")).isEqualTo(3);
    var summaries = Pattern.compile("(?s)<summary>(.*?)</summary>").matcher(tree);
    var names = new ArrayList<String>();
    while (summaries.find()) {
      var summary = summaries.group(1);
      assertThat(count(summary, "<div class=\"tree-row\">")).isEqualTo(1);
      assertThat(summary).contains(" · tasks: ").containsPattern("\\d+\\.\\d{2}ms");
      var name = Pattern.compile("rem\" title=\"[^\"]*\">([^<]*) <span").matcher(summary);
      assertThat(name.find()).isTrue();
      names.add(name.group(1));
    }
    assertThat(names).containsExactly("child", "grandchild", "sibling");
    // the root's block is not collapsible
    assertThat(tree).contains("<div class=\"tree-block\" data-tree-scope=\"1\">");
    assertThat(tree).doesNotContain("<details class=\"tree-scope\" data-tree-scope=\"1\"");
    // nothing that loads or runs anything
    assertThat(tree).doesNotContain("<script").doesNotContain("<link").doesNotContain("http");
    assertThat(count(html, "<script")).isEqualTo(count(withoutTrees(html), "<script"));
  }

  /** {@code TaskClick.script} leaves clicks inside a summary to the page. */
  @Test
  void noTaskBarIsInsideASummary() {
    var html = ClassicReport.render(new TraceModel(failureTwoLevelsDown()));
    var summaries = Pattern.compile("(?s)<summary>(.*?)</summary>").matcher(html);
    int n = 0;
    while (summaries.find()) {
      assertThat(summaries.group(1)).doesNotContain("data-task-id").doesNotContain("data-scope-id");
      n++;
    }
    assertThat(n).isEqualTo(3);
  }

  // ── large and deep trees ─────────────────────────────────────────────────────

  @Test
  void aTreeOfMoreThan200RowsStartsWithEveryNestedScopeClosed() {
    var scopes = new ArrayList<ScopeRecord>();
    var rootTasks = new ArrayList<TaskRecord>();
    for (int i = 1; i <= 500; i++) rootTasks.add(task(i, i, 600L + i, ok()));
    var root = new ScopeRecord(1L, "big", "main", -1L, ms(0), ms(1200), rootTasks, null);
    scopes.add(root);
    for (int i = 1; i <= 500; i++) {
      scopes.add(
          scope(
              1 + i,
              "inner-" + i,
              i + 1,
              500L + i,
              under(root, i),
              task(1, i + 2, 300L + i, ok()),
              task(2, i + 2, 400L + i, ok())));
    }
    var html = ClassicReport.render(new TraceModel(scopes));
    var tree = onlyTree(html);

    assertThat(count(tree, "<details class=\"tree-scope\"")).isEqualTo(500);
    assertThat(tree).doesNotContain(" open>");
    assertThat(count(tree, "data-task-id=")).isEqualTo(1500);
    for (var s : scopes) {
      for (var t : s.tasks()) {
        assertThat(
                count(
                    tree,
                    "data-scope-id=\"" + s.scopeId() + "\" data-task-id=\"" + t.taskId() + "\""))
            .isEqualTo(1);
      }
    }
    var detail = withoutTrees(html);
    var sections = detail.substring(detail.indexOf("<section"), detail.lastIndexOf("</section>"));
    assertThat(tree.length()).isLessThanOrEqualTo(sections.length());
  }

  @Test
  void aTreeOf200RowsIsOpenAndOf201Closed() {
    assertThat(onlyTree(withRows(200))).contains(" open>").doesNotContain("\">\n<summary>");
    assertThat(onlyTree(withRows(201))).doesNotContain(" open>");
  }

  /** A root of one task opening a child of {@code rows - 3} tasks. */
  private static String withRows(int rows) {
    var root = scope(1, "root", 0, 100L, null, task(1, 0, 100L, ok()));
    var tasks = new ArrayList<TaskRecord>();
    for (int i = 1; i <= rows - 3; i++) tasks.add(task(i, 2, 90L, ok()));
    var child = new ScopeRecord(2L, "child", "w", -1L, ms(1), ms(95), tasks, under(root, 1));
    return render(root, child);
  }

  @Test
  void aChainOf100NestedScopesStopsIndentingAfter8Levels() {
    var scopes = new ArrayList<ScopeRecord>();
    ScopeRecord parent = null;
    for (int k = 0; k < 100; k++) {
      var s =
          scope(
              k + 1,
              "level-" + k,
              k,
              1000L - k,
              parent == null ? null : under(parent, 1),
              task(1, k, 1000L - k, ok()));
      scopes.add(s);
      parent = s;
    }
    var html = ClassicReport.render(new TraceModel(scopes));
    var rows = rows(onlyTree(html));

    assertThat(order(rows)).hasSize(200);
    assertThat(indentOf(scopeRow(rows, 8))).isLessThan(indentOf(scopeRow(rows, 9)));
    assertThat(indentOf(scopeRow(rows, 9))).isEqualTo(indentOf(scopeRow(rows, 10)));
    assertThat(indentOf(scopeRow(rows, 9))).isEqualTo(indentOf(scopeRow(rows, 100)));
    for (int k = 1; k < 100; k++) {
      assertThat(scopeRow(rows, k + 1).text())
          .contains("<span class=\"parent-ref\">↳ task 1 of level-" + (k - 1) + "</span>");
    }
  }

  private static final Pattern LABEL =
      Pattern.compile(
          "<span class=\"tree-label\" style=\"[^\"]*\" title=\"([^\"]*)\">(.*?)</span></span>");

  /**
   * What a scope is nested in is never the part of its label that gets cut: it comes right after
   * the name, before the duration and task count; the label wraps instead of being cut at any
   * depth; and its title is the whole label (QA on #69).
   */
  @Test
  void aScopeRowSaysWhatItIsNestedInBeforeItsDurationAndHasItsWholeLabelAsTitle() throws Exception {
    var chain = new ArrayList<ScopeRecord>();
    ScopeRecord parent = null;
    for (int k = 0; k < 12; k++) {
      var s =
          scope(
              k + 1,
              "level-" + k,
              k,
              1000L - k,
              parent == null ? null : under(parent, 1),
              task(1, k, 1000L - k, ok()));
      chain.add(s);
      parent = s;
    }
    var contract =
        ClassicReport.render(
            JfrParser.parse(TestRecordings.resource("recordings/v0.6.0-contract.jfr")));
    int labels = 0;
    for (var tree :
        List.of(onlyTree(ClassicReport.render(new TraceModel(chain))), onlyTree(contract))) {
      for (var row : rows(tree)) {
        if (row.scopeId() < 0 || row.taskId() >= 0) continue;
        var label = LABEL.matcher(row.text());
        assertThat(label.find()).as(row.text()).isTrue();
        var inner = label.group(2);
        var text = inner.replaceAll("<[^>]*>", "");
        assertThat(label.group(1)).isEqualTo(text);
        if (inner.contains("parent-ref")) {
          assertThat(inner.indexOf("class=\"parent-ref\""))
              .isLessThan(inner.indexOf("class=\"tree-meta\""));
          assertThat(text).containsPattern("^\\S+ ↳ task \\d+ of \\S+ ");
        }
        labels++;
      }
    }
    assertThat(labels).isEqualTo(12 + 3);
    assertThat(TreeView.STYLESHEET).doesNotContain("ellipsis").doesNotContain("nowrap");
    assertThat(contract).contains("title=\"contract-grandchild ↳ task 1 of contract-child ");
  }

  private static double indentOf(Row row) {
    var m = Pattern.compile("padding-left:([\\d.]+)rem").matcher(row.text());
    assertThat(m.find()).isTrue();
    return Double.parseDouble(m.group(1));
  }

  // ── missing events ───────────────────────────────────────────────────────────

  @Test
  void aScopeWhoseParentIsNotInTheModelIsARootWithItsTree() {
    var plain = scope(1, "plain", 0, 50L, null, task(1, 1, 40L, ok()));
    var orphan = scope(5, "orphan", 60, 100L, new ParentRef(99, "gone", 1), task(1, 61, 90L, ok()));
    var child = scope(6, "orphan-child", 62, 80L, under(orphan, 1), task(1, 63, 70L, ok()));
    var model = new TraceModel(List.of(plain, orphan, child));
    var html = ClassicReport.render(model);

    assertThat(html).contains("<p class=\"summary\">2 scope(s) ");
    assertThat(html).contains("<a href=\"#scope-1\"");
    int section = html.indexOf("<section id=\"scope-1\" data-scope=\"orphan\"");
    assertThat(section).isPositive();
    var tree = onlyTree(html);
    assertThat(html.indexOf(TREE_OPEN)).isGreaterThan(section);
    assertThat(order(rows(tree))).containsExactly("S5", "T5/1", "S6", "T6/1");
    assertThat(model.missingEvents()).isEqualTo(MissingEvents.NONE);
    assertThat(html).doesNotContain("recording-notice");
  }

  @Test
  void anOrphanWithNoNestedScopeIsARootWithoutATree() {
    var orphan = scope(5, "orphan", 60, 100L, new ParentRef(99, "gone", 1), task(1, 61, 90L, ok()));
    var html = render(orphan);

    assertThat(html).contains("<section id=\"scope-0\" data-scope=\"orphan\"");
    assertThat(trees(html)).isEmpty();
  }

  // ── old recordings ───────────────────────────────────────────────────────────

  @Test
  void theV060ContractRecordingHasOneTreeOfThreeScopes() throws Exception {
    var model = JfrParser.parse(TestRecordings.resource("recordings/v0.6.0-contract.jfr"));
    var ids = new HashMap<String, Long>();
    model.scopes().forEach(s -> ids.put(s.name(), s.scopeId()));
    var html = ClassicReport.render(model);
    var tree = onlyTree(html);
    var order = order(rows(tree));

    long root = ids.get("contract-root");
    long child = ids.get("contract-child");
    long grand = ids.get("contract-grandchild");
    assertThat(order.stream().filter(r -> r.startsWith("S")))
        .containsExactly("S" + root, "S" + child, "S" + grand);
    assertThat(order.indexOf("S" + child)).isEqualTo(order.indexOf("T" + root + "/3") + 1);
    assertThat(order.indexOf("S" + grand)).isEqualTo(order.indexOf("T" + child + "/1") + 1);
    int section = html.indexOf("data-scope=\"contract-root\"");
    assertThat(html.indexOf(TREE_OPEN)).isGreaterThan(section);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "recordings/v0.1.0-nested-failed-cancelled.jfr",
        "recordings/v0.2.0-nested-and-failed.jfr"
      })
  void recordingsWithoutCallSitesHaveATreeForTheOuterScope(String fixture) throws Exception {
    var model = JfrParser.parse(TestRecordings.resource(fixture));
    var outer = model.scopes().stream().filter(s -> s.name().endsWith("-outer")).findFirst();
    var inner = model.scopes().stream().filter(s -> s.name().endsWith("-inner")).findFirst();
    assertThat(outer).isPresent();
    assertThat(inner).isPresent();

    var html = ClassicReport.render(model);
    var order = order(rows(onlyTree(html)));
    long o = outer.get().scopeId();
    long i = inner.get().scopeId();
    assertThat(order.get(0)).isEqualTo("S" + o);
    assertThat(order.indexOf("S" + i)).isEqualTo(order.indexOf("T" + o + "/1") + 1);
  }

  @Test
  void theV070CancelledRecordingHasNoTree() throws Exception {
    var html =
        ClassicReport.render(
            JfrParser.parse(TestRecordings.resource("recordings/v0.7.0-cancelled.jfr")));
    assertThat(trees(html)).isEmpty();
    assertThat(html).doesNotContain("data-tree-scope").doesNotContain(".tree");
  }

  // ── escaping and determinism ─────────────────────────────────────────────────

  @Test
  void namesAreEscapedInTheTree() {
    var root = scope(1, "root", 0, 100L, null, task(1, 0, 100L, ok()));
    var hostile = scope(2, "<script>a&\"b\"</script>", 10, 90L, under(root, 1));
    var hostileTasks =
        new ScopeRecord(
            2L,
            hostile.name(),
            "",
            -1L,
            ms(10),
            ms(90),
            List.of(new TaskRecord(1, "<b>&\"x\"", "", -1L, ms(11), ms(80), ok())),
            hostile.parent());
    var grand = scope(3, "grand", 20, 50L, under(hostileTasks, 1), task(1, 21, 40L, ok()));
    var tree = onlyTree(render(root, hostileTasks, grand));

    assertThat(tree)
        .doesNotContain("<script>")
        .doesNotContain("<b>")
        .contains("&lt;script&gt;a&amp;&quot;b&quot;&lt;/script&gt;")
        .contains("#1 &lt;b&gt;&amp;&quot;x&quot;")
        .contains("↳ task 1 of &lt;script&gt;a&amp;&quot;b&quot;&lt;/script&gt;");
  }

  /** Rows in fork order and blocks in open order, whatever the timestamps. */
  @Test
  void theMarkupOutsideSvgDependsOnTheStructureOnly() {
    var fast = timedModel(1, false);
    var slow = timedModel(7, true);

    assertThat(fast).isNotEqualTo(slow);
    assertThat(outsideSvg(fast)).isEqualTo(outsideSvg(slow));
  }

  private static String timedModel(long scale, boolean secondEndsLast) {
    var root =
        scope(
            1,
            "root",
            0,
            100 * scale,
            null,
            task(1, scale, (secondEndsLast ? 80 : 95) * scale, ok()),
            task(2, scale, (secondEndsLast ? 95 : 80) * scale, ok()));
    var a =
        scope(2, "a", 2 * scale, 70 * scale, under(root, 1), task(1, 3 * scale, 60 * scale, ok()));
    var b =
        scope(3, "b", 3 * scale, 75 * scale, under(root, 2), task(1, 4 * scale, 50 * scale, ok()));
    var c =
        scope(
            4, "c", 71 * scale, 79 * scale, under(root, 2), task(1, 72 * scale, 78 * scale, ok()));
    return onlyTree(render(root, a, b, c));
  }

  // ── nothing else changes ─────────────────────────────────────────────────────

  @Test
  void theTreeChangesNothingOutsideItselfButTheStylesheet() {
    var scopes = threeLevels();
    var html = ClassicReport.render(new TraceModel(scopes));
    var detail = withoutTrees(html).replace(TreeView.STYLESHEET, "");

    assertThat(detail).doesNotContain("tree-").doesNotContain("data-tree-scope");
    // the same sections, rows and bars as the detail view always drew
    assertThat(count(detail, "<section")).isEqualTo(4);
    assertThat(count(detail, "<div class=\"child-scope\">")).isEqualTo(3);
    assertThat(count(detail, "<tr data-scope-id=")).isEqualTo(6);
    assertThat(TraceModelJson.toJson(new TraceModel(scopes)))
        .doesNotContain("tree")
        .isEqualTo(TraceModelJson.toJson(new TraceModel(List.copyOf(scopes))));
  }

  @Test
  void renderingNeverThrowsForAnyShapeOfTree() {
    var root = scope(1, "root", 50, 40L, null, task(1, 60, 30L, ok()));
    // a child naming a task its parent does not have, and one opened before its parent
    var stray = scope(2, "stray", 0, 10L, under(root, 7));
    var early = scope(3, "early", 10, 200L, under(root, 1), task(1, 5, null, null));
    assertThatNoException().isThrownBy(() -> render(root, stray, early));
    var rows = rows(onlyTree(render(root, stray, early)));
    assertThat(order(rows)).containsExactly("S1", "T1/1", "S3", "T3/1", "S2");
    for (var row : rows) {
      assertThat(row.x()).isGreaterThanOrEqualTo(0);
      assertThat(row.x() + row.width()).isLessThanOrEqualTo(TreeView.VIEW_W);
    }
  }
}
