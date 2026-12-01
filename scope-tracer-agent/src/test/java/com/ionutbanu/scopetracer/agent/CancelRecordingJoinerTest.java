package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicLong;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The agent's forwarding joiner (#65), called directly: it answers and throws what the joiner it
 * wraps does, emits {@code ScopeCancelled} once when bound, and nothing when unbound. That the
 * advice puts it in place is {@code ProducerCancelIT}'s to show.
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
    boolean cancel;
    Exception failure;
    int calls;

    @Override
    public boolean onFork(Subtask<Object> subtask) {
      calls++;
      return cancel;
    }

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      calls++;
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
  }

  @Test
  void wrapLeavesANonJoinerAsItIsAndPutsAJoinerInPending() {
    assertThat(CancelRecordingJoiner.wrap(null)).isNull();
    assertThat(CancelRecordingJoiner.wrap("not a joiner")).isEqualTo("not a joiner");
    assertThat(AgentState.PENDING_JOINER.get()).isNull();

    Object wrapped = CancelRecordingJoiner.wrap(new Fixed());
    assertThat(wrapped).isInstanceOf(CancelRecordingJoiner.class);
    assertThat(AgentState.PENDING_JOINER.get()).isSameAs(wrapped);
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  @Test
  void boundJoinerEmitsOnceOnTheFirstTrueAndAnswersAsTheJoinerDid() throws Exception {
    var fixed = new Fixed();
    var joiner = (CancelRecordingJoiner) CancelRecordingJoiner.wrap(fixed);
    joiner.bind(new ScopeState("bound", 42L, new AtomicLong()));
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
    assertThat(fixed.calls).isEqualTo(4);
    assertThat(events)
        .singleElement()
        .satisfies(
            e -> {
              assertThat(e.getLong("scopeId")).isEqualTo(42L);
              assertThat(e.getString("scopeName")).isEqualTo("bound");
              assertThat(e.getLong("taskId")).isZero();
              assertThat(e.getString("threadName")).isEqualTo(Thread.currentThread().getName());
            });
    assertThat(joiner.result()).isEqualTo("result");
    assertThat(joiner.timeout()).isEqualTo("timeout");
  }

  @Test
  void unboundJoinerEmitsNothing() throws Exception {
    var fixed = new Fixed();
    fixed.cancel = true;
    var joiner = (CancelRecordingJoiner) CancelRecordingJoiner.wrap(fixed);
    var events = record(() -> assertThat(joiner.onComplete(null)).isTrue());

    assertThat(events).isEmpty();
  }

  @Test
  void aThrowingJoinerThrowsTheSameExceptionAndEmitsNothing() throws Exception {
    var fixed = new Fixed();
    fixed.cancel = true;
    var failure = new IllegalStateException("refused");
    fixed.failure = failure;
    var joiner = (CancelRecordingJoiner) CancelRecordingJoiner.wrap(fixed);
    joiner.bind(new ScopeState("throwing", 7L, new AtomicLong()));
    var events = record(() -> assertThatThrownBy(() -> joiner.onComplete(null)).isSameAs(failure));

    assertThat(events).isEmpty();
    var checked = new java.io.IOException("checked");
    fixed.failure = checked;
    assertThatThrownBy(joiner::result).isSameAs(checked);
  }

  /** Fails if the running JDK's {@link Joiner} has a non-static method the joiner leaves out. */
  @Test
  void overridesEveryJoinerMethod() {
    var missing = new ArrayList<String>();
    for (Method m : Joiner.class.getMethods()) {
      if (Modifier.isStatic(m.getModifiers())) continue;
      try {
        CancelRecordingJoiner.class.getDeclaredMethod(m.getName(), m.getParameterTypes());
      } catch (NoSuchMethodException e) {
        missing.add(m.toString());
      }
    }
    assertThat(missing).isEmpty();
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
