package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Recording;

/**
 * The scopes of {@link ProducerCloseCauseIT} (#250), the same program for every producer. {@code
 * args[1]} picks it: {@code agent} uses plain {@link StructuredTaskScope}s and is run with {@code
 * -javaagent}; {@code traced} uses {@link TracedScope} without the agent; {@code plain} uses plain
 * scopes without the agent. The recording, of every scope-tracer event and of this program's own
 * {@link JoinThrew}, is written to {@code args[0]}.
 *
 * <p>Rows of the measurement on #250, {@value #RUNS} scopes each, named {@code <row>-<nn>}: {@code
 * a} (owner interrupted while blocked in {@code join()}, two tasks running, try-with-resources),
 * {@code b2} (owner interrupted in {@code join()}, {@code close()} called later), {@code c} ({@code
 * close()} with two tasks running and no {@code join()}), {@code d} ({@code close()} after a {@code
 * join()} that returned). Then one scope each: {@code b1} (a task fails under the default joiner),
 * {@code b1-interrupted} (the same, the owner interrupted too once the joiner cancelled), {@code
 * timeout} (the timeout expires while the owner is in {@code join()}), {@code timeout-no-join} (it
 * expires before a {@code close()} with no {@code join()}), {@code not-owner} ({@code close()} from
 * another thread, then from the owner), {@code second-close} (row (c), closed twice), {@code empty}
 * (no task, no {@code join()}), {@code c-joiner} (row (c) under a joiner that cancels on a success,
 * its task returning while the owner is in {@code close()}), {@value #NESTED_A} with {@value
 * #NESTED_B} (a task of A owns B, blocked in {@code B.join()} when A's joiner cancels), and two
 * scopes named {@value #SAME}, the first closed before {@code join()}, the second joined.
 *
 * <p>For each scope it prints one line, {@code scope=<name> <behaviour>}: what {@code join()} and
 * each {@code close()} returned or threw, the owner's interrupt status after each, {@code
 * isCancelled()} just before and just after each {@code close()}, and how many tasks saw {@code
 * InterruptedException}. No {@code Thread.sleep}: latches, and a spin on the owner's state.
 */
public final class ProducerCloseCauseSubject {

  static final int RUNS = 20;
  static final String NESTED_A = "nested-a";
  static final String NESTED_B = "nested-b";
  static final String SAME = "same-name";
  static final String JOIN_THREW = "issue250.JoinThrew";

  private static boolean traced;

  private ProducerCloseCauseSubject() {}

  /** Committed on the owner thread right after its {@code join()} threw, caller side. */
  @Name(JOIN_THREW)
  @Label("join() threw")
  public static final class JoinThrew extends Event {
    @Label("Scope name")
    public String scopeName;
  }

  public static void main(String[] args) throws Throwable {
    traced = "traced".equals(args[1]);
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.enable(JOIN_THREW);
      recording.start();
      for (int i = 1; i <= RUNS; i++) {
        String n = String.format("-%02d", i);
        rowA("a" + n);
        rowB2("b2" + n);
        rowC("c" + n);
        rowD("d" + n);
      }
      rowB1("b1");
      rowB1Interrupted("b1-interrupted");
      timeout("timeout");
      timeoutWithoutJoin("timeout-no-join");
      notOwner("not-owner");
      secondClose("second-close");
      empty("empty");
      cJoiner("c-joiner");
      nested();
      rowC(SAME);
      rowD(SAME);
      recording.stop();
      recording.dump(Path.of(args[0]));
    }
  }

  // --- rows (a) to (d) ---

  private static void rowA(String name) throws Throwable {
    var run = new Run(name, 2);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
    try (scope) {
      scope.fork(run.blocking());
      scope.fork(run.blocking());
      run.running.await();
      var joining = interruptWhenBlocked(Thread.currentThread());
      joining.set(true);
      run.join(scope);
      run.beforeClose(scope);
    }
    run.afterClose(scope, null);
    run.print();
  }

  private static void rowB2(String name) throws Throwable {
    var run = new Run(name, 2);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
    scope.fork(run.blocking());
    scope.fork(run.blocking());
    run.running.await();
    Thread.currentThread().interrupt();
    run.join(scope);
    run.close(scope);
    run.print();
  }

  private static void rowC(String name) throws Throwable {
    var run = new Run(name, 2);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
    scope.fork(run.blocking());
    scope.fork(run.blocking());
    run.running.await();
    run.close(scope);
    run.print();
  }

  private static void rowD(String name) throws Throwable {
    var run = new Run(name, 0);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
    scope.fork(() -> "a");
    scope.fork(() -> "b");
    run.join(scope);
    run.close(scope);
    run.print();
  }

  // --- the other cases ---

  private static void rowB1(String name) throws Throwable {
    var run = new Run(name, 1);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
    scope.fork(run.blocking());
    scope.fork(
        () -> {
          run.running.await();
          throw new IllegalStateException("fails");
        });
    run.join(scope);
    run.close(scope);
    run.print();
  }

  private static void rowB1Interrupted(String name) throws Throwable {
    var run = new Run(name, 0);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
    var failing = new AtomicReference<Thread>();
    scope.fork(
        () -> {
          failing.set(Thread.currentThread());
          throw new IllegalStateException("fails");
        });
    while (!scope.isCancelled()) Thread.onSpinWait();
    // Wait for the failed task's thread to end. Otherwise whether join() sees the owner's
    // interrupt (InterruptedException) or finds no thread left to wait for (ExecutionException,
    // the interrupt still set) depends on how far that thread got: a race, not the producer.
    failing.get().join();
    Thread.currentThread().interrupt();
    run.join(scope);
    Thread.interrupted();
    run.close(scope);
    run.print();
  }

  private static void timeout(String name) throws Throwable {
    var run = new Run(name, 1);
    var scope =
        open(
            name,
            Joiner.<Object>allUntil(s -> false),
            cfg -> cfg.withTimeout(Duration.ofMillis(100)));
    scope.fork(run.blocking());
    run.running.await();
    run.join(scope);
    run.close(scope);
    run.print();
  }

  /** The timeout expires with no {@code join()}: cancelled before close(), which adds nothing. */
  private static void timeoutWithoutJoin(String name) throws Throwable {
    var run = new Run(name, 1);
    var scope =
        open(
            name,
            Joiner.<Object>allUntil(s -> false),
            cfg -> cfg.withTimeout(Duration.ofMillis(100)));
    scope.fork(run.blocking());
    run.running.await();
    while (!scope.isCancelled()) Thread.onSpinWait();
    run.close(scope);
    run.print();
  }

  private static void notOwner(String name) throws Throwable {
    var run = new Run(name, 1);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
    scope.fork(run.blocking());
    run.running.await();
    var other =
        Thread.ofPlatform()
            .start(
                () -> {
                  boolean before = scope.isCancelled();
                  Throwable t = catching(scope::close);
                  run.sb
                      .append(" other-close=")
                      .append(outcome(t))
                      .append(" cancelled=")
                      .append(before)
                      .append('/')
                      .append(scope.isCancelled());
                });
    other.join();
    run.close(scope);
    run.print();
  }

  private static void secondClose(String name) throws Throwable {
    var run = new Run(name, 1);
    var scope = open(name, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
    scope.fork(run.blocking());
    run.running.await();
    run.close(scope);
    run.close(scope);
    run.print();
  }

  private static void empty(String name) throws Throwable {
    var run = new Run(name, 0);
    run.close(open(name, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity()));
    run.print();
  }

  /** Cancels on the first success: what a task returning during the owner's close() would do. */
  static final class FirstSuccess implements Joiner<Object, Object, RuntimeException> {
    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      return subtask.state() == Subtask.State.SUCCESS;
    }

    @Override
    public Object result() {
      return null;
    }

    @Override
    public Object timeout() {
      return null;
    }
  }

  private static void cJoiner(String name) throws Throwable {
    var run = new Run(name, 1);
    var scope = open(name, new FirstSuccess(), UnaryOperator.identity());
    scope.fork(run.ignoresInterrupt());
    run.running.await();
    run.close(scope);
    run.print();
  }

  /**
   * A's default joiner cancels on a failure while its task T is blocked in {@code B.join()}; B has
   * one task blocking and one that returns when interrupted. T closes B with try-with-resources.
   */
  private static void nested() throws Throwable {
    var runA = new Run(NESTED_A, 0);
    var runB = new Run(NESTED_B, 2);
    var inJoin = new AtomicBoolean();
    var owner = new java.util.concurrent.atomic.AtomicReference<Thread>();
    var a = open(NESTED_A, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
    a.fork(
        () -> {
          owner.set(Thread.currentThread());
          var b = open(NESTED_B, Joiner.awaitAllSuccessfulOrThrow(), UnaryOperator.identity());
          try (b) {
            b.fork(runB.blocking());
            b.fork(runB.ignoresInterrupt());
            runB.running.await();
            inJoin.set(true);
            runB.join(b);
            runB.beforeClose(b);
          }
          runB.afterClose(b, null);
          return "t";
        });
    a.fork(
        () -> {
          while (!(inJoin.get() && owner.get().getState() == Thread.State.WAITING)) {
            Thread.yield();
          }
          throw new IllegalStateException("A fails");
        });
    runA.join(a);
    runA.close(a);
    runB.print();
    runA.print();
  }

  // --- one scope's run ---

  /** What one scope did, as one line. */
  static final class Run {
    final String name;
    final CountDownLatch running;
    final AtomicInteger interrupted = new AtomicInteger();
    final StringBuilder sb = new StringBuilder();
    private boolean before;

    /** A run of {@code name} whose {@code running} latch waits for {@code tasks} tasks. */
    Run(String name, int tasks) {
      this.name = name;
      this.running = new CountDownLatch(tasks);
    }

    /** Counts itself running, blocks until interrupted, then counts the interrupt. */
    Callable<Object> blocking() {
      return () -> {
        running.countDown();
        try {
          new CountDownLatch(1).await();
          return "never";
        } catch (InterruptedException e) {
          interrupted.incrementAndGet();
          throw e;
        }
      };
    }

    /** Counts itself running, waits until interrupted, then returns: ignores the interrupt. */
    Callable<Object> ignoresInterrupt() {
      return () -> {
        running.countDown();
        try {
          new CountDownLatch(1).await();
        } catch (InterruptedException ignored) {
          interrupted.incrementAndGet();
        }
        return "ignored";
      };
    }

    void join(Scope scope) {
      Throwable t = catching(scope::join);
      if (t != null) {
        var e = new JoinThrew();
        e.scopeName = name;
        e.commit();
      }
      sb.append(" join=")
          .append(outcome(t))
          .append(" owner=")
          .append(Thread.currentThread().isInterrupted());
    }

    void beforeClose(Scope scope) {
      before = scope.isCancelled();
    }

    void afterClose(Scope scope, Throwable t) {
      sb.append(" close=")
          .append(outcome(t))
          .append(" owner=")
          .append(Thread.interrupted())
          .append(" cancelled=")
          .append(before)
          .append('/')
          .append(scope.isCancelled());
    }

    void close(Scope scope) {
      beforeClose(scope);
      Throwable t = catching(scope::close);
      afterClose(scope, t);
    }

    void print() {
      System.out.println("scope=" + name + sb + " interrupted=" + interrupted.get());
    }
  }

  // --- helpers ---

  /** Interrupts {@code owner} once the flag is set and it is blocked; spins, never sleeps. */
  private static AtomicBoolean interruptWhenBlocked(Thread owner) {
    var joining = new AtomicBoolean();
    Thread.ofPlatform()
        .daemon()
        .start(
            () -> {
              while (!(joining.get() && owner.getState() == Thread.State.WAITING)) {
                Thread.yield();
              }
              owner.interrupt();
            });
    return joining;
  }

  /** A plain or a traced scope, whichever this run uses. */
  record Scope(StructuredTaskScope<Object, ?, ?> plainScope, TracedScope<Object, ?, ?> tracedScope)
      implements AutoCloseable {
    Subtask<Object> fork(Callable<Object> task) {
      return plainScope != null ? plainScope.fork(task) : tracedScope.fork(task);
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
