package com.ionutbanu.scopetracer.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.atomic.AtomicReference;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What {@link TracedScope} writes on {@code ScopeClosed} about its owner's {@code join()} (#399),
 * each from a real recording. The agent's {@code ProducerJoinOutcomeIT} runs the whole table under
 * both producers.
 */
class TracedScopeJoinOutcomeTest {

  private static final Duration SHORT = Duration.ofMillis(20);

  @TempDir Path tempDir;

  @FunctionalInterface
  interface Body {
    void run() throws Throwable;
  }

  /** Runs {@code body}, which opens and closes one scope, and returns its {@code ScopeClosed}. */
  private RecordedEvent closed(String name, Body body) throws Throwable {
    var jfr = tempDir.resolve(name + ".jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      body.run();
      recording.stop();
      recording.dump(jfr);
    }
    var events =
        RecordingFile.readAllEvents(jfr).stream()
            .filter(e -> e.getEventType().getName().equals("com.ionutbanu.scopetracer.ScopeClosed"))
            .filter(e -> name.equals(e.getString("scopeName")))
            .toList();
    assertThat(events).hasSize(1);
    return events.get(0);
  }

  private static void assertJoin(
      RecordedEvent closed, String outcome, String exceptionType, boolean timedOut) {
    assertThat(closed.getString("joinOutcome")).isEqualTo(outcome);
    assertThat(closed.getString("joinExceptionType")).isEqualTo(exceptionType);
    assertThat(closed.getBoolean("joinTimedOut")).isEqualTo(timedOut);
  }

  /** Whose {@code result()} and {@code timeout()} give the same value or throw the same thing. */
  private record Fixed(Object value, Throwable thrown)
      implements Joiner<Object, Object, Throwable> {
    @Override
    public Object result() throws Throwable {
      if (thrown != null) throw thrown;
      return value;
    }

    @Override
    public Object timeout() throws Throwable {
      return result();
    }
  }

  @Test
  void aJoinThatReturned() throws Throwable {
    var value = new Object();
    var event =
        closed(
            "returned",
            () -> {
              try (var scope = TracedScope.open("returned", new Fixed(value, null))) {
                scope.fork(() -> "a");
                assertThat(scope.join()).isSameAs(value);
              }
            });
    assertJoin(event, "returned", null, false);
  }

  @Test
  void aFailedTaskUnderTheDefaultJoiner() throws Throwable {
    var failure = new IllegalStateException("fails");
    var event =
        closed(
            "failed",
            () -> {
              try (var scope = TracedScope.open("failed")) {
                scope.fork(
                    () -> {
                      throw failure;
                    });
                assertThat(catchThrowable(scope::join)).hasCauseReference(failure);
              }
            });
    assertJoin(event, "threw", ExecutionException.class.getName(), false);
  }

  /** The very object the joiner threw, an {@code Error} and an {@code InterruptedException} too. */
  @Test
  void aResultThatThrows() throws Throwable {
    for (var thrown :
        new Throwable[] {
          new IllegalStateException("quorum"),
          new AssertionError("result"),
          new InterruptedException("the joiner's own")
        }) {
      String name = "result-" + thrown.getClass().getSimpleName();
      var event =
          closed(
              name,
              () -> {
                try (var scope = TracedScope.open(name, new Fixed(null, thrown))) {
                  scope.fork(() -> "a");
                  assertThat(catchThrowable(scope::join)).isSameAs(thrown);
                }
              });
      assertJoin(event, "threw", thrown.getClass().getName(), false);
    }
  }

  @Test
  void aCloseWithNoJoin() throws Throwable {
    assertJoin(closed("empty", () -> TracedScope.open("empty").close()), "not-called", null, false);
    var forked =
        closed(
            "forked",
            () -> {
              var scope = TracedScope.open("forked");
              scope.fork(() -> "a");
              assertThatThrownBy(scope::close).isInstanceOf(IllegalStateException.class);
            });
    assertJoin(forked, "not-called", null, false);
  }

  @Test
  void anInterruptedJoin() throws Throwable {
    var event =
        closed(
            "interrupted",
            () -> {
              try (var scope = TracedScope.open("interrupted")) {
                scope.fork(
                    () -> {
                      new CountDownLatch(1).await();
                      return "never";
                    });
                Thread.currentThread().interrupt();
                assertThatThrownBy(scope::join).isInstanceOf(InterruptedException.class);
              }
            });
    assertJoin(event, "interrupted", null, false);
  }

  @Test
  void aSecondJoinAndOneFromAnotherThreadChangeNothing() throws Throwable {
    var event =
        closed(
            "second",
            () -> {
              try (var scope = TracedScope.open("second")) {
                var other = new AtomicReference<Throwable>();
                Thread.ofPlatform().start(() -> other.set(catchThrowable(scope::join))).join();
                assertThat(other.get()).isInstanceOf(WrongThreadException.class);
                scope.fork(() -> "a");
                scope.join();
                assertThatThrownBy(scope::join).isInstanceOf(IllegalStateException.class);
              }
            });
    assertJoin(event, "returned", null, false);
  }

  /** The JDK called the joiner's {@code timeout()}, whether it then returned or threw. */
  @Test
  void aDeadlineThatJoinFound() throws Throwable {
    var late = new IllegalStateException("late");
    var threw =
        closed(
            "deadline-threw",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "deadline-threw", new Fixed(null, late), c -> c.withTimeout(SHORT))) {
                scope.fork(() -> "a");
                await().until(scope::isCancelled);
                assertThat(catchThrowable(scope::join)).isSameAs(late);
              }
            });
    assertJoin(threw, "threw", "java.lang.IllegalStateException", true);

    var returned =
        closed(
            "deadline-returned",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "deadline-returned",
                      Joiner.<Object>allUntil(s -> false),
                      c -> c.withTimeout(SHORT))) {
                scope.fork(() -> "a");
                await().until(scope::isCancelled);
                scope.join();
              }
            });
    assertJoin(returned, "returned", null, true);
  }

  /** The deadline passed, but no {@code join()} was called to find it: no claim. */
  @Test
  void aDeadlineThatNoJoinFound() throws Throwable {
    var event =
        closed(
            "deadline-no-join",
            () -> {
              var scope = TracedScope.open("deadline-no-join", c -> c.withTimeout(SHORT));
              scope.fork(() -> "a");
              await().until(scope::isCancelled);
              catchThrowable(scope::close);
            });
    assertJoin(event, "not-called", null, false);
  }
}
