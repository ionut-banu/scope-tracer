package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Statistics over the scopes that occur more than once in a recording (spec §3, "Repeated scopes",
 * #67), from the model only, as plain values. The report's repeated-scopes section is written from
 * them.
 *
 * <p>An instance is a {@link ScopeRecord}, root or nested. Its key is its name with a trailing
 * {@code -<digits>} removed ({@link ScopeGrouping#groupKey(String)}), and for a nested scope its
 * parent's key, then {@code " › "}, then that; the parent is found by {@code parentScopeId}, and
 * one not in the model counts as none. A group is every instance of one key, anywhere in the
 * recording, and is returned only with two or more. Within a group a task's key is its call site,
 * else its non-blank name, else "unnamed"; tasks of one key are pooled.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * for (var group : RepeatedScopeStats.of(model)) {
 *   System.out.println(group.key() + ": " + group.instances() + ", p50 " + group.duration().p50());
 *   for (var row : group.tasks()) {
 *     System.out.println("  " + row.label() + " critical " + row.critical());
 *   }
 * }
 * }</pre>
 */
final class RepeatedScopeStats {

  /** Between a parent scope's key and its child's in a nested scope's key. */
  static final String NESTED_SEPARATOR = " › ";

  /** The smallest number of values a p95 is given for; below it p95 is {@code null}. */
  static final int P95_FROM = 5;

  /** The smallest number of values a p99 is given for; below it p99 is {@code null}. */
  static final int P99_FROM = 100;

  private RepeatedScopeStats() {}

  /**
   * p50, p95, p99 and max of {@code n} durations in nanoseconds; each {@code null} when there are
   * too few values for it: p50 and max from 1, p95 from {@link #P95_FROM}, p99 from {@link
   * #P99_FROM}.
   *
   * @param n how many durations there were
   * @param p50 the median, {@link #median(List)}
   * @param p95 the nearest-rank 95th percentile, {@link #nearestRank(List, int)}
   * @param p99 the nearest-rank 99th percentile
   * @param max the largest
   */
  record Percentiles(int n, Long p50, Long p95, Long p99, Long max) {

    /** The percentiles of {@code sortedNanos}, sorted ascending. */
    static Percentiles of(List<Long> sortedNanos) {
      int n = sortedNanos.size();
      if (n == 0) return new Percentiles(0, null, null, null, null);
      return new Percentiles(
          n,
          median(sortedNanos),
          n >= P95_FROM ? nearestRank(sortedNanos, 95) : null,
          n >= P99_FROM ? nearestRank(sortedNanos, 99) : null,
          sortedNanos.get(n - 1));
    }
  }

  /**
   * One scope key with two or more instances.
   *
   * @param key the scope key ({@code order-ORD}, {@code request › fetch})
   * @param instances how many instances have it
   * @param success instances whose {@link HtmlRenderer#scopeOutcome(ScopeRecord)} is success
   * @param failed those whose outcome is failed
   * @param cancelled those whose outcome is cancelled
   * @param incomplete those whose outcome is incomplete
   * @param duration {@code closeTime - openTime} over the instances with a {@code closeTime}
   * @param withCriticalPath instances with a {@code closeTime} and a critical path ({@link
   *     HtmlRenderer#criticalTaskId(ScopeRecord)} is not {@code -1})
   * @param tasks one row per task key, in order of first appearance
   * @param joiners the joiners the instances were opened with and how many instances each has, when
   *     there are two or more different ones (#278), else empty; instances with no joiner are not
   *     counted. Not part of the JSON.
   */
  record Group(
      String key,
      int instances,
      int success,
      int failed,
      int cancelled,
      int incomplete,
      Percentiles duration,
      int withCriticalPath,
      List<TaskRow> tasks,
      List<JoinerCount> joiners) {}

  /**
   * How many instances of a group were opened with one joiner.
   *
   * @param name the joiner's name, as {@link ScopeRecord#joiner()} has it
   * @param instances the instances that have it
   */
  record JoinerCount(String name, int instances) {}

  /**
   * One task key of a group, every task of that key in every instance pooled.
   *
   * @param key the task key: the call site, the name, or {@code "unnamed"}; not for display
   * @param label what the report shows: the first pooled task's name, else its call site as {@code
   *     SimpleClassName#method:line}, else {@code (unnamed)}
   * @param runs pooled tasks, not counting one that never ran ({@link
   *     ScopeRecord#notStartedAfterCancel(TaskRecord)})
   * @param failed runs that failed
   * @param cancelled runs that were cancelled
   * @param unfinished runs with no completion
   * @param duration {@code completionTime - forkTime} over the runs that succeeded
   * @param critical instances whose critical task has this key; each instance counts once
   * @param callSite the call site the row's key is made from (every pooled task has it), {@code
   *     null} when the key is a name or {@code "unnamed"} (#274)
   */
  record TaskRow(
      String key,
      String label,
      int runs,
      int failed,
      int cancelled,
      int unfinished,
      Percentiles duration,
      int critical,
      CallSite callSite) {}

  /**
   * The groups of {@code model}, by instance count, largest first, then by key. Instances are taken
   * in open order, so task rows are in order of first appearance.
   */
  static List<Group> of(TraceModel model) {
    var byId = new HashMap<Long, ScopeRecord>();
    for (var scope : model.scopes()) byId.putIfAbsent(scope.scopeId(), scope);
    var instances = new ArrayList<>(model.scopes());
    instances.sort(Comparator.comparing(ScopeRecord::openTime)); // stable: ties keep model order
    var byKey = new LinkedHashMap<String, List<ScopeRecord>>();
    for (var scope : instances) {
      byKey.computeIfAbsent(scopeKey(scope, byId), k -> new ArrayList<>()).add(scope);
    }
    var groups = new ArrayList<Group>();
    for (var entry : byKey.entrySet()) {
      if (entry.getValue().size() >= 2) groups.add(group(entry.getKey(), entry.getValue()));
    }
    groups.sort(Comparator.comparingInt(Group::instances).reversed().thenComparing(Group::key));
    return groups;
  }

  private static Group group(String key, List<ScopeRecord> instances) {
    int success = 0;
    int failed = 0;
    int cancelled = 0;
    int incomplete = 0;
    int withCriticalPath = 0;
    var durations = new ArrayList<Long>();
    var rows = new LinkedHashMap<String, RowBuilder>();
    for (var scope : instances) {
      switch (HtmlRenderer.scopeOutcome(scope)) {
        case "success" -> success++;
        case "failed" -> failed++;
        case "cancelled" -> cancelled++;
        default -> incomplete++;
      }
      if (scope.closeTime() != null) {
        durations.add(Duration.between(scope.openTime(), scope.closeTime()).toNanos());
      }
      var tasks = new ArrayList<>(scope.tasks());
      tasks.sort(Comparator.comparingLong(TaskRecord::taskId));
      for (var task : tasks) {
        if (scope.notStartedAfterCancel(task)) continue;
        rows.computeIfAbsent(taskKey(task), k -> new RowBuilder(k)).add(task);
      }
      // The report's own rule, on a closed instance: one with no close is missing data (§2)
      long criticalTaskId = HtmlRenderer.criticalTaskId(scope);
      if (criticalTaskId >= 0) {
        withCriticalPath++;
        for (var task : tasks) {
          if (task.taskId() == criticalTaskId) {
            rows.get(taskKey(task)).critical++;
            break;
          }
        }
      }
    }
    durations.sort(null);
    var taskRows = rows.values().stream().map(RowBuilder::build).toList();
    return new Group(
        key,
        instances.size(),
        success,
        failed,
        cancelled,
        incomplete,
        Percentiles.of(durations),
        withCriticalPath,
        taskRows,
        joiners(instances));
  }

  /** The joiners of {@code instances}: most instances first, then by name; empty unless mixed. */
  private static List<JoinerCount> joiners(List<ScopeRecord> instances) {
    var counts = new HashMap<String, Integer>();
    for (var scope : instances) {
      if (scope.joiner() != null) counts.merge(scope.joiner(), 1, Integer::sum);
    }
    if (counts.size() < 2) return List.of();
    return counts.entrySet().stream()
        .map(e -> new JoinerCount(e.getKey(), e.getValue()))
        .sorted(
            Comparator.comparingInt(JoinerCount::instances)
                .reversed()
                .thenComparing(JoinerCount::name))
        .toList();
  }

  private static final class RowBuilder {
    private final String key;
    private String name;
    private CallSite callSite;
    private int runs;
    private int failed;
    private int cancelled;
    private int unfinished;
    private int critical;
    private final List<Long> durations = new ArrayList<>();

    RowBuilder(String key) {
      this.key = key;
    }

    void add(TaskRecord task) {
      if (name == null && task.taskName() != null && !task.taskName().isBlank()) {
        name = task.taskName();
      }
      if (callSite == null) callSite = task.callSite();
      runs++;
      if (task.completionTime() == null || task.outcome() == null) {
        unfinished++;
        return;
      }
      switch (task.outcome()) {
        case TaskOutcome.Success s ->
            durations.add(Duration.between(task.forkTime(), task.completionTime()).toNanos());
        case TaskOutcome.Failed f -> failed++;
        case TaskOutcome.Cancelled c -> cancelled++;
      }
    }

    TaskRow build() {
      durations.sort(null);
      return new TaskRow(
          key,
          label(name, callSite),
          runs,
          failed,
          cancelled,
          unfinished,
          Percentiles.of(durations),
          critical,
          key.startsWith("site:") ? callSite : null);
    }
  }

  /**
   * The scope key of {@code scope}: its {@link ScopeGrouping#groupKey(String)}, after its parent's
   * key and {@link #NESTED_SEPARATOR} when its {@code parentScopeId} is in {@code byId}. A parent
   * chain that loops (only a hand-built model can have one) stops at the first scope seen twice.
   */
  static String scopeKey(ScopeRecord scope, Map<Long, ScopeRecord> byId) {
    var chain = new ArrayList<ScopeRecord>();
    var seen = new HashSet<Long>();
    for (var s = scope; s != null && seen.add(s.scopeId()); ) {
      chain.add(s);
      s = s.parent() == null ? null : byId.get(s.parent().parentScopeId());
    }
    var key = new StringBuilder();
    for (int i = chain.size() - 1; i >= 0; i--) {
      if (i < chain.size() - 1) key.append(NESTED_SEPARATOR);
      var name = chain.get(i).name();
      key.append(ScopeGrouping.groupKey(name == null ? "" : name));
    }
    return key.toString();
  }

  /**
   * The key that matches {@code task} with tasks of other instances: its call site (class, method,
   * line) when it has one, else its name when not blank, else {@code "unnamed"}. The three kinds
   * are prefixed differently, so a name never equals a call site.
   */
  static String taskKey(TaskRecord task) {
    var site = task.callSite();
    if (site != null) {
      return "site:" + site.className() + "#" + site.methodName() + ":" + site.line();
    }
    if (task.taskName() != null && !task.taskName().isBlank()) return "name:" + task.taskName();
    return "unnamed";
  }

  /**
   * The label of the tasks of one {@link #taskKey}: the first non-blank name in the order given,
   * else the call site as {@link #callSiteLabel}, else {@code (unnamed)}. {@code tasks} is not
   * empty.
   */
  static String label(List<TaskRecord> tasks) {
    var name =
        tasks.stream()
            .map(TaskRecord::taskName)
            .filter(n -> n != null && !n.isBlank())
            .findFirst()
            .orElse(null);
    return label(name, tasks.get(0).callSite());
  }

  private static String label(String name, CallSite site) {
    if (name != null) return name;
    return site != null ? callSiteLabel(site) : "(unnamed)";
  }

  /**
   * A call site as {@code SimpleClassName#method:line}: the class without its package, then the
   * method and the line when known; the class alone when there is no method.
   */
  static String callSiteLabel(CallSite site) {
    var className = site.className() == null ? "" : site.className();
    var simple = className.substring(className.lastIndexOf('.') + 1);
    if (site.methodName() == null) return simple;
    return simple + "#" + site.methodName() + (site.line() == null ? "" : ":" + site.line());
  }

  /**
   * The median of {@code sorted} (ascending, not empty): the middle value, or the mean of the two
   * middle values when there is an even number, rounded down to the nanosecond. The report's
   * summary line and group lines use it too.
   */
  static long median(List<Long> sorted) {
    int mid = sorted.size() / 2;
    return sorted.size() % 2 == 0 ? (sorted.get(mid - 1) + sorted.get(mid)) / 2 : sorted.get(mid);
  }

  /**
   * The nearest-rank {@code percent}th percentile of {@code sorted} (ascending, not empty): the
   * value at index {@code ceil(percent / 100 * n) - 1}, computed in integers. The report's summary
   * p95 uses it too.
   */
  static long nearestRank(List<Long> sorted, int percent) {
    long n = sorted.size();
    int index = (int) ((percent * n + 99) / 100) - 1;
    return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
  }
}
