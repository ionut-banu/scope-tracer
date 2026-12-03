package com.ionutbanu.scopetracer.agent.advice;

import com.ionutbanu.scopetracer.agent.AgentState;
import com.ionutbanu.scopetracer.agent.CancelRecordingJoiner;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

/**
 * ByteBuddy {@link Advice} applied to the private {@code StructuredTaskScopeImpl(Joiner,
 * ThreadFactory, String)} constructor. Runs before the constructor body and:
 *
 * <ul>
 *   <li>captures the user-configured scope name (the third argument) into {@link
 *       AgentState#PENDING_SCOPE_NAME};
 *   <li>replaces the joiner (the first argument) with a {@code Joiner} proxy whose handler, a
 *       {@link CancelRecordingJoiner}, forwards to it and emits {@code ScopeCancelled} once the
 *       scope is captured, leaving it in {@link AgentState#PENDING_JOINER} for {@link
 *       ScopeOpenAdvice} to bind or drop. The handler keeps the application's joiner, which {@link
 *       ScopeOpenAdvice} names for {@code ScopeOpened.joiner} once the scope is captured (#156);
 *       nothing is named here.
 * </ul>
 *
 * <p>The name is {@code null} when the user did not call {@code Configuration.withName()} — in that
 * case {@link ScopeOpenAdvice} falls back to the call-site stack-walker name.
 *
 * <p>Thread-safety: {@link AgentState#PENDING_SCOPE_NAME} is a {@link ThreadLocal}, so concurrent
 * scope creations on different threads do not interfere. Nested scope creations on the same thread
 * are fine because each {@code open()} call is sequential — the constructor fires and is consumed
 * by {@link ScopeOpenAdvice} before the next {@code open()} begins.
 */
public final class ScopeConstructorAdvice {

  private ScopeConstructorAdvice() {}

  /**
   * Advice enter handler — fires before the {@code StructuredTaskScopeImpl} constructor body.
   *
   * @param joiner the joiner argument (index 0); replaced by its forwarding joiner. Typed {@code
   *     Object} so this class names no preview API; ByteBuddy casts it back to {@code Joiner}.
   * @param name the scope name argument (index 2); {@code null} when no name was configured.
   */
  @Advice.OnMethodEnter(suppress = Throwable.class)
  public static void onConstruct(
      @Advice.Argument(value = 0, readOnly = false, typing = Assigner.Typing.DYNAMIC) Object joiner,
      @Advice.Argument(2) String name) {
    AgentState.PENDING_SCOPE_NAME.set(name);
    joiner = CancelRecordingJoiner.wrap(joiner);
  }
}
