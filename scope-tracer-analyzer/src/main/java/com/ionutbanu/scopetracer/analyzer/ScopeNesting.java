package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord.ParentRef;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds the task each scope was opened in (spec §3, "Nesting"), from plain values rather than JFR
 * events.
 *
 * <p>Scope B is a child of task T in scope A when B's owner thread id equals the thread id of T's
 * completion event, A is not B, and B's lifetime lies inside T's: B opened at or after T's fork,
 * and B closed at or before T's completion, or B has no close. Both bounds are inclusive. A task is
 * a candidate only when it has a fork time, a completion time, an executing thread id other than
 * {@code -1}, and its scope has a {@code ScopeOpened} (is among the scopes passed in). A scope
 * whose owner thread id is {@code -1} has no parent.
 *
 * <p>The candidates are indexed once by executing thread id, and each scope looks up its own owner
 * thread id, so the work is linear in the number of scopes and tasks. {@code StructuredTaskScope}
 * starts a new thread for every fork and the JVM never reuses a thread id, so in a recording the
 * JDK produced each thread id has at most one candidate. When more than one qualifies (a hand-made
 * recording, or the agent and {@code TracedScope} in one JVM), the parent is the qualifying task
 * with the smallest {@code scopeId}, then the smallest {@code taskId}.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * var result =
 *     ScopeNesting.detect(
 *         List.of(new ScopeNesting.Scope(2, "child", 42, opened, closed)),
 *         List.of(new ScopeNesting.Task(1, 1, forked, completed, 42)));
 * ParentRef parent = result.parents().get(2L); // scope 1, task 1
 * }</pre>
 */
final class ScopeNesting {

  private ScopeNesting() {}

  /**
   * A scope that has a {@code ScopeOpened}.
   *
   * @param scopeId the scope's id
   * @param name the scope's name, copied into a child's {@link ParentRef}; may be null
   * @param ownerThreadId the JFR thread id of the {@code ScopeOpened}, or {@code -1}
   * @param openTime when it opened
   * @param closeTime when it closed, or null when its {@code ScopeClosed} is absent
   */
  record Scope(
      long scopeId, String name, long ownerThreadId, Instant openTime, Instant closeTime) {}

  /**
   * A task, as far as its events are known.
   *
   * @param scopeId the id of the scope it was forked in
   * @param taskId its id within that scope
   * @param forkTime when it was forked, or null when its {@code TaskForked} is absent
   * @param completionTime when it completed, or null when its completion event is absent
   * @param executingThreadId the JFR thread id of its completion event, or {@code -1}
   */
  record Task(
      long scopeId,
      long taskId,
      Instant forkTime,
      Instant completionTime,
      long executingThreadId) {}

  /**
   * What {@link #detect} found.
   *
   * @param parents the parent of every scope that has one, by the child's {@code scopeId}
   * @param containmentTests how many (scope, candidate task) pairs were tested for containment
   */
  record Result(Map<Long, ParentRef> parents, long containmentTests) {
    Result {
      parents = Map.copyOf(parents);
    }
  }

  private record Candidate(long scopeId, long taskId, Instant forkTime, Instant completionTime) {}

  /**
   * Finds the parent of every scope in {@code scopes} by the rule in the class comment.
   *
   * @param scopes every scope that has a {@code ScopeOpened}, with distinct ids
   * @param tasks every task that might be a parent; tasks that cannot be are skipped
   * @return the parents found and the number of containment tests made
   */
  static Result detect(Collection<Scope> scopes, Collection<Task> tasks) {
    var scopesById = new HashMap<Long, Scope>();
    for (var scope : scopes) scopesById.put(scope.scopeId(), scope);

    var candidatesByThread = new HashMap<Long, List<Candidate>>();
    for (var task : tasks) {
      if (task.forkTime() == null
          || task.completionTime() == null
          || task.executingThreadId() == -1L
          || !scopesById.containsKey(task.scopeId())) continue;
      candidatesByThread
          .computeIfAbsent(task.executingThreadId(), k -> new ArrayList<>(1))
          .add(
              new Candidate(task.scopeId(), task.taskId(), task.forkTime(), task.completionTime()));
    }

    var parents = new HashMap<Long, ParentRef>();
    long containmentTests = 0;
    for (var scope : scopes) {
      if (scope.ownerThreadId() == -1L || scope.openTime() == null) continue;
      var candidates = candidatesByThread.get(scope.ownerThreadId());
      if (candidates == null) continue;

      Candidate best = null;
      for (var candidate : candidates) {
        if (candidate.scopeId() == scope.scopeId()) continue;
        containmentTests++;
        boolean openedAfterFork = scope.openTime().compareTo(candidate.forkTime()) >= 0;
        boolean closedBeforeCompletion =
            scope.closeTime() == null
                || scope.closeTime().compareTo(candidate.completionTime()) <= 0;
        if (openedAfterFork
            && closedBeforeCompletion
            && (best == null || precedes(candidate, best))) {
          best = candidate;
        }
      }
      if (best != null) {
        var parentScope = scopesById.get(best.scopeId());
        parents.put(
            scope.scopeId(), new ParentRef(best.scopeId(), parentScope.name(), best.taskId()));
      }
    }
    return new Result(parents, containmentTests);
  }

  /** The tie-break: smallest {@code scopeId}, then smallest {@code taskId}. */
  private static boolean precedes(Candidate a, Candidate b) {
    if (a.scopeId() != b.scopeId()) return a.scopeId() < b.scopeId();
    return a.taskId() < b.taskId();
  }
}
