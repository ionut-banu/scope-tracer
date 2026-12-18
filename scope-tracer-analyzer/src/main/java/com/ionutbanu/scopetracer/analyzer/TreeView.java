package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_CRITICAL_STROKE;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_INCOMPLETE;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_SCOPE_BAR;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.f;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatAxisLabel;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The tree view of the HTML report (spec §3, "Tree view (#69)"): a root scope, its tasks and every
 * scope nested under it on one time axis, each nested scope's block under the task that opened it
 * and collapsible with a native {@code <details>}.
 *
 * <p>One row per scope (its lifetime bar) and one per task (its bar). Every row is a label and an
 * SVG track with the same viewBox, so a time {@code t} is at {@code (t - axisStart) / axisLength}
 * of the track in every row. Colours are written as {@code style="fill:..."}, never as {@code
 * fill="..."} attributes, and the critical-path state only as a stroke inside {@code <svg>}. The
 * outcome texts of a task bar's {@code <title>} come from {@link HtmlRenderer#taskBarTitle}, the
 * detail view's own code.
 */
final class TreeView {

  private TreeView() {}

  /** Above this many rows (scopes plus tasks) every nested scope starts closed. */
  static final int MAX_OPEN_ROWS = 200;

  /** Nesting levels past which the indent stops growing. */
  static final int MAX_INDENT = 8;

  /** The track's width in its own units; times are scaled to {@code [0, TRACK_W]}. */
  static final double TRACK_W = 800.0;

  /** The width of the bar of a task with no completion, as in the detail view. */
  private static final double STUB_W = 4.0;

  /** The smallest width a scope's lifetime bar is drawn with. */
  private static final double MIN_SCOPE_W = 2.0;

  /** The viewBox width: the track plus room for a stub at its right edge, so nothing is clipped. */
  static final int VIEW_W = (int) (TRACK_W + STUB_W);

  private static final int ROW_H = 22;

  /** The tree view's rules, added to the stylesheet only when the report has a tree. */
  static final String STYLESHEET =
      """
      .tree { margin-bottom: 0.75rem; font-size: 0.75rem; border: 1px solid var(--border); padding: 0.25rem 0.5rem; }
      .tree-row { display: grid; grid-template-columns: 18rem 1fr; gap: 0.5rem; align-items: center; }
      .tree-label { white-space: normal; overflow-wrap: anywhere; }
      .tree-meta { color: var(--muted); }
      svg.tree-track { display: block; width: 100%; height: auto; }
      details.tree-scope > summary { cursor: pointer; list-style: none; }
      details.tree-scope > summary::marker, details.tree-scope > summary::-webkit-details-marker { display: none; }
      details.tree-scope > summary .tree-label::before { content: "▶ "; font-size: 0.65rem; color: var(--subtle); }
      details.tree-scope[open] > summary .tree-label::before { content: "▼ "; }
      details.tree-scope > summary:focus-visible { outline: 2px solid var(--link); }
      """;

  /** Whether {@code root} gets a tree view: it has at least one nested scope. */
  static boolean hasTree(ScopeRecord root, Map<Long, List<ScopeRecord>> children) {
    return !children.getOrDefault(root.scopeId(), List.of()).isEmpty();
  }

  /**
   * Writes the tree view of {@code root}, or nothing when it has no nested scope.
   *
   * @param children the nested scopes of each scope, by the parent's {@code scopeId}
   */
  static void render(
      StringBuilder sb,
      ScopeRecord root,
      Map<Long, List<ScopeRecord>> children,
      SlowCancel.Context slowCancel) {
    if (!hasTree(root, children)) return;
    var scopes = collect(root, children);

    Instant start = null;
    Instant end = null;
    int rows = 0;
    for (var scope : scopes) {
      rows += 1 + scope.tasks().size();
      for (var t : times(scope)) {
        if (start == null || t.isBefore(start)) start = t;
        if (end == null || t.isAfter(end)) end = t;
      }
    }
    var axis = new Axis(start, Math.max(Duration.between(start, end).toNanos(), 1L));
    boolean open = rows <= MAX_OPEN_ROWS;

    sb.append("<div class=\"tree\">\n");
    renderAxis(sb, axis, root.openTime());
    var tree = new Tree(axis, children, open, new HashSet<>(), slowCancel);
    renderBlock(sb, tree, root, 0, true, true);
    sb.append("</div>\n");
  }

  /** What every block of one tree shares. */
  private record Tree(
      Axis axis,
      Map<Long, List<ScopeRecord>> children,
      boolean open,
      Set<Long> drawn,
      SlowCancel.Context slowCancel) {}

  /** The tree's time axis: its start, and its length in nanoseconds (at least 1). */
  private record Axis(Instant start, long lengthNs) {
    double x(Instant t) {
      return (double) Duration.between(start, t).toNanos() / lengthNs * TRACK_W;
    }

    double width(Instant from, Instant to) {
      return (double) Duration.between(from, to).toNanos() / lengthNs * TRACK_W;
    }

    Instant end() {
      return start.plusNanos(lengthNs);
    }
  }

  /** The root and every scope reachable from it, each once, in drawing order. */
  private static List<ScopeRecord> collect(
      ScopeRecord root, Map<Long, List<ScopeRecord>> children) {
    var out = new ArrayList<ScopeRecord>();
    var seen = new HashSet<Long>();
    var stack = new ArrayList<ScopeRecord>();
    stack.add(root);
    while (!stack.isEmpty()) {
      var scope = stack.remove(stack.size() - 1);
      if (!seen.add(scope.scopeId())) continue;
      out.add(scope);
      stack.addAll(children.getOrDefault(scope.scopeId(), List.of()));
    }
    return out;
  }

  /** Every timestamp of a scope and its tasks that the axis must hold. */
  private static List<Instant> times(ScopeRecord scope) {
    var times = new ArrayList<Instant>();
    times.add(scope.openTime());
    if (scope.closeTime() != null) times.add(scope.closeTime());
    if (scope.cancelTime() != null) times.add(scope.cancelTime());
    for (var task : scope.tasks()) {
      times.add(task.forkTime());
      if (task.completionTime() != null) times.add(task.completionTime());
    }
    return times;
  }

  private static void renderAxis(StringBuilder sb, Axis axis, Instant rootOpen) {
    sb.append("<div class=\"tree-row\"><span class=\"tree-label\"></span>");
    openTrack(sb);
    sb.append("<line x1=\"0\" y1=\"18\" x2=\"")
        .append((int) TRACK_W)
        .append("\" y2=\"18\" class=\"tick\"/>\n");
    // Ticks at whole intervals from the root's open, labelled as offsets from it
    long interval = ReportFormat.niceTickIntervalNs(axis.lengthNs(), 8);
    long rootOffset = Duration.between(axis.start(), rootOpen).toNanos();
    long first = -Math.floorDiv(rootOffset, interval);
    for (long k = first; rootOffset + k * interval <= axis.lengthNs(); k++) {
      long at = rootOffset + k * interval;
      double x = (double) at / axis.lengthNs() * TRACK_W;
      String label = k == 0 ? "0" : (k > 0 ? "+" : "-") + formatAxisLabel(Math.abs(k) * interval);
      boolean nearEnd = x > TRACK_W - 40;
      sb.append("<line x1=\"")
          .append(f(x))
          .append("\" y1=\"15\" x2=\"")
          .append(f(x))
          .append("\" y2=\"21\" class=\"tick\"/>\n<text x=\"")
          .append(f(nearEnd ? x - 2 : x + 2))
          .append("\" y=\"11\" class=\"tick-label\" font-size=\"8\" font-family=\"monospace\"")
          .append(nearEnd ? " text-anchor=\"end\"" : "")
          .append(">")
          .append(escape(label))
          .append("</text>\n");
    }
    sb.append("</svg></div>\n");
  }

  /**
   * Writes one scope's block: its lifetime row, then each task's row followed by the blocks of the
   * scopes that task opened, in open order. A nested block is a {@code <details>} whose {@code
   * <summary>} is the lifetime row only, so no task bar is inside a summary.
   *
   * @param highlight whether every scope above this one has a critical task; a failure, a
   *     cancellation or a missing completion turns the outline off for that scope and below it
   * @param onPath whether this scope was opened by its parent's critical task and the parent is on
   *     the critical path (true for the root)
   */
  private static void renderBlock(
      StringBuilder sb,
      Tree tree,
      ScopeRecord scope,
      int depth,
      boolean highlight,
      boolean onPath) {
    tree.drawn().add(scope.scopeId());
    long criticalTaskId = HtmlRenderer.criticalTaskId(scope);
    long cancellingTaskId = HtmlRenderer.cancellingTaskId(scope);
    boolean childHighlight = highlight && criticalTaskId >= 0;
    long outlinedTaskId = childHighlight ? criticalTaskId : -1L;
    boolean scopeOnPath = onPath && childHighlight;

    if (depth == 0) {
      sb.append("<div class=\"tree-block\" data-tree-scope=\"")
          .append(scope.scopeId())
          .append("\">\n");
      renderScopeRow(sb, tree.axis(), scope, depth, false);
    } else {
      sb.append("<details class=\"tree-scope\" data-tree-scope=\"")
          .append(scope.scopeId())
          .append("\"")
          .append(tree.open() ? " open" : "")
          .append(">\n<summary>");
      renderScopeRow(sb, tree.axis(), scope, depth, scopeOnPath);
      sb.append("</summary>\n");
    }

    // The scopes each task opened, in open order; any naming no task of this scope go last
    var byTask = new LinkedHashMap<Long, List<ScopeRecord>>();
    for (var task : scope.tasks()) byTask.putIfAbsent(task.taskId(), new ArrayList<>());
    var unplaced = new ArrayList<ScopeRecord>();
    var nested = new ArrayList<>(tree.children().getOrDefault(scope.scopeId(), List.of()));
    nested.sort(Comparator.comparing(ScopeRecord::openTime));
    for (var child : nested) {
      var list = byTask.get(child.parent().taskId());
      if (list != null) list.add(child);
      else unplaced.add(child);
    }

    for (var task : scope.tasks()) {
      renderTaskRow(
          sb,
          tree.axis(),
          scope,
          task,
          depth,
          outlinedTaskId,
          criticalTaskId,
          cancellingTaskId,
          tree.slowCancel());
      boolean childOnPath = scopeOnPath && task.taskId() == criticalTaskId;
      for (var child : byTask.get(task.taskId())) {
        if (!tree.drawn().contains(child.scopeId())) {
          renderBlock(sb, tree, child, depth + 1, childHighlight, childOnPath);
        }
      }
    }
    for (var child : unplaced) {
      if (!tree.drawn().contains(child.scopeId())) {
        renderBlock(sb, tree, child, depth + 1, childHighlight, false);
      }
    }
    sb.append(depth == 0 ? "</div>\n" : "</details>\n");
  }

  private static void renderScopeRow(
      StringBuilder sb, Axis axis, ScopeRecord scope, int depth, boolean outlined) {
    // What it is nested in comes right after the name, before the duration and task count, so it
    // is the last thing a narrow label loses; the title holds the whole label.
    String parentRef =
        scope.parent() == null
            ? null
            : "↳ task " + scope.parent().taskId() + " of " + escape(scope.parent().scopeName());
    String meta =
        (scope.closeTime() != null
                ? formatDuration(Duration.between(scope.openTime(), scope.closeTime()))
                : "not closed")
            + " · tasks: "
            + scope.tasks().size()
            + (scope.joiner() == null ? "" : " · joiner: " + escape(scope.joiner()));
    String name = escape(scope.name());
    sb.append("<div class=\"tree-row\"><span class=\"tree-label\" style=\"padding-left:")
        .append(indent(depth, false))
        .append("\" title=\"")
        .append(name)
        .append(parentRef == null ? "" : " " + parentRef)
        .append(" ")
        .append(meta)
        .append("\">")
        .append(name);
    if (parentRef != null) {
      sb.append(" <span class=\"parent-ref\">").append(parentRef).append("</span>");
    }
    sb.append(" <span class=\"tree-meta\">").append(meta).append("</span></span>");
    openTrack(sb);
    var end = scope.closeTime() != null ? scope.closeTime() : axis.end();
    double x = axis.x(scope.openTime());
    double w = Math.max(axis.width(scope.openTime(), end), MIN_SCOPE_W);
    sb.append("<rect x=\"")
        .append(f(x))
        .append("\" y=\"2\" width=\"")
        .append(f(w))
        .append("\" height=\"18\" rx=\"2\" style=\"fill:")
        .append(scope.closeTime() != null ? COLOR_SCOPE_BAR : COLOR_INCOMPLETE)
        .append(outlined ? ";stroke:" + COLOR_CRITICAL_STROKE + ";stroke-width:2" : "")
        .append("\"><title>")
        .append(HtmlRenderer.scopeBarTitle(scope))
        .append("</title></rect>\n");
    markers(sb, axis, scope);
    sb.append("</svg></div>\n");
  }

  private static void renderTaskRow(
      StringBuilder sb,
      Axis axis,
      ScopeRecord scope,
      TaskRecord task,
      int depth,
      long outlinedTaskId,
      long criticalTaskId,
      long cancellingTaskId,
      SlowCancel.Context slowCancel) {
    String label =
        "#"
            + task.taskId()
            + (task.taskName() != null && !task.taskName().isBlank()
                ? " " + escape(task.taskName())
                : "");
    sb.append("<div class=\"tree-row\"><span class=\"tree-label\" style=\"padding-left:")
        .append(indent(depth, true))
        .append("\" title=\"")
        .append(label)
        .append("\">")
        .append(label)
        .append("</span>");
    openTrack(sb);
    double x = axis.x(task.forkTime());
    double w =
        task.completionTime() != null
            ? Math.max(axis.width(task.forkTime(), task.completionTime()), STUB_W)
            : STUB_W;
    sb.append("<svg data-scope-id=\"")
        .append(scope.scopeId())
        .append("\" data-task-id=\"")
        .append(task.taskId())
        .append("\" x=\"")
        .append(f(x))
        .append("\" y=\"2\" width=\"")
        .append(f(w))
        .append("\" height=\"18\" overflow=\"hidden\">\n<rect width=\"")
        .append(f(w))
        .append("\" height=\"18\" rx=\"2\" style=\"fill:")
        .append(HtmlRenderer.outcomeColor(task.outcome()))
        .append(
            task.taskId() == outlinedTaskId
                ? ";stroke:" + COLOR_CRITICAL_STROKE + ";stroke-width:2"
                : "")
        .append("\">\n<title>")
        .append(
            HtmlRenderer.taskBarTitle(scope, task, criticalTaskId, cancellingTaskId, slowCancel))
        .append("</title>\n</rect>\n</svg>\n");
    markers(sb, axis, scope);
    sb.append("</svg></div>\n");
  }

  /**
   * The segments of the scope's cancel marker (#65) and deadline marker (#66) across one of its own
   * rows, for each the scope has. The deadline is drawn by the detail view's rule.
   */
  private static void markers(StringBuilder sb, Axis axis, ScopeRecord scope) {
    if (scope.cancelTime() != null) {
      String x = f(axis.x(scope.cancelTime()));
      SvgMarker.line(
          sb, "cancel-marker", x, 0, ROW_H, HtmlRenderer.cancelMarkerTitle(scope), false);
    }
    if (HtmlRenderer.drawsDeadline(scope, HtmlRenderer.scopeTimelineNs(scope))) {
      String x = f(axis.x(scope.openTime().plus(scope.timeout())));
      SvgMarker.line(
          sb, "deadline-marker", x, 0, ROW_H, HtmlRenderer.deadlineMarkerTitle(scope), false);
    }
  }

  private static void openTrack(StringBuilder sb) {
    sb.append("<svg class=\"tree-track\" viewBox=\"0 0 ")
        .append(VIEW_W)
        .append(" ")
        .append(ROW_H)
        .append("\">\n");
  }

  /** The label's left padding: one step per level, capped at {@link #MAX_INDENT}. */
  static String indent(int depth, boolean task) {
    double rem = Math.min(depth, MAX_INDENT) + (task ? 0.5 : 0.0);
    return rem + "rem";
  }
}
