package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import com.ionutbanu.scopetracer.core.events.TaskCancelledEvent;
import com.ionutbanu.scopetracer.core.events.TaskFailedEvent;
import com.ionutbanu.scopetracer.core.events.TaskForkedEvent;
import com.ionutbanu.scopetracer.core.events.TaskSucceededEvent;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link JfrParser} must not depend on the position of an event in the file (spec §2, "Ordering").
 * Each test commits the core events from plain threads in a chosen <em>time</em> order and arranges
 * for a different <em>file</em> order: events of a thread that exits early reach the file before
 * the events of a thread that exits later. The file order the JDK produced is read back and
 * asserted, so a JDK that flushes differently fails the test instead of silently testing nothing.
 */
class JfrParserEventOrderTest {

  @TempDir Path tempDir;

  // --- the events, in the order the file must hold them ---

  @Test
  void forkBeforeOpenKeepsSucceededFailedAndCancelledTasks() throws Exception {
    var rec =
        record(
            "fork-first",
            order(
                "TaskForked:1:1",
                "TaskForked:1:2",
                "TaskForked:1:3",
                "TaskSucceeded:1:1",
                "TaskFailed:1:2",
                "TaskCancelled:1:3",
                "ScopeOpened:1:0",
                "ScopeClosed:1:0"),
            step(LATE, () -> opened(1, "s")),
            step("w", () -> forked(1, "s", 1)),
            step("w", () -> forked(1, "s", 2)),
            step("w", () -> forked(1, "s", 3)),
            step("w", () -> succeeded(1, "s", 1)),
            step("w", () -> failed(1, "s", 2)),
            step("w", () -> cancelled(1, "s", 3)),
            step(LATE, () -> closed(1, "s")));

    var scope = onlyScope(rec.model());
    assertThat(scope.closeTime()).isNotNull();
    assertThat(scope.tasks()).extracting(TaskRecord::taskId).containsExactly(1L, 2L, 3L);
    assertThat(scope.tasks().get(0).outcome()).isInstanceOf(TaskOutcome.Success.class);
    assertThat(scope.tasks().get(1).outcome()).isInstanceOf(TaskOutcome.Failed.class);
    assertThat(scope.tasks().get(2).outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    assertNothingLeftOut(rec.model());
  }

  @Test
  void succeededBeforeOpenKeepsTheTask() throws Exception {
    var rec =
        record(
            "succeeded-first",
            startsWith("TaskSucceeded:1:1"),
            step(LATE, () -> opened(1, "s")),
            step(LATE, () -> forked(1, "s", 1)),
            step("w", () -> succeeded(1, "s", 1)),
            step(LATE, () -> closed(1, "s")));

    var task = onlyScope(rec.model()).tasks().get(0);
    assertThat(task.outcome()).isInstanceOf(TaskOutcome.Success.class);
    assertNothingLeftOut(rec.model());
  }

  @Test
  void failedBeforeOpenKeepsTheTask() throws Exception {
    var rec =
        record(
            "failed-first",
            startsWith("TaskFailed:1:1"),
            step(LATE, () -> opened(1, "s")),
            step(LATE, () -> forked(1, "s", 1)),
            step("w", () -> failed(1, "s", 1)),
            step(LATE, () -> closed(1, "s")));

    var task = onlyScope(rec.model()).tasks().get(0);
    assertThat(task.outcome()).isInstanceOf(TaskOutcome.Failed.class);
    assertNothingLeftOut(rec.model());
  }

  @Test
  void cancelledBeforeOpenKeepsTheTask() throws Exception {
    var rec =
        record(
            "cancelled-first",
            startsWith("TaskCancelled:1:1"),
            step(LATE, () -> opened(1, "s")),
            step(LATE, () -> forked(1, "s", 1)),
            step("w", () -> cancelled(1, "s", 1)),
            step(LATE, () -> closed(1, "s")));

    var task = onlyScope(rec.model()).tasks().get(0);
    assertThat(task.outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    assertNothingLeftOut(rec.model());
  }

  @Test
  void closedBeforeOpenGivesTheScopeItsCloseTime() throws Exception {
    var rec =
        record(
            "closed-first",
            startsWith("ScopeClosed:1:0"),
            step(LATE, () -> opened(1, "s")),
            step(LATE, () -> forked(1, "s", 1)),
            step(LATE, () -> succeeded(1, "s", 1)),
            step("w", () -> closed(1, "s")));

    var scope = onlyScope(rec.model());
    assertThat(scope.closeTime()).isNotNull();
    assertThat(scope.tasks()).hasSize(1);
    assertNothingLeftOut(rec.model());
  }

  @Test
  void sameNamedScopesKeepTheirOwnTasks() throws Exception {
    var rec =
        record(
            "same-name",
            startsWith("TaskForked:1:1", "TaskForked:2:1", "TaskForked:2:2"),
            step(LATE, () -> opened(1, "twin")),
            step(LATE, () -> opened(2, "twin")),
            step("w", () -> forked(1, "twin", 1)),
            step("w", () -> forked(2, "twin", 1)),
            step("w", () -> forked(2, "twin", 2)),
            step("w", () -> succeeded(1, "twin", 1)),
            step("w", () -> succeeded(2, "twin", 1)),
            step("w", () -> succeeded(2, "twin", 2)),
            step(LATE, () -> closed(1, "twin")),
            step(LATE, () -> closed(2, "twin")));

    var byId = new HashMap<Long, ScopeRecord>();
    rec.model().scopes().forEach(s -> byId.put(s.scopeId(), s));
    assertThat(byId.get(1L).tasks()).extracting(TaskRecord::taskId).containsExactly(1L);
    assertThat(byId.get(2L).tasks()).extracting(TaskRecord::taskId).containsExactly(1L, 2L);
    assertThat(byId.get(1L).parent()).isNull();
    assertThat(byId.get(2L).parent()).isNull();
  }

  /**
   * A task forked in A runs on thread T1, which opens B; a task forked in B runs on T2, which opens
   * C. Every fork and completion reaches the file before the owner's {@code ScopeOpened}, so C and
   * B find their parent only if the forks of B and A were kept.
   */
  @Test
  void scopeNestedTwoDeepKeepsItsParents() throws Exception {
    var rec =
        record(
            "nested-two-deep",
            order ->
                order.indexOf("TaskForked:1:1") < order.indexOf("ScopeOpened:1:0")
                    && order.indexOf("TaskForked:2:1") < order.indexOf("ScopeOpened:2:0")
                    && order.indexOf("TaskSucceeded:1:1") < order.indexOf("ScopeOpened:1:0"),
            step(LATE, () -> opened(1, "A")),
            step("wa", () -> forked(1, "A", 1)),
            step("t1", () -> opened(2, "B")),
            step("wb", () -> forked(2, "B", 1)),
            step("t2", () -> opened(3, "C")),
            step("t2", () -> closed(3, "C")),
            step("t2", () -> succeeded(2, "B", 1)),
            step("t1", () -> closed(2, "B")),
            step("t1", () -> succeeded(1, "A", 1)),
            step(LATE, () -> closed(1, "A")));

    var byId = new HashMap<Long, ScopeRecord>();
    rec.model().scopes().forEach(s -> byId.put(s.scopeId(), s));
    assertThat(byId.get(1L).tasks()).hasSize(1);
    assertThat(byId.get(2L).tasks()).hasSize(1);
    assertThat(byId.get(1L).parent()).isNull();
    assertThat(byId.get(2L).parent()).isNotNull();
    assertThat(byId.get(2L).parent().parentScopeId()).isEqualTo(1L);
    assertThat(byId.get(2L).parent().taskId()).isEqualTo(1L);
    assertThat(byId.get(3L).parent()).isNotNull();
    assertThat(byId.get(3L).parent().parentScopeId()).isEqualTo(2L);
    assertThat(byId.get(3L).parent().taskId()).isEqualTo(1L);
  }

  @Test
  void scopeWithoutOpenedEventIsLeftOut() throws Exception {
    var rec =
        record(
            "no-open",
            order -> true,
            step("w", () -> forked(1, "orphan", 1)),
            step("w", () -> succeeded(1, "orphan", 1)),
            step("w", () -> closed(1, "orphan")),
            step("w", () -> opened(2, "whole")),
            step("w", () -> forked(2, "whole", 1)),
            step("w", () -> succeeded(2, "whole", 1)),
            step("w", () -> closed(2, "whole")));

    assertThat(rec.model().scopes()).extracting(ScopeRecord::scopeId).containsExactly(2L);
    assertThat(rec.model().scopes().get(0).tasks()).hasSize(1);
    assertThat(rec.model().missingEvents()).isEqualTo(new MissingEvents(0, 0, 0, 0, 1, 3));
  }

  /**
   * A task with a {@code TaskForked} and no completion is kept with an unknown thread: its {@code
   * TaskForked} is on the owner's thread, and that is not the thread the task ran on (#203). A task
   * with a completion and no {@code TaskForked} is left out, as before.
   */
  @Test
  void forkWithoutCompletionHasUnknownThreadAndCompletionWithoutForkIsLeftOut() throws Exception {
    var rec =
        record(
            "fork-no-completion",
            order -> true,
            step("owner", () -> opened(1, "s")),
            step("owner", () -> forked(1, "s", 1)),
            step("worker", () -> succeeded(1, "s", 2)));

    var scope = onlyScope(rec.model());
    assertThat(scope.ownerThreadName()).isEqualTo("owner");
    assertThat(scope.tasks())
        .singleElement()
        .satisfies(
            t -> {
              assertThat(t.taskId()).isEqualTo(1L);
              assertThat(t.threadName()).isNull();
              assertThat(t.threadId()).isEqualTo(-1L);
              assertThat(t.completionTime()).isNull();
              assertThat(t.outcome()).isNull();
            });
    // The scope has no close, so task 1 had not finished; task 2's completion is left out.
    assertThat(rec.model().missingEvents()).isEqualTo(new MissingEvents(1, 1, 0, 1, 0, 0));
  }

  /**
   * A closed scope with a {@code TaskSucceeded} for task 2 and no {@code TaskForked} for it: one
   * completion without a fork, and the task stays out of the model.
   */
  @Test
  void completionWithoutForkInAClosedScopeIsCountedAndLeftOut() throws Exception {
    var rec =
        record(
            "completion-no-fork",
            order -> true,
            step("owner", () -> opened(1, "s")),
            step("owner", () -> forked(1, "s", 1)),
            step("worker-1", () -> succeeded(1, "s", 1)),
            step("worker-2", () -> succeeded(1, "s", 2)),
            step("owner", () -> closed(1, "s")));

    assertThat(onlyScope(rec.model()).tasks()).extracting(TaskRecord::taskId).containsExactly(1L);
    assertThat(rec.model().missingEvents()).isEqualTo(new MissingEvents(0, 0, 0, 1, 0, 0));
  }

  // --- a recording made by a released version ---

  /**
   * {@code recordings/v0.2.0-nested-and-failed.jfr} was made by tag v0.2.0 ({@code TracedScope}
   * under a {@code Recording}). Its {@code TaskForked} events have no {@code callSite*} fields.
   */
  @Test
  void recordingMadeBy020Parses() throws Exception {
    var model = JfrParser.parse(resource("recordings/v0.2.0-nested-and-failed.jfr"));

    assertThat(model.scopes())
        .extracting(ScopeRecord::name)
        .containsExactly("legacy-outer", "legacy-inner", "legacy-failing");
    var outer = model.scopes().get(0);
    var inner = model.scopes().get(1);
    var failing = model.scopes().get(2);

    assertThat(outer.parent()).isNull();
    assertThat(outer.closeTime()).isNotNull();
    assertThat(outer.tasks()).hasSize(1);
    assertThat(outer.tasks().get(0).taskName()).isEqualTo("inner-runner");
    assertThat(outer.tasks().get(0).outcome()).isInstanceOf(TaskOutcome.Success.class);
    assertThat(outer.tasks().get(0).callSite()).isNull();

    assertThat(inner.parent()).isNotNull();
    assertThat(inner.parent().parentScopeId()).isEqualTo(outer.scopeId());
    assertThat(inner.parent().taskId()).isEqualTo(1L);
    assertThat(inner.tasks()).hasSize(1);
    assertThat(inner.tasks().get(0).taskName()).isEqualTo("ok");
    assertThat(inner.tasks().get(0).outcome()).isInstanceOf(TaskOutcome.Success.class);
    assertThat(inner.tasks().get(0).callSite()).isNull();

    assertThat(failing.parent()).isNull();
    assertThat(failing.tasks()).hasSize(1);
    assertThat(failing.tasks().get(0).taskName()).isEqualTo("boom");
    var failed = failing.tasks().get(0).outcome();
    assertThat(failed).isInstanceOf(TaskOutcome.Failed.class);
    assertThat(((TaskOutcome.Failed) failed).exceptionType())
        .isEqualTo(IllegalStateException.class.getName());
    assertThat(failing.tasks().get(0).callSite()).isNull();
  }

  /**
   * {@code recordings/v0.1.0-nested-failed-cancelled.jfr} was made by tag v0.1.0, built and run on
   * JDK 26 ({@code TracedScope} under a {@code Recording}): a nested pair of scopes, and a scope
   * whose failing task cancels its blocked sibling. 0.1.0 had no {@code callSite*} fields.
   */
  @Test
  void recordingMadeBy010Parses() throws Exception {
    var model = JfrParser.parse(resource("recordings/v0.1.0-nested-failed-cancelled.jfr"));

    assertThat(model.scopes())
        .extracting(ScopeRecord::name)
        .containsExactly("v010-outer", "v010-inner", "v010-failing");
    var outer = model.scopes().get(0);
    var inner = model.scopes().get(1);
    var failing = model.scopes().get(2);

    assertThat(model.scopes()).allSatisfy(s -> assertThat(s.closeTime()).isNotNull());
    assertThat(model.scopes().stream().flatMap(s -> s.tasks().stream()))
        .hasSize(4)
        .allSatisfy(t -> assertThat(t.callSite()).isNull());

    assertThat(outer.parent()).isNull();
    assertThat(outer.tasks()).extracting(t -> t.taskName()).containsExactly("inner-runner");
    assertThat(outer.tasks().get(0).outcome()).isInstanceOf(TaskOutcome.Success.class);

    assertThat(inner.parent()).isNotNull();
    assertThat(inner.parent().parentScopeId()).isEqualTo(outer.scopeId());
    assertThat(inner.parent().taskId()).isEqualTo(1L);
    assertThat(inner.tasks()).extracting(t -> t.taskName()).containsExactly("ok");
    assertThat(inner.tasks().get(0).outcome()).isInstanceOf(TaskOutcome.Success.class);

    assertThat(failing.parent()).isNull();
    assertThat(failing.tasks()).extracting(t -> t.taskName()).containsExactly("slow", "boom");
    assertThat(failing.tasks().get(0).outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    var failed = failing.tasks().get(1).outcome();
    assertThat(failed).isInstanceOf(TaskOutcome.Failed.class);
    assertThat(((TaskOutcome.Failed) failed).exceptionType())
        .isEqualTo(IllegalStateException.class.getName());
    assertThat(((TaskOutcome.Failed) failed).exceptionMessage()).isEqualTo("v0.1.0 failure");
  }

  // --- ScopeCancelled (#65) ---

  /** A {@code ScopeCancelled} that reaches the file before its {@code ScopeOpened} is kept. */
  @Test
  void cancelledBeforeOpenGivesTheScopeItsCancelTime() throws Exception {
    var rec =
        record(
            "cancel-first",
            order -> order.indexOf("ScopeCancelled:1:0") < order.indexOf("ScopeOpened:1:0"),
            step(LATE, () -> opened(1, "s")),
            step(LATE, () -> forked(1, "s", 1)),
            step(LATE, () -> forked(1, "s", 2)),
            step("w", () -> failed(1, "s", 1)),
            step("w", () -> scopeCancelled(1, "s")),
            step(LATE, () -> cancelled(1, "s", 2)),
            step(LATE, () -> closed(1, "s")));

    var scope = onlyScope(rec.model());
    assertThat(scope.cancelTime()).isNotNull();
    assertThat(scope.cancelTime()).isAfterOrEqualTo(scope.tasks().get(0).completionTime());
    assertThat(scope.cancelTime()).isBeforeOrEqualTo(scope.tasks().get(1).completionTime());
    assertNothingLeftOut(rec.model());
  }

  /**
   * Two {@code ScopeCancelled} for one scope (a hand-made file: a producer emits one): the earlier
   * one in time wins, whether it is first in the file (scope 2) or last (scope 1).
   */
  @Test
  void twoCancelledEventsForOneScopeGiveTheEarlier() throws Exception {
    var rec =
        record(
            "two-cancels",
            order(
                "ScopeCancelled:1:0",
                "ScopeCancelled:2:0",
                "ScopeOpened:1:0",
                "ScopeOpened:2:0",
                "ScopeCancelled:1:0",
                "ScopeCancelled:2:0",
                "ScopeClosed:1:0",
                "ScopeClosed:2:0"),
            step(LATE, () -> opened(1, "s")),
            step(LATE, () -> opened(2, "s")),
            step(LATE, () -> scopeCancelled(1, "s")),
            step("w1", () -> scopeCancelled(1, "s")),
            step("w2", () -> scopeCancelled(2, "s")),
            step(LATE, () -> scopeCancelled(2, "s")),
            step(LATE, () -> closed(1, "s")),
            step(LATE, () -> closed(2, "s")));

    var byId = new HashMap<Long, ScopeRecord>();
    rec.model().scopes().forEach(s -> byId.put(s.scopeId(), s));
    var one = cancelTimes(rec, 1);
    assertThat(one.get(1)).isBefore(one.get(0));
    assertThat(byId.get(1L).cancelTime()).isEqualTo(one.get(1));
    var two = cancelTimes(rec, 2);
    assertThat(two.get(0)).isBefore(two.get(1));
    assertThat(byId.get(2L).cancelTime()).isEqualTo(two.get(0));
    // #252: the cancel thread is that of the earlier event, not of the first in the file
    var oneThreads = cancelThreads(rec, 1);
    assertThat(oneThreads.get(1)).isNotEqualTo(oneThreads.get(0));
    assertThat(byId.get(1L).cancelThreadId()).isEqualTo(oneThreads.get(1));
    var twoThreads = cancelThreads(rec, 2);
    assertThat(twoThreads.get(0)).isNotEqualTo(twoThreads.get(1));
    assertThat(byId.get(2L).cancelThreadId()).isEqualTo(twoThreads.get(0));
  }

  /**
   * #252: the scope's cancel thread is the Java thread of its {@code ScopeCancelled}, here the
   * thread of the task that succeeded, not of the one that failed before it; the report names that
   * task, wherever the events are in the file.
   */
  @Test
  void theCancelThreadIsTheThreadOfTheScopeCancelledEvent() throws Exception {
    var rec =
        record(
            "cancel-thread",
            order -> order.indexOf("ScopeCancelled:1:0") < order.indexOf("ScopeOpened:1:0"),
            step(LATE, () -> opened(1, "any")),
            step(LATE, () -> forked(1, "any", 1)),
            step(LATE, () -> forked(1, "any", 2)),
            step(LATE, () -> forked(1, "any", 3)),
            step("w1", () -> failed(1, "any", 1)),
            step("w2", () -> succeeded(1, "any", 2)),
            step("w2", () -> scopeCancelled(1, "any")),
            step("w3", () -> cancelled(1, "any", 3)),
            step(LATE, () -> closed(1, "any")));

    var scope = onlyScope(rec.model());
    var failedTask = scope.tasks().get(0);
    var winner = scope.tasks().get(1);
    assertThat(scope.cancelThreadId()).isEqualTo(cancelThreads(rec, 1).get(0));
    assertThat(scope.cancelThreadId()).isEqualTo(winner.threadId());
    assertThat(scope.cancelThreadId()).isNotEqualTo(failedTask.threadId());
    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(2L);
    assertThat(ClassicReport.render(rec.model()))
        .contains("<span class=\"outcome-cancelled\">cancelled ← #2</span>")
        .doesNotContain("cancelled ← #1");
  }

  /**
   * #252: the cancelling task's completion is not in the file (here never committed, as when JFR
   * drops it): no task is named, nothing throws, and the missing-events count is the one the
   * missing completion gives on its own.
   */
  @Test
  void aMissingCompletionOfTheCancellingTaskNamesNone() throws Exception {
    var rec =
        record(
            "cancel-no-completion",
            order -> true,
            step(LATE, () -> opened(1, "s")),
            step(LATE, () -> forked(1, "s", 1)),
            step(LATE, () -> forked(1, "s", 2)),
            step("w1", () -> scopeCancelled(1, "s")),
            step("w2", () -> cancelled(1, "s", 2)),
            step(LATE, () -> closed(1, "s")));

    var scope = onlyScope(rec.model());
    assertThat(scope.cancelThreadId()).isNotNull();
    assertThat(scope.tasks().get(0).threadId()).isEqualTo(-1L);
    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(-1L);
    assertThat(rec.model().missingEvents()).isEqualTo(new MissingEvents(0, 0, 1, 0, 0, 0));
    assertThat(ClassicReport.render(rec.model()))
        .contains("<span class=\"outcome-cancelled\">cancelled</span>")
        .doesNotContain("cancelled ← #");
  }

  /** A {@code ScopeCancelled} whose scope has no {@code ScopeOpened} adds no scope. */
  @Test
  void cancelledWithoutOpenAddsNoScope() throws Exception {
    var rec =
        record(
            "cancel-no-open",
            order -> true,
            step("w", () -> scopeCancelled(1, "orphan")),
            step("w", () -> opened(2, "whole")),
            step("w", () -> closed(2, "whole")));

    assertThat(rec.model().scopes()).extracting(ScopeRecord::scopeId).containsExactly(2L);
    assertThat(rec.model().scopes().get(0).cancelTime()).isNull();
    assertThat(rec.model().missingEvents()).isEqualTo(new MissingEvents(0, 0, 0, 0, 1, 1));
  }

  // --- a task forked after its scope was cancelled (#248) ---

  /**
   * Task 2 is forked after the cancel and task 3 before it, neither with a completion. Whether the
   * file holds task 2's {@code TaskForked} before the {@code ScopeCancelled} or after it, the
   * counts are the same: task 3 is missing, task 2 is not.
   */
  @Test
  void forkAfterCancelIsToldApartWhicheverComesFirstInTheFile() throws Exception {
    var forkFirst =
        record(
            "fork-after-cancel-fork-first",
            order -> order.indexOf("TaskForked:1:2") < order.indexOf("ScopeCancelled:1:0"),
            step(LATE, () -> opened(1, "s")),
            step(LATE, () -> forked(1, "s", 1)),
            step(LATE, () -> forked(1, "s", 3)),
            // the cancel on the failing task's thread, as onComplete makes it (#260): on the
            // owner's it would be an onFork cancel; that thread outlives "w" so the file holds
            // task 2's TaskForked first
            step("c", () -> failed(1, "s", 1)),
            step("c", () -> scopeCancelled(1, "s")),
            step("w", () -> forked(1, "s", 2)),
            step("c", () -> {}),
            step(LATE, () -> closed(1, "s")));
    var cancelFirst =
        record(
            "fork-after-cancel-cancel-first",
            order -> order.indexOf("ScopeCancelled:1:0") < order.indexOf("TaskForked:1:2"),
            step(LATE, () -> opened(1, "s")),
            step(LATE, () -> forked(1, "s", 1)),
            step(LATE, () -> forked(1, "s", 3)),
            step("w", () -> failed(1, "s", 1)),
            step("w", () -> scopeCancelled(1, "s")),
            step(LATE, () -> forked(1, "s", 2)),
            step(LATE, () -> closed(1, "s")));

    for (var rec : List.of(forkFirst, cancelFirst)) {
      var scope = onlyScope(rec.model());
      var tasks = new HashMap<Long, TaskRecord>();
      scope.tasks().forEach(t -> tasks.put(t.taskId(), t));
      assertThat(tasks.get(2L).forkTime()).isAfterOrEqualTo(scope.cancelTime());
      assertThat(tasks.get(3L).forkTime()).isBefore(scope.cancelTime());
      assertThat(rec.model().missingEvents()).isEqualTo(new MissingEvents(0, 0, 1, 0, 0, 0));
      assertThat(JfrParser.incompleteTasks(rec.model())).isEqualTo(1);
    }
  }

  /**
   * Two levels, both named {@code same}: inner scope 2 runs in outer scope 1's task 1. The inner
   * scope's cancel excuses its own task forked after it (task 2), not outer task 2, forked later
   * still in a scope with no cancel of its own.
   */
  @Test
  void innerScopesCancelDoesNotExcuseTheOuterScope() throws Exception {
    var rec =
        record(
            "nested-inner-cancelled",
            order -> true,
            step(LATE, () -> opened(1, "same")),
            step(LATE, () -> forked(1, "same", 1)),
            step("t1", () -> opened(2, "same")),
            step("t1", () -> forked(2, "same", 1)),
            step("w", () -> failed(2, "same", 1)),
            step("w", () -> scopeCancelled(2, "same")),
            step("t1", () -> forked(2, "same", 2)),
            step(LATE, () -> forked(1, "same", 2)),
            step("t1", () -> closed(2, "same")),
            step("t1", () -> succeeded(1, "same", 1)),
            step(LATE, () -> closed(1, "same")));

    var byId = new HashMap<Long, ScopeRecord>();
    rec.model().scopes().forEach(s -> byId.put(s.scopeId(), s));
    assertThat(byId.get(2L).parent()).isNotNull();
    assertThat(byId.get(2L).parent().parentScopeId()).isEqualTo(1L);
    assertThat(byId.get(1L).cancelTime()).isNull();
    assertThat(byId.get(2L).cancelTime()).isNotNull();
    assertThat(byId.get(1L).tasks().get(1).forkTime()).isAfter(byId.get(2L).cancelTime());
    assertThat(rec.model().missingEvents()).isEqualTo(new MissingEvents(0, 0, 1, 0, 0, 0));
    assertThat(JfrParser.incompleteTasks(rec.model())).isEqualTo(1);
  }

  /**
   * Two levels, both named {@code same}: outer scope 1 is cancelled while inner scope 2 runs in its
   * task 1. The outer cancel excuses outer task 3, forked after it, not inner task 2, forked later
   * still in a scope with no cancel of its own.
   */
  @Test
  void outerScopesCancelDoesNotExcuseTheInnerScope() throws Exception {
    var rec =
        record(
            "nested-outer-cancelled",
            order -> true,
            step(LATE, () -> opened(1, "same")),
            step(LATE, () -> forked(1, "same", 1)),
            step(LATE, () -> forked(1, "same", 2)),
            step("t1", () -> opened(2, "same")),
            step("t1", () -> forked(2, "same", 1)),
            step("w", () -> failed(1, "same", 2)),
            step("w", () -> scopeCancelled(1, "same")),
            step(LATE, () -> forked(1, "same", 3)),
            step("t1", () -> forked(2, "same", 2)),
            step("w2", () -> succeeded(2, "same", 1)),
            step("t1", () -> closed(2, "same")),
            step("t1", () -> succeeded(1, "same", 1)),
            step(LATE, () -> closed(1, "same")));

    var byId = new HashMap<Long, ScopeRecord>();
    rec.model().scopes().forEach(s -> byId.put(s.scopeId(), s));
    assertThat(byId.get(2L).parent()).isNotNull();
    assertThat(byId.get(2L).parent().parentScopeId()).isEqualTo(1L);
    assertThat(byId.get(1L).cancelTime()).isNotNull();
    assertThat(byId.get(2L).cancelTime()).isNull();
    assertThat(byId.get(2L).tasks().get(1).forkTime()).isAfter(byId.get(1L).cancelTime());
    assertThat(rec.model().missingEvents()).isEqualTo(new MissingEvents(0, 0, 1, 0, 0, 0));
    assertThat(JfrParser.incompleteTasks(rec.model())).isEqualTo(1);
  }

  // --- harness ---

  private static final String LATE = "late";

  /**
   * JFR decides the file order, and about one recording in a hundred comes out differently from the
   * one a test sets up. The set-up is repeated until the order is the one the test is about; what
   * the parser then does with that order is asserted once.
   */
  private static final int ATTEMPTS = 20;

  private static Predicate<List<String>> startsWith(String... events) {
    return order ->
        order.size() >= events.length && order.subList(0, events.length).equals(List.of(events));
  }

  private static Predicate<List<String>> order(String... events) {
    return order -> order.equals(List.of(events));
  }

  private record Step(String thread, Runnable action) {}

  private record Recorded(TraceModel model, List<String> fileOrder, Path jfr) {}

  private static Step step(String thread, Runnable action) {
    return new Step(thread, action);
  }

  /**
   * Runs the steps one after the other in the given (time) order, each on the thread named in the
   * step. A thread exits right after its last step, which flushes its events to the recording; the
   * {@link #LATE} thread stays alive until every other step has run and exits last, so its events
   * reach the file after those of the threads that exited before it.
   */
  private Recorded record(String label, Predicate<List<String>> arranged, Step... steps)
      throws Exception {
    Recorded recorded = null;
    for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
      recorded = recordOnce(label + "-" + attempt, steps);
      if (arranged.test(recorded.fileOrder())) return recorded;
    }
    throw new AssertionError(
        "the JDK did not write the events in the file order this test needs in "
            + ATTEMPTS
            + " attempts; the last file order was "
            + recorded.fileOrder());
  }

  private Recorded recordOnce(String label, Step[] steps) throws Exception {
    var lastStep = new HashMap<String, Integer>();
    for (int i = 0; i < steps.length; i++) lastStep.put(steps[i].thread(), i);

    var threads = new HashMap<String, ExecutorService>();
    var jfr = tempDir.resolve(label + ".jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try {
        for (int i = 0; i < steps.length; i++) {
          var name = steps[i].thread();
          var executor =
              threads.computeIfAbsent(
                  name, n -> Executors.newSingleThreadExecutor(r -> new Thread(r, n)));
          executor.submit(steps[i].action()).get();
          if (!name.equals(LATE) && lastStep.get(name) == i) exit(executor);
        }
        var late = threads.get(LATE);
        if (late != null) exit(late);
      } finally {
        recording.stop();
        recording.dump(jfr);
        threads.values().forEach(ExecutorService::shutdownNow);
      }
    }
    return new Recorded(JfrParser.parse(jfr), fileOrder(jfr), jfr);
  }

  private static void exit(ExecutorService executor) throws InterruptedException {
    executor.shutdown();
    assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
  }

  private static List<String> fileOrder(Path jfr) throws IOException {
    var order = new ArrayList<String>();
    try (var file = new RecordingFile(jfr)) {
      while (file.hasMoreEvents()) {
        var event = file.readEvent();
        var type = event.getEventType().getName();
        if (!type.startsWith("com.ionutbanu.scopetracer.")) continue;
        order.add(
            type.substring(type.lastIndexOf('.') + 1)
                + ":"
                + event.getLong("scopeId")
                + ":"
                + event.getLong("taskId"));
      }
    }
    return order;
  }

  /** Nothing the model cannot show, whatever order the file holds the events in (#68). */
  private static void assertNothingLeftOut(TraceModel model) {
    var missing = model.missingEvents();
    assertThat(missing.scopesWithoutOpen()).isZero();
    assertThat(missing.eventsWithoutOpen()).isZero();
    assertThat(missing.completionsWithoutFork()).isZero();
    assertThat(missing).isEqualTo(MissingEvents.NONE);
  }

  private static ScopeRecord onlyScope(TraceModel model) {
    assertThat(model.scopes()).hasSize(1);
    return model.scopes().get(0);
  }

  private static Path resource(String name) throws URISyntaxException {
    return Path.of(JfrParserEventOrderTest.class.getClassLoader().getResource(name).toURI());
  }

  private static void opened(long scopeId, String name) {
    var e = new ScopeOpenedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = 0;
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

  private static void forked(long scopeId, String name, long taskId) {
    var e = new TaskForkedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.threadName = Thread.currentThread().getName();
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

  private static void failed(long scopeId, String name, long taskId) {
    var e = new TaskFailedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.threadName = Thread.currentThread().getName();
    e.exceptionType = "java.lang.IllegalStateException";
    e.exceptionMessage = "boom";
    e.exceptionStackTrace = "trace";
    e.commit();
  }

  /** The start time of every {@code ScopeCancelled} of {@code scopeId}, in file order. */
  private static List<java.time.Instant> cancelTimes(Recorded rec, long scopeId)
      throws IOException {
    var times = new ArrayList<java.time.Instant>();
    for (var e : RecordingFile.readAllEvents(rec.jfr())) {
      if (e.getEventType().getName().equals("com.ionutbanu.scopetracer.ScopeCancelled")
          && e.getLong("scopeId") == scopeId) {
        times.add(e.getStartTime());
      }
    }
    return times;
  }

  /** The Java thread id of every {@code ScopeCancelled} of {@code scopeId}, in file order. */
  private static List<Long> cancelThreads(Recorded rec, long scopeId) throws IOException {
    var threads = new ArrayList<Long>();
    for (var e : RecordingFile.readAllEvents(rec.jfr())) {
      if (e.getEventType().getName().equals("com.ionutbanu.scopetracer.ScopeCancelled")
          && e.getLong("scopeId") == scopeId) {
        threads.add(e.getThread().getJavaThreadId());
      }
    }
    return threads;
  }

  private static void scopeCancelled(long scopeId, String name) {
    var e = new ScopeCancelledEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = 0;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void cancelled(long scopeId, String name, long taskId) {
    var e = new TaskCancelledEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }
}
