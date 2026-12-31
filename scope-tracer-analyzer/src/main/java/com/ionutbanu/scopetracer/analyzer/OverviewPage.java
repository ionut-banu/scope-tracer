package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;

import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * The page of a recording with many runs: what its kinds of run are, how long they take and what
 * went differently, and behind that the article of each run it holds, as {@link RunPage} writes it.
 *
 * <p>The words and numbers are those of {@link OverviewWords}, the drawings {@link ShapeDiagram}'s
 * and {@link DurationHistogram}'s, and {@link RunSelection} says which runs are held. A run that is
 * not held is counted everywhere and linked to nowhere.
 *
 * <p>The address says whether the overview or a run is shown, in the stylesheet, so the page works
 * without its script, {@link ReportScript#OVERVIEW_SCRIPT}. That adds what is written {@code
 * hidden} here: the search, and going from run to run of the list a run was opened from. The list
 * is a bar or the element with {@code data-list}, its name above an open run, and {@code
 * data-more}, how many of its runs are not held.
 */
final class OverviewPage {

  /** With more kinds than this, those without a problem are closed but for their summary. */
  private static final int MAX_OPEN_KINDS = 30;

  /** The runs of a finding after these are in a closed block. */
  private static final int SHOWN = 14;

  /** How many runs that are not held one list names. */
  private static final int MAX_NOT_HELD = 100;

  private final StringBuilder sb = new StringBuilder();
  private final TraceModel model;
  private final List<Run> runs;
  private final Duration slowCancel;
  private final RecordingSummary summary;
  private final OverviewWords words;

  /** Whether the recording has more scopes than the limit. */
  private final boolean condensed;

  private final int maxScopes;
  private final RunSelection selection;
  private boolean hasRepeatedScopes;

  private OverviewPage(TraceModel model, List<Run> runs, Duration slowCancel, int maxScopes) {
    this.model = model;
    this.runs = runs;
    this.slowCancel = slowCancel;
    this.maxScopes = maxScopes;
    int scopes = model.scopes().size();
    condensed = scopes > maxScopes;
    summary = RecordingSummary.of(model, slowCancel);
    words = new OverviewWords(summary, new SlowCancel.Context(model.recordingEnd(), slowCancel));
    selection = RunSelection.of(summary, scopes, maxScopes);
  }

  /**
   * The whole page, and how many of the runs it holds.
   *
   * @param runs {@link Run#of} {@code model}, at least one.
   * @param slowCancel as in {@link HtmlRenderer#render(TraceModel, Duration)}.
   * @param maxScopes as in {@link HtmlRenderer#render(TraceModel, Duration, int)}.
   */
  static HtmlRenderer.Report render(
      TraceModel model, List<Run> runs, Duration slowCancel, int maxScopes) {
    if (runs.isEmpty()) throw new IllegalArgumentException("no runs");
    var page = new OverviewPage(model, runs, slowCancel, maxScopes);
    page.write();
    // A file cannot hold half of a surrogate pair, which a name can
    return new HtmlRenderer.Report(
        SvgText.clean(page.sb.toString()), runs.size(), page.selection.held().size());
  }

  private void write() {
    sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"UTF-8\"/>\n")
        // Before every script and style, so that it is in force for the whole page (#277)
        .append(ReportScript.cspMeta(ReportScript.OVERVIEW_SCRIPT))
        .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
    ReportStyles.appendOverview(sb);
    // Where nothing can hide them: a marker or a pattern in a hidden element does not draw
    sb.append("</style>\n</head>\n<body>\n")
        .append(CauseDiagram.DEFS)
        .append(RunTimeline.DEFS)
        .append("<main>\n");
    overview();
    openRun();
    var articles = new RunPage(sb, model, runs, slowCancel);
    runs.stream().filter(selection::holds).forEach(articles::article);
    sb.append("</main>\n");
    if (!condensed) {
      sb.append("<script type=\"application/json\" id=\"trace-data\">")
          .append(HtmlRenderer.embeddedJson(model, slowCancel))
          .append("</script>\n");
    }
    sb.append("<script>").append(ReportScript.OVERVIEW_SCRIPT);
    sb.append("</script>\n</body>\n</html>\n");
  }

  private void overview() {
    sb.append("<div id=\"overview\">\n<h1>").append(words.headline()).append("</h1>\n");
    paragraph("lede", words.lede());
    ReportSummary.renderRecordingNotice(sb, model.missingEvents());
    ReportSummary.renderNoRunNotice(sb, model, runs);
    if (selection.leavesOut()) {
      sb.append("<div class=\"notice\" id=\"condensed-notice\">\n<p>")
          .append(words.condensed(model.scopes().size(), maxScopes, selection.held().size()))
          .append("</p>\n</div>\n");
    }
    sb.append("<div class=\"find\" hidden><label for=\"find\">")
        .append(OverviewWords.FIND)
        .append("</label>\n<input type=\"search\" id=\"find\" autocomplete=\"off\">\n")
        .append("<p role=\"status\" data-none=\"")
        .append(OverviewWords.NOT_FOUND)
        .append("\"></p>\n</div>\n");
    table();
    int number = 1;
    for (var kind : summary.kinds()) section(number++, kind);
    if (!condensed) {
      sb.append("<button type=\"button\" id=\"export-json\" hidden>")
          .append(OverviewWords.EXPORT)
          .append("</button>\n");
    }
    sb.append("</div>\n");
  }

  private void paragraph(String css, String html) {
    sb.append("<p class=\"").append(css).append("\">").append(html).append("</p>\n");
  }

  private void heading(String text) {
    sb.append("<h3>").append(text).append("</h3>\n");
  }

  private void table() {
    sb.append("<div class=\"kinds-scroll\">\n<table class=\"kinds\">\n<thead>\n<tr>");
    for (var column : OverviewWords.COLUMNS) {
      sb.append("<th scope=\"col\">").append(column).append("</th>");
    }
    sb.append("</tr>\n</thead>\n<tbody>\n");
    int number = 1;
    for (var kind : summary.kinds()) {
      sb.append("<tr><th scope=\"row\"><a href=\"#kind-")
          .append(number++)
          .append("\">")
          .append(OverviewWords.kindName(kind))
          .append("</a></th>");
      number(OverviewWords.number(kind.runs().size()));
      number(OverviewWords.usual(kind.duration()));
      number(OverviewWords.most(kind.duration()));
      var flags =
          words.standsOut(kind).stream()
              .map(f -> "<span class=\"" + f.css() + "\">" + f.text() + "</span>")
              .toList();
      sb.append("<td>").append(String.join(", ", flags)).append("</td></tr>\n");
    }
    sb.append("</tbody>\n</table>\n</div>\n");
  }

  private void number(String text) {
    sb.append("<td class=\"num\">").append(text).append("</td>");
  }

  // ── a kind ─────────────────────────────────────────────────────────────────

  private void section(int number, KindSummary kind) {
    var findings = summary.findings().get(kind.key());
    boolean closed =
        summary.kinds().size() > MAX_OPEN_KINDS
            && findings.stream().noneMatch(RecordingSummary::isProblem);
    sb.append("<section class=\"kind-section\" id=\"kind-")
        .append(number)
        .append("\" data-name=\"")
        .append(escape(kind.key()))
        .append("\" data-lists=\"")
        .append(escape(OverviewWords.listsOf(kind)))
        .append("\">\n<h2>")
        .append(OverviewWords.kindName(kind))
        .append("</h2>\n");
    paragraph("about", words.summary(kind));
    if (closed) details("calm", OverviewWords.REST_OF_KIND);
    DurationHistogram.render(sb, kind, words, run -> selection.holds(run) ? run.number() : 0);
    sb.append("<div class=\"shape\">\n");
    ShapeDiagram.render(sb, kind, words);
    sb.append("<div class=\"answers\">\n");
    heading(OverviewWords.SETS_THE_TIME);
    sb.append("<p>").append(words.whatSetsTheTime(kind)).append("</p>\n");
    heading(OverviewWords.CANCELLING);
    sb.append("<p>").append(words.didCancellingWork(kind)).append("</p>\n</div>\n</div>\n");
    if (!findings.isEmpty()) {
      heading(OverviewWords.WENT_DIFFERENTLY);
      sb.append("<ul class=\"findings\" role=\"list\">\n");
      findings.forEach(this::finding);
      sb.append("</ul>\n");
    }
    allRuns(kind);
    exactNumbers(kind);
    if (closed) sb.append("</details>\n");
    sb.append("</section>\n");
  }

  private void details(String css, String summary) {
    sb.append("<details class=\"").append(css).append("\"><summary>");
    sb.append(summary).append("</summary>\n");
  }

  private void finding(Finding finding) {
    var ofFinding = words.runsOf(finding).toList();
    sb.append("<li class=\"finding ").append(OverviewWords.css(finding)).append('"');
    listAttributes(words.listName(finding), ofFinding);
    sb.append(">\n<p>").append(words.finding(finding)).append("</p>\n");
    var named = named(ofFinding);
    int shown = Math.min(SHOWN, named.size());
    list(named.subList(0, shown), OverviewWords::run, 0);
    if (shown < named.size()) {
      details("more", OverviewWords.more(ofFinding.size() - shown));
      var rest = named.subList(shown, named.size());
      list(rest, OverviewWords::run, ofFinding.size() - named.size());
      sb.append("</details>\n");
    }
    sb.append("</li>\n");
  }

  private void allRuns(KindSummary kind) {
    sb.append("<details class=\"all-runs\"");
    listAttributes(OverviewWords.LIST_OF_ALL, kind.runs());
    sb.append("><summary>").append(OverviewWords.ALL_RUNS).append("</summary>\n");
    var named = named(kind.runs());
    list(named, OverviewWords::runAndVerdict, kind.runs().size() - named.size());
    sb.append("</details>\n");
  }

  private void listAttributes(String name, List<Run> ofList) {
    int held = (int) ofList.stream().filter(selection::holds).count();
    sb.append(" data-list=\"")
        .append(escape(name))
        .append("\" data-more=\"")
        .append(ofList.size() - held)
        .append('"');
  }

  /** Every held run of {@code ofList}, and the first {@link #MAX_NOT_HELD} of the others. */
  private List<Run> named(List<Run> ofList) {
    var named = new ArrayList<Run>();
    int notHeld = 0;
    for (var run : ofList) {
      if (selection.holds(run) || notHeld++ < MAX_NOT_HELD) named.add(run);
    }
    return named;
  }

  /**
   * The role is for Safari, which does not call a list without markers one.
   *
   * @param notNamed how many runs are not in {@code named} although they are in its list.
   */
  private void list(List<Run> named, Function<Run, String> text, int notNamed) {
    sb.append("<ul class=\"runs\" role=\"list\">\n");
    for (var run : named) {
      boolean held = selection.holds(run);
      sb.append(held ? "<li><a href=\"#run-" + run.number() + "\"" : "<li><span")
          .append(" title=\"")
          .append(escape(OverviewWords.runName(run)))
          .append("\">")
          .append(text.apply(run))
          .append(held ? "</a></li>\n" : "</span></li>\n");
    }
    if (notNamed > 0) {
      sb.append("<li>").append(OverviewWords.notNamed(notNamed)).append("</li>\n");
    }
    sb.append("</ul>\n");
  }

  private void exactNumbers(KindSummary kind) {
    var scopes = kind.runs().stream().flatMap(run -> run.scopes().stream()).toList();
    var groups = RepeatedScopeStats.of(new TraceModel(scopes));
    if (groups.isEmpty()) return;
    details("exact", OverviewWords.EXACT_NUMBERS);
    sb.append(hasRepeatedScopes ? "<section>\n" : "<section id=\"repeated-scopes\">\n");
    hasRepeatedScopes = true;
    RepeatedScopesSection.renderGroups(sb, groups);
    sb.append("</section>\n</details>\n");
  }

  // ── a run ──────────────────────────────────────────────────────────────────

  /** What is above an open run; without the script only the way back. */
  private void openRun() {
    sb.append("<div class=\"open-run\" role=\"navigation\" aria-label=\"")
        .append(OverviewWords.RUNS)
        .append("\">\n<a href=\"#overview\">")
        .append(OverviewWords.backToAll(runs.size()))
        .append("</a>\n<span class=\"list\"></span>\n")
        .append("<span class=\"place\" aria-live=\"polite\" aria-atomic=\"true\" hidden>")
        .append(OverviewWords.POSITION)
        .append("</span>\n<button type=\"button\" hidden>")
        .append(OverviewWords.PREVIOUS)
        .append("</button>\n<button type=\"button\" hidden>")
        .append(OverviewWords.NEXT)
        .append("</button>\n</div>\n");
  }
}
