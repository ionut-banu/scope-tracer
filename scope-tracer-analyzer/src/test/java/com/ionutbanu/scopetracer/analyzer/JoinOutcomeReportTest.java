package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope.CancelledByTimeoutException;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the report says about a {@code join()} (#399), from a program under {@link TracedScope} to
 * the text of the page: the two observations the issue was opened for, a retried {@code join()},
 * and the same inside nested scopes.
 */
class JoinOutcomeReportTest {

  private static final Duration SHORT = Duration.ofMillis(20);

  @TempDir Path tempDir;

  @FunctionalInterface
  interface Program {
    void run() throws Throwable;
  }

  /** One recorded run, and what its report says. */
  private record Report(TraceModel model, Run run, RunWords words, List<RunStory.Step> steps) {

    String headline() {
      return text(words.headline());
    }

    String lede() {
      return text(words.lede());
    }

    List<String> sentences() {
      return steps.stream().map(s -> text(words.step(s))).toList();
    }

    String last() {
      return sentences().getLast().replaceAll("after [0-9.]+ ?[µm]?s", "after D");
    }

    /** The scope named {@code name}; of several, the {@code n}th to open, from 0. */
    ScopeRecord scope(String name, int n) {
      return model.scopes().stream().filter(s -> name.equals(s.name())).toList().get(n);
    }

    RunVerdict verdict(String name) {
      return verdict(name, 0);
    }

    RunVerdict verdict(String name, int n) {
      return RunVerdict.of(run, scope(name, n));
    }

    /** The page without its styles, scripts and embedded trace. */
    String page() {
      return HtmlRenderer.render(model)
          .replaceAll("(?s)<style.*?</style>", "")
          .replaceAll("(?s)<script.*?</script>", "");
    }

    String json() {
      return TraceModelJson.toJson(model);
    }

    private static String text(String html) {
      return html.replaceAll("<[^>]*>", "").replace("&#39;", "'").replace("&quot;", "\"");
    }
  }

  private Report report(Program program) throws Exception {
    var jfr =
        TestRecordings.record(
            tempDir.resolve("join.jfr"),
            (r, f) -> {
              try {
                program.run();
              } catch (Exception | Error e) {
                throw e;
              } catch (Throwable t) {
                throw new AssertionError(t);
              }
            });
    var model = JfrParser.parse(jfr);
    var runs = Run.of(model);
    assertThat(runs).hasSize(1);
    var context = SlowCancel.Context.of(model);
    var steps = RunStory.of(runs.get(0), context);
    return new Report(model, runs.get(0), new RunWords(runs.get(0), steps, context), steps);
  }

  /** Returns once interrupted, as a task that ignores the cancel does. */
  private static Callable<Object> ignoresInterrupt() {
    return () -> {
      try {
        new CountDownLatch(1).await();
      } catch (InterruptedException ignored) {
        // returns all the same
      }
      return "ignored";
    };
  }

  /** Two answers must arrive; {@code result()} throws when they did not. */
  static final class Quorum implements Joiner<Object, Object, IllegalStateException> {
    @Override
    public Object result() {
      throw new IllegalStateException("no quorum");
    }

    @Override
    public Object timeout() {
      return result();
    }
  }

  // ── the two observations ───────────────────────────────────────────────────

  @Test
  void aDeadlineWhoseTasksIgnoredTheInterruptReadsTimedOut() throws Exception {
    var report =
        report(
            () -> {
              try (var scope = TracedScope.open("R", c -> c.withTimeout(SHORT))) {
                scope.fork("t", ignoresInterrupt());
                scope.fork("u", ignoresInterrupt());
                assertThatThrownBy(scope::join)
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(CancelledByTimeoutException.class);
              }
            });

    assertThat(report.headline()).isEqualTo("R reached its deadline");
    assertThat(report.lede())
        .isEqualTo(
            "join() found that the deadline had passed. The recording does not say when that was.");
    assertThat(report.last()).isEqualTo("R closes after D.");
    assertThat(report.sentences()).noneMatch(s -> s.contains("finishes last"));
    assertThat(report.verdict("R")).isEqualTo(RunVerdict.TIMED_OUT);
    assertThat(RunFacts.rootCause(report.run())).isEmpty();
    assertThat(RunFacts.endedBy(report.run(), report.run().root()))
        .isEqualTo(RunFacts.EndedBy.DEADLINE);
    String page = report.page();
    assertThat(page)
        .contains("timed out")
        .doesNotContain("finished last", "critical path +", "class=\"deadline-marker\"")
        .doesNotContain("deadline +");
    assertThat(report.json())
        .contains(
            "\"timeoutNanos\":null,\"joinOutcome\":\"threw\",\"joinExceptionType\":"
                + "\"java.util.concurrent.ExecutionException\",\"joinTimedOut\":true",
            "\"timedOut\":1",
            "\"deadline\":1",
            "{\"type\":\"hitDeadline\",\"runs\":["
                + report.run().root().scopeId()
                + "],\"timeoutNanos\":null,\"label\":null,\"callSite\":null,\"count\":0}");
  }

  @Test
  void aDeadlineThatCancelledTasksCountsThem() throws Exception {
    var report =
        report(
            () -> {
              try (var scope = TracedScope.open("R", c -> c.withTimeout(SHORT))) {
                scope.fork(
                    "t",
                    () -> {
                      new CountDownLatch(1).await();
                      return "never";
                    });
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              }
            });

    assertThat(report.headline()).isEqualTo("R reached its deadline");
    assertThat(report.lede())
        .isEqualTo(
            "join() found that the deadline had passed. The recording does not say when that was."
                + " 1 task was cancelled.");
  }

  @Test
  void aJoinerWhoseResultThrowsReadsFailed() throws Exception {
    var report =
        report(
            () -> {
              try (var scope = TracedScope.open("R", new Quorum())) {
                scope.fork("t", () -> "a");
                assertThatThrownBy(scope::join).hasMessage("no quorum");
              }
            });

    assertThat(report.headline()).isEqualTo("R failed because join() threw IllegalStateException");
    assertThat(report.lede())
        .isEqualTo("No task of R failed; join() itself threw IllegalStateException.");
    assertThat(report.last()).isEqualTo("R closes after D. join() threw.");
    assertThat(report.page()).contains("· failed").doesNotContain("no quorum");
    long id = report.run().root().scopeId();
    assertThat(report.json())
        .contains(
            "\"succeeded\":0,\"failed\":1",
            "{\"type\":\"failedSameWay\",\"runs\":["
                + id
                + "],\"label\":null,\"callSite\":null,\"exceptionType\":null,\"message\":null}",
            "\"threw\":1");
  }

  // ── a retried join() ───────────────────────────────────────────────────────

  @Test
  void anInterruptedJoinThatWasRetriedReadsSucceeded() throws Exception {
    var report =
        report(
            () -> {
              var release = new CountDownLatch(1);
              try (var scope = TracedScope.open("R")) {
                scope.fork(
                    "t",
                    () -> {
                      release.await();
                      return "a";
                    });
                Thread.currentThread().interrupt();
                assertThatThrownBy(scope::join).isInstanceOf(InterruptedException.class);
                release.countDown();
                scope.join();
              }
            });

    assertThat(report.run().root().cancelTime()).isNull();
    assertThat(report.headline()).startsWith("R succeeded in ");
    assertThat(report.lede()).isEqualTo("Its one task, t, returned.");
    assertThat(report.page()).doesNotContain("cancelled", "interrupted");
  }

  // ── nested ─────────────────────────────────────────────────────────────────

  @Test
  void aNestedJoinerWhoseResultThrowsIsWhatItsOpenerRethrew() throws Exception {
    var report =
        report(
            () -> {
              try (var root = TracedScope.open("R")) {
                root.fork(
                    "t",
                    () -> {
                      try (var inner = TracedScope.open("S", new Quorum())) {
                        inner.fork("u", () -> "a");
                        return inner.join();
                      }
                    });
                assertThatThrownBy(root::join).isInstanceOf(ExecutionException.class);
              }
            });

    assertThat(report.headline())
        .isEqualTo("R failed because join() of S, a scope inside it, threw IllegalStateException");
    assertThat(report.sentences())
        .contains(
            "join() of S threw IllegalStateException with no failed task, so join() inside t"
                + " throws and t fails.")
        .noneMatch(s -> s.contains("failed in S"));
    assertThat(RunFacts.rootCause(report.run())).isEmpty();
    assertThat(report.page()).doesNotContain("root cause");
    assertThat(report.verdict("S")).isEqualTo(RunVerdict.FAILED);
  }

  /** Two levels down, in two scopes named alike: each has its own join fact (#241). */
  @Test
  void aNestedDeadlineIsWhatItsOpenerRethrewTwoLevelsDown() throws Exception {
    var report =
        report(
            () -> {
              try (var root = TracedScope.open("R")) {
                root.fork(
                    "t",
                    () -> {
                      try (var middle = TracedScope.open("same")) {
                        middle.fork(
                            "u",
                            () -> {
                              try (var inner =
                                  TracedScope.open("same", c -> c.withTimeout(SHORT))) {
                                inner.fork("v", ignoresInterrupt());
                                return inner.join();
                              }
                            });
                        return middle.join();
                      }
                    });
                assertThatThrownBy(root::join).isInstanceOf(ExecutionException.class);
              }
            });

    assertThat(report.headline())
        .isEqualTo("R failed because same (2), a scope inside it, reached its deadline");
    assertThat(report.sentences())
        .contains(
            "same (2) reached its deadline, so join() inside u throws and u fails.",
            "u failed in same (1), so join() inside t throws and t fails too.");
    assertThat(RunFacts.rootCause(report.run())).isEmpty();
    assertThat(report.verdict("same", 0)).isEqualTo(RunVerdict.FAILED);
    assertThat(report.verdict("same", 1)).isEqualTo(RunVerdict.TIMED_OUT);
  }

  /** A caught exception: the child still threw, whatever its opener did with it. */
  @Test
  void aNestedDeadlineAndQuorumThatWereCaughtLeaveTheRunSucceeded() throws Exception {
    var report =
        report(
            () -> {
              try (var root = TracedScope.open("R")) {
                root.fork(
                    "t",
                    () -> {
                      try (var inner = TracedScope.open("S", new Quorum())) {
                        inner.fork(
                            "u",
                            () -> {
                              throw new IllegalArgumentException("one answer is missing");
                            });
                        inner.join();
                      } catch (IllegalStateException caught) {
                        return "fallback";
                      }
                      return "a";
                    });
                root.join();
              }
            });

    assertThat(report.verdict("R")).isEqualTo(RunVerdict.SUCCEEDED);
    assertThat(report.verdict("S")).isEqualTo(RunVerdict.FAILED);
  }

  /** {@code allUntil} returns at its deadline, so it explains nothing: the task is the cause. */
  @Test
  void aNestedJoinThatReturnedAtItsDeadlineExplainsNoFailure() throws Exception {
    var report =
        report(
            () -> {
              try (var root = TracedScope.open("R")) {
                root.fork(
                    "t",
                    () -> {
                      try (var inner =
                          TracedScope.open(
                              "S", new ReturnsAtDeadline(), c -> c.withTimeout(SHORT))) {
                        inner.fork("u", ignoresInterrupt());
                        inner.join();
                      }
                      throw new IllegalArgumentException("t's own");
                    });
                assertThatThrownBy(root::join).isInstanceOf(ExecutionException.class);
              }
            });

    assertThat(report.headline())
        .isEqualTo("R failed because t threw IllegalArgumentException: \"t's own\"");
    assertThat(report.verdict("S")).isEqualTo(RunVerdict.TIMED_OUT);
  }

  /** Its name says nothing about its {@code timeout()}. */
  static final class ReturnsAtDeadline implements Joiner<Object, Object, RuntimeException> {
    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      return false;
    }

    @Override
    public Object result() {
      return "all";
    }

    @Override
    public Object timeout() {
      return "some";
    }
  }

  // ── not a deadline ─────────────────────────────────────────────────────────

  @Test
  void aTaskThatThrowsTheTimeoutExceptionItselfIsAnOrdinaryFailure() throws Exception {
    var report =
        report(
            () -> {
              try (var scope = TracedScope.open("R")) {
                scope.fork(
                    "t",
                    () -> {
                      throw new CancelledByTimeoutException();
                    });
                assertThatThrownBy(scope::join)
                    .hasCauseInstanceOf(CancelledByTimeoutException.class);
              }
            });

    assertThat(report.verdict("R")).isEqualTo(RunVerdict.FAILED);
    assertThat(report.headline())
        .startsWith("R failed because t threw StructuredTaskScope$CancelledByTimeoutException");
  }

  /** An empty {@code anySuccessfulOrThrow} scope keeps the words it had. */
  @Test
  void anEmptyScopeThatNeededAnAnswerKeepsItsWords() throws Exception {
    var report =
        report(
            () -> {
              try (var scope = TracedScope.open("R", Joiner.<Object>anySuccessfulOrThrow())) {
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              }
            });

    assertThat(report.headline()).isEqualTo("R failed");
    assertThat(report.lede())
        .isEqualTo("It forked no tasks, so join() had no result to return and threw.");
  }

  /** The deadline passed and nobody joined: cancelled, and the critical path claims nothing. */
  @Test
  void aScopeThatWasNeverJoinedReadsCancelledWithoutACancelEvent() throws Exception {
    var report =
        report(
            () -> {
              var scope = TracedScope.open("R", c -> c.withTimeout(SHORT));
              scope.fork("t", ignoresInterrupt());
              while (!scope.isCancelled()) Thread.onSpinWait();
              assertThatThrownBy(scope::close).isInstanceOf(IllegalStateException.class);
            });

    assertThat(report.run().root().cancelTime()).isNull();
    assertThat(report.headline()).isEqualTo("R was cancelled");
    assertThat(report.lede()).isEqualTo("It was closed before join().");
    assertThat(HtmlRenderer.criticalTaskId(report.run().root())).isEqualTo(-1);
  }
}
