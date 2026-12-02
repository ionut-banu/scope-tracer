package com.ionutbanu.scopetracer.analyzer.model;

import java.time.Instant;
import java.util.List;

/**
 * Represents one {@code TracedScope} lifetime as reconstructed from JFR events.
 *
 * @param scopeId globally unique monotonic ID; mirrors the {@code scopeId} stamped on every JFR
 *     event by this scope. Used as the primary key for parent-child lookup — it is unambiguous even
 *     when multiple scopes share the same name.
 * @param name the scope name supplied at construction.
 * @param ownerThreadName thread that opened and closed the scope.
 * @param ownerThreadId JFR Java thread ID of the owner thread; {@code -1} if unknown.
 * @param openTime when {@code ScopeOpenedEvent} was emitted.
 * @param closeTime when {@code ScopeClosedEvent} was emitted; {@code null} for truncated
 *     recordings.
 * @param tasks subtasks in fork order; unmodifiable.
 * @param parent reference to the parent scope and task; {@code null} for root scopes.
 * @param cancelTime the {@code startTime} of the earliest {@code ScopeCancelled} event of this
 *     scope: when its {@code Joiner} first asked to cancel it. {@code null} when the scope has
 *     none: not cancelled by its joiner, cancelled some other way (a timeout, an interrupted owner,
 *     {@code close()} before {@code join()}), recorded before the event existed, or its event was
 *     dropped by JFR.
 * @param cancelThreadId the Java thread id of the thread that emitted the earliest {@code
 *     ScopeCancelled} of this scope, the one {@code cancelTime} is read from: the thread on which
 *     the {@code Joiner} asked to cancel. {@code null} when unknown: the scope has no {@code
 *     cancelTime}, or its event carries no thread. The report names the task of this scope that
 *     completed on this thread at or before {@code cancelTime} as the one whose completion made the
 *     joiner cancel the scope.
 */
public record ScopeRecord(
    long scopeId,
    String name,
    String ownerThreadName,
    long ownerThreadId,
    Instant openTime,
    Instant closeTime,
    List<TaskRecord> tasks,
    ParentRef parent,
    Instant cancelTime,
    Long cancelThreadId) {

  /**
   * A scope with no {@code cancelTime}: the components before {@code cancelTime} was added, which
   * every caller written before it still uses.
   *
   * <pre>{@code
   * var scope = new ScopeRecord(1, "checkout", "main", 1, open, close, tasks, null);
   * }</pre>
   */
  public ScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      List<TaskRecord> tasks,
      ParentRef parent) {
    this(scopeId, name, ownerThreadName, ownerThreadId, openTime, closeTime, tasks, parent, null);
  }

  /**
   * A scope whose cancelling thread is unknown: the components before {@code cancelThreadId} was
   * added, which every caller written before it still uses. Its cancelled tasks name no cancelling
   * task.
   *
   * <pre>{@code
   * var scope = new ScopeRecord(1, "checkout", "main", 1, open, close, tasks, null, cancelTime);
   * }</pre>
   */
  public ScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      List<TaskRecord> tasks,
      ParentRef parent,
      Instant cancelTime) {
    this(
        scopeId,
        name,
        ownerThreadName,
        ownerThreadId,
        openTime,
        closeTime,
        tasks,
        parent,
        cancelTime,
        null);
  }

  /**
   * Identifies the task inside a parent scope that directly contains this scope.
   *
   * @param parentScopeId {@code scopeId} of the parent {@code TracedScope}. Used as the lookup key
   *     in the renderer; unambiguous even when multiple scopes share the same name.
   * @param scopeName display name of the parent scope (used for breadcrumb rendering only).
   * @param taskId task ID within the parent scope that opened this scope.
   */
  public record ParentRef(long parentScopeId, String scopeName, long taskId) {}
}
