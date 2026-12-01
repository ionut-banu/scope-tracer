package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The joiner the agent puts in place of a plain scope's own, as argument 0 of the {@code
 * StructuredTaskScopeImpl} constructor ({@link
 * com.ionutbanu.scopetracer.agent.advice.ScopeConstructorAdvice}). It forwards every {@link Joiner}
 * method to the application's joiner and returns or throws exactly what that joiner did. Once the
 * scope is captured ({@link #bind}), the first {@code true} from {@code onFork} or {@code
 * onComplete} emits {@link ScopeCancelledEvent} on the calling thread, before that {@code true} is
 * returned to the JDK; a later {@code true}, a joiner method that throws, and a scope the filter or
 * the sampler dropped (never bound) emit nothing. The same rule as {@code TracedScope}'s own
 * forwarding joiner, so a recording does not say which producer made it.
 *
 * <p>Declared on the raw {@code Joiner}, so it overrides the JDK's methods by their erasure,
 * whatever the running JDK's type arguments and {@code throws} clauses. Emission never changes the
 * answer: a failure while emitting loses the event and nothing else. Loaded by the bootstrap class
 * loader, like the rest of the agent; it is only ever loaded by a JVM that runs a {@code
 * StructuredTaskScope}.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class CancelRecordingJoiner implements Joiner {

  private final Joiner delegate;
  private final AtomicBoolean emitted = new AtomicBoolean();

  /** The captured scope's state; {@code null} until bound, and forever for a dropped scope. */
  private volatile ScopeState state;

  private CancelRecordingJoiner(Joiner delegate) {
    this.delegate = delegate;
  }

  /**
   * What the constructor advice calls with the constructor's joiner argument: a forwarding joiner,
   * also left in {@link AgentState#PENDING_JOINER} for {@code ScopeOpenAdvice} to bind; {@code
   * joiner} itself when it is {@code null} or not a {@code Joiner}.
   */
  public static Object wrap(Object joiner) {
    if (!(joiner instanceof Joiner j)) return joiner;
    var wrapped = new CancelRecordingJoiner(j);
    AgentState.PENDING_JOINER.set(wrapped);
    return wrapped;
  }

  /** Called by {@code ScopeOpenAdvice} once the scope is captured, before any fork. */
  public void bind(ScopeState state) {
    this.state = state;
  }

  @Override
  public boolean onFork(Subtask subtask) {
    boolean cancel = delegate.onFork(subtask);
    if (cancel) recordCancel();
    return cancel;
  }

  @Override
  public boolean onComplete(Subtask subtask) {
    boolean cancel = delegate.onComplete(subtask);
    if (cancel) recordCancel();
    return cancel;
  }

  @Override
  public Object result() {
    try {
      return delegate.result();
    } catch (Throwable t) {
      throw CancelRecordingJoiner.<RuntimeException>rethrow(t);
    }
  }

  @Override
  public Object timeout() {
    try {
      return delegate.timeout();
    } catch (Throwable t) {
      throw CancelRecordingJoiner.<RuntimeException>rethrow(t);
    }
  }

  @Override
  public String toString() {
    return delegate.toString();
  }

  private void recordCancel() {
    try {
      ScopeState s = state;
      if (s == null || !emitted.compareAndSet(false, true)) return;
      ScopeCancelledEvent event = new ScopeCancelledEvent();
      event.scopeId = s.scopeId();
      event.scopeName = s.name();
      event.taskId = 0L;
      event.threadName = Thread.currentThread().getName();
      event.commit();
    } catch (Throwable ignored) {
      // a tracer failure loses the event; the joiner's answer is returned unchanged
    }
  }

  /** Throws {@code t} itself, unwrapped, whatever its type. */
  private static <X extends Throwable> X rethrow(Throwable t) throws X {
    throw (X) t;
  }
}
