package com.ionutbanu.scopetracer.agent;

import java.lang.reflect.Method;

/**
 * The agent's {@code owner-interrupted} and {@code close} causes of {@code ScopeCancelled} (#250),
 * called by {@link com.ionutbanu.scopetracer.agent.advice.ScopeCloseAdvice} at {@code close()}
 * entry, before the JDK's own {@code close()} runs. The JDK cancels a scope in {@code close()} when
 * its {@code join()} did not complete; at that point, on the owner thread, this emits {@code
 * ScopeCancelled} with the reason {@link ScopeState#closeCause()} gives, when the scope's own
 * {@code isCancelled()} is still {@code false} and its once-guard was not taken by another cause.
 * The same rule as {@code TracedScope.close()}, so a recording does not say which producer made it.
 *
 * <p>{@code isCancelled()} is the public method of {@code java.util.concurrent.StructuredTaskScope}
 * found by name once, when this class is first used, so no agent class names a preview API. On a
 * JDK without it nothing is emitted for these causes, and {@link MatcherMissListener} says so when
 * the scope class is transformed. Nor is anything emitted until {@link MatcherMissListener} has
 * seen the {@code join()} advice match the transformed {@code StructuredTaskScopeImpl}: without
 * that hook a {@code join()} that completed would look like none, and {@code close()} after it
 * would be taken for {@code close} before {@code join()}. Public because the advice is inlined into
 * {@code java.util.concurrent}. It never throws.
 */
public final class CloseCancel {

  /** {@code StructuredTaskScope.isCancelled()} on the running JDK; {@code null} when absent. */
  private static final Method IS_CANCELLED = isCancelled();

  /** Whether the transformed scope class has the {@code join()} advice in it. */
  private static volatile boolean joinHooked;

  private CloseCancel() {}

  /** Set by {@link MatcherMissListener} each time it sees {@code StructuredTaskScopeImpl}. */
  static void joinHooked(boolean hooked) {
    joinHooked = hooked;
  }

  private static Method isCancelled() {
    try {
      Class<?> scope = Class.forName("java.util.concurrent.StructuredTaskScope", false, null);
      Method m = scope.getMethod("isCancelled");
      return m.getReturnType() == boolean.class ? m : null;
    } catch (Throwable notThere) {
      return null;
    }
  }

  /** Whether the running JDK's {@code isCancelled()} was found. */
  static boolean available() {
    return IS_CANCELLED != null;
  }

  /**
   * At {@code close()} entry of {@code scope}, whose captured state is {@code state}: emits {@code
   * ScopeCancelled} when the JDK is about to cancel the scope in this {@code close()}.
   */
  public static void atCloseEntry(Object scope, ScopeState state) {
    atCloseEntry(scope, state, IS_CANCELLED, joinHooked);
  }

  /**
   * {@link #atCloseEntry(Object, ScopeState)} with the JDK's hooks given; tests pass missing ones.
   */
  static void atCloseEntry(Object scope, ScopeState state, Method isCancelled, boolean joinHooked) {
    try {
      if (state == null || !joinHooked || isCancelled == null || !state.onOwnerThread()) return;
      String cause = state.closeCause();
      if (cause == null) return;
      if (!Boolean.FALSE.equals(isCancelled.invoke(scope))) return;
      if (!state.claimCancel()) return;
      CancelRecordingJoiner.emit(state, cause);
    } catch (Throwable ignored) {
      // a tracer failure loses the event; close() goes on unchanged
    }
  }
}
