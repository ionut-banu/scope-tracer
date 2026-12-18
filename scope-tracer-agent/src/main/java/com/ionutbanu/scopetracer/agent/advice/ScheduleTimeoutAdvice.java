package com.ionutbanu.scopetracer.agent.advice;

import com.ionutbanu.scopetracer.agent.TimeoutCause;
import net.bytebuddy.asm.Advice;

/**
 * ByteBuddy {@link Advice} applied to the private {@code StructuredTaskScopeImpl.scheduleTimeout(
 * Duration)} (#66), which {@code open} calls on the owner thread, before it returns, for a scope
 * opened with a timeout. Before the method body it hands the duration to {@link TimeoutCause}, for
 * {@link ScopeOpenAdvice} to put on {@code ScopeOpened}. The parameter is an {@code Object}, so the
 * advice names no JDK type that is not already loaded.
 */
public final class ScheduleTimeoutAdvice {

  private ScheduleTimeoutAdvice() {}

  /**
   * @param scope the scope ({@code this}).
   * @param duration the timeout, a {@code java.time.Duration}.
   */
  @Advice.OnMethodEnter(suppress = Throwable.class)
  public static void onSchedule(@Advice.This Object scope, @Advice.Argument(0) Object duration) {
    TimeoutCause.atSchedule(scope, duration);
  }
}
