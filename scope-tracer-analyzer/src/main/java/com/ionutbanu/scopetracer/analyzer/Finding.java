package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Something that went differently in one kind of run ({@link KindSummary}). The limits of {@link
 * JoinThrow} and {@link RunFacts} apply to every finding. In a recording made before {@code
 * ScopeClosed} said what {@code join()} did (#399), a {@code TracedScope} that timed out is never
 * in {@link HitDeadline}, and its run can be in a {@link FailedSameWay} that names a task which
 * failed before the deadline.
 *
 * <p>In every finding about a task, {@code label} is made by {@link RepeatedScopeStats#label} from
 * the tasks the finding is about, and {@code callSite} is the one the task key is made from, {@code
 * null} when the key is not.
 *
 * <pre>{@code
 * var context = SlowCancel.Context.of(model);
 * for (var kind : KindSummary.of(Run.of(model), context)) {
 *   for (var finding : Finding.of(kind, context)) {
 *     System.out.println(finding);
 *   }
 * }
 * }</pre>
 */
sealed interface Finding {

  /** The kind's key. */
  String kind();

  /**
   * The root {@code scopeId}s of the runs, each once, in the order of {@link KindSummary#runs()}
   * unless the record says otherwise.
   */
  List<Long> runs();

  /**
   * Runs that failed with one root cause. All the parts of the cause are {@code null} for the runs
   * whose cause cannot be named, which says nothing about whether they failed alike.
   *
   * @param message the exception message all the runs have; where their messages differ, which they
   *     do only in their digits, with every run of ASCII digits replaced by {@code …}.
   */
  record FailedSameWay(
      String kind,
      List<Long> runs,
      String taskKey,
      String label,
      CallSite callSite,
      String exceptionType,
      String message)
      implements Finding {}

  /**
   * Runs in which tasks of one key kept running after a cancel.
   *
   * @param after one entry per occurrence, so it can be longer than {@code runs}.
   */
  record IgnoredCancel(
      String kind,
      List<Long> runs,
      String taskKey,
      String label,
      CallSite callSite,
      List<After> after)
      implements Finding {

    /**
     * The time a task ran after the cancel, a lower bound when {@code stillRunning}.
     *
     * @param time the time after the cancel.
     * @param stillRunning whether the task had not completed when the recording ended.
     */
    record After(Duration time, boolean stillRunning) {}
  }

  /**
   * Runs in which a scope reached its deadline.
   *
   * @param timeout the timeout of those scopes, {@code null} unless all have the same known one.
   * @param stillRunningTaskKey the key with the most tasks still running at the deadline; this and
   *     the next two are {@code null} when no task was, or the recording does not say when the
   *     deadline passed ({@code TracedScope}).
   * @param stillRunningCount how many tasks of that key were.
   */
  record HitDeadline(
      String kind,
      List<Long> runs,
      Duration timeout,
      String stillRunningTaskKey,
      String stillRunningLabel,
      CallSite stillRunningCallSite,
      int stillRunningCount)
      implements Finding {}

  /** Runs in which a task of one key failed and its scope's {@code join()} did not throw. */
  record HiddenFailure(
      String kind, List<Long> runs, String taskKey, String label, CallSite callSite)
      implements Finding {}

  /** Runs whose root scope did not finish. */
  record Unfinished(String kind, List<Long> runs) implements Finding {}

  /**
   * The runs longer than the 95th percentile.
   *
   * @param runs slowest first.
   * @param over the 95th percentile.
   * @param taskKey the key most often last in {@link RunFacts#setterChain} of those runs; this,
   *     {@code label} and {@code callSite} are {@code null} when none has a setter.
   * @param count in how many of those runs it is.
   */
  record Slowest(
      String kind,
      List<Long> runs,
      Duration over,
      String taskKey,
      String label,
      CallSite callSite,
      int count)
      implements Finding {}

  /** Runs that got their answer although a task of the root failed. */
  record FailedButAnswered(String kind, List<Long> runs) implements Finding {}

  /** The smallest number of closed runs for which {@link Slowest} is given. */
  int SLOWEST_FROM = 20;

  /** The findings of {@code kind}, in the order of the records above. */
  static List<Finding> of(KindSummary kind, SlowCancel.Context context) {
    var causes = new LinkedHashMap<Cause, Tally>();
    var unnamed = new ArrayList<Long>();
    var ignored = new LinkedHashMap<String, Tally>();
    var late = new ArrayList<Long>();
    var lateScopes = new ArrayList<ScopeRecord>();
    var hidden = new LinkedHashMap<String, Tally>();
    var unfinished = new ArrayList<Long>();
    var answered = new ArrayList<Long>();
    for (var run : kind.runs()) {
      var root = run.root();
      long id = root.scopeId();
      var verdict = RunVerdict.of(run, root);
      if (verdict == RunVerdict.FAILED || verdict == RunVerdict.FAILED_THROW_UNKNOWN) {
        var cause = RunFacts.rootCause(run);
        if (cause.isEmpty()) {
          unnamed.add(id);
        } else {
          var task = cause.get().task();
          causes.computeIfAbsent(Cause.of(task), k -> new Tally()).add(id, task);
        }
      }
      if (verdict == RunVerdict.UNFINISHED) unfinished.add(id);
      for (var stuck : RunFacts.stuck(run, context)) {
        var tally =
            ignored.computeIfAbsent(RepeatedScopeStats.taskKey(stuck.task()), k -> new Tally());
        tally.add(id, stuck.task());
        tally.after.add(new IgnoredCancel.After(stuck.after(), stuck.stillRunning()));
      }
      boolean hitDeadline = false;
      for (var scope : run.scopes()) {
        var scopeVerdict = scope == root ? verdict : RunVerdict.of(run, scope);
        if (scopeVerdict == RunVerdict.TIMED_OUT) {
          hitDeadline = true;
          lateScopes.add(scope);
        }
        if (scopeVerdict == RunVerdict.FAILED_WITHOUT_THROWING) {
          for (var task : scope.tasks()) {
            if (!JoinThrow.counts(scope, task)) continue;
            hidden
                .computeIfAbsent(RepeatedScopeStats.taskKey(task), k -> new Tally())
                .add(id, task);
          }
        }
      }
      if (hitDeadline) late.add(id);
      if (RunVerdict.answered(root)
          && root.tasks().stream()
              .anyMatch(t -> JoinThrow.counts(root, t) && !RunFacts.afterCancel(root, t))) {
        answered.add(id);
      }
    }

    var key = kind.key();
    var found = new ArrayList<Finding>();
    for (var e : byRuns(causes)) {
      var cause = e.getKey();
      var tally = e.getValue();
      found.add(
          new FailedSameWay(
              key,
              List.copyOf(tally.runs),
              cause.taskKey(),
              tally.label(),
              tally.callSite(),
              cause.exceptionType(),
              tally.message(cause)));
    }
    if (!unnamed.isEmpty()) {
      found.add(new FailedSameWay(key, List.copyOf(unnamed), null, null, null, null, null));
    }
    for (var e : byRuns(ignored)) {
      var tally = e.getValue();
      found.add(
          new IgnoredCancel(
              key,
              List.copyOf(tally.runs),
              e.getKey(),
              tally.label(),
              tally.callSite(),
              List.copyOf(tally.after)));
    }
    if (!late.isEmpty()) found.add(hitDeadline(key, late, lateScopes));
    for (var e : byRuns(hidden)) {
      var tally = e.getValue();
      found.add(
          new HiddenFailure(
              key, List.copyOf(tally.runs), e.getKey(), tally.label(), tally.callSite()));
    }
    if (!unfinished.isEmpty()) found.add(new Unfinished(key, List.copyOf(unfinished)));
    if (kind.duration().n() >= SLOWEST_FROM) slowest(kind, found);
    if (!answered.isEmpty()) found.add(new FailedButAnswered(key, List.copyOf(answered)));
    return List.copyOf(found);
  }

  /** The entries with more runs first, else in the order they first appeared (a stable sort). */
  private static <K> List<Map.Entry<K, Tally>> byRuns(Map<K, Tally> tallies) {
    return tallies.entrySet().stream()
        .sorted(
            Comparator.comparingInt((Map.Entry<K, Tally> e) -> e.getValue().runs.size()).reversed())
        .toList();
  }

  /** The entry with the most tasks, the first of them on a tie; {@code null} when there is none. */
  private static Map.Entry<String, Tally> mostTasks(Map<String, Tally> tallies) {
    Map.Entry<String, Tally> most = null;
    for (var e : tallies.entrySet()) {
      if (most == null || e.getValue().tasks.size() > most.getValue().tasks.size()) most = e;
    }
    return most;
  }

  private static HitDeadline hitDeadline(String kind, List<Long> runs, List<ScopeRecord> scopes) {
    var timeout = scopes.get(0).timeout();
    var running = new LinkedHashMap<String, Tally>();
    for (var scope : scopes) {
      if (!Objects.equals(timeout, scope.timeout())) timeout = null;
      var cancel = scope.cancelTime();
      if (cancel == null) continue;
      for (var task : scope.tasks()) {
        // A timed-out scope is finished: only a task that never started has no completion
        if (task.forkTime().isAfter(cancel)
            || scope.neverStarted(task)
            || task.completionTime().isBefore(cancel)) {
          continue;
        }
        // The runs of these tallies are not read
        running.computeIfAbsent(RepeatedScopeStats.taskKey(task), k -> new Tally()).tasks.add(task);
      }
    }
    var most = mostTasks(running);
    if (most == null) {
      return new HitDeadline(kind, List.copyOf(runs), timeout, null, null, null, 0);
    }
    var tally = most.getValue();
    return new HitDeadline(
        kind,
        List.copyOf(runs),
        timeout,
        most.getKey(),
        tally.label(),
        tally.callSite(),
        tally.tasks.size());
  }

  private static void slowest(KindSummary kind, List<Finding> found) {
    record Timed(Run run, long nanos) {}
    var closed = new ArrayList<Timed>();
    for (var run : kind.runs()) {
      run.duration().ifPresent(d -> closed.add(new Timed(run, d.toNanos())));
    }
    long over =
        RepeatedScopeStats.nearestRank(closed.stream().map(Timed::nanos).sorted().toList(), 95);
    var slow =
        closed.stream()
            .filter(t -> t.nanos() > over)
            .sorted(Comparator.comparingLong(Timed::nanos).reversed())
            .toList();
    if (slow.isEmpty()) return;

    var runs = new ArrayList<Long>();
    var setters = new LinkedHashMap<String, Tally>();
    for (var t : slow) {
      long id = t.run().root().scopeId();
      runs.add(id);
      var chain = RunFacts.setterChain(t.run());
      if (chain.isEmpty()) continue;
      var task = chain.get(chain.size() - 1).task();
      setters.computeIfAbsent(RepeatedScopeStats.taskKey(task), k -> new Tally()).add(id, task);
    }
    var most = mostTasks(setters);
    var tally = most == null ? null : most.getValue();
    found.add(
        new Slowest(
            kind.key(),
            List.copyOf(runs),
            Duration.ofNanos(over),
            most == null ? null : most.getKey(),
            tally == null ? null : tally.label(),
            tally == null ? null : tally.callSite(),
            tally == null ? 0 : tally.tasks.size()));
  }

  /** What makes two failed runs "the same way". */
  record Cause(String taskKey, String exceptionType, String message) {

    private static Cause of(TaskRecord task) {
      // A root cause is a failed task
      var failure = (TaskOutcome.Failed) task.outcome();
      var message = failure.exceptionMessage();
      return new Cause(
          RepeatedScopeStats.taskKey(task),
          failure.exceptionType(),
          message == null ? null : message.replaceAll("[0-9]+", "…"));
    }
  }

  /** The runs and tasks collected for one finding, in the order met. */
  final class Tally {
    private final List<Long> runs = new ArrayList<>();
    private final List<TaskRecord> tasks = new ArrayList<>();
    private final List<IgnoredCancel.After> after = new ArrayList<>();

    /** Adds a task; all tasks of one run must be added before those of the next. */
    private void add(long run, TaskRecord task) {
      if (runs.isEmpty() || runs.get(runs.size() - 1) != run) runs.add(run);
      tasks.add(task);
    }

    /** The one message of the failed tasks, else that of their cause, without digits. */
    private String message(Cause cause) {
      var messages =
          tasks.stream()
              .map(t -> ((TaskOutcome.Failed) t.outcome()).exceptionMessage())
              .distinct()
              .toList();
      return messages.size() == 1 ? messages.get(0) : cause.message();
    }

    private String label() {
      return RepeatedScopeStats.label(tasks);
    }

    private CallSite callSite() {
      // null exactly when the key is not made from a call site
      return tasks.get(0).callSite();
    }
  }
}
