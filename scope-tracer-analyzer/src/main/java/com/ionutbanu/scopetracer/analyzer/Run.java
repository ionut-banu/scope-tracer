package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * One run: a root scope (spec §3: no parent, or a parent that is not in the model) and every scope
 * under it. Scopes are told apart by {@code scopeId}, never by name; of several with one id, the
 * first in the model counts. Scopes on a parent loop, and those under one, are in no run.
 *
 * <p>{@link #parentScope}, {@link #parentTask}, {@link #task} and {@link #depth} are for scopes of
 * this run.
 */
final class Run {

  private record TaskKey(long scopeId, long taskId) {}

  /** What all runs of one model share, built once by {@link #of}. */
  private static final class Index {
    final Map<Long, ScopeRecord> byId = new LinkedHashMap<>();
    final Map<TaskKey, TaskRecord> tasks = new HashMap<>();
    final Map<TaskKey, List<ScopeRecord>> children = new HashMap<>();
  }

  private final Index index;
  private final int number;
  private final List<ScopeRecord> scopes;
  private final Map<Long, Integer> depths;

  private Run(Index index, int number, List<ScopeRecord> scopes, Map<Long, Integer> depths) {
    this.index = index;
    this.number = number;
    this.scopes = Collections.unmodifiableList(scopes);
    this.depths = depths;
  }

  /** One run per root scope of {@code model}, in the model's order. */
  static List<Run> of(TraceModel model) {
    var index = new Index();
    for (var scope : model.scopes()) index.byId.putIfAbsent(scope.scopeId(), scope);

    var roots = new ArrayList<ScopeRecord>();
    var nested = new HashMap<Long, List<ScopeRecord>>();
    for (var scope : index.byId.values()) {
      var parent = scope.parent();
      if (parent != null && index.byId.containsKey(parent.parentScopeId())) {
        nested.computeIfAbsent(parent.parentScopeId(), k -> new ArrayList<>()).add(scope);
      } else {
        roots.add(scope);
      }
    }
    // A stable sort: scopes opened at the same time keep the model's order
    nested.values().forEach(list -> list.sort(Comparator.comparing(ScopeRecord::openTime)));

    var runs = new ArrayList<Run>(roots.size());
    for (var root : roots) runs.add(walk(index, runs.size() + 1, root, nested));
    return Collections.unmodifiableList(runs);
  }

  /** Depth-first from {@code root}, on a stack of its own so a deep chain cannot overflow. */
  private static Run walk(
      Index index, int number, ScopeRecord root, Map<Long, List<ScopeRecord>> nested) {
    var scopes = new ArrayList<ScopeRecord>();
    var depths = new HashMap<Long, Integer>();
    var stack = new ArrayDeque<ScopeRecord>();
    stack.push(root);
    depths.put(root.scopeId(), 0);
    while (!stack.isEmpty()) {
      var scope = stack.pop();
      scopes.add(scope);
      var next = place(index, scope, nested.getOrDefault(scope.scopeId(), List.of()));
      for (int i = next.size() - 1; i >= 0; i--) {
        depths.put(next.get(i).scopeId(), depths.get(scope.scopeId()) + 1);
        stack.push(next.get(i));
      }
    }
    return new Run(index, number, scopes, depths);
  }

  /**
   * Indexes the tasks of {@code scope} and the scopes each opened, and returns {@code children} in
   * run order: by the fork order of the task that opened them, then those naming no task of this
   * scope (its {@code TaskForked} was dropped). Open order within each.
   */
  private static List<ScopeRecord> place(
      Index index, ScopeRecord scope, List<ScopeRecord> children) {
    var byTask = new LinkedHashMap<Long, List<ScopeRecord>>();
    for (var task : scope.tasks()) {
      index.tasks.putIfAbsent(new TaskKey(scope.scopeId(), task.taskId()), task);
      byTask.putIfAbsent(task.taskId(), new ArrayList<>());
    }
    var unplaced = new ArrayList<ScopeRecord>();
    for (var child : children) {
      var list = byTask.get(child.parent().taskId());
      if (list != null) list.add(child);
      else unplaced.add(child);
    }

    var ordered = new ArrayList<ScopeRecord>(children.size());
    byTask.forEach(
        (taskId, list) -> {
          if (list.isEmpty()) return;
          index.children.put(
              new TaskKey(scope.scopeId(), taskId), Collections.unmodifiableList(list));
          ordered.addAll(list);
        });
    ordered.addAll(unplaced);
    return ordered;
  }

  /** Its place among the runs of the recording, from 1: the {@code N} of {@code #run-N}. */
  int number() {
    return number;
  }

  ScopeRecord root() {
    return scopes.get(0);
  }

  /** The root first, then depth-first: each scope is followed at once by its descendants. */
  List<ScopeRecord> scopes() {
    return scopes;
  }

  /** The scopes {@code task} of {@code scope} opened itself, in open order. */
  List<ScopeRecord> children(ScopeRecord scope, TaskRecord task) {
    if (!depths.containsKey(scope.scopeId())) return List.of();
    return index.children.getOrDefault(new TaskKey(scope.scopeId(), task.taskId()), List.of());
  }

  /** The scope {@code s} is nested in; empty for the root. */
  Optional<ScopeRecord> parentScope(ScopeRecord s) {
    return Optional.ofNullable(s.parent()).map(p -> index.byId.get(p.parentScopeId()));
  }

  /** The task that opened {@code s}; empty for the root, and when that task is not recorded. */
  Optional<TaskRecord> parentTask(ScopeRecord s) {
    return parentScope(s).flatMap(p -> task(p, s.parent().taskId()));
  }

  /** The task of {@code scope} with that id, found without reading the others. */
  Optional<TaskRecord> task(ScopeRecord scope, long taskId) {
    return Optional.ofNullable(index.tasks.get(new TaskKey(scope.scopeId(), taskId)));
  }

  /** How many scopes are above {@code s}: 0 for the root. */
  int depth(ScopeRecord s) {
    return depths.get(s.scopeId());
  }

  /** From the root's open to its close; empty when the root has no close. */
  Optional<Duration> duration() {
    var root = root();
    return Optional.ofNullable(root.closeTime())
        .map(close -> Duration.between(root.openTime(), close));
  }

  /** Every task of every scope, in {@link #scopes()} order, then fork order. */
  Stream<TaskRecord> tasks() {
    return scopes.stream().flatMap(s -> s.tasks().stream());
  }
}
