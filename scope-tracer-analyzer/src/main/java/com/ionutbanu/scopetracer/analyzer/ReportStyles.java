package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * The report's stylesheet: the part every report has ({@link #HEAD}) and the parts a report has
 * only when it shows what they style, so a report without that feature stays as it was.
 */
final class ReportStyles {

  private ReportStyles() {}

  /** The {@code <title>} and the opening of the {@code <style>} element, with the base rules. */
  static final String HEAD =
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
        """;

  /**
   * Appends the rules of the features this report shows: cancel markers (#65), deadline markers
   * (#66), slow cancels (#251), repeated scopes (#67) and the tree view (#69).
   */
  static void appendConditional(
      StringBuilder sb,
      TraceModel model,
      Duration slowCancel,
      List<ScopeRecord> rootScopes,
      Map<Long, List<ScopeRecord>> children,
      boolean hasRepeatedScopes) {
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
    if (model.scopes().stream()
        .anyMatch(s -> HtmlRenderer.drawsDeadline(s, HtmlRenderer.scopeTimelineNs(s)))) {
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
    if (hasRepeatedScopes) sb.append(RepeatedScopesSection.STYLESHEET);
    // Only in a report with a tree view (#69), so a report without nesting is unchanged.
    if (rootScopes.stream().anyMatch(r -> TreeView.hasTree(r, children))) {
      sb.append(TreeView.STYLESHEET);
    }
  }
}
