package com.ionutbanu.scopetracer.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code TracedScope}'s fork wrapper changes nothing a task does (#90): each case runs on a plain
 * {@link StructuredTaskScope} and on a {@link TracedScope} and requires the same outcome. The agent
 * side is {@code ProducerWrapperIT}.
 */
class TracedScopeWrapperTest {

  @TempDir Path tempDir;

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

  /** Records, in {@code onComplete} on the task's thread, the state and the interrupt flag. */
  static final class FlagJoiner implements Joiner<Object, List<String>, RuntimeException> {
    private final List<String> seen = Collections.synchronizedList(new ArrayList<>());

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      seen.add(subtask.state() + ":" + Thread.currentThread().isInterrupted());
      return false;
    }

    @Override
    public List<String> result() {
      return List.copyOf(seen);
    }

    @Override
    public List<String> timeout() {
      return List.copyOf(seen);
    }
  }

  @Test
  void anExceptionWhoseMessageThrowsReachesTheSubtaskAsItself() throws Exception {
    var jfr = tempDir.resolve("bad-message.jfr");
    var bads = List.<RuntimeException>of(new BadMessage(), new BadMessageError());
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      for (RuntimeException bad : bads) {
        Callable<Object> task =
            () -> {
              throw bad;
            };
        try (var scope = StructuredTaskScope.open(Joiner.allUntil(s -> false))) {
          scope.fork(task);
          assertThat(scope.join().get(0).exception()).isSameAs(bad);
        }
        try (var scope = TracedScope.open("bad-message", Joiner.allUntil(s -> false))) {
          scope.fork(task);
          assertThat(scope.join().get(0).exception()).isSameAs(bad);
        }
      }
      recording.stop();
      recording.dump(jfr);
    }

    var failed = new ArrayList<RecordedEvent>();
    for (var e : RecordingFile.readAllEvents(jfr)) {
      if (e.getEventType().getName().equals("com.ionutbanu.scopetracer.TaskFailed")) failed.add(e);
    }
    assertThat(failed)
        .extracting(e -> e.getString("exceptionType"))
        .containsExactlyInAnyOrder(BadMessage.class.getName(), BadMessageError.class.getName());
    for (var e : failed) {
      assertThat(e.getString("exceptionMessage")).isNull();
      assertThat(e.getString("exceptionStackTrace")).isNull();
    }
  }

  @Test
  void onCompleteSeesTheInterruptFlagAsTheTaskLeftIt() throws Exception {
    List<Callable<Object>> tasks =
        List.of(
            () -> {
              throw new InterruptedException("own");
            },
            () -> {
              Thread.currentThread().interrupt();
              throw new InterruptedException("own, flag set");
            });
    var plain = new ArrayList<List<String>>();
    var traced = new ArrayList<List<String>>();
    for (Callable<Object> task : tasks) {
      try (var scope = StructuredTaskScope.open(new FlagJoiner())) {
        scope.fork(task);
        plain.add(scope.join());
      }
      try (var scope = TracedScope.open("flag", new FlagJoiner())) {
        scope.fork(task);
        traced.add(scope.join());
      }
    }
    assertThat(plain).containsExactly(List.of("FAILED:false"), List.of("FAILED:true"));
    assertThat(traced).isEqualTo(plain);
  }
}
