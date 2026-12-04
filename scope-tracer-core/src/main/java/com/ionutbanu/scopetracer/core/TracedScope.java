package com.ionutbanu.scopetracer.core;

import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import com.ionutbanu.scopetracer.core.events.TaskCancelledEvent;
import com.ionutbanu.scopetracer.core.events.TaskFailedEvent;
import com.ionutbanu.scopetracer.core.events.TaskForkedEvent;
import com.ionutbanu.scopetracer.core.events.TaskSucceededEvent;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Configuration;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;

/**
 * A {@link StructuredTaskScope} wrapper that records each lifecycle moment of the scope and its
 * forked tasks as JFR events. The joiner controls how subtask results are combined, what {@link
 * #join()} returns and which exception it throws; the default is {@link
 * Joiner#awaitAllSuccessfulOrThrow()}, whose {@code join()} throws {@link ExecutionException}.
 *
 * <p>{@code TracedScope} mirrors {@link StructuredTaskScope}'s public API: the same type parameters
 * {@code <T, R, R_X>}, the same four static {@code open} factories with a leading {@code String
 * name}, and the same instance methods with the same signatures. Replacing {@code
 * StructuredTaskScope.open(...)} with {@code TracedScope.open("name", ...)} compiles and behaves
 * the same; the only difference is the events. It adds {@link #fork(String, Callable)}, which
 * labels a task, and {@link #name()}.
 *
 * <p>Seven event types are emitted (see {@code com.ionutbanu.scopetracer.core.events}): scope
 * opened, task forked, task succeeded, task failed, task cancelled, scope cancelled, scope closed.
 * "Scope cancelled" is emitted at most once per scope, with its cause: {@code joiner} on the thread
 * that called the joiner, the first time the joiner's {@code onFork} or {@code onComplete} returns
 * {@code true}; {@code owner-interrupted} or {@code close} at {@link #close()} entry, on the owner
 * thread, when the JDK is about to cancel the scope there because {@code join()} threw {@code
 * InterruptedException} or was never called. A scope cancelled by its timeout has none. The joiner
 * given to {@code open} is called through a forwarding joiner that returns and throws exactly what
 * it does. "Scope opened" also names that joiner in its {@code joiner} field: {@code
 * Joiner.<factory>} for one of the JDK's own ({@code Joiner.awaitAllSuccessfulOrThrow} for the
 * factories that take none), otherwise its binary class name. Every event carries:
 *
 * <ul>
 *   <li>{@code scopeId} — a globally unique monotonic id per scope instance; the primary key used
 *       by the parser to correlate events even when multiple scopes share the same name,
 *   <li>{@code scopeName} — the {@code name} argument given to {@code open},
 *   <li>{@code taskId} — a per-scope monotonic id starting at 1 ({@code 0} on scope-level events),
 *   <li>{@code threadName} — the carrier/virtual thread that produced the event.
 * </ul>
 *
 * Timestamps are recorded by JFR itself via {@code Event.startTime}.
 *
 * <h2>The name and the configuration</h2>
 *
 * <p>Every factory takes a {@code name}, which must be non-null and non-blank; otherwise {@code
 * open} throws {@link IllegalArgumentException} before anything is opened or emitted. The
 * underlying scope is configured with {@code withName(name)} and a virtual-thread factory first,
 * and the caller's configuration function, if any, is applied to that result, so whatever it sets
 * (a thread factory, a timeout, even a different {@code withName}) takes effect exactly as on a
 * plain scope. Every event carries the {@code name} argument as {@code scopeName}, whatever the
 * configuration function does.
 *
 * <h2>Default joiner — fail-fast on first failure</h2>
 *
 * <pre>{@code
 * try (var scope = TracedScope.open("checkout-flow")) {
 *   Subtask<Quote> pricing = scope.fork(() -> pricingService.quote(cart));
 *   Subtask<Reservation> inventory = scope.fork(() -> inventoryService.reserve(cart));
 *   scope.join(); // throws ExecutionException if either subtask failed
 *   return new Checkout(pricing.get(), inventory.get());
 * }
 * }</pre>
 *
 * <h2>Custom joiner — race to first success</h2>
 *
 * <pre>{@code
 * try (var scope = TracedScope.open("service-race", Joiner.<Response>anySuccessfulOrThrow())) {
 *   scope.fork(() -> primaryService.call(request));
 *   scope.fork(() -> fallbackService.call(request));
 *   Response first = scope.join(); // first successful result; losers are cancelled
 * }
 * }</pre>
 *
 * <h2>Custom joiner — collect all results</h2>
 *
 * <pre>{@code
 * try (var scope = TracedScope.open("fan-out", Joiner.<Response>allSuccessfulOrThrow())) {
 *   scope.fork(() -> serviceA.call());
 *   scope.fork(() -> serviceB.call());
 *   List<Response> results = scope.join(); // all results, in the order they were forked
 * }
 * }</pre>
 *
 * <h2>Custom joiner — wait for every task, whatever its outcome</h2>
 *
 * <pre>{@code
 * try (var scope = TracedScope.open("best-effort", Joiner.<Response>allUntil(s -> false))) {
 *   scope.fork(() -> serviceA.call());
 *   scope.fork(() -> serviceB.call());
 *   List<Subtask<Response>> subtasks = scope.join(); // never throws for a failed subtask
 * }
 * }</pre>
 *
 * <h2>Configuration — a timeout</h2>
 *
 * <pre>{@code
 * try (var scope = TracedScope.open("deadline", cfg -> cfg.withTimeout(Duration.ofSeconds(5)))) {
 *   Subtask<Quote> quote = scope.fork(() -> pricingService.quote(cart));
 *   scope.join(); // throws if the timeout expires first
 *   return quote.get();
 * }
 * }</pre>
 *
 * <p>Instances are not thread-safe beyond the guarantees of {@link StructuredTaskScope}: {@link
 * #fork} may be called from the owner thread or any active subtask of this scope; {@link #join} and
 * {@link #close} are owner-only.
 *
 * @param <T> the result type of the tasks forked in the scope, as in {@link StructuredTaskScope}:
 *     the joiner accepts {@code Subtask<? extends T>} and {@link #fork} returns a {@code
 *     Subtask<U>} for some {@code U extends T}.
 * @param <R> the result type produced by the joiner on {@link #join()}.
 * @param <R_X> the exception type {@link #join()} throws when the joiner's outcome is an exception,
 *     as in {@link StructuredTaskScope}; {@link ExecutionException} for the built-in joiners.
 */
public final class TracedScope<T, R, R_X extends Throwable> implements AutoCloseable {

  /** Global counter; each new {@code TracedScope} instance gets a unique monotonic ID. */
  private static final AtomicLong SCOPE_ID_COUNTER = new AtomicLong();

  /**
   * The task running on this thread, as {@code {scopeId, taskId}}, for the scope it opens (#241).
   * Set around the task body in {@code doFork}, so a scope opened inside a task names that task on
   * its {@code ScopeOpened} whether or not the task ever completes.
   */
  private static final ThreadLocal<long[]> CURRENT_TASK = new ThreadLocal<>();

  private final String name;
  private final long scopeId;
  private final StructuredTaskScope<T, R, R_X> scope;
  private final CancelRecordingJoiner recording;
  private final AtomicLong taskIdCounter = new AtomicLong();

  /** The thread that opened the scope, its owner: the only one whose join and close count. */
  private final Thread owner;

  /** Owner-only state (#250): set by the owner's {@link #join()} and {@link #close()}. */
  private volatile boolean closed;

  private volatile boolean joinCalled;
  private volatile boolean joinInterrupted;

  // ---- Static factories: StructuredTaskScope's four, each with a leading name -------------

  /**
   * Opens a traced scope with the given name, joiner and configuration function. Mirrors {@link
   * StructuredTaskScope#open(Joiner, UnaryOperator)}.
   *
   * <p>The underlying scope's configuration is {@code withName(name)} and a virtual-thread factory,
   * with {@code configFunction} applied to it, so a thread factory, a timeout or a name set by the
   * function takes effect as on a plain scope. Events carry {@code name} as {@code scopeName}.
   *
   * <pre>{@code
   * try (var scope =
   *     TracedScope.open(
   *         "race",
   *         Joiner.<Response>anySuccessfulOrThrow(),
   *         cfg -> cfg.withThreadFactory(factory))) {
   *   scope.fork(() -> primaryService.call(request));
   *   scope.fork(() -> fallbackService.call(request));
   *   Response first = scope.join();
   * }
   * }</pre>
   *
   * @param <T> the result type of the tasks forked in the scope.
   * @param <R> the result type produced by the joiner.
   * @param <R_X> the exception type {@link #join()} throws when the joiner's outcome is an
   *     exception.
   * @param name scope name, recorded on every event; must be non-null and non-blank.
   * @param joiner the joiner to use; must be non-null.
   * @param configFunction a function applied to the scope's configuration; must be non-null.
   * @return a new open {@code TracedScope}.
   * @throws IllegalArgumentException if {@code name} is null or blank.
   * @throws NullPointerException if {@code joiner} or {@code configFunction} is null.
   */
  public static <T, R, R_X extends Throwable> TracedScope<T, R, R_X> open(
      String name,
      Joiner<? super T, ? extends R, R_X> joiner,
      UnaryOperator<Configuration> configFunction) {
    requireName(name);
    // The JDK's own order: the joiner is checked first, then the function is applied.
    Objects.requireNonNull(joiner);
    Objects.requireNonNull(configFunction);
    // Named here, while the caller's joiner is still at hand: the JDK only ever sees the wrapper.
    String joinerName = JoinerNames.name(joiner);
    // The JDK gets a joiner that forwards to the caller's and emits ScopeCancelled the first time
    // it asks to cancel the scope. It is raw (see CancelRecordingJoiner); the scope's types are
    // the caller's joiner's.
    var recording = new CancelRecordingJoiner(joiner, name);
    @SuppressWarnings("unchecked")
    Joiner<? super T, ? extends R, R_X> forwarding = recording;
    StructuredTaskScope<T, R, R_X> scope =
        StructuredTaskScope.open(
            forwarding,
            cfg ->
                configFunction.apply(
                    cfg.withName(name).withThreadFactory(Thread.ofVirtual().factory())));
    var traced = new TracedScope<>(name, scope, recording, joinerName);
    recording.bind(traced.scopeId);
    return traced;
  }

  /**
   * Opens a traced scope with the given name and joiner, on virtual threads. Mirrors {@link
   * StructuredTaskScope#open(Joiner)}. The joiner controls how {@link #join()} waits for subtasks,
   * what value it returns and which exception it throws.
   *
   * <pre>{@code
   * try (var scope = TracedScope.open("race", Joiner.<Response>anySuccessfulOrThrow())) {
   *   scope.fork(() -> primaryService.call(request));
   *   scope.fork(() -> fallbackService.call(request));
   *   Response first = scope.join();
   * }
   * }</pre>
   *
   * @param <T> the result type of the tasks forked in the scope.
   * @param <R> the result type produced by the joiner.
   * @param <R_X> the exception type {@link #join()} throws when the joiner's outcome is an
   *     exception.
   * @param name scope name, recorded on every event; must be non-null and non-blank.
   * @param joiner the joiner to use; must be non-null.
   * @return a new open {@code TracedScope}.
   * @throws IllegalArgumentException if {@code name} is null or blank.
   * @throws NullPointerException if {@code joiner} is null.
   */
  public static <T, R, R_X extends Throwable> TracedScope<T, R, R_X> open(
      String name, Joiner<? super T, ? extends R, R_X> joiner) {
    return open(name, joiner, UnaryOperator.identity());
  }

  /**
   * Opens a traced scope with the given name and configuration function, using {@link
   * Joiner#awaitAllSuccessfulOrThrow()}. Mirrors {@link StructuredTaskScope#open(UnaryOperator)}.
   * {@link #join()} throws {@link ExecutionException} if any subtask fails.
   *
   * <pre>{@code
   * try (var scope =
   *     TracedScope.open("checkout", cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
   *   Subtask<Quote> quote = scope.fork(() -> pricingService.quote(cart));
   *   scope.join();
   *   return quote.get();
   * }
   * }</pre>
   *
   * @param <T> the result type of the tasks forked in the scope.
   * @param name scope name, recorded on every event; must be non-null and non-blank.
   * @param configFunction a function applied to the scope's configuration; must be non-null.
   * @return a new open {@code TracedScope<T, Void, ExecutionException>}.
   * @throws IllegalArgumentException if {@code name} is null or blank.
   * @throws NullPointerException if {@code configFunction} is null.
   */
  public static <T> TracedScope<T, Void, ExecutionException> open(
      String name, UnaryOperator<Configuration> configFunction) {
    return open(name, Joiner.<T>awaitAllSuccessfulOrThrow(), configFunction);
  }

  /**
   * Opens a traced scope with the given name, on virtual threads, using {@link
   * Joiner#awaitAllSuccessfulOrThrow()}. Mirrors {@link StructuredTaskScope#open()}. {@link
   * #join()} throws {@link ExecutionException} if any subtask fails.
   *
   * <pre>{@code
   * try (var scope = TracedScope.open("checkout")) {
   *   Subtask<Quote> quote = scope.fork(() -> pricingService.quote(cart));
   *   scope.join();
   *   return quote.get();
   * }
   * }</pre>
   *
   * @param <T> the result type of the tasks forked in the scope.
   * @param name scope name, recorded on every event; must be non-null and non-blank.
   * @return a new open {@code TracedScope<T, Void, ExecutionException>}.
   * @throws IllegalArgumentException if {@code name} is null or blank.
   */
  public static <T> TracedScope<T, Void, ExecutionException> open(String name) {
    return open(name, Joiner.<T>awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
  }

  private static void requireName(String name) {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must be non-null and non-blank");
    }
  }

  // ---- The one constructor: private, called once the underlying scope is open ------------

  private TracedScope(
      String name,
      StructuredTaskScope<T, R, R_X> scope,
      CancelRecordingJoiner recording,
      String joinerName) {
    this.name = name;
    this.scope = scope;
    this.recording = recording;
    this.owner = Thread.currentThread();
    this.scopeId = SCOPE_ID_COUNTER.incrementAndGet();
    var event = new ScopeOpenedEvent();
    event.scopeId = this.scopeId;
    event.scopeName = name;
    event.taskId = 0L;
    event.threadName = Thread.currentThread().getName();
    event.joiner = joinerName;
    long[] parent = CURRENT_TASK.get();
    if (parent != null) {
      event.parentScopeId = parent[0];
      event.parentTaskId = parent[1];
    }
    event.commit();
  }

  // ---- Instance methods ----------------------------------------------------------------

  /**
   * Returns the {@code name} given to {@code open}, the {@code scopeName} of every event this scope
   * emits.
   *
   * <pre>{@code
   * try (var scope = TracedScope.open("checkout")) {
   *   String name = scope.name(); // "checkout"
   *   scope.join();
   * }
   * }</pre>
   *
   * @return the scope name. Never null or blank.
   */
  public String name() {
    return name;
  }

  /**
   * Forks a value-returning task into the scope. Mirrors {@link
   * StructuredTaskScope#fork(Callable)}. Emits a "task forked" JFR event on the calling thread, and
   * exactly one of "task succeeded", "task failed", or "task cancelled" on the task's own thread
   * when it terminates.
   *
   * <p>The forked event is stamped with an auto-derived task label: the {@link Callable}'s simple
   * class name when {@code task} is a real user class, or {@code SimpleClass#method:line} of the
   * call site otherwise (e.g. {@code "OrderService#checkout:42"} for a lambda forked inside that
   * method). For full control over the label use {@link #fork(String, Callable)}.
   *
   * <p>"Task cancelled" is reported when the task ends with {@link InterruptedException} after the
   * scope was cancelled (a sibling failed, the joiner cancelled, a timeout, {@code close()} before
   * {@code join()}). Any other throw is "task failed", an {@link Error} and the task's own {@code
   * InterruptedException} in a scope nobody cancelled included, as the JDK reports it. A {@code
   * fork} that throws (after {@code join()}, from a thread that is not the owner, a thread factory
   * that returns {@code null}) emits nothing: the "task forked" event is committed only once the
   * underlying {@code fork} has returned.
   *
   * <pre>{@code
   * try (var scope = TracedScope.open("lookup")) {
   *   Subtask<Quote> quote = scope.fork(() -> pricingService.quote(cart));
   *   scope.join();
   *   return quote.get();
   * }
   * }</pre>
   *
   * @param task the callable to run as a structured subtask; must be non-null.
   * @param <U> result type of the subtask, a subtype of the scope's {@code T}.
   * @return a {@link Subtask} handle whose value is observable after {@link #join()}.
   * @throws NullPointerException if {@code task} is null; nothing is emitted.
   */
  public <U extends T> Subtask<U> fork(Callable<? extends U> task) {
    Objects.requireNonNull(task);
    var callSite = TaskNameDeriver.deriveCallSite(task);
    return doFork(TaskNameDeriver.format(callSite), task, callSite);
  }

  /**
   * Forks a task that returns no result into the scope. Mirrors {@link
   * StructuredTaskScope#fork(Runnable)}: the subtask's result is {@code null}. Traced like {@link
   * #fork(Callable)}: a "task forked" event, then exactly one of "task succeeded", "task failed" or
   * "task cancelled".
   *
   * <p>The label and call site are always those of the calling frame, {@code
   * SimpleClass#method:line}, also when {@code task} is a named {@link Runnable} class. That is
   * what the agent records for a plain scope's {@code fork(Runnable)}, which hands the agent only
   * the JDK's own wrapper around the {@code Runnable}, and both producers stamp the same call site.
   *
   * <pre>{@code
   * try (var scope = TracedScope.open("notify")) {
   *   scope.fork(() -> auditLog.record(cart));
   *   scope.join();
   * }
   * }</pre>
   *
   * @param task the runnable to run as a structured subtask; must be non-null.
   * @param <U> result type of the subtask, a subtype of the scope's {@code T}; its value is {@code
   *     null}.
   * @return a {@link Subtask} handle whose value, {@code null}, is observable after {@link
   *     #join()}.
   * @throws NullPointerException if {@code task} is null; nothing is emitted.
   */
  public <U extends T> Subtask<U> fork(Runnable task) {
    Objects.requireNonNull(task);
    // What StructuredTaskScope.fork(Runnable) does: run the task, the result is null. The call
    // site is derived from this wrapper, as the agent derives it from the JDK's, so it is the
    // calling frame whatever the Runnable's class.
    Callable<U> callable =
        () -> {
          task.run();
          return null;
        };
    var callSite = TaskNameDeriver.deriveCallSite(callable);
    return doFork(TaskNameDeriver.format(callSite), callable, callSite);
  }

  /**
   * Forks a value-returning task into the scope with an explicit human-readable label. Not in
   * {@link StructuredTaskScope}; otherwise the same as {@link #fork(Callable)}.
   *
   * <p>The label appears in the rendered HTML report next to the per-scope task index. Use this
   * overload when the auto-derived label from {@link #fork(Callable)} (the lambda's enclosing
   * method name, e.g. {@code OrderService#checkout:42}) is less informative than the operation name
   * the task represents (e.g. {@code "findUser"}).
   *
   * <p>The fork's source location (class, enclosing method, and line) is captured independently of
   * this label and is unaffected by it — tooling such as the IntelliJ plugin's click-to-source
   * navigation uses it directly, so supplying an explicit label never loses navigability.
   *
   * <pre>{@code
   * try (var scope = TracedScope.open("checkout")) {
   *   Subtask<User> user = scope.fork("findUser", () -> userService.findById(id));
   *   Subtask<Cart> cart = scope.fork("loadCart", () -> cartService.load(id));
   *   scope.join();
   *   return new Session(user.get(), cart.get());
   * }
   * }</pre>
   *
   * @param taskName label for the task; may be {@code null} or blank, in which case the report
   *     falls back to the per-scope index.
   * @param task the callable to run as a structured subtask; must be non-null.
   * @param <U> result type of the subtask, a subtype of the scope's {@code T}.
   * @return a {@link Subtask} handle whose value is observable after {@link #join()}.
   * @throws NullPointerException if {@code task} is null; nothing is emitted.
   */
  public <U extends T> Subtask<U> fork(String taskName, Callable<? extends U> task) {
    Objects.requireNonNull(task);
    return doFork(taskName, task, TaskNameDeriver.deriveCallSite(task));
  }

  private <U extends T> Subtask<U> doFork(
      String taskName, Callable<? extends U> task, TaskNameDeriver.CallSiteInfo callSite) {
    long id = taskIdCounter.incrementAndGet();

    var forked = new TaskForkedEvent();
    forked.scopeId = this.scopeId;
    forked.scopeName = name;
    forked.taskId = id;
    forked.taskName = taskName;
    forked.threadName = Thread.currentThread().getName();
    if (callSite != null) {
      forked.callSiteClassName = callSite.className();
      forked.callSiteMethodName = callSite.methodName();
      forked.callSiteLine = callSite.line();
    }
    // begin() takes the startTime now, before the JDK's fork() runs onFork or starts the task, so
    // it precedes the onFork's ScopeCancelled (#260) and the task's completion; the event is
    // committed only once fork() returned, so a fork the JDK refused records nothing (#91).
    forked.begin();

    // The wrapper returns and throws exactly what the task did, and leaves the interrupt flag as
    // the task left it, which Joiner.onComplete then sees on this thread (#90). A failure while
    // emitting loses that event only.
    Subtask<U> subtask;
    try {
      subtask =
          scope.fork(
              () -> {
                // The task this thread runs, for a scope it opens (#241); restored even when the
                // task throws.
                long[] outer = CURRENT_TASK.get();
                CURRENT_TASK.set(new long[] {this.scopeId, id});
                try {
                  U result;
                  try {
                    result = task.call();
                  } catch (Throwable t) {
                    emitThrown(id, t);
                    throw t;
                  }
                  emitSucceeded(id);
                  return result;
                } finally {
                  if (outer == null) CURRENT_TASK.remove();
                  else CURRENT_TASK.set(outer);
                }
              });
    } catch (Throwable refused) {
      // No subtask exists: give its id back unless a later fork already took the next one.
      taskIdCounter.compareAndSet(id, id - 1);
      throw refused;
    }
    commitQuietly(forked);
    return subtask;
  }

  /** Commits {@code event}; a failure while emitting loses the event only. */
  private static void commitQuietly(TaskForkedEvent event) {
    try {
      event.commit();
    } catch (Throwable ignored) {
      // the event is lost, the fork is not
    }
  }

  /**
   * Classifies a task that threw, as the JDK does (#91): the JDK leaves a task that ends after its
   * scope was cancelled {@code UNAVAILABLE} and makes any other throw, an {@link Error} or the
   * task's own {@link InterruptedException} included, {@code FAILED}. An {@code
   * InterruptedException} in a cancelled scope is "task cancelled"; everything else "task failed".
   * The JDK sets the cancelled flag before it interrupts anything, so an interrupt that a cancel
   * caused always sees it.
   */
  private void emitThrown(long taskId, Throwable t) {
    try {
      if (t instanceof InterruptedException && scope.isCancelled()) {
        emitCancelled(taskId);
      } else {
        emitFailed(taskId, t);
      }
    } catch (Throwable ignored) {
      // the event is lost, the task is not
    }
  }

  private void emitSucceeded(long taskId) {
    try {
      var ev = new TaskSucceededEvent();
      ev.scopeId = this.scopeId;
      ev.scopeName = name;
      ev.taskId = taskId;
      ev.threadName = Thread.currentThread().getName();
      ev.commit();
    } catch (Throwable ignored) {
      // the event is lost, the task is not
    }
  }

  private void emitCancelled(long taskId) {
    try {
      var ev = new TaskCancelledEvent();
      ev.scopeId = this.scopeId;
      ev.scopeName = name;
      ev.taskId = taskId;
      ev.threadName = Thread.currentThread().getName();
      ev.commit();
    } catch (Throwable ignored) {
      // the event is lost, the task is not
    }
  }

  private void emitFailed(long taskId, Throwable e) {
    try {
      var ev = new TaskFailedEvent();
      ev.scopeId = this.scopeId;
      ev.scopeName = name;
      ev.taskId = taskId;
      ev.threadName = Thread.currentThread().getName();
      ev.exceptionType = e.getClass().getName();
      ev.exceptionMessage = messageOf(e);
      ev.exceptionStackTrace = TaskFailedEvent.formatStackTrace(e);
      ev.commit();
    } catch (Throwable ignored) {
      // the event is lost, the task is not
    }
  }

  /** {@code e.getMessage()}, or {@code null} when it throws: a user override may. */
  private static String messageOf(Throwable e) {
    try {
      return e.getMessage();
    } catch (Throwable ignored) {
      return null;
    }
  }

  /**
   * Waits for the joiner's completion condition and returns the joiner's result. Mirrors {@link
   * StructuredTaskScope#join()}. The exact semantics depend on the joiner given to {@code open}:
   *
   * <ul>
   *   <li>{@link Joiner#awaitAllSuccessfulOrThrow()} (default) — waits for all tasks, throws {@link
   *       ExecutionException} on the first failure; returns {@code null}.
   *   <li>{@link Joiner#anySuccessfulOrThrow()} — returns as soon as one task succeeds, cancels the
   *       rest; returns that task's result. Throws {@link ExecutionException} if every task fails.
   *   <li>{@link Joiner#allSuccessfulOrThrow()} — waits for all tasks, throws {@link
   *       ExecutionException} on any failure; returns a {@code List} of all results in fork order.
   *   <li>{@link Joiner#allUntil(java.util.function.Predicate)} — waits for all tasks, or until the
   *       predicate cancels the scope; returns the {@code List} of subtasks and never throws for a
   *       failed subtask.
   * </ul>
   *
   * <p>The built-in joiners also take a function that maps the failure to a different exception
   * type, which then becomes {@code R_X}.
   *
   * <pre>{@code
   * try (var scope = TracedScope.open("lookup", Joiner.<Response>anySuccessfulOrThrow())) {
   *   scope.fork(() -> primaryService.call(request));
   *   scope.fork(() -> fallbackService.call(request));
   *   Response found = scope.join();
   * } catch (ExecutionException e) {
   *   // both calls failed; e.getCause() is the first failure
   * }
   *
   * try (var scope =
   *     TracedScope.open(
   *         "io", Joiner.<Response, IOException>allSuccessfulOrThrow(IOException::new))) {
   *   scope.fork(() -> serviceA.call());
   *   List<Response> results = scope.join();
   * } catch (IOException e) {
   *   // a call failed; e.getCause() is its exception
   * }
   * }</pre>
   *
   * @return the joiner's result ({@code R}).
   * @throws R_X if the joiner's outcome is an exception, for example {@link ExecutionException}
   *     when a subtask failed under a built-in joiner.
   * @throws InterruptedException if the owner thread is interrupted while waiting.
   */
  public R join() throws R_X, InterruptedException {
    // Only the owner's join counts: from any other thread the JDK throws WrongThreadException.
    if (Thread.currentThread() != owner) return scope.join();
    joinCalled = true;
    try {
      return scope.join();
    } catch (InterruptedException e) {
      // the JDK cancels the scope in close(), not here: close() records it (#250)
      joinInterrupted = true;
      throw e;
    }
  }

  /**
   * Returns {@code true} if the scope is cancelled: the joiner cancelled it, the timeout expired,
   * or it was closed before {@link #join()} completed (the JDK cancels it in {@code close()}).
   * Mirrors {@link StructuredTaskScope#isCancelled()} and only delegates; it emits no event.
   *
   * <pre>{@code
   * try (var scope = TracedScope.open("race", Joiner.<Response>anySuccessfulOrThrow())) {
   *   scope.fork(() -> primaryService.call(request));
   *   scope.fork(() -> fallbackService.call(request));
   *   Response first = scope.join();
   *   boolean losersCancelled = scope.isCancelled(); // true: the first success cancelled it
   * }
   * }</pre>
   *
   * @return {@code true} if the scope is cancelled.
   */
  public boolean isCancelled() {
    return scope.isCancelled();
  }

  /**
   * Closes the scope, cancelling and joining any still-running subtasks. Mirrors {@link
   * StructuredTaskScope#close()}: it returns, or throws the JDK's own exception, exactly as the
   * plain scope's {@code close()} does. Emits a "scope closed" JFR event after all subtasks have
   * terminated, also when the JDK's {@code close()} throws ({@code IllegalStateException} when the
   * owner forked and did not join).
   *
   * <p>When the JDK is about to cancel the scope here, it first emits a "scope cancelled" event on
   * the owner thread (#250): the scope is not cancelled yet and its owner's {@link #join()} threw
   * {@code InterruptedException} (cause {@code owner-interrupted}), or {@code join()} was never
   * called (cause {@code close}). Nothing for a scope already cancelled, after a {@code join()}
   * that completed, or when another cause was recorded first.
   *
   * <p>Idempotent on the owner thread: subsequent calls are no-ops and emit no further events. From
   * any other thread it only delegates, and the JDK throws {@code WrongThreadException}.
   *
   * <pre>{@code
   * var scope = TracedScope.open("manual");
   * try {
   *   scope.fork(() -> auditLog.record(cart));
   *   scope.join();
   * } finally {
   *   scope.close(); // or use try-with-resources
   * }
   * }</pre>
   */
  @Override
  public void close() {
    // Owner-only in the JDK: anyone else gets its WrongThreadException, and the scope stays open.
    if (Thread.currentThread() != owner) {
      scope.close();
      return;
    }
    if (closed) return;
    closed = true;
    recordCloseCancel();
    try {
      scope.close();
    } finally {
      var event = new ScopeClosedEvent();
      event.scopeId = this.scopeId;
      event.scopeName = name;
      event.taskId = 0L;
      event.threadName = Thread.currentThread().getName();
      event.commit();
    }
  }

  /**
   * At {@code close()} entry, on the owner thread, before the JDK's own {@code close()}: emits
   * {@code ScopeCancelled} when the JDK is about to cancel the scope, which it does when {@code
   * join()} did not complete, here when it threw {@code InterruptedException} or was never called
   * (#250). The scope's own {@code isCancelled()} decides that it is not cancelled yet; a failure
   * loses the event and changes nothing else.
   */
  private void recordCloseCancel() {
    try {
      String cause = closeCause(joinCalled, joinInterrupted);
      if (cause == null || scope.isCancelled()) return;
      recording.recordCancel(cause);
    } catch (Throwable ignored) {
      // a tracer failure loses the event; close() goes on unchanged
    }
  }

  /**
   * The cause a {@code close()} would cancel the scope for, given its owner's joins: {@code
   * owner-interrupted} when a {@code join()} threw {@code InterruptedException} (a later one throws
   * {@code IllegalStateException} and the join stays incomplete), {@code close} when none was
   * called, {@code null} when one completed, by returning or throwing the joiner's outcome.
   */
  static String closeCause(boolean joinCalled, boolean joinInterrupted) {
    if (joinInterrupted) return ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED;
    if (!joinCalled) return ScopeCancelledEvent.CAUSE_CLOSE;
    return null;
  }
}
