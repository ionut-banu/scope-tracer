package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;

import com.ionutbanu.scopetracer.analyzer.RunStory.Step;
import com.ionutbanu.scopetracer.analyzer.RunStory.StepKind;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The page of a recording with few runs: a strip of the runs, then each run's headline, cause
 * diagram, steps, clock and exact numbers.
 *
 * <p>Nothing is decided here but which run is shown first. The words are those of {@link RunWords},
 * the drawings {@link CauseDiagram}'s and {@link RunTimeline}'s, the tables {@link
 * ClassicReport}'s, and the cancelling task is the one the {@code CANCELLED} step names.
 *
 * <p>{@link #article(Run)} gives the same article to {@link OverviewPage}.
 *
 * <p>The page is complete without its script, {@link ReportScript#RUN_SCRIPT}: every run is there,
 * one after another, and only the controls that need the script are written {@code hidden}.
 */
final class RunPage {

  /** With more runs than this a page is not one to read run by run. */
  static final int MAX_RUNS = 12;

  /** The steps after these are in a closed block. */
  private static final int MAX_STEPS = 100;

  private final StringBuilder sb;
  private final TraceModel model;
  private final List<Run> runs;
  private final Duration slowCancel;
  private final SlowCancel.Context context;

  /** The name of the scope a task opened, by the scope and the id of the task, as today. */
  private final Map<Long, Map<Long, String>> nestedNames = new HashMap<>();

  /** Writes to {@code sb}. */
  RunPage(StringBuilder sb, TraceModel model, List<Run> runs, Duration slowCancel) {
    this.sb = sb;
    this.model = model;
    this.runs = runs;
    this.slowCancel = slowCancel;
    context = new SlowCancel.Context(model.recordingEnd(), slowCancel);
    for (var scope : model.scopes()) {
      var parent = scope.parent();
      if (parent == null) continue;
      nestedNames
          .computeIfAbsent(parent.parentScopeId(), k -> new HashMap<>())
          .put(parent.taskId(), scope.name());
    }
  }

  /**
   * The whole page.
   *
   * @param runs {@link Run#of} {@code model}, 1 to {@link #MAX_RUNS} of them.
   * @param slowCancel as in {@link HtmlRenderer#render(TraceModel, Duration)}.
   */
  static String render(TraceModel model, List<Run> runs, Duration slowCancel) {
    if (runs.isEmpty() || runs.size() > MAX_RUNS) {
      throw new IllegalArgumentException("1 to " + MAX_RUNS + " runs, not " + runs.size());
    }
    var page = new RunPage(new StringBuilder(), model, runs, slowCancel);
    page.write();
    return page.sb.toString();
  }

  private void write() {
    var repeated = RepeatedScopeStats.of(model);
    head(!repeated.isEmpty());
    // Where nothing can hide them: a marker or a pattern in a hidden element does not draw
    sb.append("<body>\n").append(CauseDiagram.DEFS).append(RunTimeline.DEFS);
    sb.append("<h1>scope-tracer report</h1>\n");
    ReportSummary.renderRecordingNotice(sb, model.missingEvents());
    ReportSummary.renderNoRunNotice(sb, model, runs);

    var verdicts = runs.stream().map(run -> RunVerdict.of(run, run.root())).toList();
    var stories = runs.stream().map(run -> RunStory.of(run, context)).toList();
    var words = new RunWords[runs.size()];
    for (int i = 0; i < words.length; i++) {
      words[i] = new RunWords(runs.get(i), stories.get(i), context);
    }
    if (runs.size() > 1) {
      summary();
      strip(verdicts, words);
    }
    int first = 0;
    while (first < verdicts.size() && verdicts.get(first) == RunVerdict.SUCCEEDED) first++;
    if (first == verdicts.size()) first = 0;
    for (int i = 0; i < words.length; i++) {
      article(i + 1, i == first, runs.get(i), stories.get(i), words[i]);
    }
    if (!repeated.isEmpty()) {
      sb.append("<details class=\"repeated\"><summary>Repeated scopes</summary>\n");
      RepeatedScopesSection.render(sb, repeated);
      sb.append("</details>\n");
    }
    sb.append("<button type=\"button\" id=\"export-json\" hidden>Export JSON</button>\n")
        .append("<script type=\"application/json\" id=\"trace-data\">")
        .append(HtmlRenderer.embeddedJson(model, slowCancel))
        .append("</script>\n<script>")
        .append(ReportScript.RUN_SCRIPT)
        .append("</script>\n</body>\n</html>\n");
  }

  private void head(boolean hasRepeatedScopes) {
    sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"UTF-8\"/>\n")
        // Before every script and style, so that it is in force for the whole page (#277)
        .append(ReportScript.cspMeta(ReportScript.RUN_SCRIPT))
        .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
    ReportStyles.appendRunPage(sb, hasRepeatedScopes);
    sb.append("</style>\n</head>\n");
  }

  /** Today's line, over today's root scopes: of scopes with one id, a run has only the first. */
  private void summary() {
    var ids = new HashSet<Long>();
    for (var scope : model.scopes()) ids.add(scope.scopeId());
    var roots =
        model.scopes().stream()
            .filter(s -> s.parent() == null || !ids.contains(s.parent().parentScopeId()))
            .toList();
    var from = model.scopes().stream().map(ScopeRecord::openTime).min(Instant::compareTo).get();
    var to =
        model.scopes().stream()
            .map(s -> s.closeTime() != null ? s.closeTime() : s.openTime())
            .max(Instant::compareTo)
            .get();
    ReportSummary.renderSummaryStats(sb, roots, Math.max(Duration.between(from, to).toNanos(), 1L));
  }

  private void strip(List<RunVerdict> verdicts, RunWords[] words) {
    sb.append("<nav aria-label=\"Runs\">\n");
    for (int i = 0; i < words.length; i++) {
      var run = runs.get(i);
      String name = escape(words[i].scopeName(run.root()));
      sb.append("<a href=\"#run-")
          .append(i + 1)
          .append("\" class=\"")
          .append(outcome(verdicts.get(i)))
          .append("\"><span class=\"number\">")
          .append(i + 1)
          .append("</span> <span class=\"name\" title=\"")
          .append(name)
          .append("\">")
          .append(name)
          .append("</span> <span class=\"verdict\">")
          .append(RunWords.verdict(verdicts.get(i)))
          .append("</span>");
      run.duration()
          .filter(d -> !d.isNegative())
          .ifPresent(
              d -> sb.append(" <span class=\"took\">").append(formatDuration(d)).append("</span>"));
      sb.append("</a>\n");
    }
    sb.append("</nav>\n");
  }

  /** The class that colours a link of the strip. */
  private static String outcome(RunVerdict verdict) {
    return switch (verdict) {
      case SUCCEEDED -> "success";
      case FAILED, FAILED_WITHOUT_THROWING, FAILED_THROW_UNKNOWN -> "failed";
      case TIMED_OUT, CANCELLED, CANCELLED_CAUSE_UNKNOWN -> "cancelled";
      case UNFINISHED -> "unknown";
    };
  }

  // ── one run ────────────────────────────────────────────────────────────────

  /** Appends the article of {@code run}, which is not marked as the first to show. */
  void article(Run run) {
    var steps = RunStory.of(run, context);
    article(run.number(), false, run, steps, new RunWords(run, steps, context));
  }

  private void article(int number, boolean first, Run run, List<Step> steps, RunWords words) {
    sb.append("<article class=\"run\" id=\"run-")
        .append(number)
        .append(first ? "\" data-first>\n" : "\">\n")
        .append("<h2 class=\"headline\">")
        .append(words.headline())
        .append("</h2>\n");
    String lede = words.lede();
    if (!lede.isEmpty()) sb.append("<p class=\"lede\">").append(lede).append("</p>\n");

    var picture = new StringBuilder();
    boolean drawn = CauseDiagram.render(picture, run, steps, words, context);
    // The steps are beside the picture where all of it fits, and otherwise wrap below it. What is
    // held in view is a block inside the picture, which is as tall as the steps only when they
    // are beside it; otherwise the block has no room to move and scrolls away.
    sb.append(drawn ? "<div class=\"story beside\">\n" : "<div class=\"story\">\n")
        .append("<div class=\"picture\"><div class=\"held\">\n");
    if (drawn) player(steps.size());
    sb.append(picture).append("</div></div>\n<div>\n");
    steps(steps, words);
    sb.append("</div>\n</div>\n");

    RunTimeline.render(sb, run, steps, words, context);
    exactNumbers("scope-" + (number - 1), run, steps);
    sb.append("</article>\n");
  }

  private void player(int steps) {
    sb.append(
            """
            <div class="player" hidden>
            <button type="button">Back</button>
            <button type="button">Next</button>
            <button type="button">Show all</button>
            <span aria-live="polite">""")
        .append(steps == 1 ? "1 step" : "All " + steps + " steps")
        .append("</span>\n</div>\n");
  }

  private void steps(List<Step> steps, RunWords words) {
    int shown = Math.min(steps.size(), MAX_STEPS);
    list(steps.subList(0, shown), words, "");
    int more = steps.size() - shown;
    if (more == 0) return;
    sb.append("<details class=\"more-steps\"><summary>")
        .append(more)
        .append(more == 1 ? " more step" : " more steps")
        .append("</summary>\n");
    list(steps.subList(shown, steps.size()), words, " start=\"" + (shown + 1) + "\"");
    sb.append("</details>\n");
  }

  /** The role is for Safari, which does not call a list without markers one. */
  private void list(List<Step> steps, RunWords words, String start) {
    sb.append("<ol class=\"steps\" role=\"list\"").append(start).append(">\n");
    for (var step : steps) {
      sb.append("<li><button type=\"button\" class=\"tone-")
          .append(RunWords.tone(step).name().toLowerCase(Locale.ROOT))
          .append("\" aria-label=\"Show step ")
          .append(step.number())
          .append("\">")
          .append(step.number())
          .append("</button><span>")
          .append(words.step(step))
          .append("</span></li>\n");
    }
    sb.append("</ol>\n");
  }

  /**
   * Every scope's heading, metadata line and task table as in {@link ClassicReport}, a nested scope
   * in a block of its own inside its parent's.
   */
  private void exactNumbers(String rootId, Run run, List<Step> steps) {
    var cancelling = new HashMap<Long, Long>();
    for (var step : steps) {
      if (step.kind() == StepKind.CANCELLED) cancelling.put(step.scopeId(), step.causeTaskId());
    }
    sb.append(
        "<details class=\"exact\"><summary>Exact numbers</summary>\n<div class=\"scopes\">\n");
    int open = 0;
    for (var scope : run.scopes()) {
      int depth = run.depth(scope);
      for (; open > 0 && open >= depth; open--) sb.append("</div>\n");
      if (depth > 0) {
        sb.append("<div class=\"child-scope\">\n");
        open++;
      }
      ClassicReport.scopeHeader(sb, scope, depth == 0 ? rootId : null);
      ClassicReport.taskTable(
          sb,
          scope,
          nestedNames.getOrDefault(scope.scopeId(), Map.of()),
          context,
          cancelling.getOrDefault(scope.scopeId(), -1L));
      sb.append("</section>\n");
    }
    sb.append("</div>\n".repeat(open)).append("</div>\n</details>\n");
  }
}
