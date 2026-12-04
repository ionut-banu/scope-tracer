package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Configuration;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import jdk.jfr.Recording;

/**
 * The same program run three ways, for {@link ProducerOutcomeIT} (#91): {@code args[1]} is {@code
 * "agent"} (plain {@link StructuredTaskScope}s, run with {@code -javaagent}), {@code "traced"}
 * ({@link TracedScope}, no agent) or {@code "plain"} (plain scopes, no agent, nothing recorded).
 * The recording is written to {@code args[0]}.
 *
 * <p>Each scope ends a task, or a {@code fork()}, in a way the trace used to misreport: an {@link
 * Error}, a task's own {@link InterruptedException}, an interrupt by a cancel or a timeout, and a
 * {@code fork()} that throws. Prints, one per line, {@code outcome <scope>=<what happened>}.
 */
public final class ProducerOutcomeSubject {

  private static String mode;

  private ProducerOutcomeSubject() {}

  /** The few scope methods the cases use, on a plain scope or a {@link TracedScope}. */
  interface Scope {
    Subtask<Object> fork(java.util.concurrent.Callable<Object> task);

    Object join() throws Throwable;
  }

  @FunctionalInterface
  interface Body {
    String run(Scope scope) throws Throwable;
  }

  @FunctionalInterface
  interface Call {
    Object call() throws Throwable;
  }

  public static void main(String[] args) throws Throwable {
    mode = args[1];
    if (mode.equals("plain")) {
      run();
    } else {
      try (var recording = new Recording()) {
        recording.enable("com.ionutbanu.scopetracer.*");
        recording.start();
        run();
        recording.stop();
        recording.dump(Path.of(args[0]));
      }
    }
  }

  private static void run() throws Throwable {
    java.util.concurrent.Callable<Object> error =
        () -> {
          throw new AssertionError("boom");
        };
    scope(
        "error-default",
        Joiner.awaitAllSuccessfulOrThrow(),
        s -> {
          s.fork(error);
          return describe(s::join);
        });
    scope("error-allUntil", Joiner.allUntil(t -> false), s -> joinThenState(s, s.fork(error)));
    scope(
        "own-interrupt",
        Joiner.allUntil(t -> false),
        s ->
            joinThenState(
                s,
                s.fork(
                    () -> {
                      throw new InterruptedException("own");
                    })));
    var blocked = new CountDownLatch(1);
    scope(
        "own-interrupt-cancels",
        Joiner.awaitAllSuccessfulOrThrow(),
        s -> {
          s.fork(
              () -> {
                blocked.await();
                throw new InterruptedException("own");
              });
          s.fork(
              () -> {
                blocked.countDown();
                new CountDownLatch(1).await(); // until the scope is cancelled
                return "never";
              });
          return describe(s::join);
        });
    var started = new CountDownLatch(1);
    scope(
        "cancelled-by-sibling",
        Joiner.awaitAllSuccessfulOrThrow(),
        s -> {
          s.fork(
              () -> {
                started.countDown();
                new CountDownLatch(1).await(); // until the scope is cancelled
                return "never";
              });
          s.fork(
              () -> {
                started.await();
                throw new IllegalArgumentException("boom");
              });
          return describe(s::join);
        });
    var wrappedStarted = new CountDownLatch(1);
    scope(
        "wrapped-after-cancel",
        Joiner.awaitAllSuccessfulOrThrow(),
        s -> {
          s.fork(
              () -> {
                wrappedStarted.countDown();
                try {
                  new CountDownLatch(1).await(); // until the scope is cancelled
                  return "never";
                } catch (InterruptedException e) {
                  throw new IllegalStateException("interrupted", e);
                }
              });
          s.fork(
              () -> {
                wrappedStarted.await();
                throw new IllegalArgumentException("boom");
              });
          return describe(s::join);
        });
    scope(
        "timeout",
        Joiner.awaitAllSuccessfulOrThrow(),
        cfg -> cfg.withTimeout(Duration.ofMillis(200)),
        s -> {
          s.fork(
              () -> {
                new CountDownLatch(1).await(); // until the timeout cancels the scope
                return "never";
              });
          return describe(s::join);
        });
    scope(
        "fork-after-join",
        Joiner.awaitAllSuccessfulOrThrow(),
        s -> {
          s.fork(() -> "first");
          s.join();
          return describe(() -> s.fork(() -> "late"));
        });
    scope(
        "fork-not-owner",
        Joiner.awaitAllSuccessfulOrThrow(),
        s -> {
          s.fork(() -> "first");
          var other = new AtomicReference<String>();
          Thread t = Thread.ofVirtual().start(() -> other.set(describe(() -> s.fork(() -> 1))));
          t.join();
          s.fork(() -> "second");
          s.join();
          return other.get();
        });
    scope(
        "fork-rejected",
        Joiner.awaitAllSuccessfulOrThrow(),
        cfg -> cfg.withThreadFactory(r -> null),
        s -> describe(() -> s.fork(() -> "never")));
  }

  // --- harness ---

  private static void scope(String name, Joiner<?, ?, ?> joiner, Body body) throws Throwable {
    scope(name, joiner, UnaryOperator.identity(), body);
  }

  /** Opens {@code name} with {@code joiner} and {@code config} the mode's way, runs, closes. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  private static void scope(
      String name, Joiner<?, ?, ?> joiner, UnaryOperator<Configuration> config, Body body)
      throws Throwable {
    String outcome;
    if (mode.equals("traced")) {
      try (TracedScope scope = TracedScope.open(name, (Joiner) joiner, config)) {
        outcome =
            body.run(
                new Scope() {
                  @Override
                  public Subtask<Object> fork(java.util.concurrent.Callable<Object> task) {
                    return scope.fork(task);
                  }

                  @Override
                  public Object join() throws Throwable {
                    return scope.join();
                  }
                });
      }
    } else {
      try (StructuredTaskScope scope =
          StructuredTaskScope.open((Joiner) joiner, cfg -> config.apply(cfg.withName(name)))) {
        outcome =
            body.run(
                new Scope() {
                  @Override
                  public Subtask<Object> fork(java.util.concurrent.Callable<Object> task) {
                    return scope.fork(task);
                  }

                  @Override
                  public Object join() throws Throwable {
                    return scope.join();
                  }
                });
      }
    }
    System.out.println("outcome " + name + "=" + outcome);
  }

  /** Joins, then {@code returned STATE[:exception class]} of {@code subtask}. */
  private static String joinThenState(Scope scope, Subtask<Object> subtask) throws Throwable {
    scope.join();
    return "returned "
        + subtask.state()
        + (subtask.state() == Subtask.State.FAILED
            ? ":" + subtask.exception().getClass().getName()
            : "");
  }

  private static String describe(Call call) {
    try {
      call.call();
      return "returned";
    } catch (Throwable t) {
      Throwable cause = t.getCause();
      return "threw "
          + t.getClass().getName()
          + (cause != null ? " caused by " + cause.getClass().getName() : "");
    }
  }
}
