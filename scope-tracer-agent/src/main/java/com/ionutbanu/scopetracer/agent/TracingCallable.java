package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.events.TaskCancelledEvent;
import com.ionutbanu.scopetracer.core.events.TaskFailedEvent;
import com.ionutbanu.scopetracer.core.events.TaskSucceededEvent;
import java.util.concurrent.Callable;

/**
 * Wraps a user-supplied {@link Callable} to emit JFR task-completion events when the task finishes.
 *
 * <p>Emits exactly one of:
 *
 * <ul>
 *   <li>{@code TaskSucceededEvent} — task returned normally.
 *   <li>{@code TaskFailedEvent} — task threw anything else: any exception, an {@link Error}, or its
 *       own {@link InterruptedException} in a scope that was not cancelled, which the JDK reports
 *       as {@code FAILED} (#91).
 *   <li>{@code TaskCancelledEvent} — task threw {@link InterruptedException} after its scope was
 *       cancelled. When the scope's {@code isCancelled()} cannot be read, any {@code
 *       InterruptedException} counts as cancelled, as before #91.
 * </ul>
 *
 * <p>The wrapper returns and throws exactly what the delegate did and leaves the thread's interrupt
 * flag as the delegate left it (#90). A failure while emitting loses that event only.
 *
 * <p>This class must be accessible from the bootstrap classloader (it is shaded into the agent
 * fat-jar which is listed on {@code Boot-Class-Path}).
 *
 * @param <T> result type of the wrapped callable.
 */
public final class TracingCallable<T> implements Callable<T> {

  private final Callable<? extends T> delegate;
  private final Object scope;
  private final String scopeName;
  private final long scopeId;
  private final long taskId;

  /**
   * Creates a new tracing wrapper.
   *
   * @param delegate the original callable; must be non-null.
   * @param scope the {@code StructuredTaskScope} the task is forked into, read for {@code
   *     isCancelled()} when the task throws; {@code null} when unknown.
   * @param scopeName the scope name from {@link AgentState}; recorded on every event.
   * @param scopeId the unique scope ID assigned at scope-open time; recorded on every event.
   * @param taskId the task ID assigned by the fork advice.
   */
  public TracingCallable(
      Callable<? extends T> delegate, Object scope, String scopeName, long scopeId, long taskId) {
    this.delegate = delegate;
    this.scope = scope;
    this.scopeName = scopeName;
    this.scopeId = scopeId;
    this.taskId = taskId;
  }

  @Override
  public T call() throws Exception {
    // The task this thread runs, for a scope it opens (#241); restored even when the task throws.
    long[] outer = AgentState.CURRENT_TASK.get();
    AgentState.CURRENT_TASK.set(new long[] {scopeId, taskId});
    try {
      T result;
      try {
        result = delegate.call();
      } catch (Throwable t) {
        // The interrupt flag is left as the task left it: an untraced task's InterruptedException
        // reaches the scope with the flag as it was, and Joiner.onComplete, on this thread, sees
        // it.
        emitThrown(t);
        throw t;
      }
      emitSucceeded();
      return result;
    } finally {
      if (outer == null) AgentState.CURRENT_TASK.remove();
      else AgentState.CURRENT_TASK.set(outer);
    }
  }

  // Each emit discards whatever it throws: the task's outcome is the task's, never the tracer's,
  // so a tracer failure may lose the event but never changes what the subtask returns or throws.

  /**
   * Classifies a throw as the JDK does (#91): it leaves a task that ends after its scope was
   * cancelled {@code UNAVAILABLE}, and makes any other throw {@code FAILED}.
   */
  private void emitThrown(Throwable t) {
    try {
      // Unreadable: an InterruptedException counts as cancelled, as before #91.
      if (t instanceof InterruptedException && ScopeCancellation.isCancelled(scope, true)) {
        emitCancelled();
      } else {
        emitFailed(t);
      }
    } catch (Throwable ignored) {
      // the event is lost, the task is not
    }
  }

  private void emitSucceeded() {
    try {
      TaskSucceededEvent ev = new TaskSucceededEvent();
      ev.scopeId = scopeId;
      ev.scopeName = scopeName;
      ev.taskId = taskId;
      ev.threadName = Thread.currentThread().getName();
      ev.commit();
    } catch (Throwable ignored) {
      // the event is lost, the task is not
    }
  }

  private void emitCancelled() {
    try {
      TaskCancelledEvent ev = new TaskCancelledEvent();
      ev.scopeId = scopeId;
      ev.scopeName = scopeName;
      ev.taskId = taskId;
      ev.threadName = Thread.currentThread().getName();
      ev.commit();
    } catch (Throwable ignored) {
      // the event is lost, the task is not
    }
  }

  private void emitFailed(Throwable e) {
    try {
      TaskFailedEvent ev = new TaskFailedEvent();
      ev.scopeId = scopeId;
      ev.scopeName = scopeName;
      ev.taskId = taskId;
      ev.threadName = Thread.currentThread().getName();
      ev.exceptionType = e.getClass().getName();
      ev.exceptionMessage = messageOf(e);
      ev.exceptionStackTrace = TaskFailedEvent.formatStackTrace(e);
      ev.commit();
    } catch (Throwable ignored) {
      // the event is lost, the task is not
    }
  }

  /** {@code e.getMessage()}, or {@code null} when it throws: a user override may. */
  private static String messageOf(Throwable e) {
    try {
      return e.getMessage();
    } catch (Throwable ignored) {
      return null;
    }
  }
}
