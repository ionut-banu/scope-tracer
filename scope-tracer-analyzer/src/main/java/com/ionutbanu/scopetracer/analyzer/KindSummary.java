package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * One kind of run: the runs whose root scopes share a group key ({@link
 * RepeatedScopeStats#scopeKey} of the root), and what they have in common.
 *
 * <p>{@link #shape} merges the scopes of all these runs. A scope goes into the node found by its
 * path from the root, one step per (task key of the opening task, group key of the scope's own
 * name). A scope whose opening task is not recorded (its {@code TaskForked} was dropped), or never
 * started, is in no node, nor is anything under it; its run still counts everywhere else. A task
 * the JDK never started ({@link ScopeRecord#neverStarted}) is counted in no field.
 *
 * <p>The limits of {@link JoinThrow} and {@link RunFacts} apply to every count taken from them.
 *
 * <p>A shape can be as deep as the runs are. {@code equals}, {@code hashCode} and {@code toString}
 * of these records recurse, so do not call them on a deep one; walk it with a loop.
 *
 * <pre>{@code
 * for (var kind : KindSummary.of(Run.of(model), SlowCancel.Context.of(model))) {
 *   System.out.println(kind.key() + ": " + kind.verdicts());
 * }
 * }</pre>
 *
 * @param key the root's group key; {@code ""} for unnamed roots.
 * @param runs the runs of this kind, in the order given.
 * @param verdicts runs by their root's verdict; only the verdicts that occur.
 * @param duration of the runs whose root closed.
 * @param shape the merged root scope.
 * @param setterShares the root's setter by task key; {@code of} is the runs whose root has one.
 * @param deepestSetterShares the same for the last task of {@link RunFacts#setterChain}.
 * @param endedBy runs by what ended their root; only the values that occur.
 */
record KindSummary(
    String key,
    List<Run> runs,
    Map<RunVerdict, Integer> verdicts,
    RepeatedScopeStats.Percentiles duration,
    ShapeScope shape,
    List<Share> setterShares,
    List<Share> deepestSetterShares,
    Map<RunFacts.EndedBy, Integer> endedBy) {

  /**
   * How often the tasks of one task key were the setter: {@code count} runs of {@code of}. Its
   * label and call site are those of the tasks counted, by the rule of {@link ShapeTask}.
   */
  record Share(String taskKey, String label, CallSite callSite, int count, int of) {}

  /**
   * The tasks of one task key forked in one {@link ShapeScope}, over all runs.
   *
   * @param label the first non-blank name among the tasks, else the call site, else {@code
   *     (unnamed)}.
   * @param callSite the call site the key is made from, {@code null} when the key is not.
   * @param runs how many tasks there are, which can exceed the number of runs.
   * @param inRuns runs that have at least one.
   * @param p50Nanos fork to completion over the tasks that succeeded; {@code null} when none did.
   * @param rootCauses runs whose root cause is one of these tasks.
   * @param failed tasks whose outcome is {@link TaskOutcome.Failed}, whatever came of it.
   * @param setterCount tasks that are the setter of their scope instance.
   * @param setterEligible tasks whose scope instance has a setter.
   * @param stuck tasks in {@link RunFacts#stuck}.
   * @param children the merged scopes these tasks opened, by median open offset from the fork.
   */
  record ShapeTask(
      String taskKey,
      String label,
      CallSite callSite,
      int runs,
      int inRuns,
      Long p50Nanos,
      int rootCauses,
      int failed,
      int cancelled,
      int setterCount,
      int setterEligible,
      int stuck,
      List<ShapeScope> children) {}

  /**
   * The scopes of one path, over all runs.
   *
   * @param key the group key of the scopes' own name.
   * @param joiner the most common joiner, the first by name on a tie; {@code null} when unknown.
   * @param instances how many scopes there are.
   * @param openers how many distinct tasks opened at least one of them (#426); {@code 0} for the
   *     root's.
   * @param inRuns runs that have at least one.
   * @param p50Nanos open to close over the scopes that closed; {@code null} when none did.
   * @param threw scopes whose {@code join()} threw ({@link JoinThrow#YES}).
   * @param ownerCancelled scopes the owner's {@code close()} cancelled.
   * @param tasks by median fork offset from the scope's open, then task key.
   */
  record ShapeScope(
      String key,
      String joiner,
      int instances,
      int openers,
      int inRuns,
      Long p50Nanos,
      int threw,
      int ownerCancelled,
      List<ShapeTask> tasks) {}

  private record TaskId(long scopeId, long taskId) {}

  /** One kind per root group key, in order of first appearance. */
  static List<KindSummary> of(List<Run> runs, SlowCancel.Context context) {
    var byKey = new LinkedHashMap<String, List<Run>>();
    for (var run : runs) {
      byKey.computeIfAbsent(groupKey(run.root()), k -> new ArrayList<>()).add(run);
    }
    return byKey.entrySet().stream().map(e -> kind(e.getKey(), e.getValue(), context)).toList();
  }

  /** The scope's key as if it had no parent: the group key of its own name. */
  private static String groupKey(ScopeRecord scope) {
    return RepeatedScopeStats.scopeKey(scope, Map.of());
  }

  private static KindSummary kind(String key, List<Run> runs, SlowCancel.Context context) {
    var verdicts = new EnumMap<RunVerdict, Integer>(RunVerdict.class);
    var endedBy = new EnumMap<RunFacts.EndedBy, Integer>(RunFacts.EndedBy.class);
    var durations = new ArrayList<Long>();
    var setters = new ArrayList<TaskRecord>();
    var deepest = new ArrayList<TaskRecord>();
    // Every node, a parent before its children
    var nodes = new ArrayList<ScopeNode>();
    nodes.add(new ScopeNode(key));
    for (var run : runs) {
      verdicts.merge(RunVerdict.of(run, run.root()), 1, Integer::sum);
      endedBy.merge(RunFacts.endedBy(run, run.root()), 1, Integer::sum);
      run.duration().ifPresent(d -> durations.add(d.toNanos()));
      var chain = RunFacts.setterChain(run);
      if (!chain.isEmpty()) {
        setters.add(chain.get(0).task());
        deepest.add(chain.get(chain.size() - 1).task());
      }
      merge(run, context, nodes);
    }
    durations.sort(null);
    // Backwards, so that the children of a node are built before it
    for (int i = nodes.size() - 1; i >= 0; i--) nodes.get(i).build();
    return new KindSummary(
        key,
        List.copyOf(runs),
        Collections.unmodifiableMap(verdicts),
        RepeatedScopeStats.Percentiles.of(durations),
        nodes.get(0).built,
        shares(setters),
        shares(deepest),
        Collections.unmodifiableMap(endedBy));
  }

  /** Adds the scopes of {@code run} to {@code nodes}, whose first is the root's. */
  private static void merge(Run run, SlowCancel.Context context, List<ScopeNode> nodes) {
    var cause = RunFacts.rootCause(run).map(c -> id(c.scope(), c.task())).orElse(null);
    var stuck = new HashSet<TaskId>();
    for (var s : RunFacts.stuck(run, context)) stuck.add(id(s.scope(), s.task()));

    var placed = new HashMap<Long, ScopeNode>();
    // Every scope comes after the one it is nested in
    for (var scope : run.scopes()) {
      ScopeNode node;
      Long openOffset = null;
      if (scope == run.root()) {
        node = nodes.get(0);
      } else {
        var parent = run.parentScope(scope).orElseThrow();
        var parentNode = placed.get(parent.scopeId());
        var opener = run.parentTask(scope).filter(t -> !parent.neverStarted(t));
        if (parentNode == null || opener.isEmpty()) continue;
        var taskNode = parentNode.tasks.get(RepeatedScopeStats.taskKey(opener.get()));
        var childKey = groupKey(scope);
        node = taskNode.children.get(childKey);
        if (node == null) {
          node = new ScopeNode(childKey);
          taskNode.children.put(childKey, node);
          nodes.add(node);
        }
        openOffset = nanos(opener.get().forkTime(), scope.openTime());
      }
      placed.put(scope.scopeId(), node);
      if (openOffset != null) node.openOffsets.add(openOffset);
      var openedBy = run.parentTask(scope);
      if (openedBy.isPresent()) {
        node.openers.add(id(run.parentScope(scope).orElseThrow(), openedBy.get()));
      }
      node.add(run, scope, cause, stuck);
    }
  }

  private static TaskId id(ScopeRecord scope, TaskRecord task) {
    return new TaskId(scope.scopeId(), task.taskId());
  }

  private static long nanos(Instant from, Instant to) {
    return Duration.between(from, to).toNanos();
  }

  private static Long median(List<Long> values) {
    if (values.isEmpty()) return null;
    values.sort(null);
    return RepeatedScopeStats.median(values);
  }

  private static List<Share> shares(List<TaskRecord> setters) {
    var byKey = new LinkedHashMap<String, List<TaskRecord>>();
    for (var task : setters) {
      byKey.computeIfAbsent(RepeatedScopeStats.taskKey(task), k -> new ArrayList<>()).add(task);
    }
    return byKey.entrySet().stream()
        .map(
            e ->
                new Share(
                    e.getKey(),
                    RepeatedScopeStats.label(e.getValue()),
                    // null exactly when the key is not made from a call site
                    e.getValue().get(0).callSite(),
                    e.getValue().size(),
                    setters.size()))
        .sorted(Comparator.comparingInt(Share::count).reversed().thenComparing(Share::taskKey))
        .toList();
  }

  /** A {@link ShapeScope} being collected. */
  private static final class ScopeNode {
    final String key;
    final Map<String, TaskNode> tasks = new HashMap<>();
    final Map<String, Integer> joiners = new HashMap<>();
    final List<Long> durations = new ArrayList<>();
    final List<Long> openOffsets = new ArrayList<>();
    final Set<TaskId> openers = new HashSet<>();
    int instances;
    int inRuns;
    int threw;
    int ownerCancelled;

    /** The run counted last; they come one after the other. */
    Run lastRun;

    ShapeScope built;

    ScopeNode(String key) {
      this.key = key;
    }

    void add(Run run, ScopeRecord scope, TaskId cause, Set<TaskId> stuck) {
      instances++;
      if (run != lastRun) inRuns++;
      lastRun = run;
      if (scope.joiner() != null) joiners.merge(scope.joiner(), 1, Integer::sum);
      if (scope.closeTime() != null) durations.add(nanos(scope.openTime(), scope.closeTime()));
      if (JoinThrow.of(run, scope) == JoinThrow.YES) threw++;
      if (JoinThrow.closeCancelled(scope)) ownerCancelled++;
      var setter = RunFacts.setter(run, scope);
      for (var task : scope.tasks()) {
        if (scope.neverStarted(task)) continue;
        var node = tasks.computeIfAbsent(RepeatedScopeStats.taskKey(task), TaskNode::new);
        var id = id(scope, task);
        node.tasks.add(task);
        node.forkOffsets.add(nanos(scope.openTime(), task.forkTime()));
        if (task.outcome() instanceof TaskOutcome.Success && task.completionTime() != null) {
          node.succeeded.add(nanos(task.forkTime(), task.completionTime()));
        }
        if (run != node.lastRun) node.inRuns++;
        node.lastRun = run;
        if (task.outcome() instanceof TaskOutcome.Failed) node.failed++;
        if (task.outcome() instanceof TaskOutcome.Cancelled) node.cancelled++;
        if (id.equals(cause)) node.rootCauses++;
        if (stuck.contains(id)) node.stuck++;
        if (setter.isPresent()) {
          node.setterEligible++;
          if (setter.get().taskId() == task.taskId()) node.setterCount++;
        }
      }
    }

    /** Sets {@link #built}; the child nodes must have theirs. */
    void build() {
      var rows =
          sorted(tasks.values(), t -> median(t.forkOffsets), t -> t.key).stream()
              .map(TaskNode::build)
              .toList();
      var joiner =
          joiners.entrySet().stream()
              .min(
                  Map.Entry.<String, Integer>comparingByValue()
                      .reversed()
                      .thenComparing(Map.Entry.comparingByKey()))
              .map(Map.Entry::getKey)
              .orElse(null);
      built =
          new ShapeScope(
              key,
              joiner,
              instances,
              openers.size(),
              inRuns,
              median(durations),
              threw,
              ownerCancelled,
              rows);
    }
  }

  /** A {@link ShapeTask} being collected. */
  private static final class TaskNode {
    final String key;
    final List<TaskRecord> tasks = new ArrayList<>();
    final List<Long> forkOffsets = new ArrayList<>();
    final List<Long> succeeded = new ArrayList<>();
    final Map<String, ScopeNode> children = new HashMap<>();
    int inRuns;
    Run lastRun;
    int rootCauses;
    int failed;
    int cancelled;
    int setterCount;
    int setterEligible;
    int stuck;

    TaskNode(String key) {
      this.key = key;
    }

    ShapeTask build() {
      var scopes =
          sorted(children.values(), s -> median(s.openOffsets), s -> s.key).stream()
              .map(s -> s.built)
              .toList();
      return new ShapeTask(
          key,
          RepeatedScopeStats.label(tasks),
          tasks.get(0).callSite(),
          tasks.size(),
          inRuns,
          median(succeeded),
          rootCauses,
          failed,
          cancelled,
          setterCount,
          setterEligible,
          stuck,
          scopes);
    }
  }

  /** {@code values} by {@code offset}, then {@code key}; each is asked once per value. */
  private static <T> List<T> sorted(
      Iterable<T> values, Function<T, Long> offset, Function<T, String> key) {
    record Ranked<T>(T value, long offset, String key) {}
    var ranked = new ArrayList<Ranked<T>>();
    for (var v : values) ranked.add(new Ranked<>(v, offset.apply(v), key.apply(v)));
    ranked.sort(Comparator.<Ranked<T>>comparingLong(Ranked::offset).thenComparing(r -> r.key()));
    return ranked.stream().map(Ranked::value).toList();
  }
}
