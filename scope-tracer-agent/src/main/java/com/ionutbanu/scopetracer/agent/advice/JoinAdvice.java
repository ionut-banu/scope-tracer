package com.ionutbanu.scopetracer.agent.advice;

import com.ionutbanu.scopetracer.agent.AgentState;
import net.bytebuddy.asm.Advice;

/**
 * ByteBuddy {@link Advice} applied to {@code StructuredTaskScopeImpl.join()} (#250). Runs after the
 * method body, whether it returned or threw, and records on the scope's {@link
 * com.ionutbanu.scopetracer.agent.ScopeState} what the owner's {@code join()} did ({@link
 * com.ionutbanu.scopetracer.agent.ScopeState#onJoinExit}), so the {@code close()} advice can put it
 * on {@code ScopeClosed} (#399), tell {@code owner-interrupted} from {@code close} and emit nothing
 * after a {@code join()} that completed. Only the class name of what was thrown is kept. It emits
 * no event, and the JDK's return value and exception are left as they are.
 *
 * <p>If the scope is not tracked (filtered, sampled out, or opened before the agent) it does
 * nothing.
 */
public final class JoinAdvice {

  private JoinAdvice() {}

  /**
   * Advice exit handler.
   *
   * @param scope the {@code StructuredTaskScope} instance ({@code this}).
   * @param thrown what {@code join()} threw, {@code null} when it returned.
   */
  @Advice.OnMethodExit(suppress = Throwable.class, onThrowable = Throwable.class)
  public static void onJoin(@Advice.This Object scope, @Advice.Thrown Throwable thrown) {
    var state = AgentState.SCOPE_STATES.get(scope);
    if (state != null) state.onJoinExit(thrown);
  }
}
