package com.ionutbanu.scopetracer.core.events;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;

/**
 * Emitted once, at most, per scope instance, at the moment the scope's {@code Joiner} first asks to
 * cancel it: the first time its {@code onFork} or {@code onComplete} returns {@code true}, before
 * that answer is returned to the JDK, on the thread that called the joiner. A later {@code true}
 * from the same joiner emits nothing, and a joiner method that throws emits nothing. Scope-level
 * event: {@code taskId} is always {@code 0}.
 *
 * <p>Only the joiner's own cancellations are recorded. A scope cancelled by its timeout, by its
 * owner being interrupted in {@code join()}, or by {@code close()} with tasks still running has no
 * {@code ScopeCancelled}.
 *
 * <p>Both {@link com.ionutbanu.scopetracer.core.TracedScope} and the agent emit it by the same
 * rule. To read the moments a scope was cancelled from a recording:
 *
 * <pre>{@code
 * for (RecordedEvent e : RecordingFile.readAllEvents(Path.of("trace.jfr"))) {
 *   if (e.getEventType().getName().equals("com.ionutbanu.scopetracer.ScopeCancelled")) {
 *     System.out.println(e.getString("scopeName") + " cancelled at " + e.getStartTime());
 *   }
 * }
 * }</pre>
 */
@Name("com.ionutbanu.scopetracer.ScopeCancelled")
@Label("Scope cancelled")
@Category({"scope-tracer"})
public final class ScopeCancelledEvent extends Event implements TracedScopeEvent {

  @Label("Scope ID")
  public long scopeId;

  @Label("Scope name")
  public String scopeName;

  @Label("Task ID")
  public long taskId;

  @Label("Thread name")
  public String threadName;
}
