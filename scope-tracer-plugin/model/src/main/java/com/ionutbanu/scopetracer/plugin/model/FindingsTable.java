package com.ionutbanu.scopetracer.plugin.model;

import java.util.ArrayList;
import java.util.List;

/**
 * What the "What to Look At" tab shows of one recording (#445): the analyzer's {@code kinds} as one
 * row per finding, the line of text above them and the tab's name. The words of a row are {@link
 * FindingWords}'. Nothing is computed that the analyzer did not count; the numbers of the runs, for
 * the Timeline's {@code #run-N}, are {@link RunNumbers}'.
 *
 * <p>There can be a row per run, so this is built off the EDT; it reads every scope once, however
 * many findings there are.
 *
 * <pre>{@code
 * var table = FindingsTable.of(model); // in the background
 * // on the EDT:
 * label.setText(table.line());
 * tableModel.setRows(table.rows());
 * tabs.setTitleAt(index, table.tabName());
 * }</pre>
 *
 * @param tabName {@code What to Look At (4)}, the number being the problems, left out at zero
 * @param line the line above the table; it holds no text from the recording
 * @param rows the problems, then the other findings, each in the JSON's order
 */
public record FindingsTable(String tabName, String line, List<Row> rows) {

  /** The columns, in order. */
  public static final List<String> COLUMNS = List.of("Kind of run", "What happened", "Source");

  private static final String TAB_NAME = "What to Look At";
  private static final String GO_TO_CODE = " Double-click a row to go to its code.";

  /** Before any recording was opened. */
  public static final FindingsTable NO_RECORDING =
      withoutRows("Open a recording to see what to look at.");

  /**
   * One finding.
   *
   * @param problem {@code false} for the slowest runs, and for runs in which a task failed and
   *     another answered: shown last and muted, and not counted
   * @param cells one string per column of {@link #COLUMNS}, plain text that may come from the
   *     recording, so to be shown with {@link LiteralCellRenderer}
   * @param tooltip the row's full text as HTML, with everything from the recording escaped
   * @param callSite where a double-click goes, or {@code null}
   * @param runNumbers the {@code N} of the report's {@code #run-N} for each of its runs that has
   *     one, in the finding's order
   */
  public record Row(
      boolean problem,
      List<String> cells,
      String tooltip,
      CallSite callSite,
      List<Integer> runNumbers) {}

  /** The table for {@code model}. */
  public static FindingsTable of(PluginTraceModel model) {
    if (model.kinds() == null) {
      return withoutRows("This analyzer's output does not say what to look at.");
    }
    if (model.kinds().isEmpty()) {
      return withoutRows("No scopes found in this recording.");
    }
    var words = FindingWords.of(model);
    var numbers = RunNumbers.of(model.scopes());
    var problems = new ArrayList<Row>();
    var others = new ArrayList<Row>();
    long runs = 0;
    long succeeded = 0;
    for (var kind : model.kinds()) {
      runs += kind.runs();
      succeeded += kind.verdicts().getOrDefault("succeeded", 0);
      for (var finding : kind.findings()) {
        boolean problem = isProblem(finding);
        (problem ? problems : others).add(row(kind, finding, problem, words, numbers));
      }
    }
    var rows = new ArrayList<>(problems);
    rows.addAll(others);
    return new FindingsTable(
        problems.isEmpty() ? TAB_NAME : TAB_NAME + " (" + FindingWords.count(problems.size()) + ")",
        line(problems.size(), runs, runs - succeeded) + (rows.isEmpty() ? "" : GO_TO_CODE),
        List.copyOf(rows));
  }

  /**
   * Whether "Show Run in Timeline" can be used: a row is selected, "Timeline" shows a report, and
   * at least one of the row's runs has a number.
   */
  public static boolean canOpenRun(Row selected, boolean reportShown) {
    return selected != null && reportShown && !selected.runNumbers().isEmpty();
  }

  private static FindingsTable withoutRows(String line) {
    return new FindingsTable(TAB_NAME, line, List.of());
  }

  private static boolean isProblem(PluginFinding finding) {
    return switch (finding) {
      case PluginFinding.Slowest s -> false;
      case PluginFinding.FailedButAnswered f -> false;
      case PluginFinding.FailedSameWay f -> true;
      case PluginFinding.IgnoredCancel i -> true;
      case PluginFinding.HitDeadline h -> true;
      case PluginFinding.HiddenFailure h -> true;
      case PluginFinding.Unfinished u -> true;
    };
  }

  private static Row row(
      PluginKind kind,
      PluginFinding finding,
      boolean problem,
      FindingWords words,
      RunNumbers numbers) {
    var callSite = FindingWords.callSite(finding);
    return new Row(
        problem,
        List.of(words.kind(kind), words.whatHappened(kind, finding), FindingWords.source(callSite)),
        words.tooltip(kind, finding),
        callSite,
        numbers.ofRuns(finding.runs()));
  }

  private static String line(int problems, long runs, long notSucceeded) {
    if (problems > 0) {
      return FindingWords.count(problems)
          + (problems == 1 ? " thing" : " things")
          + " to look at in "
          + FindingWords.runs(runs)
          + ".";
    }
    if (notSucceeded == 0) {
      return "Nothing went wrong in " + FindingWords.runs(runs) + ".";
    }
    return "No finding stands out, but "
        + FindingWords.count(notSucceeded)
        + " of "
        + FindingWords.runs(runs)
        + " did not succeed.";
  }
}
