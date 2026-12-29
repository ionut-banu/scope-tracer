package com.ionutbanu.scopetracer.agent.advice;

import com.ionutbanu.scopetracer.agent.AgentState;
import com.ionutbanu.scopetracer.agent.CloseCancel;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import net.bytebuddy.asm.Advice;

/**
 * ByteBuddy {@link Advice} applied to {@code StructuredTaskScope.close()} instance method.
 *
 * <p>Before the method body, on the owner thread: emits {@code ScopeCancelled} with cause {@code
 * owner-interrupted} or {@code close} when the JDK is about to cancel the scope in this {@code
 * close()} ({@link CloseCancel}, #250).
 *
 * <p>After the method body, whether it returned or threw, on the owner thread:
 *
 * <ol>
 *   <li>Emits a {@code ScopeClosedEvent} JFR event, which says what the owner's {@code join()} did
 *       ({@link CloseCancel#joinFields}, #399).
 *   <li>Removes the scope's {@link com.ionutbanu.scopetracer.agent.ScopeState} from {@link
 *       AgentState#SCOPE_STATES}, so a second {@code close()} does nothing.
 * </ol>
 *
 * <p>If the scope is not tracked, or {@code close()} is called from a thread that is not the owner
 * (the JDK throws {@code WrongThreadException} and the scope stays open), both handlers are no-ops.
 */
public final class ScopeCloseAdvice {

  private ScopeCloseAdvice() {}

  /**
   * Advice enter handler — runs before the instrumented {@code close()} method body.
   *
   * @param scope the {@code StructuredTaskScope} instance ({@code this}).
   */
  @Advice.OnMethodEnter(suppress = Throwable.class)
  public static void onCloseEntry(@Advice.This Object scope) {
    var state = AgentState.SCOPE_STATES.get(scope);
    if (state == null) return;
    CloseCancel.atCloseEntry(scope, state);
  }

  /**
   * Advice exit handler — runs after the instrumented {@code close()} method body.
   *
   * @param scope the {@code StructuredTaskScope} instance ({@code this}).
   */
  @Advice.OnMethodExit(suppress = Throwable.class, onThrowable = Throwable.class)
  public static void onClose(@Advice.This Object scope) {
    var state = AgentState.SCOPE_STATES.get(scope);
    if (state == null || !state.onOwnerThread()) return;
    AgentState.SCOPE_STATES.remove(scope);

    ScopeClosedEvent event = new ScopeClosedEvent();
    event.scopeId = state.scopeId();
    event.scopeName = state.name();
    event.taskId = 0L;
    event.threadName = Thread.currentThread().getName();
    CloseCancel.joinFields(event, state);
    event.commit();
  }
}
