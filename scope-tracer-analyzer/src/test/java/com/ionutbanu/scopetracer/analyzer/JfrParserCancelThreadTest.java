package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicInteger;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * #252: the thread of a scope's {@code ScopeCancelled}, as {@code TracedScope} records it, is the
 * thread of the task whose completion made the joiner cancel, and the report names that task. Each
 * test reads the events back with {@link RecordingFile} and checks the rule against what the
 * recording holds (the cancel event's thread is the completing task's), so a JDK that called the
 * joiner elsewhere would fail here rather than give wrong labels.
 */
class JfrParserCancelThreadTest {

  private static final String SCOPE_CANCELLED = "com.ionutbanu.scopetracer.ScopeCancelled";

  @TempDir Path tempDir;

  /** {@code anySuccessfulOrThrow}: a failure, a blocked task, then the success that cancels. */
  @Test
  void underAnySuccessfulTheSuccessIsNamedAndNotTheEarlierFailure() throws Exception {
    var rec =
        record(
            "any",
            () -> {
              try (var s = TracedScope.open("any", Joiner.<String>anySuccessfulOrThrow())) {
                Subtask<String> failing =
                    s.fork(
                        () -> {
                          throw new IllegalStateException("fails");
                        });
                while (failing.state() != Subtask.State.FAILED) {
                  Thread.onSpinWait();
                }
                var blocked = new CountDownLatch(1);
                s.fork(
                    () -> {
                      blocked.countDown();
                      new CountDownLatch(1).await();
                      return "never";
                    });
                blocked.await();
                s.fork(() -> "winner");
                assertThat(s.join()).isEqualTo("winner");
              }
            });

    var scope = rec.scope("any");
    var failed = task(scope, 1);
    var winner = task(scope, 3);
    assertThat(failed.outcome()).isInstanceOf(TaskOutcome.Failed.class);
    assertThat(winner.outcome()).isInstanceOf(TaskOutcome.Success.class);
    assertThat(task(scope, 2).outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    // what the recording shows: the cancel event is on the winner's thread
    assertThat(rec.cancelThread(scope)).isEqualTo(winner.threadId());
    assertThat(scope.cancelThreadId()).isEqualTo(winner.threadId());
    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(3L);
    assertThat(rec.row(scope, 2)).contains("cancelled ← #3</span>");
    assertThat(rec.html()).doesNotContain("cancelled ← #1");
  }

  /** The default joiner: the failure cancels, and is named as before. */
  @Test
  void underTheDefaultJoinerTheFailureIsNamed() throws Exception {
    var rec =
        record(
            "fail-fast",
            () -> {
              var running = new CountDownLatch(1);
              try (var s = TracedScope.open("fail-fast")) {
                s.fork(
                    () -> {
                      running.countDown();
                      new CountDownLatch(1).await();
                      return "never";
                    });
                s.fork(
                    () -> {
                      running.await();
                      throw new IllegalStateException("fails");
                    });
                joinQuietly(s);
              }
            });

    var scope = rec.scope("fail-fast");
    var failed = task(scope, 2);
    assertThat(failed.outcome()).isInstanceOf(TaskOutcome.Failed.class);
    assertThat(rec.cancelThread(scope)).isEqualTo(failed.threadId());
    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(2L);
    assertThat(rec.row(scope, 1)).contains("cancelled ← #2</span>");
  }

  /**
   * Two failures released together under the default joiner: the one named is the one on the cancel
   * event's thread, the failure whose completion the joiner cancelled on, and the other is never
   * named. Which of the two that is, is the JDK's call; it is read from the recording.
   */
  @Test
  void ofTwoFailuresTheOneTheJoinerCancelledOnIsNamed() throws Exception {
    var rec =
        record(
            "two-failures",
            () -> {
              var running = new CountDownLatch(3);
              var go = new CountDownLatch(1);
              try (var s = TracedScope.open("two-failures")) {
                s.fork(
                    () -> {
                      running.countDown();
                      new CountDownLatch(1).await();
                      return "never";
                    });
                for (int i = 0; i < 2; i++) {
                  s.fork(
                      () -> {
                        running.countDown();
                        go.await();
                        throw new IllegalStateException("both fail");
                      });
                }
                running.await();
                go.countDown();
                joinQuietly(s);
              }
            });

    var scope = rec.scope("two-failures");
    long cancelThread = rec.cancelThread(scope);
    var named = scope.tasks().stream().filter(t -> t.threadId() == cancelThread).toList();
    assertThat(named)
        .singleElement()
        .satisfies(t -> assertThat(t.outcome()).isInstanceOf(TaskOutcome.Failed.class));
    long namedId = named.get(0).taskId();
    // the other ends failed, or cancelled when the interrupt reached it first; never named
    long otherId = namedId == 2 ? 3 : 2;
    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(namedId);
    assertThat(rec.row(scope, 1)).contains("cancelled ← #" + namedId + "</span>");
    assertThat(rec.html()).doesNotContain("cancelled ← #" + otherId + "</span>");
  }

  /** A quorum of two, as the gallery's {@code custom-joiner}. */
  record Quorum(int needed, List<Object> results)
      implements Joiner<Object, List<Object>, RuntimeException> {
    Quorum(int needed) {
      this(needed, Collections.synchronizedList(new ArrayList<>()));
    }

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      if (subtask.state() == Subtask.State.SUCCESS) {
        results.add(subtask.get());
      }
      return results.size() >= needed;
    }

    @Override
    public List<Object> result() {
      return List.copyOf(results);
    }

    @Override
    public List<Object> timeout() {
      return List.copyOf(results);
    }
  }

  /** A quorum: the success that reached it is named, never the failed replica. */
  @Test
  void underAQuorumTheSuccessThatReachedItIsNamed() throws Exception {
    var rec =
        record(
            "quorum",
            () -> {
              var blocked = new CountDownLatch(1);
              try (var s = TracedScope.open("quorum", new Quorum(2))) {
                Subtask<Object> failing =
                    s.fork(
                        () -> {
                          throw new IllegalStateException("replica down");
                        });
                while (failing.state() != Subtask.State.FAILED) {
                  Thread.onSpinWait();
                }
                s.fork(
                    () -> {
                      blocked.countDown();
                      new CountDownLatch(1).await();
                      return "never";
                    });
                blocked.await();
                s.fork(() -> "r1");
                s.fork(() -> "r2");
                assertThat(s.join()).hasSize(2);
              }
            });

    var scope = rec.scope("quorum");
    long cancelThread = rec.cancelThread(scope);
    var named = scope.tasks().stream().filter(t -> t.threadId() == cancelThread).toList();
    assertThat(named)
        .singleElement()
        .satisfies(t -> assertThat(t.outcome()).isInstanceOf(TaskOutcome.Success.class));
    long namedId = named.get(0).taskId();
    assertThat(namedId).isIn(3L, 4L);
    assertThat(rec.row(scope, 2)).contains("cancelled ← #" + namedId + "</span>");
    assertThat(rec.html()).doesNotContain("cancelled ← #1");
  }

  /**
   * Two levels: the outer task opens an inner scope whose task fails and cancels it; the inner
   * scope's {@code join()} throws, so the outer task fails on its own thread, the inner scope's
   * owner thread, and the outer scope cancels there. Each scope names its own task.
   */
  @Test
  void nestedScopesEachNameTheirOwnTask() throws Exception {
    var rec =
        record(
            "nested",
            () -> {
              var outerBlocked = new CountDownLatch(1);
              try (var outer = TracedScope.open("outer")) {
                outer.fork(
                    () -> {
                      outerBlocked.countDown();
                      new CountDownLatch(1).await();
                      return "never";
                    });
                outer.fork(
                    () -> {
                      outerBlocked.await();
                      var innerBlocked = new CountDownLatch(1);
                      try (var inner = TracedScope.open("inner")) {
                        inner.fork(
                            () -> {
                              innerBlocked.countDown();
                              new CountDownLatch(1).await();
                              return "never";
                            });
                        inner.fork(
                            () -> {
                              innerBlocked.await();
                              throw new IllegalStateException("inner fails");
                            });
                        inner.join();
                      }
                      return "unreachable";
                    });
                joinQuietly(outer);
              }
            });

    var outer = rec.scope("outer");
    var inner = rec.scope("inner");
    var opener = task(outer, 2);
    var innerFailure = task(inner, 2);
    assertThat(inner.parent()).isNotNull();
    assertThat(inner.parent().parentScopeId()).isEqualTo(outer.scopeId());
    assertThat(inner.ownerThreadId()).isEqualTo(opener.threadId());
    assertThat(opener.outcome()).isInstanceOf(TaskOutcome.Failed.class);
    assertThat(rec.cancelThread(outer)).isEqualTo(opener.threadId());
    assertThat(rec.cancelThread(inner)).isEqualTo(innerFailure.threadId());
    assertThat(HtmlRenderer.cancellingTaskId(outer)).isEqualTo(2L);
    assertThat(HtmlRenderer.cancellingTaskId(inner)).isEqualTo(2L);
    assertThat(rec.row(outer, 1)).contains("cancelled ← #2</span>");
    assertThat(rec.row(inner, 1)).contains("cancelled ← #2</span>");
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

  /**
   * #260: a joiner that cancels in {@code onFork} for task 2. The recording holds the cancel on the
   * owner's thread, task 2 with a {@code TaskForked} and no completion (the JDK never starts it),
   * and task 1 cancelled. Task 2 is not counted as missing, the report has no notice, the CLI warns
   * about nothing, and task 1 names no cancelling task (#267).
   */
  @Test
  void theForkWhoseOwnOnForkCancelsIsNotCountedAsMissing() throws Exception {
    var rec =
        record(
            "on-fork",
            () -> {
              var running = new CountDownLatch(1);
              try (var s = TracedScope.open("on-fork", new CancelOnSecondFork())) {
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
            });

    var scope = rec.scope("on-fork");
    // what the recording shows: the cancel event is on the owner's thread
    assertThat(rec.cancelThread(scope)).isEqualTo(scope.ownerThreadId());
    var cancelling = task(scope, 2);
    assertThat(cancelling.forkTime()).isBeforeOrEqualTo(scope.cancelTime());
    assertThat(cancelling.completionTime()).isNull();
    assertThat(cancelling.threadId()).isEqualTo(-1L);
    assertThat(scope.cancelledByItsOwnFork(cancelling)).isTrue();
    assertThat(scope.neverStarted(cancelling)).isTrue();
    assertThat(task(scope, 1).outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    assertThat(scope.cancelledByItsOwnFork(task(scope, 1))).isFalse();
    assertThat(rec.model().missingEvents()).isEqualTo(MissingEvents.NONE);
    assertThat(JfrParser.incompleteTasks(rec.model())).isZero();
    assertThat(AnalyzerMain.warnings(tempDir.resolve("on-fork.jfr"), rec.model(), -1)).isEmpty();
    assertThat(rec.html()).doesNotContain("recording-notice").doesNotContain("cancelled ← #1");
    assertThat(rec.row(scope, 1)).contains("cancelled ← #2</span>");
    assertThat(rec.row(scope, 2))
        .contains("<td>&lt;unknown&gt;</td>")
        .contains("never started: its fork cancelled the scope")
        .doesNotContain("cancelled ← #");
  }

  // --- harness ---

  @FunctionalInterface
  interface Body {
    void run() throws Exception;
  }

  private record Recorded(TraceModel model, List<RecordedEvent> events, String html) {
    ScopeRecord scope(String name) {
      var scopes = model.scopes().stream().filter(s -> name.equals(s.name())).toList();
      assertThat(scopes).as("scope %s", name).hasSize(1);
      return scopes.get(0);
    }

    /** The Java thread of the scope's one {@code ScopeCancelled}, read from the recording. */
    long cancelThread(ScopeRecord scope) {
      var cancels =
          events.stream()
              .filter(e -> e.getEventType().getName().equals(SCOPE_CANCELLED))
              .filter(e -> e.getLong("scopeId") == scope.scopeId())
              .toList();
      assertThat(cancels).as("ScopeCancelled of %s", scope.name()).hasSize(1);
      assertThat(cancels.get(0).getThread()).isNotNull();
      long thread = cancels.get(0).getThread().getJavaThreadId();
      assertThat(scope.cancelThreadId()).isEqualTo(thread);
      return thread;
    }

    String row(ScopeRecord scope, long taskId) {
      int at =
          html.indexOf(
              "<tr data-scope-id=\"" + scope.scopeId() + "\" data-task-id=\"" + taskId + "\">");
      assertThat(at).as("row %d of %s", taskId, scope.name()).isNotNegative();
      return html.substring(at, html.indexOf("</tr>", at));
    }
  }

  private Recorded record(String label, Body body) throws Exception {
    var jfr = tempDir.resolve(label + ".jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try {
        body.run();
      } finally {
        recording.stop();
      }
      recording.dump(jfr);
    }
    var model = JfrParser.parse(jfr);
    return new Recorded(model, RecordingFile.readAllEvents(jfr), ClassicReport.render(model));
  }

  private static TaskRecord task(ScopeRecord scope, long taskId) {
    return scope.tasks().stream()
        .filter(t -> t.taskId() == taskId)
        .findFirst()
        .orElseThrow(() -> new AssertionError("no task " + taskId + " in " + scope.name()));
  }

  private static void joinQuietly(TracedScope<?, ?, ?> s) {
    try {
      s.join();
    } catch (Throwable expected) {
      // the failing scopes throw; what they throw is not what these tests check
    }
  }
}
