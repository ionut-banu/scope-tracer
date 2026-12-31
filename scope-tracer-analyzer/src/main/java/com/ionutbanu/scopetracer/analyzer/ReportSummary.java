package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;

import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.util.List;

/**
 * The notices above the scopes, of the recording (#68) and of what is not drawn, and the summary.
 */
final class ReportSummary {

  private ReportSummary() {}

  private static final String NOTICE_STYLE =
      "style=\"border:1px solid var(--border);"
          + "background:var(--th-bg);color:var(--fg);padding:0.25rem 0.75rem;"
          + "margin-bottom:1rem;font-size:0.85rem\"";

  /**
   * Writes {@code <div id="recording-notice">} when {@code missing} has anything to say, and
   * nothing otherwise, so a report of a complete recording is unchanged. Two parts, each only when
   * its tier has something: {@code data-kind="missing"}, with one list item per non-zero count, and
   * {@code data-kind="unfinished"}; then the link to the buffer-tuning section. Styled inline with
   * the palette's custom properties only, so the shared stylesheet stays as it is.
   */
  static void renderRecordingNotice(StringBuilder sb, MissingEvents missing) {
    if (!missing.anyMissing() && !missing.anyUnfinished()) return;
    sb.append("<div id=\"recording-notice\" ").append(NOTICE_STYLE).append(">\n");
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

  /**
   * Writes {@code <div id="no-run-notice">} when scopes of {@code model} are in none of {@code
   * runs}, which draw the others, and nothing otherwise. {@link Run#of} leaves out scopes on a
   * parent loop and all but the first with one id, which only a hand-built model has.
   */
  static void renderNoRunNotice(StringBuilder sb, TraceModel model, List<Run> runs) {
    int inRuns = runs.stream().mapToInt(run -> run.scopes().size()).sum();
    int left = model.scopes().size() - inRuns;
    if (left == 0) return;
    sb.append("<div id=\"no-run-notice\" ")
        .append(NOTICE_STYLE)
        .append(">\n<p>")
        .append(OverviewWords.inNoRun(left))
        .append("</p>\n</div>\n");
  }

  static void renderSummaryStats(StringBuilder sb, List<ScopeRecord> rootScopes, long totalNs) {
    long succeeded =
        rootScopes.stream().filter(s -> "success".equals(HtmlRenderer.scopeOutcome(s))).count();
    long failed =
        rootScopes.stream().filter(s -> "failed".equals(HtmlRenderer.scopeOutcome(s))).count();
    long cancelled =
        rootScopes.stream().filter(s -> "cancelled".equals(HtmlRenderer.scopeOutcome(s))).count();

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
}
