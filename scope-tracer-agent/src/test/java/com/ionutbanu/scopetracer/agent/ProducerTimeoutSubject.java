package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import jdk.jfr.Recording;

/**
 * The scopes of {@link ProducerTimeoutIT} (#66), the same program for every producer. {@code
 * args[1]} picks it: {@code agent} uses plain {@link StructuredTaskScope}s and is run with {@code
 * -javaagent}; {@code traced} uses {@link TracedScope} without the agent; {@code plain} uses plain
 * scopes without the agent. The recording of every scope-tracer event is written to {@code
 * args[0]}.
 *
 * <p>Scopes, named {@code <row>-<nn>} for the {@value #RUNS} runs of {@code a}: {@code a} (timeout
 * 50 ms, one blocked task, {@code awaitAllSuccessfulOrThrow()}: {@code join()} throws), {@code a2}
 * (the same under {@code allUntil(s -> false)}: {@code join()} returns), {@code c} (no {@code
 * join()}: the owner waits for {@code isCancelled()}, then closes), {@code d} (a task fails, the
 * joiner cancels long before a 60 s timeout), {@code g0} and {@code gn} (a zero and a negative
 * timeout), {@code none} (no timeout). For each it prints {@code scope=<name> <behaviour>}. No
 * {@code Thread.sleep}: latches with a bound, and a spin on the owner's state.
 */
public final class ProducerTimeoutSubject {

  static final int RUNS = 20;
  static final Duration TIMEOUT = Duration.ofMillis(50);
  static final Duration LONG = Duration.ofSeconds(60);

  private static boolean traced;

  private ProducerTimeoutSubject() {}

  public static void main(String[] args) throws Throwable {
    traced = "traced".equals(args[1]);
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      for (int i = 1; i <= RUNS; i++) {
        a(String.format("a-%02d", i));
      }
      a2("a2");
      c("c");
      d("d");
      cancelledWithoutTasks("g0", Duration.ZERO);
      cancelledWithoutTasks("gn", Duration.ofNanos(-5));
      none("none");
      recording.stop();
      recording.dump(Path.of(args[0]));
    }
  }

  private static void a(String name) throws Throwable {
    var running = new CountDownLatch(1);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), TIMEOUT);
    try (scope) {
      scope.fork(blocked(running));
      awaitRunning(running, scope);
      String result = joinResult(scope);
      line(name, "join=" + result + " cancelled=" + scope.isCancelled());
    }
  }

  private static void a2(String name) throws Throwable {
    var running = new CountDownLatch(1);
    var scope = open(name, Joiner.<Object>allUntil(s -> false), TIMEOUT);
    try (scope) {
      scope.fork(blocked(running));
      awaitRunning(running, scope);
      String result = joinResult(scope);
      line(name, "join=" + result + " cancelled=" + scope.isCancelled());
    }
  }

  /** No {@code join()}: the owner waits until the timer cancelled the scope, then closes. */
  private static void c(String name) throws Throwable {
    var running = new CountDownLatch(1);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), TIMEOUT);
    scope.fork(blocked(running));
    awaitRunning(running, scope);
    while (!scope.isCancelled()) Thread.onSpinWait();
    String closed;
    try {
      scope.close();
      closed = "closed";
    } catch (IllegalStateException e) {
      closed = "IllegalStateException"; // forked, never joined: the JDK says so
    }
    line(name, "cancelledBeforeClose=true close=" + closed);
  }

  /** A task fails: the joiner cancels, the 60 s timeout never fires. */
  private static void d(String name) throws Throwable {
    var running = new CountDownLatch(1);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), LONG);
    try (scope) {
      scope.fork(blocked(running));
      scope.fork(
          () -> {
            await(running);
            throw new IllegalStateException("boom");
          });
      String result = joinResult(scope);
      line(name, "join=" + result + " cancelled=" + scope.isCancelled());
    }
  }

  /** A zero or negative timeout: the JDK's timer fires at once. */
  private static void cancelledWithoutTasks(String name, Duration timeout) throws Throwable {
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), timeout);
    try (scope) {
      while (!scope.isCancelled()) Thread.onSpinWait();
      line(name, "cancelledBeforeClose=true");
    }
  }

  private static void none(String name) throws Throwable {
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), null);
    try (scope) {
      scope.fork(() -> "ok");
      String result = joinResult(scope);
      line(name, "join=" + result + " cancelled=" + scope.isCancelled());
    }
  }

  private static Callable<Object> blocked(CountDownLatch running) {
    return () -> {
      running.countDown();
      try {
        new CountDownLatch(1).await(30, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        return "interrupted";
      }
      return "released";
    };
  }

  /**
   * Waits until the task runs, or the scope is cancelled: on a cold JVM the timeout can expire
   * before the first task starts, and a task forked into a cancelled scope never runs.
   */
  private static void awaitRunning(CountDownLatch running, Scope scope)
      throws InterruptedException {
    while (!running.await(1, TimeUnit.MILLISECONDS)) {
      if (scope.isCancelled()) return;
    }
  }

  private static void await(CountDownLatch latch) throws InterruptedException {
    if (!latch.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("latch not released");
  }

  private static String joinResult(Scope scope) {
    try {
      scope.join();
      return "returned";
    } catch (Throwable t) {
      return t.getClass().getSimpleName();
    }
  }

  private static synchronized void line(String name, String behaviour) {
    System.out.println("scope=" + name + " " + behaviour);
  }

  private record Scope(
      StructuredTaskScope<Object, ?, ?> plainScope, TracedScope<Object, ?, ?> tracedScope)
      implements AutoCloseable {
    void fork(Callable<Object> task) {
      if (plainScope != null) plainScope.fork(task);
      else tracedScope.fork(task);
    }

    Object join() throws Throwable {
      return plainScope != null ? plainScope.join() : tracedScope.join();
    }

    boolean isCancelled() {
      return plainScope != null ? plainScope.isCancelled() : tracedScope.isCancelled();
    }

    @Override
    public void close() {
      if (plainScope != null) plainScope.close();
      else tracedScope.close();
    }
  }

  private static <R, X extends Throwable> Scope open(
      String name, Joiner<Object, R, X> joiner, Duration timeout) {
    UnaryOperator<StructuredTaskScope.Configuration> config =
        timeout == null ? UnaryOperator.identity() : cfg -> cfg.withTimeout(timeout);
    return traced
        ? new Scope(null, TracedScope.open(name, joiner, config))
        : new Scope(StructuredTaskScope.open(joiner, c -> config.apply(c.withName(name))), null);
  }
}
