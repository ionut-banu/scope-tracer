package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_CANCELLED;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_CRITICAL_STROKE;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_FAILED;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_INCOMPLETE;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_SCOPE_BAR;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_SUCCESS;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.NEVER_STARTED;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.cancelMarkerTitle;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.cancelledBy;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.cancellingTaskId;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.causeSuffix;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.criticalTaskId;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.deadlineMarkerTitle;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.drawsDeadline;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.embeddedJson;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.failedLabel;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.neverStarted;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.outcomeColor;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.scopeBarTitle;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.scopeOutcome;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.taskBarTitle;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.displayThread;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.f;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.fitBarLabel;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatAxisLabel;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.niceTickIntervalNs;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Writes the list of scopes, which {@link HtmlRenderer} returns only for a model with no run: the
 * legend, the summary, the overview and a section per scope with its task table and SVG timeline,
 * in the full and the condensed form. {@link RunPage} has its tables. The rules it shares with the
 * tree view stay in {@link HtmlRenderer}.
 */
final class ClassicReport {

  // SVG coordinate width for per-scope timelines; task bars fill this space.
  private static final double TIMELINE_W = 800.0;

  private static final DateTimeFormatter TIMESTAMP_FMT =
      DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

  private ClassicReport() {}

  /** {@link HtmlRenderer#render(TraceModel)}'s page. */
  static String render(TraceModel model) {
    return render(model, SlowCancel.DEFAULT_THRESHOLD, HtmlRenderer.DEFAULT_MAX_SCOPES);
  }

  /** {@link HtmlRenderer#render(TraceModel, Duration)}'s page. */
  static String render(TraceModel model, Duration slowCancel) {
    return render(model, slowCancel, HtmlRenderer.DEFAULT_MAX_SCOPES);
  }

  /**
   * {@link HtmlRenderer#render(TraceModel, Duration, int)}'s page; {@code maxScopes} is checked
   * there, not here.
   */
  static String render(TraceModel model, Duration slowCancel, int maxScopes) {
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
    sb.append(ReportScript.cspMeta(ReportScript.FILTER_SCRIPT));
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
          .append(embeddedJson(model, slowCancel))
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
    var cancelTime = scope.cancelTime();

    if (depth > 0) sb.append("<div class=\"child-scope\">\n");

    scopeHeader(sb, scope, sectionId);

    // The tree view (#69): a root and every scope nested under it on one axis
    if (depth == 0) TreeView.render(sb, scope, children, slowContext);

    // The task whose completion made the joiner cancel the scope, when the recording says (#252)
    long cancellingTaskId = cancellingTaskId(scope);
    long criticalTaskId = criticalTaskId(scope);

    taskTable(
        sb,
        scope,
        nestedScopes.getOrDefault(scope.scopeId(), Map.of()),
        slowContext,
        cancellingTaskId);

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

  /**
   * A scope's opening {@code <section>} tag, heading and metadata line. The tag is left open: the
   * caller writes {@code </section>}. {@code sectionId} is {@code null} for a nested scope, which
   * gets no anchor and no filter attributes.
   */
  static void scopeHeader(StringBuilder sb, ScopeRecord scope, String sectionId) {
    var openTime = scope.openTime();
    var closeTime = scope.closeTime() != null ? scope.closeTime() : openTime;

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
  }

  /**
   * A scope's task table. {@code nestedScopes} maps a task id of this scope to the name of the
   * scope nested under it, and {@code cancellingTaskId} is {@link HtmlRenderer#cancellingTaskId}'s
   * for {@code scope}, passed in so that a caller drawing more of the scope computes it once.
   */
  static void taskTable(
      StringBuilder sb,
      ScopeRecord scope,
      Map<Long, String> nestedScopes,
      SlowCancel.Context context,
      long cancellingTaskId) {
    var openTime = scope.openTime();
    var cancelTime = scope.cancelTime();
    long criticalTaskId = criticalTaskId(scope);

    // ── Task table ─────────────────────────────────────────────────────────────
    sb.append(
        "<table>\n<tr><th>#</th><th>name</th><th>thread</th><th>fork offset</th><th>duration</th><th>outcome</th></tr>\n");
    for (var task : scope.tasks()) {
      var forkOffset = Duration.between(openTime, task.forkTime());
      var taskDuration =
          task.completionTime() != null
              ? Duration.between(task.forkTime(), task.completionTime())
              : null;
      var nestedScopeName = nestedScopes.get(task.taskId());
      boolean isCritical = task.taskId() == criticalTaskId;
      String criticalDelta =
          isCritical && task.completionTime() != null
              ? formatDuration(Duration.between(openTime, task.completionTime()))
              : null;
      var afterCancel = SlowCancel.note(scope, task, context);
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
}
