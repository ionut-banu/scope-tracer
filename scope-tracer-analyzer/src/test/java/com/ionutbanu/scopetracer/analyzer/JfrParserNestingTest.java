package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord.ParentRef;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import com.ionutbanu.scopetracer.core.events.TaskForkedEvent;
import com.ionutbanu.scopetracer.core.events.TaskSucceededEvent;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which task a scope is nested in (spec §3, "Nesting"), read from real recordings. Most tests
 * commit the core events from named threads in a chosen time order, as {@link
 * JfrParserEventOrderTest} does; every named thread is a distinct thread with its own JFR thread
 * id. The failed and cancelled parents come from a real {@link TracedScope} (spec §4, the oracle).
 */
class JfrParserNestingTest {

  @TempDir Path tempDir;

  @Test
  void taskThreadOpeningTwoScopesOneAfterTheOtherParentsBoth() throws Exception {
    var model =
        record(
            "two-children",
            step("owner", () -> opened(1, "outer")),
            step("owner", () -> forked(1, "outer", 1)),
            step("t1", () -> opened(2, "first")),
            step("t1", () -> forked(2, "first", 1)),
            step("w2", () -> succeeded(2, "first", 1)),
            step("t1", () -> closed(2, "first")),
            step("t1", () -> opened(3, "second")),
            step("t1", () -> forked(3, "second", 1)),
            step("w3", () -> succeeded(3, "second", 1)),
            step("t1", () -> closed(3, "second")),
            step("t1", () -> succeeded(1, "outer", 1)),
            step("owner", () -> closed(1, "outer")));

    var byId = byId(model);
    assertThat(byId.get(1L).parent()).isNull();
    assertThat(byId.get(2L).parent()).isEqualTo(new ParentRef(1, "outer", 1));
    assertThat(byId.get(3L).parent()).isEqualTo(new ParentRef(1, "outer", 1));
  }

  /**
   * A request-handler pool thread owns three scopes one after the other, the last never closed.
   * Each scope's task runs on its own thread, and the first one's task opens a child.
   */
  @Test
  void platformThreadOwningThreeScopesInTurnLeavesThemRootsAndNestsTheChild() throws Exception {
    var model =
        record(
            "pool-thread",
            step("pool", () -> opened(1, "request")),
            step("pool", () -> forked(1, "request", 1)),
            step("t1", () -> opened(4, "child")),
            step("t1", () -> forked(4, "child", 1)),
            step("w4", () -> succeeded(4, "child", 1)),
            step("t1", () -> closed(4, "child")),
            step("t1", () -> succeeded(1, "request", 1)),
            step("pool", () -> closed(1, "request")),
            step("pool", () -> opened(2, "request")),
            step("pool", () -> forked(2, "request", 1)),
            step("t2", () -> succeeded(2, "request", 1)),
            step("pool", () -> closed(2, "request")),
            step("pool", () -> opened(3, "request")),
            step("pool", () -> forked(3, "request", 1)),
            step("t3", () -> succeeded(3, "request", 1)));

    var byId = byId(model);
    assertThat(byId).containsOnlyKeys(1L, 2L, 3L, 4L);
    assertThat(byId.get(1L).parent()).isNull();
    assertThat(byId.get(2L).parent()).isNull();
    assertThat(byId.get(3L).parent()).isNull();
    assertThat(byId.get(3L).closeTime()).isNull();
    assertThat(byId.get(4L).parent()).isEqualTo(new ParentRef(1, "request", 1));
  }

  /**
   * A recording that does not name the opening task (made before #241, or a scope opened outside
   * any task) finds the task's thread only from its completion event; without one the child cannot
   * be placed and stays a root scope. {@link #aScopeNamingItsOpeningTaskIsNestedWithoutACompletion}
   * is the same recording with the opener named.
   */
  @Test
  void scopeOpenedInATaskWithoutCompletionIsARootScope() throws Exception {
    var model =
        record(
            "no-completion",
            step("owner", () -> opened(1, "outer")),
            step("owner", () -> forked(1, "outer", 1)),
            step("t1", () -> opened(2, "child")),
            step("t1", () -> forked(2, "child", 1)),
            step("w2", () -> succeeded(2, "child", 1)),
            step("t1", () -> closed(2, "child")),
            step("owner", () -> closed(1, "outer")));

    var byId = byId(model);
    assertThat(byId.get(2L).parent()).isNull();
    assertThat(byId.get(1L).parent()).isNull();
    assertThat(byId.get(1L).tasks()).hasSize(1);
    var task = byId.get(1L).tasks().get(0);
    assertThat(task.taskId()).isEqualTo(1L);
    assertThat(task.completionTime()).isNull();
    assertThat(task.outcome()).isNull();
    assertThat(task.threadId()).isEqualTo(-1L);
  }

  @Test
  void scopeWhoseParentScopeHasNoOpenedEventIsARootScope() throws Exception {
    var model =
        record(
            "parent-without-open",
            step("owner", () -> forked(1, "outer", 1)),
            step("t1", () -> opened(2, "child")),
            step("t1", () -> forked(2, "child", 1)),
            step("w2", () -> succeeded(2, "child", 1)),
            step("t1", () -> closed(2, "child")),
            step("t1", () -> succeeded(1, "outer", 1)),
            step("owner", () -> closed(1, "outer")));

    assertThat(model.scopes()).extracting(ScopeRecord::scopeId).containsExactly(2L);
    assertThat(model.scopes().get(0).parent()).isNull();
  }

  /**
   * Tasks of scopes 3 and a larger id both complete on one thread, after a scope opened and closed
   * on it, and both enclose it: the smallest {@code scopeId} wins, whichever completes first. The
   * larger id is 5, and also 17, which a default-capacity {@code HashMap} iterates before 3, so the
   * old {@code HashMap}-order answer would have been 17.
   */
  @Test
  void twoQualifyingTasksOnOneThreadGiveTheSmallestScopeId() throws Exception {
    for (long larger : new long[] {5, 17}) {
      for (boolean largerFirst : new boolean[] {true, false}) {
        long first = largerFirst ? larger : 3;
        long second = largerFirst ? 3 : larger;
        var model =
            record(
                "tie-" + larger + "-" + largerFirst,
                step("o-large", () -> opened(larger, "large")),
                step("o3", () -> opened(3, "three")),
                step("o-large", () -> forked(larger, "large", 1)),
                step("o3", () -> forked(3, "three", 1)),
                step("t", () -> opened(7, "inner")),
                step("t", () -> closed(7, "inner")),
                step("t", () -> succeeded(first, first == 3 ? "three" : "large", 1)),
                step("t", () -> succeeded(second, second == 3 ? "three" : "large", 1)),
                step("o3", () -> closed(3, "three")),
                step("o-large", () -> closed(larger, "large")));

        var byId = byId(model);
        assertThat(byId.get(7L).parent())
            .as("scopes 3 and %d, scope %d's task completing first", larger, first)
            .isEqualTo(new ParentRef(3, "three", 1));
      }
    }
  }

  /**
   * With the default {@code Joiner}, a task that fails cancels its sibling. Each opened, joined and
   * closed a child scope before that, and each child belongs to its own task, failed or cancelled.
   */
  @Test
  void childrenOfAFailedTaskAndOfItsCancelledSiblingBelongToTheirOwnTasks() throws Exception {
    var jfr = tempDir.resolve("failed-and-cancelled.jfr");
    var siblingChildClosed = new CountDownLatch(1);
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try (var outer =
          TracedScope.open(
              "fc-outer", cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
        outer.fork(
            "blocked",
            () -> {
              try (var child =
                  TracedScope.open(
                      "child-of-cancelled",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                child.fork(() -> "ok");
                child.join();
              }
              siblingChildClosed.countDown();
              new CountDownLatch(1).await();
              return "never";
            });
        outer.fork(
            "boom",
            () -> {
              siblingChildClosed.await();
              try (var child =
                  TracedScope.open(
                      "child-of-failed",
                      cfg -> cfg.withThreadFactory(Thread.ofPlatform().factory()))) {
                child.fork(() -> "ok");
                child.join();
              }
              throw new IllegalStateException("boom");
            });
        assertThatThrownBy(outer::join).isInstanceOf(ExecutionException.class);
      }
      recording.stop();
      recording.dump(jfr);
    }

    var model = JfrParser.parse(jfr);
    var byName = new HashMap<String, ScopeRecord>();
    model.scopes().forEach(s -> byName.put(s.name(), s));
    var outer = byName.get("fc-outer");
    var blocked = task(outer, "blocked");
    var boom = task(outer, "boom");
    assertThat(blocked.outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    assertThat(boom.outcome()).isInstanceOf(TaskOutcome.Failed.class);

    assertThat(outer.parent()).isNull();
    assertThat(byName.get("child-of-cancelled").parent())
        .isEqualTo(new ParentRef(outer.scopeId(), "fc-outer", blocked.taskId()));
    assertThat(byName.get("child-of-failed").parent())
        .isEqualTo(new ParentRef(outer.scopeId(), "fc-outer", boom.taskId()));
  }

  /**
   * A task with neither a completion event nor a fork event is still the parent when the child's
   * {@code ScopeOpened} names it (#241): the thread-id rule has nothing to match, the named opener
   * does.
   */
  @Test
  void aScopeNamingItsOpeningTaskIsNestedWithoutACompletion() throws Exception {
    var model =
        record(
            "named-opener",
            step("owner", () -> opened(1, "outer")),
            step("owner", () -> forked(1, "outer", 1)),
            step("owner", () -> forked(1, "outer", 2)),
            step("t1", () -> opened(2, "child", 1, 2)),
            step("t1", () -> forked(2, "child", 1)),
            step("w2", () -> succeeded(2, "child", 1)),
            step("t1", () -> closed(2, "child")),
            step("t1", () -> opened(3, "grandchild-of-unforked", 1, 9)),
            step("t1", () -> closed(3, "grandchild-of-unforked")));

    var byId = byId(model);
    assertThat(byId.get(1L).parent()).isNull();
    assertThat(byId.get(1L).tasks()).extracting(TaskRecord::completionTime).containsOnlyNulls();
    assertThat(byId.get(2L).parent()).isEqualTo(new ParentRef(1, "outer", 2));
    // names a task its parent has no record of: still placed under the parent scope
    assertThat(byId.get(3L).parent()).isEqualTo(new ParentRef(1, "outer", 9));
  }

  /** Two levels deep, every opener named, no task completing anywhere. */
  @Test
  void namedOpenersNestTwoLevelsDeep() throws Exception {
    var model =
        record(
            "two-levels",
            step("owner", () -> opened(1, "a")),
            step("owner", () -> forked(1, "a", 1)),
            step("t1", () -> opened(2, "b", 1, 1)),
            step("t1", () -> forked(2, "b", 1)),
            step("t2", () -> opened(3, "b", 2, 1)),
            step("t2", () -> forked(3, "b", 1)));

    var byId = byId(model);
    assertThat(byId.get(2L).parent()).isEqualTo(new ParentRef(1, "a", 1));
    assertThat(byId.get(3L).parent()).isEqualTo(new ParentRef(2, "b", 1));
  }

  /**
   * An opener naming a scope that has no {@code ScopeOpened} in the file (its event was dropped),
   * or the scope itself, is ignored; the thread-id rule decides, here nesting it under the
   * completed task as before.
   */
  @Test
  void anOpenerNamingAScopeNotInTheRecordingFallsBackToThreadNesting() throws Exception {
    var model =
        record(
            "opener-missing",
            step("owner", () -> opened(1, "outer")),
            step("owner", () -> forked(1, "outer", 1)),
            step("t1", () -> opened(2, "child", 77, 1)),
            step("t1", () -> closed(2, "child")),
            step("t1", () -> opened(3, "self", 3, 1)),
            step("t1", () -> closed(3, "self")),
            step("t1", () -> succeeded(1, "outer", 1)),
            step("owner", () -> closed(1, "outer")));

    var byId = byId(model);
    assertThat(byId.get(2L).parent()).isEqualTo(new ParentRef(1, "outer", 1));
    assertThat(byId.get(3L).parent()).isEqualTo(new ParentRef(1, "outer", 1));
  }

  /** A recording made before the fields existed parses and nests by thread id as it always did. */
  @Test
  void aRecordingWithoutTheOpenerFieldsNestsByThreadId() throws Exception {
    var model =
        record(
            "legacy",
            step("owner", () -> legacyOpened(1, "outer")),
            step("owner", () -> forked(1, "outer", 1)),
            step("t1", () -> legacyOpened(2, "child")),
            step("t1", () -> closed(2, "child")),
            step("t1", () -> legacyOpened(3, "orphan-of-running")),
            step("t1", () -> succeeded(1, "outer", 1)),
            step("owner", () -> closed(1, "outer")));

    var byId = byId(model);
    assertThat(byId.get(2L).parent()).isEqualTo(new ParentRef(1, "outer", 1));
    assertThat(byId.get(1L).parent()).isNull();
  }

  /**
   * End to end with the real producer: the recording is dumped while the task is still running, so
   * no completion event exists, and the scope it opened is still nested under it (#241).
   */
  @Test
  void tracedScopeOpenedInsideARunningTaskIsNestedUnderIt() throws Exception {
    var jfr = tempDir.resolve("running-task.jfr");
    var inside = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try (var outer = TracedScope.open("svc")) {
        outer.fork(
            "loop",
            () -> {
              try (var inner = TracedScope.open("req")) {
                inner.fork("work", () -> "x");
                inner.join();
              }
              inside.countDown();
              release.await();
              return "done";
            });
        assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
        recording.stop();
        recording.dump(jfr);
        release.countDown();
        outer.join();
      }
    }

    var model = JfrParser.parse(jfr);
    var byName = new HashMap<String, ScopeRecord>();
    model.scopes().forEach(s -> byName.put(s.name(), s));
    var loop = task(byName.get("svc"), "loop");
    assertThat(loop.completionTime()).isNull();
    assertThat(byName.get("svc").parent()).isNull();
    assertThat(byName.get("req").parent())
        .isEqualTo(new ParentRef(byName.get("svc").scopeId(), "svc", loop.taskId()));
  }

  /** Scopes naming each other as openers leave no root; the cycle is cut, every scope is placed. */
  @Test
  void openersNamingEachOtherInACycleAreCutAndLeaveARoot() throws Exception {
    var two =
        record(
            "cycle-2",
            step("a", () -> opened(1, "a", 2, 1)),
            step("b", () -> opened(2, "b", 1, 1)));
    var byTwo = byId(two);
    assertThat(byTwo.values().stream().filter(s -> s.parent() == null)).isNotEmpty();
    assertNoCycle(byTwo);

    var three =
        record(
            "cycle-3",
            step("a", () -> opened(1, "a", 3, 1)),
            step("b", () -> opened(2, "b", 1, 1)),
            step("c", () -> opened(3, "c", 2, 1)));
    var byThree = byId(three);
    assertThat(byThree).hasSize(3);
    assertThat(byThree.values().stream().filter(s -> s.parent() == null)).isNotEmpty();
    assertNoCycle(byThree);
  }

  private static void assertNoCycle(Map<Long, ScopeRecord> byId) {
    for (var scope : byId.values()) {
      var seen = new java.util.HashSet<Long>();
      var current = scope;
      while (current != null && current.parent() != null) {
        assertThat(seen.add(current.scopeId())).as("cycle through %d", current.scopeId()).isTrue();
        current = byId.get(current.parent().parentScopeId());
      }
    }
  }

  /** {@code 0} in both fields is "no opener": the thread-id rule nests the scope. */
  @Test
  void zeroInTheOpenerFieldsFallsBackToThreadNesting() throws Exception {
    var model =
        record(
            "zero-fields",
            step("owner", () -> opened(1, "outer")),
            step("owner", () -> forked(1, "outer", 1)),
            step("t1", () -> opened(2, "child", 0, 0)),
            step("t1", () -> closed(2, "child")),
            step("t1", () -> succeeded(1, "outer", 1)),
            step("owner", () -> closed(1, "outer")));

    assertThat(byId(model).get(2L).parent()).isEqualTo(new ParentRef(1, "outer", 1));
  }

  /** A named task the parent scope has no record of still nests under the parent scope. */
  @Test
  void aNamedTaskUnknownToTheParentScopeStillNestsUnderTheParentScope() throws Exception {
    var model =
        record(
            "unknown-task",
            step("owner", () -> opened(1, "outer")),
            step("owner", () -> forked(1, "outer", 1)),
            step("t9", () -> opened(2, "child", 1, 42)),
            step("t9", () -> closed(2, "child")));

    var byId = byId(model);
    assertThat(byId.get(1L).tasks()).extracting(TaskRecord::taskId).containsExactly(1L);
    assertThat(byId.get(2L).parent()).isEqualTo(new ParentRef(1, "outer", 42));
  }

  // --- harness ---

  /**
   * A {@code ScopeOpened} as written before #241: no {@code parentScopeId}/{@code parentTaskId}.
   */
  @Name("com.ionutbanu.scopetracer.ScopeOpened")
  @Category({"scope-tracer"})
  static final class LegacyScopeOpened extends Event {
    public long scopeId;
    public String scopeName;
    public long taskId;
    public String threadName;
  }

  private static void legacyOpened(long scopeId, String name) {
    var e = new LegacyScopeOpened();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = 0;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void opened(long scopeId, String name, long parentScopeId, long parentTaskId) {
    var e = new ScopeOpenedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = 0;
    e.threadName = Thread.currentThread().getName();
    e.parentScopeId = parentScopeId;
    e.parentTaskId = parentTaskId;
    e.commit();
  }

  private record Step(String thread, Runnable action) {}

  private static Step step(String thread, Runnable action) {
    return new Step(thread, action);
  }

  /**
   * Runs the steps one after the other, each on the thread named in it, under a recording of the
   * scope-tracer events, and parses the result. Every thread has ended before the recording stops.
   */
  private TraceModel record(String label, Step... steps) throws Exception {
    var jfr = tempDir.resolve(label + ".jfr");
    var threads = new LinkedHashMap<String, ExecutorService>();
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try {
        for (var step : steps) {
          threads
              .computeIfAbsent(
                  step.thread(), n -> Executors.newSingleThreadExecutor(r -> new Thread(r, n)))
              .submit(step.action())
              .get();
        }
        for (var executor : threads.values()) {
          executor.shutdown();
          assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
      } finally {
        threads.values().forEach(ExecutorService::shutdownNow);
        recording.stop();
        recording.dump(jfr);
      }
    }
    return JfrParser.parse(jfr);
  }

  private static Map<Long, ScopeRecord> byId(TraceModel model) {
    var byId = new HashMap<Long, ScopeRecord>();
    model.scopes().forEach(s -> byId.put(s.scopeId(), s));
    return byId;
  }

  private static TaskRecord task(ScopeRecord scope, String name) {
    return scope.tasks().stream()
        .filter(t -> name.equals(t.taskName()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no task " + name + " in " + scope.tasks()));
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
}
