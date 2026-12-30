package com.ionutbanu.scopetracer.core.events;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;

/**
 * Emitted once, at most, per scope instance, when the scope is cancelled, with the reason in {@link
 * #cause}. Scope-level event: {@code taskId} is always {@code 0}. The first cause to reach the
 * scope wins; a later one emits nothing.
 *
 * <ul>
 *   <li>{@value #CAUSE_JOINER} (#65): the scope's {@code Joiner} asked to cancel it, the first time
 *       its {@code onFork} or {@code onComplete} returned {@code true}, before that answer is
 *       returned to the JDK, on the thread that called the joiner. A joiner method that throws
 *       emits nothing.
 *   <li>{@value #CAUSE_OWNER_INTERRUPTED} (#250): the JDK cancels the scope in {@code close()}
 *       because the owner's {@code join()} threw {@code InterruptedException} and no later {@code
 *       join()} completed. Committed at {@code close()} entry, on the owner thread, before the
 *       JDK's {@code close()} runs: that is where the JDK cancels, not at the owner's interrupt,
 *       after which the tasks run on uncancelled.
 *   <li>{@value #CAUSE_CLOSE} (#250): the JDK cancels the scope in {@code close()} because {@code
 *       join()} was never called. Committed at {@code close()} entry, on the owner thread.
 *   <li>{@value #CAUSE_TIMEOUT} (#66): the scope's timeout expired and the JDK's timer cancelled
 *       it. Committed by the agent only, on the timer's thread, at the entry of the JDK's {@code
 *       cancel()} and so before the first task is interrupted. {@code TracedScope} has no point
 *       that early (the joiner's {@code timeout()} is called inside {@code join()}, after the
 *       interrupts, and never when {@code join()} is not called), so it emits nothing for a
 *       timeout, as before.
 * </ul>
 *
 * <p>The two {@code close()} causes are emitted exactly when the scope's {@code isCancelled()} is
 * {@code false} at {@code close()} entry and the JDK will cancel it there; never after a {@code
 * join()} that completed, never for a scope already cancelled (by its joiner or its timeout), never
 * for a {@code close()} from a thread that is not the owner, nor for a second {@code close()}.
 *
 * <p>Both {@link com.ionutbanu.scopetracer.core.TracedScope} and the agent emit it by the same
 * rule. To read the moments a scope was cancelled, and why, from a recording:
 *
 * <pre>{@code
 * for (RecordedEvent e : RecordingFile.readAllEvents(Path.of("trace.jfr"))) {
 *   if (e.getEventType().getName().equals("com.ionutbanu.scopetracer.ScopeCancelled")) {
 *     String cause = e.hasField("cause") ? e.getString("cause") : ScopeCancelledEvent.CAUSE_JOINER;
 *     System.out.println(e.getString("scopeName") + " cancelled at " + e.getStartTime() + ": " + cause);
 *   }
 * }
 * }</pre>
 */
@Name("com.ionutbanu.scopetracer.ScopeCancelled")
@Label("Scope cancelled")
@Category({"scope-tracer"})
public final class ScopeCancelledEvent extends Event implements TracedScopeEvent {

  /** {@link #cause}: the scope's joiner asked to cancel it (#65). */
  public static final String CAUSE_JOINER = "joiner";

  /**
   * {@link #cause}: the JDK cancelled the scope in {@code close()} after the owner's {@code join()}
   * threw {@code InterruptedException} and no later one completed (#250).
   */
  public static final String CAUSE_OWNER_INTERRUPTED = "owner-interrupted";

  /**
   * {@link #cause}: the JDK cancelled the scope in {@code close()}, {@code join()} never having
   * been called (#250).
   */
  public static final String CAUSE_CLOSE = "close";

  /**
   * {@link #cause}: the scope's timeout expired and the JDK's timer cancelled it (#66). Only the
   * agent records it.
   */
  public static final String CAUSE_TIMEOUT = "timeout";

  @Label("Scope ID")
  public long scopeId;

  @Label("Scope name")
  public String scopeName;

  @Label("Task ID")
  public long taskId;

  @Label("Thread name")
  public String threadName;

  /**
   * Why the scope was cancelled (#250): {@value #CAUSE_JOINER}, {@value #CAUSE_OWNER_INTERRUPTED},
   * {@value #CAUSE_CLOSE} or {@value #CAUSE_TIMEOUT} (#66). A later version may add values; a
   * reader treats one it does not know as "cancelled, cause unknown".
   *
   * <p>Nullable: absent in recordings made before this field was added, when {@value #CAUSE_JOINER}
   * was the only cause; readers use {@code event.hasField("cause")} and read an absent field as
   * {@value #CAUSE_JOINER}.
   */
  @Label("Cause")
  public String cause;
}
