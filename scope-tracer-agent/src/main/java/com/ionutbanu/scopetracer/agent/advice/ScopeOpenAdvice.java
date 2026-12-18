package com.ionutbanu.scopetracer.agent.advice;

import com.ionutbanu.scopetracer.agent.AgentState;
import com.ionutbanu.scopetracer.agent.CancelRecordingJoiner;
import com.ionutbanu.scopetracer.agent.CaptureFilter;
import com.ionutbanu.scopetracer.agent.FirstOpenCheck;
import com.ionutbanu.scopetracer.agent.ScopeState;
import com.ionutbanu.scopetracer.agent.TimeoutCause;
import com.ionutbanu.scopetracer.agent.util.JoinerNames;
import com.ionutbanu.scopetracer.agent.util.ScopeNameDeriver;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import java.util.concurrent.atomic.AtomicLong;
import net.bytebuddy.asm.Advice;

/**
 * ByteBuddy {@link Advice} applied to every public static {@code StructuredTaskScope.open} factory
 * method. Runs after {@code open} returns and:
 *
 * <ol>
 *   <li>On the first {@code open} in the JVM, checks that the scope's class is the one the agent
 *       instruments ({@link FirstOpenCheck}, #130). Before the claim and the filter, so a filtered
 *       first scope is checked too; afterwards it costs one volatile read.
 *   <li>Claims the returned scope in {@link AgentState#OPENED_SCOPES}, and returns at once if it is
 *       already there. The JDK's {@code open()} and {@code open(Joiner)} call {@code open(Joiner,
 *       UnaryOperator)}, so the same instance leaves two advised frames; the innermost exits first
 *       and is the only one that goes on. One {@code open} call is therefore one decision and at
 *       most one {@code ScopeOpened}, whichever overloads delegate to which.
 *   <li>Resolves the scope name: prefers the user-configured name captured by {@link
 *       ScopeConstructorAdvice} via {@link AgentState#PENDING_SCOPE_NAME}; falls back to {@link
 *       ScopeNameDeriver} (call-site stack frame) when no name was configured.
 *   <li>Consults {@link AgentState#FILTER}. If the scope is rejected by include/exclude rules or
 *       skipped by the sampler, the advice returns immediately — no {@link ScopeState} is
 *       registered, so all downstream advice (fork, close, completion) become no-ops via their
 *       existing null-state short-circuits. <b>Zero</b> events are emitted for filtered scopes.
 *   <li>Records a {@link ScopeState} in {@link AgentState#SCOPE_STATES} keyed by the new scope
 *       instance, and binds the scope's forwarding joiner ({@link AgentState#PENDING_JOINER}, put
 *       there by {@link ScopeConstructorAdvice}) to it, so it can emit {@code ScopeCancelled}.
 *   <li>Emits a {@code ScopeOpenedEvent} JFR event, whose {@code joiner} names the application's
 *       joiner, the one the forwarding joiner forwards to ({@link JoinerNames}, #156). It is named
 *       only here, after the filter, so a dropped scope costs nothing extra; with no pending joiner
 *       (the constructor advice did not run) the field is {@code null}. Its {@code timeoutNanos}
 *       comes from {@link ScheduleTimeoutAdvice} (#66).
 *   <li>For a scope that is already cancelled, emits {@code ScopeCancelled} with cause {@code
 *       timeout} right after it ({@link TimeoutCause#afterOpened}).
 * </ol>
 */
public final class ScopeOpenAdvice {

  private ScopeOpenAdvice() {}

  /**
   * Advice exit handler — runs after the instrumented {@code open()} method body completes.
   *
   * @param scope the newly created {@code StructuredTaskScope} instance returned by {@code open()}.
   */
  @Advice.OnMethodExit(suppress = Throwable.class)
  public static void onOpen(@Advice.Return Object scope) {
    if (scope == null) return;
    FirstOpenCheck.onOpen(scope);
    // An outer, delegating open frame returning a scope an inner frame already decided on.
    if (!AgentState.OPENED_SCOPES.add(scope)) return;
    // Taken before the filter, so a dropped scope leaves nothing behind for the next one (#66).
    long timeoutNanos = TimeoutCause.takeTimeoutNanos(scope);

    String pending = AgentState.PENDING_SCOPE_NAME.get();
    AgentState.PENDING_SCOPE_NAME.remove();
    CancelRecordingJoiner joiner = AgentState.PENDING_JOINER.get();
    AgentState.PENDING_JOINER.remove();

    CaptureFilter filter = AgentState.FILTER;
    String name;
    String callerPackage;
    // Walk the stack when we need to derive the name OR when package filters are active.
    // For the default (PASSTHROUGH) configuration with a Config-supplied name this stays on
    // the existing fast path: pending != null && !hasPackageRules() ⇒ no stack walk.
    boolean needFrame = pending == null || pending.isBlank() || filter.hasPackageRules();
    if (needFrame) {
      var frame = ScopeNameDeriver.deriveFrame();
      name = (pending != null && !pending.isBlank()) ? pending : frame.displayName();
      callerPackage = frame.callerPackage();
    } else {
      name = pending;
      callerPackage = "";
    }

    if (!filter.shouldCapture(name, callerPackage)) return;

    long scopeId = AgentState.SCOPE_ID_COUNTER.incrementAndGet();
    ScopeState state = new ScopeState(name, scopeId, new AtomicLong());
    AgentState.SCOPE_STATES.put(scope, state);
    // The scope's joiner emits ScopeCancelled only from here on, and never for a dropped scope.
    if (joiner != null) joiner.bind(state);

    ScopeOpenedEvent event = new ScopeOpenedEvent();
    event.scopeId = scopeId;
    event.scopeName = name;
    event.taskId = 0L;
    event.threadName = Thread.currentThread().getName();
    event.joiner = joiner != null ? JoinerNames.name(joiner.callerJoiner()) : null;
    event.timeoutNanos = timeoutNanos;
    long[] parent = AgentState.CURRENT_TASK.get();
    if (parent != null) {
      event.parentScopeId = parent[0];
      event.parentTaskId = parent[1];
    }
    event.commit();
    // A zero or negative timeout can cancel the scope before open() returns, before the timer's
    // hook has a state to claim: the cancel is recorded here instead, after ScopeOpened (#66).
    TimeoutCause.afterOpened(scope, state);
  }
}
