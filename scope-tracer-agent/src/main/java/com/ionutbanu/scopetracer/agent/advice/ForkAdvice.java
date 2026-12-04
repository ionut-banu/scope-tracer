package com.ionutbanu.scopetracer.agent.advice;

import com.ionutbanu.scopetracer.agent.AgentState;
import com.ionutbanu.scopetracer.agent.ScopeState;
import com.ionutbanu.scopetracer.agent.TracingCallable;
import com.ionutbanu.scopetracer.agent.util.TaskNameDeriver;
import com.ionutbanu.scopetracer.core.events.TaskForkedEvent;
import java.util.concurrent.Callable;
import net.bytebuddy.asm.Advice;

/**
 * ByteBuddy {@link Advice} applied to {@code StructuredTaskScope.fork(Callable)} instance method.
 *
 * <p>Before the instrumented method body:
 *
 * <ol>
 *   <li>Assigns the next task ID from the scope's {@link
 *       com.ionutbanu.scopetracer.agent.ScopeState#taskCounter()}.
 *   <li>Builds a {@code TaskForkedEvent} on the calling (owner) thread, with the task label and the
 *       {@code callSite*} fields derived by {@link TaskNameDeriver} from one stack walk, by the
 *       same rule {@code TracedScope} uses, and begins it: its {@code startTime} is taken before
 *       the JDK calls {@code onFork} or starts the task. When no call site can be derived the label
 *       and the three fields stay {@code null} / {@code 0}.
 *   <li>Replaces the user-supplied {@link Callable} argument with a {@link TracingCallable} that
 *       will emit the task-completion event ({@code TaskSucceeded}, {@code TaskFailed}, or {@code
 *       TaskCancelled}) when the task finishes on its virtual thread.
 * </ol>
 *
 * <p>After it: commits the event when {@code fork()} returned, and when it threw (a non-owner,
 * after {@code join()}, a thread factory returning {@code null}) commits nothing and gives the task
 * ID back, since the JDK made no subtask (#91), as {@code TracedScope} does.
 *
 * <p>If the scope is not tracked (e.g. the scope was created before the agent was loaded), the
 * original callable is left unchanged and no events are emitted.
 */
public final class ForkAdvice {

  private ForkAdvice() {}

  /**
   * Advice enter handler — runs before the instrumented {@code fork()} method body. Replaces the
   * {@code task} argument with a {@link TracingCallable} wrapper when the scope is tracked.
   *
   * @param scope the {@code StructuredTaskScope} instance ({@code this}).
   * @param task the user-supplied callable; reassigned to a {@link TracingCallable} if the scope is
   *     tracked.
   * @return the begun, uncommitted {@code TaskForkedEvent}, or {@code null} when the scope is not
   *     tracked. Typed {@code Object}, as the exit handler's parameter is: ByteBuddy resolves the
   *     advice methods' signatures when the agent starts, and a {@code jdk.jfr.Event} subtype there
   *     would stop the agent from instrumenting at all on a JVM without the {@code jdk.jfr} module.
   */
  @Advice.OnMethodEnter(suppress = Throwable.class)
  public static Object onFork(
      @Advice.This Object scope, @Advice.Argument(value = 0, readOnly = false) Callable task) {
    ScopeState state = AgentState.SCOPE_STATES.get(scope);
    if (state == null) return null;

    long taskId = state.nextTaskId();
    // One stack walk gives both the label and the call site, as in TracedScope.
    TaskNameDeriver.CallSite callSite = TaskNameDeriver.deriveCallSite(task);

    TaskForkedEvent event = new TaskForkedEvent();
    event.scopeId = state.scopeId();
    event.scopeName = state.name();
    event.taskId = taskId;
    event.taskName = TaskNameDeriver.format(callSite);
    event.threadName = Thread.currentThread().getName();
    if (callSite != null) {
      event.callSiteClassName = callSite.className();
      event.callSiteMethodName = callSite.methodName();
      event.callSiteLine = callSite.line();
    }
    event.begin();

    task = new TracingCallable<>(task, scope, state.name(), state.scopeId(), taskId);
    return event;
  }

  /**
   * Advice exit handler — runs after the instrumented {@code fork()} method body, also when it
   * threw.
   *
   * @param scope the {@code StructuredTaskScope} instance ({@code this}).
   * @param forked what {@link #onFork} returned, a {@code TaskForkedEvent}; {@code null} when the
   *     scope is not tracked or the enter handler failed.
   * @param thrown what {@code fork()} threw, or {@code null} if it returned a subtask.
   */
  @Advice.OnMethodExit(suppress = Throwable.class, onThrowable = Throwable.class)
  public static void onForkExit(
      @Advice.This Object scope, @Advice.Enter Object forked, @Advice.Thrown Throwable thrown) {
    if (forked == null) return;
    TaskForkedEvent event = (TaskForkedEvent) forked;
    if (thrown == null) {
      event.commit();
      return;
    }
    ScopeState state = AgentState.SCOPE_STATES.get(scope);
    if (state != null) state.releaseTaskId(event.taskId);
  }
}
