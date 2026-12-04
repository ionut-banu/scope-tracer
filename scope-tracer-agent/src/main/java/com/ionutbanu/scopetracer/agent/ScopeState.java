package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
 * @param joins what the owner's {@code join()} calls did: {@link #JOIN_NONE}, {@link #JOIN_DONE} or
 *     {@link #JOIN_INTERRUPTED}.
 */
public record ScopeState(
    String name,
    long scopeId,
    AtomicLong taskCounter,
    long ownerThreadId,
    AtomicBoolean cancelRecorded,
    AtomicInteger joins) {

  /** The owner has not called {@code join()}. */
  public static final int JOIN_NONE = 0;

  /** An owner's {@code join()} completed: returned, or threw the joiner's outcome. */
  public static final int JOIN_DONE = 1;

  /** An owner's {@code join()} threw {@code InterruptedException}; the join stays incomplete. */
  public static final int JOIN_INTERRUPTED = 2;

  /** A scope opened on the calling thread, which is its owner. */
  public ScopeState(String name, long scopeId, AtomicLong taskCounter) {
    this(
        name,
        scopeId,
        taskCounter,
        Thread.currentThread().threadId(),
        new AtomicBoolean(),
        new AtomicInteger(JOIN_NONE));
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
   * null} when it returned. An {@code InterruptedException} is final: the JDK's join stays
   * incomplete, and a later {@code join()} only throws {@code IllegalStateException}. Calls from
   * any other thread are ignored, as the JDK refuses them.
   */
  public void onJoinExit(Throwable thrown) {
    if (!onOwnerThread()) return;
    if (thrown instanceof InterruptedException) {
      joins.set(JOIN_INTERRUPTED);
    } else {
      joins.compareAndSet(JOIN_NONE, JOIN_DONE);
    }
  }

  /**
   * The cause a {@code close()} would cancel the scope for (#250): {@code owner-interrupted} when
   * an owner's {@code join()} threw {@code InterruptedException}, {@code close} when none was
   * called, {@code null} when one completed and {@code close()} cancels nothing.
   */
  public String closeCause() {
    return switch (joins.get()) {
      case JOIN_INTERRUPTED -> ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED;
      case JOIN_NONE -> ScopeCancelledEvent.CAUSE_CLOSE;
      default -> null;
    };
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
