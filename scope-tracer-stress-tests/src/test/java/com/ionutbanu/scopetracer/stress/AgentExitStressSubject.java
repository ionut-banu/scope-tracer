package com.ionutbanu.scopetracer.stress;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/**
 * Forked-JVM driver for {@link AgentExitStressIT}. Uses plain {@link StructuredTaskScope}, so the
 * scope-tracer agent is the only producer. It starts no recording of its own: the recording comes
 * from the agent's {@code record} argument or from {@code -XX:StartFlightRecording}.
 *
 * <p>Args: {@code <threads>}. {@code threads} virtual threads each open {@value #HELD_SCOPE} and
 * leave it open with one blocked task; another {@code threads} virtual threads open and close
 * {@value #LOOP_SCOPE} in a loop. Once every held scope has its task running and every looping
 * thread has closed one scope, it prints {@value #READY} and calls {@code System.exit(7)} while all
 * of them are still running.
 */
public final class AgentExitStressSubject {

  static final String HELD_SCOPE = "stress-exit-held";
  static final String LOOP_SCOPE = "stress-exit-loop";
  static final String READY = "ready";
  static final int EXIT_CODE = 7;

  private AgentExitStressSubject() {}

  public static void main(String[] args) throws Exception {
    int threads = Integer.parseInt(args[0]);
    var held = new CountDownLatch(threads);
    var looped = new CountDownLatch(threads);

    for (int i = 0; i < threads; i++) {
      Thread.ofVirtual().start(() -> hold(held));
      Thread.ofVirtual().start(() -> loop(looped));
    }
    held.await();
    looped.await();
    System.out.println(READY);
    System.out.flush();
    System.exit(EXIT_CODE);
  }

  /** Opens {@value #HELD_SCOPE}, forks a task that never ends and joins: never closes. */
  private static void hold(CountDownLatch held) {
    try (var scope =
        StructuredTaskScope.open(Joiner.awaitAllSuccessfulOrThrow(), c -> c.withName(HELD_SCOPE))) {
      // TaskForked is committed when fork() returns (#91): the task reports itself running only
      // after that, so a recording written at exit holds the fork.
      var forked = new CountDownLatch(1);
      scope.fork(
          () -> {
            forked.await();
            held.countDown();
            new CountDownLatch(1).await();
            return null;
          });
      forked.countDown();
      scope.join();
    } catch (Exception e) {
      // the task never finishes; the JVM exits around it
    }
  }

  /** Opens and closes {@value #LOOP_SCOPE} until the JVM exits. */
  private static void loop(CountDownLatch looped) {
    var closed = new AtomicInteger();
    try {
      while (true) {
        try (var scope =
            StructuredTaskScope.open(
                Joiner.awaitAllSuccessfulOrThrow(), c -> c.withName(LOOP_SCOPE))) {
          for (int t = 0; t < 3; t++) {
            scope.fork(
                () -> {
                  LockSupport.parkNanos(100_000L);
                  return 1;
                });
          }
          scope.join();
        }
        if (closed.incrementAndGet() == 1) {
          looped.countDown();
        }
      }
    } catch (Exception e) {
      // exit interrupts nothing here; reaching this means the loop failed, and main still exits
    }
  }
}
