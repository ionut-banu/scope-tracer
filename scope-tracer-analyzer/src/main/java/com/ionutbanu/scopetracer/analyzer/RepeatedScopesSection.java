package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * Writes the report's {@code <section id="repeated-scopes">} (spec §3, "Repeated scopes", #67) from
 * {@link RepeatedScopeStats}: per group, its outcomes, its duration percentiles, how many instances
 * have a critical path, and a table of its tasks.
 *
 * <p>The section holds no {@code <svg>}, no {@code fill=} attribute, no {@code data-scope}, no
 * {@code data-scope-id} or {@code data-task-id} and no {@code details.scope-group}, so the filter
 * script, the plugin's Timeline click and the report's count-based checks do not see it. Its
 * heading carries a class, and its rows start with a cell that carries one, so the gallery's report
 * readers do not take it for a scope or a task row. Its size depends on the number of groups and
 * task keys, never on the number of instances.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * var groups = RepeatedScopeStats.of(model);
 * if (!groups.isEmpty()) css.append(RepeatedScopesSection.STYLESHEET);
 * RepeatedScopesSection.render(body, groups);
 * }</pre>
 */
final class RepeatedScopesSection {

  /** The section's rules, added to the stylesheet only when the section is written. */
  static final String STYLESHEET =
      """
      #repeated-scopes h3 { font-size: 0.9rem; margin: 1rem 0 0.25rem; color: var(--strong); }
      .repeated-note, .repeated-meta { color: var(--muted); font-size: 0.8rem; margin: 0.25rem 0; }
      table.repeated-tasks td.num, table.repeated-tasks th.num { text-align: right; }
      .repeated-scroll { overflow-x: auto; max-width: 100%; }
      """;

  /** The one sentence about what the numbers describe; the same for every recording. */
  static final String NOTE =
      "These numbers describe the scopes in this recording and nothing else: a recording made"
          + " with the agent's sample.rate or a package filter holds only the scopes it kept, so"
          + " the numbers describe that sample.";

  private static final String SEP = " &nbsp;·&nbsp; ";
  private static final String NONE = "—";

  private RepeatedScopesSection() {}

  /** Writes the section, or nothing when {@code groups} is empty. */
  static void render(StringBuilder sb, List<RepeatedScopeStats.Group> groups) {
    if (groups.isEmpty()) return;
    sb.append("<section id=\"repeated-scopes\">\n")
        .append("<h2 class=\"repeated-title\">Repeated scopes</h2>\n");
    renderGroups(sb, groups);
    sb.append("</section>\n");
  }

  /** What is in the section under its heading, for a page that has it under one of its own. */
  static void renderGroups(StringBuilder sb, List<RepeatedScopeStats.Group> groups) {
    sb.append("<p class=\"repeated-note\">").append(escape(NOTE)).append("</p>\n");
    for (var group : groups) renderGroup(sb, group);
  }

  private static void renderGroup(StringBuilder sb, RepeatedScopeStats.Group group) {
    int n = group.instances();
    var d = group.duration();
    sb.append("<div class=\"repeated-group\">\n<h3>")
        .append(escape(group.key()))
        .append("</h3>\n<p class=\"repeated-meta\">")
        .append(n)
        .append(" instances")
        .append(SEP)
        .append("success ")
        .append(group.success())
        .append(SEP)
        .append("failed ")
        .append(group.failed())
        .append(" (")
        .append(percent(group.failed(), n))
        .append(")")
        .append(SEP)
        .append("cancelled ")
        .append(group.cancelled())
        .append(" (")
        .append(percent(group.cancelled(), n))
        .append(")")
        .append(SEP)
        .append("incomplete ")
        .append(group.incomplete())
        .append("</p>\n");
    // Only for a group that mixes joiners (#278), so a report without one is unchanged.
    if (!group.joiners().isEmpty()) {
      sb.append("<p class=\"repeated-meta\">joiners: ");
      boolean first = true;
      for (var joiner : group.joiners()) {
        if (!first) sb.append(SEP);
        first = false;
        sb.append(escape(joiner.name())).append(" ×").append(joiner.instances());
      }
      sb.append("</p>\n");
    }
    sb.append("<p class=\"repeated-meta\">duration over ")
        .append(d.n())
        .append(" closed: p50 ")
        .append(duration(d.p50()))
        .append(SEP)
        .append("p95 ")
        .append(duration(d.p95()))
        .append(SEP)
        .append("p99 ")
        .append(duration(d.p99()))
        .append(SEP)
        .append("max ")
        .append(duration(d.max()))
        .append("</p>\n<p class=\"repeated-meta\">")
        .append(group.withCriticalPath())
        .append(" of ")
        .append(n)
        .append(" instances have a critical path</p>\n");
    // The table scrolls inside its own box, so a narrow window (the plugin's Timeline) does not
    // scroll the whole page sideways.
    sb.append(
            "<div class=\"repeated-scroll\">\n<table class=\"repeated-tasks\">\n<tr><th>task</th>")
        .append("<th class=\"num\">runs</th><th class=\"num\">failed</th>")
        .append("<th class=\"num\">cancelled</th><th class=\"num\">unfinished</th>")
        .append("<th class=\"num\">p50</th><th class=\"num\">p95</th>")
        .append("<th class=\"num\">p99</th><th class=\"num\">max</th>")
        .append("<th class=\"num\">critical path</th></tr>\n");
    for (var row : group.tasks()) {
      var t = row.duration();
      sb.append("<tr><td class=\"repeated-task\">").append(escape(row.label())).append("</td>");
      cell(sb, String.valueOf(row.runs()));
      cell(sb, String.valueOf(row.failed()));
      cell(sb, String.valueOf(row.cancelled()));
      cell(sb, String.valueOf(row.unfinished()));
      cell(sb, duration(t.p50()));
      cell(sb, duration(t.p95()));
      cell(sb, duration(t.p99()));
      cell(sb, duration(t.max()));
      cell(
          sb,
          group.withCriticalPath() == 0
              ? NONE
              : row.critical()
                  + " of "
                  + group.withCriticalPath()
                  + " ("
                  + percent(row.critical(), group.withCriticalPath())
                  + ")");
      sb.append("</tr>\n");
    }
    sb.append("</table>\n</div>\n</div>\n");
  }

  private static void cell(StringBuilder sb, String text) {
    sb.append("<td class=\"num\">").append(text).append("</td>");
  }

  private static String duration(Long nanos) {
    return nanos == null ? NONE : formatDuration(Duration.ofNanos(nanos));
  }

  /** {@code part} of {@code whole} as a percentage with one decimal: {@code 33.3%}. */
  static String percent(int part, int whole) {
    return String.format(Locale.ROOT, "%.1f%%", 100.0 * part / whole);
  }
}
