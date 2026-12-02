package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicInteger;
import jdk.jfr.Recording;

/**
 * The scopes of {@link ProducerCancelIT}, the same program for every producer (#65). {@code
 * args[1]} picks it: {@code agent} uses plain {@link StructuredTaskScope}s and is run with {@code
 * -javaagent}; {@code traced} uses {@link TracedScope} without the agent; {@code plain} uses plain
 * scopes without the agent, for the joiner comparison. The recording, of every scope-tracer event,
 * is written to {@code args[0]}.
 *
 * <p>Scopes, by name: {@value #FAIL_FAST} (default joiner: a task throws while one sibling blocks
 * and another swallows every interrupt and returns once released), {@value #ANY} ({@code
 * anySuccessfulOrThrow}: a failure, a blocked task, then a winner), {@value #QUORUM} (a quorum of
 * two with a failing replica), {@value #NONE} (default joiner, every task returns), {@value
 * #TWO_FAILURES} (two tasks released together, both throwing), and {@value #NESTED_OUTER}, whose
 * task opens {@value #NESTED_INNER}, which fails fast. No {@code Thread.sleep}: latches only.
 *
 * <p>Then, unrecorded by name, a counting joiner and a joiner whose {@code onComplete} throws: the
 * subject prints {@code counting=...} and {@code throwing=...}, which must be the same for every
 * producer.
 */
public final class ProducerCancelSubject {

  static final String FAIL_FAST = "cancel-fail-fast";
  static final String ANY = "cancel-any";
  static final String QUORUM = "cancel-quorum";
  static final String NONE = "cancel-none";
  static final String TWO_FAILURES = "cancel-two-failures";
  static final String NESTED_OUTER = "cancel-nested-outer";
  static final String NESTED_INNER = "cancel-nested-inner";

  private static boolean traced;

  private ProducerCancelSubject() {}

  public static void main(String[] args) throws Throwable {
    traced = "traced".equals(args[1]);
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      failFast();
      any();
      quorum();
      none();
      twoFailures();
      nested();
      System.out.println("counting=" + counting());
      System.out.println("throwing=" + throwing());
      recording.stop();
      recording.dump(Path.of(args[0]));
    }
  }

  // --- the scopes ---

  private static void failFast() throws Throwable {
    var running = new CountDownLatch(2);
    var release = new CountDownLatch(1);
    try (var s = open(FAIL_FAST, Joiner.awaitAllSuccessfulOrThrow())) {
      s.fork(
          () -> {
            running.await();
            throw new IllegalStateException("fails");
          });
      s.fork(
          () -> {
            running.countDown();
            new CountDownLatch(1).await();
            return "never";
          });
      s.fork(
          () -> {
            running.countDown();
            while (true) {
              try {
                release.await();
                return "stubborn";
              } catch (InterruptedException swallowed) {
                // ignored on purpose
              }
            }
          });
      joinQuietly(s);
      release.countDown();
    }
  }

  private static void any() throws Throwable {
    try (var s = open(ANY, Joiner.anySuccessfulOrThrow())) {
      Subtask<Object> failing =
          s.fork(
              () -> {
                throw new IllegalStateException("fails");
              });
      while (failing.state() != Subtask.State.FAILED) {
        Thread.onSpinWait();
      }
      var blocked = new CountDownLatch(1);
      s.fork(
          () -> {
            blocked.countDown();
            new CountDownLatch(1).await();
            return "never";
          });
      blocked.await();
      s.fork(() -> "winner");
      joinQuietly(s);
    }
  }

  /** A quorum of two, as {@code GalleryScenarios.customJoiner}. */
  record Quorum(int needed, List<Object> results)
      implements Joiner<Object, List<Object>, RuntimeException> {
    Quorum(int needed) {
      this(needed, Collections.synchronizedList(new ArrayList<>()));
    }

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      if (subtask.state() == Subtask.State.SUCCESS) {
        results.add(subtask.get());
      }
      return results.size() >= needed;
    }

    @Override
    public List<Object> result() {
      return List.copyOf(results);
    }

    @Override
    public List<Object> timeout() {
      return List.copyOf(results);
    }
  }

  private static void quorum() throws Throwable {
    var slow = new CountDownLatch(1);
    try (var s = open(QUORUM, new Quorum(2))) {
      s.fork(
          () -> {
            throw new IllegalStateException("replica down");
          });
      s.fork(
          () -> {
            slow.countDown();
            new CountDownLatch(1).await();
            return "never";
          });
      s.fork(
          () -> {
            slow.await();
            return "r1";
          });
      s.fork(
          () -> {
            slow.await();
            return "r2";
          });
      joinQuietly(s);
    }
  }

  private static void none() throws Throwable {
    try (var s = open(NONE, Joiner.awaitAllSuccessfulOrThrow())) {
      s.fork(() -> "a");
      s.fork(() -> "b");
      joinQuietly(s);
    }
  }

  private static void twoFailures() throws Throwable {
    var running = new CountDownLatch(2);
    var go = new CountDownLatch(1);
    try (var s = open(TWO_FAILURES, Joiner.awaitAllSuccessfulOrThrow())) {
      for (int i = 0; i < 2; i++) {
        s.fork(
            () -> {
              running.countDown();
              go.await();
              throw new IllegalStateException("both fail");
            });
      }
      running.await();
      go.countDown();
      joinQuietly(s);
    }
  }

  private static void nested() throws Throwable {
    try (var outer = open(NESTED_OUTER, Joiner.awaitAllSuccessfulOrThrow())) {
      outer.fork(
          () -> {
            var blocked = new CountDownLatch(1);
            try (var inner = open(NESTED_INNER, Joiner.awaitAllSuccessfulOrThrow())) {
              inner.fork(
                  () -> {
                    blocked.countDown();
                    new CountDownLatch(1).await();
                    return "never";
                  });
              inner.fork(
                  () -> {
                    blocked.await();
                    throw new IllegalStateException("inner fails");
                  });
              joinQuietly(inner);
            }
            return "outer task done";
          });
      joinQuietly(outer);
    }
  }

  // --- the joiner comparison ---

  /** Counts every call of each method; records each completion's state; cancels on a failure. */
  static final class CountingJoiner implements Joiner<Object, String, RuntimeException> {
    final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
    final List<String> states = Collections.synchronizedList(new ArrayList<>());
    final CountDownLatch successSeen = new CountDownLatch(1);

    private void count(String method) {
      calls.computeIfAbsent(method, k -> new AtomicInteger()).incrementAndGet();
    }

    @Override
    public boolean onFork(Subtask<Object> subtask) {
      count("onFork");
      return false;
    }

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      count("onComplete");
      states.add(subtask.state().name());
      if (subtask.state() == Subtask.State.SUCCESS) successSeen.countDown();
      return subtask.state() == Subtask.State.FAILED;
    }

    @Override
    public String result() {
      count("result");
      return summary();
    }

    @Override
    public String timeout() {
      count("timeout");
      return summary();
    }

    String summary() {
      var sorted = new ArrayList<>(states);
      Collections.sort(sorted);
      var counts = new TreeMap<String, Integer>();
      calls.forEach((k, v) -> counts.put(k, v.get()));
      return counts + " " + sorted;
    }
  }

  private static String counting() throws Throwable {
    var joiner = new CountingJoiner();
    String joined;
    try (var s = open("counting", joiner)) {
      var blocked = new CountDownLatch(1);
      s.fork(() -> "ok");
      s.fork(
          () -> {
            blocked.countDown();
            new CountDownLatch(1).await();
            return "never";
          });
      s.fork(
          () -> {
            joiner.successSeen.await();
            blocked.await();
            throw new IllegalStateException("fails");
          });
      joined = outcome(s);
    }
    return joined + " after " + joiner.summary();
  }

  /** {@code onComplete} throws; a timeout bounds the run in case {@code join()} never ends. */
  static final class ThrowingJoiner implements Joiner<Object, String, RuntimeException> {
    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      throw new UnsupportedOperationException("onComplete refuses");
    }

    @Override
    public String result() {
      return "result";
    }

    @Override
    public String timeout() {
      return "timeout";
    }
  }

  private static String throwing() throws Throwable {
    var timeout = Duration.ofSeconds(10);
    Scope s =
        traced
            ? new Scope(
                null,
                TracedScope.open("throwing", new ThrowingJoiner(), c -> c.withTimeout(timeout)))
            : new Scope(
                StructuredTaskScope.open(
                    new ThrowingJoiner(), c -> c.withName("throwing").withTimeout(timeout)),
                null);
    try (s) {
      s.fork(() -> "ok");
      return outcome(s);
    }
  }

  // --- helpers ---

  /** A plain or a traced scope, whichever this run uses. */
  record Scope(StructuredTaskScope<Object, ?, ?> plainScope, TracedScope<Object, ?, ?> tracedScope)
      implements AutoCloseable {
    Subtask<Object> fork(Callable<Object> task) {
      return plainScope != null ? plainScope.fork(task) : tracedScope.fork(task);
    }

    Object join() throws Throwable {
      return plainScope != null ? plainScope.join() : tracedScope.join();
    }

    @Override
    public void close() {
      if (plainScope != null) plainScope.close();
      else tracedScope.close();
    }
  }

  private static <R, X extends Throwable> Scope open(String name, Joiner<Object, R, X> joiner) {
    return traced
        ? new Scope(null, TracedScope.open(name, joiner))
        : new Scope(StructuredTaskScope.open(joiner, c -> c.withName(name)), null);
  }

  private static void joinQuietly(Scope s) {
    try {
      s.join();
    } catch (Throwable expected) {
      // the failing scopes throw; what they throw is not what this subject compares
    }
  }

  /** {@code returned <value>}, or the exception chain's classes and messages. */
  private static String outcome(Scope s) {
    try {
      return "returned " + s.join();
    } catch (Throwable t) {
      var sb = new StringBuilder("threw");
      for (Throwable c = t; c != null; c = c.getCause()) {
        sb.append(' ').append(c.getClass().getName()).append(": ").append(c.getMessage());
      }
      return sb.toString();
    }
  }
}
