package com.ionutbanu.scopetracer.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code ScopeCancelled} with the causes {@code owner-interrupted} and {@code close} from {@link
 * TracedScope} (#250): the JDK cancels a scope in {@code close()} when its {@code join()} threw
 * {@code InterruptedException} or was never called, and {@code TracedScope} records that at {@code
 * close()} entry, on the owner thread, before the JDK interrupts anything. Every case is checked
 * against the scope's own {@code isCancelled()} before and after {@code close()}: an event with
 * either cause exactly when it went from {@code false} to {@code true}.
 */
class TracedScopeCloseCauseTest {

  private static final String PREFIX = "com.ionutbanu.scopetracer.";
  private static final String SCOPE_CANCELLED = PREFIX + "ScopeCancelled";
  private static final String SCOPE_OPENED = PREFIX + "ScopeOpened";
  private static final String SCOPE_CLOSED = PREFIX + "ScopeClosed";
  private static final String TASK_CANCELLED = PREFIX + "TaskCancelled";

  @TempDir Path tempDir;

  /** {@code isCancelled()} just before and just after the owner's {@code close()}. */
  record Flags(boolean before, boolean after) {
    boolean closeCancelled() {
      return !before && after;
    }
  }

  // --- rows (a) to (d) of the measurement ---

  /**
   * (a) The owner is interrupted while blocked in {@code join()} with two tasks running, and closes
   * with try-with-resources: one {@code ScopeCancelled}, {@code owner-interrupted}, on the owner
   * thread, at or before every {@code TaskCancelled}.
   */
  @Test
  void ownerInterruptedWhileBlockedInJoinIsRecordedAtClose() throws Exception {
    var name = "cause-a";
    var flags = new AtomicReference<Flags>();
    var events =
        capture(
            name,
            () -> {
              var running = new CountDownLatch(2);
              var scope = TracedScope.open(name);
              try (scope) {
                scope.fork(() -> blockUntilInterrupted(running));
                scope.fork(() -> blockUntilInterrupted(running));
                running.await();
                interruptWhenBlocked(Thread.currentThread()).set(true);
                assertThatThrownBy(scope::join).isInstanceOf(InterruptedException.class);
                assertThat(Thread.currentThread().isInterrupted()).isFalse();
                flags.set(new Flags(scope.isCancelled(), false));
              }
              flags.set(new Flags(flags.get().before(), scope.isCancelled()));
            });

    assertThat(flags.get()).isEqualTo(new Flags(false, true));
    var cancel = only(events, SCOPE_CANCELLED);
    assertThat(cancel.getString("cause")).isEqualTo("owner-interrupted");
    assertOnTheOwnerThread(events, cancel);
    assertThat(ofType(events, TASK_CANCELLED))
        .hasSize(2)
        .allSatisfy(t -> assertThat(t.getStartTime()).isAfterOrEqualTo(cancel.getStartTime()));
  }

  /**
   * (b2) {@code join()} threw {@code InterruptedException}, the owner went on, and called {@code
   * close()} later with the tasks still running: the event is committed at {@code close()}, after
   * the tasks were seen running uncancelled.
   */
  @Test
  void ownerInterruptedThenCloseLaterIsRecordedAtClose() throws Exception {
    var name = "cause-b2";
    var flags = new AtomicReference<Flags>();
    var events =
        capture(
            name,
            () -> {
              var running = new CountDownLatch(2);
              var scope = TracedScope.open(name);
              scope.fork(() -> blockUntilInterrupted(running));
              scope.fork(() -> blockUntilInterrupted(running));
              running.await();
              Thread.currentThread().interrupt();
              assertThatThrownBy(scope::join).isInstanceOf(InterruptedException.class);
              flags.set(closeAndRead(scope));
            });

    assertThat(flags.get()).isEqualTo(new Flags(false, true));
    var cancel = only(events, SCOPE_CANCELLED);
    assertThat(cancel.getString("cause")).isEqualTo("owner-interrupted");
    assertOnTheOwnerThread(events, cancel);
    assertThat(ofType(events, TASK_CANCELLED))
        .hasSize(2)
        .allSatisfy(t -> assertThat(t.getStartTime()).isAfterOrEqualTo(cancel.getStartTime()));
  }

  /**
   * (c) {@code close()} with tasks running and no {@code join()}: {@code close}, then the JDK's own
   * {@code IllegalStateException}, and the scope is still recorded as closed.
   */
  @Test
  void closeBeforeJoinIsRecordedAtClose() throws Exception {
    var name = "cause-c";
    var before = new AtomicReference<Boolean>();
    var after = new AtomicReference<Boolean>();
    var events =
        capture(
            name,
            () -> {
              var running = new CountDownLatch(2);
              var scope = TracedScope.open(name);
              scope.fork(() -> blockUntilInterrupted(running));
              scope.fork(() -> blockUntilInterrupted(running));
              running.await();
              before.set(scope.isCancelled());
              assertThatThrownBy(scope::close)
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("did not join");
              after.set(scope.isCancelled());
            });

    assertThat(before.get()).isFalse();
    assertThat(after.get()).isTrue();
    var cancel = only(events, SCOPE_CANCELLED);
    assertThat(cancel.getString("cause")).isEqualTo("close");
    assertOnTheOwnerThread(events, cancel);
    assertThat(ofType(events, TASK_CANCELLED))
        .hasSize(2)
        .allSatisfy(t -> assertThat(t.getStartTime()).isAfterOrEqualTo(cancel.getStartTime()));
    assertThat(only(events, SCOPE_CLOSED).getStartTime()).isAfterOrEqualTo(cancel.getStartTime());
  }

  /** (d) {@code close()} after a {@code join()} that returned: nothing to cancel, no event. */
  @Test
  void closeAfterAJoinThatReturnedRecordsNothing() throws Exception {
    var name = "cause-d";
    var flags = new AtomicReference<Flags>();
    var events =
        capture(
            name,
            () -> {
              var scope = TracedScope.open(name);
              scope.fork(() -> "a");
              scope.fork(() -> "b");
              scope.join();
              flags.set(closeAndRead(scope));
            });

    assertThat(flags.get()).isEqualTo(new Flags(false, false));
    assertThat(ofType(events, SCOPE_CANCELLED)).isEmpty();
  }

  /** (b1) A failure cancels under the default joiner: one {@code joiner} event, as under #65. */
  @Test
  void closeAfterAJoinerCancelLeavesTheJoinerEventAlone() throws Exception {
    var name = "cause-b1";
    var flags = new AtomicReference<Flags>();
    var events =
        capture(
            name,
            () -> {
              var running = new CountDownLatch(1);
              var scope = TracedScope.open(name);
              scope.fork(() -> blockUntilInterrupted(running));
              scope.fork(
                  () -> {
                    running.await();
                    throw new IllegalStateException("fails");
                  });
              assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              flags.set(closeAndRead(scope));
            });

    assertThat(flags.get()).isEqualTo(new Flags(true, true));
    assertThat(only(events, SCOPE_CANCELLED).getString("cause")).isEqualTo("joiner");
  }

  // --- more cases under the same check ---

  /**
   * (b1) with the owner interrupted too: the joiner cancelled first, so {@code close()} finds the
   * scope cancelled and the one event stays the joiner's.
   */
  @Test
  void ownerInterruptedAfterTheJoinerCancelledKeepsOneJoinerEvent() throws Exception {
    var name = "cause-b1-interrupted";
    var flags = new AtomicReference<Flags>();
    var events =
        capture(
            name,
            () -> {
              var scope = TracedScope.open(name);
              Subtask<Object> failing =
                  scope.fork(
                      () -> {
                        throw new IllegalStateException("fails");
                      });
              await().atMost(Duration.ofSeconds(10)).until(scope::isCancelled);
              assertThat(failing.state()).isEqualTo(Subtask.State.FAILED);
              Thread.currentThread().interrupt();
              try {
                scope.join();
              } catch (InterruptedException | ExecutionException expected) {
                // which one the JDK throws first is not this test's subject
              } finally {
                Thread.interrupted();
              }
              flags.set(closeAndRead(scope));
            });

    assertThat(flags.get().before()).isTrue();
    assertThat(only(events, SCOPE_CANCELLED).getString("cause")).isEqualTo("joiner");
  }

  /** A second {@code close()} cancels nothing and records nothing more. */
  @Test
  void aSecondCloseRecordsNothing() throws Exception {
    var name = "cause-second-close";
    var second = new AtomicReference<Flags>();
    var events =
        capture(
            name,
            () -> {
              var running = new CountDownLatch(1);
              var scope = TracedScope.open(name);
              scope.fork(() -> blockUntilInterrupted(running));
              running.await();
              assertThatThrownBy(scope::close).isInstanceOf(IllegalStateException.class);
              boolean before = scope.isCancelled();
              scope.close();
              second.set(new Flags(before, scope.isCancelled()));
            });

    assertThat(second.get()).isEqualTo(new Flags(true, true));
    assertThat(only(events, SCOPE_CANCELLED).getString("cause")).isEqualTo("close");
    assertThat(ofType(events, SCOPE_CLOSED)).hasSize(1);
  }

  /**
   * {@code close()} from a thread that is not the owner: the JDK's {@code WrongThreadException},
   * nothing recorded, the scope still open; the owner's {@code close()} afterwards is the one that
   * cancels and records.
   */
  @Test
  void closeFromAnotherThreadThenFromTheOwner() throws Exception {
    var name = "cause-not-owner";
    var flags = new AtomicReference<Flags>();
    var otherThrew = new AtomicReference<Throwable>();
    var events =
        capture(
            name,
            () -> {
              var running = new CountDownLatch(1);
              var scope = TracedScope.open(name);
              scope.fork(() -> blockUntilInterrupted(running));
              running.await();
              var other = Thread.ofPlatform().start(() -> otherThrew.set(catching(scope::close)));
              other.join();
              assertThat(scope.isCancelled()).isFalse();
              before(flags, scope);
              assertThatThrownBy(scope::close).isInstanceOf(IllegalStateException.class);
              after(flags, scope);
            });

    assertThat(otherThrew.get()).isInstanceOf(WrongThreadException.class);
    assertThat(flags.get()).isEqualTo(new Flags(false, true));
    var cancel = only(events, SCOPE_CANCELLED);
    assertThat(cancel.getString("cause")).isEqualTo("close");
    assertOnTheOwnerThread(events, cancel);
    assertThat(only(events, SCOPE_CLOSED).getThread().getJavaThreadId())
        .isEqualTo(only(events, SCOPE_OPENED).getThread().getJavaThreadId());
  }

  /**
   * A {@code join()} from a thread that is not the owner, which the JDK refuses, is not the owner's
   * join: the owner's {@code close()} without a {@code join()} of its own still gives {@code
   * close}.
   */
  @Test
  void aJoinFromAnotherThreadDoesNotCountAsTheOwners() throws Exception {
    var name = "cause-not-owner-join";
    var flags = new AtomicReference<Flags>();
    var otherThrew = new AtomicReference<Throwable>();
    var events =
        capture(
            name,
            () -> {
              var running = new CountDownLatch(1);
              var scope = TracedScope.open(name);
              scope.fork(() -> blockUntilInterrupted(running));
              running.await();
              var other = Thread.ofPlatform().start(() -> otherThrew.set(catching(scope::join)));
              other.join();
              before(flags, scope);
              assertThatThrownBy(scope::close).isInstanceOf(IllegalStateException.class);
              after(flags, scope);
            });

    assertThat(otherThrew.get()).isInstanceOf(WrongThreadException.class);
    assertThat(flags.get()).isEqualTo(new Flags(false, true));
    var cancel = only(events, SCOPE_CANCELLED);
    assertThat(cancel.getString("cause")).isEqualTo("close");
    assertOnTheOwnerThread(events, cancel);
  }

  /**
   * A cancel the joiner asks for from {@code onFork}, on the owner's thread inside {@code fork()}:
   * cause {@code joiner}, although it is committed on the owner thread as the close causes are.
   */
  @Test
  void aCancelFromOnForkIsTheJoiners() throws Exception {
    var name = "cause-on-fork";
    var events =
        capture(
            name,
            () -> {
              try (var scope = TracedScope.open(name, new CancelsOnSecondFork())) {
                scope.fork(() -> "first");
                scope.fork(() -> "second");
                scope.join();
              }
            });

    var cancel = only(events, SCOPE_CANCELLED);
    assertThat(cancel.getString("cause")).isEqualTo("joiner");
    assertOnTheOwnerThread(events, cancel);
  }

  /** {@code onFork} answers {@code true} on the second fork; nothing else cancels. */
  static final class CancelsOnSecondFork implements Joiner<Object, Object, RuntimeException> {
    private final AtomicInteger forks = new AtomicInteger();

    @Override
    public boolean onFork(Subtask<Object> subtask) {
      return forks.incrementAndGet() == 2;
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

  /**
   * A scope with no tasks closed without {@code join()}: whatever the JDK does with its {@code
   * isCancelled()}, the event follows it.
   */
  @Test
  void aScopeWithNoTasksClosedWithoutJoinFollowsTheJdksFlag() throws Exception {
    var name = "cause-empty";
    var flags = new AtomicReference<Flags>();
    var events = capture(name, () -> flags.set(closeAndRead(TracedScope.open(name))));

    assertThat(flags.get().before()).isFalse();
    assertMatchesTheFlag(events, flags.get());
  }

  /**
   * A timeout that expires while the owner is in {@code join()}: the JDK cancelled the scope before
   * {@code close()}, so no {@code owner-interrupted} or {@code close} event (#66 records it).
   */
  @Test
  void aTimeoutThatExpiredInJoinGetsNoCloseCause() throws Exception {
    var name = "cause-timeout";
    var flags = new AtomicReference<Flags>();
    var events =
        capture(
            name,
            () -> {
              var running = new CountDownLatch(1);
              var scope =
                  TracedScope.open(
                      name,
                      Joiner.<Object>allUntil(s -> false),
                      cfg -> cfg.withTimeout(Duration.ofMillis(50)));
              scope.fork(() -> blockUntilInterrupted(running));
              running.await();
              catching(scope::join);
              flags.set(closeAndRead(scope));
            });

    assertThat(flags.get().before()).isTrue();
    assertThat(ofType(events, SCOPE_CANCELLED))
        .noneMatch(e -> List.of("owner-interrupted", "close").contains(e.getString("cause")));
  }

  /**
   * The timeout expires with no {@code join()} called: the scope is cancelled before {@code
   * close()}, so {@code close()} adds no {@code close} event although {@code join()} was never
   * called.
   */
  @Test
  void aTimeoutThatExpiredBeforeCloseWithoutJoinGetsNoCloseCause() throws Exception {
    var name = "cause-timeout-no-join";
    var before = new AtomicReference<Boolean>();
    var events =
        capture(
            name,
            () -> {
              var running = new CountDownLatch(1);
              var scope =
                  TracedScope.open(
                      name,
                      Joiner.<Object>allUntil(s -> false),
                      cfg -> cfg.withTimeout(Duration.ofMillis(50)));
              scope.fork(() -> blockUntilInterrupted(running));
              running.await();
              await().atMost(Duration.ofSeconds(10)).until(scope::isCancelled);
              before.set(scope.isCancelled());
              catching(scope::close);
            });

    assertThat(before.get()).isTrue();
    assertThat(ofType(events, SCOPE_CANCELLED)).isEmpty();
  }

  // --- tracing changes nothing ---

  /**
   * Rows (a) to (d) under a plain scope and under {@code TracedScope}: the same exception types
   * from {@code join()} and {@code close()}, the same number of tasks interrupted, the same
   * interrupt status after each, the same {@code isCancelled()} before and after {@code close()}.
   */
  @Test
  void plainAndTracedBehaveTheSameInEveryRow() throws Exception {
    for (String row : List.of("a", "b2", "c", "d")) {
      assertThat(behaviour(row, false)).as("row " + row).isEqualTo(behaviour(row, true));
    }
    assertThat(behaviour("a", true))
        .isEqualTo(
            "join=java.lang.InterruptedException owner=false close=returned owner=false"
                + " cancelled=false/true interrupted=2");
    assertThat(behaviour("c", true))
        .isEqualTo(
            "join=not called owner=- close=java.lang.IllegalStateException owner=false"
                + " cancelled=false/true interrupted=2");
    assertThat(behaviour("d", true))
        .isEqualTo(
            "join=returned owner=false close=returned owner=false"
                + " cancelled=false/false interrupted=0");
  }

  // --- a retried join, and the once-guard ---

  /** A retried {@code join()} (#399): the first was interrupted, the second returned. */
  @Test
  void anInterruptedJoinFollowedByOneThatReturnsGetsNoCause() throws Exception {
    var name = "cause-retry";
    var flags = new AtomicReference<Flags>();
    var events =
        capture(
            name,
            () -> {
              var release = new CountDownLatch(1);
              var scope = TracedScope.open(name);
              scope.fork(
                  () -> {
                    release.await();
                    return "a";
                  });
              Thread.currentThread().interrupt();
              assertThatThrownBy(scope::join).isInstanceOf(InterruptedException.class);
              release.countDown();
              scope.join();
              flags.set(closeAndRead(scope));
            });

    assertThat(flags.get().after()).isFalse();
    assertThat(ofType(events, SCOPE_CANCELLED)).isEmpty();
    assertThat(ofType(events, SCOPE_CLOSED))
        .singleElement()
        .satisfies(e -> assertThat(e.getString("joinOutcome")).isEqualTo("returned"));
  }

  /** A joiner {@code true} after a close cause, and a close cause after a joiner's: one event. */
  @Test
  void theFirstCauseToReachTheGuardWins() {
    var commits = new ArrayList<String>();
    var fixed = new TracedScopeCancelTest.Fixed();
    fixed.cancel = true;

    var closeFirst = new CancelRecordingJoiner(fixed, "close-first", e -> commits.add(e.cause));
    closeFirst.bind(11L);
    closeFirst.recordCancel("close");
    assertThat(closeFirst.onComplete(null)).isTrue();

    var joinerFirst = new CancelRecordingJoiner(fixed, "joiner-first", e -> commits.add(e.cause));
    joinerFirst.bind(12L);
    assertThat(joinerFirst.onComplete(null)).isTrue();
    joinerFirst.recordCancel("owner-interrupted");

    assertThat(commits).containsExactly("close", "joiner");
  }

  /** An unbound joiner (no scope id yet) records no cause either. */
  @Test
  void anUnboundJoinerRecordsNoCloseCause() {
    var commits = new AtomicInteger();
    var joiner =
        new CancelRecordingJoiner(
            new TracedScopeCancelTest.Fixed(), "unbound", e -> commits.incrementAndGet());
    joiner.recordCancel("close");
    assertThat(commits).hasValue(0);
  }

  // --- helpers ---

  /** What row {@code row} does, plain or traced, as one comparable line. */
  private String behaviour(String row, boolean traced) throws Exception {
    var interrupted = new AtomicInteger();
    var running = new CountDownLatch(row.equals("d") ? 0 : 2);
    var sb = new StringBuilder();
    Scope s = traced ? new Scope(null, TracedScope.open("behaviour-" + row)) : Scope.plain();
    Callable<Object> task =
        row.equals("d")
            ? () -> "done"
            : () -> {
              try {
                return blockUntilInterrupted(running);
              } catch (InterruptedException e) {
                interrupted.incrementAndGet();
                throw e;
              }
            };
    s.fork(task);
    s.fork(task);
    running.await();
    switch (row) {
      case "a" -> {
        interruptWhenBlocked(Thread.currentThread()).set(true);
        sb.append("join=").append(name(catching(s::join)));
      }
      case "b2" -> {
        Thread.currentThread().interrupt();
        sb.append("join=").append(name(catching(s::join)));
      }
      case "d" -> sb.append("join=").append(name(catching(s::join)));
      default -> sb.append("join=not called");
    }
    sb.append(" owner=")
        .append(row.equals("c") ? "-" : String.valueOf(Thread.currentThread().isInterrupted()));
    boolean before = s.isCancelled();
    sb.append(" close=").append(name(catching(s::close)));
    sb.append(" owner=").append(Thread.interrupted());
    sb.append(" cancelled=").append(before).append('/').append(s.isCancelled());
    sb.append(" interrupted=").append(interrupted.get());
    return sb.toString();
  }

  /** A plain or a traced scope. */
  record Scope(StructuredTaskScope<Object, ?, ?> plainScope, TracedScope<Object, ?, ?> traced) {
    static Scope plain() {
      return new Scope(StructuredTaskScope.open(), null);
    }

    void fork(Callable<Object> task) {
      if (plainScope != null) plainScope.fork(task);
      else traced.fork(task);
    }

    Object join() throws Throwable {
      return plainScope != null ? plainScope.join() : traced.join();
    }

    boolean isCancelled() {
      return plainScope != null ? plainScope.isCancelled() : traced.isCancelled();
    }

    void close() {
      if (plainScope != null) plainScope.close();
      else traced.close();
    }
  }

  @FunctionalInterface
  interface Action {
    void run() throws Throwable;
  }

  /** {@code null} when {@code action} returned, otherwise what it threw. */
  private static Throwable catching(Action action) {
    try {
      action.run();
      return null;
    } catch (Throwable t) {
      return t;
    }
  }

  private static String name(Throwable t) {
    return t == null ? "returned" : t.getClass().getName();
  }

  private static Flags closeAndRead(TracedScope<?, ?, ?> scope) {
    boolean before = scope.isCancelled();
    scope.close();
    return new Flags(before, scope.isCancelled());
  }

  private static void before(AtomicReference<Flags> flags, TracedScope<?, ?, ?> scope) {
    flags.set(new Flags(scope.isCancelled(), false));
  }

  private static void after(AtomicReference<Flags> flags, TracedScope<?, ?, ?> scope) {
    flags.set(new Flags(flags.get().before(), scope.isCancelled()));
  }

  /** Counts itself running, then blocks until interrupted. */
  private static Object blockUntilInterrupted(CountDownLatch running) throws InterruptedException {
    running.countDown();
    new CountDownLatch(1).await();
    return "never";
  }

  /**
   * Interrupts {@code owner} from another thread once it is blocked in {@code join()}, no sleep:
   * once the returned flag is set, which the owner does right before it calls {@code join()}, and
   * the owner is {@code WAITING}.
   */
  private static java.util.concurrent.atomic.AtomicBoolean interruptWhenBlocked(Thread owner) {
    var joining = new java.util.concurrent.atomic.AtomicBoolean();
    Thread.ofPlatform()
        .daemon()
        .start(
            () -> {
              await()
                  .atMost(Duration.ofSeconds(10))
                  .until(() -> joining.get() && owner.getState() == Thread.State.WAITING);
              owner.interrupt();
            });
    return joining;
  }

  /**
   * An event with cause {@code owner-interrupted} or {@code close} exactly when the flag flipped.
   */
  private static void assertMatchesTheFlag(List<RecordedEvent> events, Flags flags) {
    var closeCauses =
        ofType(events, SCOPE_CANCELLED).stream()
            .filter(e -> List.of("owner-interrupted", "close").contains(e.getString("cause")))
            .toList();
    assertThat(closeCauses).hasSize(flags.closeCancelled() ? 1 : 0);
  }

  /** The event is on the thread that opened the scope. */
  private static void assertOnTheOwnerThread(List<RecordedEvent> events, RecordedEvent event) {
    var opened = only(events, SCOPE_OPENED);
    assertThat(event.getString("threadName")).isEqualTo(opened.getString("threadName"));
    assertThat(event.getThread().getJavaThreadId()).isEqualTo(opened.getThread().getJavaThreadId());
  }

  @FunctionalInterface
  interface Body {
    void run() throws Exception;
  }

  /** The events of scopes named {@code name} recorded while {@code body} ran; invariants kept. */
  private List<RecordedEvent> capture(String name, Body body) throws Exception {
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
    TracedScopeCancelTest.assertInvariants(all, java.util.Set.of());
    return all.stream()
        .filter(e -> e.getEventType().getName().startsWith(PREFIX))
        .filter(e -> name.equals(e.getString("scopeName")))
        .toList();
  }

  private static List<RecordedEvent> ofType(List<RecordedEvent> events, String type) {
    return events.stream().filter(e -> e.getEventType().getName().equals(type)).toList();
  }

  private static RecordedEvent only(List<RecordedEvent> events, String type) {
    var found = ofType(events, type);
    assertThat(found).as(type).hasSize(1);
    return found.get(0);
  }
}
