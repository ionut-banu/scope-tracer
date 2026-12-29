package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The agent's {@code close()} causes (#250), called directly: {@link ScopeState}'s record of the
 * owner's joins, and {@link CloseCancel} against a stand-in scope whose {@code isCancelled()} the
 * test sets. That the advice is woven and fires at {@code close()} entry is {@code
 * ProducerCloseCauseIT}'s to show.
 */
class CloseCancelTest {

  private static final String SCOPE_CANCELLED = "com.ionutbanu.scopetracer.ScopeCancelled";

  @TempDir Path tempDir;

  /** A scope as far as {@link CloseCancel} cares: its {@code isCancelled()}. */
  public static final class FakeScope {
    volatile boolean cancelled;
    int asked;

    public boolean isCancelled() {
      asked++;
      return cancelled;
    }
  }

  private static final Method IS_CANCELLED = isCancelledOf(FakeScope.class);

  private static Method isCancelledOf(Class<?> type) {
    try {
      return type.getMethod("isCancelled");
    } catch (NoSuchMethodException e) {
      throw new AssertionError(e);
    }
  }

  private static ScopeState state() {
    return new ScopeState("close-cause", 41L, new AtomicLong());
  }

  // --- ScopeState: the owner's joins ---

  @Test
  void noJoinIsClose() {
    assertThat(state().closeCause()).isEqualTo("close");
  }

  @Test
  void aJoinThatReturnedOrThrewTheJoinersOutcomeIsNothing() {
    var returned = state();
    returned.onJoinExit(null);
    assertThat(returned.closeCause()).isNull();

    var threw = state();
    threw.onJoinExit(new java.util.concurrent.ExecutionException(new IllegalStateException()));
    assertThat(threw.closeCause()).isNull();
  }

  /** The interrupted join stays incomplete until a later one completes (#399). */
  @Test
  void anInterruptedJoinIsOwnerInterruptedUntilALaterOneCompletes() {
    var s = state();
    s.onJoinExit(new InterruptedException());
    assertThat(s.closeCause()).isEqualTo("owner-interrupted");
    s.onJoinExit(null);
    assertThat(s.closeCause()).isNull();
  }

  @Test
  void aJoinFromAnotherThreadIsIgnored() throws Exception {
    var s = state();
    var other = Thread.ofPlatform().start(() -> s.onJoinExit(new WrongThreadException()));
    other.join();
    assertThat(s.onOwnerThread()).isTrue();
    assertThat(s.closeCause()).isEqualTo("close");
    assertThat(s.join().outcome()).isEqualTo("not-called");
  }

  // --- ScopeClosed's join fields (#399) ---

  @Test
  void theJoinFieldsAreWrittenFromTheScopesState() {
    var s = state();
    s.join().answering(true);
    s.join().answered();
    s.onJoinExit(new IllegalStateException("late"));
    var event = new ScopeClosedEvent();
    CloseCancel.joinFields(event, s, true);
    assertThat(event.joinOutcome).isEqualTo("threw");
    assertThat(event.joinExceptionType).isEqualTo("java.lang.IllegalStateException");
    assertThat(event.joinTimedOut).isTrue();
  }

  /** Without the {@code join()} advice a completed join looks like none: not known, not that. */
  @Test
  void withoutTheJoinHookTheOutcomeIsNullNeverNotCalled() {
    var event = new ScopeClosedEvent();
    CloseCancel.joinFields(event, state(), false);
    assertThat(event.joinOutcome).isNull();
    assertThat(event.joinExceptionType).isNull();
    assertThat(event.joinTimedOut).isFalse();
  }

  /** Without the constructor advice the joiner is the application's own: no deadline is seen. */
  @Test
  void withoutTheForwardingJoinerTheDeadlineIsNotSeen() {
    var s = state();
    s.onJoinExit(new java.util.concurrent.ExecutionException(new IllegalStateException()));
    var event = new ScopeClosedEvent();
    CloseCancel.joinFields(event, s, true);
    assertThat(event.joinOutcome).isEqualTo("threw");
    assertThat(event.joinTimedOut).isFalse();
  }

  @Test
  void joinFieldsNeverThrows() {
    assertThatCode(
            () -> {
              CloseCancel.joinFields(null, state(), true);
              CloseCancel.joinFields(new ScopeClosedEvent(), null, true);
              CloseCancel.joinFields("not an event", state());
            })
        .doesNotThrowAnyException();
  }

  // --- CloseCancel ---

  @Test
  void notCancelledAtCloseEntryEmitsTheCauseOnce() throws Exception {
    var s = state();
    s.onJoinExit(new InterruptedException());
    var scope = new FakeScope();

    var events =
        record(
            () -> {
              CloseCancel.atCloseEntry(scope, s, IS_CANCELLED, true);
              CloseCancel.atCloseEntry(scope, s, IS_CANCELLED, true);
            });

    assertThat(events).hasSize(1);
    var e = events.get(0);
    assertThat(e.getString("cause")).isEqualTo("owner-interrupted");
    assertThat(e.getLong("scopeId")).isEqualTo(41L);
    assertThat(e.getLong("taskId")).isZero();
    assertThat(e.getString("threadName")).isEqualTo(Thread.currentThread().getName());
  }

  @Test
  void alreadyCancelledEmitsNothing() throws Exception {
    var scope = new FakeScope();
    scope.cancelled = true;
    var s = state();

    assertThat(record(() -> CloseCancel.atCloseEntry(scope, s, IS_CANCELLED, true))).isEmpty();
    assertThat(s.claimCancel()).as("the guard is still free").isTrue();
  }

  /** Row (d): a join that completed; {@code isCancelled()} is not even asked. */
  @Test
  void afterACompletedJoinNothingIsAsked() throws Exception {
    var scope = new FakeScope();
    var s = state();
    s.onJoinExit(null);

    assertThat(record(() -> CloseCancel.atCloseEntry(scope, s, IS_CANCELLED, true))).isEmpty();
    assertThat(scope.asked).isZero();
  }

  @Test
  void theGuardTakenByTheJoinerFirstLeavesNothingToEmit() throws Exception {
    var s = state();
    assertThat(s.claimCancel()).isTrue();

    assertThat(record(() -> CloseCancel.atCloseEntry(new FakeScope(), s, IS_CANCELLED, true)))
        .isEmpty();
  }

  @Test
  void fromAnotherThreadNothingIsEmitted() throws Exception {
    var s = state();
    var events =
        record(
            () -> {
              var other =
                  Thread.ofPlatform()
                      .start(
                          () -> CloseCancel.atCloseEntry(new FakeScope(), s, IS_CANCELLED, true));
              other.join();
            });

    assertThat(events).isEmpty();
  }

  /** A JDK without {@code isCancelled()}, or without the {@code join()} hook: no close cause. */
  @Test
  void aMissingHookEmitsNothing() throws Exception {
    var s = state();
    var events =
        record(
            () -> {
              CloseCancel.atCloseEntry(new FakeScope(), s, null, true);
              CloseCancel.atCloseEntry(new FakeScope(), s, IS_CANCELLED, false);
            });

    assertThat(events).isEmpty();
  }

  /** An {@code isCancelled()} that throws, a null scope or state: nothing, and nothing thrown. */
  @Test
  void neverThrows() throws Exception {
    var boom = isCancelledOf(Boom.class);
    var events =
        record(
            () ->
                assertThatCode(
                        () -> {
                          CloseCancel.atCloseEntry(new Boom(), state(), boom, true);
                          CloseCancel.atCloseEntry(null, state(), IS_CANCELLED, true);
                          CloseCancel.atCloseEntry(new FakeScope(), null, IS_CANCELLED, true);
                          CloseCancel.atCloseEntry(new FakeScope(), null);
                        })
                    .doesNotThrowAnyException());

    assertThat(events).isEmpty();
  }

  /** The running JDK's {@code StructuredTaskScope.isCancelled()} is found by name. */
  @Test
  void theRunningJdksIsCancelledIsFound() {
    assertThat(CloseCancel.available()).isTrue();
  }

  /** Whose {@code isCancelled()} throws. */
  public static final class Boom {
    public boolean isCancelled() {
      throw new IllegalStateException("boom");
    }
  }

  @FunctionalInterface
  interface Body {
    void run() throws Exception;
  }

  private List<RecordedEvent> record(Body body) throws Exception {
    var jfr = tempDir.resolve("close-cancel-" + System.nanoTime() + ".jfr");
    var failure = new AtomicReference<Exception>();
    try (var recording = new Recording()) {
      recording.enable(SCOPE_CANCELLED);
      recording.start();
      try {
        body.run();
      } catch (Exception e) {
        failure.set(e);
      }
      recording.stop();
      recording.dump(jfr);
    }
    if (failure.get() != null) throw failure.get();
    return RecordingFile.readAllEvents(jfr).stream()
        .filter(e -> e.getEventType().getName().equals(SCOPE_CANCELLED))
        .toList();
  }
}
