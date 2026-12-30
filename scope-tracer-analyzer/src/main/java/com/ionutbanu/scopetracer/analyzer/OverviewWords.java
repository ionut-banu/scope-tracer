package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;

import com.ionutbanu.scopetracer.analyzer.CancelFacts.Cause;
import com.ionutbanu.scopetracer.analyzer.KindSummary.Share;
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
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The words for a recording with many runs: a headline and a lede, and for each kind of run its
 * flags, a summary line, what sets its time, whether cancelling worked, and one sentence for each
 * {@link Finding}. Every number is one of {@link RecordingSummary}, {@link KindSummary}, {@link
 * Finding} or {@link CancelFacts}, so the limits are theirs.
 *
 * <p>A run can be in several findings, so no two counts are ever added.
 *
 * <p>Everything returned is escaped HTML, with kinds in {@code <b class="kind">}, tasks in {@code
 * <b class="task">} and scopes in {@code <b class="scope">}. The findings and kinds passed in are
 * those of the summary.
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
   * What the tasks of one task key are called in every sentence about their kind.
   *
   * @param name their one name, or their call site where they have several or none.
   * @param full the same uncut, with the package of a call site.
   * @param site the call site, {@code null} when the key is not made from one.
   */
  private record ForkPoint(String name, String full, String site) {}

  private static final String UNNAMED = "(unnamed)";

  /** The smallest number of runs a share is given for as a percentage. */
  private static final int PERCENT_FROM = 20;

  private static final int MAX_CLAUSES = 4;
  private static final int MAX_NAME = 60;
  private static final int MAX_STUCK = 3;
  private static final int MAX_TIMES = 4;

  private final RecordingSummary summary;
  private final SlowCancel.Context context;
  private final Map<String, KindSummary> kinds = new HashMap<>();

  /** By the root's {@code scopeId}, as findings name them. */
  private final Map<Long, Run> runs = new HashMap<>();

  /** Task labels as HTML by kind key then task key, filled when a kind is first asked for. */
  private final Map<String, Map<String, String>> labels = new HashMap<>();

  OverviewWords(RecordingSummary summary, SlowCancel.Context context) {
    this.summary = summary;
    this.context = context;
    for (var kind : summary.kinds()) {
      kinds.put(kind.key(), kind);
      for (var run : kind.runs()) runs.put(run.root().scopeId(), run);
    }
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

  // ── a kind ─────────────────────────────────────────────────────────────────

  /** The flags of {@code kind} in the index table; never empty. */
  List<Flag> standsOut(KindSummary kind) {
    var ignored = new HashSet<Long>();
    var late = new HashSet<Long>();
    var hidden = new HashSet<Long>();
    for (var finding : summary.findings().get(kind.key())) {
      switch (finding) {
        case Finding.IgnoredCancel f -> ignored.addAll(f.runs());
        case Finding.HitDeadline f -> late.addAll(f.runs());
        case Finding.HiddenFailure f -> hidden.addAll(f.runs());
        // The verdicts count the runs of the first two
        case Finding.FailedSameWay f -> {}
        case Finding.Unfinished f -> {}
        case Finding.Slowest f -> {}
        case Finding.FailedButAnswered f -> {}
      }
    }
    var flags = new ArrayList<Flag>();
    flag(flags, "f-fail", kind, RunVerdict.FAILED);
    flag(flags, "f-fail", kind, RunVerdict.FAILED_THROW_UNKNOWN);
    flag(flags, "f-warn", ignored.size(), "ignored a cancel");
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
            : "; 95% took at most " + duration(d.p95()) + ", the slowest ")
        + duration(d.max())
        + "."
        + (d.n() == n ? "" : " These times are of the " + runs(d.n()) + " with a recorded end.");
  }

  /** {@code 392 succeeded, 5 failed}, most runs first. */
  private static String counts(Map<RunVerdict, Integer> verdicts) {
    // Both maps passed in are in the order of the enum, which a stable sort keeps on a tie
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

  // ── what sets the time ─────────────────────────────────────────────────────

  String whatSetsTheTime(KindSummary kind) {
    var sentences = new ArrayList<String>();
    var shares = kind.setterShares();
    var roots =
        kind.runs().stream()
            .filter(r -> RunFacts.setter(r, r.root()).isPresent())
            .map(Run::root)
            .toList();
    if (shares.isEmpty()) {
      sentences.add("No run's time can be put down to one task.");
    } else if (roots.stream()
        .anyMatch(r -> anySuccessful(r) && r.tasks().size() > 1 && r.cancelTime() == null)) {
      // The setter is then only the last to finish
      sentences.add(
          "The recording holds no cancel event, so it does not say which answer join() took.");
    } else {
      sentences.add(setters(kind, roots));
      var deepest = kind.deepestSetterShares();
      if (!deepest.get(0).taskKey().equals(shares.get(0).taskKey())) {
        sentences.add(
            "Followed down through the nested scopes, it was "
                + ranked(kind, deepest, share -> task(kind.key(), share.taskKey()), ""));
      }
    }
    if (roots.size() < kind.runs().size()) sentences.add(otherRuns(kind, roots.size()));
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

  private static String otherRuns(KindSummary kind, int withSetter) {
    int n = kind.runs().size() - withSetter;
    var causes = new EnumMap<>(kind.endedBy());
    causes.remove(EndedBy.SETTER);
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
    String which = withSetter > 0 ? "other " : n == 1 ? "one " : "";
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
    var stuck =
        summary.findings().get(kind.key()).stream()
            .filter(Finding.IgnoredCancel.class::isInstance)
            .map(Finding.IgnoredCancel.class::cast)
            .toList();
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

  private Stream<Run> runsOf(Finding finding) {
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

  private static String number(int n) {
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
    return labels.computeIfAbsent(kind, k -> labelsOf(kinds.get(k))).get(taskKey);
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

  private static Map<String, String> labelsOf(KindSummary kind) {
    var points = forkPoints(kind);
    var shown = new LinkedHashMap<String, String>();
    points.forEach((key, point) -> shown.put(key, cut(RunWords.shortened(point.name()))));
    tellApart(shown, (key, label) -> cut(points.get(key).name()));
    tellApart(
        shown,
        (key, label) -> {
          var point = points.get(key);
          boolean said = point.site() == null || point.site().equals(point.name());
          return said ? label : label + " (" + point.site() + ")";
        });
    var seen = new HashMap<String, Integer>();
    tellApart(shown, (key, label) -> label + " (" + seen.merge(label, 1, Integer::sum) + ")");
    shown.replaceAll((key, label) -> bold("task", label, points.get(key).full()));
    return shown;
  }

  /** Replaces every label that several task keys share by {@code longer} of the key and it. */
  private static void tellApart(Map<String, String> shown, BinaryOperator<String> longer) {
    var total = new HashMap<String, Integer>();
    for (var label : shown.values()) total.merge(label, 1, Integer::sum);
    shown.replaceAll((key, label) -> total.get(label) == 1 ? label : longer.apply(key, label));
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
