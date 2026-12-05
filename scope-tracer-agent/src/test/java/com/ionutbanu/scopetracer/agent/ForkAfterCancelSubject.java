package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicInteger;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

/**
 * The programs of {@link ForkAfterCancelIT} (#248), and the oracle for it: {@code java
 * --enable-preview [-javaagent:<agent jar>] -cp <test classes>[:<core jar>]
 * com.ionutbanu.scopetracer.agent.ForkAfterCancelSubject <out.jfr> agent|traced
 * after-cancel|on-fork <runs>}.
 *
 * <p>{@code args[1]} picks the producer: {@code agent} uses plain {@link StructuredTaskScope}s and
 * is run with {@code -javaagent}; {@code traced} uses {@link TracedScope} without the agent. {@code
 * args[2]} picks the program, run {@code args[3]} times, each run in its own scope named after the
 * program and the run ({@code after-cancel-1}, ...):
 *
 * <ul>
 *   <li>{@value #AFTER_CANCEL}: the program of {@code
 *       JfrParserTest.taskForkedAfterCancellationHasTheThreadItsRecordingHolds}. Under the default
 *       joiner task 1 (A) fails, the owner waits on its own thread until the scope is cancelled,
 *       forks task 2 (B) and joins.
 *   <li>{@value #ON_FORK}: a joiner that cancels in {@code onFork}: task 1 blocks, and the joiner's
 *       {@code onFork} for task 2 returns {@code true}.
 * </ul>
 *
 * <p>The recording, of every scope-tracer event, is written to {@code args[0]}. Then, for every
 * task 2, one line: {@code task2 <scope> forked=<yes|no> ran=<yes|no> completion=<type|none>
 * forkMinusCancelNanos=<n|no-cancel>}, from the recording just written. No {@code Thread.sleep}.
 */
public final class ForkAfterCancelSubject {

  static final String AFTER_CANCEL = "after-cancel";
  static final String ON_FORK = "on-fork";
  static final String RACE = "race";

  private static final String PREFIX = "com.ionutbanu.scopetracer.";
  private static final Duration WAIT = Duration.ofSeconds(10);

  private static boolean traced;

  /** The scopes whose task 2 body ran, in the race program: what the JDK did, not the events. */
  private static final Set<String> ran = ConcurrentHashMap.newKeySet();

  private ForkAfterCancelSubject() {}

  public static void main(String[] args) throws Throwable {
    var jfr = Path.of(args[0]);
    traced = "traced".equals(args[1]);
    String program = args[2];
    int runs = Integer.parseInt(args[3]);
    try (var recording = new Recording()) {
      recording.enable(PREFIX + "*");
      recording.start();
      for (int run = 1; run <= runs; run++) {
        String name = program + "-" + run;
        switch (program) {
          case AFTER_CANCEL -> afterCancel(name);
          case ON_FORK -> onFork(name);
          case RACE -> race(name, run);
          default -> throw new IllegalArgumentException("unknown program " + program);
        }
      }
      recording.stop();
      recording.dump(jfr);
    }
    printTask2(jfr);
  }

  // --- the programs ---

  private static void afterCancel(String name) throws Throwable {
    try (var s = open(name, Joiner.awaitAllSuccessfulOrThrow())) {
      s.fork(
          () -> {
            throw new IllegalStateException("A fails");
          });
      // Polled on the owner thread, as the JfrParserTest program does.
      long deadline = System.nanoTime() + WAIT.toNanos();
      while (!s.isCancelled()) {
        if (System.nanoTime() > deadline) throw new AssertionError(name + " was not cancelled");
        Thread.onSpinWait();
      }
      s.fork(() -> "B");
      joinQuietly(s);
    }
  }

  /**
   * A non-polling owner racing its fork against a subtask's cancel: task 1 (A) fails once released,
   * the owner releases it, busy-waits {@code (run % 64) * 2} microseconds, and forks task 2 (B)
   * without asking {@code isCancelled()}. The wait sweeps the fork across the moment A's failure
   * cancels the scope.
   */
  private static void race(String name, int run) throws Throwable {
    var release = new CountDownLatch(1);
    try (var s = open(name, Joiner.awaitAllSuccessfulOrThrow())) {
      s.fork(
          () -> {
            release.await();
            throw new IllegalStateException("A fails");
          });
      release.countDown();
      long until = System.nanoTime() + (run % 64) * 2_000L;
      while (System.nanoTime() < until) Thread.onSpinWait();
      s.fork(
          () -> {
            ran.add(name);
            return "B";
          });
      joinQuietly(s);
    }
  }

  /** Cancels the scope from {@code onFork} for the second fork, and never otherwise. */
  static final class CancelOnSecondFork implements Joiner<Object, String, RuntimeException> {
    private final AtomicInteger forks = new AtomicInteger();

    @Override
    public boolean onFork(Subtask<Object> subtask) {
      return forks.incrementAndGet() == 2;
    }

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      return false;
    }

    @Override
    public String result() {
      return "joined";
    }

    @Override
    public String timeout() {
      return "timed out";
    }
  }

  private static void onFork(String name) throws Throwable {
    var running = new CountDownLatch(1);
    try (var s = open(name, new CancelOnSecondFork())) {
      s.fork(
          () -> {
            running.countDown();
            new CountDownLatch(1).await();
            return "never";
          });
      running.await();
      s.fork(() -> "the fork whose onFork cancels");
      joinQuietly(s);
    }
  }

  // --- what the recording holds ---

  private static void printTask2(Path jfr) throws Exception {
    var forks = new TreeMap<String, Instant>();
    var cancels = new HashMap<String, Instant>();
    var completions = new HashMap<String, String>();
    for (var e : RecordingFile.readAllEvents(jfr)) {
      String type = e.getEventType().getName();
      if (!type.startsWith(PREFIX)) continue;
      String scope = e.getString("scopeName");
      String shortType = type.substring(PREFIX.length());
      switch (shortType) {
        case "ScopeOpened" -> forks.putIfAbsent(scope, null);
        case "ScopeCancelled" -> cancels.put(scope, e.getStartTime());
        case "TaskForked" -> {
          if (e.getLong("taskId") == 2) forks.put(scope, e.getStartTime());
        }
        case "TaskSucceeded", "TaskFailed", "TaskCancelled" -> {
          if (e.getLong("taskId") == 2) completions.put(scope, shortType);
        }
        default -> {
          // ScopeClosed: not about task 2
        }
      }
    }
    for (Map.Entry<String, Instant> entry : forks.entrySet()) {
      String scope = entry.getKey();
      Instant fork = entry.getValue();
      Instant cancel = cancels.get(scope);
      System.out.println(
          "task2 "
              + scope
              + " forked="
              + (fork != null ? "yes" : "no")
              + " ran="
              + (ran.contains(scope) ? "yes" : "no")
              + " completion="
              + completions.getOrDefault(scope, "none")
              + " forkMinusCancelNanos="
              + (fork == null || cancel == null
                  ? "no-cancel"
                  : String.valueOf(Duration.between(cancel, fork).toNanos())));
    }
  }

  // --- helpers ---

  /** A plain or a traced scope, whichever this run uses. */
  record Scope(StructuredTaskScope<Object, ?, ?> plainScope, TracedScope<Object, ?, ?> tracedScope)
      implements AutoCloseable {
    Subtask<Object> fork(Callable<Object> task) {
      return plainScope != null ? plainScope.fork(task) : tracedScope.fork(task);
    }

    boolean isCancelled() {
      return plainScope != null ? plainScope.isCancelled() : tracedScope.isCancelled();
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
      // after-cancel's join throws A's failure; what it throws is not what this subject records
    }
  }
}
