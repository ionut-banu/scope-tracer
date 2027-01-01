package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;

import com.ionutbanu.scopetracer.analyzer.CancelFacts.Cause;
import com.ionutbanu.scopetracer.analyzer.KindSummary.ShapeScope;
import com.ionutbanu.scopetracer.analyzer.KindSummary.ShapeTask;
import com.ionutbanu.scopetracer.analyzer.KindSummary.Share;
import com.ionutbanu.scopetracer.analyzer.RepeatedScopeStats.Percentiles;
import com.ionutbanu.scopetracer.analyzer.RunFacts.EndedBy;
import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * The words for a recording with many runs: a headline and a lede, and for each kind of run its
 * flags, a summary line, what sets its time, whether cancelling worked, and one sentence for each
 * {@link Finding}; the texts of {@link ShapeDiagram} and {@link DurationHistogram}; and the
 * headings, lists and controls of {@link OverviewPage}. Every number is one of {@link
 * RecordingSummary}, {@link KindSummary}, {@link Finding} or {@link CancelFacts}, so the limits are
 * theirs.
 *
 * <p>A run can be in several findings, so no two counts are ever added.
 *
 * <p>Everything returned is escaped HTML, with kinds in {@code <b class="kind">}, tasks in {@code
 * <b class="task">} and scopes in {@code <b class="scope">}, but for the texts inside the drawings,
 * which are plain. The findings and kinds passed in are those of the summary.
 *
 * <pre>{@code
 * var words = new OverviewWords(RecordingSummary.of(model, threshold), context);
 * html.append("<h1>").append(words.headline()).append("</h1>").append(words.lede());
 * }</pre>
 */
final class OverviewWords {

  /**
   * One flag of a kind in the index table.
   *
   * @param css the class that colours it.
   * @param text escaped.
   */
  record Flag(String css, String text) {}

  /**
   * One line of a box, unescaped.
   *
   * @param css the class that colours it, and the box too for some.
   */
  record Line(String css, String text) {}

  /**
   * What a fork point is called in its kind, unescaped.
   *
   * @param name cut at {@link #MAX_NAME}.
   * @param suffix what tells it from another of that name, or nothing.
   * @param full the name uncut.
   */
  record Label(String name, String suffix, String full) {

    String text() {
      return name + suffix;
    }

    private Label and(String more) {
      return new Label(name, suffix + more, full);
    }
  }

  /**
   * What the tasks of one task key are called in every sentence about their kind.
   *
   * @param name their one name, or their call site where they have several or none.
   * @param full the same uncut, with the package of a call site.
   * @param site the call site, {@code null} when the key is not made from one.
   */
  private record ForkPoint(String name, String full, String site) {}

  /** The word at the arrow from a box to a scope. */
  static final String OPENS = "opens";

  /** Under the last bar of a cut axis. */
  static final String LONGER = "longer";

  static final String SHAPE_TOO_LARGE =
      "This shape is too large to draw: it has more than 40 fork points or more than 40 scopes.";

  // The headings and controls of the page
  static final List<String> COLUMNS =
      List.of("Kind of run", "Runs", "Usually", "95% took at most", "What stands out");
  static final String SETS_THE_TIME = "What sets the time?";
  static final String CANCELLING = "Did cancelling work?";
  static final String WENT_DIFFERENTLY = "Runs that went differently";
  static final String ALL_RUNS = "All runs";

  /** After {@link #listsOf}. */
  static final String LIST_OF_ALL = "all runs";

  static final String EXACT_NUMBERS = "Exact numbers";

  /** What is closed of a kind with no problem, where there are many kinds. */
  static final String REST_OF_KIND = "Times, shape and runs";

  static final String FIND = "Find a kind or run";
  static final String NOT_FOUND = "No kind or run has that name.";
  static final String EXPORT = "Export JSON";

  /** What the bar above an open run is called. */
  static final String RUNS = "Runs";

  static final String PREVIOUS = "Previous run";
  static final String NEXT = "Next run";

  /**
   * The place of a run in its list. The script writes the numbers, and shows the last part when the
   * page does not hold some runs of the list.
   */
  static final String POSITION =
      "Run <b></b> of <b></b><span hidden>, <b></b> more not in this page</span>";

  private static final String NONE = "—";
  private static final String UNNAMED = "(unnamed)";
  private static final String IGNORED_A_CANCEL = "ignored a cancel";
  private static final String AWAIT_ALL_SUCCESSFUL = "Joiner.awaitAllSuccessfulOrThrow";
  private static final String ALL_SUCCESSFUL = "Joiner.allSuccessfulOrThrow";

  /** The smallest number of runs a share is given for as a percentage. */
  private static final int PERCENT_FROM = 20;

  private static final int MAX_CLAUSES = 4;
  private static final int MAX_NAME = 60;
  private static final int MAX_STUCK = 3;
  private static final int MAX_TIMES = 4;
  private static final int MAX_FACTS = 2;

  private final RecordingSummary summary;
  private final SlowCancel.Context context;
  private final Map<String, KindSummary> kinds = new HashMap<>();

  /** By the root's {@code scopeId}, as findings name them. */
  private final Map<Long, Run> runs = new HashMap<>();

  /** Task labels by kind key then task key, filled when a kind is first asked for. */
  private final Map<String, Map<String, Label>> labels = new HashMap<>();

  /** Whether some scope does not say which answer it took. */
  private final boolean answersUnknown;

  OverviewWords(RecordingSummary summary, SlowCancel.Context context) {
    this.summary = summary;
    this.context = context;
    for (var kind : summary.kinds()) {
      kinds.put(kind.key(), kind);
      for (var run : kind.runs()) runs.put(run.root().scopeId(), run);
    }
    answersUnknown =
        runs.values().stream()
            .anyMatch(run -> run.scopes().stream().anyMatch(HtmlRenderer::answerUnknown));
  }

  // ── the recording ──────────────────────────────────────────────────────────

  String headline() {
    if (runs.isEmpty()) return "";
    String text = runs(runs.size()) + " of " + count(summary.kinds().size(), "kind");
    var roots = runs.values().stream().map(Run::root).toList();
    if (roots.stream().anyMatch(r -> r.closeTime() == null)) return text;
    Instant first = roots.stream().map(ScopeRecord::openTime).min(Instant::compareTo).orElseThrow();
    Instant last = roots.stream().map(ScopeRecord::closeTime).max(Instant::compareTo).orElseThrow();
    return text + " over " + duration(Duration.between(first, last));
  }

  /** At most {@link #MAX_CLAUSES} problems, one kind at a time so that none hides the others. */
  String lede() {
    if (runs.isEmpty()) return "";
    var byKind =
        summary.findings().values().stream()
            .map(found -> found.stream().map(this::clause).flatMap(Optional::stream).toList())
            .toList();
    int total = byKind.stream().mapToInt(List::size).sum();
    if (total == 0) return noProblem();
    var clauses = new ArrayList<String>();
    for (int i = 0; clauses.size() < Math.min(total, MAX_CLAUSES); i++) {
      for (var ofKind : byKind) {
        if (i < ofKind.size() && clauses.size() < MAX_CLAUSES) clauses.add(ofKind.get(i));
      }
    }
    int more = total - clauses.size();
    return "Worth a look: "
        + String.join("; ", clauses)
        + "."
        + (more == 0
            ? ""
            : " " + count(more, "more finding") + (more == 1 ? " is" : " are") + " listed below.");
  }

  private String noProblem() {
    var verdicts = new EnumMap<RunVerdict, Integer>(RunVerdict.class);
    for (var kind : summary.kinds()) {
      kind.verdicts().forEach((verdict, n) -> verdicts.merge(verdict, n, Integer::sum));
    }
    verdicts.remove(RunVerdict.SUCCEEDED);
    if (!verdicts.isEmpty()) {
      return "No finding stands out, but not every run succeeded: " + counts(verdicts) + ".";
    }
    return runs.size() == 1 ? "The one run succeeded." : "Every run succeeded.";
  }

  /** What the lede says of a finding; empty for one that is no problem. */
  private Optional<String> clause(Finding finding) {
    int n = finding.runs().size();
    String kind = kind(finding.kind());
    String kindRuns = number(n) + " " + kind + (n == 1 ? " run" : " runs");
    return switch (finding) {
      case Finding.FailedSameWay f ->
          Optional.of(
              kindRuns
                  + (throwUnknown(f) ? " had a task fail" : " failed")
                  + (f.taskKey() == null ? "" : " at " + task(f.kind(), f.taskKey())));
      case Finding.IgnoredCancel f ->
          Optional.of(
              task(f.kind(), f.taskKey())
                  + " in "
                  + kind
                  + " kept running after a cancel in "
                  + runs(n));
      case Finding.HitDeadline f -> Optional.of(kindRuns + " hit a deadline");
      case Finding.HiddenFailure f ->
          Optional.of(
              task(f.kind(), f.taskKey())
                  + " in "
                  + kind
                  + " failed in "
                  + runs(n)
                  + " without join() throwing");
      case Finding.Unfinished f ->
          Optional.of(kindRuns + (n == 1 ? " is" : " are") + " not shown finishing");
      case Finding.Slowest f -> Optional.empty();
      case Finding.FailedButAnswered f -> Optional.empty();
    };
  }

  /**
   * Why the page does not hold every run.
   *
   * @param held how many it holds.
   */
  String condensed(int scopes, int limit, int held) {
    String all = number(runs.size());
    return "<strong>This report is condensed.</strong> The recording has "
        + number(scopes)
        + " scopes, more than the limit of "
        + number(limit)
        + ", so this page holds "
        + number(held)
        + " of its "
        + all
        + " runs: up to "
        + RunSelection.PROBLEMS
        + " of those that failed, ignored a cancel, hit a deadline, hid a failure or were not shown"
        + " finishing, then up to "
        + RunSelection.SLOWEST
        + " others, the slowest of each kind. The counts and times on this page are of all "
        + all
        + " runs. Run the analyzer on the .jfr with <code>--max-scopes=unlimited</code> for every"
        + " run, or with <code>--format=json</code> for the data.";
  }

  /** Of scopes that belong to no run, on a page that draws the runs. */
  static String inNoRun(int scopes) {
    return number(scopes)
        + (scopes == 1
            ? " scope is in no run and is not drawn."
            : " scopes are in no run and are not drawn.");
  }

  // ── a kind ─────────────────────────────────────────────────────────────────

  static String kindName(KindSummary kind) {
    return kind(kind.key());
  }

  /** The median in the index table. */
  static String usual(Percentiles took) {
    if (took.n() == 0) return NONE;
    return (took.n() == 1 ? "took " : "") + duration(took.p50());
  }

  /** The 95th percentile in the index table. */
  static String most(Percentiles took) {
    return took.n() < CancelFacts.P95_FROM ? NONE : duration(took.p95());
  }

  /** The flags of {@code kind} in the index table; never empty. */
  List<Flag> standsOut(KindSummary kind) {
    var late = new HashSet<Long>();
    var hidden = new HashSet<Long>();
    for (var finding : summary.findings().get(kind.key())) {
      switch (finding) {
        case Finding.HitDeadline f -> late.addAll(f.runs());
        case Finding.HiddenFailure f -> hidden.addAll(f.runs());
        // ignoredCancel has the runs of the first, the verdicts those of the next two
        case Finding.IgnoredCancel f -> {}
        case Finding.FailedSameWay f -> {}
        case Finding.Unfinished f -> {}
        case Finding.Slowest f -> {}
        case Finding.FailedButAnswered f -> {}
      }
    }
    var flags = new ArrayList<Flag>();
    flag(flags, "f-fail", kind, RunVerdict.FAILED);
    flag(flags, "f-fail", kind, RunVerdict.FAILED_THROW_UNKNOWN);
    flag(flags, "f-warn", ignoredCancel(kind).size(), IGNORED_A_CANCEL);
    flag(flags, "f-cancel", late.size(), "hit a deadline");
    flag(flags, "f-cancel", hidden.size(), ended(RunVerdict.FAILED_WITHOUT_THROWING));
    flag(flags, "f-cancel", kind, RunVerdict.UNFINISHED);
    flag(flags, "f-cancel", kind, RunVerdict.CANCELLED);
    flag(flags, "f-cancel", kind, RunVerdict.CANCELLED_CAUSE_UNKNOWN);
    return flags.isEmpty() ? List.of(new Flag("f-ok", "nothing unusual")) : List.copyOf(flags);
  }

  private static void flag(List<Flag> flags, String css, KindSummary kind, RunVerdict verdict) {
    flag(flags, css, kind.verdicts().getOrDefault(verdict, 0), ended(verdict));
  }

  private static void flag(List<Flag> flags, String css, int n, String text) {
    if (n > 0) flags.add(new Flag(css, number(n) + " " + text));
  }

  /** The root {@code scopeId}s of the runs in which a task kept running after a cancel. */
  Set<Long> ignoredCancel(KindSummary kind) {
    var runs = new HashSet<Long>();
    for (var finding : ignoredCancels(kind)) runs.addAll(finding.runs());
    return runs;
  }

  private List<Finding.IgnoredCancel> ignoredCancels(KindSummary kind) {
    return summary.findings().get(kind.key()).stream()
        .filter(Finding.IgnoredCancel.class::isInstance)
        .map(Finding.IgnoredCancel.class::cast)
        .toList();
  }

  /** How the runs of {@code kind} ended and how long they took. */
  String summary(KindSummary kind) {
    int n = kind.runs().size();
    var verdicts = kind.verdicts();
    String how =
        verdicts.size() == 1
            ? (n == 1 ? "" : "all ") + ended(verdicts.keySet().iterator().next())
            : counts(verdicts);
    return runs(n) + ": " + how + ". " + times(kind);
  }

  private static String times(KindSummary kind) {
    var d = kind.duration();
    int n = kind.runs().size();
    if (d.n() == 0) return "No run has a recorded end.";
    if (d.n() == 1) {
      return (n == 1 ? "It" : "The one run with a recorded end")
          + " took "
          + duration(d.max())
          + ".";
    }
    return "Usually "
        + duration(d.p50())
        + (d.n() < CancelFacts.P95_FROM
            ? "; the slowest took "
            : "; " + mostTook(d.p95()) + ", the slowest ")
        + duration(d.max())
        + "."
        + (d.n() == n ? "" : " These times are of the " + runs(d.n()) + " with a recorded end.");
  }

  /** {@code 392 succeeded, 5 failed}, most runs first. */
  private static String counts(Map<RunVerdict, Integer> verdicts) {
    // The maps passed in are in the order of the enum, which a stable sort keeps on a tie
    return String.join(
        ", ",
        verdicts.entrySet().stream()
            .sorted(Map.Entry.<RunVerdict, Integer>comparingByValue().reversed())
            .map(e -> number(e.getValue()) + " " + ended(e.getKey()))
            .toList());
  }

  /** {@link RunWords#verdict} as it reads after a number of runs. */
  private static String ended(RunVerdict verdict) {
    String word = RunWords.verdict(verdict);
    return switch (verdict) {
      case SUCCEEDED, FAILED, TIMED_OUT, CANCELLED, UNFINISHED -> word;
      case FAILED_WITHOUT_THROWING, CANCELLED_CAUSE_UNKNOWN -> "with " + word;
      case FAILED_THROW_UNKNOWN -> "with a " + word;
    };
  }

  // ── how long the runs took ─────────────────────────────────────────────────

  /**
   * What the drawing of the times of a kind is called.
   *
   * @param took of its runs with a recorded end, of which there are two or more.
   */
  static String timesName(String key, Percentiles took) {
    return "How long "
        + runs(took.n())
        + " of "
        + (key.isBlank() ? UNNAMED : cut(key))
        + " took: "
        + usually(took.p50())
        + (took.p95() == null ? "" : ", " + mostTook(took.p95()))
        + ", the slowest "
        + duration(took.max())
        + ".";
  }

  static String usually(long p50Nanos) {
    return "usually " + duration(p50Nanos);
  }

  static String mostTook(long p95Nanos) {
    return "95% took at most " + duration(p95Nanos);
  }

  /**
   * What a bar says of its runs. The page's script calls the list of them what is between the noun
   * and the first colon or comma, and takes the number at the start for how many there are.
   *
   * @param verdicts of the runs, in the order of the enum.
   * @param ignored how many of them ignored a cancel.
   */
  static String bar(long fromNanos, long toNanos, Map<RunVerdict, Integer> verdicts, int ignored) {
    return took(fromNanos, verdicts)
        + " and under "
        + ReportFormat.formatAxisLabel(toNanos)
        + outcomes(verdicts, ignored);
  }

  /** {@link #bar} for the last bar of a cut axis, which has no upper edge. */
  static String lastBar(
      long fromNanos, long slowestNanos, Map<RunVerdict, Integer> verdicts, int ignored) {
    return took(fromNanos, verdicts)
        + ", the slowest "
        + duration(slowestNanos)
        + outcomes(verdicts, ignored);
  }

  private static String took(long fromNanos, Map<RunVerdict, Integer> verdicts) {
    int n = verdicts.values().stream().mapToInt(Integer::intValue).sum();
    return runs(n) + " took " + ReportFormat.formatAxisLabel(fromNanos) + " or more";
  }

  private static String outcomes(Map<RunVerdict, Integer> verdicts, int ignored) {
    return ": "
        + counts(verdicts)
        + (ignored == 0 ? "" : "; " + number(ignored) + " " + IGNORED_A_CANCEL)
        + ".";
  }

  /**
   * What a bar of {@code runs} runs opens.
   *
   * @param held whether the page holds any of them.
   * @param slowest whether it holds the slowest.
   */
  static String opens(int runs, boolean held, boolean slowest) {
    if (!held) return runs == 1 ? "It is not in this page." : "None of them is in this page.";
    return slowest ? "Opens the slowest." : "Opens the slowest that is in this page.";
  }

  /** What a part of a bar stands for. */
  static String outcome(DurationHistogram.Outcome outcome) {
    return switch (outcome) {
      case IGNORED_CANCEL -> IGNORED_A_CANCEL;
      case NOT_SUCCEEDED -> "did not succeed";
      case SUCCEEDED -> ended(RunVerdict.SUCCEEDED);
    };
  }

  // ── the lists of runs ──────────────────────────────────────────────────────

  /** A run in a list. */
  static String run(Run run) {
    return "#"
        + run.number()
        + ", "
        + run.duration().map(OverviewWords::duration).orElse("no recorded end");
  }

  /** {@link #run}, with how it ended unless it succeeded. */
  static String runAndVerdict(Run run) {
    var verdict = RunVerdict.of(run, run.root());
    return run(run) + (verdict == RunVerdict.SUCCEEDED ? "" : ", " + RunWords.verdict(verdict));
  }

  /** The whole name of {@code run}, unescaped. */
  static String runName(Run run) {
    String name = run.root().name();
    return name == null || name.isBlank() ? UNNAMED : name;
  }

  static String more(int runs) {
    return number(runs) + " more";
  }

  /** The end of a list that does not name {@code runs} of its runs. */
  static String notNamed(int runs) {
    return "and " + more(runs) + ", not in this page";
  }

  static String backToAll(int runs) {
    return "‹ " + (runs == 1 ? "Overview" : "All " + runs(runs));
  }

  /** What every list of runs of {@code kind} starts with above an open run, unescaped. */
  static String listsOf(KindSummary kind) {
    return (kind.key().isBlank() ? UNNAMED : cut(kind.key())) + ": ";
  }

  /** What the runs of {@code finding} are called after {@link #listsOf}, unescaped. */
  String listName(Finding finding) {
    return switch (finding) {
      case Finding.FailedSameWay f ->
          f.taskKey() == null ? "failed" : "failed at " + label(f.kind(), f.taskKey());
      case Finding.IgnoredCancel f -> label(f.kind(), f.taskKey()) + " kept running after a cancel";
      case Finding.HitDeadline f -> "hit a deadline";
      case Finding.HiddenFailure f ->
          label(f.kind(), f.taskKey()) + " failed without join() throwing";
      case Finding.Unfinished f -> "not shown finishing";
      case Finding.Slowest f -> "the slowest runs";
      case Finding.FailedButAnswered f -> "a task failed and another answered";
    };
  }

  private String label(String kind, String taskKey) {
    return labels(kinds.get(kind)).get(taskKey).text();
  }

  /** The class that colours {@code finding}, as its flag in the index table. */
  static String css(Finding finding) {
    return switch (finding) {
      case Finding.FailedSameWay f -> "f-fail";
      case Finding.IgnoredCancel f -> "f-warn";
      case Finding.HitDeadline f -> "f-cancel";
      case Finding.HiddenFailure f -> "f-cancel";
      case Finding.Unfinished f -> "f-cancel";
      case Finding.Slowest f -> "f-ok";
      case Finding.FailedButAnswered f -> "f-ok";
    };
  }

  // ── what sets the time ─────────────────────────────────────────────────────

  String whatSetsTheTime(KindSummary kind) {
    var sentences = new ArrayList<String>();
    var shares = kind.setterShares();
    var roots =
        kind.runs().stream()
            .filter(r -> RunFacts.setter(r, r.root()).isPresent())
            .map(Run::root)
            .toList();
    int unknown =
        (int) kind.runs().stream().filter(r -> HtmlRenderer.answerUnknown(r.root())).count();
    if (unknown > 0) {
      sentences.add(
          "The recording holds no cancel event, so it does not say which answer join() took.");
    } else if (shares.isEmpty()) {
      sentences.add("No run's time can be put down to one task.");
    } else {
      sentences.add(setters(kind, roots));
      var deepest = kind.deepestSetterShares();
      if (!deepest.get(0).taskKey().equals(shares.get(0).taskKey())) {
        sentences.add(
            "Followed down through the nested scopes, it was "
                + ranked(kind, deepest, share -> task(kind.key(), share.taskKey()), ""));
      }
    }
    if (roots.size() + unknown < kind.runs().size()) {
      sentences.add(otherRuns(kind, roots.size(), unknown));
    }
    return String.join(" ", sentences);
  }

  private static boolean anySuccessful(ScopeRecord scope) {
    return JoinThrow.ANY_SUCCESSFUL.equals(scope.joiner());
  }

  /**
   * @param roots those that have a setter.
   */
  private String setters(KindSummary kind, List<ScopeRecord> roots) {
    Function<Share, String> name =
        share -> task(kind.key(), share.taskKey()) + opens(kind, share.taskKey());
    var shares = kind.setterShares();
    if (roots.stream().allMatch(r -> anySuccessful(r) && r.cancelTime() != null)) {
      return ranked(kind, shares, name, " answered first");
    }
    if (roots.stream().allMatch(r -> r.cancelTime() == null)) {
      return ranked(kind, shares, name, " finished last");
    }
    return "join() stopped waiting when " + ranked(kind, shares, name, " succeeded");
  }

  /** {@code A finished last in 70% of the runs, B in 30%.} */
  private static String ranked(
      KindSummary kind, List<Share> shares, Function<Share, String> name, String verb) {
    var first = shares.get(0);
    int of = first.of();
    String which = of == kind.runs().size() ? "" : " where one task set the time";
    String text = name.apply(first) + verb + " in " + share(first.count(), of) + which;
    if (shares.size() == 1) return text + ".";
    var second = shares.get(1);
    return text
        + ", "
        + name.apply(second)
        + " in "
        + (of < PERCENT_FROM ? number(second.count()) : percent(second.count(), of))
        + ".";
  }

  /** The scopes every task of a fork point in the root opened, or nothing. */
  private static String opens(KindSummary kind, String taskKey) {
    return kind.shape().tasks().stream()
        .filter(t -> t.taskKey().equals(taskKey))
        .filter(t -> !t.children().isEmpty())
        .filter(t -> t.children().stream().allMatch(c -> c.instances() == t.runs()))
        .findFirst()
        .map(t -> t.children().stream().map(c -> scope(c.key())).toList())
        .map(scopes -> " (which opens " + RunWords.and(scopes) + ")")
        .orElse("");
  }

  /**
   * @param unknown the runs that name no task because the answer taken is not recorded; the
   *     sentence before has said so.
   */
  private static String otherRuns(KindSummary kind, int withSetter, int unknown) {
    int n = kind.runs().size() - withSetter - unknown;
    var causes = new EnumMap<>(kind.endedBy());
    causes.remove(EndedBy.SETTER);
    causes.computeIfPresent(
        EndedBy.UNATTRIBUTED, (k, v) -> v.intValue() == unknown ? null : v - unknown);
    String parts;
    if (causes.size() == 1) {
      parts = (n == 1 ? "it " : "each ") + part(causes.keySet().iterator().next(), 1);
    } else {
      parts =
          String.join(
              ", ",
              causes.entrySet().stream()
                  .map(e -> number(e.getValue()) + " " + part(e.getKey(), e.getValue()))
                  .toList());
    }
    String which = withSetter + unknown > 0 ? "other " : n == 1 ? "one " : "";
    return "The " + which + (n == 1 ? "run names" : runs(n) + " name") + " no task: " + parts + ".";
  }

  private static String part(EndedBy endedBy, int runs) {
    return switch (endedBy) {
      case SETTER -> throw new IllegalArgumentException("a run with a setter names a task");
      case DEADLINE -> "reached a deadline";
      case FAILURE -> "had a failed task or a join() that threw";
      case OWNER -> runs == 1 ? "was ended by its owner" : "were ended by their owner";
      case UNATTRIBUTED -> "ended without the recording saying by which task";
      case UNFINISHED -> (runs == 1 ? "is" : "are") + " not shown finishing";
    };
  }

  // ── did cancelling work ────────────────────────────────────────────────────

  String didCancellingWork(KindSummary kind) {
    var facts = CancelFacts.of(kind, context);
    if (facts.cancelledRuns() == 0 && facts.unrecordedRuns() == 0) {
      return "No cancel was recorded in any run.";
    }
    var sentences = new ArrayList<String>();
    if (facts.cancelledRuns() > 0) recordedCancels(kind, facts, sentences);
    if (facts.unrecordedRuns() > 0) {
      sentences.add(
          "In "
              + runs(facts.unrecordedRuns())
              + " something was cancelled with no cancel event, so the recording does not say how"
              + " long tasks ran on.");
    }
    return String.join(" ", sentences);
  }

  private void recordedCancels(KindSummary kind, CancelFacts facts, List<String> out) {
    var stuck = ignoredCancels(kind);
    if (!stuck.isEmpty()) out.add("Not always.");
    String in = outOf(facts.cancelledRuns(), kind.runs().size());
    if (facts.onPurpose()) {
      out.add(
          capital(in)
              + " cancelled whatever was still running once one task answered; that is what"
              + " anySuccessfulOrThrow does.");
    } else if (facts.by().size() == 1) {
      out.add(
          "A cancel was recorded in "
              + in
              + ", "
              + cause(facts.by().keySet().iterator().next())
              + ".");
    } else {
      out.add(
          "A cancel was recorded in "
              + in
              + ": "
              + String.join(
                  ", ",
                  facts.by().entrySet().stream()
                      .map(e -> cause(e.getKey()) + " in " + number(e.getValue()))
                      .toList())
              + ". A run can have more than one.");
    }
    if (!stuck.isEmpty()) out.add(keptRunning(stuck));
    ended(facts, !stuck.isEmpty(), out);
    if (facts.unknownEnd() > 0) {
      out.add(
          "The recording does not show when "
              + count(facts.unknownEnd(), "task")
              + " still running at a cancel ended.");
    }
  }

  private String keptRunning(List<Finding.IgnoredCancel> stuck) {
    long inRuns = stuck.stream().flatMap(f -> f.runs().stream()).distinct().count();
    var after = stuck.stream().flatMap(f -> f.after().stream()).toList();
    var longest =
        after.stream()
            .map(Finding.IgnoredCancel.After::time)
            .max(Duration::compareTo)
            .orElseThrow();
    return "In "
        + runs((int) inRuns)
        + ", "
        + atMost(MAX_STUCK, stuck.stream().map(f -> task(f.kind(), f.taskKey())).toList())
        + " kept running after the cancel, "
        + (after.stream().anyMatch(Finding.IgnoredCancel.After::stillRunning)
            ? "the longest for at least "
            : "for up to ")
        + duration(longest)
        + ".";
  }

  private static void ended(CancelFacts facts, boolean stuck, List<String> out) {
    String apart = "Apart from those that kept running and any waiting on them, ";
    if (facts.ended() == 0) {
      if (!stuck && facts.unknownEnd() == 0) out.add("No task was still running at a cancel.");
    } else if (facts.ended() == 1) {
      String max = duration(facts.max());
      out.add(
          stuck
              ? apart + "one task was still running at a cancel and ended " + max + " after it."
              : "The one task still running at a cancel ended " + max + " after it.");
    } else {
      String lead = (stuck ? apart + "tasks" : "Tasks") + " still running at a cancel";
      out.add(
          facts.p95() == null
              ? lead
                  + " ("
                  + number(facts.ended())
                  + " of them) ended within "
                  + duration(facts.max())
                  + "."
              : lead
                  + " ended within "
                  + duration(facts.p95())
                  + " in 95% of cases, "
                  + duration(facts.max())
                  + " at worst.");
    }
  }

  private static String cause(Cause cause) {
    return switch (cause) {
      case JOINER -> "by the joiner";
      case TIMEOUT -> "at a deadline";
      case OWNER_INTERRUPTED -> "because an owner was interrupted";
      case CLOSE -> "by close() before join()";
      case OTHER -> "for a reason this version does not know";
    };
  }

  // ── the shape ──────────────────────────────────────────────────────────────

  /** What the drawing of {@code kind} is called. */
  static String shapeName(KindSummary kind) {
    return "Shape of the runs of " + scopeName(kind.shape());
  }

  static String scopeName(ShapeScope scope) {
    return scope.key().isBlank() ? UNNAMED : scope.key();
  }

  /** The lines of a scope of {@code kind} under its name and its joiner. */
  static List<String> scopeLines(KindSummary kind, ShapeScope scope) {
    var lines = new ArrayList<String>();
    lines.add(time(scope.instances(), scope.p50Nanos(), "no end recorded"));
    if (scope == kind.shape() && scope.threw() > 0) lines.add(joinThrew(scope));
    int runs = kind.runs().size();
    if (scope.instances() > scope.inRuns()) {
      lines.add(number(scope.instances()) + " times " + inRuns(scope.inRuns(), runs));
    } else if (scope.inRuns() < runs) {
      lines.add(inRuns(scope.inRuns(), runs));
    }
    return lines;
  }

  static String joinThrew(ShapeScope scope) {
    return "join() threw " + rate(scope.threw(), scope.instances());
  }

  /** The lines of the box of {@code task}, a fork point of {@code scope}, under its label. */
  List<Line> boxLines(KindSummary kind, ShapeScope scope, ShapeTask task) {
    var lines = new ArrayList<Line>();
    lines.add(new Line("about", time(task.runs(), task.p50Nanos(), "no success recorded")));
    int runs = kind.runs().size();
    if (task.runs() > task.inRuns()) {
      lines.add(new Line("about", count(task.runs(), "task") + " " + inRuns(task.inRuns(), runs)));
    } else if (task.inRuns() < runs) {
      lines.add(new Line("about", inRuns(task.inRuns(), runs)));
    } else if (inSomeScopes(scope, task, runs)) {
      lines.add(
          new Line(
              "about", "in " + number(task.runs()) + " of " + count(scope.instances(), "scope")));
    }

    var facts = new ArrayList<Line>();
    if (task.failed() > 0) {
      facts.add(new Line("failed", "fails " + rate(task.failed(), task.runs())));
    }
    if (task.stuck() > 0) {
      String times = task.stuck() == 1 ? "once" : number(task.stuck()) + " times";
      facts.add(new Line("ignored", "ignored a cancel " + times));
    }
    // A setter of fewer than a fifth of the scopes is not worth a line
    if (task.setterCount() > 0
        && 5L * task.setterCount() >= task.setterEligible()
        && !(answersUnknown && JoinThrow.ANY_SUCCESSFUL.equals(scope.joiner()))) {
      String rate = rate(task.setterCount(), task.setterEligible());
      facts.add(new Line("critical", setsTheTime(scope.joiner()) + " " + rate));
    }
    if (task.cancelled() > 0) {
      facts.add(new Line("cancelled", "cancelled " + rate(task.cancelled(), task.runs())));
    }
    lines.addAll(facts.subList(0, Math.min(MAX_FACTS, facts.size())));
    return lines;
  }

  /** Whether every run has {@code task} once, and still not every instance of {@code scope}. */
  private static boolean inSomeScopes(ShapeScope scope, ShapeTask task, int runs) {
    return task.runs() == runs && task.inRuns() == runs && task.runs() < scope.instances();
  }

  private static String setsTheTime(String joiner) {
    return switch (joiner) {
      case JoinThrow.ANY_SUCCESSFUL -> "answers first";
      case AWAIT_ALL_SUCCESSFUL, ALL_SUCCESSFUL -> "finishes last";
      case null, default -> "ends the wait";
    };
  }

  /** The median of {@code n} times, or {@code none} when there is none. */
  private static String time(int n, Long p50Nanos, String none) {
    return p50Nanos == null ? none : (n == 1 ? "took " : "usually ") + duration(p50Nanos);
  }

  private static String inRuns(int n, int of) {
    return "in " + (n == of ? "" : number(n) + " of ") + runs(of);
  }

  private static String rate(int n, int of) {
    if (of == 1) return "once";
    return of < PERCENT_FROM ? number(n) + " of " + number(of) + " times" : "in " + percent(n, of);
  }

  /** The caption of a shape that is drawn, so not a deep one. */
  static String caption(KindSummary kind) {
    String name = SvgText.clean(kind(kind.key()));
    String which;
    if (kind.runs().size() == 1) {
      which = "The shape of the one run of " + name + ".";
    } else if (inEveryRun(kind.shape(), kind.runs().size())) {
      which = "Every run of " + name + " has this shape.";
    } else {
      which =
          "Not every run of "
              + name
              + " has all of this: what is not in every run says how many it is in.";
    }
    return which
        + " Each box is one fork point in the code. Its time is the median of the tasks that"
        + " succeeded.";
  }

  private static boolean inEveryRun(ShapeScope scope, int runs) {
    return scope.inRuns() == runs
        && scope.tasks().stream()
            .allMatch(
                t ->
                    t.inRuns() == runs
                        && !inSomeScopes(scope, t, runs)
                        && t.children().stream().allMatch(c -> inEveryRun(c, runs)));
  }

  // ── findings ───────────────────────────────────────────────────────────────

  String finding(Finding finding) {
    int n = finding.runs().size();
    return switch (finding) {
      case Finding.FailedSameWay f -> f.taskKey() == null ? failedUnnamed(f) : failedSameWay(f);
      case Finding.IgnoredCancel f ->
          task(f.kind(), f.taskKey())
              + " kept running after the cancel in "
              + runs(n)
              + ", for "
              + longestFirst(f.after())
              + ". A scope does not close before its tasks end.";
      case Finding.HitDeadline f -> hitDeadline(f);
      case Finding.HiddenFailure f ->
          task(f.kind(), f.taskKey())
              + " failed in "
              + runs(n)
              + " and join() did not throw, so the code has to check the subtask to see it.";
      case Finding.Unfinished f ->
          runs(n)
              + (n == 1 ? " is" : " are")
              + " not shown finishing: the recording has no end for the root scope or for one of its"
              + " tasks.";
      case Finding.Slowest f -> slowest(f);
      case Finding.FailedButAnswered f ->
          runs(n)
              + " had a task fail and another answer, so "
              + (n == 1 ? "it" : "they")
              + " still succeeded. That is what anySuccessfulOrThrow is for.";
    };
  }

  private String failedSameWay(Finding.FailedSameWay f) {
    int n = f.runs().size();
    return runs(n)
        + (throwUnknown(f) ? " had a task fail" : " failed")
        + (n == 1 ? ": " : " the same way: ")
        + task(f.kind(), f.taskKey())
        + nestedIn(f)
        + " threw "
        + RunWords.thrown(f.exceptionType(), f.message())
        + ".";
  }

  /** The nested scope the cause is in, when its name is the same in every run. */
  private String nestedIn(Finding.FailedSameWay f) {
    var scopes =
        runsOf(f)
            .map(
                run ->
                    RunFacts.rootCause(run)
                        .map(RunFacts.ScopeTask::scope)
                        .filter(scope -> scope != run.root())
                        .map(scope -> RepeatedScopeStats.scopeKey(scope, Map.of()))
                        .orElse(""))
            .distinct()
            .toList();
    return scopes.size() > 1 || scopes.get(0).isBlank() ? "" : " in " + scope(scopes.get(0));
  }

  private String failedUnnamed(Finding.FailedSameWay f) {
    int n = f.runs().size();
    if (runsOf(f).allMatch(r -> JoinThrow.threwItself(r.root()))) {
      var types = runsOf(f).map(r -> r.root().join().exceptionType()).distinct().toList();
      if (types.size() == 1) {
        return "join() threw "
            + (types.get(0) == null ? "" : RunWords.simpleName(types.get(0)) + " ")
            + "in "
            + runs(n)
            + ", with no failed task to blame.";
      }
    }
    if (runsOf(f).allMatch(r -> JoinThrow.threwEmpty(r.root()))) {
      return runs(n) + " forked no tasks, so join() threw.";
    }
    if (throwUnknown(f)) {
      return runs(n) + " had a task fail, with no first failure that can be named.";
    }
    return n == 1
        ? "1 run failed, and no first failure can be named."
        : runs(n)
            + " failed with no first failure that can be named, so they may not have failed alike.";
  }

  /** Whether the recording does not say of some run of {@code f} that {@code join()} threw. */
  private boolean throwUnknown(Finding.FailedSameWay f) {
    return runsOf(f).anyMatch(r -> RunVerdict.of(r, r.root()) == RunVerdict.FAILED_THROW_UNKNOWN);
  }

  Stream<Run> runsOf(Finding finding) {
    return finding.runs().stream().map(runs::get);
  }

  private static String longestFirst(List<Finding.IgnoredCancel.After> after) {
    var times =
        after.stream()
            .sorted(Comparator.comparing(Finding.IgnoredCancel.After::time).reversed())
            .map(a -> (a.stillRunning() ? "at least " : "") + duration(a.time()))
            .toList();
    int more = times.size() - MAX_TIMES;
    return atMost(MAX_TIMES, times) + (more > 0 ? more == 1 ? " time" : " times" : "");
  }

  private String hitDeadline(Finding.HitDeadline f) {
    int n = f.runs().size();
    int of = kinds.get(f.kind()).runs().size();
    boolean percent = n < of && of >= PERCENT_FROM;
    // Zero stands for any timeout that is not positive
    boolean known = f.timeout() != null && f.timeout().isPositive();
    return (percent ? runs(n) : capital(outOf(n, of)))
        + " reached "
        + (known ? "the " + duration(f.timeout()) : "a")
        + " deadline"
        + (percent ? ", " + percent(n, of) + " of the runs" : "")
        + "."
        + (f.stillRunningTaskKey() == null
            ? ""
            : " Most often still running then: "
                + task(f.kind(), f.stillRunningTaskKey())
                + " ("
                + count(f.stillRunningCount(), "task")
                + ").");
  }

  private String slowest(Finding.Slowest f) {
    int n = f.runs().size();
    String text =
        "The "
            + (n == 1 ? "slowest run" : number(n) + " slowest runs")
            + " took over "
            + duration(f.over())
            + ".";
    if (f.taskKey() == null) return text;
    String in = f.count() < n ? number(f.count()) + " of them" : n == 1 ? "it" : "all " + number(n);
    return text + " In " + in + " the time came down to " + task(f.kind(), f.taskKey()) + ".";
  }

  /** {@code a, b and c}, or past {@code max} the first {@code max} {@code and 1,200 more}. */
  private static String atMost(int max, List<String> texts) {
    if (texts.size() <= max) return RunWords.and(texts);
    var shown = new ArrayList<>(texts.subList(0, max));
    shown.add(number(texts.size() - max) + " more");
    return RunWords.and(shown);
  }

  // ── numbers ────────────────────────────────────────────────────────────────

  static String number(int n) {
    return String.format(Locale.ROOT, "%,d", n);
  }

  private static String count(int n, String noun) {
    return number(n) + " " + noun + (n == 1 ? "" : "s");
  }

  private static String runs(int n) {
    return count(n, "run");
  }

  private static String duration(long nanos) {
    return duration(Duration.ofNanos(nanos));
  }

  private static String duration(Duration d) {
    return ReportFormat.formatDuration(d);
  }

  /** Rounded half up, but never to nothing or to all when it is not. */
  private static String percent(int n, int of) {
    long rounded = (200L * n + of) / (2L * of);
    if (rounded == 0 && n > 0) return "under 1%";
    if (rounded == 100 && n < of) return "over 99%";
    return rounded + "%";
  }

  /** {@code n} of a kind's runs, as a percentage where there are enough of them. */
  private static String share(int n, int of) {
    return n < of && of >= PERCENT_FROM ? percent(n, of) + " of the runs" : outOf(n, of);
  }

  private static String outOf(int n, int of) {
    if (of == 1) return "the one run";
    return (n == of ? "all " : number(n) + " of the ") + runs(of);
  }

  private static String capital(String text) {
    return Character.toUpperCase(text.charAt(0)) + text.substring(1);
  }

  // ── names ──────────────────────────────────────────────────────────────────

  private static String kind(String key) {
    return name("kind", key);
  }

  private static String scope(String key) {
    return name("scope", key);
  }

  private static String name(String css, String key) {
    return key.isBlank() ? bold(css, UNNAMED, UNNAMED) : bold(css, cut(key), key);
  }

  private String task(String kind, String taskKey) {
    var label = labels(kinds.get(kind)).get(taskKey);
    return bold("task", label.text(), label.full());
  }

  /** The labels of the fork points of {@code kind} by task key, no two with the same text. */
  Map<String, Label> labels(KindSummary kind) {
    return labels.computeIfAbsent(kind.key(), k -> labelsOf(kind));
  }

  /**
   * {@link #labels} cut to {@code width} pixels in {@code font}, still no two the same. Only the
   * name is cut, so there has to be room for a suffix and a number after it.
   */
  Map<String, Label> labels(KindSummary kind, int width, double font) {
    return numbered(
        labels(kind),
        label -> {
          String suffix = SvgText.clean(label.suffix());
          int room = SvgText.characters(width - (int) SvgText.width(suffix, font), font);
          return new Label(SvgText.cut(SvgText.clean(label.name()), room), suffix, label.full());
        });
  }

  private static String bold(String css, String shown, String full) {
    String title = shown.equals(full) ? "" : " title=\"" + escape(full) + "\"";
    return "<b class=\"" + css + "\"" + title + ">" + escape(shown) + "</b>";
  }

  /** At most {@link #MAX_NAME} code points of {@code name}. */
  private static String cut(String name) {
    return name.codePointCount(0, name.length()) <= MAX_NAME
        ? name
        : name.substring(0, name.offsetByCodePoints(0, MAX_NAME - 1)) + "…";
  }

  private static Map<String, Label> labelsOf(KindSummary kind) {
    var points = forkPoints(kind);
    var shown = new LinkedHashMap<String, Label>();
    points.forEach(
        (key, point) ->
            shown.put(key, new Label(cut(RunWords.shortened(point.name())), "", point.full())));
    tellApart(shown, (key, label) -> new Label(cut(points.get(key).name()), "", label.full()));
    tellApart(
        shown,
        (key, label) -> {
          var point = points.get(key);
          boolean said = point.site() == null || point.site().equals(point.name());
          return said ? label : label.and(" (" + point.site() + ")");
        });
    return numbered(shown, UnaryOperator.identity());
  }

  /** {@code labels} after {@code fit}, with a number where that leaves several with one text. */
  private static Map<String, Label> numbered(Map<String, Label> labels, UnaryOperator<Label> fit) {
    var shown = new LinkedHashMap<>(labels);
    shown.replaceAll((key, label) -> fit.apply(label));
    var taken = new HashSet<String>();
    for (var label : shown.values()) taken.add(label.text());
    var seen = new HashMap<String, Integer>();
    tellApart(
        shown,
        (key, label) -> {
          Label numbered;
          do {
            int n = seen.merge(label.text(), 1, Integer::sum);
            numbered = fit.apply(labels.get(key).and(" (" + n + ")"));
          } while (!taken.add(numbered.text()));
          return numbered;
        });
    return shown;
  }

  /** Replaces every label that several task keys share by {@code longer} of the key and it. */
  private static void tellApart(Map<String, Label> shown, BiFunction<String, Label, Label> longer) {
    var total = new HashMap<String, Integer>();
    for (var label : shown.values()) total.merge(label.text(), 1, Integer::sum);
    shown.replaceAll(
        (key, label) -> total.get(label.text()) == 1 ? label : longer.apply(key, label));
  }

  /** By task key: those of the shape depth-first, then those that are in no part of it. */
  private static Map<String, ForkPoint> forkPoints(KindSummary kind) {
    var names = new LinkedHashMap<String, Set<String>>();
    // On a stack of its own, so that a deep shape cannot overflow
    var stack = new ArrayDeque<>(kind.shape().tasks());
    while (!stack.isEmpty()) {
      var task = stack.pop();
      names.putIfAbsent(task.taskKey(), new LinkedHashSet<>());
      for (var scope : task.children().reversed()) {
        for (var child : scope.tasks().reversed()) stack.push(child);
      }
    }
    var sites = new HashMap<String, CallSite>();
    for (var run : kind.runs()) {
      run.tasks()
          .forEach(
              task -> {
                var key = RepeatedScopeStats.taskKey(task);
                var ofKey = names.computeIfAbsent(key, k -> new LinkedHashSet<>());
                if (!TaskWords.unnamed(task)) ofKey.add(task.taskName());
                sites.put(key, task.callSite());
              });
    }
    var points = new LinkedHashMap<String, ForkPoint>();
    names.forEach((key, ofKey) -> points.put(key, forkPoint(ofKey, sites.get(key))));
    return points;
  }

  private static ForkPoint forkPoint(Set<String> names, CallSite callSite) {
    String site = callSite == null ? null : RepeatedScopeStats.callSiteLabel(callSite);
    if (names.size() == 1) {
      String name = names.iterator().next();
      return new ForkPoint(name, name, site);
    }
    if (site == null) return new ForkPoint(UNNAMED, UNNAMED, null);
    String type = callSite.className();
    return new ForkPoint(site, type.substring(0, type.lastIndexOf('.') + 1) + site, site);
  }
}
