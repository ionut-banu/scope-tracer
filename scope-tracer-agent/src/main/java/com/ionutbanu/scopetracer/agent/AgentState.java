package com.ionutbanu.scopetracer.agent;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Singleton holder for agent-wide state. Uses {@link WeakHashMap} so that GC can collect scope and
 * subtask instances once they are no longer reachable by application code.
 *
 * <p>This class must be accessible from the bootstrap classloader (it is shaded into the agent
 * fat-jar which is listed on {@code Boot-Class-Path}).
 */
public final class AgentState {

  private AgentState() {}

  /**
   * Global scope-ID counter. Each instrumented {@code StructuredTaskScope} instance gets a unique
   * monotonic ID that is stamped on every JFR event it emits. This eliminates name-based collisions
   * in the parser when two scopes share the same derived name and open concurrently.
   */
  public static final AtomicLong SCOPE_ID_COUNTER = new AtomicLong();

  /**
   * Maps a live {@code StructuredTaskScope} instance to its {@link ScopeState}. Entry is removed
   * when the scope's {@code close()} exits.
   */
  public static final Map<Object, ScopeState> SCOPE_STATES =
      Collections.synchronizedMap(new WeakHashMap<>());

  /**
   * Every {@code StructuredTaskScope} instance {@link
   * com.ionutbanu.scopetracer.agent.advice.ScopeOpenAdvice} has made its one decision on, captured
   * or filtered out. The advice is woven into every public static {@code open} overload, and an
   * overload that delegates to another one returns the same instance through each of their frames,
   * so the advice runs once per frame; only the first run, the one that adds the instance here,
   * filters, names and emits. Weakly keyed by identity, so an entry goes when its scope does.
   */
  public static final Set<Object> OPENED_SCOPES =
      Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));

  /**
   * Carries the user-configured scope name (from {@code Configuration.withName()}) from the {@code
   * StructuredTaskScopeImpl} constructor advice to {@code ScopeOpenAdvice}. Set by {@link
   * com.ionutbanu.scopetracer.agent.advice.ScopeConstructorAdvice} and consumed (then cleared) by
   * {@link com.ionutbanu.scopetracer.agent.advice.ScopeOpenAdvice}.
   *
   * <p>{@code null} means no name was configured; the open advice falls back to {@link
   * com.ionutbanu.scopetracer.agent.util.ScopeNameDeriver}.
   */
  public static final ThreadLocal<String> PENDING_SCOPE_NAME = new ThreadLocal<>();

  /**
   * Carries the handler of the forwarding joiner proxy the {@code StructuredTaskScopeImpl}
   * constructor advice put in place of the application's ({@link CancelRecordingJoiner#wrap}) to
   * {@code ScopeOpenAdvice}, which binds it to the scope's {@link ScopeState} when the scope is
   * captured, and clears it either way. A joiner left unbound emits nothing.
   */
  public static final ThreadLocal<CancelRecordingJoiner> PENDING_JOINER = new ThreadLocal<>();

  /**
   * The traced task running on this thread, as {@code {scopeId, taskId}} (#241). Set by {@link
   * TracingCallable} around the task body; read by the open advice, which stamps it on {@code
   * ScopeOpened} as the parent, so a scope opened inside a task is nested under it whether or not
   * the task ever completes. Absent on a thread that runs no traced task.
   */
  public static final ThreadLocal<long[]> CURRENT_TASK = new ThreadLocal<>();

  /**
   * Capture filter applied at scope-open time. Populated from parsed agent arguments by {@link
   * ScopeTracerAgent#premain(String, java.lang.instrument.Instrumentation)}. Read once per scope
   * opening by {@link com.ionutbanu.scopetracer.agent.advice.ScopeOpenAdvice}.
   *
   * <p>Default is {@link CaptureFilter#PASSTHROUGH} — every scope captured.
   */
  public static volatile CaptureFilter FILTER = CaptureFilter.PASSTHROUGH;
}
