package com.ionutbanu.scopetracer.plugin.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The "Repeated scopes" block of the "Tasks" view (#263): the analyzer's {@code repeatedScopes} as
 * the rows of a table, every cell a plain string, written as the report's "Repeated scopes" section
 * writes the same numbers, so "Timeline" and "Tasks" read the same.
 *
 * <p>Nothing here computes a statistic. Every count and duration is the analyzer's; the only
 * arithmetic is the two display percentages, {@code failed} and {@code cancelled} over {@code
 * instances} and a row's {@code critical} over its group's {@code withCriticalPath}. A number is
 * shown as given, even one inconsistent with another.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * var rows = RepeatedScopesTable.rows(model.repeatedScopes());
 * if (!rows.isEmpty()) {
 *   var tableModel = new DefaultTableModel(RepeatedScopesTable.COLUMNS.toArray(), 0);
 *   for (var row : rows) tableModel.addRow(row.cells().toArray());
 * }
 * }</pre>
 */
public final class RepeatedScopesTable {

  /** The block's heading. */
  public static final String HEADING = "Repeated scopes";

  /** The report's sentence about what the numbers describe, word for word. */
  public static final String NOTE =
      "These numbers describe the scopes in this recording and nothing else: a recording made"
          + " with the agent's sample.rate or a package filter holds only the scopes it kept, so"
          + " the numbers describe that sample.";

  /** The columns, in order. */
  public static final List<String> COLUMNS =
      List.of(
          "Scope / Task",
          "Runs",
          "Success",
          "Failed",
          "Cancelled",
          "Unfinished",
          "p50",
          "p95",
          "p99",
          "Max",
          "Critical Path");

  /** What a value the analyzer gave as {@code null} reads as: an em dash, U+2014. */
  public static final String NONE = "—";

  /** In front of a task row's label, under its group's row. */
  static final String TASK_INDENT = "    ";

  private static final PluginPercentiles NO_DURATIONS =
      new PluginPercentiles(0, null, null, null, null);

  private RepeatedScopesTable() {}

  /**
   * One row of the table.
   *
   * @param group {@code true} for a group's row, {@code false} for a task row under it
   * @param cells one string per column of {@link #COLUMNS}
   * @param tooltip the row's tooltip, or {@code null} for none
   * @param callSite where a double-click on the row goes (#274): a task row's call site, {@code
   *     null} for a group row and for a task row without one
   */
  public record Row(boolean group, List<String> cells, String tooltip, CallSite callSite) {}

  /** Whether "Tasks" shows the block for {@code model}: when it has at least one group. */
  public static boolean shown(PluginTraceModel model) {
    return model != null && model.repeatedScopes() != null && !model.repeatedScopes().isEmpty();
  }

  /**
   * The rows for {@code groups}, in their order: each group's row, then its task rows in their
   * order. Empty for {@code null} or an empty list.
   */
  public static List<Row> rows(List<PluginRepeatedScope> groups) {
    if (groups == null) return List.of();
    var rows = new ArrayList<Row>();
    for (var group : groups) {
      if (group == null) continue;
      rows.add(groupRow(group));
      if (group.tasks() == null) continue;
      for (var task : group.tasks()) {
        if (task != null) rows.add(taskRow(group, task));
      }
    }
    return List.copyOf(rows);
  }

  private static Row groupRow(PluginRepeatedScope group) {
    var d = durations(group.durationNanos());
    int n = group.instances();
    var cells =
        List.of(
            text(group.key()),
            String.valueOf(n),
            String.valueOf(group.success()),
            group.failed() + " (" + percent(group.failed(), n) + ")",
            group.cancelled() + " (" + percent(group.cancelled(), n) + ")",
            String.valueOf(group.incomplete()),
            duration(d.p50()),
            duration(d.p95()),
            duration(d.p99()),
            duration(d.max()),
            group.withCriticalPath() + " of " + n);
    String tooltip =
        "duration over "
            + d.n()
            + " closed; "
            + group.withCriticalPath()
            + " of "
            + n
            + " instances have a critical path";
    return new Row(true, cells, tooltip, null);
  }

  private static Row taskRow(PluginRepeatedScope group, PluginRepeatedTask task) {
    var d = durations(task.durationNanos());
    int withCriticalPath = group.withCriticalPath();
    var cells =
        List.of(
            TASK_INDENT + text(task.label()),
            String.valueOf(task.runs()),
            String.valueOf(d.n()),
            String.valueOf(task.failed()),
            String.valueOf(task.cancelled()),
            String.valueOf(task.unfinished()),
            duration(d.p50()),
            duration(d.p95()),
            duration(d.p99()),
            duration(d.max()),
            withCriticalPath == 0
                ? NONE
                : task.critical()
                    + " of "
                    + withCriticalPath
                    + " ("
                    + percent(task.critical(), withCriticalPath)
                    + ")");
    return new Row(false, cells, null, task.callSite() == null ? null : task.callSite().asExact());
  }

  /**
   * A duration in nanoseconds as the report writes it ({@code HtmlRenderer.formatDuration}): whole
   * nanoseconds below 1 µs ({@code 999ns}), two decimals in µs below 1 ms ({@code 1.00µs}) and in
   * ms below 1 s ({@code 50.50ms}), three decimals in seconds from there ({@code 1.500s}), with
   * {@link Locale#ROOT}. {@code null} is {@link #NONE}.
   */
  public static String duration(Long nanos) {
    if (nanos == null) return NONE;
    long ns = nanos;
    if (ns < 1_000L) return ns + "ns";
    if (ns < 1_000_000L) return String.format(Locale.ROOT, "%.2fµs", ns / 1_000.0);
    if (ns < 1_000_000_000L) return String.format(Locale.ROOT, "%.2fms", ns / 1_000_000.0);
    return String.format(Locale.ROOT, "%.3fs", ns / 1_000_000_000.0);
  }

  /**
   * {@code part} of {@code whole} as a percentage with one decimal and {@link Locale#ROOT}, as the
   * report writes it: {@code 33.3%}. {@link #NONE} when {@code whole} is not positive, which the
   * analyzer never writes.
   */
  public static String percent(int part, int whole) {
    if (whole <= 0) return NONE;
    return String.format(Locale.ROOT, "%.1f%%", 100.0 * part / whole);
  }

  private static PluginPercentiles durations(PluginPercentiles p) {
    return p == null ? NO_DURATIONS : p;
  }

  private static String text(String s) {
    return s == null ? "" : s;
  }
}
