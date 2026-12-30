package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;

/**
 * What the agent puts in place of a plain scope's joiner, as argument 0 of the {@code
 * StructuredTaskScopeImpl} constructor ({@link
 * com.ionutbanu.scopetracer.agent.advice.ScopeConstructorAdvice}): a {@link Proxy} over the JDK's
 * {@code StructuredTaskScope.Joiner} interface, looked up by name at run time, whose invocation
 * handler is this class. It forwards every call to the application's joiner and returns or throws
 * exactly what that joiner did: an exception the joiner throws reaches the JDK as the same object,
 * unwrapped from the {@link InvocationTargetException}. Once the scope is captured ({@link #bind}),
 * the first {@code true} from {@code onFork} or {@code onComplete} emits {@link
 * ScopeCancelledEvent}, cause {@code joiner}, on the calling thread, before that {@code true} is
 * returned to the JDK, unless the scope's once-guard ({@link ScopeState#claimCancel()}, shared with
 * the {@code close()} causes of {@link CloseCancel}, #250) was taken already; a later {@code true},
 * a joiner method that throws, and a scope the filter or the sampler dropped (never bound) emit
 * nothing. The same rule as {@code TracedScope}'s own forwarding joiner, so a recording does not
 * say which producer made it.
 *
 * <p>Why a proxy and not a class implementing {@code Joiner}: {@code Joiner} is a preview API, and
 * javac stamps a class that names one with the preview minor version (0xFFFF) of the JDK that
 * compiled it. An agent built on JDK 27 then could not load that class on JDK 28, and the advice
 * would swallow the {@code UnsupportedClassVersionError} on every scope open. This class names no
 * preview API, so it loads on any JDK; the proxy class is made by the running JDK.
 *
 * <p>A joiner's {@code onFork} or {@code onComplete} that throws a checked exception without
 * declaring it reaches the JDK as {@link java.lang.reflect.UndeclaredThrowableException}, as {@link
 * Proxy} does with any undeclared checked exception; {@code result()} and {@code timeout()} declare
 * {@code Throwable} by erasure, so theirs pass through unchanged.
 *
 * <p>Emission never changes the answer: a failure while emitting loses the event and nothing else.
 */
public final class CancelRecordingJoiner implements InvocationHandler {

  /** {@code StructuredTaskScope.Joiner} on the running JDK; {@code null} when it has none. */
  private static final Class<?> JOINER = joinerInterface();

  private final Object delegate;
  private final Consumer<ScopeState> emitter;

  /** The captured scope's state; {@code null} until bound, and forever for a dropped scope. */
  private volatile ScopeState state;

  /** {@code emitter} commits the event; a test passes one that throws. */
  CancelRecordingJoiner(Object delegate, Consumer<ScopeState> emitter) {
    this.delegate = delegate;
    this.emitter = emitter;
  }

  private static Class<?> joinerInterface() {
    try {
      return Class.forName("java.util.concurrent.StructuredTaskScope$Joiner", false, null);
    } catch (Throwable notThere) {
      return null;
    }
  }

  /**
   * What the constructor advice calls with the constructor's joiner argument: a proxy that forwards
   * to it, its handler left in {@link AgentState#PENDING_JOINER} for {@code ScopeOpenAdvice} to
   * bind; {@code joiner} itself when it is {@code null}, not a {@code Joiner}, or the running JDK
   * has no {@code Joiner}.
   */
  public static Object wrap(Object joiner) {
    Class<?> type = JOINER;
    if (type == null || !type.isInstance(joiner)) return joiner;
    var handler = new CancelRecordingJoiner(joiner, CancelRecordingJoiner::emit);
    AgentState.PENDING_JOINER.set(handler);
    return handler.proxy();
  }

  /** A {@code Joiner} proxy whose calls this handler answers. */
  Object proxy() {
    return Proxy.newProxyInstance(JOINER.getClassLoader(), new Class<?>[] {JOINER}, this);
  }

  /**
   * The application's joiner, the one the constructor received and this handler forwards to: what
   * {@code ScopeOpenAdvice} names in {@code ScopeOpened.joiner} (#156), never the proxy itself.
   */
  public Object callerJoiner() {
    return delegate;
  }

  /** Called by {@code ScopeOpenAdvice} once the scope is captured, before any fork. */
  public void bind(ScopeState state) {
    this.state = state;
  }

  @Override
  public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
    if (method.getDeclaringClass() == Object.class) {
      return switch (method.getName()) {
        case "equals" -> proxy == args[0];
        case "hashCode" -> System.identityHashCode(proxy);
        default -> delegate.toString();
      };
    }
    // result() and timeout() end the owner's join(), and a call to timeout() is what says that the
    // deadline had passed (#399). Told to the scope's state, if it was captured.
    ScopeState s = state;
    boolean timeout = method.getName().equals("timeout");
    boolean answers = s != null && (timeout || method.getName().equals("result"));
    Object answer;
    if (answers) s.join().answering(timeout);
    try {
      answer = method.invoke(delegate, args);
    } catch (InvocationTargetException e) {
      throw e.getCause();
    } finally {
      if (answers) s.join().answered();
    }
    if (Boolean.TRUE.equals(answer)
        && (method.getName().equals("onFork") || method.getName().equals("onComplete"))) {
      recordCancel();
    }
    return answer;
  }

  private void recordCancel() {
    try {
      ScopeState s = state;
      // the scope's own guard, shared with the close() causes (#250)
      if (s == null || !s.claimCancel()) return;
      emitter.accept(s);
    } catch (Throwable ignored) {
      // a tracer failure loses the event; the joiner's answer is returned unchanged
    }
  }

  private static void emit(ScopeState s) {
    emit(s, ScopeCancelledEvent.CAUSE_JOINER);
  }

  /**
   * Commits {@code ScopeCancelled} for {@code s} with {@code cause}, on the calling thread. The
   * caller has taken the scope's once-guard ({@link ScopeState#claimCancel()}).
   */
  static void emit(ScopeState s, String cause) {
    ScopeCancelledEvent event = new ScopeCancelledEvent();
    event.scopeId = s.scopeId();
    event.scopeName = s.name();
    event.taskId = 0L;
    event.threadName = Thread.currentThread().getName();
    event.cause = cause;
    event.commit();
  }
}
