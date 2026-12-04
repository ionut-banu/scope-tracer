package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import jdk.jfr.Recording;

/**
 * The same program run three ways, for {@link ProducerWrapperIT} (#90): {@code args[1]} is {@code
 * "agent"} (plain {@link StructuredTaskScope}s, run with {@code -javaagent}), {@code "traced"}
 * ({@link TracedScope}, no agent) or {@code "plain"} (plain scopes, no agent, nothing recorded).
 * The recording is written to {@code args[0]}.
 *
 * <p>Each scope forks tasks that end in a way the task wrapper of both producers has to pass
 * through untouched: an exception whose {@code getMessage()} or {@code toString()} throws, and an
 * {@link InterruptedException} with the interrupt flag clear or set. A {@link FlagJoiner} records,
 * in {@code onComplete} (which runs on the task's thread right after the task), each subtask's
 * state and whether that thread is interrupted.
 *
 * <p>Prints, one per line: {@code outcome <scope>=<what join returned or threw>}, never calling the
 * task exception's {@code getMessage()} or {@code toString()}.
 */
public final class ProducerWrapperSubject {

  private static String mode;

  private ProducerWrapperSubject() {}

  /** {@code getMessage()} throws a {@link RuntimeException}. */
  static final class BadMessage extends RuntimeException {
    @Override
    public String getMessage() {
      throw new UnsupportedOperationException("getMessage");
    }
  }

  /** {@code getMessage()} throws an {@link Error}. */
  static final class BadMessageError extends RuntimeException {
    @Override
    public String getMessage() {
      throw new AssertionError("getMessage");
    }
  }

  /** {@code getMessage()} is fine; {@code toString()}, which a stack trace prints, throws. */
  static final class BadToString extends RuntimeException {
    BadToString() {
      super("fine");
    }

    @Override
    public String toString() {
      throw new AssertionError("toString");
    }
  }

  /**
   * Records {@code <label>:<state>:<interrupted>} for every {@code onComplete}, on the task's
   * thread; cancels the scope when a task fails with an {@link IllegalStateException}. {@code
   * result()} is the record.
   */
  static final class FlagJoiner implements Joiner<Object, List<String>, RuntimeException> {
    private final List<String> seen = Collections.synchronizedList(new ArrayList<>());

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      boolean interrupted = Thread.currentThread().isInterrupted();
      String label = String.valueOf(LABEL.get());
      seen.add(label + ":" + subtask.state() + ":" + interrupted);
      return subtask.state() == Subtask.State.FAILED
          && subtask.exception() instanceof IllegalStateException;
    }

    @Override
    public List<String> result() {
      return List.copyOf(seen);
    }

    @Override
    public List<String> timeout() {
      return List.copyOf(seen);
    }
  }

  /** The label of the task running on this thread, set by {@link #labelled}. */
  private static final ThreadLocal<String> LABEL = new ThreadLocal<>();

  public static void main(String[] args) throws Exception {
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

  private static void run() throws Exception {
    badExceptions();
    interruptFlag();
  }

  /** The subtask's exception is the task's own, whatever its message or string does. */
  private static void badExceptions() throws Exception {
    for (var bad :
        List.<Callable<Object>>of(
            () -> {
              throw new BadMessage();
            },
            () -> {
              throw new BadMessageError();
            },
            () -> {
              throw new BadToString();
            })) {
      String name;
      try {
        bad.call();
        throw new IllegalStateException("did not throw");
      } catch (RuntimeException e) {
        name = "bad-" + e.getClass().getSimpleName();
      }
      scope(name, Joiner.awaitAllSuccessfulOrThrow(), List.of(bad));
      scope(name + "-allUntil", Joiner.allUntil(s -> false), List.of(bad));
    }
  }

  /** What {@code onComplete} sees of the task thread's interrupt flag. */
  private static void interruptFlag() throws Exception {
    scope(
        "own-interrupt",
        new FlagJoiner(),
        List.of(
            labelled(
                "a",
                () -> {
                  throw new InterruptedException("own");
                })));
    scope(
        "own-interrupt-flag-set",
        new FlagJoiner(),
        List.of(
            labelled(
                "a",
                () -> {
                  Thread.currentThread().interrupt();
                  throw new InterruptedException("own, flag set");
                })));
    scope(
        "succeeds-flag-set",
        new FlagJoiner(),
        List.of(
            labelled(
                "a",
                () -> {
                  Thread.currentThread().interrupt();
                  return "ok";
                })));
    var started = new CountDownLatch(1);
    scope(
        "cancelled-by-sibling",
        new FlagJoiner(),
        List.of(
            labelled(
                "sleeper",
                () -> {
                  started.countDown();
                  new CountDownLatch(1).await(); // until the scope is cancelled
                  return "never";
                }),
            labelled(
                "failer",
                () -> {
                  started.await();
                  throw new IllegalStateException("boom");
                })));
  }

  private static Callable<Object> labelled(String label, Callable<Object> task) {
    return () -> {
      LABEL.set(label);
      return task.call();
    };
  }

  // --- harness ---

  @FunctionalInterface
  interface Join {
    Object join() throws Throwable;
  }

  /** Opens {@code name} with {@code joiner} the mode's way, forks {@code tasks}, joins, closes. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  private static void scope(String name, Joiner<?, ?, ?> joiner, List<Callable<Object>> tasks)
      throws Exception {
    String outcome;
    if (mode.equals("traced")) {
      try (TracedScope scope = TracedScope.open(name, (Joiner) joiner)) {
        for (Callable<Object> task : tasks) scope.fork(task);
        outcome = describe(scope::join);
      }
    } else {
      try (StructuredTaskScope scope =
          StructuredTaskScope.open((Joiner) joiner, cfg -> cfg.withName(name))) {
        for (Callable<Object> task : tasks) scope.fork(task);
        outcome = describe(scope::join);
      }
    }
    System.out.println("outcome " + name + "=" + outcome);
  }

  /** What {@code join} returned or threw, by class only: the exceptions here cannot be printed. */
  private static String describe(Join join) {
    try {
      Object result = join.join();
      if (result instanceof List<?> list) {
        var items = new ArrayList<String>();
        for (Object o : list) {
          items.add(
              o instanceof Subtask<?> s
                  ? "subtask:"
                      + s.state()
                      + (s.state() == Subtask.State.FAILED
                          ? ":" + s.exception().getClass().getName()
                          : "")
                  : String.valueOf(o));
        }
        return "returned " + items;
      }
      return "returned " + result;
    } catch (Throwable t) {
      Throwable cause = t.getCause();
      return "threw "
          + t.getClass().getName()
          + (cause != null ? " caused by " + cause.getClass().getName() : "");
    }
  }
}
