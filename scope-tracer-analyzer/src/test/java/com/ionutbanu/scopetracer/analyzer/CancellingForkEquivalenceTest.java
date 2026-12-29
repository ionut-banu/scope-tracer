package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * {@link ScopeRecord#cancelledByItsOwnFork}, {@link ScopeRecord#neverStarted} and {@link
 * HtmlRenderer#cancellingTaskId} answer as the straightforward rescanning logic does (#378): on
 * random scopes, and when calls on several scopes are interleaved or concurrent.
 */
class CancellingForkEquivalenceTest {

  private static final long SEED = 378;
  private static final int CASES = 20_000;
  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final Instant CANCEL = T0.plusMillis(10);
  private static final long OWNER = 1;

  /** What the generator must have produced at least once. */
  private enum Seen {
    ON_TICK_COMPLETED,
    ON_TICK_INCOMPLETE,
    BEFORE_TICK_COMPLETED,
    BEFORE_TICK_INCOMPLETE,
    SEVERAL_ON_ONE_TICK,
    AFTER_CANCEL,
    NULL_FORK_TIME,
    IDS_OUT_OF_ORDER,
    REPEATED_ID,
    CANCEL_THREAD_NULL,
    CANCEL_THREAD_OWNER,
    CANCEL_THREAD_OTHER,
    OWNER_UNKNOWN,
    CAUSE_NULL,
    CAUSE_JOINER,
    CAUSE_OWNER_INTERRUPTED,
    CAUSE_CLOSE,
    CAUSE_TIMEOUT,
    CAUSE_UNKNOWN,
    NO_CLOSE_TIME,
    NO_CANCEL_TIME,
    NO_TASKS,
    // that the rule under test did fire, both ways
    CANCELLING_FORK_FOUND,
    EARLIER_FORK_TAKEN_OVER_ONE_ON_THE_TICK
  }

  @Test
  void randomScopesAnswerAsTheReferenceDoes() {
    var random = new Random(SEED);
    var seen = EnumSet.noneOf(Seen.class);
    for (int c = 0; c < CASES; c++) {
      var scope = randomScope(random, c, seen);
      assertAnswers(scope, "seed " + SEED + ", case " + c);
    }
    assertThat(seen).containsExactlyInAnyOrder(Seen.values());
  }

  @Test
  void interleavedCallsOnTwoScopesAreRight() {
    assertInterleaved(1, 2);
  }

  @Test
  void interleavedCallsOnTwoScopesSharingAScopeIdAreRight() {
    assertInterleaved(7, 7);
  }

  private static void assertInterleaved(long firstId, long secondId) {
    // the same task ids, with a different cancelling fork in each
    var first = cancelledOnOwner(firstId, 5);
    var second = cancelledOnOwner(secondId, 8);
    for (int round = 0; round < 3; round++) {
      for (int i = 0; i < 8; i++) {
        if (i < first.tasks().size()) assertAnswers(first, first.tasks().get(i), "first");
        assertAnswers(second, second.tasks().get(i), "second");
      }
      assertThat(HtmlRenderer.cancellingTaskId(first)).isEqualTo(5);
      assertThat(HtmlRenderer.cancellingTaskId(second)).isEqualTo(8);
    }
  }

  @Test
  void concurrentCallsAreRight() throws InterruptedException, ExecutionException {
    int threads = 8;
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < threads; i++) scopes.add(cancelledOnOwner(1, 3 + i));
    var start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(threads)) {
      var results = new ArrayList<Future<?>>();
      for (int t = 0; t < threads; t++) {
        int offset = t;
        results.add(
            executor.submit(
                () -> {
                  start.await();
                  for (int i = 0; i < 5_000; i++) {
                    var scope = scopes.get((offset + i) % scopes.size());
                    var task = scope.tasks().get(i % scope.tasks().size());
                    assertThat(scope.neverStarted(task))
                        .isEqualTo(task.taskId() == scope.tasks().size());
                  }
                  return null;
                }));
      }
      start.countDown();
      for (var result : results) result.get();
    }
  }

  @Test
  void askingDoesNotChangeTheRecord() {
    var asked = cancelledOnOwner(1, 4);
    var fresh = cancelledOnOwner(1, 4);
    int hash = asked.hashCode();
    var text = asked.toString();

    asked.tasks().forEach(asked::neverStarted);

    assertThat(asked).isEqualTo(fresh);
    assertThat(asked.hashCode()).isEqualTo(hash);
    assertThat(asked.toString()).isEqualTo(text);
  }

  /** Tasks 1 to {@code n} with no completion; task {@code n}'s own fork cancelled the scope. */
  private static ScopeRecord cancelledOnOwner(long scopeId, int n) {
    var tasks = new ArrayList<TaskRecord>();
    for (int i = 1; i <= n; i++) {
      tasks.add(new TaskRecord(i, "t" + i, "w" + i, 100 + i, T0.plusNanos(i), null, null));
    }
    return new ScopeRecord(
        scopeId,
        "s",
        "main",
        OWNER,
        T0,
        CANCEL.plusMillis(10),
        List.copyOf(tasks),
        null,
        CANCEL,
        OWNER,
        "Joiner.allSuccessfulOrThrow",
        ScopeCancelledEvent.CAUSE_JOINER);
  }

  private static void assertAnswers(ScopeRecord scope, String context) {
    // one call of cancellingTaskId first or last, so that neither order goes unchecked
    assertThat(HtmlRenderer.cancellingTaskId(scope))
        .as("cancellingTaskId, %s: %s", context, scope)
        .isEqualTo(Reference.cancellingTaskId(scope));
    for (var task : scope.tasks()) assertAnswers(scope, task, context);
  }

  private static void assertAnswers(ScopeRecord scope, TaskRecord task, String context) {
    assertThat(scope.cancelledByItsOwnFork(task))
        .as("cancelledByItsOwnFork(#%d), %s: %s", task.taskId(), context, scope)
        .isEqualTo(Reference.cancelledByItsOwnFork(scope, task));
    assertThat(scope.neverStarted(task))
        .as("neverStarted(#%d), %s: %s", task.taskId(), context, scope)
        .isEqualTo(Reference.neverStarted(scope, task));
  }

  private static ScopeRecord randomScope(Random random, int c, EnumSet<Seen> seen) {
    int size = random.nextInt(10) == 0 ? 0 : 1 + random.nextInt(7);
    var tasks = new ArrayList<TaskRecord>();
    boolean ordered = random.nextBoolean();
    for (int i = 0; i < size; i++) {
      long id = ordered ? i + 1 : 1 + random.nextInt(8);
      // ticks 8 and 9 are before the cancel, 10 is on it, 11 is after
      Instant fork = random.nextInt(10) == 0 ? null : T0.plusMillis(8 + random.nextInt(4));
      Instant completion = random.nextInt(3) == 0 ? T0.plusMillis(9 + random.nextInt(3)) : null;
      tasks.add(
          new TaskRecord(
              id,
              "t" + id,
              "w",
              2 + random.nextInt(3),
              fork,
              completion,
              completion == null ? null : new TaskOutcome.Success()));
    }
    var causes =
        new String[] {
          null,
          ScopeCancelledEvent.CAUSE_JOINER,
          ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED,
          ScopeCancelledEvent.CAUSE_CLOSE,
          ScopeCancelledEvent.CAUSE_TIMEOUT,
          "something-new"
        };
    // mostly the values under which the rule applies, so that it is often exercised
    var cause = random.nextBoolean() ? causes[1] : causes[random.nextInt(causes.length)];
    Long cancelThread =
        switch (random.nextInt(8)) {
          case 0 -> null;
          case 1 -> 2L;
          case 2 -> -1L;
          default -> OWNER;
        };
    long owner = random.nextInt(10) == 0 ? -1 : OWNER;
    Instant close = random.nextInt(10) == 0 ? null : CANCEL.plusMillis(10);
    Instant cancel = random.nextInt(10) == 0 ? null : CANCEL;
    var scope =
        new ScopeRecord(
            c,
            "s",
            "main",
            owner,
            T0,
            close,
            List.copyOf(tasks),
            null,
            cancel,
            cancelThread,
            null,
            cause);
    observe(scope, seen);
    return scope;
  }

  private static void observe(ScopeRecord scope, EnumSet<Seen> seen) {
    var tasks = scope.tasks();
    for (int i = 0; i < tasks.size(); i++) {
      var task = tasks.get(i);
      var fork = task.forkTime();
      boolean done = task.completionTime() != null;
      if (fork == null) {
        seen.add(Seen.NULL_FORK_TIME);
      } else if (fork.equals(CANCEL)) {
        seen.add(done ? Seen.ON_TICK_COMPLETED : Seen.ON_TICK_INCOMPLETE);
      } else if (fork.isBefore(CANCEL)) {
        seen.add(done ? Seen.BEFORE_TICK_COMPLETED : Seen.BEFORE_TICK_INCOMPLETE);
      } else {
        seen.add(Seen.AFTER_CANCEL);
      }
      for (int j = 0; j < i; j++) {
        var other = tasks.get(j);
        if (fork != null && Objects.equals(fork, other.forkTime())) {
          seen.add(Seen.SEVERAL_ON_ONE_TICK);
        }
        if (other.taskId() > task.taskId()) seen.add(Seen.IDS_OUT_OF_ORDER);
        if (other.taskId() == task.taskId()) seen.add(Seen.REPEATED_ID);
      }
      if (Reference.cancelledByItsOwnFork(scope, task)) {
        seen.add(Seen.CANCELLING_FORK_FOUND);
        if (tasks.stream()
            .anyMatch(t -> CANCEL.equals(t.forkTime()) && t.taskId() > task.taskId())) {
          seen.add(Seen.EARLIER_FORK_TAKEN_OVER_ONE_ON_THE_TICK);
        }
      }
    }
    if (tasks.isEmpty()) seen.add(Seen.NO_TASKS);
    var thread = scope.cancelThreadId();
    if (thread == null) {
      seen.add(Seen.CANCEL_THREAD_NULL);
    } else {
      seen.add(
          thread == scope.ownerThreadId() ? Seen.CANCEL_THREAD_OWNER : Seen.CANCEL_THREAD_OTHER);
    }
    if (scope.ownerThreadId() == -1) seen.add(Seen.OWNER_UNKNOWN);
    seen.add(
        switch (scope.cancelCause()) {
          case null -> Seen.CAUSE_NULL;
          case ScopeCancelledEvent.CAUSE_JOINER -> Seen.CAUSE_JOINER;
          case ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED -> Seen.CAUSE_OWNER_INTERRUPTED;
          case ScopeCancelledEvent.CAUSE_CLOSE -> Seen.CAUSE_CLOSE;
          case ScopeCancelledEvent.CAUSE_TIMEOUT -> Seen.CAUSE_TIMEOUT;
          default -> Seen.CAUSE_UNKNOWN;
        });
    if (scope.closeTime() == null) seen.add(Seen.NO_CLOSE_TIME);
    if (scope.cancelTime() == null) seen.add(Seen.NO_CANCEL_TIME);
  }

  /** The logic as it was before #378: it rescans the scope's tasks on every call. */
  private static final class Reference {

    static boolean neverStarted(ScopeRecord scope, TaskRecord task) {
      return scope.notStartedAfterCancel(task) || cancelledByItsOwnFork(scope, task);
    }

    static boolean cancelledByItsOwnFork(ScopeRecord scope, TaskRecord task) {
      var cancelTime = scope.cancelTime();
      var cancelThreadId = scope.cancelThreadId();
      if (scope.closeTime() == null
          || cancelTime == null
          || !CancelCause.isJoiner(scope.cancelCause())
          || cancelThreadId == null
          || scope.ownerThreadId() == -1
          || cancelThreadId.longValue() != scope.ownerThreadId()
          || task.completionTime() != null
          || task.forkTime() == null
          || task.forkTime().isAfter(cancelTime)) {
        return false;
      }
      var cancelling = cancellingFork(scope);
      return cancelling != null && cancelling.taskId() == task.taskId();
    }

    private static TaskRecord cancellingFork(ScopeRecord scope) {
      var cancelTime = scope.cancelTime();
      TaskRecord top = null;
      TaskRecord before = null;
      for (var t : scope.tasks()) {
        var fork = t.forkTime();
        if (fork == null || fork.isAfter(cancelTime)) {
          continue;
        }
        if (top == null || t.taskId() > top.taskId()) {
          top = t;
        }
        if (fork.isBefore(cancelTime) && (before == null || t.taskId() > before.taskId())) {
          before = t;
        }
      }
      if (top != null
          && top.forkTime().equals(cancelTime)
          && top.completionTime() == null
          && before != null
          && before.completionTime() == null) {
        return before;
      }
      return top;
    }

    static long cancellingTaskId(ScopeRecord scope) {
      var cancelTime = scope.cancelTime();
      var cancelThreadId = scope.cancelThreadId();
      if (cancelTime == null || cancelThreadId == null || cancelThreadId < 0) return -1L;
      if (!CancelCause.isJoiner(scope.cancelCause())) return -1L;
      if (cancelThreadId == scope.ownerThreadId()) {
        return scope.tasks().stream()
            .filter(t -> cancelledByItsOwnFork(scope, t))
            .mapToLong(TaskRecord::taskId)
            .findFirst()
            .orElse(-1L);
      }
      long found = -1L;
      int matches = 0;
      for (var task : scope.tasks()) {
        if (task.threadId() == cancelThreadId
            && task.completionTime() != null
            && !task.completionTime().isAfter(cancelTime)) {
          found = task.taskId();
          matches++;
        }
      }
      return matches == 1 ? found : -1L;
    }
  }
}
