package com.ionutbanu.scopetracer.core;

import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The joiner {@link TracedScope} hands to {@code StructuredTaskScope.open}: it forwards every
 * {@link Joiner} method to the caller's joiner and returns or throws exactly what that joiner did.
 * The first time {@code onFork} or {@code onComplete} returns {@code true}, it emits {@link
 * ScopeCancelledEvent} with {@code cause} {@value ScopeCancelledEvent#CAUSE_JOINER} on the calling
 * thread before returning that {@code true} to the JDK. A later {@code true}, and a joiner method
 * that throws, emit nothing.
 *
 * <p>It also holds the scope's once-guard for {@code ScopeCancelled} across every cause (#250):
 * {@link TracedScope#close()} emits the {@code owner-interrupted} and {@code close} causes through
 * {@link #recordCancel(String)}, so the first cause to reach the guard wins, on whatever thread,
 * and a later one emits nothing.
 *
 * <p>And it tells the scope's {@link JoinRecord} when the JDK calls {@code result()} or {@code
 * timeout()}, which is when a {@code join()} is complete, and the only sign a {@code TracedScope}
 * has that the deadline passed (#399).
 *
 * <p>It is declared on the raw {@code Joiner} so that it overrides the JDK's methods by their
 * erasure: what it forwards does not depend on the type arguments or the {@code throws} clauses of
 * the running JDK's {@code Joiner}, and {@code TracedScopeCancelTest} checks by reflection that it
 * overrides every non-static method the running JDK's {@code Joiner} has.
 *
 * <p>Emission never changes the answer: a failure while emitting loses the event and nothing else
 * (spec §1, "Tracing never changes behaviour").
 */
@SuppressWarnings({"rawtypes", "unchecked"})
final class CancelRecordingJoiner implements Joiner {

  private final Joiner delegate;
  private final String scopeName;
  private final Consumer<ScopeCancelledEvent> commit;
  private final AtomicBoolean emitted = new AtomicBoolean();
  private final JoinRecord join = new JoinRecord();

  /** Set once the {@code TracedScope} has its id; {@code 0} until then, which emits nothing. */
  private volatile long scopeId;

  CancelRecordingJoiner(Joiner<?, ?, ?> delegate, String scopeName) {
    this(delegate, scopeName, ScopeCancelledEvent::commit);
  }

  /** {@code commit} commits the filled-in event; a test passes one that throws. */
  CancelRecordingJoiner(
      Joiner<?, ?, ?> delegate, String scopeName, Consumer<ScopeCancelledEvent> commit) {
    this.delegate = delegate;
    this.scopeName = scopeName;
    this.commit = commit;
  }

  /** The scope's id, stamped on the event; called once, before any task can be forked. */
  void bind(long scopeId) {
    this.scopeId = scopeId;
  }

  /** What the owner's {@code join()} calls did. Owner thread only. */
  JoinRecord join() {
    return join;
  }

  @Override
  public boolean onFork(Subtask subtask) {
    boolean cancel = delegate.onFork(subtask);
    if (cancel) recordCancel(ScopeCancelledEvent.CAUSE_JOINER);
    return cancel;
  }

  @Override
  public boolean onComplete(Subtask subtask) {
    boolean cancel = delegate.onComplete(subtask);
    if (cancel) recordCancel(ScopeCancelledEvent.CAUSE_JOINER);
    return cancel;
  }

  @Override
  public Object result() {
    join.answering(false);
    try {
      return delegate.result();
    } catch (Throwable t) {
      throw CancelRecordingJoiner.<RuntimeException>rethrow(t);
    } finally {
      join.answered();
    }
  }

  @Override
  public Object timeout() {
    join.answering(true);
    try {
      return delegate.timeout();
    } catch (Throwable t) {
      throw CancelRecordingJoiner.<RuntimeException>rethrow(t);
    } finally {
      join.answered();
    }
  }

  @Override
  public String toString() {
    return delegate.toString();
  }

  /**
   * Emits {@code ScopeCancelled} with {@code cause} on the calling thread, unless the scope is not
   * bound yet or a {@code ScopeCancelled} was already emitted for it, for any cause. Never throws.
   */
  void recordCancel(String cause) {
    try {
      long id = scopeId;
      if (id == 0 || !emitted.compareAndSet(false, true)) return;
      var event = new ScopeCancelledEvent();
      event.scopeId = id;
      event.scopeName = scopeName;
      event.taskId = 0L;
      event.threadName = Thread.currentThread().getName();
      event.cause = cause;
      commit.accept(event);
    } catch (Throwable ignored) {
      // a tracer failure loses the event; the joiner's answer is returned unchanged
    }
  }

  /**
   * Throws {@code t} itself, whatever its type: the delegate's {@code result()} and {@code
   * timeout()} throw what their {@code throws} clause allows, and the caller of this joiner gets
   * exactly that exception, unwrapped.
   */
  private static <X extends Throwable> X rethrow(Throwable t) throws X {
    throw (X) t;
  }
}
