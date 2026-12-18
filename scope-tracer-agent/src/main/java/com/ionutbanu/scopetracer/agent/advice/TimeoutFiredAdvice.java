package com.ionutbanu.scopetracer.agent.advice;

import com.ionutbanu.scopetracer.agent.AgentState;
import com.ionutbanu.scopetracer.agent.TimeoutCause;
import net.bytebuddy.asm.Advice;

/**
 * ByteBuddy {@link Advice} applied to the timer callback of {@code StructuredTaskScopeImpl}, the
 * synthetic {@code lambda$scheduleTimeout$0} that the JDK's timer runs when a scope's timeout
 * expires (#66). Before the method body, which sets {@code timeoutExpired} and calls {@code
 * cancel()}, which interrupts the tasks, it emits {@code ScopeCancelled} with cause {@code timeout}
 * when the scope is not yet cancelled: the test the JDK itself makes first. It runs on the timer's
 * thread, never assumed to be the owner. See {@link TimeoutCause}.
 */
public final class TimeoutFiredAdvice {

  private TimeoutFiredAdvice() {}

  /**
   * @param scope the scope the callback belongs to ({@code this}).
   */
  @Advice.OnMethodEnter(suppress = Throwable.class)
  public static void onTimeout(@Advice.This Object scope) {
    TimeoutCause.atTimeout(scope, AgentState.SCOPE_STATES.get(scope));
  }
}
