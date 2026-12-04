package com.ionutbanu.scopetracer.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Configuration;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code ScopeCancelled} from {@link TracedScope} (#65): emitted once, when the scope's joiner
 * first returns {@code true}, and the joiner's behaviour unchanged. Real scopes under a real
 * recording; every recording made here is also checked for the two invariants: at most one {@code
 * ScopeCancelled} per {@code scopeId}, at or before every {@code TaskCancelled} the cancellation
 * caused. A task that ended by its own {@code InterruptedException} before the cancel may come
 * earlier; a test names such tasks, and only they are exempt.
 */
class TracedScopeCancelTest {

  private static final String PREFIX = "com.ionutbanu.scopetracer.";
  private static final String SCOPE_CANCELLED = PREFIX + "ScopeCancelled";
  private static final String TASK_CANCELLED = PREFIX + "TaskCancelled";
  private static final String TASK_SUCCEEDED = PREFIX + "TaskSucceeded";
  private static final String TASK_FAILED = PREFIX + "TaskFailed";

  @TempDir Path tempDir;

  // --- default joiner ---

  /**
   * A task throws while one sibling blocks interruptibly and another swallows every interrupt and
   * returns once released: one {@code ScopeCancelled}, at or after the failure, before the siblings
   * end.
   */
  @Test
  void defaultJoinerFailureEmitsOneScopeCancelledBeforeTheSiblingsEnd() throws Exception {
    var name = "cancel-default";
    var siblingsRunning = new CountDownLatch(2);
    var release = new CountDownLatch(1);
    var events =
        capture(
            name,
            () -> {
              try (var scope = TracedScope.open(name)) {
                scope.fork(
                    "fails",
                    () -> {
                      siblingsRunning.await();
                      throw new IllegalStateException("fails");
                    });
                scope.fork(
                    "interrupted",
                    () -> {
                      siblingsRunning.countDown();
                      new CountDownLatch(1).await();
                      return "never";
                    });
                scope.fork("stubborn", () -> stubborn(siblingsRunning, release));
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
                release.countDown();
              }
            });

    var cancel = only(events, SCOPE_CANCELLED);
    assertThat(cancel.getLong("taskId")).isZero();
    assertThat(cancel.getString("scopeName")).isEqualTo(name);
    assertThat(cancel.getString("threadName")).isNotNull();
    assertThat(cancel.getString("cause")).isEqualTo("joiner");
    assertThat(cancel.getStartTime()).isAfterOrEqualTo(task(events, TASK_FAILED, 1).getStartTime());
    assertThat(task(events, TASK_CANCELLED, 2).getStartTime())
        .isAfterOrEqualTo(cancel.getStartTime());
    assertThat(task(events, TASK_SUCCEEDED, 3).getStartTime())
        .isAfterOrEqualTo(cancel.getStartTime());
  }

  /**
   * A task that throws {@code InterruptedException} on its own, next to a blocked sibling: the
   * scope was not cancelled, so the JDK reports it {@code FAILED} and so does the trace, with a
   * {@code TaskFailed} (#91; it was {@code TaskCancelled}). Its completion comes first and is what
   * makes the default joiner cancel the scope. The one {@code ScopeCancelled} is at or after it and
   * at or before the sibling's {@code TaskCancelled}.
   */
  @Test
  void taskEndingByItsOwnInterruptedExceptionComesBeforeTheCancelItCauses() throws Exception {
    var name = "cancel-own-interrupt";
    var blocked = new CountDownLatch(1);
    var events =
        capture(
            name,
            java.util.Set.of("own-interrupt"),
            () -> {
              try (var scope = TracedScope.open(name)) {
                scope.fork(
                    "own-interrupt",
                    () -> {
                      blocked.await();
                      throw new InterruptedException("on its own");
                    });
                scope.fork(
                    "blocked",
                    () -> {
                      blocked.countDown();
                      new CountDownLatch(1).await();
                      return "never";
                    });
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              }
            });

    var cancel = only(events, SCOPE_CANCELLED);
    var own = task(events, TASK_FAILED, 1);
    assertThat(own.getString("exceptionType")).isEqualTo("java.lang.InterruptedException");
    assertThat(own.getStartTime()).isBeforeOrEqualTo(cancel.getStartTime());
    assertThat(events)
        .noneMatch(
            e -> e.getEventType().getName().equals(TASK_CANCELLED) && e.getLong("taskId") == 1);
    assertThat(task(events, TASK_CANCELLED, 2).getStartTime())
        .isAfterOrEqualTo(cancel.getStartTime());
  }

  // --- anySuccessfulOrThrow ---

  /** A failure, then a success, then a blocked task: the success cancels, the failure does not. */
  @Test
  void anySuccessfulOrThrowIsCancelledByTheSuccessNotTheFailure() throws Exception {
    var name = "cancel-any";
    var events =
        capture(
            name,
            () -> {
              try (var scope = TracedScope.open(name, Joiner.<String>anySuccessfulOrThrow())) {
                Subtask<String> failing =
                    scope.fork(
                        "fails",
                        () -> {
                          throw new IllegalStateException("fails");
                        });
                await()
                    .pollInSameThread()
                    .atMost(Duration.ofSeconds(10))
                    .until(() -> failing.state() == Subtask.State.FAILED);
                var blockedRunning = new CountDownLatch(1);
                scope.fork(
                    "blocked",
                    () -> {
                      blockedRunning.countDown();
                      new CountDownLatch(1).await();
                      return "never";
                    });
                blockedRunning.await();
                scope.fork("winner", () -> "winner");
                assertThat(scope.join()).isEqualTo("winner");
              }
            });

    var cancel = only(events, SCOPE_CANCELLED);
    assertThat(cancel.getStartTime()).isAfter(task(events, TASK_FAILED, 1).getStartTime());
    assertThat(cancel.getStartTime())
        .isAfterOrEqualTo(task(events, TASK_SUCCEEDED, 3).getStartTime());
    assertThat(task(events, TASK_CANCELLED, 2).getStartTime())
        .isAfterOrEqualTo(cancel.getStartTime());
  }

  // --- a custom joiner and allUntil ---

  /** A quorum of two, as GalleryScenarios.customJoiner, with a failing replica among them. */
  record Quorum<T>(int needed, List<T> results) implements Joiner<T, List<T>, RuntimeException> {
    Quorum(int needed) {
      this(needed, Collections.synchronizedList(new ArrayList<>()));
    }

    @Override
    public boolean onComplete(Subtask<T> subtask) {
      if (subtask.state() == Subtask.State.SUCCESS) {
        results.add(subtask.get());
      }
      return results.size() >= needed;
    }

    @Override
    public List<T> result() {
      return List.copyOf(results);
    }

    @Override
    public List<T> timeout() {
      return List.copyOf(results);
    }
  }

  @Test
  void quorumJoinerIsCancelledWhenItsQuorumIsReached() throws Exception {
    var name = "cancel-quorum";
    var events =
        capture(
            name,
            () -> {
              try (var scope = TracedScope.open(name, new Quorum<String>(2))) {
                var slowRunning = new CountDownLatch(1);
                scope.fork(
                    "fails",
                    () -> {
                      throw new IllegalStateException("replica down");
                    });
                scope.fork(
                    "replica-3",
                    () -> {
                      slowRunning.countDown();
                      new CountDownLatch(1).await();
                      return "never";
                    });
                scope.fork(
                    "replica-1",
                    () -> {
                      slowRunning.await();
                      return "r1";
                    });
                scope.fork(
                    "replica-2",
                    () -> {
                      slowRunning.await();
                      return "r2";
                    });
                assertThat(scope.join()).hasSize(2);
              }
            });

    var cancel = only(events, SCOPE_CANCELLED);
    Instant lastSuccess =
        ofType(events, TASK_SUCCEEDED).stream()
            .map(RecordedEvent::getStartTime)
            .max(Instant::compareTo)
            .orElseThrow();
    assertThat(ofType(events, TASK_SUCCEEDED)).hasSize(2);
    assertThat(cancel.getStartTime()).isAfterOrEqualTo(lastSuccess);
    assertThat(task(events, TASK_CANCELLED, 2).getStartTime())
        .isAfterOrEqualTo(cancel.getStartTime());
  }

  @Test
  void allUntilFailedIsCancelledByTheFailure() throws Exception {
    var name = "cancel-all-until";
    var events =
        capture(
            name,
            () -> {
              try (var scope =
                  TracedScope.open(
                      name, Joiner.<String>allUntil(s -> s.state() == Subtask.State.FAILED))) {
                var blockedRunning = new CountDownLatch(1);
                scope.fork(
                    "blocked",
                    () -> {
                      blockedRunning.countDown();
                      new CountDownLatch(1).await();
                      return "never";
                    });
                scope.fork(
                    "fails",
                    () -> {
                      blockedRunning.await();
                      throw new IllegalStateException("fails");
                    });
                scope.join();
              }
            });

    var cancel = only(events, SCOPE_CANCELLED);
    assertThat(cancel.getStartTime()).isAfterOrEqualTo(task(events, TASK_FAILED, 2).getStartTime());
    assertThat(task(events, TASK_CANCELLED, 1).getStartTime())
        .isAfterOrEqualTo(cancel.getStartTime());
  }

  // --- no cancellation ---

  @Test
  void defaultJoinerWithEveryTaskReturningIsNotCancelled() throws Exception {
    var name = "no-cancel-default";
    var events =
        capture(
            name,
            () -> {
              try (var scope = TracedScope.open(name)) {
                scope.fork(() -> "a");
                scope.fork(() -> "b");
                scope.join();
              }
            });

    assertThat(ofType(events, TASK_SUCCEEDED)).hasSize(2);
    assertThat(ofType(events, SCOPE_CANCELLED)).isEmpty();
  }

  @Test
  void allUntilNeverWithAFailingTaskIsNotCancelled() throws Exception {
    var name = "no-cancel-all-until";
    var events =
        capture(
            name,
            () -> {
              try (var scope = TracedScope.open(name, Joiner.<String>allUntil(s -> false))) {
                scope.fork(() -> "a");
                scope.fork(
                    () -> {
                      throw new IllegalStateException("fails");
                    });
                scope.join();
              }
            });

    assertThat(ofType(events, TASK_FAILED)).hasSize(1);
    assertThat(ofType(events, SCOPE_CANCELLED)).isEmpty();
  }

  // --- two failures at once ---

  @Test
  void twoFailuresReleasedTogetherEmitOneScopeCancelled() throws Exception {
    var name = "cancel-two-failures";
    var bothRunning = new CountDownLatch(2);
    var go = new CountDownLatch(1);
    var events =
        capture(
            name,
            () -> {
              try (var scope = TracedScope.open(name)) {
                for (int i = 0; i < 2; i++) {
                  scope.fork(
                      () -> {
                        bothRunning.countDown();
                        go.await();
                        throw new IllegalStateException("both fail");
                      });
                }
                bothRunning.await();
                go.countDown();
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              }
            });

    assertThat(ofType(events, SCOPE_CANCELLED)).hasSize(1);
  }

  // --- other causes: the invariants hold; whether an event was recorded is for QA to report ---

  @Test
  void timeoutWithBlockedTasksKeepsTheInvariants() throws Exception {
    var name = "other-timeout";
    var running = new CountDownLatch(2);
    var events =
        capture(
            name,
            () -> {
              try (var scope =
                  TracedScope.open(name, cfg -> cfg.withTimeout(Duration.ofMillis(100)))) {
                for (int i = 0; i < 2; i++) {
                  scope.fork(
                      () -> {
                        running.countDown();
                        new CountDownLatch(1).await();
                        return null;
                      });
                }
                running.await();
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              }
            });

    assertThat(ofType(events, TASK_CANCELLED)).hasSize(2);
  }

  @Test
  void ownerInterruptedInJoinKeepsTheInvariants() throws Exception {
    var name = "other-owner-interrupted";
    var running = new CountDownLatch(1);
    var events =
        capture(
            name,
            () -> {
              try (var scope = TracedScope.open(name)) {
                scope.fork(
                    () -> {
                      running.countDown();
                      new CountDownLatch(1).await();
                      return null;
                    });
                running.await();
                Thread.currentThread().interrupt();
                assertThatThrownBy(scope::join).isInstanceOf(InterruptedException.class);
                Thread.interrupted();
              }
            });

    assertThat(ofType(events, TASK_CANCELLED)).hasSize(1);
    // the JDK cancels it in close(), and close() records that (#250)
    assertThat(only(events, SCOPE_CANCELLED).getString("cause")).isEqualTo("owner-interrupted");
  }

  @Test
  void closeWithoutJoinWhileATaskBlocksKeepsTheInvariants() throws Exception {
    var name = "other-close-unjoined";
    var running = new CountDownLatch(1);
    var events =
        capture(
            name,
            () -> {
              var scope = TracedScope.open(name);
              scope.fork(
                  () -> {
                    running.countDown();
                    new CountDownLatch(1).await();
                    return null;
                  });
              running.await();
              // the JDK cancels the task, waits for it, then refuses the missing join()
              assertThatThrownBy(scope::close)
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("did not join");
            });

    assertThat(ofType(events, TASK_CANCELLED)).hasSize(1);
    // the JDK cancels it in close(), and close() records that (#250)
    assertThat(only(events, SCOPE_CANCELLED).getString("cause")).isEqualTo("close");
  }

  // --- the joiner's behaviour is unchanged ---

  /**
   * Counts every call of each {@link Joiner} method and records each completed subtask's state.
   * Cancels on the first failure. {@code result()} returns the counts and the sorted states.
   */
  static final class CountingJoiner implements Joiner<String, String, RuntimeException> {
    final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
    final List<String> states = Collections.synchronizedList(new ArrayList<>());
    final CountDownLatch successSeen = new CountDownLatch(1);

    private void count(String method) {
      calls.computeIfAbsent(method, k -> new AtomicInteger()).incrementAndGet();
    }

    @Override
    public boolean onFork(Subtask<String> subtask) {
      count("onFork");
      return false;
    }

    @Override
    public boolean onComplete(Subtask<String> subtask) {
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

  /**
   * What a scope did with a {@link CountingJoiner}: join()'s result or exception, and the calls.
   */
  private record Counted(String joined, String thrown, String after) {}

  /**
   * A task that returns, a task that blocks, and a task that fails once the joiner has seen the
   * success and the blocked task is running: the same joiner calls on every run.
   */
  private static Counted runCounting(
      CountingJoiner joiner, UnaryOperator<Configuration> config, ScopeOpener opener)
      throws Exception {
    String joined = null;
    String thrown = null;
    try (var scope = opener.open(joiner, config)) {
      var blockedRunning = new CountDownLatch(1);
      scope.fork(() -> "ok");
      scope.fork(
          () -> {
            blockedRunning.countDown();
            new CountDownLatch(1).await();
            return "never";
          });
      scope.fork(
          () -> {
            joiner.successSeen.await();
            blockedRunning.await();
            throw new IllegalStateException("fails");
          });
      try {
        joined = scope.join();
      } catch (Exception e) {
        thrown = describe(e);
      }
    }
    return new Counted(joined, thrown, joiner.summary());
  }

  /** Opens a plain or a traced scope with the given joiner, behind one interface. */
  @FunctionalInterface
  interface ScopeOpener {
    Scope open(CountingJoiner joiner, UnaryOperator<Configuration> config);
  }

  /** The three scope methods the counting runs use. */
  interface Scope extends AutoCloseable {
    Subtask<String> fork(java.util.concurrent.Callable<String> task);

    String join() throws Exception;

    @Override
    void close();
  }

  private static Scope plain(
      Joiner<String, String, RuntimeException> joiner, UnaryOperator<Configuration> config) {
    var scope = StructuredTaskScope.open(joiner, config);
    return new Scope() {
      @Override
      public Subtask<String> fork(java.util.concurrent.Callable<String> task) {
        return scope.fork(task);
      }

      @Override
      public String join() throws Exception {
        return scope.join();
      }

      @Override
      public void close() {
        scope.close();
      }
    };
  }

  private static Scope traced(
      Joiner<String, String, RuntimeException> joiner, UnaryOperator<Configuration> config) {
    var scope = TracedScope.open("counting", joiner, config);
    return new Scope() {
      @Override
      public Subtask<String> fork(java.util.concurrent.Callable<String> task) {
        return scope.fork(task);
      }

      @Override
      public String join() throws Exception {
        return scope.join();
      }

      @Override
      public void close() {
        scope.close();
      }
    };
  }

  @Test
  void countingJoinerSeesTheSameCallsUnderAPlainAndATracedScope() throws Exception {
    UnaryOperator<Configuration> config = cfg -> cfg;
    var plainRun = runCounting(new CountingJoiner(), config, (j, c) -> plain(j, c));
    var events =
        capture(
            "counting",
            () -> {
              var tracedRun = runCounting(new CountingJoiner(), config, (j, c) -> traced(j, c));
              assertThat(tracedRun).isEqualTo(plainRun);
            });

    assertThat(plainRun.after()).contains("onFork=3").contains("FAILED");
    assertThat(ofType(events, SCOPE_CANCELLED)).hasSize(1);
  }

  /** A joiner whose {@code onComplete} throws, the same exception on every run. */
  static final class ThrowingJoiner implements Joiner<String, String, RuntimeException> {
    @Override
    public boolean onComplete(Subtask<String> subtask) {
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

  /**
   * The same exception from {@code join()} under both, and no {@code ScopeCancelled}. A timeout
   * bounds both runs, so a JDK that never ends {@code join()} after such a joiner fails the
   * comparison rather than hanging the build.
   */
  @Test
  void joinerWhoseOnCompleteThrowsBehavesTheSameAndEmitsNothing() throws Exception {
    UnaryOperator<Configuration> config = cfg -> cfg.withTimeout(Duration.ofSeconds(10));
    String plainThrown;
    try (var scope = StructuredTaskScope.open(new ThrowingJoiner(), config)) {
      scope.fork(() -> "ok");
      plainThrown = joinOutcome(scope::join);
    }
    var tracedThrown = new String[1];
    var events =
        capture(
            "throwing-joiner",
            () -> {
              try (var scope = TracedScope.open("throwing-joiner", new ThrowingJoiner(), config)) {
                scope.fork(() -> "ok");
                tracedThrown[0] = joinOutcome(scope::join);
              }
            });

    assertThat(tracedThrown[0]).isEqualTo(plainThrown);
    assertThat(ofType(events, SCOPE_CANCELLED)).isEmpty();
  }

  // --- the delegate forwards every Joiner method ---

  /**
   * Fails if the running JDK's {@link Joiner} has a non-static method {@link CancelRecordingJoiner}
   * does not override, as {@code TracedScopeTest}'s mirror test does for {@code
   * StructuredTaskScope}.
   */
  @Test
  void delegateOverridesEveryJoinerMethod() {
    assertThat(notOverridden(CancelRecordingJoiner.class)).isEmpty();
    assertThat(Arrays.stream(Joiner.class.getMethods()).map(Method::getName))
        .contains("onFork", "onComplete", "result");
  }

  /** A joiner overriding only what it must: the check names the methods it left out. */
  @SuppressWarnings("rawtypes")
  static final class Partial implements Joiner {
    @Override
    public Object result() {
      return null;
    }

    @Override
    public Object timeout() {
      return null;
    }
  }

  @Test
  void overrideCheckNamesTheMethodsLeftOut() {
    assertThat(notOverridden(Partial.class)).contains("onFork", "onComplete");
  }

  // --- the forwarding joiner itself, called directly ---

  /** Answers {@code cancel} from {@code onComplete}. */
  static final class Fixed implements Joiner<Object, Object, RuntimeException> {
    volatile boolean cancel;

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      return cancel;
    }

    @Override
    public Object result() {
      return "result";
    }

    @Override
    public Object timeout() {
      return "timeout";
    }
  }

  @Test
  void onlyFalseAnswersEmitNothing() {
    var commits = new AtomicInteger();
    var joiner = new CancelRecordingJoiner(new Fixed(), "calm", e -> commits.incrementAndGet());
    joiner.bind(5L);

    assertThat(joiner.onComplete(null)).isFalse();
    assertThat(joiner.onComplete(null)).isFalse();
    assertThat(commits).hasValue(0);
  }

  /** A failure while emitting loses the event; the joiner's {@code true} still comes back. */
  @Test
  void aFailureWhileEmittingIsSwallowedAndTheAnswerReturned() {
    var fixed = new Fixed();
    fixed.cancel = true;
    var tries = new AtomicInteger();
    var joiner =
        new CancelRecordingJoiner(
            fixed,
            "failing-tracer",
            e -> {
              tries.incrementAndGet();
              throw new IllegalStateException("tracer bug");
            });
    joiner.bind(6L);

    assertThat(joiner.onComplete(null)).isTrue();
    assertThat(joiner.onComplete(null)).isTrue();
    assertThat(tries).as("one attempt, never retried").hasValue(1);
  }

  /** Many threads answered {@code true} at once: exactly one emission. */
  @Test
  void concurrentTrueAnswersEmitExactlyOnce() throws Exception {
    var fixed = new Fixed();
    fixed.cancel = true;
    var commits = new AtomicInteger();
    var joiner = new CancelRecordingJoiner(fixed, "race", e -> commits.incrementAndGet());
    joiner.bind(7L);
    int threads = 16;
    var ready = new CountDownLatch(threads);
    var go = new CountDownLatch(1);
    var answers = new AtomicInteger();
    var workers = new ArrayList<Thread>();
    for (int i = 0; i < threads; i++) {
      workers.add(
          Thread.ofVirtual()
              .start(
                  () -> {
                    ready.countDown();
                    try {
                      go.await();
                    } catch (InterruptedException e) {
                      return;
                    }
                    if (joiner.onComplete(null)) answers.incrementAndGet();
                  }));
    }
    ready.await();
    go.countDown();
    for (var w : workers) w.join();

    assertThat(answers).hasValue(threads);
    assertThat(commits).hasValue(1);
  }

  private static List<String> notOverridden(Class<?> candidate) {
    var missing = new ArrayList<String>();
    for (Method m : Joiner.class.getMethods()) {
      if (Modifier.isStatic(m.getModifiers())) continue;
      try {
        candidate.getDeclaredMethod(m.getName(), m.getParameterTypes());
      } catch (NoSuchMethodException e) {
        missing.add(m.getName());
      }
    }
    return missing;
  }

  // --- helpers ---

  /** Returns once released, swallowing every interrupt until then; counts itself running. */
  private static String stubborn(CountDownLatch running, CountDownLatch release) {
    running.countDown();
    while (true) {
      try {
        release.await();
        return "stubborn";
      } catch (InterruptedException swallowed) {
        // keeps waiting: the interrupt is ignored on purpose
      }
    }
  }

  @FunctionalInterface
  interface Join {
    Object run() throws Exception;
  }

  /** {@code "returned <value>"}, or the exception chain's classes and messages. */
  private static String joinOutcome(Join join) {
    try {
      return "returned " + join.run();
    } catch (Exception e) {
      return describe(e);
    }
  }

  private static String describe(Throwable t) {
    var sb = new StringBuilder();
    for (Throwable c = t; c != null; c = c.getCause()) {
      sb.append(c.getClass().getName()).append(": ").append(c.getMessage()).append(" / ");
    }
    return sb.toString();
  }

  @FunctionalInterface
  interface Body {
    void run() throws Exception;
  }

  /**
   * The events of scopes named {@code name} recorded while {@code body} ran; invariants checked.
   */
  private List<RecordedEvent> capture(String name, Body body) throws Exception {
    return capture(name, java.util.Set.of(), body);
  }

  /**
   * As {@link #capture(String, Body)}; the tasks named in {@code endedOnTheirOwn} ended by their
   * own {@code InterruptedException} and may come before the cancel.
   */
  private List<RecordedEvent> capture(String name, java.util.Set<String> endedOnTheirOwn, Body body)
      throws Exception {
    var jfr = tempDir.resolve(name + ".jfr");
    try (var recording = new Recording()) {
      recording.enable(PREFIX + "*");
      recording.start();
      try {
        body.run();
      } finally {
        recording.stop();
        recording.dump(jfr);
      }
    }
    var all = RecordingFile.readAllEvents(jfr);
    assertInvariants(all, endedOnTheirOwn);
    return all.stream()
        .filter(e -> e.getEventType().getName().startsWith(PREFIX))
        .filter(e -> name.equals(e.getString("scopeName")))
        .toList();
  }

  /**
   * At most one {@code ScopeCancelled} per {@code scopeId}, at or before every {@code
   * TaskCancelled} the cancellation caused: every one of that scope except those of tasks named in
   * {@code endedOnTheirOwn}, which threw {@code InterruptedException} themselves and may end first.
   */
  static void assertInvariants(List<RecordedEvent> events, java.util.Set<String> endedOnTheirOwn) {
    var forkNames = new java.util.HashMap<List<Long>, String>();
    for (var e : events) {
      if (e.getEventType().getName().equals(PREFIX + "TaskForked")) {
        forkNames.put(List.of(e.getLong("scopeId"), e.getLong("taskId")), e.getString("taskName"));
      }
    }
    var cancels = new TreeMap<Long, List<Instant>>();
    for (var e : events) {
      if (e.getEventType().getName().equals(SCOPE_CANCELLED)) {
        cancels.computeIfAbsent(e.getLong("scopeId"), k -> new ArrayList<>()).add(e.getStartTime());
      }
    }
    cancels.forEach(
        (id, times) -> assertThat(times).as("ScopeCancelled of scope %d", id).hasSize(1));
    for (var e : events) {
      if (!e.getEventType().getName().equals(TASK_CANCELLED)) continue;
      var times = cancels.get(e.getLong("scopeId"));
      if (times == null) continue;
      var taskName = forkNames.get(List.of(e.getLong("scopeId"), e.getLong("taskId")));
      if (endedOnTheirOwn.contains(taskName)) continue;
      assertThat(e.getStartTime())
          .as("TaskCancelled of scope %d, task %d", e.getLong("scopeId"), e.getLong("taskId"))
          .isAfterOrEqualTo(times.get(0));
    }
  }

  private static List<RecordedEvent> ofType(List<RecordedEvent> events, String type) {
    return events.stream().filter(e -> e.getEventType().getName().equals(type)).toList();
  }

  private static RecordedEvent only(List<RecordedEvent> events, String type) {
    var found = ofType(events, type);
    assertThat(found).as(type).hasSize(1);
    return found.get(0);
  }

  private static RecordedEvent task(List<RecordedEvent> events, String type, long taskId) {
    var found = ofType(events, type).stream().filter(e -> e.getLong("taskId") == taskId).toList();
    assertThat(found).as("%s of task %d", type, taskId).hasSize(1);
    return found.get(0);
  }
}
