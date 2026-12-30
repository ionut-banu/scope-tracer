package com.ionutbanu.scopetracer.core.events;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;

/**
 * Emitted once when a {@link com.ionutbanu.scopetracer.core.TracedScope} is closed and all of its
 * subtasks have terminated. Scope-level event: {@code taskId} is always {@code 0}.
 *
 * <p>It also says what the owner's {@code join()} did (#399). Only the owner's calls count. A
 * {@code join()} that returned, or threw anything but {@code InterruptedException}, is final: a
 * later call, which the JDK refuses with {@code IllegalStateException}, changes nothing. An
 * interrupted {@code join()} stands until a later one completes, which then replaces it. An {@code
 * InterruptedException} that the joiner's own {@code result()} or {@code timeout()} threw is
 * {@value #JOIN_THREW}, not {@value #JOIN_INTERRUPTED}: the JDK's join is complete by then. {@code
 * TracedScope} and the agent write the same values. No exception message, stack trace or cause is
 * recorded.
 *
 * <pre>{@code
 * for (RecordedEvent e : RecordingFile.readAllEvents(Path.of("trace.jfr"))) {
 *   if (e.getEventType().getName().equals("com.ionutbanu.scopetracer.ScopeClosed")
 *       && e.hasField("joinOutcome")
 *       && ScopeClosedEvent.JOIN_THREW.equals(e.getString("joinOutcome"))) {
 *     System.out.println(e.getString("scopeName") + ": " + e.getString("joinExceptionType"));
 *   }
 * }
 * }</pre>
 */
@Name("com.ionutbanu.scopetracer.ScopeClosed")
@Label("Scope closed")
@Category({"scope-tracer"})
public final class ScopeClosedEvent extends Event implements TracedScopeEvent {

  /** {@link #joinOutcome}: the owner's {@code join()} returned. */
  public static final String JOIN_RETURNED = "returned";

  /**
   * {@link #joinOutcome}: the owner's {@code join()} threw; {@link #joinExceptionType} says what.
   */
  public static final String JOIN_THREW = "threw";

  /**
   * {@link #joinOutcome}: the owner was interrupted in {@code join()} and no later {@code join()}
   * completed.
   */
  public static final String JOIN_INTERRUPTED = "interrupted";

  /** {@link #joinOutcome}: the scope was closed and its owner never called {@code join()}. */
  public static final String JOIN_NOT_CALLED = "not-called";

  @Label("Scope ID")
  public long scopeId;

  @Label("Scope name")
  public String scopeName;

  @Label("Task ID")
  public long taskId;

  @Label("Thread name")
  public String threadName;

  /**
   * What the owner's {@code join()} calls did (#399): {@value #JOIN_RETURNED}, {@value
   * #JOIN_THREW}, {@value #JOIN_INTERRUPTED} or {@value #JOIN_NOT_CALLED}. A later version may add
   * values; a reader treats one it does not know as not recorded.
   *
   * <p>Nullable: {@code null} when the producer does not know, as for a scope its own joiner closed
   * from inside {@code result()} or {@code timeout()}, and absent in recordings made before this
   * field was added; readers use {@code event.hasField("joinOutcome")}.
   */
  @Label("Join outcome")
  public String joinOutcome;

  /**
   * The {@link Class#getName() binary class name} of what {@code join()} threw, when {@link
   * #joinOutcome} is {@value #JOIN_THREW}; {@code null} otherwise. Never the message, which may
   * repeat a task's. Absent in recordings made before this field was added; readers use {@code
   * event.hasField("joinExceptionType")}.
   */
  @Label("Join exception type")
  public String joinExceptionType;

  /**
   * {@code true} when the JDK called the joiner's {@code timeout()}, which it does only from a
   * {@code join()} that found the scope's deadline passed, whether that {@code join()} then
   * returned or threw. {@code false} makes no claim: a scope whose {@code join()} was interrupted
   * or never called can have passed its deadline too. Absent in recordings made before this field
   * was added; readers use {@code event.hasField("joinTimedOut")}.
   */
  @Label("Join timed out")
  public boolean joinTimedOut;
}
