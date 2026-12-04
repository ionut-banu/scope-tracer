package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The agent's forwarding joiner (#65), called directly through its proxy: it answers and throws
 * what the joiner it wraps does, emits {@code ScopeCancelled} once when bound, and nothing when
 * unbound or when no answer is {@code true}. That the advice puts it in place is {@code
 * ProducerCancelIT}'s to show.
 */
class CancelRecordingJoinerTest {

  private static final String SCOPE_CANCELLED = "com.ionutbanu.scopetracer.ScopeCancelled";

  @TempDir Path tempDir;

  @AfterEach
  void clearPending() {
    AgentState.PENDING_JOINER.remove();
  }

  /** Answers {@code cancel} from both methods; {@code result()} throws {@code failure}. */
  static final class Fixed implements Joiner<Object, Object, Exception> {
    volatile boolean cancel;
    Exception failure;
    final AtomicInteger calls = new AtomicInteger();

    @Override
    public boolean onFork(Subtask<Object> subtask) {
      calls.incrementAndGet();
      return cancel;
    }

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      calls.incrementAndGet();
      if (failure instanceof RuntimeException r) throw r;
      return cancel;
    }

    @Override
    public Object result() throws Exception {
      if (failure != null) throw failure;
      return "result";
    }

    @Override
    public Object timeout() {
      return "timeout";
    }

    @Override
    public String toString() {
      return "Fixed joiner";
    }
  }

  /** Overrides only what it must, so {@code onFork} is {@code Joiner}'s own default method. */
  static final class Minimal implements Joiner<Object, Object, RuntimeException> {
    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      return false;
    }

    @Override
    public Object result() {
      return "minimal";
    }

    @Override
    public Object timeout() {
      return "minimal";
    }
  }

  private static ScopeState state(String name, long id) {
    return new ScopeState(name, id, new AtomicLong());
  }

  /** A bound joiner over {@code delegate} whose emissions go to {@code emitter}. */
  @SuppressWarnings("rawtypes")
  private static Joiner bound(Object delegate, Consumer<ScopeState> emitter) {
    var handler = new CancelRecordingJoiner(delegate, emitter);
    handler.bind(state("unit", 9L));
    return (Joiner) handler.proxy();
  }

  @Test
  void wrapLeavesANonJoinerAsItIsAndPutsAJoinerProxyInPlace() {
    assertThat(CancelRecordingJoiner.wrap(null)).isNull();
    assertThat(CancelRecordingJoiner.wrap("not a joiner")).isEqualTo("not a joiner");
    assertThat(AgentState.PENDING_JOINER.get()).isNull();

    Object wrapped = CancelRecordingJoiner.wrap(new Fixed());
    assertThat(wrapped).isInstanceOf(Joiner.class);
    assertThat(Proxy.isProxyClass(wrapped.getClass())).isTrue();
    assertThat(Proxy.getInvocationHandler(wrapped)).isSameAs(AgentState.PENDING_JOINER.get());
  }

  /** The handler names no preview type, so javac does not preview-stamp it (#65, F1). */
  @Test
  void theHandlerImplementsOnlyInvocationHandler() {
    assertThat(CancelRecordingJoiner.class.getInterfaces())
        .containsExactly(InvocationHandler.class);
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  @Test
  void boundJoinerEmitsOnceOnTheFirstTrueAndAnswersAsTheJoinerDid() throws Throwable {
    var fixed = new Fixed();
    var joiner = (Joiner) CancelRecordingJoiner.wrap(fixed);
    AgentState.PENDING_JOINER.get().bind(state("bound", 42L));
    var answers = new ArrayList<Boolean>();
    var events =
        record(
            () -> {
              answers.add(joiner.onFork(null));
              fixed.cancel = true;
              answers.add(joiner.onComplete(null));
              answers.add(joiner.onFork(null));
              answers.add(joiner.onComplete(null));
            });

    assertThat(answers).containsExactly(false, true, true, true);
    assertThat(fixed.calls).hasValue(4);
    assertThat(events)
        .singleElement()
        .satisfies(
            e -> {
              assertThat(e.getLong("scopeId")).isEqualTo(42L);
              assertThat(e.getString("scopeName")).isEqualTo("bound");
              assertThat(e.getLong("taskId")).isZero();
              assertThat(e.getString("threadName")).isEqualTo(Thread.currentThread().getName());
              assertThat(e.getString("cause")).isEqualTo("joiner");
            });
    assertThat(joiner.result()).isEqualTo("result");
    assertThat(joiner.timeout()).isEqualTo("timeout");
    assertThat(joiner.toString()).isEqualTo("Fixed joiner");
    assertThat(joiner.equals(joiner)).isTrue();
    assertThat(joiner.equals(fixed)).isFalse();
    assertThat(joiner.hashCode()).isEqualTo(System.identityHashCode(joiner));
  }

  /** #250: the scope's once-guard is shared with the close() causes; whoever is first emits. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  @Test
  void aCloseCauseRecordedFirstLeavesTheJoinersTrueSilent() throws Exception {
    var fixed = new Fixed();
    fixed.cancel = true;
    var joiner = (Joiner) CancelRecordingJoiner.wrap(fixed);
    var s = state("close-first", 44L);
    AgentState.PENDING_JOINER.get().bind(s);
    assertThat(s.claimCancel()).isTrue();
    var events = record(() -> assertThat(joiner.onComplete(null)).isTrue());

    assertThat(events).isEmpty();
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  @Test
  void onlyFalseAnswersEmitNothing() throws Exception {
    var fixed = new Fixed();
    var joiner = (Joiner) CancelRecordingJoiner.wrap(fixed);
    AgentState.PENDING_JOINER.get().bind(state("calm", 43L));
    var events =
        record(
            () -> {
              assertThat(joiner.onFork(null)).isFalse();
              assertThat(joiner.onComplete(null)).isFalse();
              assertThat(joiner.onComplete(null)).isFalse();
            });

    assertThat(events).isEmpty();
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  @Test
  void unboundJoinerEmitsNothing() throws Exception {
    var fixed = new Fixed();
    fixed.cancel = true;
    var joiner = (Joiner) CancelRecordingJoiner.wrap(fixed);
    var events = record(() -> assertThat(joiner.onComplete(null)).isTrue());

    assertThat(events).isEmpty();
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  @Test
  void aThrowingJoinerThrowsTheSameExceptionAndEmitsNothing() throws Exception {
    var fixed = new Fixed();
    fixed.cancel = true;
    var failure = new IllegalStateException("refused");
    fixed.failure = failure;
    var joiner = (Joiner) CancelRecordingJoiner.wrap(fixed);
    AgentState.PENDING_JOINER.get().bind(state("throwing", 7L));
    var events = record(() -> assertThatThrownBy(() -> joiner.onComplete(null)).isSameAs(failure));

    assertThat(events).isEmpty();
    var checked = new IOException("checked");
    fixed.failure = checked;
    assertThatThrownBy(joiner::result).isSameAs(checked);
  }

  /** A failure while emitting loses the event; the joiner's {@code true} still comes back. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  @Test
  void aFailureWhileEmittingIsSwallowedAndTheAnswerReturned() {
    var fixed = new Fixed();
    fixed.cancel = true;
    var tries = new AtomicInteger();
    var joiner =
        bound(
            fixed,
            s -> {
              tries.incrementAndGet();
              throw new IllegalStateException("tracer bug");
            });

    assertThat(joiner.onComplete(null)).isTrue();
    assertThat(joiner.onFork(null)).isTrue();
    assertThat(tries).as("one attempt, never retried").hasValue(1);
  }

  /** Many threads answered {@code true} at once: exactly one emission. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  @Test
  void concurrentTrueAnswersEmitExactlyOnce() throws Exception {
    var fixed = new Fixed();
    fixed.cancel = true;
    var emitted = new AtomicInteger();
    var joiner = bound(fixed, s -> emitted.incrementAndGet());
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
    assertThat(emitted).hasValue(1);
  }

  /** A default method of {@code Joiner} the delegate does not override answers as it would. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  @Test
  void aDefaultMethodIsForwardedToo() throws Throwable {
    var minimal = new Minimal();
    var joiner = bound(minimal, s -> {});

    assertThat(outcome(() -> joiner.onFork(null))).isEqualTo(outcome(() -> minimal.onFork(null)));
    assertThat(joiner.result()).isEqualTo("minimal");
  }

  /** The answer, or the class of what was thrown: a default {@code onFork} may refuse null. */
  private static Object outcome(java.util.concurrent.Callable<Object> call) {
    try {
      return call.call();
    } catch (Throwable t) {
      return t.getClass();
    }
  }

  @FunctionalInterface
  interface Body {
    void run() throws Exception;
  }

  private List<RecordedEvent> record(Body body) throws Exception {
    var jfr = tempDir.resolve("joiner-" + System.nanoTime() + ".jfr");
    try (var recording = new Recording()) {
      recording.enable(SCOPE_CANCELLED);
      recording.start();
      try {
        body.run();
      } finally {
        recording.stop();
        recording.dump(jfr);
      }
    }
    return readCancels(jfr);
  }

  private static List<RecordedEvent> readCancels(Path jfr) throws IOException {
    return RecordingFile.readAllEvents(jfr).stream()
        .filter(e -> e.getEventType().getName().equals(SCOPE_CANCELLED))
        .toList();
  }
}
