package com.ionutbanu.scopetracer.agent;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Mutable per-scope state tracked by the agent for a single {@code StructuredTaskScope} instance.
 *
 * @param name derived scope name (from call-site StackWalker or configured name).
 * @param scopeId unique monotonic ID assigned when the scope is opened; stamped on every JFR event
 *     emitted by this scope so the parser can key all events by ID rather than by name.
 * @param taskCounter monotonically incrementing task ID generator; starts at 0.
 * @param ownerThreadId the {@link Thread#threadId()} of the thread that opened the scope, its
 *     owner: only its {@code join()} and {@code close()} count, as only the owner's do in the JDK.
 * @param cancelRecorded the scope's once-guard for {@code ScopeCancelled}, shared by every cause
 *     (#250): the first cause to set it emits, whatever thread it is on; a later one emits nothing.
 * @param join what the owner's {@code join()} calls did (#250, #399); owner thread only.
 */
public record ScopeState(
    String name,
    long scopeId,
    AtomicLong taskCounter,
    long ownerThreadId,
    AtomicBoolean cancelRecorded,
    JoinRecord join) {

  /** A scope opened on the calling thread, which is its owner. */
  public ScopeState(String name, long scopeId, AtomicLong taskCounter) {
    this(
        name,
        scopeId,
        taskCounter,
        Thread.currentThread().threadId(),
        new AtomicBoolean(),
        new JoinRecord());
  }

  /** Returns the next task ID (1-based). */
  public long nextTaskId() {
    return taskCounter.incrementAndGet();
  }

  /** Whether the calling thread is the scope's owner. */
  public boolean onOwnerThread() {
    return Thread.currentThread().threadId() == ownerThreadId;
  }

  /**
   * Records what an owner's {@code join()} did, from its exit advice: {@code thrown} is {@code
   * null} when it returned. Which call counts is {@link JoinRecord}'s to say. Calls from any other
   * thread are ignored, as the JDK refuses them.
   */
  public void onJoinExit(Throwable thrown) {
    if (onOwnerThread()) join.joinEnded(thrown);
  }

  /** The cause a {@code close()} would cancel the scope for (#250). */
  public String closeCause() {
    return join.closeCause();
  }

  /** Takes the once-guard: {@code true} for the first caller only, across every cause. */
  public boolean claimCancel() {
    return cancelRecorded.compareAndSet(false, true);
  }

  /**
   * Gives back {@code taskId}, taken by a {@code fork()} the JDK then refused (#91), unless a later
   * fork already took the next one: the owner's next fork then reuses it, and a refused fork leaves
   * no gap in the common case.
   *
   * @param taskId the id {@link #nextTaskId()} returned for the refused fork.
   */
  public void releaseTaskId(long taskId) {
    taskCounter.compareAndSet(taskId, taskId - 1);
  }
}
