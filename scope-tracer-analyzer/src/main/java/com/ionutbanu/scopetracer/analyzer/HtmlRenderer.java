package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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

  /**
   * The text of the report's one executable script, exactly as it sits between {@code <script>} and
   * {@code </script>}. The Content-Security-Policy hash is computed from this same string (#277),
   * so the two cannot drift apart.
   */
  private static final String FILTER_SCRIPT =
      "\n"
          + """
              (function(){
                var search   = document.getElementById('search');
                var okSuccess  = document.getElementById('show-success');
                var okFailed   = document.getElementById('show-failed');
                var okCancelled = document.getElementById('show-cancelled');
                function update() {
                  var q = search.value.trim().toLowerCase();
                  document.querySelectorAll('section[data-scope]').forEach(function(s) {
                    var nm = s.dataset.scope.toLowerCase();
                    var oc = s.dataset.outcome;
                    var nameOk = !q || nm.indexOf(q) >= 0;
                    var outcomeOk =
                      (oc === 'success'    && okSuccess.checked)   ||
                      (oc === 'failed'     && okFailed.checked)    ||
                      (oc === 'cancelled'  && okCancelled.checked) ||
                      (oc === 'incomplete');
                    s.style.display = (nameOk && outcomeOk) ? '' : 'none';
                  });
                  document.querySelectorAll('details.scope-group').forEach(function(d) {
                    var any = Array.from(d.querySelectorAll('section[data-scope]'))
                      .some(function(s){ return s.style.display !== 'none'; });
                    d.style.display = any ? '' : 'none';
                  });
                }
                search.addEventListener('input', update);
                okSuccess.addEventListener('change', update);
                okFailed.addEventListener('change', update);
                okCancelled.addEventListener('change', update);

                var errorsOnly = document.getElementById('errors-only');
                if (errorsOnly) errorsOnly.addEventListener('click', function() {
                  okSuccess.checked = false;
                  okFailed.checked = true;
                  okCancelled.checked = true;
                  update();
                });

                var exportBtn = document.getElementById('export-json');
                if (exportBtn) exportBtn.addEventListener('click', function() {
                  var data = document.getElementById('trace-data');
                  if (!data) return;
                  var blob = new Blob([data.textContent], {type: 'application/json'});
                  var url = URL.createObjectURL(blob);
                  var a = document.createElement('a');
                  a.href = url;
                  a.download = 'scope-tracer-trace.json';
                  document.body.appendChild(a);
                  a.click();
                  document.body.removeChild(a);
                  URL.revokeObjectURL(url);
                });
              })();
              """;

  /** {@code <meta>} carrying the policy: only the filter script above may run. */
  private static final String CSP_META =
      "<meta http-equiv=\"Content-Security-Policy\" content=\"script-src 'sha256-"
          + sha256Base64(FILTER_SCRIPT)
          + "'\"/>\n";

  private static String sha256Base64(String text) {
    try {
      var digest =
          MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      return Base64.getEncoder().encodeToString(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // SHA-256 is required of every JDK
    }
  }

  // SVG coordinate width for per-scope timelines; task bars fill this space.
  private static final double TIMELINE_W = 800.0;

  // Estimated rendered width of a single character at font-size="11" font-family="monospace".
  // Conservative — real metrics vary by browser/font (~6.6px for SF Mono, ~6.8px for Consolas);
  // 7.0 errs slightly toward truncation so we don't over-promise the fit.
  private static final double LABEL_CHAR_WIDTH_PX = 7.0;

  // Horizontal slack reserved inside each bar: 4px left padding (matches <text x="4">) plus
  // 4px right breathing room so labels don't kiss the rounded-corner stroke.
  private static final double LABEL_PADDING_PX = 8.0;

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
   * scope was cancelled is marked slow (#251); {@code render(model)} uses one second. The marker is
   * the text {@code slow} in the task's Outcome cell and bar title. A task with no completion in a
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
    sb.append(CSP_META);
    sb.append(
        """
        <title>scope-tracer report</title>
        <style>
        :root {
          color-scheme: light dark;
          --bg: #fafafa; --fg: #212121; --muted: #616161; --subtle: #707070; --strong: #424242;
          --border: #e0e0e0; --th-bg: #f5f5f5; --track: #f0f0f0; --tick: #bdbdbd; --bar-text: #ffffff;
          --success-text: #2e7d32; --failed-text: #c62828; --cancelled-text: #b34700; --unknown-text: #6e6e6e;
          --critical-text: #b45309; --link: #1565c0; --scope-edge: #1565c0; --cancel-line: #6a1b9a;
          --input-bg: #ffffff; --input-border: #bdbdbd; --hover-bg: #f5f5f5;
          --code-fg: #374151; --code-bg: #f9fafb;
        }
        @media (prefers-color-scheme: dark) {
          :root:not([data-theme="light"]) {
            --bg: #14161a; --fg: #e8e8e8; --muted: #a0a6ad; --subtle: #9aa0a6; --strong: #d0d4d8;
            --border: #3a3f46; --th-bg: #23262b; --track: #2a2e34; --tick: #5a6068; --bar-text: #ffffff;
            --success-text: #81c784; --failed-text: #ff8a80; --cancelled-text: #ffb74d; --unknown-text: #9aa0a6;
            --critical-text: #fbbf24; --link: #6ea8fe; --scope-edge: #6ea8fe; --cancel-line: #ce93d8;
            --input-bg: #1e2126; --input-border: #5a6068; --hover-bg: #2c3036;
            --code-fg: #d0d4d8; --code-bg: #1e2126;
          }
        }
        :root[data-theme="dark"] {
          color-scheme: dark;
          --bg: #14161a; --fg: #e8e8e8; --muted: #a0a6ad; --subtle: #9aa0a6; --strong: #d0d4d8;
          --border: #3a3f46; --th-bg: #23262b; --track: #2a2e34; --tick: #5a6068; --bar-text: #ffffff;
          --success-text: #81c784; --failed-text: #ff8a80; --cancelled-text: #ffb74d; --unknown-text: #9aa0a6;
          --critical-text: #fbbf24; --link: #6ea8fe; --scope-edge: #6ea8fe; --cancel-line: #ce93d8;
          --input-bg: #1e2126; --input-border: #5a6068; --hover-bg: #2c3036;
          --code-fg: #d0d4d8; --code-bg: #1e2126;
        }
        :root[data-theme="light"] { color-scheme: light; }
        body { font-family: monospace; background: var(--bg); color: var(--fg); margin: 2rem; max-width: 1200px; }
        h1   { font-size: 1.2rem; margin-bottom: 0.25rem; }
        .summary { color: var(--muted); font-size: 0.85rem; margin-bottom: 1rem; }
        .count-success { color: var(--success-text); }
        .count-failed { color: var(--failed-text); }
        .count-cancelled { color: var(--cancelled-text); }
        section  { margin-bottom: 2rem; }
        h2   { font-size: 1rem; margin-bottom: 0.5rem; border-bottom: 1px solid var(--border); padding-bottom: 0.25rem; }
        .scope-meta { color: var(--muted); font-size: 0.8rem; margin-bottom: 0.75rem; }
        table { border-collapse: collapse; font-size: 0.82rem; margin-bottom: 0.75rem; width: 100%; }
        th,td { text-align: left; padding: 3px 8px; border-bottom: 1px solid var(--border); }
        th { background: var(--th-bg); }
        .outcome-success   { color: var(--success-text); font-weight: bold; }
        .outcome-failed    { color: var(--failed-text); font-weight: bold; }
        .outcome-cancelled { color: var(--cancelled-text); font-weight: bold; }
        .outcome-unknown   { color: var(--unknown-text); }
        .timeline-wrap { overflow-x: auto; margin-bottom: 0.5rem; }
        svg.timeline { display: block; width: 100%; height: auto; }
        svg .track { fill: var(--track); }
        svg .tick { stroke: var(--tick); stroke-width: 1; }
        svg .tick-label { fill: var(--subtle); }
        svg .bar-label { fill: var(--bar-text); }
        .child-scope { margin-left: 2rem; border-left: 3px solid var(--scope-edge); padding-left: 1rem; }
        .parent-ref  { font-size: 0.75rem; color: var(--muted); font-weight: normal; margin-left: 0.5rem; }
        .nested-scope-ref { font-size: 0.75rem; color: var(--link); margin-left: 0.5rem; }
        .critical-path-note { color: var(--critical-text); font-size: 0.75rem; margin-left: 0.3rem; }
        .legend { display: flex; gap: 1.2rem; font-size: 0.8rem; margin-bottom: 1rem; color: var(--muted); flex-wrap: wrap; }
        .legend-item { display: flex; align-items: center; gap: 0.3rem; }
        .legend-swatch { display: inline-block; width: 12px; height: 12px; border-radius: 2px; flex-shrink: 0; }
        .filter-bar { display: flex; gap: 1rem; align-items: center; margin-bottom: 1.5rem; flex-wrap: wrap; font-size: 0.85rem; color: var(--muted); }
        .filter-bar input[type="text"] { font-family: monospace; font-size: 0.85rem; padding: 0.3rem 0.6rem; border: 1px solid var(--input-border); border-radius: 3px; width: 200px; background: var(--input-bg); color: var(--fg); }
        .filter-bar label { display: flex; align-items: center; gap: 0.3rem; cursor: pointer; }
        .filter-bar button { font-family: monospace; font-size: 0.8rem; padding: 0.3rem 0.6rem; border: 1px solid var(--input-border); border-radius: 3px; background: var(--input-bg); cursor: pointer; color: var(--strong); }
        .filter-bar button:hover { background: var(--hover-bg); }
        .filter-sep { color: var(--subtle); }
        .anchor-link { font-size: 0.75rem; color: var(--subtle); text-decoration: none; margin-left: 0.4rem; font-weight: normal; }
        .anchor-link:hover { color: var(--link); }
        .overview-label { font-size: 0.75rem; color: var(--subtle); margin-bottom: 0.2rem; }
        details.scope-group { margin-bottom: 1.5rem; }
        details.scope-group > summary { cursor: pointer; font-size: 0.9rem; font-weight: bold; padding: 0.4rem 0; list-style: none; border-bottom: 2px solid var(--border); margin-bottom: 1rem; color: var(--strong); }
        details.scope-group > summary::marker, details.scope-group > summary::-webkit-details-marker { display: none; }
        details.scope-group > summary::before { content: "▶ "; font-size: 0.65rem; color: var(--subtle); }
        details.scope-group[open] > summary::before { content: "▼ "; }
        .group-stats { font-size: 0.75rem; font-weight: normal; color: var(--muted); margin-left: 0.5rem; }
        details.stack-trace { margin-top: 0.25rem; }
        details.stack-trace > summary { cursor: pointer; color: var(--subtle); font-size: 0.75rem; }
        pre.stack-trace-body { font-size: 0.7rem; margin: 0.25rem 0 0; overflow-x: auto; white-space: pre; color: var(--code-fg); background: var(--code-bg); padding: 0.4rem; border-radius: 3px; }
        """);
    // Only in a report with a scope its joiner cancelled, so a report without one is unchanged.
    if (model.scopes().stream().anyMatch(s -> s.cancelTime() != null)) {
      sb.append(
          """
          svg .cancel-marker { stroke: var(--cancel-line); stroke-width: 2; stroke-dasharray: 4 2; }
          .after-cancel { color: var(--muted); font-size: 0.75rem; margin-left: 0.3rem; }
          """);
    }
    // Only in a report where some scope draws a deadline marker (#66): its palette token, in the
    // same three places as the others, and the marker's stroke.
    if (model.scopes().stream().anyMatch(s -> drawsDeadline(s, scopeTimelineNs(s)))) {
      sb.append(
          """
          :root { --deadline-line: #00796b; }
          @media (prefers-color-scheme: dark) { :root:not([data-theme="light"]) { --deadline-line: #4db6ac; } }
          :root[data-theme="dark"] { --deadline-line: #4db6ac; }
          svg .deadline-marker { stroke: var(--deadline-line); stroke-width: 2; }
          """);
    }
    // Only in a report with a task that kept running past the threshold (#251).
    if (!SlowCancel.slowTasks(model, slowCancel).isEmpty()) {
      sb.append(
          """
          .slow-cancel { color: var(--failed-text); font-size: 0.75rem; font-weight: bold; margin-left: 0.3rem; }
          """);
    }
    // Only in a report with a repeated scope (#67), so a report without one is unchanged.
    var repeatedScopes = RepeatedScopeStats.of(model);
    if (!repeatedScopes.isEmpty()) sb.append(RepeatedScopesSection.STYLESHEET);
    // Only in a report with a tree view (#69), so a report without nesting is unchanged.
    if (rootScopes.stream().anyMatch(r -> TreeView.hasTree(r, children))) {
      sb.append(TreeView.STYLESHEET);
    }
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
    renderRecordingNotice(sb, model.missingEvents());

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
    renderSummaryStats(sb, rootScopes, totalNs);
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
    var correlatedSuffixes = findCorrelatedSuffixes(rootScopes);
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
      String key = effectiveKey(rootScopes.get(i), correlatedSuffixes);
      // Find the end of the consecutive run with this key.
      int runEnd = i + 1;
      while (runEnd < rootScopes.size()
          && effectiveKey(rootScopes.get(runEnd), correlatedSuffixes).equals(key)) {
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
                    + computeGroupStats(run)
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
    sb.append("<script>").append(FILTER_SCRIPT).append("</script>\n");

    sb.append("</body>\n</html>\n");
    return sb.toString();
  }

  // ── Recording notice ─────────────────────────────────────────────────────────

  /**
   * Writes {@code <div id="recording-notice">} when {@code missing} has anything to say, and
   * nothing otherwise, so a report of a complete recording is unchanged. Two parts, each only when
   * its tier has something: {@code data-kind="missing"}, with one list item per non-zero count, and
   * {@code data-kind="unfinished"}; then the link to the buffer-tuning section. Styled inline with
   * the palette's custom properties only, so the shared stylesheet stays as it is.
   */
  private static void renderRecordingNotice(StringBuilder sb, MissingEvents missing) {
    if (!missing.anyMissing() && !missing.anyUnfinished()) return;
    sb.append(
        "<div id=\"recording-notice\" style=\"border:1px solid var(--border);"
            + "background:var(--th-bg);color:var(--fg);padding:0.25rem 0.75rem;"
            + "margin-bottom:1rem;font-size:0.85rem\">\n");
    if (missing.anyMissing()) {
      sb.append("<div data-kind=\"missing\">\n")
          .append(
              "<p><strong>Events are missing from this recording.</strong> The report cannot"
                  + " show what they recorded.</p>\n")
          .append("<ul>\n");
      if (missing.tasksWithoutCompletionInClosedScopes() > 0) {
        sb.append("<li>Tasks with no completion event although their scope closed: ")
            .append(missing.tasksWithoutCompletionInClosedScopes())
            .append(". The report draws them as incomplete.</li>\n");
      }
      if (missing.completionsWithoutFork() > 0) {
        sb.append("<li>Completion events with no TaskForked event: ")
            .append(missing.completionsWithoutFork())
            .append(". They are left out of the report.</li>\n");
      }
      if (missing.scopesWithoutOpen() > 0) {
        sb.append("<li>Scopes with no ScopeOpened event: ")
            .append(missing.scopesWithoutOpen())
            .append(", holding ")
            .append(missing.eventsWithoutOpen())
            .append(
                " events. They are left out of the report. A scope opened before the recording"
                    + " started has no ScopeOpened event either.</li>\n");
      }
      sb.append("</ul>\n</div>\n");
    }
    if (missing.anyUnfinished()) {
      sb.append("<div data-kind=\"unfinished\">\n")
          .append(
              "<p><strong>Some scopes had not finished when the recording ended.</strong> Scopes"
                  + " with no close event: ")
          .append(missing.scopesWithoutClose())
          .append("; tasks in them with no completion event: ")
          .append(missing.tasksWithoutCompletionInOpenScopes())
          .append(
              ". They were still running when the recording was written, as in a recording"
                  + " dumped from a running program, or JFR dropped their end events.</p>\n")
          .append("</div>\n");
    }
    sb.append("<p>JFR drops events when a thread's buffer fills: see <a href=\"")
        .append(AnalyzerMain.BUFFER_TUNING_URL)
        .append(
            "\" target=\"_blank\" rel=\"noopener\" style=\"color:var(--link)\">JFR buffer"
                + " tuning</a>.</p>\n")
        .append("</div>\n");
  }

  // ── Summary stats ────────────────────────────────────────────────────────────

  private static void renderSummaryStats(
      StringBuilder sb, List<ScopeRecord> rootScopes, long totalNs) {
    long succeeded = rootScopes.stream().filter(s -> "success".equals(scopeOutcome(s))).count();
    long failed = rootScopes.stream().filter(s -> "failed".equals(scopeOutcome(s))).count();
    long cancelled = rootScopes.stream().filter(s -> "cancelled".equals(scopeOutcome(s))).count();

    var durations =
        rootScopes.stream()
            .filter(s -> s.closeTime() != null)
            .map(s -> Duration.between(s.openTime(), s.closeTime()).toNanos())
            .sorted()
            .toList();

    sb.append("<p class=\"summary\">")
        .append(rootScopes.size())
        .append(" scope(s) &nbsp;|&nbsp;")
        .append(" <span class=\"count-success\">")
        .append(succeeded)
        .append(" success</span>");
    if (failed > 0)
      sb.append(" &nbsp;·&nbsp; <span class=\"count-failed\">")
          .append(failed)
          .append(" failed</span>");
    if (cancelled > 0)
      sb.append(" &nbsp;·&nbsp; <span class=\"count-cancelled\">")
          .append(cancelled)
          .append(" cancelled</span>");
    if (!durations.isEmpty()) {
      var percentiles = RepeatedScopeStats.Percentiles.of(durations);
      sb.append(" &nbsp;|&nbsp; median: ")
          .append(formatDuration(Duration.ofNanos(percentiles.p50())));
      if (percentiles.p95() != null) {
        sb.append(" &nbsp;|&nbsp; p95: ")
            .append(formatDuration(Duration.ofNanos(percentiles.p95())));
      }
    }
    sb.append(" &nbsp;|&nbsp; wall: ").append(formatDuration(Duration.ofNanos(totalNs)));
    sb.append("</p>\n");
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
      sb.append("<line class=\"cancel-marker\" x1=\"")
          .append(cancelX)
          .append("\" y1=\"2\" x2=\"")
          .append(cancelX)
          .append("\" y2=\"")
          .append(axisY)
          .append("\">\n<title>")
          .append(cancelMarkerTitle(scope))
          .append("</title>\n</line>\n");
    }
    // Deadline marker: where the scope's timeout falls on its own timeline (#66), a solid line
    // from the same top to the axis, unlike the dashed cancel marker. Only when it falls within
    // what is drawn: not for a scope that finished first, a saturated timeout or a zero one.
    if (drawsDeadline(scope, scopeDurationNs)) {
      String deadlineX = f((double) scope.timeout().toNanos() / scopeDurationNs * TIMELINE_W);
      sb.append("<line class=\"deadline-marker\" x1=\"")
          .append(deadlineX)
          .append("\" y1=\"2\" x2=\"")
          .append(deadlineX)
          .append("\" y2=\"")
          .append(axisY)
          .append("\">\n<title>")
          .append(deadlineMarkerTitle(scope))
          .append("</title>\n</line>\n");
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

  private static long scopeTimelineNs(ScopeRecord scope) {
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

  // ── Grouping helpers ─────────────────────────────────────────────────────────

  /**
   * Strips a trailing numeric suffix (e.g. {@code "order-19"} → {@code "order"}) to group
   * repeatedly-named scopes. Names without a numeric suffix are returned unchanged.
   */
  static String groupKey(String name) {
    int lastDash = name.lastIndexOf('-');
    if (lastDash <= 0) return name;
    String suffix = name.substring(lastDash + 1);
    boolean numericSuffix = !suffix.isEmpty() && suffix.chars().allMatch(Character::isDigit);
    return numericSuffix ? name.substring(0, lastDash) : name;
  }

  /**
   * Extracts the trailing numeric suffix from a scope name (the part after the last {@code -} when
   * it consists entirely of digits), or {@code ""} when the name has no such suffix.
   *
   * <p>Examples: {@code "order-processing-001"} → {@code "001"}, {@code "checkout-flow"} → {@code
   * ""}.
   */
  private static String numericSuffix(String name) {
    int lastDash = name.lastIndexOf('-');
    if (lastDash < 0) return "";
    String suffix = name.substring(lastDash + 1);
    return (!suffix.isEmpty() && suffix.chars().allMatch(Character::isDigit)) ? suffix : "";
  }

  /**
   * Returns the set of numeric suffixes that appear across ≥ 2 distinct base names in {@code
   * rootScopes}. Such suffixes are "correlated" — they identify pipeline stages of the same request
   * instance (e.g. {@code "001"} shared by {@code order-processing-001} and {@code
   * order-dispatch-001}).
   */
  private static Set<String> findCorrelatedSuffixes(List<ScopeRecord> rootScopes) {
    var suffixToBaseNames = new HashMap<String, Set<String>>();
    for (var scope : rootScopes) {
      String suffix = numericSuffix(scope.name());
      if (!suffix.isEmpty()) {
        suffixToBaseNames.computeIfAbsent(suffix, k -> new HashSet<>()).add(groupKey(scope.name()));
      }
    }
    var correlated = new HashSet<String>();
    for (var entry : suffixToBaseNames.entrySet()) {
      if (entry.getValue().size() >= 2) correlated.add(entry.getKey());
    }
    return correlated;
  }

  /**
   * Returns the effective group key for {@code scope} given the pre-computed set of correlated
   * suffixes. Correlated-suffix scopes are keyed by their suffix; all others by their base name.
   */
  private static String effectiveKey(ScopeRecord scope, Set<String> correlatedSuffixes) {
    String suffix = numericSuffix(scope.name());
    return (!suffix.isEmpty() && correlatedSuffixes.contains(suffix))
        ? suffix
        : groupKey(scope.name());
  }

  /** Returns a one-line stat summary for use in a group {@code <summary>} element. */
  private static String computeGroupStats(List<ScopeRecord> group) {
    long succeeded = group.stream().filter(s -> "success".equals(scopeOutcome(s))).count();
    long failed = group.stream().filter(s -> "failed".equals(scopeOutcome(s))).count();
    var durations =
        group.stream()
            .filter(s -> s.closeTime() != null)
            .map(s -> Duration.between(s.openTime(), s.closeTime()).toNanos())
            .sorted()
            .toList();
    var out = new StringBuilder();
    out.append(succeeded).append("/").append(group.size()).append(" success");
    if (failed > 0) out.append(", ").append(failed).append(" failed");
    if (!durations.isEmpty()) {
      out.append(" · median ")
          .append(formatDuration(Duration.ofNanos(RepeatedScopeStats.median(durations))));
    }
    return out.toString();
  }

  // ── Outcome helpers ──────────────────────────────────────────────────────────

  /**
   * Returns the outcome of a scope as a lowercase string for {@code data-outcome}, the overview
   * colour, the summary counts and the repeated-scopes section. A scope with no {@code closeTime}
   * is {@code incomplete} (it had not finished, or its {@code ScopeClosed} was dropped), whatever
   * its tasks did. Otherwise the worst task: {@code failed}, then {@code cancelled}, then {@code
   * success} when every task succeeded. A closed scope with a {@code cancelTime} whose every
   * non-success task never started ({@link ScopeRecord#neverStarted(TaskRecord)}) is {@code
   * cancelled}; any other task without an outcome leaves it {@code incomplete}.
   */
  static String scopeOutcome(ScopeRecord scope) {
    if (scope.closeTime() == null || scope.tasks().isEmpty()) return "incomplete";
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

  // ── Tick / formatting helpers ─────────────────────────────────────────────────

  /**
   * Picks a "nice" tick interval so at most {@code maxTicks} ticks appear on the axis. The interval
   * is always a round number of ns/µs/ms/s to keep labels readable.
   */
  static long niceTickIntervalNs(long durationNs, int maxTicks) {
    long[] candidates = {
      1L,
      2L,
      5L,
      10L,
      20L,
      50L,
      100L,
      200L,
      500L,
      1_000L,
      2_000L,
      5_000L,
      10_000L,
      20_000L,
      50_000L,
      100_000L,
      200_000L,
      500_000L,
      1_000_000L,
      2_000_000L,
      5_000_000L,
      10_000_000L,
      20_000_000L,
      50_000_000L,
      100_000_000L,
      200_000_000L,
      500_000_000L,
      1_000_000_000L,
      2_000_000_000L,
      5_000_000_000L
    };
    long target = Math.max(durationNs / maxTicks, 1L);
    for (long c : candidates) {
      if (c >= target) return c;
    }
    return candidates[candidates.length - 1];
  }

  static String formatAxisLabel(long ns) {
    if (ns == 0) return "0";
    if (ns < 1_000L) return ns + "ns";
    if (ns < 1_000_000L) {
      long v = ns / 1_000L;
      return (ns % 1_000L == 0) ? v + "µs" : String.format(Locale.ROOT, "%.2fµs", ns / 1_000.0);
    }
    if (ns < 1_000_000_000L) {
      long v = ns / 1_000_000L;
      return (ns % 1_000_000L == 0)
          ? v + "ms"
          : String.format(Locale.ROOT, "%.2fms", ns / 1_000_000.0);
    }
    long v = ns / 1_000_000_000L;
    return (ns % 1_000_000_000L == 0)
        ? v + "s"
        : String.format(Locale.ROOT, "%.3fs", ns / 1_000_000_000.0);
  }

  static String formatDuration(Duration d) {
    long ns = d.toNanos();
    if (ns < 1_000L) return ns + "ns";
    if (ns < 1_000_000L) return String.format(Locale.ROOT, "%.2fµs", ns / 1_000.0);
    if (ns < 1_000_000_000L) return String.format(Locale.ROOT, "%.2fms", ns / 1_000_000.0);
    return String.format(Locale.ROOT, "%.3fs", ns / 1_000_000_000.0);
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
   * The label for a task's or scope owner's thread: the name when non-blank, else {@code vt-<id>}
   * when the id is known, else {@code <unknown>} - a task with no completion event, whose thread is
   * not in the recording (#203).
   */
  static String displayThread(String threadName, long threadId) {
    if (threadName != null && !threadName.isBlank()) return threadName;
    if (threadId > 0) return "vt-" + threadId;
    return "<unknown>";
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

  static String escape(String s) {
    if (s == null) return "";
    return s.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;");
  }

  static String f(double v) {
    return String.format(Locale.ROOT, "%.2f", v);
  }

  /**
   * Picks the longest task-bar label variant that fits inside {@code barWidthPx}, using a
   * char-width approximation for the bar's monospace font. Tiers, in order of preference:
   *
   * <ol>
   *   <li>{@code "#N taskName"} — full label
   *   <li>{@code "#N method:line"} — when {@code taskName} contains {@code '#'}, drop the class
   *       prefix. For our {@code Class#method:line} caller-frame format this preserves the
   *       actionable half.
   *   <li>Right-truncate the best surviving candidate (class-dropped form when available, else the
   *       full name) with {@code "…"}. Skipped when fewer than 4 name chars + ellipsis would fit
   *       after {@code "#N "}.
   *   <li>{@code "#N"} alone — guaranteed final fallback.
   * </ol>
   *
   * <p>The bar's nested {@code <svg overflow="hidden">} viewport still hard-clips the result as a
   * safety net for char-width estimation drift across browsers/fonts.
   */
  static String fitBarLabel(long taskId, String taskName, double barWidthPx) {
    String index = "#" + taskId;
    int maxChars = (int) Math.floor((barWidthPx - LABEL_PADDING_PX) / LABEL_CHAR_WIDTH_PX);
    if (maxChars <= 0) return index;
    if (taskName == null || taskName.isBlank()) return index;

    // Tier 1: full label
    String full = index + " " + taskName;
    if (full.length() <= maxChars) return full;

    // Tier 2: drop class prefix (e.g. "LiveOrderProcessingDemo#runFulfillment:160" →
    // "runFulfillment:160")
    int hash = taskName.indexOf('#');
    String shortened = null;
    if (hash > 0 && hash < taskName.length() - 1) {
      shortened = index + " " + taskName.substring(hash + 1);
      if (shortened.length() <= maxChars) return shortened;
    }

    // Tier 3: ellipsis-truncate the best surviving candidate. Require at least
    // "#N " + 4 name chars + "…" to bother.
    String candidate = shortened != null ? shortened : full;
    int minLen = index.length() + 1 + 4 + 1; // "#N " + 4 chars + "…"
    if (maxChars >= minLen) {
      // candidate.substring(0, maxChars - 1) keeps maxChars-1 chars, then "…" makes maxChars total
      return candidate.substring(0, maxChars - 1) + "…";
    }

    // Tier 4: index alone
    return index;
  }
}
