package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.NEVER_STARTED;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.cancelledBy;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.causeSuffix;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.criticalTaskId;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.failedLabel;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.neverStarted;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.scopeOutcome;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.displayThread;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * Writes what {@link RunPage}'s exact numbers say of one scope: its heading, its metadata line and
 * the table of its tasks. The rules it shares with the clock stay in {@link HtmlRenderer}.
 */
final class ScopeTables {

  private static final DateTimeFormatter TIMESTAMP_FMT =
      DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneOffset.UTC);

  private ScopeTables() {}

  /**
   * A scope's opening {@code <section>} tag, heading and metadata line. The tag is left open: the
   * caller writes {@code </section>}. {@code sectionId} is {@code null} for a nested scope, which
   * gets no anchor, {@code data-scope} or {@code data-outcome}.
   */
  static void scopeHeader(StringBuilder sb, ScopeRecord scope, String sectionId) {
    var openTime = scope.openTime();
    var closeTime = scope.closeTime() != null ? scope.closeTime() : openTime;

    // The anchor id and the data attributes are of root scopes only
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
