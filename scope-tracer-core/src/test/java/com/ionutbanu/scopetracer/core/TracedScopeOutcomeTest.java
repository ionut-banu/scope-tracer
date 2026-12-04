package com.ionutbanu.scopetracer.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicReference;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The trace reports what the JDK did with a task that throws an {@link Error} or its own {@link
 * InterruptedException}, and with a {@code fork()} that throws (#91). Each case runs on a plain
 * {@link StructuredTaskScope} (the oracle) and on a {@link TracedScope}, requires the same outcome,
 * and checks what the traced run recorded. The agent side is {@code ProducerOutcomeIT}.
 */
class TracedScopeOutcomeTest {

  private static final String PREFIX = "com.ionutbanu.scopetracer.";

  @TempDir Path tempDir;

  /** What a scope's methods returned or threw, by class. */
  @FunctionalInterface
  interface Body {
    String run(Scope scope) throws Exception;
  }

  /** The few methods the cases use, on a plain scope or a {@link TracedScope}. */
  interface Scope {
    Subtask<Object> fork(Callable<Object> task);

    Object join() throws Exception;
  }

  // --- an Error ---

  /** An {@link AssertionError}: {@code FAILED} on the JDK, one {@code TaskFailed} traced. */
  @Test
  void anErrorIsAFailure() throws Exception {
    var error = new AssertionError("boom");
    Callable<Object> task =
        () -> {
          throw error;
        };
    assertThat(
            compare(
                "error-allUntil", Joiner.allUntil(s -> false), s -> describeJoin(s, s.fork(task))))
        .isEqualTo("returned FAILED:java.lang.AssertionError");
    var outcome =
        compare(
            "error-default",
            Joiner.awaitAllSuccessfulOrThrow(),
            s -> {
              s.fork(task);
              return describe(s::join);
            });
    assertThat(outcome)
        .isEqualTo(
            "threw java.util.concurrent.ExecutionException caused by java.lang.AssertionError");

    for (String scope : List.of("error-allUntil", "error-default")) {
      var failed = completions(scope);
      assertThat(failed).as(scope).hasSize(1);
      assertThat(failed.get(0).getEventType().getName()).isEqualTo(PREFIX + "TaskFailed");
      assertThat(failed.get(0).getString("exceptionType")).isEqualTo("java.lang.AssertionError");
      assertThat(failed.get(0).getString("exceptionMessage")).isEqualTo("boom");
      assertThat(failed.get(0).getString("exceptionStackTrace")).contains("AssertionError: boom");
    }
  }

  // --- a task's own InterruptedException ---

  /** In a scope nobody cancelled the JDK reports it {@code FAILED}; so does the trace. */
  @Test
  void aTasksOwnInterruptedExceptionInAnUncancelledScopeIsAFailure() throws Exception {
    var outcome =
        compare(
            "own-interrupt",
            Joiner.allUntil(s -> false),
            s ->
                describeJoin(
                    s,
                    s.fork(
                        () -> {
                          throw new InterruptedException("own");
                        })));
    assertThat(outcome).isEqualTo("returned FAILED:java.lang.InterruptedException");
    assertThat(types("own-interrupt")).containsExactly("TaskFailed", "TaskForked");
    assertThat(completions("own-interrupt").get(0).getString("exceptionType"))
        .isEqualTo("java.lang.InterruptedException");
  }

  /** A timeout cancels the scope without the joiner: the interrupted task is still cancelled. */
  @Test
  void aTaskInterruptedByATimeoutIsCancelled() throws Exception {
    String name = "timeout";
    Body body =
        s -> {
          s.fork(
              () -> {
                new CountDownLatch(1).await(); // until the timeout cancels the scope
                return "never";
              });
          return describe(s::join);
        };
    String plain;
    try (var scope =
        StructuredTaskScope.open(
            Joiner.awaitAllSuccessfulOrThrow(),
            cfg -> cfg.withName(name).withTimeout(Duration.ofMillis(200)))) {
      plain = body.run(plain(scope));
    }
    String traced =
        record(
            () -> {
              try (var scope =
                  TracedScope.open(
                      name,
                      Joiner.<Object>awaitAllSuccessfulOrThrow(),
                      cfg -> cfg.withTimeout(Duration.ofMillis(200)))) {
                return body.run(traced(scope));
              }
            });
    assertThat(traced).isEqualTo(plain);
    assertThat(plain).startsWith("threw ").contains("TimeoutException");
    assertThat(types(name)).containsExactly("TaskCancelled", "TaskForked");
  }

  // --- a fork that throws ---

  /** {@code fork()} after {@code join()} throws, and records no {@code TaskForked}. */
  @Test
  void aForkAfterJoinRecordsNoFork() throws Exception {
    var outcome =
        compare(
            "fork-after-join",
            Joiner.awaitAllSuccessfulOrThrow(),
            s -> {
              s.fork(() -> "first");
              s.join();
              return describe(() -> s.fork(() -> "late"));
            });
    assertThat(outcome).isEqualTo("threw java.lang.IllegalStateException");
    assertThat(forkIds("fork-after-join")).containsExactly(1L);
    assertThat(types("fork-after-join")).containsExactly("TaskForked", "TaskSucceeded");
  }

  /**
   * {@code fork()} from a thread that is not the owner throws, records no {@code TaskForked}, and
   * the owner's next fork gets the next {@code taskId}.
   */
  @Test
  void aForkFromAnotherThreadRecordsNoForkAndLeavesNoGap() throws Exception {
    var outcome =
        compare(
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
    assertThat(outcome).isEqualTo("threw java.lang.WrongThreadException");
    assertThat(forkIds("fork-not-owner")).containsExactly(1L, 2L);
  }

  /** A thread factory that returns {@code null}: {@code fork()} throws, no {@code TaskForked}. */
  @Test
  void aForkTheThreadFactoryRejectsRecordsNoFork() throws Exception {
    String name = "fork-rejected";
    Body body = s -> describe(() -> s.fork(() -> "never"));
    String plain;
    try (var scope =
        StructuredTaskScope.open(
            Joiner.awaitAllSuccessfulOrThrow(),
            cfg -> cfg.withName(name).withThreadFactory(r -> null))) {
      plain = body.run(plain(scope));
    }
    String traced =
        record(
            () -> {
              try (var scope =
                  TracedScope.open(
                      name,
                      Joiner.<Object>awaitAllSuccessfulOrThrow(),
                      cfg -> cfg.withThreadFactory(r -> null))) {
                return body.run(traced(scope));
              }
            });
    assertThat(traced).isEqualTo(plain);
    assertThat(plain).isEqualTo("threw java.util.concurrent.RejectedExecutionException");
    assertThat(types(name)).isEmpty();
  }

  // --- harness ---

  /** Every event the traced runs of the test recorded. */
  private final List<RecordedEvent> recorded = new ArrayList<>();

  /** Runs {@code body} on a plain scope and on a recorded {@link TracedScope}; same outcome. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  private String compare(String name, Joiner<Object, ?, ?> joiner, Body body) throws Exception {
    String plain;
    try (StructuredTaskScope scope =
        StructuredTaskScope.open((Joiner) joiner, cfg -> cfg.withName(name))) {
      plain = body.run(plain(scope));
    }
    String traced =
        record(
            () -> {
              try (TracedScope scope = TracedScope.open(name, (Joiner) joiner)) {
                return body.run(traced(scope));
              }
            });
    assertThat(traced).as(name).isEqualTo(plain);
    return plain;
  }

  private String record(Callable<String> run) throws Exception {
    Path jfr = tempDir.resolve("outcome-" + System.nanoTime() + ".jfr");
    String result;
    try (var recording = new Recording()) {
      recording.enable(PREFIX + "*");
      recording.start();
      result = run.call();
      recording.stop();
      recording.dump(jfr);
    }
    recorded.addAll(RecordingFile.readAllEvents(jfr));
    return result;
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  private static Scope plain(StructuredTaskScope scope) {
    return new Scope() {
      @Override
      public Subtask<Object> fork(Callable<Object> task) {
        return scope.fork(task);
      }

      @Override
      public Object join() throws Exception {
        try {
          return scope.join();
        } catch (Exception e) {
          throw e;
        } catch (Throwable t) {
          throw new AssertionError(t);
        }
      }
    };
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  private static Scope traced(TracedScope scope) {
    return new Scope() {
      @Override
      public Subtask<Object> fork(Callable<Object> task) {
        return scope.fork(task);
      }

      @Override
      public Object join() throws Exception {
        try {
          return scope.join();
        } catch (Exception e) {
          throw e;
        } catch (Throwable t) {
          throw new AssertionError(t);
        }
      }
    };
  }

  /** Joins, then describes {@code subtask} as {@code returned STATE[:exception class]}. */
  private static String describeJoin(Scope scope, Subtask<Object> subtask) throws Exception {
    scope.join();
    return "returned "
        + subtask.state()
        + (subtask.state() == Subtask.State.FAILED
            ? ":" + subtask.exception().getClass().getName()
            : "");
  }

  @FunctionalInterface
  interface Call {
    Object call() throws Throwable;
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

  private List<RecordedEvent> ofScope(String scope) {
    var events = new ArrayList<RecordedEvent>();
    for (var e : recorded) {
      if (e.getEventType().getName().startsWith(PREFIX)
          && scope.equals(e.getString("scopeName"))
          && e.getLong("taskId") != 0) {
        events.add(e);
      }
    }
    return events;
  }

  /** The task events of {@code scope}, by type name without the prefix, sorted. */
  private List<String> types(String scope) {
    return ofScope(scope).stream()
        .map(e -> e.getEventType().getName().substring(PREFIX.length()))
        .sorted()
        .toList();
  }

  private List<RecordedEvent> completions(String scope) {
    return ofScope(scope).stream()
        .filter(e -> !e.getEventType().getName().endsWith("TaskForked"))
        .toList();
  }

  private List<Long> forkIds(String scope) {
    return ofScope(scope).stream()
        .filter(e -> e.getEventType().getName().endsWith("TaskForked"))
        .map(e -> e.getLong("taskId"))
        .sorted()
        .toList();
  }
}
