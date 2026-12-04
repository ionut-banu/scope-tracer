package com.ionutbanu.scopetracer.core.events;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;

/**
 * Emitted when a forked subtask throws {@link InterruptedException} after its scope was cancelled
 * (e.g. a sibling failed, or a timeout). A subtask's own {@code InterruptedException} in a scope
 * that was not cancelled is a {@link TaskFailedEvent}, as the JDK reports it (#91).
 */
@Name("com.ionutbanu.scopetracer.TaskCancelled")
@Label("Task cancelled")
@Category({"scope-tracer"})
public final class TaskCancelledEvent extends Event implements TracedScopeEvent {

  @Label("Scope ID")
  public long scopeId;

  @Label("Scope name")
  public String scopeName;

  @Label("Task ID")
  public long taskId;

  @Label("Thread name")
  public String threadName;
}
