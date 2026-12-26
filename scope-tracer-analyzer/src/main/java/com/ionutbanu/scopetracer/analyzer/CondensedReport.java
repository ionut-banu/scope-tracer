package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * What the report shows of a recording with more scopes than the limit (#117): a notice, a summary
 * of everything, and the root scopes worth reading, drawn with the ordinary per-scope rendering.
 *
 * <p>Shown: first the root scopes that failed, were cancelled or did not finish, at most {@link
 * #PROBLEMS} of them (failed first, then cancelled, then unfinished, each in open order); a root
 * counts when it, or a scope nested anywhere under it, has that outcome. Then the {@link #SLOWEST}
 * closed root scopes with the longest lifetime that are not among those, so up to {@code PROBLEMS +
 * SLOWEST} roots are drawn and a failed root that is also among the longest-lived is drawn once. A
 * shown root scope brings its nested scopes with it. Everything else is counted in the summary and
 * not drawn; the notice says how many.
 *
 * <p>Nothing here changes a report at or below the limit: {@link ClassicReport} calls this class
 * only when the model has more scopes than the limit.
 */
final class CondensedReport {

  /** How many of the longest-lived root scopes are shown. */
  static final int SLOWEST = 100;

  /** The most failed, cancelled and unfinished root scopes shown. */
  static final int PROBLEMS = 200;

  private CondensedReport() {}

  /**
   * The root scopes that are drawn, in the order they are drawn, and the numbers the notice needs.
   *
   * @param problems failed, cancelled and unfinished root scopes shown, worst first
   * @param slowest the other shown root scopes, longest first
   * @param problemTotal how many root scopes have a failed, cancelled or unfinished outcome
   * @param shownScopes scopes drawn, nested ones included
   */
  record Selection(
      List<ScopeRecord> problems, List<ScopeRecord> slowest, int problemTotal, int shownScopes) {

    /** The shown root scopes in drawing order. */
    List<ScopeRecord> shown() {
      var all = new ArrayList<>(problems);
      all.addAll(slowest);
      return all;
    }
  }

  static Selection select(List<ScopeRecord> roots, Map<Long, List<ScopeRecord>> children) {
    var ranked = new ArrayList<ScopeRecord>();
    var rank = new java.util.IdentityHashMap<ScopeRecord, Integer>();
    for (var root : roots) {
      int worst = worstRank(root, children);
      if (worst > 0) {
        ranked.add(root);
        rank.put(root, worst);
      }
    }
    // Failed (3) before cancelled (2) before unfinished (1); the sort is stable, so open order
    // holds inside each.
    ranked.sort(Comparator.comparingInt((ScopeRecord s) -> -rank.get(s)));
    var problems = ranked.size() > PROBLEMS ? ranked.subList(0, PROBLEMS) : ranked;

    var shownIds = new java.util.IdentityHashMap<ScopeRecord, Boolean>();
    for (var p : problems) shownIds.put(p, true);
    var slowest =
        roots.stream()
            .filter(s -> s.closeTime() != null && !shownIds.containsKey(s))
            .sorted(Comparator.comparing(CondensedReport::lifetime).reversed())
            .limit(SLOWEST)
            .toList();

    int shownScopes = 0;
    for (var s : problems) shownScopes += subtreeSize(s, children);
    for (var s : slowest) shownScopes += subtreeSize(s, children);
    return new Selection(List.copyOf(problems), slowest, ranked.size(), shownScopes);
  }

  private static Duration lifetime(ScopeRecord s) {
    return Duration.between(s.openTime(), s.closeTime());
  }

  /** 3 when {@code scope} or one under it failed, 2 cancelled, 1 not finished, 0 none of these. */
  private static int worstRank(ScopeRecord scope, Map<Long, List<ScopeRecord>> children) {
    int worst =
        switch (HtmlRenderer.scopeOutcome(scope)) {
          case "failed" -> 3;
          case "cancelled" -> 2;
          case "incomplete" -> 1;
          default -> 0;
        };
    for (var child : children.getOrDefault(scope.scopeId(), List.of())) {
      worst = Math.max(worst, worstRank(child, children));
    }
    return worst;
  }

  private static int subtreeSize(ScopeRecord scope, Map<Long, List<ScopeRecord>> children) {
    int n = 1;
    for (var child : children.getOrDefault(scope.scopeId(), List.of())) {
      n += subtreeSize(child, children);
    }
    return n;
  }

  /**
   * The notice and the summary, written before the filter bar: why the report is condensed, what it
   * shows, how much it leaves out, and how to get everything.
   */
  static void render(
      StringBuilder sb,
      int totalScopes,
      int limit,
      List<ScopeRecord> roots,
      Map<Long, List<ScopeRecord>> children,
      Selection selection) {
    long tasks = 0;
    long success = 0;
    long failed = 0;
    long cancelled = 0;
    long incomplete = 0;
    var durations = new ArrayList<Long>();
    for (var root : roots) {
      tasks += taskCount(root, children);
      switch (HtmlRenderer.scopeOutcome(root)) {
        case "success" -> success++;
        case "failed" -> failed++;
        case "cancelled" -> cancelled++;
        default -> incomplete++;
      }
      if (root.closeTime() != null) durations.add(lifetime(root).toNanos());
    }
    durations.sort(null);
    var percentiles = RepeatedScopeStats.Percentiles.of(durations);
    int omitted = totalScopes - selection.shownScopes();

    sb.append(
            "<div id=\"condensed-notice\" style=\"border:1px solid var(--border);"
                + "background:var(--th-bg);color:var(--fg);padding:0.25rem 0.75rem;"
                + "margin-bottom:1rem;font-size:0.85rem\">\n")
        .append("<p><strong>This report is condensed.</strong> The recording holds ")
        .append(totalScopes)
        .append(" scopes, more than the limit of ")
        .append(limit)
        .append(
            ", and a report of every scope would be too large to open. It shows the summary below,")
        .append(" then ")
        .append(selection.problems().size())
        .append(" of the ")
        .append(selection.problemTotal())
        .append(" root scopes with a failed, cancelled or unfinished scope somewhere in them");
    if (selection.problems().size() < selection.problemTotal()) {
      sb.append(" (the first ").append(PROBLEMS).append(", failed first)");
    }
    sb.append(", then the ")
        .append(selection.slowest().size())
        .append(" slowest of the other closed root scopes");
    sb.append(". <strong>")
        .append(omitted)
        .append(" of the ")
        .append(totalScopes)
        .append(" scopes are not drawn.</strong></p>\n")
        .append("<p>For everything: run the analyzer on the .jfr with <code>--max-scopes=")
        .append(
            "unlimited</code> for the full report, or <code>--format=json</code> for the data. ")
        .append("The agent's report at exit uses the same limit.</p>\n")
        .append("<ul>\n<li>")
        .append(roots.size())
        .append(" root scopes, ")
        .append(totalScopes - roots.size())
        .append(" nested; ")
        .append(tasks)
        .append(" tasks</li>\n<li>root scopes by their own tasks: ")
        .append(success)
        .append(" success, ")
        .append(failed)
        .append(" failed, ")
        .append(cancelled)
        .append(" cancelled, ")
        .append(incomplete)
        .append(" incomplete</li>\n");
    if (percentiles.n() > 0) {
      sb.append("<li>root scope duration over ")
          .append(percentiles.n())
          .append(" closed: p50 ")
          .append(duration(percentiles.p50()));
      if (percentiles.p95() != null) sb.append(", p95 ").append(duration(percentiles.p95()));
      if (percentiles.p99() != null) sb.append(", p99 ").append(duration(percentiles.p99()));
      sb.append(", max ").append(duration(percentiles.max())).append("</li>\n");
    }
    sb.append("</ul>\n</div>\n");
  }

  private static long taskCount(ScopeRecord scope, Map<Long, List<ScopeRecord>> children) {
    long n = scope.tasks().size();
    for (var child : children.getOrDefault(scope.scopeId(), List.of())) {
      n += taskCount(child, children);
    }
    return n;
  }

  private static String duration(Long nanos) {
    return formatDuration(Duration.ofNanos(nanos));
  }
}
