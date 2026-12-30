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

  // What a task table says about a cancel, in both pages
  private static final String AFTER_CANCEL =
      """
      .after-cancel { color: var(--muted); font-size: 0.75rem; margin-left: 0.3rem; }
      """;
  private static final String SLOW_CANCEL =
      """
      .slow-cancel { color: var(--failed-text); font-size: 0.75rem; font-weight: bold; margin-left: 0.3rem; }
      """;

  /** The rules of {@link RunPage} itself, after those of its drawings. */
  private static final String RUN_PAGE =
      """
      body { max-width: 92rem; overflow-wrap: anywhere; }
      table { overflow-wrap: normal; }
      :focus-visible { outline: 3px solid var(--link); outline-offset: 2px; }
      .cause:focus-visible, .clock-scroll:focus-visible, tr:focus-visible { outline-offset: -3px; }
      nav { display: grid; grid-template-columns: repeat(auto-fill, minmax(13.5rem, 1fr)); gap: 0.4rem; margin-bottom: 1.5rem; }
      nav a { display: grid; grid-template-columns: auto 1fr auto; align-content: start; gap: 0.1rem 0.5rem; padding: 0.35rem 0.6rem; border: 1px solid var(--border); border-left-width: 5px; border-radius: 4px; background: var(--input-bg); color: var(--fg); font-size: 0.8rem; text-decoration: none; }
      nav a:hover .name { text-decoration: underline; }
      nav .number { grid-row: span 2; }
      nav .name { grid-column: 2 / 4; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; }
      nav .verdict { grid-column: 2; font-weight: bold; }
      nav .took { color: var(--muted); }
      nav .success { border-left-color: var(--success-text); }
      nav .failed { border-left-color: var(--failed-text); }
      nav .cancelled { border-left-color: var(--cancelled-text); }
      nav .unknown { border-left-color: var(--unknown-text); }
      nav .success .verdict { color: var(--success-text); }
      nav .failed .verdict { color: var(--failed-text); }
      nav .cancelled .verdict { color: var(--cancelled-text); }
      nav .unknown .verdict { color: var(--unknown-text); }
      nav a[aria-current] { box-shadow: 0 0 0 2px var(--fg); }
      nav a[aria-current] .name { font-weight: bold; }
      .run + .run { border-top: 1px solid var(--border); margin-top: 2.5rem; padding-top: 1rem; }
      .scripted .run { border: 0; margin: 0; padding: 0; }
      .headline, .lede, .steps, .player, .more-steps > summary { font-family: system-ui, sans-serif; }
      .headline { font-size: 1.4rem; line-height: 1.3; max-width: 55rem; margin: 1rem 0 0.4rem; border: 0; padding: 0; }
      .headline b { font-weight: inherit; }
      .headline { scroll-margin-bottom: 50vh; }
      .lede { color: var(--muted); line-height: 1.5; max-width: 55rem; margin: 0 0 1rem; }
      .task { font-family: monospace; }
      .story { margin-bottom: 1.5rem; }
      .player:not([hidden]) { display: flex; flex-wrap: wrap; align-items: center; gap: 0.4rem; margin-bottom: 0.6rem; }
      .player button, #export-json { font: inherit; font-size: 0.85rem; padding: 0.3rem 0.7rem; border: 1px solid var(--input-border); border-radius: 4px; background: var(--input-bg); color: var(--strong); cursor: pointer; }
      .player button:hover, #export-json:hover { background: var(--hover-bg); }
      .player [aria-disabled="true"], .player [aria-disabled="true"]:hover { color: var(--subtle); background: var(--bg); border-style: dashed; cursor: default; }
      .player span { color: var(--muted); font-size: 0.85rem; margin-left: 0.4rem; }
      .steps { list-style: none; margin: 0; padding: 0; max-width: 44rem; }
      .steps li { display: grid; grid-template-columns: 2.4rem minmax(0, 1fr); align-items: start; gap: 0.5rem; padding: 0.4rem 0.6rem; font-size: 0.9rem; line-height: 1.5; }
      .steps button { font: inherit; font-size: 0.8rem; font-weight: bold; justify-self: center; min-width: 1.6rem; height: 1.6rem; padding: 0 0.35rem; border: 0; border-radius: 0.8rem; color: var(--bg); print-color-adjust: exact; -webkit-print-color-adjust: exact; }
      .steps .tone-open { background: var(--link); }
      .steps .tone-fail { background: var(--failed-text); }
      .steps .tone-cancel { background: var(--cancelled-text); }
      .steps .tone-ignored { background: var(--ignored-text); }
      .steps .tone-ok { background: var(--success-text); }
      .scripted .steps li, .scripted .steps button, .scripted .pin, .scripted .box[data-task-id], .scripted .row[data-task-id] { cursor: pointer; }
      .exact > summary, .repeated > summary, .more-steps > summary { cursor: pointer; font-weight: bold; margin: 1rem 0 0.5rem; }
      .scopes { overflow-x: auto; }
      .scopes section { overflow-x: auto; min-width: 17rem; margin-bottom: 1.25rem; }
      .marked td { background: var(--th-bg); }
      .marked td:first-child { box-shadow: inset 5px 0 0 var(--fg); font-weight: bold; }
      @media not print {
        .cause .later { display: none; }
        .cause .current circle { stroke: var(--fg); stroke-width: 4; }
        .clock .current rect { stroke: var(--fg); stroke-width: 3; }
        .steps [aria-current] { background: var(--th-bg); box-shadow: inset 4px 0 0 var(--fg); }
      }
      @media screen and (min-width: 900px) {
        .beside { display: flex; flex-wrap: wrap; column-gap: 1.25rem; }
        .beside > * { flex: 1 1 18.5rem; min-width: 0; }
        .beside > .picture { flex: 0 1 auto; max-width: 100%; }
        .beside .held { position: sticky; top: 0; padding-top: 0.4rem; }
        .beside .steps { max-width: none; }
      }
      @media (max-width: 600px) {
        body { margin: 1rem; }
        nav { grid-template-columns: repeat(auto-fill, minmax(10rem, 1fr)); }
        .headline { font-size: 1.2rem; }
        .child-scope { margin-left: 0.25rem; padding-left: 0.5rem; }
        .scopes th:last-child { min-width: 16rem; }
      }
      @media print {
        nav, .player:not([hidden]), #export-json { display: none; }
        article[hidden] { display: block; }
        .scripted .run + .run { border-top: 1px solid var(--border); margin-top: 2.5rem; padding-top: 1rem; }
        .cause svg, .clock svg { max-width: 100%; height: auto; }
        .clock { break-inside: avoid; }
        .cause .pending .not-ended { display: none; }
        .cause .pending .state { display: inline; }
        .cause .box.pending > rect { stroke-width: 2; }
        .cause .box.pending > rect.failed { stroke: var(--failed-text); }
        .cause .box.pending > rect.cancelled { stroke: var(--cancelled-text); stroke-dasharray: 5 3; }
        .cause .box.pending > rect.ignored { stroke: var(--ignored-text); stroke-width: 3; }
        .cause .box.pending > rect.critical { stroke: var(--critical-text); stroke-width: 3; }
        .cause .box.pending > rect.success { stroke: var(--success-text); }
      }
      """;

  /**
   * The rules of {@link OverviewPage} itself, after those of {@link RunPage}. The address alone
   * says what is shown: the overview, or the run that is its target or holds it.
   */
  private static final String OVERVIEW =
      """
      .run, .open-run, body:has(.run:target, .run :target) #overview { display: none; }
      .run:target, .run:has(:target) { display: block; }
      #overview ~ .run { border: 0; margin: 0; padding: 0; }
      #overview [hidden] { display: none; }
      #overview, .open-run, .kind-section { scroll-margin-top: 2rem; }
      #overview, .open-run { font-family: system-ui, sans-serif; font-size: 1rem; }
      h1 { font-size: 1.6rem; line-height: 1.3; margin: 0 0 0.4rem; }
      .kind, .scope, .task, .kinds .num, .runs, #overview code { font-family: monospace; }
      .lede { font-size: 1.05rem; }
      .notice { border: 1px solid var(--border); background: var(--th-bg); padding: 0.25rem 0.75rem; margin-bottom: 1rem; font-size: 0.85rem; line-height: 1.5; }
      #overview code { white-space: nowrap; }
      .find:not([hidden]) { display: flex; flex-wrap: wrap; align-items: baseline; gap: 0.3rem 0.6rem; margin-bottom: 1rem; }
      .find p { flex-basis: 100%; margin: 0; }
      .find input { font: inherit; font-family: monospace; font-size: 0.9rem; padding: 0.3rem 0.6rem; border: 1px solid var(--input-border); border-radius: 4px; width: 16rem; max-width: 100%; box-sizing: border-box; background: var(--input-bg); color: var(--fg); }
      .kinds-scroll { overflow-x: auto; }
      .kinds { font-size: 0.9rem; }
      .kinds th, .kinds td { padding: 0.45rem 0.7rem; vertical-align: baseline; }
      .kinds tbody th { background: none; overflow-wrap: anywhere; min-width: 9rem; }
      .kinds .num { white-space: nowrap; }
      .kinds .num, .kinds thead th:nth-child(2), .kinds thead th:nth-child(3), .kinds thead th:nth-child(4) { text-align: right; }
      .kinds a { color: var(--link); }
      .f-fail { color: var(--failed-text); }
      .f-warn { color: var(--ignored-text); }
      .f-cancel { color: var(--cancelled-text); }
      .f-ok { color: var(--muted); }
      .kind-section { border-top: 2px solid var(--fg); margin: 2.5rem 0 0; padding-top: 0.8rem; }
      .kind-section h2 { border: 0; font-size: 1.3rem; margin: 0; padding: 0; }
      .kind-section h3 { font-size: 0.95rem; margin: 1.2rem 0 0.4rem; }
      .kind-section .about { color: var(--muted); margin: 0.2rem 0 1rem; }
      .kind-section p, .finding { line-height: 1.5; }
      .shape { display: flex; flex-wrap: wrap; column-gap: 1.25rem; }
      .shape > .kind-shape, .shape > .diagram-note { flex: 0 1 auto; min-width: min(100%, 22rem); max-width: 100%; }
      .shape figcaption { width: 0; min-width: 100%; }
      .shape > .answers { flex: 1 1 18.5rem; min-width: 0; max-width: 44rem; font-size: 0.95rem; }
      .answers h3:first-child { margin-top: 0; }
      .answers p { margin: 0 0 1rem; }
      .findings, .runs { list-style: none; margin: 0; padding: 0; }
      .finding { border-left: 4px solid; padding: 0.1rem 0 0.1rem 0.8rem; margin-bottom: 1.1rem; }
      .finding > * { color: var(--fg); }
      .finding p { margin: 0 0 0.4rem; max-width: 60rem; }
      .runs { display: flex; flex-wrap: wrap; gap: 0.1rem 0.35rem; font-size: 0.8rem; }
      .runs li { color: var(--muted); padding: 0.2rem 0; }
      .runs li > * { padding: 0.15rem 0.5rem; }
      .runs span { padding-left: 0; }
      .runs a { border: 1px solid var(--border); border-radius: 0.8rem; background: var(--input-bg); color: var(--link); text-decoration: none; }
      .runs a:hover { text-decoration: underline; }
      #overview summary { cursor: pointer; }
      .finding summary { font-size: 0.85rem; margin: 0.4rem 0; }
      .all-runs > summary, .calm > summary { font-weight: bold; margin: 1rem 0 0.5rem; }
      .repeated-group h3 { font-size: 0.9rem; margin: 1rem 0 0.25rem; }
      #export-json { margin-top: 2rem; }
      .open-run { flex-wrap: wrap; align-items: baseline; gap: 0.4rem 1rem; font-size: 0.9rem; padding-bottom: 0.6rem; border-bottom: 1px solid var(--border); }
      body:has(.run:target, .run :target) .open-run { display: flex; }
      .open-run a { color: var(--link); }
      .open-run .list { font-weight: bold; }
      .open-run .place { color: var(--muted); }
      .open-run .place b { font-weight: inherit; }
      .open-run button { font: inherit; padding: 0.3rem 0.7rem; border: 1px solid var(--input-border); border-radius: 4px; background: var(--input-bg); color: var(--strong); cursor: pointer; }
      .open-run button:hover { background: var(--hover-bg); }
      .open-run [aria-disabled="true"], .open-run [aria-disabled="true"]:hover { color: var(--subtle); background: var(--bg); border-style: dashed; cursor: default; }
      @media (max-width: 600px) {
        .kinds { font-size: 0.75rem; }
        .kinds th, .kinds td { padding: 0.4rem 0.25rem; }
        .kinds tbody th { min-width: 6.2rem; }
      }
      @media print {
        .find:not([hidden]), body:has(.run:target, .run :target) .open-run { display: none; }
        .kind-shape svg { max-width: 100%; height: auto; }
        .finding, .kind-times { break-inside: avoid; }
        .kind-section h2, .kind-section h3 { break-after: avoid; }
      }
      """;

  /** Appends the stylesheet of {@link OverviewPage}: what a run needs, and what is its own. */
  static void appendOverview(StringBuilder sb) {
    appendRunPage(sb, true);
    sb.append(ShapeDiagram.STYLESHEET).append(DurationHistogram.STYLESHEET).append(OVERVIEW);
  }

  /**
   * Appends the stylesheet of {@link RunPage}, {@link #HEAD} included: named in RunPage, the
   * constant would be compiled into that class file as well.
   */
  static void appendRunPage(StringBuilder sb, boolean hasRepeatedScopes) {
    sb.append(HEAD).append(AFTER_CANCEL).append(SLOW_CANCEL);
    sb.append(CauseDiagram.STYLESHEET).append(RunTimeline.STYLESHEET);
    if (hasRepeatedScopes) sb.append(RepeatedScopesSection.STYLESHEET);
    sb.append(RUN_PAGE);
  }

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
          """);
      sb.append(AFTER_CANCEL);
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
      sb.append(SLOW_CANCEL);
    }
    // Only in a report with a repeated scope (#67), so a report without one is unchanged.
    if (hasRepeatedScopes) sb.append(RepeatedScopesSection.STYLESHEET);
    // Only in a report with a tree view (#69), so a report without nesting is unchanged.
    if (rootScopes.stream().anyMatch(r -> TreeView.hasTree(r, children))) {
      sb.append(TreeView.STYLESHEET);
    }
  }
}
