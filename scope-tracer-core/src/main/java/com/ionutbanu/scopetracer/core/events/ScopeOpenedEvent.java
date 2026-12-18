package com.ionutbanu.scopetracer.core.events;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Timespan;

/**
 * Emitted once when a {@link com.ionutbanu.scopetracer.core.TracedScope} is opened. Scope-level
 * event: {@code taskId} is always {@code 0}.
 */
@Name("com.ionutbanu.scopetracer.ScopeOpened")
@Label("Scope opened")
@Category({"scope-tracer"})
public final class ScopeOpenedEvent extends Event implements TracedScopeEvent {

  @Label("Scope ID")
  public long scopeId;

  @Label("Scope name")
  public String scopeName;

  @Label("Task ID")
  public long taskId;

  @Label("Thread name")
  public String threadName;

  /**
   * The joiner the scope was opened with (#156): {@code Joiner.<factory>} for one of the JDK's own
   * joiners ({@code Joiner.awaitAllSuccessfulOrThrow}, also for the {@code open} overloads that
   * take no joiner), {@code Joiner.a or Joiner.b} when two factories of the running JDK return one
   * class, and otherwise the joiner's {@link Class#getName() binary class name}, uncut ({@code
   * com.acme.Checkout$FirstWins}), cut at the first {@code /} for a hidden class. Never the
   * producer's own forwarding joiner. {@code TracedScope} and the agent stamp the same value.
   *
   * <p>Nullable: {@code null} when the joiner could not be named, and absent in recordings made
   * before this field was added. Parsers must use {@code event.hasField("joiner")} before reading.
   */
  @Label("Joiner")
  public String joiner;

  /**
   * The timeout the scope was opened with (#66), in nanoseconds, the configured {@code Duration}
   * saturated at {@code Long.MAX_VALUE}; {@code -1} for a zero or negative one, which the JDK
   * accepts; {@code 0} when none was recorded: no timeout, a producer that cannot read it ({@code
   * TracedScope} has no public way to read the configured timeout), or a recording made before this
   * field was added. A JFR primitive cannot be null, so {@code 0} is "none", as {@code
   * callSiteLine} does. Parsers must use {@code event.hasField("timeoutNanos")} before reading.
   */
  @Label("Timeout")
  @Timespan(Timespan.NANOSECONDS)
  public long timeoutNanos;

  /**
   * The {@code scopeId} of the scope whose task opened this one (#241), or {@code 0} when the scope
   * was not opened inside a task of a traced scope. Scope ids start at 1, so {@code 0} is never an
   * id. Read on the opening thread, from the task that is running on it: a thread the task started
   * itself, or a task of a scope the agent's filter dropped, does not carry it.
   *
   * <p>Nullable in effect: absent in recordings made before this field was added, which the
   * analyzer nests by thread id and containment instead. Parsers must use {@code
   * event.hasField("parentScopeId")} before reading.
   */
  @Label("Parent scope ID")
  public long parentScopeId;

  /**
   * The {@code taskId} within {@link #parentScopeId} of the task that opened this scope (#241);
   * {@code 0} when {@link #parentScopeId} is {@code 0}. Absent in recordings made before this field
   * was added; use {@code event.hasField("parentTaskId")} before reading.
   */
  @Label("Parent task ID")
  public long parentTaskId;
}
