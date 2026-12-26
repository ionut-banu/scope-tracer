package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.displayThread;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.f;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.fitBarLabel;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatAxisLabel;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.niceTickIntervalNs;

import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Renders a {@link TraceModel} as a self-contained HTML report with an inline SVG Gantt timeline.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * String html = HtmlRenderer.render(model);
 * Files.writeString(Path.of("report.html"), html);
 * }</pre>
 */
public final class HtmlRenderer {

  // SVG coordinate width for per-scope timelines; task bars fill this space.
  private static final double TIMELINE_W = 800.0;

  static final String COLOR_SUCCESS = "#4caf50";
  static final String COLOR_CRITICAL_STROKE = "#d97706";
  static final String COLOR_FAILED = "#e53935";
  static final String COLOR_CANCELLED = "#fb8c00";
  static final String COLOR_INCOMPLETE = "#9e9e9e";
  static final String COLOR_SCOPE_BAR = "#1565c0";

  private static final DateTimeFormatter TIMESTAMP_FMT =
      DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

  private HtmlRenderer() {}

  /**
   * Renders the trace model as a self-contained HTML document. The document contains inline CSS,
   * SVG, and JavaScript; no external resources are referenced.
   *
   * @param model the trace to render; must not be {@code null}.
   * @return the full HTML document as a string.
   */
  public static String render(TraceModel model) {
    return render(model, SlowCancel.DEFAULT_THRESHOLD, DEFAULT_MAX_SCOPES);
  }

  /**
   * The number of scopes up to which the report draws every scope (#117). A recording with more is
   * rendered condensed by {@link #render(TraceModel)}: a summary, the slowest root scopes and the
   * failed, cancelled and unfinished ones. The agent's report at exit uses it.
   */
  public static final int DEFAULT_MAX_SCOPES = 2000;

  /** A {@code maxScopes} for {@link #render(TraceModel, Duration, int)} that never condenses. */
  public static final int UNLIMITED = Integer.MAX_VALUE;

  /**
   * {@link #render(TraceModel)} with the threshold past which a task that kept running after its
   * scope was cancelled is marked slow (#251); {@code render(model)} uses 100 ms. The marker is the
   * text {@code slow} in the task's Outcome cell and bar title. A task with no completion in a
   * cancelled scope with no close is measured to {@link TraceModel#recordingEnd()}, and its text
   * says {@code still running at least}.
   *
   * @param model the trace to render; must not be {@code null}.
   * @param slowCancel a task is slow when its time after cancel is greater than this; must not be
   *     {@code null}.
   * @return the full HTML document as a string.
   */
  public static String render(TraceModel model, Duration slowCancel) {
    return render(model, slowCancel, DEFAULT_MAX_SCOPES);
  }

  /**
   * {@link #render(TraceModel, Duration)} with the number of scopes ({@code model.scopes().size()},
   * nested ones included) above which the report is condensed (#117): a notice, a summary of the
   * whole recording, the {@value CondensedReport#SLOWEST} slowest root scopes and the failed,
   * cancelled and unfinished ones (at most {@value CondensedReport#PROBLEMS}), and no embedded
   * trace or export button. At or below {@code maxScopes}, or with {@link #UNLIMITED}, every scope
   * is drawn.
   *
   * @param model the trace to render; must not be {@code null}.
   * @param slowCancel see {@link #render(TraceModel, Duration)}.
   * @param maxScopes the limit, at least 1.
   * @return the full HTML document as a string.
   * @throws IllegalArgumentException when {@code maxScopes} is less than 1.
   */
  public static String render(TraceModel model, Duration slowCancel, int maxScopes) {
    if (maxScopes < 1) throw new IllegalArgumentException("maxScopes must be at least 1");
    boolean condensed = model.scopes().size() > maxScopes;
    var slowContext = new SlowCancel.Context(model.recordingEnd(), slowCancel);
    // A root is a scope with no parent, or whose parent is not in the model (a hand-built model:
    // JfrParser finds parents only among scopes with a ScopeOpened). Without the second half such a
    // scope would be in no section at all.
    var scopeIds = new HashSet<Long>();
    for (var scope : model.scopes()) scopeIds.add(scope.scopeId());
    var rootScopes =
        model.scopes().stream()
            .filter(s -> s.parent() == null || !scopeIds.contains(s.parent().parentScopeId()))
            .toList();

    // Build children / nested-scope lookup maps, keyed by the parent's scopeId (not name) so
    // same-named sibling scopes are never conflated.
    var children = new HashMap<Long, List<ScopeRecord>>();
    var nestedScopes = new HashMap<Long, Map<Long, String>>();
    for (var scope : model.scopes()) {
      if (scope.parent() != null && scopeIds.contains(scope.parent().parentScopeId())) {
        children.computeIfAbsent(scope.parent().parentScopeId(), k -> new ArrayList<>()).add(scope);
        nestedScopes
            .computeIfAbsent(scope.parent().parentScopeId(), k -> new HashMap<>())
            .put(scope.parent().taskId(), scope.name());
      }
    }

    // Above the limit only some root scopes are drawn (#117); the rest are counted.
    var selection = condensed ? CondensedReport.select(rootScopes, children) : null;
    var drawnRoots = condensed ? selection.shown() : rootScopes;

    var sb = new StringBuilder();
    sb.append(
        """
        <!DOCTYPE html>
        <html lang="en">
        <head>
        <meta charset="UTF-8"/>
        """);
    // The policy goes before every script and style, so it is in force for the whole page (#277).
    sb.append(ReportScript.CSP_META);
    sb.append(ReportStyles.HEAD);
    var repeatedScopes = RepeatedScopeStats.of(model);
    ReportStyles.appendConditional(
        sb, model, slowCancel, rootScopes, children, !repeatedScopes.isEmpty());
    sb.append(
        """
        </style>
        </head>
        <body>
        <h1>scope-tracer report</h1>
        <div class="legend">
        <span class="legend-item"><span class="legend-swatch" style="background:#1565c0"></span>scope lifetime</span>
        <span class="legend-item"><span class="legend-swatch" style="background:#4caf50"></span>success</span>
        <span class="legend-item"><span class="legend-swatch" style="background:#e53935"></span>failed</span>
        <span class="legend-item"><span class="legend-swatch" style="background:#fb8c00"></span>cancelled</span>
        <span class="legend-item"><span class="legend-swatch" style="background:#9e9e9e"></span>incomplete</span>
        <span class="legend-item"><span class="legend-swatch" style="background:#4caf50;box-shadow:0 0 0 2px #d97706"></span>critical path</span>
        </div>
        """);

    // Embed the trace model as inline JSON so the "Export JSON" button can offer it as a
    // download without requiring a server round-trip. The script tag is type="application/json"
    // so the browser does not execute it. No string from the recording may end or reopen the
    // element: TraceModelJson writes "/" as "\/", and embeddedJson writes every "<" as the JSON
    // escape for U+003C, which also rules out "<!--" and "<script" (#265).
    // A condensed report embeds nothing: the whole trace is what made it too large (#117).
    if (!condensed) {
      sb.append("<script type=\"application/json\" id=\"trace-data\">")
          .append(embeddedJson(model))
          .append("</script>\n");
    }

    // ── Recording notice: events missing, scopes unfinished (only when there are some) ───────
    ReportSummary.renderRecordingNotice(sb, model.missingEvents());

    if (model.scopes().isEmpty()) {
      sb.append("<p class=\"summary\">No scopes found in recording.</p>\n</body>\n</html>\n");
      return sb.toString();
    }

    var globalMin =
        model.scopes().stream().map(ScopeRecord::openTime).min(Instant::compareTo).get();
    var globalMax =
        model.scopes().stream()
            .map(s -> s.closeTime() != null ? s.closeTime() : s.openTime())
            .max(Instant::compareTo)
            .get();
    var totalNs = Math.max(Duration.between(globalMin, globalMax).toNanos(), 1L);

    // ── Summary stats ──────────────────────────────────────────────────────────
    ReportSummary.renderSummaryStats(sb, rootScopes, totalNs);
    if (condensed) {
      CondensedReport.render(sb, model.scopes().size(), maxScopes, rootScopes, children, selection);
    }

    // ── Filter / search bar ────────────────────────────────────────────────────
    sb.append(
        """
        <div class="filter-bar">
        <input type="text" id="search" placeholder="filter by name…" autocomplete="off"/>
        <span class="filter-sep">|</span>
        <label><input type="checkbox" id="show-success" checked> success</label>
        <label><input type="checkbox" id="show-failed" checked> failed</label>
        <label><input type="checkbox" id="show-cancelled" checked> cancelled</label>
        <span class="filter-sep">|</span>
        <button type="button" id="errors-only" title="show only failed and cancelled scopes">errors only</button>
        """);
    if (!condensed) {
      sb.append(
          """
          <button type="button" id="export-json" title="download the trace as JSON">export JSON</button>
          """);
    }
    sb.append("</div>\n");

    // ── Global wall-clock overview ─────────────────────────────────────────────
    renderGlobalOverview(sb, drawnRoots, globalMin, totalNs, condensed);

    // ── Repeated scopes (#67): only when a scope key occurs twice ──────────────
    RepeatedScopesSection.render(sb, repeatedScopes);

    // ── Scope sections, strict chronological order ────────────────────────────
    // Scopes are iterated in open-time order (guaranteed by JfrParser). Consecutive scopes
    // that share the same effective group key are wrapped in a <details class="scope-group">
    // collapsible. Non-consecutive occurrences of the same name are NOT merged into one group,
    // which ensures the rendered DOM order is always strictly chronological.
    // A condensed report draws its selection as it is, in the selection's order, ungrouped: a
    // group of the scopes picked out of a run would report statistics of the picks.
    var correlatedSuffixes = ScopeGrouping.findCorrelatedSuffixes(rootScopes);
    int sectionIndex = 0;
    if (condensed) {
      for (var scope : drawnRoots) {
        if (sectionIndex == 0 && !selection.problems().isEmpty()) {
          sb.append(
                  "<p class=\"overview-label\">root scopes with a failed, cancelled or unfinished scope in them: ")
              .append(selection.problems().size())
              .append(" of ")
              .append(selection.problemTotal())
              .append("</p>\n");
        }
        if (sectionIndex == selection.problems().size()) {
          sb.append("<p class=\"overview-label\">slowest of the other root scopes: ")
              .append(selection.slowest().size())
              .append("</p>\n");
        }
        renderScope(sb, scope, "scope-" + sectionIndex, 0, children, nestedScopes, slowContext);
        sectionIndex++;
      }
    }
    int i = condensed ? rootScopes.size() : 0;
    while (i < rootScopes.size()) {
      String key = ScopeGrouping.effectiveKey(rootScopes.get(i), correlatedSuffixes);
      // Find the end of the consecutive run with this key.
      int runEnd = i + 1;
      while (runEnd < rootScopes.size()
          && ScopeGrouping.effectiveKey(rootScopes.get(runEnd), correlatedSuffixes).equals(key)) {
        runEnd++;
      }
      var run = rootScopes.subList(i, runEnd);
      boolean isGroup = run.size() > 1;
      if (isGroup) {
        sb.append("<details class=\"scope-group\" open>\n<summary>")
            .append(escape(key))
            .append(
                " <span class=\"group-stats\">("
                    + run.size()
                    + " scopes &nbsp;·&nbsp; "
                    + ScopeGrouping.computeGroupStats(run)
                    + ")</span></summary>\n");
      }
      for (var scope : run) {
        renderScope(sb, scope, "scope-" + sectionIndex, 0, children, nestedScopes, slowContext);
        sectionIndex++;
      }
      if (isGroup) {
        sb.append("</details>\n");
      }
      i = runEnd;
    }

    // ── Inline filter JS ───────────────────────────────────────────────────────
    sb.append("<script>").append(ReportScript.FILTER_SCRIPT).append("</script>\n");

    sb.append("</body>\n</html>\n");
    return sb.toString();
  }

  // ── Global overview SVG ──────────────────────────────────────────────────────

  /**
   * Renders a horizontal wall-clock bar spanning the full recording window. Each root scope is a
   * coloured rectangle; clicking it scrolls to that scope's section. Uses {@code style="fill:..."}
   * (not bare {@code fill="..."} SVG attributes) so count-based tests on per-scope bars are
   * unaffected.
   */
  private static void renderGlobalOverview(
      StringBuilder sb,
      List<ScopeRecord> rootScopes,
      Instant globalMin,
      long totalNs,
      boolean condensed) {
    sb.append(
        condensed
            ? "<p class=\"overview-label\">recording timeline of the root scopes drawn below —"
                + " click a scope to jump</p>\n"
            : "<p class=\"overview-label\">recording timeline — click a scope to jump</p>\n");
    sb.append("<div class=\"timeline-wrap\" style=\"margin-bottom:1.5rem\">\n");
    sb.append(
        "<svg class=\"timeline\" viewBox=\"0 0 800 44\" xmlns=\"http://www.w3.org/2000/svg\">\n");
    // background track
    sb.append("<rect x=\"0\" y=\"8\" width=\"800\" height=\"18\" class=\"track\" rx=\"2\"/>\n");

    int i = 0;
    for (var scope : rootScopes) {
      long startNs = Duration.between(globalMin, scope.openTime()).toNanos();
      Instant endInstant =
          scope.closeTime() != null ? scope.closeTime() : scope.openTime().plusMillis(1);
      long endNs = Duration.between(globalMin, endInstant).toNanos();
      double x = (double) startNs / totalNs * TIMELINE_W;
      double w = Math.max((double) (endNs - startNs) / totalNs * TIMELINE_W, 3.0);
      String color = scopeOutcomeColor(scope);
      // Use style="fill:..." to keep inline fill="..." attributes exclusive to per-scope bars.
      sb.append("<a href=\"#scope-")
          .append(i)
          .append("\" style=\"text-decoration:none\">\n")
          .append("<rect x=\"")
          .append(f(x))
          .append("\" y=\"8\" width=\"")
          .append(f(w))
          .append("\" height=\"18\" rx=\"1\" style=\"fill:")
          .append(color)
          .append(";opacity:0.85\">\n<title>")
          .append(escape(scope.name()))
          .append(" | ")
          .append(formatDuration(Duration.between(scope.openTime(), endInstant)))
          .append("</title>\n</rect>\n</a>\n");
      i++;
    }

    // Start / end timestamp labels
    sb.append(
            "<text x=\"0\" y=\"40\" class=\"tick-label\" font-size=\"8\" font-family=\"monospace\">")
        .append(escape(TIMESTAMP_FMT.format(globalMin)))
        .append("</text>\n");
    sb.append(
            "<text x=\"800\" y=\"40\" class=\"tick-label\" font-size=\"8\""
                + " font-family=\"monospace\" text-anchor=\"end\">")
        .append(escape(TIMESTAMP_FMT.format(globalMin.plusNanos(totalNs))))
        .append("</text>\n");

    sb.append("</svg>\n</div>\n");
  }

  // ── Per-scope section ────────────────────────────────────────────────────────

  private static void renderScope(
      StringBuilder sb,
      ScopeRecord scope,
      String sectionId,
      int depth,
      Map<Long, List<ScopeRecord>> children,
      Map<Long, Map<Long, String>> nestedScopes,
      SlowCancel.Context slowContext) {

    var openTime = scope.openTime();
    var closeTime = scope.closeTime() != null ? scope.closeTime() : openTime;
    var scopeDurationNs = Math.max(Duration.between(openTime, closeTime).toNanos(), 1L);

    if (depth > 0) sb.append("<div class=\"child-scope\">\n");

    // <section> with anchor id and filter data attributes (root scopes only)
    sb.append("<section");
    if (sectionId != null) {
      sb.append(" id=\"").append(sectionId).append("\"");
      sb.append(" data-scope=\"").append(escape(scope.name())).append("\"");
      sb.append(" data-outcome=\"").append(scopeOutcome(scope)).append("\"");
    }
    sb.append(">\n<h2>").append(escape(scope.name()));
    if (sectionId != null) {
      sb.append(" <a class=\"anchor-link\" href=\"#")
          .append(sectionId)
          .append("\" title=\"copy link to this scope\">#</a>");
    }
    if (scope.parent() != null) {
      sb.append(" <span class=\"parent-ref\">↳ task ")
          .append(scope.parent().taskId())
          .append(" of ")
          .append(escape(scope.parent().scopeName()))
          .append("</span>");
    }
    sb.append("</h2>\n");

    sb.append("<div class=\"scope-meta\">")
        .append("thread: ")
        .append(escape(displayThread(scope.ownerThreadName(), scope.ownerThreadId())))
        .append(" &nbsp;|&nbsp; opened: ")
        .append(TIMESTAMP_FMT.format(openTime))
        .append(" &nbsp;|&nbsp; duration: ")
        .append(formatDuration(Duration.between(openTime, closeTime)))
        .append(" &nbsp;|&nbsp; tasks: ")
        .append(scope.tasks().size());
    if (scope.joiner() != null) {
      sb.append(" &nbsp;|&nbsp; joiner: ").append(escape(scope.joiner()));
    }
    // right after the joiner segment, where it would be when the joiner is unknown (#66)
    if (scope.timeout() != null) {
      sb.append(" &nbsp;|&nbsp; timeout: ").append(formatDuration(scope.timeout()));
    }
    var cancelTime = scope.cancelTime();
    if (cancelTime != null) {
      sb.append(" &nbsp;|&nbsp; cancelled: +")
          .append(formatDuration(Duration.between(openTime, cancelTime)))
          .append(causeSuffix(scope));
      if (scope.closeTime() != null) {
        sb.append(", closed ")
            .append(formatDuration(Duration.between(cancelTime, scope.closeTime())))
            .append(" later");
      }
    }
    sb.append("</div>\n");

    // The tree view (#69): a root and every scope nested under it on one axis
    if (depth == 0) TreeView.render(sb, scope, children, slowContext);

    // The task whose completion made the joiner cancel the scope, when the recording says (#252)
    long cancellingTaskId = cancellingTaskId(scope);
    long criticalTaskId = criticalTaskId(scope);

    // ── Task table ─────────────────────────────────────────────────────────────
    sb.append(
        "<table>\n<tr><th>#</th><th>name</th><th>thread</th><th>fork offset</th><th>duration</th><th>outcome</th></tr>\n");
    var scopeNestedScopes = nestedScopes.getOrDefault(scope.scopeId(), Map.of());
    for (var task : scope.tasks()) {
      var forkOffset = Duration.between(openTime, task.forkTime());
      var taskDuration =
          task.completionTime() != null
              ? Duration.between(task.forkTime(), task.completionTime())
              : null;
      var nestedScopeName = scopeNestedScopes.get(task.taskId());
      boolean isCritical = task.taskId() == criticalTaskId;
      String criticalDelta =
          isCritical && task.completionTime() != null
              ? formatDuration(Duration.between(openTime, task.completionTime()))
              : null;
      var afterCancel = SlowCancel.note(scope, task, slowContext);
      long triggerId = cancelledBy(cancelTime, cancellingTaskId, task);
      sb.append("<tr data-scope-id=\"")
          .append(scope.scopeId())
          .append("\" data-task-id=\"")
          .append(task.taskId())
          .append("\">")
          .append("<td>")
          .append(task.taskId())
          .append("</td>")
          .append("<td>")
          .append(displayTaskName(task.taskName()))
          .append("</td>")
          .append("<td>")
          .append(escape(displayThread(task.threadName(), task.threadId())))
          .append("</td>")
          .append("<td>+")
          .append(formatDuration(forkOffset))
          .append("</td>")
          .append("<td>")
          .append(taskDuration != null ? formatDuration(taskDuration) : "—")
          .append("</td>")
          .append("<td>")
          .append(
              outcomeCell(
                  task.outcome(),
                  nestedScopeName,
                  triggerId,
                  isCritical,
                  criticalDelta,
                  afterCancel,
                  neverStarted(task, cancellingTaskId)))
          .append("</td>")
          .append("</tr>\n");
    }
    sb.append("</table>\n");

    // ── SVG timeline ───────────────────────────────────────────────────────────
    // The scope bar always fills TIMELINE_W units. Task bars are scaled relative to
    // scopeDurationNs, so they fill the same space regardless of recording length.
    // This prevents thin/invisible bars when scope duration << recording duration.
    int svgHeight = 32 + scope.tasks().size() * 26 + 28;
    sb.append("<div class=\"timeline-wrap\">\n");
    sb.append("<svg class=\"timeline\" viewBox=\"0 0 ")
        .append((int) TIMELINE_W)
        .append(" ")
        .append(svgHeight)
        .append("\" xmlns=\"http://www.w3.org/2000/svg\">\n");

    // Scope lifetime bar — always full width
    sb.append("<rect x=\"0\" y=\"2\" width=\"")
        .append((int) TIMELINE_W)
        .append("\" height=\"18\" fill=\"")
        .append(COLOR_SCOPE_BAR)
        .append("\" rx=\"2\">\n<title>")
        .append(scopeBarTitle(scope))
        .append("</title>\n</rect>\n");

    // Task bars — x and width relative to scope duration
    int row = 0;
    for (var task : scope.tasks()) {
      int y = 32 + row * 26;
      long taskForkNs = Duration.between(openTime, task.forkTime()).toNanos();
      double taskX = (double) taskForkNs / scopeDurationNs * TIMELINE_W;
      double taskW;
      if (task.completionTime() != null) {
        long taskDurNs = Duration.between(task.forkTime(), task.completionTime()).toNanos();
        taskW = Math.max((double) taskDurNs / scopeDurationNs * TIMELINE_W, 4.0);
      } else {
        taskW = 4.0;
      }
      boolean isCriticalBar = task.taskId() == criticalTaskId;
      var color = outcomeColor(task.outcome());
      sb.append("<svg data-scope-id=\"")
          .append(scope.scopeId())
          .append("\" data-task-id=\"")
          .append(task.taskId())
          .append("\" x=\"")
          .append(f(taskX))
          .append("\" y=\"")
          .append(y)
          .append("\" width=\"")
          .append(f(taskW))
          .append("\" height=\"18\" overflow=\"hidden\">\n")
          .append("<rect x=\"0\" y=\"0\" width=\"")
          .append(f(taskW))
          .append("\" height=\"18\" fill=\"")
          .append(color)
          .append("\" rx=\"2\">\n<title>")
          .append(taskBarTitle(scope, task, criticalTaskId, cancellingTaskId, slowContext))
          .append("</title>\n</rect>\n");

      if (isCriticalBar) {
        // Gold outline — visually distinct from cancelled orange
        sb.append("<rect x=\"0\" y=\"0\" width=\"")
            .append(f(taskW))
            .append("\" height=\"18\" fill=\"none\" stroke=\"")
            .append(COLOR_CRITICAL_STROKE)
            .append("\" stroke-width=\"2\" rx=\"2\"/>\n");
      }

      // Bar label: width-aware tiered fit — full "#N name", then drop class prefix
      // (for Class#method:line names), then ellipsis-truncate, then "#N" alone.
      // The SVG's overflow="hidden" still acts as a final clipping safety net.
      String barLabel = fitBarLabel(task.taskId(), task.taskName(), taskW);
      sb.append("<text x=\"4\" y=\"13\" class=\"bar-label\" font-size=\"11\" ")
          .append("font-family=\"monospace\" pointer-events=\"none\">")
          .append(escape(barLabel))
          .append("</text>\n</svg>\n");
      row++;
    }

    // Time axis — ticks capped at 8 to prevent label overlap
    int axisY = 32 + scope.tasks().size() * 26 + 6;
    int labelY = axisY + 12;

    // Cancel marker: where the joiner cancelled the scope, from the top of the scope bar to the
    // axis, scaled as the task bars are. Its stroke is the palette's, through the stylesheet.
    if (cancelTime != null) {
      long cancelNs = Duration.between(openTime, cancelTime).toNanos();
      String cancelX = f((double) cancelNs / scopeDurationNs * TIMELINE_W);
      SvgMarker.line(sb, "cancel-marker", cancelX, 2, axisY, cancelMarkerTitle(scope), true);
    }
    // Deadline marker: where the scope's timeout falls on its own timeline (#66), a solid line
    // from the same top to the axis, unlike the dashed cancel marker. Only when it falls within
    // what is drawn: not for a scope that finished first, a saturated timeout or a zero one.
    if (drawsDeadline(scope, scopeDurationNs)) {
      String deadlineX = f((double) scope.timeout().toNanos() / scopeDurationNs * TIMELINE_W);
      SvgMarker.line(sb, "deadline-marker", deadlineX, 2, axisY, deadlineMarkerTitle(scope), true);
    }
    sb.append("<line x1=\"0\" y1=\"")
        .append(axisY)
        .append("\" x2=\"")
        .append((int) TIMELINE_W)
        .append("\" y2=\"")
        .append(axisY)
        .append("\" class=\"tick\"/>\n");
    long tickIntervalNs = niceTickIntervalNs(scopeDurationNs, 8);
    for (long tickNs = 0; tickNs <= scopeDurationNs; tickNs += tickIntervalNs) {
      double tickX = (double) tickNs / scopeDurationNs * TIMELINE_W;
      sb.append("<line x1=\"")
          .append(f(tickX))
          .append("\" y1=\"")
          .append(axisY - 3)
          .append("\" x2=\"")
          .append(f(tickX))
          .append("\" y2=\"")
          .append(axisY + 3)
          .append("\" class=\"tick\"/>\n");
      String label = tickNs == 0 ? "0" : "+" + formatAxisLabel(tickNs);
      sb.append("<text x=\"")
          .append(f(tickX + 2))
          .append("\" y=\"")
          .append(labelY)
          .append("\" class=\"tick-label\" font-size=\"8\" font-family=\"monospace\">")
          .append(escape(label))
          .append("</text>\n");
    }

    sb.append("</svg>\n</div>\n</section>\n");

    // Child scopes (rendered inside the parent section, below the timeline)
    for (var child : children.getOrDefault(scope.scopeId(), List.of())) {
      renderScope(sb, child, null, depth + 1, children, nestedScopes, slowContext);
    }
    if (depth > 0) sb.append("</div>\n");
  }

  // ── Shared with the tree view (#69) ──────────────────────────────────────────

  /**
   * The task outlined as the scope's critical path, or {@code -1}: the latest-completing task of a
   * scope where every task succeeded and has a completion time, and never of a scope its joiner
   * cancelled (the last task to finish there is not what the scope waited for) or one with no
   * {@code ScopeClosed}, where missing data turns highlighting off.
   */
  static long criticalTaskId(ScopeRecord scope) {
    boolean allSucceeded =
        scope.closeTime() != null
            && scope.cancelTime() == null
            && !scope.tasks().isEmpty()
            && scope.tasks().stream()
                .allMatch(
                    t -> t.outcome() instanceof TaskOutcome.Success && t.completionTime() != null);
    return allSucceeded
        ? scope.tasks().stream()
            .max(Comparator.comparing(TaskRecord::completionTime))
            .map(TaskRecord::taskId)
            .orElse(-1L)
        : -1L;
  }

  /**
   * The text of a task bar's {@code <title>}, escaped: id, name, thread, outcome (with {@code
   * cancelled ← #N}), the critical-path delta and the after-cancel text. The detail view and the
   * tree view both write it, so the two cannot disagree.
   */
  static String taskBarTitle(
      ScopeRecord scope,
      TaskRecord task,
      long criticalTaskId,
      long cancellingTaskId,
      SlowCancel.Context slowContext) {
    boolean isCritical = task.taskId() == criticalTaskId;
    String criticalDelta =
        isCritical && task.completionTime() != null
            ? formatDuration(Duration.between(scope.openTime(), task.completionTime()))
            : null;
    var afterCancel = SlowCancel.note(scope, task, slowContext);
    long triggerId = cancelledBy(scope.cancelTime(), cancellingTaskId, task);
    String tooltipName =
        (task.taskName() != null && !task.taskName().isBlank())
            ? " | " + escape(task.taskName())
            : "";
    return "task "
        + task.taskId()
        + tooltipName
        + " | "
        + escape(displayThread(task.threadName(), task.threadId()))
        + " | "
        + outcomeTooltip(
            task.outcome(),
            triggerId,
            isCritical,
            criticalDelta,
            neverStarted(task, cancellingTaskId))
        + (afterCancel == null ? "" : " · " + afterCancel.text())
        + (afterCancel != null && afterCancel.slow() ? " · slow" : "");
  }

  /**
   * The text of a scope lifetime bar's {@code <title>}, escaped: its name and duration, then {@code
   * | joiner: <name>} when the scope has a joiner (#278).
   */
  static String scopeBarTitle(ScopeRecord scope) {
    var closeTime = scope.closeTime() != null ? scope.closeTime() : scope.openTime();
    return escape(scope.name())
        + " | "
        + formatDuration(Duration.between(scope.openTime(), closeTime))
        + (scope.joiner() == null ? "" : " | joiner: " + escape(scope.joiner()));
  }

  static long scopeTimelineNs(ScopeRecord scope) {
    var closeTime = scope.closeTime() != null ? scope.closeTime() : scope.openTime();
    return Math.max(Duration.between(scope.openTime(), closeTime).toNanos(), 1L);
  }

  /**
   * Whether the scope's timeout falls within its drawn timeline of {@code scopeDurationNs}: it has
   * a positive timeout no later than the end of that timeline.
   */
  static boolean drawsDeadline(ScopeRecord scope, long scopeDurationNs) {
    var timeout = scope.timeout();
    return timeout != null
        && !timeout.isZero()
        && scopeDurationNs > 0
        && timeout.compareTo(Duration.ofNanos(scopeDurationNs)) <= 0;
  }

  /** The text of a deadline marker's {@code <title>}: {@code deadline +<timeout>}. */
  static String deadlineMarkerTitle(ScopeRecord scope) {
    return "deadline +" + formatDuration(scope.timeout());
  }

  /** The text of a cancel marker's {@code <title>}; the scope must have a {@code cancelTime}. */
  static String cancelMarkerTitle(ScopeRecord scope) {
    return "scope cancelled +"
        + formatDuration(Duration.between(scope.openTime(), scope.cancelTime()))
        + causeSuffix(scope);
  }

  /**
   * {@code " (<cause text>)"} for a scope the JDK cancelled in {@code close()} (#250), escaped; the
   * empty string for a joiner's cancel, an unknown cause and no cause.
   */
  static String causeSuffix(ScopeRecord scope) {
    String text = CancelCause.text(scope.cancelCause());
    return text == null ? "" : " (" + escape(text) + ")";
  }

  // ── Outcome helpers ──────────────────────────────────────────────────────────

  /**
   * Returns the outcome of a scope as a lowercase string for {@code data-outcome}, the overview
   * colour, the summary counts and the repeated-scopes section. A scope with no {@code closeTime}
   * is {@code incomplete} (it had not finished, or its {@code ScopeClosed} was dropped), whatever
   * its tasks did. An {@code anySuccessfulOrThrow} scope that got its answer ({@link
   * RunVerdict#answered(ScopeRecord)}) is {@code success}, although its other tasks failed or were
   * cancelled (#383). Otherwise the worst task: {@code failed}, then {@code cancelled}, then {@code
   * success} when every task succeeded. A closed scope with a {@code cancelTime} whose every
   * non-success task never started ({@link ScopeRecord#neverStarted(TaskRecord)}) is {@code
   * cancelled}; any other task without an outcome leaves it {@code incomplete}.
   */
  static String scopeOutcome(ScopeRecord scope) {
    if (scope.closeTime() == null || scope.tasks().isEmpty()) return "incomplete";
    if (RunVerdict.answered(scope)) return "success";
    if (scope.tasks().stream().anyMatch(t -> t.outcome() instanceof TaskOutcome.Failed))
      return "failed";
    if (scope.tasks().stream().anyMatch(t -> t.outcome() instanceof TaskOutcome.Cancelled))
      return "cancelled";
    if (scope.tasks().stream().allMatch(t -> t.outcome() instanceof TaskOutcome.Success))
      return "success";
    if (scope.cancelTime() != null
        && scope.tasks().stream()
            .filter(t -> !(t.outcome() instanceof TaskOutcome.Success))
            .allMatch(scope::neverStarted)) {
      return "cancelled";
    }
    return "incomplete";
  }

  /** Color for the scope bar in the global overview. */
  private static String scopeOutcomeColor(ScopeRecord scope) {
    return switch (scopeOutcome(scope)) {
      case "failed" -> COLOR_FAILED;
      case "cancelled" -> COLOR_CANCELLED;
      case "success" -> COLOR_SUCCESS;
      default -> COLOR_INCOMPLETE;
    };
  }

  private static String outcomeCell(
      TaskOutcome outcome,
      String nestedScopeName,
      long triggerId,
      boolean isCritical,
      String criticalDelta,
      SlowCancel.Note afterCancel,
      boolean neverStarted) {
    var cell =
        outcome == null
            ? "<span class=\"outcome-unknown\">" + (neverStarted ? NEVER_STARTED : "—") + "</span>"
            : switch (outcome) {
              case TaskOutcome.Success s -> "<span class=\"outcome-success\">success</span>";
              case TaskOutcome.Failed f ->
                  "<span class=\"outcome-failed\">failed: "
                      + escape(failedLabel(f))
                      + "</span>"
                      + renderStackTrace(f);
              case TaskOutcome.Cancelled c ->
                  triggerId >= 0
                      ? "<span class=\"outcome-cancelled\">cancelled ← #" + triggerId + "</span>"
                      : "<span class=\"outcome-cancelled\">cancelled</span>";
            };
    if (afterCancel != null) {
      cell += " <span class=\"after-cancel\">" + escape(afterCancel.text()) + "</span>";
      if (afterCancel.slow()) cell += " <span class=\"slow-cancel\">slow</span>";
    }
    if (isCritical && criticalDelta != null) {
      cell +=
          " <span class=\"critical-path-note\">← critical path +"
              + escape(criticalDelta)
              + "</span>";
    }
    if (nestedScopeName == null) return cell;
    return cell + " <span class=\"nested-scope-ref\">↳ " + escape(nestedScopeName) + "</span>";
  }

  /**
   * The task whose completion made the scope's {@code Joiner} cancel it, or {@code -1} when the
   * recording does not say. It is the task of this scope that completed on the thread that emitted
   * the scope's earliest {@code ScopeCancelled} ({@link ScopeRecord#cancelThreadId()}), at or
   * before {@code cancelTime}: both producers emit that event on the thread that called the joiner,
   * which for {@code onComplete} is the thread of the task that just completed. Exactly one task
   * must match. A joiner's cancel on the owner's thread was asked for in {@code onFork}: the task
   * is then the fork that never started ({@link ScopeRecord#cancelledByItsOwnFork}), which has no
   * completion (#267). There is none when the scope has no {@code cancelTime} or no known cancel
   * thread, when that fork cannot be identified (scope not closed, its latest fork has a
   * completion), for a cancel whose cause is not the joiner's ({@code owner-interrupted}, {@code
   * close} or one this version does not know, #250, committed on the owner's thread, which for a
   * nested scope is a task thread of its parent), or when the completing task's completion event is
   * not in the recording. Only the scope's own tasks are considered, so a task of a parent or a
   * child scope is never named. Timestamps alone never decide it: JFR order across threads is not
   * time order.
   */
  static long cancellingTaskId(ScopeRecord scope) {
    var cancelTime = scope.cancelTime();
    var cancelThreadId = scope.cancelThreadId();
    if (cancelTime == null || cancelThreadId == null || cancelThreadId < 0) return -1L;
    // only a joiner's cancel is made by a task's completion: never for a close() cause (#250)
    if (!CancelCause.isJoiner(scope.cancelCause())) return -1L;
    if (cancelThreadId == scope.ownerThreadId()) {
      // asked for in onFork: no task of the scope completes on the owner's thread (#267)
      return scope.tasks().stream()
          .filter(scope::cancelledByItsOwnFork)
          .mapToLong(TaskRecord::taskId)
          .findFirst()
          .orElse(-1L);
    }
    long found = -1L;
    int matches = 0;
    for (var task : scope.tasks()) {
      if (task.threadId() == cancelThreadId
          && task.completionTime() != null
          && !task.completionTime().isAfter(cancelTime)) {
        found = task.taskId();
        matches++;
      }
    }
    return matches == 1 ? found : -1L;
  }

  /** Text of the fork whose own {@code onFork} cancelled its scope: it has no outcome (#267). */
  private static final String NEVER_STARTED = "never started: its fork cancelled the scope";

  /** Whether {@code task} is the scope's cancelling task and has no completion (#267). */
  private static boolean neverStarted(TaskRecord task, long cancellingTaskId) {
    return task.taskId() == cancellingTaskId && task.completionTime() == null;
  }

  /**
   * The task a cancelled task is shown as cancelled by ({@code cancelled ← #N}), or {@code -1} for
   * plain {@code cancelled}: the scope's cancelling task, for a cancelled task that completed at or
   * after {@code cancelTime}. A task that ended by its own {@code InterruptedException} before the
   * joiner cancelled the scope was not cancelled by it, and the cancelling task is never shown as
   * cancelled by itself (a task that threw its own {@code InterruptedException} is recorded as
   * cancelled, and its completion can tie with {@code cancelTime}).
   */
  static long cancelledBy(Instant cancelTime, long cancellingTaskId, TaskRecord task) {
    if (cancellingTaskId < 0
        || task.taskId() == cancellingTaskId
        || cancelTime == null
        || !(task.outcome() instanceof TaskOutcome.Cancelled)
        || task.completionTime() == null
        || task.completionTime().isBefore(cancelTime)) {
      return -1L;
    }
    return cancellingTaskId;
  }

  static String outcomeColor(TaskOutcome outcome) {
    if (outcome == null) return COLOR_INCOMPLETE;
    return switch (outcome) {
      case TaskOutcome.Success s -> COLOR_SUCCESS;
      case TaskOutcome.Failed f -> COLOR_FAILED;
      case TaskOutcome.Cancelled c -> COLOR_CANCELLED;
    };
  }

  private static String outcomeTooltip(
      TaskOutcome outcome,
      long triggerId,
      boolean isCritical,
      String criticalDelta,
      boolean neverStarted) {
    if (outcome == null) return neverStarted ? NEVER_STARTED : "incomplete";
    String base =
        switch (outcome) {
          case TaskOutcome.Success s -> "success";
          case TaskOutcome.Failed f -> "failed: " + escape(failedLabel(f));
          case TaskOutcome.Cancelled c ->
              triggerId >= 0 ? "cancelled ← #" + triggerId : "cancelled";
        };
    if (isCritical && criticalDelta != null) base += " · critical path +" + criticalDelta;
    return base;
  }

  /**
   * Returns the display label for a failed outcome: {@code "ClassName"} when no message is present,
   * or {@code "ClassName: message"} when one is available. Both parts are returned unescaped;
   * callers that embed the result in HTML must pass it through {@link #escape(String)}.
   */
  private static String failedLabel(TaskOutcome.Failed f) {
    var msg = f.exceptionMessage();
    return (msg != null && !msg.isBlank()) ? f.exceptionType() + ": " + msg : f.exceptionType();
  }

  private static String renderStackTrace(TaskOutcome.Failed f) {
    var st = f.stackTrace();
    if (st == null || st.isBlank()) return "";
    return "<details class=\"stack-trace\"><summary>stack trace</summary>"
        + "<pre class=\"stack-trace-body\">"
        + escape(st)
        + "</pre></details>";
  }

  /**
   * Renders the task-name table cell. Returns the escaped name when present, or an em-dash
   * placeholder when the recording carries no label for this task (older recordings, or auto-
   * derivation that returned {@code null}).
   */
  private static String displayTaskName(String taskName) {
    if (taskName == null || taskName.isBlank()) return "<span class=\"outcome-unknown\">—</span>";
    return escape(taskName);
  }

  /**
   * The JSON embedded as the {@code trace-data} element: {@link TraceModelJson#toJson}'s, with
   * every {@code <} written as the JSON escape for U+003C (backslash, {@code u003c}). Inside a
   * {@code <script>} the HTML parser reacts to {@code </script} and to {@code <!--}, and a string
   * from the recording could contain either; with no {@code <} left, none can close the element
   * early or keep it open past its end. {@code JSON.parse} reads the escape back as {@code <}, so
   * the value is unchanged (#265).
   */
  static String embeddedJson(TraceModel model) {
    return TraceModelJson.toJson(model).replace("<", "\\u003c");
  }
}
