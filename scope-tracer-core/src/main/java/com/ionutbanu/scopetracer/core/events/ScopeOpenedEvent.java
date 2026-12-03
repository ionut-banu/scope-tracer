package com.ionutbanu.scopetracer.core.events;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;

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
}
