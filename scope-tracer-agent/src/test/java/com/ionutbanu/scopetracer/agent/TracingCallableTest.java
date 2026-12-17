package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link TracingCallable}. Verifies that the correct JFR event is emitted for each
 * task-completion path (success, failure, cancellation via {@link InterruptedException}) and that
 * the event fields carry the values supplied at construction time.
 *
 * <p>These tests do not require the agent to be attached — {@link TracingCallable} is a plain
 * {@link java.util.concurrent.Callable} wrapper that emits JFR events directly.
 */
class TracingCallableTest {

  @TempDir Path tempDir;

  private static final long SCOPE_ID = 42L;
  private static final String SCOPE_NAME = "test-scope";
  private static final long TASK_ID = 7L;

  // --- success path ---

  /**
   * When the delegate returns normally, {@code TracingCallable} must emit exactly one {@code
   * TaskSucceededEvent} with the correct {@code scopeId}, {@code scopeName}, and {@code taskId}.
   */
  @Test
  void successEmitsTaskSucceededEventWithCorrectFields() throws Exception {
    var jfr = tempDir.resolve("success.jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();

      var callable = new TracingCallable<>(() -> "result", null, SCOPE_NAME, SCOPE_ID, TASK_ID);
      var result = callable.call();
      assertThat(result).isEqualTo("result");

      recording.stop();
      recording.dump(jfr);
    }

    var events = readEvents(jfr);
    var succeeded = eventsOfType(events, "com.ionutbanu.scopetracer.TaskSucceeded");
    assertThat(succeeded).hasSize(1);
    assertThat(succeeded.get(0).getLong("scopeId")).isEqualTo(SCOPE_ID);
    assertThat(succeeded.get(0).getString("scopeName")).isEqualTo(SCOPE_NAME);
    assertThat(succeeded.get(0).getLong("taskId")).isEqualTo(TASK_ID);
    // No failure or cancellation events must be present.
    assertThat(eventsOfType(events, "com.ionutbanu.scopetracer.TaskFailed")).isEmpty();
    assertThat(eventsOfType(events, "com.ionutbanu.scopetracer.TaskCancelled")).isEmpty();
  }

  // --- failure path ---

  /**
   * When the delegate throws a non-{@link InterruptedException} exception, {@code TracingCallable}
   * must emit exactly one {@code TaskFailedEvent} with {@code exceptionType} set to the FQN and
   * {@code exceptionMessage} set to {@link Throwable#getMessage()}.
   */
  @Test
  void failureEmitsTaskFailedEventWithTypeAndMessage() throws Exception {
    var jfr = tempDir.resolve("failed.jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();

      var callable =
          new TracingCallable<Object>(
              () -> {
                throw new IllegalStateException("bad state");
              },
              null,
              SCOPE_NAME,
              SCOPE_ID,
              TASK_ID);
      assertThatThrownBy(callable::call).isInstanceOf(IllegalStateException.class);

      recording.stop();
      recording.dump(jfr);
    }

    var events = readEvents(jfr);
    var failed = eventsOfType(events, "com.ionutbanu.scopetracer.TaskFailed");
    assertThat(failed).hasSize(1);
    assertThat(failed.get(0).getLong("scopeId")).isEqualTo(SCOPE_ID);
    assertThat(failed.get(0).getString("scopeName")).isEqualTo(SCOPE_NAME);
    assertThat(failed.get(0).getLong("taskId")).isEqualTo(TASK_ID);
    assertThat(failed.get(0).getString("exceptionType"))
        .isEqualTo(IllegalStateException.class.getName());
    assertThat(failed.get(0).getString("exceptionMessage")).isEqualTo("bad state");
    assertThat(failed.get(0).getString("exceptionStackTrace")).contains("IllegalStateException");
    assertThat(eventsOfType(events, "com.ionutbanu.scopetracer.TaskSucceeded")).isEmpty();
    assertThat(eventsOfType(events, "com.ionutbanu.scopetracer.TaskCancelled")).isEmpty();
  }

  /**
   * Stack traces longer than 4 096 characters must be truncated: the field must end with {@code
   * "... (truncated)"} and its total length must not exceed 4 096 + the suffix length.
   */
  @Test
  void failureStackTraceIsTruncatedAtCharacterLimit() throws Exception {
    var jfr = tempDir.resolve("truncated-stack.jfr");

    // Build an exception with 500 synthetic frames — each "at a.b.C.m(C.java:1)" adds ~20 chars.
    var ex = new IllegalStateException("big-stack");
    var frames = new StackTraceElement[500];
    for (int i = 0; i < frames.length; i++) {
      frames[i] = new StackTraceElement("com.example.Cls" + i, "method", "Cls.java", i + 1);
    }
    ex.setStackTrace(frames);

    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();

      var callable =
          new TracingCallable<Object>(
              () -> {
                throw ex;
              },
              null,
              SCOPE_NAME,
              SCOPE_ID,
              TASK_ID);
      assertThatThrownBy(callable::call).isInstanceOf(IllegalStateException.class);

      recording.stop();
      recording.dump(jfr);
    }

    var failed = eventsOfType(readEvents(jfr), "com.ionutbanu.scopetracer.TaskFailed");
    assertThat(failed).hasSize(1);
    var stackTrace = failed.get(0).getString("exceptionStackTrace");
    assertThat(stackTrace).contains("(truncated)");
    // 4096 cap + length of "\n... (truncated)" (16 chars)
    assertThat(stackTrace.length()).isLessThanOrEqualTo(4096 + 16);
  }

  /**
   * When the delegate throws with a {@code null} message, {@code TaskFailedEvent.exceptionMessage}
   * must be {@code null} — not an empty string or a default value.
   */
  @Test
  void failureWithNullMessageEmitsNullExceptionMessage() throws Exception {
    var jfr = tempDir.resolve("failed-null-message.jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();

      var callable =
          new TracingCallable<Object>(
              () -> {
                throw new RuntimeException(); // getMessage() returns null
              },
              null,
              SCOPE_NAME,
              SCOPE_ID,
              TASK_ID);
      assertThatThrownBy(callable::call).isInstanceOf(RuntimeException.class);

      recording.stop();
      recording.dump(jfr);
    }

    var failed = eventsOfType(readEvents(jfr), "com.ionutbanu.scopetracer.TaskFailed");
    assertThat(failed).hasSize(1);
    assertThat(failed.get(0).getString("exceptionMessage")).isNull();
  }

  // --- cancellation path ---

  /**
   * When the delegate throws {@link InterruptedException} and the scope's {@code isCancelled()}
   * cannot be read (here: no scope), {@code TracingCallable} must (#91's fallback):
   *
   * <ol>
   *   <li>Emit exactly one {@code TaskCancelledEvent}.
   *   <li>Leave the interrupt flag as the delegate left it: clear here, as an untraced task's is
   *       when {@code Joiner.onComplete} runs (#90).
   * </ol>
   */
  @Test
  void cancellationEmitsTaskCancelledAndLeavesTheInterruptFlagClear() throws Exception {
    var jfr = tempDir.resolve("cancelled.jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();

      var callable =
          new TracingCallable<Object>(
              () -> {
                throw new InterruptedException("scope shutdown");
              },
              null,
              SCOPE_NAME,
              SCOPE_ID,
              TASK_ID);
      assertThatThrownBy(callable::call).isInstanceOf(InterruptedException.class);
      assertThat(Thread.interrupted()).isFalse(); // reads and clears the flag

      recording.stop();
      recording.dump(jfr);
    }

    var events = readEvents(jfr);
    var cancelled = eventsOfType(events, "com.ionutbanu.scopetracer.TaskCancelled");
    assertThat(cancelled).hasSize(1);
    assertThat(cancelled.get(0).getLong("scopeId")).isEqualTo(SCOPE_ID);
    assertThat(cancelled.get(0).getString("scopeName")).isEqualTo(SCOPE_NAME);
    assertThat(cancelled.get(0).getLong("taskId")).isEqualTo(TASK_ID);
    assertThat(eventsOfType(events, "com.ionutbanu.scopetracer.TaskSucceeded")).isEmpty();
    assertThat(eventsOfType(events, "com.ionutbanu.scopetracer.TaskFailed")).isEmpty();
  }

  /** A delegate that sets the flag and throws leaves it set: the wrapper never clears it (#90). */
  @Test
  void anInterruptFlagTheDelegateSetStaysSet() {
    var callable =
        new TracingCallable<Object>(
            () -> {
              Thread.currentThread().interrupt();
              throw new InterruptedException("own");
            },
            null,
            SCOPE_NAME,
            SCOPE_ID,
            TASK_ID);
    assertThatThrownBy(callable::call).isInstanceOf(InterruptedException.class);
    assertThat(Thread.interrupted()).isTrue(); // reads and clears the flag
  }

  // --- exceptions the tracer cannot read (#90) ---

  /** {@code getMessage()} throws a {@link RuntimeException}. */
  static final class BadMessage extends RuntimeException {
    @Override
    public String getMessage() {
      throw new UnsupportedOperationException("getMessage");
    }
  }

  /** {@code getMessage()}, and so the stack trace's {@code toString()}, throws an {@link Error}. */
  static final class BadMessageError extends RuntimeException {
    @Override
    public String getMessage() {
      throw new AssertionError("getMessage");
    }
  }

  /**
   * The delegate's own exception is rethrown, the same instance, though reading it throws; the
   * event is still emitted, with {@code exceptionMessage} and {@code exceptionStackTrace} null.
   */
  @Test
  void anExceptionWhoseMessageThrowsIsRethrownAsItself() throws Exception {
    var jfr = tempDir.resolve("bad-message.jfr");
    var thrown = new ArrayList<Throwable>();
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();

      for (RuntimeException bad : List.of(new BadMessage(), new BadMessageError())) {
        var callable =
            new TracingCallable<Object>(
                () -> {
                  throw bad;
                },
                null,
                SCOPE_NAME,
                SCOPE_ID,
                TASK_ID);
        try {
          callable.call();
        } catch (Throwable t) {
          thrown.add(t);
          assertThat(t).isSameAs(bad);
        }
      }

      recording.stop();
      recording.dump(jfr);
    }

    assertThat(thrown).hasSize(2);
    var failed = eventsOfType(readEvents(jfr), "com.ionutbanu.scopetracer.TaskFailed");
    assertThat(failed)
        .extracting(e -> e.getString("exceptionType"))
        .containsExactlyInAnyOrder(BadMessage.class.getName(), BadMessageError.class.getName());
    for (var e : failed) {
      assertThat(e.getString("exceptionMessage")).isNull();
      assertThat(e.getString("exceptionStackTrace")).isNull();
    }
  }

  // --- what the JDK reports (#91) ---

  /** Runs {@code body} with a real scope, cancelled (by its joiner's {@code onFork}) or not. */
  private static void withScope(boolean cancelled, java.util.function.Consumer<Object> body)
      throws Exception {
    var joiner =
        new java.util.concurrent.StructuredTaskScope.Joiner<Object, Void, RuntimeException>() {
          @Override
          public boolean onFork(java.util.concurrent.StructuredTaskScope.Subtask<Object> subtask) {
            return cancelled;
          }

          @Override
          public Void result() {
            return null;
          }

          @Override
          public Void timeout() {
            return null;
          }
        };
    try (var scope = java.util.concurrent.StructuredTaskScope.open(joiner)) {
      scope.fork(() -> null);
      assertThat(scope.isCancelled()).isEqualTo(cancelled);
      body.accept(scope);
      scope.join();
    }
  }

  /** Runs {@code callable}, expecting it to throw {@code expected}, the same instance. */
  private static void callExpecting(TracingCallable<Object> callable, Throwable expected) {
    try {
      callable.call();
      throw new AssertionError("did not throw");
    } catch (Throwable t) {
      assertThat(t).isSameAs(expected);
    }
  }

  /** The completion event types recorded while {@code run} ran, in file order. */
  private List<String> completionTypes(String file, ThrowingRunnable run) throws Exception {
    var jfr = tempDir.resolve(file);
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      run.run();
      recording.stop();
      recording.dump(jfr);
    }
    return readEvents(jfr).stream()
        .filter(e -> e.getLong("taskId") == TASK_ID)
        .map(e -> e.getEventType().getName().substring("com.ionutbanu.scopetracer.".length()))
        .toList();
  }

  @FunctionalInterface
  interface ThrowingRunnable {
    void run() throws Exception;
  }

  /** An {@link Error} is a failure, rethrown as itself, with its type, message and trace. */
  @Test
  void anErrorEmitsTaskFailedAndIsRethrownAsItself() throws Exception {
    var error = new AssertionError("boom");
    var jfr = tempDir.resolve("error.jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      callExpecting(
          new TracingCallable<>(
              () -> {
                throw error;
              },
              null,
              SCOPE_NAME,
              SCOPE_ID,
              TASK_ID),
          error);
      recording.stop();
      recording.dump(jfr);
    }
    var events = readEvents(jfr);
    var failed = eventsOfType(events, "com.ionutbanu.scopetracer.TaskFailed");
    assertThat(failed).hasSize(1);
    assertThat(failed.get(0).getString("exceptionType")).isEqualTo("java.lang.AssertionError");
    assertThat(failed.get(0).getString("exceptionMessage")).isEqualTo("boom");
    assertThat(failed.get(0).getString("exceptionStackTrace")).contains("AssertionError: boom");
    assertThat(eventsOfType(events, "com.ionutbanu.scopetracer.TaskCancelled")).isEmpty();
  }

  /** A task's own {@link InterruptedException} in a scope nobody cancelled is a failure. */
  @Test
  void anInterruptedExceptionInAnUncancelledScopeEmitsTaskFailed() throws Exception {
    var own = new InterruptedException("own");
    var types =
        completionTypes(
            "uncancelled.jfr",
            () ->
                withScope(
                    false,
                    scope ->
                        callExpecting(
                            new TracingCallable<>(
                                () -> {
                                  throw own;
                                },
                                scope,
                                SCOPE_NAME,
                                SCOPE_ID,
                                TASK_ID),
                            own)));
    assertThat(types).containsExactly("TaskFailed");
  }

  /** An {@link InterruptedException} after the scope was cancelled is a cancellation. */
  @Test
  void anInterruptedExceptionInACancelledScopeEmitsTaskCancelled() throws Exception {
    var stop = new InterruptedException("cancelled");
    var types =
        completionTypes(
            "cancelled-scope.jfr",
            () ->
                withScope(
                    true,
                    scope ->
                        callExpecting(
                            new TracingCallable<>(
                                () -> {
                                  throw stop;
                                },
                                scope,
                                SCOPE_NAME,
                                SCOPE_ID,
                                TASK_ID),
                            stop)));
    assertThat(types).containsExactly("TaskCancelled");
  }

  /**
   * Anything but an {@link InterruptedException} after the scope was cancelled stays a failure
   * (#91, D2), and a return stays a success.
   */
  @Test
  void otherOutcomesInACancelledScopeKeepTheirType() throws Exception {
    var wrapped = new IllegalStateException("wrapped interrupt");
    var types =
        completionTypes(
            "cancelled-other.jfr",
            () ->
                withScope(
                    true,
                    scope -> {
                      callExpecting(
                          new TracingCallable<>(
                              () -> {
                                throw wrapped;
                              },
                              scope,
                              SCOPE_NAME,
                              SCOPE_ID,
                              TASK_ID),
                          wrapped);
                      try {
                        assertThat(
                                new TracingCallable<Object>(
                                        () -> "late", scope, SCOPE_NAME, SCOPE_ID, TASK_ID)
                                    .call())
                            .isEqualTo("late");
                      } catch (Exception e) {
                        throw new AssertionError(e);
                      }
                    }));
    assertThat(types).containsExactlyInAnyOrder("TaskFailed", "TaskSucceeded");
  }

  /** {@code isCancelled()} of a scope the agent cannot read: the fallback, not a throw. */
  @Test
  void scopeCancellationOfAnythingButAScopeIsUnknown() throws Exception {
    for (boolean unknown : new boolean[] {true, false}) {
      assertThat(ScopeCancellation.isCancelled(null, unknown)).isEqualTo(unknown);
      assertThat(ScopeCancellation.isCancelled("not a scope", unknown)).isEqualTo(unknown);
      withScope(true, scope -> assertThat(ScopeCancellation.isCancelled(scope, unknown)).isTrue());
      withScope(
          false, scope -> assertThat(ScopeCancellation.isCancelled(scope, unknown)).isFalse());
    }
  }

  // --- helpers ---

  private static List<RecordedEvent> readEvents(Path path) throws IOException {
    var events = new ArrayList<RecordedEvent>();
    try (var file = new RecordingFile(path)) {
      while (file.hasMoreEvents()) {
        events.add(file.readEvent());
      }
    }
    return events;
  }

  private static List<RecordedEvent> eventsOfType(List<RecordedEvent> events, String typeName) {
    return events.stream().filter(e -> e.getEventType().getName().equals(typeName)).toList();
  }
}
