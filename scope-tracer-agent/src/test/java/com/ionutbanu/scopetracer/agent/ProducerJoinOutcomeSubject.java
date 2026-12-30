package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.CancelledByTimeoutException;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import jdk.jfr.Recording;

/**
 * The scopes of {@link ProducerJoinOutcomeIT} (#399), the same program for every producer. {@code
 * args[1]} picks it: {@code agent} uses plain {@link StructuredTaskScope}s and is run with {@code
 * -javaagent}; {@code traced} uses {@link TracedScope} without the agent; {@code plain} uses plain
 * scopes without the agent. The recording is written to {@code args[0]}.
 *
 * <p>One scope for each way a {@code join()} can end, named for it; {@code ProducerJoinOutcomeIT}
 * holds what each must record. For each it prints one line, {@code scope=<name> <behaviour>}: what
 * every {@code join()} and {@code close()} returned or threw, whether what it returned or threw is
 * the very object the joiner or the task made, {@code isCancelled()} after the last {@code join()},
 * and for a joiner method that throws, the thread it was seen on. No {@code Thread.sleep}: latches,
 * and spins on a state.
 */
public final class ProducerJoinOutcomeSubject {

  /** A deadline that passes at once, and one that never does within a run. */
  private static final Duration SHORT = Duration.ofMillis(20);

  private static final Duration LONG = Duration.ofHours(1);

  private static boolean traced;

  private ProducerJoinOutcomeSubject() {}

  public static void main(String[] args) throws Throwable {
    traced = "traced".equals(args[1]);
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      completed();
      incomplete();
      calls();
      joinerMethodsThatThrow();
      deadlines();
      insideTheJoiner();
      nested();
      recording.stop();
      recording.dump(Path.of(args[0]));
    }
  }

  // --- a join() that completed ---

  private static void completed() throws Throwable {
    var value = new Object();
    simple("returned", Custom.returning(value), () -> "a", value);
    var failure = new IllegalStateException("fails");
    simple(
        "failed",
        Joiner.awaitAllSuccessfulOrThrow(),
        () -> {
          throw failure;
        },
        failure);
    var run = new Run("any-empty");
    var empty = open("any-empty", Joiner.<Object>anySuccessfulOrThrow(), c -> c);
    run.join(empty);
    run.close(empty);
    run.print();
    simple(
        "mapped",
        Joiner.<Object, IllegalArgumentException>awaitAllSuccessfulOrThrow(
            IllegalArgumentException::new),
        () -> {
          throw failure;
        },
        failure);
    var quorum = new IllegalStateException("quorum");
    simple("result-exception", Custom.throwing(quorum), () -> "a", quorum);
    var error = new AssertionError("result");
    simple("result-error", Custom.throwing(error), () -> "a", error);
    var interrupted = new InterruptedException("the joiner's own");
    simple("result-interrupted", Custom.throwing(interrupted), () -> "a", interrupted);
    var cbte = new CancelledByTimeoutException();
    simple(
        "task-timeout-exception",
        Joiner.awaitAllSuccessfulOrThrow(),
        () -> {
          throw cbte;
        },
        cbte);
  }

  // --- a join() that did not complete, or was not called ---

  private static void incomplete() throws Throwable {
    var run = new Run("not-called");
    var running = new CountDownLatch(1);
    var scope = open("not-called", Joiner.awaitAllSuccessfulOrThrow(), c -> c);
    scope.fork(blocking(running));
    running.await();
    run.close(scope);
    run.print();

    run = new Run("not-called-empty");
    run.close(open("not-called-empty", Joiner.awaitAllSuccessfulOrThrow(), c -> c));
    run.print();

    run = new Run("interrupted");
    running = new CountDownLatch(1);
    scope = open("interrupted", Joiner.awaitAllSuccessfulOrThrow(), c -> c);
    scope.fork(blocking(running));
    running.await();
    Thread.currentThread().interrupt();
    run.join(scope);
    run.close(scope);
    run.print();

    run = new Run("retry");
    var release = new CountDownLatch(1);
    var value = new Object();
    scope = open("retry", Custom.returning(value), c -> c);
    scope.fork(
        () -> {
          release.await();
          return "a";
        });
    Thread.currentThread().interrupt();
    run.join(scope);
    release.countDown();
    run.expected = value;
    run.join(scope);
    run.close(scope);
    run.print();
  }

  // --- which call counts ---

  private static void calls() throws Throwable {
    var run = new Run("second-join");
    var scope = open("second-join", Joiner.awaitAllSuccessfulOrThrow(), c -> c);
    scope.fork(() -> "a");
    run.join(scope);
    run.join(scope);
    run.close(scope);
    run.join(scope);
    run.print();

    run = new Run("second-join-after-throw");
    var failure = new IllegalArgumentException("fails");
    run.expected = failure;
    scope = open("second-join-after-throw", Joiner.awaitAllSuccessfulOrThrow(), c -> c);
    scope.fork(
        () -> {
          throw failure;
        });
    run.join(scope);
    run.expected = null;
    run.join(scope);
    run.close(scope);
    run.print();

    var other = new Run("join-other-thread");
    var otherScope = open("join-other-thread", Joiner.awaitAllSuccessfulOrThrow(), c -> c);
    Thread.ofPlatform().start(() -> other.join(otherScope)).join();
    otherScope.fork(() -> "a");
    other.join(otherScope);
    Thread.ofPlatform().start(() -> other.join(otherScope)).join();
    other.close(otherScope);
    other.print();

    var fromSubtask = new Run("join-subtask");
    var subtaskScope = open("join-subtask", Joiner.awaitAllSuccessfulOrThrow(), c -> c);
    subtaskScope.fork(
        () -> {
          fromSubtask.join(subtaskScope);
          return "a";
        });
    subtaskScope.join();
    fromSubtask.join(subtaskScope);
    fromSubtask.close(subtaskScope);
    fromSubtask.print();

    var only = new Run("join-subtask-only");
    var onlyScope = open("join-subtask-only", Joiner.awaitAllSuccessfulOrThrow(), c -> c);
    var joined = new CountDownLatch(1);
    onlyScope.fork(
        () -> {
          only.join(onlyScope);
          joined.countDown();
          return "a";
        });
    joined.await();
    only.close(onlyScope);
    only.print();
  }

  // --- onFork and onComplete that throw ---

  private static void joinerMethodsThatThrow() throws Throwable {
    var boom = new IllegalStateException("onFork");
    var run = new Run("onfork-throws");
    var scope =
        open(
            "onfork-throws",
            new Custom(() -> null, () -> null) {
              @Override
              public boolean onFork(Subtask<Object> subtask) {
                throw boom;
              }
            },
            c -> c);
    Throwable thrown = catching(() -> scope.fork(() -> "a"));
    run.sb.append(" fork=").append(outcome(thrown)).append(" same=").append(thrown == boom);
    run.join(scope);
    run.close(scope);
    run.print();

    var late = new IllegalStateException("onComplete");
    var seen = new AtomicReference<String>();
    var onSubtask = new AtomicReference<Thread>();
    var second = new Run("oncomplete-throws");
    var secondScope =
        open(
            "oncomplete-throws",
            new Custom(() -> null, () -> null) {
              @Override
              public boolean onComplete(Subtask<Object> subtask) {
                throw late;
              }
            },
            c ->
                c.withThreadFactory(
                    task ->
                        Thread.ofVirtual()
                            .uncaughtExceptionHandler(
                                (t, e) ->
                                    seen.set("same=" + (e == late) + "/" + (t == onSubtask.get())))
                            .unstarted(task)));
    secondScope.fork(
        () -> {
          onSubtask.set(Thread.currentThread());
          return "a";
        });
    second.join(secondScope);
    second.close(secondScope);
    second.sb.append(" uncaught=").append(seen.get());
    second.print();
  }

  // --- deadlines ---

  /** Every factory of the running JDK's {@code Joiner}, by the name its scope gets. */
  static final List<String> FACTORIES =
      List.of(
          "awaitAllSuccessfulOrThrow",
          "awaitAllSuccessfulOrThrow-mapped",
          "allSuccessfulOrThrow",
          "allSuccessfulOrThrow-mapped",
          "anySuccessfulOrThrow",
          "anySuccessfulOrThrow-mapped",
          "allUntil");

  private static Joiner<Object, ?, ?> factory(String name) {
    return switch (name) {
      case "awaitAllSuccessfulOrThrow" -> Joiner.awaitAllSuccessfulOrThrow();
      case "awaitAllSuccessfulOrThrow-mapped" ->
          Joiner.<Object, IllegalArgumentException>awaitAllSuccessfulOrThrow(
              IllegalArgumentException::new);
      case "allSuccessfulOrThrow" -> Joiner.<Object>allSuccessfulOrThrow();
      case "allSuccessfulOrThrow-mapped" ->
          Joiner.<Object, IllegalArgumentException>allSuccessfulOrThrow(
              IllegalArgumentException::new);
      case "anySuccessfulOrThrow" -> Joiner.<Object>anySuccessfulOrThrow();
      case "anySuccessfulOrThrow-mapped" ->
          Joiner.<Object, IllegalArgumentException>anySuccessfulOrThrow(
              IllegalArgumentException::new);
      case "allUntil" -> Joiner.<Object>allUntil(s -> false);
      default -> throw new IllegalArgumentException(name);
    };
  }

  private static void deadlines() throws Throwable {
    for (String factory : FACTORIES) deadline("deadline-" + factory, factory(factory), null);
    var value = new Object();
    deadline("deadline-custom-returns", new Custom(() -> null, () -> value), value);
    var late = new IllegalStateException("late");
    deadline(
        "deadline-custom-throws",
        new Custom(
            () -> null,
            () -> {
              throw late;
            }),
        late);
    var interrupted = new InterruptedException("late");
    deadline(
        "deadline-custom-interrupted",
        new Custom(
            () -> null,
            () -> {
              throw interrupted;
            }),
        interrupted);

    // the joiner cancels first; the deadline then passes before join() is called
    var run = new Run("cancelled-before-deadline");
    var failure = new IllegalStateException("fails");
    run.expected = failure;
    var scope =
        open(
            "cancelled-before-deadline",
            Joiner.awaitAllSuccessfulOrThrow(),
            c -> c.withTimeout(LONG));
    scope.fork(
        () -> {
          throw failure;
        });
    while (!scope.isCancelled()) Thread.onSpinWait();
    run.join(scope);
    run.close(scope);
    run.print();

    run = new Run("deadline-interrupted");
    var running = new CountDownLatch(1);
    scope =
        open("deadline-interrupted", Joiner.awaitAllSuccessfulOrThrow(), c -> c.withTimeout(LONG));
    scope.fork(blocking(running));
    running.await();
    Thread.currentThread().interrupt();
    run.join(scope);
    run.close(scope);
    run.print();

    run = new Run("deadline-not-called");
    running = new CountDownLatch(1);
    scope =
        open("deadline-not-called", Joiner.awaitAllSuccessfulOrThrow(), c -> c.withTimeout(SHORT));
    scope.fork(ignoringInterrupt(running));
    while (!scope.isCancelled()) Thread.onSpinWait();
    run.close(scope);
    run.print();

    run = new Run("deadline-after-return");
    var done = new CountDownLatch(1);
    scope =
        open(
            "deadline-after-return", Joiner.awaitAllSuccessfulOrThrow(), c -> c.withTimeout(SHORT));
    scope.fork(
        () -> {
          done.countDown();
          return "a";
        });
    done.await();
    while (!scope.isCancelled()) Thread.onSpinWait();
    run.join(scope);
    run.close(scope);
    run.print();
  }

  /** One task that ignores the interrupt and returns, in a scope whose deadline passes. */
  private static void deadline(String name, Joiner<Object, ?, ?> joiner, Object expected)
      throws Throwable {
    var run = new Run(name);
    run.expected = expected;
    var running = new CountDownLatch(1);
    var scope = open(name, joiner, c -> c.withTimeout(SHORT));
    scope.fork(ignoringInterrupt(running));
    run.join(scope);
    run.close(scope);
    run.print();
  }

  // --- the joiner's result() calls back into its own scope ---

  private static void insideTheJoiner() throws Throwable {
    var value = new Object();
    var self = new AtomicReference<Scope>();
    var run = new Run("result-joins");
    run.expected = value;
    self.set(
        open(
            "result-joins",
            new Custom(
                () -> {
                  run.sb.append(" inner=").append(outcome(catching(self.get()::join)));
                  return value;
                },
                () -> null),
            c -> c));
    self.get().fork(() -> "a");
    run.join(self.get());
    run.close(self.get());
    run.print();

    var closing = new Run("result-closes");
    closing.expected = value;
    self.set(
        open(
            "result-closes",
            new Custom(
                () -> {
                  closing.sb.append(" inner=").append(outcome(catching(self.get()::close)));
                  return value;
                },
                () -> null),
            c -> c));
    self.get().fork(() -> "a");
    closing.join(self.get());
    closing.close(self.get());
    closing.print();
  }

  // --- nesting and equal names ---

  /** A deadline two levels down, caught by the task above it; both inner scopes named alike. */
  private static void nested() throws Throwable {
    var outer = new Run("outer");
    var middle = new Run("same");
    var inner = new Run("same");
    var a = open("outer", Joiner.awaitAllSuccessfulOrThrow(), c -> c);
    a.fork(
        () -> {
          var b = open("same", Joiner.awaitAllSuccessfulOrThrow(), c -> c);
          b.fork(
              () -> {
                var c =
                    open("same", Joiner.awaitAllSuccessfulOrThrow(), cfg -> cfg.withTimeout(SHORT));
                c.fork(ignoringInterrupt(new CountDownLatch(1)));
                inner.join(c);
                inner.close(c);
                return "caught";
              });
          middle.join(b);
          middle.close(b);
          return "a";
        });
    outer.join(a);
    outer.close(a);
    inner.print();
    middle.print();
    outer.print();
  }

  // --- one scope's run ---

  private static void simple(
      String name, Joiner<Object, ?, ?> joiner, Callable<Object> task, Object expected)
      throws Throwable {
    var run = new Run(name);
    run.expected = expected;
    var scope = open(name, joiner, c -> c);
    scope.fork(task);
    run.join(scope);
    run.close(scope);
    run.print();
  }

  /** What one scope did, as one line. */
  static final class Run {
    final String name;
    final StringBuilder sb = new StringBuilder();

    /** What {@code join()} must return or throw, itself or as the cause; {@code null} for any. */
    Object expected;

    Run(String name) {
      this.name = name;
    }

    void join(Scope scope) {
      var got = new AtomicReference<Object>();
      Throwable t = catching(() -> got.set(scope.join()));
      Object seen = t != null ? t : got.get();
      sb.append(" join=").append(outcome(t));
      if (t != null && t.getCause() != null) {
        sb.append('/').append(t.getCause().getClass().getName());
      }
      if (expected != null) {
        sb.append(" same=").append(seen == expected || (t != null && t.getCause() == expected));
      }
      sb.append(" interrupted=")
          .append(Thread.interrupted())
          .append(" cancelled=")
          .append(scope.isCancelled());
    }

    void close(Scope scope) {
      sb.append(" close=").append(outcome(catching(scope::close)));
    }

    void print() {
      System.out.println("scope=" + name + sb);
    }
  }

  // --- helpers ---

  /** A joiner whose {@code result()} and {@code timeout()} do what the given bodies do. */
  static class Custom implements Joiner<Object, Object, Throwable> {
    private final Callable<Object> result;
    private final Callable<Object> timeout;

    Custom(Callable<Object> result, Callable<Object> timeout) {
      this.result = result;
      this.timeout = timeout;
    }

    static Custom returning(Object value) {
      return new Custom(() -> value, () -> null);
    }

    static Custom throwing(Throwable t) {
      return new Custom(null, null) {
        @Override
        public Object result() throws Throwable {
          throw t;
        }
      };
    }

    @Override
    public Object result() throws Throwable {
      return result.call();
    }

    @Override
    public Object timeout() throws Throwable {
      return timeout.call();
    }
  }

  private static Callable<Object> blocking(CountDownLatch running) {
    return () -> {
      running.countDown();
      new CountDownLatch(1).await();
      return "never";
    };
  }

  private static Callable<Object> ignoringInterrupt(CountDownLatch running) {
    return () -> {
      running.countDown();
      try {
        new CountDownLatch(1).await();
      } catch (InterruptedException ignored) {
        // returns all the same
      }
      return "ignored";
    };
  }

  /** A plain or a traced scope, whichever this run uses. */
  record Scope(
      StructuredTaskScope<Object, ?, ?> plainScope, TracedScope<Object, ?, ?> tracedScope) {
    Subtask<Object> fork(Callable<Object> task) {
      return plainScope != null ? plainScope.fork(task) : tracedScope.fork(task);
    }

    Object join() throws Throwable {
      return plainScope != null ? plainScope.join() : tracedScope.join();
    }

    boolean isCancelled() {
      return plainScope != null ? plainScope.isCancelled() : tracedScope.isCancelled();
    }

    void close() {
      if (plainScope != null) plainScope.close();
      else tracedScope.close();
    }
  }

  private static <R, X extends Throwable> Scope open(
      String name,
      Joiner<Object, R, X> joiner,
      UnaryOperator<StructuredTaskScope.Configuration> config) {
    return traced
        ? new Scope(null, TracedScope.open(name, joiner, config))
        : new Scope(StructuredTaskScope.open(joiner, c -> config.apply(c.withName(name))), null);
  }

  @FunctionalInterface
  interface Action {
    void run() throws Throwable;
  }

  private static Throwable catching(Action action) {
    try {
      action.run();
      return null;
    } catch (Throwable t) {
      return t;
    }
  }

  private static String outcome(Throwable t) {
    return t == null ? "returned" : t.getClass().getName();
  }
}
