package com.ionutbanu.scopetracer.agent;

/**
 * Test-only: leaves a forwarding joiner's handler in {@link AgentState#PENDING_JOINER}, as {@code
 * ScopeConstructorAdvice} does, for any delegate, so {@code ScopeOpenAdvice} can be tested without
 * a JDK {@code Joiner}.
 */
public final class PendingJoiners {

  private PendingJoiners() {}

  /** The handler left pending, forwarding to {@code callerJoiner}. */
  public static CancelRecordingJoiner pending(Object callerJoiner) {
    var handler = new CancelRecordingJoiner(callerJoiner, state -> {});
    AgentState.PENDING_JOINER.set(handler);
    return handler;
  }
}
