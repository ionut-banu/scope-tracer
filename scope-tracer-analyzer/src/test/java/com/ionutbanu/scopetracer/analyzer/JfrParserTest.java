package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord.ParentRef;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import com.ionutbanu.scopetracer.core.events.TaskForkedEvent;
import com.ionutbanu.scopetracer.core.events.TaskSucceededEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JfrParserTest {

  @TempDir Path tempDir;

  // --- helpers ---

  private TraceModel capture(String label, ThrowingRunnable action) throws Exception {
    var jfr = tempDir.resolve(label + ".jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try {
        action.run();
      } finally {
        recording.stop();
      }
      recording.dump(jfr);
    }
    return JfrParser.parse(jfr);
  }

  @FunctionalInterface
  interface ThrowingRunnable {
    void run() throws Exception;
  }

  // --- single task success ---

  @Test
  void singleSuccessfulTask() throws Exception {
    var model =
        capture(
            "single-success",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "single-success",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(() -> "result");
                scope.join();
              }
            });

    assertThat(model.scopes()).hasSize(1);
    var scope = model.scopes().get(0);
    assertThat(scope.name()).isEqualTo("single-success");
    assertThat(scope.openTime()).isNotNull();
    assertThat(scope.closeTime()).isNotNull();
    assertThat(scope.closeTime()).isAfterOrEqualTo(scope.openTime());

    assertThat(scope.tasks()).hasSize(1);
    var task = scope.tasks().get(0);
    assertThat(task.taskId()).isEqualTo(1L);
    assertThat(task.outcome()).isInstanceOf(TaskOutcome.Success.class);
    assertThat(task.completionTime()).isNotNull();
    assertThat(task.completionTime()).isAfterOrEqualTo(task.forkTime());
  }

  // --- multiple tasks all succeed ---

  @Test
  void threeSuccessfulTasksHaveMonotonicIds() throws Exception {
    var model =
        capture(
            "three-success",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "three-success",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(() -> 1);
                scope.fork(() -> 2);
                scope.fork(() -> 3);
                scope.join();
              }
            });

    var tasks = model.scopes().get(0).tasks();
    assertThat(tasks).hasSize(3);
    assertThat(tasks.stream().map(t -> t.taskId()).sorted().toList()).containsExactly(1L, 2L, 3L);
    assertThat(tasks)
        .allSatisfy(t -> assertThat(t.outcome()).isInstanceOf(TaskOutcome.Success.class));
  }

  @Test
  void tasksAreSortedByForkTime() throws Exception {
    var model =
        capture(
            "fork-order",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "fork-order", cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(() -> 1);
                scope.fork(() -> 2);
                scope.fork(() -> 3);
                scope.join();
              }
            });

    var tasks = model.scopes().get(0).tasks();
    for (int i = 1; i < tasks.size(); i++) {
      assertThat(tasks.get(i).forkTime()).isAfterOrEqualTo(tasks.get(i - 1).forkTime());
    }
  }

  // --- task failure ---

  @Test
  void failedTaskHasCorrectExceptionType() throws Exception {
    var model =
        capture(
            "task-failed",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "task-failed", cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(
                    () -> {
                      throw new IllegalStateException("boom");
                    });
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              }
            });

    var tasks = model.scopes().get(0).tasks();
    assertThat(tasks).hasSize(1);
    var outcome = tasks.get(0).outcome();
    assertThat(outcome).isInstanceOf(TaskOutcome.Failed.class);
    var failed = (TaskOutcome.Failed) outcome;
    assertThat(failed.exceptionType()).isEqualTo(IllegalStateException.class.getName());
    assertThat(failed.exceptionMessage()).isEqualTo("boom");
    assertThat(failed.stackTrace()).isNotBlank();
  }

  @Test
  void stackTraceIsPreservedThroughParser() throws Exception {
    var model =
        capture(
            "stack-trace-round-trip",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "stack-trace-round-trip",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(
                    () -> {
                      throw new IllegalStateException("trace-test");
                    });
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              }
            });

    var outcome = (TaskOutcome.Failed) model.scopes().get(0).tasks().get(0).outcome();
    assertThat(outcome.stackTrace()).isNotBlank();
    assertThat(outcome.stackTrace()).contains("IllegalStateException");
    assertThat(outcome.stackTrace()).doesNotContain("(truncated)");
  }

  // --- cancellation ---

  @Test
  void cancelledSiblingHasCancelledOutcome() throws Exception {
    var taskStarted = new CountDownLatch(1);
    var model =
        capture(
            "cancellation",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "cancellation",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(
                    () -> {
                      taskStarted.countDown();
                      new CountDownLatch(1).await();
                      return null;
                    });
                scope.fork(
                    () -> {
                      taskStarted.await();
                      throw new RuntimeException("trigger");
                    });
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              }
            });

    var tasks = model.scopes().get(0).tasks();
    assertThat(tasks).hasSize(2);
    var outcomes = tasks.stream().map(t -> t.outcome()).toList();
    assertThat(outcomes).anySatisfy(o -> assertThat(o).isInstanceOf(TaskOutcome.Failed.class));
    assertThat(outcomes).anySatisfy(o -> assertThat(o).isInstanceOf(TaskOutcome.Cancelled.class));
  }

  // --- multiple scopes in one recording ---

  @Test
  void multipleScopesAreSortedByOpenTime() throws Exception {
    var model =
        capture(
            "multi-scope",
            () -> {
              try (var s1 =
                  TracedScope.open(
                      "scope-alpha", cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                s1.fork(() -> "a");
                s1.join();
              }
              try (var s2 =
                  TracedScope.open(
                      "scope-beta", cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                s2.fork(() -> "b");
                s2.join();
              }
            });

    assertThat(model.scopes()).hasSize(2);
    assertThat(model.scopes().get(0).name()).isEqualTo("scope-alpha");
    assertThat(model.scopes().get(1).name()).isEqualTo("scope-beta");
    assertThat(model.scopes().get(0).openTime())
        .isBeforeOrEqualTo(model.scopes().get(1).openTime());
  }

  // --- scope record fields ---

  @Test
  void scopeRecordOwnerThreadNameIsPopulated() throws Exception {
    var model =
        capture(
            "owner-thread",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "owner-thread",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(() -> 1);
                scope.join();
              }
            });

    assertThat(model.scopes().get(0).ownerThreadName()).isNotBlank();
  }

  @Test
  void taskForkTimeIsWithinScopeWindow() throws Exception {
    var model =
        capture(
            "time-bounds",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "time-bounds", cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(() -> "x");
                scope.join();
              }
            });

    var scope = model.scopes().get(0);
    for (var task : scope.tasks()) {
      assertThat(task.forkTime()).isAfterOrEqualTo(scope.openTime());
      if (scope.closeTime() != null) {
        assertThat(task.forkTime()).isBeforeOrEqualTo(scope.closeTime());
      }
    }
  }

  // --- nesting detection ---

  @Test
  void nestedScopeDetectsParentRef() throws Exception {
    var model =
        capture(
            "nested-scope-detection",
            () -> {
              try (var outer =
                  TracedScope.open(
                      "order-processing",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                outer.fork(
                    () -> {
                      try (var inner =
                          TracedScope.open(
                              "payment-steps",
                              cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                        inner.fork(() -> "authorise");
                        inner.join();
                      }
                      return "payment-done";
                    });
                outer.join();
              }
            });

    var paymentSteps =
        model.scopes().stream()
            .filter(s -> s.name().equals("payment-steps"))
            .findFirst()
            .orElseThrow();

    assertThat(paymentSteps.parent()).isNotNull();
    assertThat(paymentSteps.parent().scopeName()).isEqualTo("order-processing");
  }

  // --- two-level nesting ---

  /**
   * Exercises nesting detection ({@link ScopeNesting}) with three levels of scope containment
   * (grandparent → parent → child). Each level must resolve its direct parent only — not any
   * ancestor further up the chain.
   */
  @Test
  void twoLevelNestedScopeDetectsGrandparentRef() throws Exception {
    var model =
        capture(
            "two-level-nesting",
            () -> {
              try (var grandparent =
                  TracedScope.open(
                      "grandparent-scope",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                grandparent.fork(
                    () -> {
                      try (var parent =
                          TracedScope.open(
                              "parent-scope",
                              cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                        parent.fork(
                            () -> {
                              try (var child =
                                  TracedScope.open(
                                      "child-scope",
                                      cfg ->
                                          cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                                child.fork(() -> "leaf");
                                child.join();
                              }
                              return "child-done";
                            });
                        parent.join();
                      }
                      return "parent-done";
                    });
                grandparent.join();
              }
            });

    var parentScope =
        model.scopes().stream()
            .filter(s -> s.name().equals("parent-scope"))
            .findFirst()
            .orElseThrow();
    var childScope =
        model.scopes().stream()
            .filter(s -> s.name().equals("child-scope"))
            .findFirst()
            .orElseThrow();

    assertThat(parentScope.parent()).isNotNull();
    assertThat(parentScope.parent().scopeName()).isEqualTo("grandparent-scope");
    assertThat(childScope.parent()).isNotNull();
    assertThat(childScope.parent().scopeName()).isEqualTo("parent-scope");
  }

  // --- concurrent same-name scope isolation ---

  /**
   * Two same-named scopes running simultaneously on separate threads must not be erroneously linked
   * as parent/child. Nesting detection ({@link ScopeNesting}) uses thread-ID + time containment;
   * concurrent scopes on different threads with non-overlapping thread IDs must both have {@code
   * null} parent.
   */
  @Test
  void concurrentSameNameScopesAreNotMutuallyAssignedAsParent() throws Exception {
    var model =
        capture(
            "concurrent-same-name",
            () -> {
              var ready = new CountDownLatch(2);
              var release = new CountDownLatch(1);
              var t1 =
                  Thread.ofPlatform()
                      .start(
                          () -> {
                            try {
                              ready.countDown();
                              release.await();
                              try (var scope =
                                  TracedScope.open(
                                      "parallel-scope",
                                      cfg ->
                                          cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                                scope.fork(() -> "t1");
                                scope.join();
                              }
                            } catch (Exception e) {
                              throw new RuntimeException(e);
                            }
                          });
              var t2 =
                  Thread.ofPlatform()
                      .start(
                          () -> {
                            try {
                              ready.countDown();
                              release.await();
                              try (var scope =
                                  TracedScope.open(
                                      "parallel-scope",
                                      cfg ->
                                          cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                                scope.fork(() -> "t2");
                                scope.join();
                              }
                            } catch (Exception e) {
                              throw new RuntimeException(e);
                            }
                          });
              ready.await();
              release.countDown();
              t1.join();
              t2.join();
            });

    var records = model.scopes().stream().filter(s -> "parallel-scope".equals(s.name())).toList();
    assertThat(records).hasSize(2);
    // Concurrent scopes on separate threads must not be linked as parent/child.
    assertThat(records).allSatisfy(s -> assertThat(s.parent()).isNull());
  }

  // --- scopeId uniqueness for same-named scopes ---

  /**
   * Regression test: two sequential scopes with identical names must produce two distinct
   * ScopeRecords with different scopeIds. Before the scopeId fix, name-based keying collapsed them.
   */
  @Test
  void twoScopesWithSameNameHaveDistinctScopeIds() throws Exception {
    var model =
        capture(
            "same-name-scopes",
            () -> {
              try (var s1 =
                  TracedScope.open(
                      "duplicate-name",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                s1.fork(() -> "first");
                s1.join();
              }
              try (var s2 =
                  TracedScope.open(
                      "duplicate-name",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                s2.fork(() -> "second");
                s2.join();
              }
            });

    var records = model.scopes().stream().filter(s -> "duplicate-name".equals(s.name())).toList();
    assertThat(records).hasSize(2);
    assertThat(records.get(0).scopeId()).isNotEqualTo(records.get(1).scopeId());
    assertThat(records).allSatisfy(s -> assertThat(s.tasks()).hasSize(1));
    assertThat(records)
        .allSatisfy(
            s -> assertThat(s.tasks().get(0).outcome()).isInstanceOf(TaskOutcome.Success.class));
  }

  /**
   * A configuration function's {@code withName} names the underlying scope only: the parsed scope
   * is named by the {@code name} argument, which every event carries as {@code scopeName}.
   */
  @Test
  void configFunctionWithNameDoesNotRenameTheParsedScope() throws Exception {
    var model =
        capture(
            "config-with-name",
            () -> {
              try (var scope =
                  TracedScope.open("the-name-argument", cfg -> cfg.withName("other-name"))) {
                scope.fork(() -> "x");
                scope.join();
              }
            });

    assertThat(model.scopes()).noneMatch(s -> "other-name".equals(s.name()));
    assertThat(model.scopes().stream().filter(s -> "the-name-argument".equals(s.name())))
        .singleElement()
        .satisfies(s -> assertThat(s.tasks()).hasSize(1));
  }

  // --- empty recording ---

  @Test
  void emptyRecordingProducesEmptyModel() throws IOException {
    var jfr = tempDir.resolve("empty.jfr");
    try (var recording = new Recording()) {
      recording.start();
      recording.stop();
      recording.dump(jfr);
    }
    var model = JfrParser.parse(jfr);
    assertThat(model.scopes()).isEmpty();
  }

  // --- out-of-order JFR event buffering (pendingCompletions / pendingCloses) ---

  /**
   * JFR flushes virtual-thread buffers independently; task-completion events can appear in the file
   * before {@code ScopeOpened}. The parser buffers such events and applies them once the open event
   * is seen. This test uses virtual threads with many concurrent tasks — where such reordering is
   * empirically likely — and verifies the reconstructed model is always correct.
   */
  @Test
  void virtualThreadScopeWithManyConcurrentTasksProducesCorrectModel() throws Exception {
    var model =
        capture(
            "vt-concurrent",
            () -> {
              // Default factory is virtual threads — JFR buffer flush ordering is not guaranteed.
              try (var scope = TracedScope.open("vt-concurrent")) {
                for (int i = 0; i < 20; i++) {
                  final int id = i;
                  scope.fork(() -> id * id);
                }
                scope.join();
              }
            });

    assertThat(model.scopes()).hasSize(1);
    var scope = model.scopes().get(0);
    assertThat(scope.tasks()).hasSize(20);
    assertThat(scope.closeTime()).isNotNull();
    assertThat(scope.tasks())
        .allSatisfy(t -> assertThat(t.outcome()).isInstanceOf(TaskOutcome.Success.class))
        .allSatisfy(t -> assertThat(t.completionTime()).isNotNull());
  }

  // --- truncated recording ---

  /**
   * When a recording is stopped while a task is still running, the file contains {@code
   * ScopeOpened} and {@code TaskForked} but no completion or close events. The parser must produce
   * a {@code ScopeRecord} with {@code null} {@code closeTime} and a {@code TaskRecord} with {@code
   * null} {@code completionTime} and {@code null} {@code outcome}.
   */
  @Test
  void truncatedRecordingYieldsNullCompletionTimeAndOutcome() throws Exception {
    var jfr = tempDir.resolve("truncated.jfr");
    var taskStarted = new CountDownLatch(1);
    var unblock = new CountDownLatch(1);

    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();

      // fork() must be called from the owner thread — the task callable runs concurrently.
      var scope =
          TracedScope.open(
              "truncated-scope", cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()));
      scope.fork(
          () -> {
            taskStarted.countDown();
            unblock.await(); // blocks until we let it go
            return "done";
          });

      taskStarted.await(); // task is running; TaskForked emitted, no completion yet

      // Dump while the task is still blocked — TaskSucceeded and ScopeClosed are NOT in the file.
      recording.stop();
      recording.dump(jfr);

      // Clean up: unblock task, let scope close normally (events go nowhere, recording is stopped).
      unblock.countDown();
      scope.join();
      scope.close();
    }

    var model = JfrParser.parse(jfr);
    assertThat(model.scopes()).hasSize(1);
    var scope = model.scopes().get(0);
    assertThat(scope.name()).isEqualTo("truncated-scope");
    assertThat(scope.closeTime()).isNull();
    assertThat(scope.tasks()).hasSize(1);
    assertThat(scope.tasks().get(0).completionTime()).isNull();
    assertThat(scope.tasks().get(0).outcome()).isNull();
  }

  // --- a task with no completion has an unknown thread (#203) ---

  /**
   * The agent's v0.6.0 fixture: {@code contract-open}'s task was still blocked when the recording
   * was written. Its {@code TaskForked} is on the scope owner's thread, which is not the thread the
   * task runs on, so its thread is unknown; the scope's owner is unchanged.
   */
  @Test
  void agentFixtureRunningTaskHasUnknownThread() throws Exception {
    var model = JfrParser.parse(TestRecordings.resource("recordings/v0.6.0-contract.jfr"));

    var open =
        model.scopes().stream()
            .filter(s -> s.name().equals("contract-open"))
            .findFirst()
            .orElseThrow();
    assertThat(open.scopeId()).isEqualTo(6L);
    assertThat(open.ownerThreadName()).isEqualTo("contract-open-owner");
    assertThat(open.ownerThreadId()).isEqualTo(48L);
    assertThat(open.tasks())
        .singleElement()
        .satisfies(
            t -> {
              assertThat(t.taskName()).isEqualTo("ContractFixture#main:76");
              assertThat(t.threadName()).isNull();
              assertThat(t.threadId()).isEqualTo(-1L);
              assertThat(t.completionTime()).isNull();
              assertThat(t.outcome()).isNull();
            });
  }

  /**
   * As {@link #truncatedRecordingYieldsNullCompletionTimeAndOutcome()}, with the scope opened on a
   * platform thread with a distinctive name: the running task does not take the owner's name.
   */
  @Test
  void runningTaskOnNamedOwnerHasUnknownThread() throws Exception {
    var jfr = tempDir.resolve("truncated-named-owner.jfr");
    var taskStarted = new CountDownLatch(1);
    var unblock = new CountDownLatch(1);
    var owner =
        new FutureTask<Void>(
            () -> {
              try (var scope =
                  TracedScope.open(
                      "truncated-named",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                // TaskForked is committed when fork() returns (#91): the task reports itself
                // started only after that, so the dump holds the fork.
                var forked = new CountDownLatch(1);
                scope.fork(
                    () -> {
                      forked.await();
                      taskStarted.countDown();
                      unblock.await();
                      return "done";
                    });
                forked.countDown();
                scope.join();
              }
              return null;
            });

    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      Thread.ofPlatform().name("truncated-owner").start(owner);
      try {
        assertThat(taskStarted.await(10, TimeUnit.SECONDS)).isTrue();
        // Dumped while the task is blocked: no completion and no ScopeClosed in the file.
        recording.stop();
        recording.dump(jfr);
      } finally {
        unblock.countDown();
        owner.get(10, TimeUnit.SECONDS);
      }
    }

    var scope = JfrParser.parse(jfr).scopes().get(0);
    assertThat(scope.name()).isEqualTo("truncated-named");
    assertThat(scope.ownerThreadName()).isEqualTo("truncated-owner");
    assertThat(scope.tasks())
        .singleElement()
        .satisfies(
            t -> {
              assertThat(t.completionTime()).isNull();
              assertThat(t.threadName()).isNull();
              assertThat(t.threadId()).isEqualTo(-1L);
            });
  }

  /**
   * A root scope on {@code nest-owner} whose task opens a child scope, whose task opens a
   * grandchild scope, whose task blocks; dumped while it is blocked. None of the three tasks has a
   * completion, so none has a known thread; each scope still names the task that opened it, so the
   * tree is root, child, grandchild (#241).
   */
  @Test
  void nestedTasksAllStillRunningAreStillTheParents() throws Exception {
    var jfr = tempDir.resolve("nested-running.jfr");
    var leafRunning = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    // TaskForked is committed when fork() returns (#91): each fork is counted down after its
    // fork() returned, and the leaf reports itself running only once all three were.
    var forked = new CountDownLatch(3);
    var owner =
        new FutureTask<Void>(
            () -> {
              try (var root = TracedScope.open("nest-root")) {
                root.fork(
                    () -> {
                      try (var child = TracedScope.open("nest-child")) {
                        child.fork(
                            () -> {
                              try (var grandchild = TracedScope.open("nest-grandchild")) {
                                grandchild.fork(
                                    () -> {
                                      forked.await();
                                      leafRunning.countDown();
                                      release.await();
                                      return "leaf";
                                    });
                                forked.countDown();
                                grandchild.join();
                              }
                              return "child";
                            });
                        forked.countDown();
                        child.join();
                      }
                      return "root";
                    });
                forked.countDown();
                root.join();
              }
              return null;
            });

    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      Thread.ofPlatform().name("nest-owner").start(owner);
      try {
        assertThat(leafRunning.await(10, TimeUnit.SECONDS)).isTrue();
        recording.stop();
        recording.dump(jfr);
      } finally {
        release.countDown();
        owner.get(10, TimeUnit.SECONDS);
      }
    }

    var model = JfrParser.parse(jfr);
    assertThat(model.scopes())
        .extracting(s -> s.name())
        .containsExactly("nest-root", "nest-child", "nest-grandchild");
    assertThat(model.scopes().get(0).ownerThreadName()).isEqualTo("nest-owner");
    assertThat(model.scopes())
        .allSatisfy(
            s -> {
              assertThat(s.closeTime()).isNull();
              assertThat(s.ownerThreadId()).isPositive();
              assertThat(s.tasks())
                  .singleElement()
                  .satisfies(
                      t -> {
                        assertThat(t.completionTime()).isNull();
                        assertThat(t.threadName()).isNull();
                        assertThat(t.threadId()).isEqualTo(-1L);
                      });
            });

    var root = model.scopes().get(0);
    var child = model.scopes().get(1);
    var grandchild = model.scopes().get(2);
    assertThat(root.parent()).isNull();
    assertThat(child.parent()).isEqualTo(new ParentRef(root.scopeId(), "nest-root", 1));
    assertThat(grandchild.parent()).isEqualTo(new ParentRef(child.scopeId(), "nest-child", 1));

    var html = HtmlRenderer.render(model);
    assertThat(html.split(Pattern.quote("<td>&lt;unknown&gt;</td>"), -1)).hasSize(4);
    assertThat(html).doesNotContain("<td>nest-owner</td>").doesNotContain("&lt;virtual&gt;");
  }

  /**
   * Recordings made before {@code ScopeCancelled} existed (#65): every scope's {@code cancelTime}
   * is {@code null}, and the report draws no cancel marker and no after-cancel text.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "recordings/v0.1.0-nested-failed-cancelled.jfr",
        "recordings/v0.2.0-nested-and-failed.jfr",
        "recordings/v0.6.0-contract.jfr"
      })
  void recordingsWithoutScopeCancelledHaveNoCancelTime(String fixture) throws Exception {
    var model = JfrParser.parse(TestRecordings.resource(fixture));

    assertThat(model.scopes()).isNotEmpty().allSatisfy(s -> assertThat(s.cancelTime()).isNull());
    assertThat(model.scopes()).allSatisfy(s -> assertThat(s.cancelThreadId()).isNull());
    // #252: with no ScopeCancelled no cancelled task names a cancelling task
    assertThat(ReportParts.body(HtmlRenderer.render(model)))
        .doesNotContain("cancel-marker")
        .doesNotContain("after-cancel")
        .doesNotContain("cancelled ← #");
  }

  /**
   * #252: the v0.1.0 fixture has a failed task and cancelled siblings; their report read {@code
   * cancelled ← #N} after the earliest failure and now reads plain {@code cancelled}.
   */
  @Test
  void cancelledTasksOfARecordingWithoutScopeCancelledReadPlainCancelled() throws Exception {
    var model =
        JfrParser.parse(TestRecordings.resource("recordings/v0.1.0-nested-failed-cancelled.jfr"));
    assertThat(model.scopes())
        .anySatisfy(
            s ->
                assertThat(s.tasks())
                    .anyMatch(t -> t.outcome() instanceof TaskOutcome.Cancelled)
                    .anyMatch(t -> t.outcome() instanceof TaskOutcome.Failed));

    assertThat(HtmlRenderer.render(model))
        .contains("<span class=\"outcome-cancelled\">cancelled</span>")
        .doesNotContain("cancelled ← #");
  }

  /**
   * The {@code v0.7.0-cancelled} fixture (#65), recorded with the agent from {@code
   * recordings/v0.7.0-cancelled.java.txt} (see {@code TraceModelJsonContractTest} for the command).
   * Needs {@code recordings/v0.7.0-cancelled.jfr}, which only a JDK 27 can record: it fails with a
   * missing resource until that file is committed.
   */
  @Test
  void v070CancelledFixtureHasTheCancelTimeOfEachCancelledScope() throws Exception {
    var model = JfrParser.parse(TestRecordings.resource("recordings/v0.7.0-cancelled.jfr"));
    var byName =
        new java.util.HashMap<String, com.ionutbanu.scopetracer.analyzer.model.ScopeRecord>();
    model.scopes().forEach(s -> byName.put(s.name(), s));

    assertThat(byName).containsOnlyKeys("fail-fast", "race", "calm");
    assertThat(byName.get("calm").cancelTime()).isNull();
    var failFast = byName.get("fail-fast");
    var race = byName.get("race");
    assertThat(failFast.cancelTime()).isNotNull();
    assertThat(race.cancelTime()).isNotNull();

    var stubborn = taskNamed(failFast, "Stubborn");
    var interrupted = taskNamed(failFast, "Interrupted");
    var loser = taskNamed(race, "Loser");
    assertThat(stubborn.outcome()).isInstanceOf(TaskOutcome.Success.class);
    assertThat(interrupted.outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    assertThat(loser.outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    assertThat(stubborn.completionTime()).isAfter(failFast.cancelTime());
    assertThat(interrupted.completionTime()).isAfter(failFast.cancelTime());
    assertThat(loser.completionTime()).isAfter(race.cancelTime());
    assertThat(taskNamed(failFast, "Fails").outcome()).isInstanceOf(TaskOutcome.Failed.class);
    assertThat(taskNamed(race, "Winner").outcome()).isInstanceOf(TaskOutcome.Success.class);
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 0, 0, 0, 0));
    assertThat(HtmlRenderer.render(model))
        .contains("<line class=\"cancel-marker\"")
        .contains("returned +")
        .contains("after cancel");

    // #252: each ScopeCancelled is on the thread of the completion that caused it, the failure
    // under the default joiner and the success under anySuccessfulOrThrow
    var fails = taskNamed(failFast, "Fails");
    var winner = taskNamed(race, "Winner");
    assertThat(failFast.cancelThreadId()).isNotNull().isEqualTo(fails.threadId());
    assertThat(race.cancelThreadId()).isNotNull().isEqualTo(winner.threadId());
    assertThat(byName.get("calm").cancelThreadId()).isNull();
    assertThat(HtmlRenderer.cancellingTaskId(failFast)).isEqualTo(fails.taskId());
    assertThat(HtmlRenderer.cancellingTaskId(race)).isEqualTo(winner.taskId());
    var html = HtmlRenderer.render(model);
    assertThat(rowOf(html, failFast, interrupted))
        .contains("cancelled ← #" + fails.taskId() + "</span>");
    assertThat(rowOf(html, race, loser)).contains("cancelled ← #" + winner.taskId() + "</span>");
  }

  /** The table row of {@code task}, from its opening tag to its closing one. */
  private static String rowOf(
      String html, com.ionutbanu.scopetracer.analyzer.model.ScopeRecord scope, TaskRecord task) {
    int at =
        html.indexOf(
            "<tr data-scope-id=\""
                + scope.scopeId()
                + "\" data-task-id=\""
                + task.taskId()
                + "\">");
    assertThat(at).isNotNegative();
    return html.substring(at, html.indexOf("</tr>", at));
  }

  private static TaskRecord taskNamed(
      com.ionutbanu.scopetracer.analyzer.model.ScopeRecord scope, String name) {
    return scope.tasks().stream()
        .filter(t -> name.equals(t.taskName()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no task " + name + " in " + scope.name()));
  }

  /**
   * Task A fails, which cancels the scope (default joiner); task B is forked after that. Whether
   * {@code StructuredTaskScope} runs B is the JDK's call, so the model is checked against what the
   * recording holds for B: no completion means an unknown thread, a completion means that event's
   * thread.
   */
  @Test
  void taskForkedAfterCancellationHasTheThreadItsRecordingHolds() throws Exception {
    var jfr = tempDir.resolve("forked-after-cancel.jfr");
    String name = "forked-after-cancel";
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try (var scope = TracedScope.open(name)) {
        Callable<String> failing =
            () -> {
              throw new IllegalStateException("A fails");
            };
        scope.fork(failing);
        // Polled on this thread, the owner, so nothing depends on isCancelled() off the owner.
        await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(scope::isCancelled);
        scope.fork(() -> "B");
        assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
      }
      recording.stop();
      recording.dump(jfr);
    }

    var completionsOfB = new ArrayList<RecordedEvent>();
    try (var file = new RecordingFile(jfr)) {
      while (file.hasMoreEvents()) {
        var event = file.readEvent();
        var type = event.getEventType().getName();
        boolean completion =
            type.equals("com.ionutbanu.scopetracer.TaskSucceeded")
                || type.equals("com.ionutbanu.scopetracer.TaskFailed")
                || type.equals("com.ionutbanu.scopetracer.TaskCancelled");
        if (completion
            && name.equals(event.getString("scopeName"))
            && event.getLong("taskId") == 2) {
          completionsOfB.add(event);
        }
      }
    }

    var model = JfrParser.parse(jfr);
    var b =
        model.scopes().get(0).tasks().stream()
            .filter(t -> t.taskId() == 2)
            .findFirst()
            .orElseThrow();
    // #65: A's failure made the joiner cancel the scope before B was forked, so B was not running
    // at cancellation and its row has no after-cancel text, whatever its completion.
    var cancelTime = model.scopes().get(0).cancelTime();
    assertThat(cancelTime).isNotNull().isBefore(b.forkTime());
    var rendered = HtmlRenderer.render(model);
    int rowOfB =
        rendered.indexOf(
            "<tr data-scope-id=\"" + model.scopes().get(0).scopeId() + "\" data-task-id=\"2\">");
    assertThat(rendered.substring(rowOfB, rendered.indexOf("</tr>", rowOfB)))
        .doesNotContain("after-cancel");
    if (completionsOfB.isEmpty()) {
      assertThat(b.completionTime()).isNull();
      assertThat(b.threadName()).isNull();
      assertThat(b.threadId()).isEqualTo(-1L);
      var html = HtmlRenderer.render(model);
      int row =
          html.indexOf(
              "<tr data-scope-id=\"" + model.scopes().get(0).scopeId() + "\" data-task-id=\"2\">");
      assertThat(row).isNotNegative();
      assertThat(html.substring(row, html.indexOf("</tr>", row)))
          .contains("<td>&lt;unknown&gt;</td>");
      // What CI on JDK 27 recorded (#203): B has a TaskForked and no completion, and the scope
      // closed. #68 counted B as a completion missing from the recording, although no event was
      // dropped; since #248 a task forked at or after its closed scope's cancelTime is not
      // counted: the JDK never started it.
      assertThat(model.scopes().get(0).notStartedAfterCancel(b)).isTrue();
      assertThat(model.missingEvents().anyMissing()).isFalse();
      assertThat(model.missingEvents().tasksWithoutCompletionInClosedScopes()).isZero();
      assertThat(model.missingEvents()).isEqualTo(MissingEvents.NONE);
      assertThat(html).doesNotContain("recording-notice");
    } else {
      assertThat(completionsOfB).hasSize(1);
      var completion = completionsOfB.get(0);
      assertThat(b.threadName()).isEqualTo(completion.getString("threadName"));
      assertThat(b.threadId()).isEqualTo(completion.getThread().getJavaThreadId());
      assertThat(model.missingEvents()).isEqualTo(MissingEvents.NONE);
    }
  }

  // --- null exceptionMessage round-trip ---

  /**
   * When a task throws an exception with no message ({@code getMessage()} returns {@code null}),
   * {@code TaskFailedEvent.exceptionMessage} is {@code null} in the recording. The parser must
   * preserve this as {@code null} in {@code TaskOutcome.Failed.exceptionMessage()} — not convert it
   * to an empty string or a default value.
   */
  @Test
  void nullExceptionMessageIsPreservedThroughParser() throws Exception {
    var model =
        capture(
            "null-ex-message",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "null-ex-message",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(
                    () -> {
                      throw new IllegalStateException(); // no message — getMessage() returns null
                    });
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              }
            });

    var tasks = model.scopes().get(0).tasks();
    assertThat(tasks).hasSize(1);
    var outcome = (TaskOutcome.Failed) tasks.get(0).outcome();
    assertThat(outcome.exceptionType()).isEqualTo(IllegalStateException.class.getName());
    assertThat(outcome.exceptionMessage()).isNull();
  }

  // --- taskName round-trip ---

  /**
   * Explicit task names from {@link TracedScope#fork(String, java.util.concurrent.Callable)} round-
   * trip through the JFR file into {@link
   * com.ionutbanu.scopetracer.analyzer.model.TaskRecord#taskName()}.
   */
  @Test
  void explicitTaskNameSurvivesRoundTrip() throws Exception {
    var model =
        capture(
            "task-name-roundtrip",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "task-name-roundtrip",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork("findUser", () -> 1);
                scope.fork("loadCart", () -> 2);
                scope.join();
              }
            });

    var tasks = model.scopes().get(0).tasks();
    assertThat(tasks).hasSize(2);
    assertThat(tasks.stream().map(t -> t.taskName()).sorted().toList())
        .containsExactly("findUser", "loadCart");
  }

  /** Auto-derived task names also survive the round-trip and are non-blank for lambdas. */
  @Test
  void autoDerivedTaskNameSurvivesRoundTrip() throws Exception {
    var model =
        capture(
            "task-name-auto",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "task-name-auto",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(() -> 1);
                scope.join();
              }
            });

    var task = model.scopes().get(0).tasks().get(0);
    // Caller-frame fallback for lambdas — must reference this test class.
    assertThat(task.taskName()).startsWith("JfrParserTest#");
  }

  // --- callSite round-trip ---

  /**
   * The fix this feature delivers: call-site data is captured even when an explicit label is
   * supplied to {@link TracedScope#fork(String, java.util.concurrent.Callable)}.
   */
  @Test
  void explicitlyNamedForkStillCapturesCallSite() throws Exception {
    var model =
        capture(
            "explicit-name-callsite",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "explicit-name-callsite",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork("findUser", () -> 1);
                scope.join();
              }
            });

    var task = model.scopes().get(0).tasks().get(0);
    assertThat(task.taskName()).isEqualTo("findUser");
    assertThat(task.callSite()).isNotNull();
    assertThat(task.callSite().className()).isEqualTo(JfrParserTest.class.getName());
    assertThat(task.callSite().methodName()).isEqualTo("explicitlyNamedForkStillCapturesCallSite");
    assertThat(task.callSite().line()).isPositive();
  }

  /** Auto-derived forks also populate {@code callSite}. */
  @Test
  void autoDerivedForkCapturesCallSite() throws Exception {
    var model =
        capture(
            "auto-derived-callsite",
            () -> {
              try (var scope =
                  TracedScope.open(
                      "auto-derived-callsite",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                scope.fork(() -> 1);
                scope.join();
              }
            });

    var task = model.scopes().get(0).tasks().get(0);
    assertThat(task.callSite()).isNotNull();
    assertThat(task.callSite().className()).isEqualTo(JfrParserTest.class.getName());
    assertThat(task.callSite().methodName()).isEqualTo("autoDerivedForkCapturesCallSite");
    assertThat(task.callSite().line()).isPositive();
  }

  // --- callSite from hand-built events: what the agent records, before and after #86 ---

  /**
   * An agent recording now carries the call site, stamped by {@code ForkAdvice} as {@code
   * TracedScope} does: binary class name, method and line for a lambda, class only for a named
   * {@code Callable}.
   */
  @Test
  void agentShapedForksGiveTheirCallSites() throws Exception {
    var model =
        capture(
            "agent-shaped",
            () -> {
              opened(1, "Traced#main");
              forked(1, "Traced#main", 1, "Traced#main:7", "com.acme.Traced", "main", 7);
              forked(1, "Traced#main", 2, "Named", "com.acme.Plain$Named", null, 0);
              succeeded(1, "Traced#main", 1);
              succeeded(1, "Traced#main", 2);
              closed(1, "Traced#main");
            });

    var tasks = model.scopes().get(0).tasks();
    assertThat(tasks)
        .extracting(TaskRecord::callSite)
        .containsExactlyInAnyOrder(
            new CallSite("com.acme.Traced", "main", 7),
            new CallSite("com.acme.Plain$Named", null, null));
  }

  /**
   * A recording made by the agent before #86: the {@code callSite*} fields exist (they belong to
   * core's event) but were never set, so {@code hasField} is true and the values are null / 0. The
   * task has no call site and keeps its {@code taskName}, which the plugin falls back to.
   */
  @Test
  void agentForkFromBeforeTheCallSiteFieldsWereStampedHasNoCallSite() throws Exception {
    var model =
        capture(
            "agent-before",
            () -> {
              opened(1, "Traced#main");
              forked(1, "Traced#main", 1, "Traced#main:7", null, null, 0);
              succeeded(1, "Traced#main", 1);
              closed(1, "Traced#main");
            });

    var task = model.scopes().get(0).tasks().get(0);
    assertThat(task.callSite()).isNull();
    assertThat(task.taskName()).isEqualTo("Traced#main:7");
    assertThat(task.outcome()).isInstanceOf(TaskOutcome.Success.class);
  }

  /**
   * A task whose {@code TaskForked} JFR dropped is handled as before: the model is built from the
   * forks, so it is not in the model and there is no call site to show for it.
   */
  @Test
  void taskWithoutForkEventIsLeftOutAsBefore() throws Exception {
    var model =
        capture(
            "fork-dropped",
            () -> {
              opened(1, "s");
              forked(1, "s", 1, "Traced#main:7", "com.acme.Traced", "main", 7);
              succeeded(1, "s", 1);
              succeeded(1, "s", 2);
              closed(1, "s");
            });

    assertThat(model.scopes().get(0).tasks())
        .singleElement()
        .satisfies(
            t -> {
              assertThat(t.taskId()).isEqualTo(1L);
              assertThat(t.callSite()).isEqualTo(new CallSite("com.acme.Traced", "main", 7));
            });
  }

  private static void opened(long scopeId, String name) {
    var e = new ScopeOpenedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = 0;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  /** A {@code TaskForked} as {@code ForkAdvice} commits it. */
  private static void forked(
      long scopeId,
      String name,
      long taskId,
      String taskName,
      String callSiteClass,
      String callSiteMethod,
      int callSiteLine) {
    var e = new TaskForkedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.taskName = taskName;
    e.threadName = Thread.currentThread().getName();
    e.callSiteClassName = callSiteClass;
    e.callSiteMethodName = callSiteMethod;
    e.callSiteLine = callSiteLine;
    e.commit();
  }

  private static void succeeded(long scopeId, String name, long taskId) {
    var e = new TaskSucceededEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void closed(long scopeId, String name) {
    var e = new ScopeClosedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = 0;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  @jdk.jfr.Name("com.ionutbanu.scopetracer.Future")
  static final class FutureEvent extends jdk.jfr.Event {
    long scopeId;
    String scopeName;
    long taskId;
    String threadName;
  }

  @Test
  void parseCountingCountsTheSixKnownTypesFromTheSameRead() throws Exception {
    var jfr = tempDir.resolve("counting.jfr");
    var known = new java.util.concurrent.atomic.AtomicLong();
    TestRecordings.record(
        jfr,
        (r, f) -> {
          try (var scope = TracedScope.open("counted")) {
            scope.fork(() -> "ok");
            scope.join();
          }
          var orphan = new TaskSucceededEvent();
          orphan.scopeId = 7_000_000_003L;
          orphan.scopeName = "orphan";
          orphan.taskId = 1;
          orphan.threadName = "t";
          orphan.commit();
          var future = new FutureEvent();
          future.scopeId = 7_000_000_003L;
          future.scopeName = "orphan";
          future.taskId = 1;
          future.threadName = "t";
          future.commit();
        });
    try (var file = new jdk.jfr.consumer.RecordingFile(jfr)) {
      while (file.hasMoreEvents()) {
        var name = file.readEvent().getEventType().getName();
        if (name.startsWith("com.ionutbanu.scopetracer.") && !name.endsWith(".Future")) {
          known.incrementAndGet();
        }
      }
    }

    var parsed = JfrParser.parseCounting(jfr);

    assertThat(known.get()).isGreaterThanOrEqualTo(5);
    assertThat(parsed.scopeTracerEvents()).isEqualTo(known.get());
    assertThat(parsed.model()).isEqualTo(JfrParser.parse(jfr));
    // The orphan scope holds one event of the seven types; the FutureEvent with its scopeId is
    // of an unknown type and is not counted (#68).
    assertThat(parsed.model().missingEvents()).isEqualTo(new MissingEvents(0, 0, 0, 0, 1, 1));
  }
}
