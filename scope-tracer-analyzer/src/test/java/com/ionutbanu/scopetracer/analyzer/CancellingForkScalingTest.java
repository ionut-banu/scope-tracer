package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The work done to find the fork whose own {@code onFork} cancelled a scope is linear in the
 * scope's tasks (#378), also from scope to scope (#404), and so is that of the words of a run
 * (#440), counted as elements handed out by the scope's task list, not timed.
 */
class CancellingForkScalingTest {

  private static final int N = 10_000;
  private static final long BOUND = 50L * N;
  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final Instant CANCEL = T0.plusSeconds(1);

  /** A task list that counts every element it hands out, by {@code get} or by iteration. */
  private static final class Counted extends AbstractList<TaskRecord> {
    private final List<TaskRecord> tasks;
    final AtomicLong handedOut = new AtomicLong();

    Counted(List<TaskRecord> tasks) {
      this.tasks = tasks;
    }

    @Override
    public TaskRecord get(int index) {
      handedOut.incrementAndGet();
      return tasks.get(index);
    }

    @Override
    public int size() {
      return tasks.size();
    }
  }

  /**
   * A closed scope its joiner cancelled on the owner's thread, with {@code N} tasks that have no
   * completion, forked before the cancel; the latest exactly on its tick when {@code onTick}.
   */
  private static ScopeRecord shape(boolean onTick) {
    var tasks = new ArrayList<TaskRecord>(N);
    for (int i = 1; i <= N; i++) {
      var fork = onTick && i == N ? CANCEL : T0.plusNanos(i);
      tasks.add(new TaskRecord(i, "t" + i, "w" + i, 100 + i, fork, null, null));
    }
    return new ScopeRecord(
        1,
        "s",
        "main",
        1,
        T0,
        CANCEL.plusSeconds(1),
        new Counted(tasks),
        null,
        CANCEL,
        1L,
        "Joiner.allSuccessfulOrThrow",
        ScopeCancelledEvent.CAUSE_JOINER);
  }

  /** Runs {@code call} on a fresh scope and returns how many tasks its list handed out. */
  private static long handedOut(boolean onTick, Consumer<ScopeRecord> call) {
    var scope = shape(onTick);
    var counted = (Counted) scope.tasks();
    // the time limit is only a backstop against a hang; the assertion is on the count
    assertTimeoutPreemptively(Duration.ofSeconds(60), () -> call.accept(scope));
    return counted.handedOut.get();
  }

  private static long handedOutBy(boolean onTick, ToLongFunction<ScopeRecord> call, long expected) {
    return handedOut(onTick, s -> assertThat(call.applyAsLong(s)).isEqualTo(expected));
  }

  @ParameterizedTest(name = "latest fork on the cancel tick: {0}")
  @ValueSource(booleans = {false, true})
  void cancellingTaskIdIsLinear(boolean onTick) {
    long cancelling = onTick ? N - 1 : N;

    assertThat(handedOutBy(onTick, HtmlRenderer::cancellingTaskId, cancelling))
        .isLessThanOrEqualTo(BOUND);
  }

  @ParameterizedTest(name = "latest fork on the cancel tick: {0}")
  @ValueSource(booleans = {false, true})
  void neverStartedOnEveryTaskIsLinear(boolean onTick) {
    // the cancelling fork, and the fork on the tick when there is one
    long excused = onTick ? 2 : 1;
    ToLongFunction<ScopeRecord> count =
        s -> {
          long found = 0;
          for (var task : s.tasks()) {
            if (s.neverStarted(task)) found++;
          }
          return found;
        };

    assertThat(handedOutBy(onTick, count, excused)).isLessThanOrEqualTo(BOUND);
  }

  @ParameterizedTest(name = "latest fork on the cancel tick: {0}")
  @ValueSource(booleans = {false, true})
  void missingEventsIsLinear(boolean onTick) {
    long missing = onTick ? N - 2 : N - 1;
    ToLongFunction<ScopeRecord> count =
        s -> new TraceModel(List.of(s)).missingEvents().tasksWithoutCompletionInClosedScopes();

    assertThat(handedOutBy(onTick, count, missing)).isLessThanOrEqualTo(BOUND);
  }

  @ParameterizedTest(name = "latest fork on the cancel tick: {0}")
  @ValueSource(booleans = {false, true})
  void runStoryIsLinear(boolean onTick) {
    assertThat(
            handedOut(
                onTick,
                s -> {
                  var model = new TraceModel(List.of(s));
                  var run = Run.of(model).getFirst();
                  assertThat(RunStory.of(run, SlowCancel.Context.of(model))).isNotEmpty();
                }))
        .isLessThanOrEqualTo(BOUND);
  }

  @ParameterizedTest(name = "latest fork on the cancel tick: {0}")
  @ValueSource(booleans = {false, true})
  void kindSummaryIsLinear(boolean onTick) {
    assertThat(
            handedOut(
                onTick,
                s -> {
                  var model = new TraceModel(List.of(s));
                  assertThat(KindSummary.of(Run.of(model), SlowCancel.Context.of(model)))
                      .hasSize(1);
                }))
        .isLessThanOrEqualTo(BOUND);
  }

  /**
   * {@link #shape} with a scope in each task, which its one task's own fork cancelled too: a walk
   * goes from the parent to a child and back {@code N} times (#404).
   */
  private static TraceModel withChildren(ScopeRecord parent) {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(parent);
    for (int i = 1; i <= N; i++) {
      var open = T0.plusNanos(i);
      scopes.add(
          new ScopeRecord(
              1 + i,
              "child",
              "w" + i,
              100 + i,
              open,
              open.plusNanos(3),
              List.of(new TaskRecord(1, "x", "y", 5, open.plusNanos(1), null, null)),
              new ScopeRecord.ParentRef(1, "s", i),
              open.plusNanos(2),
              100L + i,
              "Joiner.allSuccessfulOrThrow",
              ScopeCancelledEvent.CAUSE_JOINER));
    }
    return new TraceModel(scopes);
  }

  @Test
  void kindSummaryIsLinearWhenTheScopesInsideWereCancelledToo() {
    assertThat(
            handedOut(
                false,
                s -> {
                  var model = withChildren(s);
                  var kind = KindSummary.of(Run.of(model), SlowCancel.Context.of(model)).getFirst();
                  // the last fork cancelled its scope, so the scope in it is in no node
                  assertThat(kind.shape().tasks().stream().flatMap(t -> t.children().stream()))
                      .hasSize(N - 1);
                }))
        .isLessThanOrEqualTo(BOUND);
  }

  @Test
  void theReportIsLinearWhenTheScopesInsideWereCancelledToo() {
    assertThat(handedOut(false, s -> assertThat(runView(withChildren(s))).contains("child")))
        .isLessThanOrEqualTo(5 * BOUND);
  }

  /**
   * A step finds its task, and a scope in a task its parent's verdict, without reading them all.
   */
  @Test
  void theWordsOfARunAreLinearInItsTasks() {
    var tasks = new ArrayList<TaskRecord>(N);
    for (int i = 1; i <= N; i++) {
      var fork = T0.plusNanos(i);
      var outcome = i == N ? new TaskOutcome.Success() : new TaskOutcome.Failed("E", "m", null);
      tasks.add(new TaskRecord(i, "t" + i, "w", 100 + i, fork, fork.plusNanos(5), outcome));
    }
    var counted = new Counted(tasks);
    var outer = List.of(new TaskRecord(1, "a", "w", 1, T0, CANCEL, new TaskOutcome.Success()));
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(scope(1, "root", outer, null, "Joiner.awaitAllSuccessfulOrThrow"));
    var in = new ScopeRecord.ParentRef(1, "root", 1);
    scopes.add(scope(2, "wide", counted, in, "Joiner.anySuccessfulOrThrow"));
    for (int i = 1; i <= N; i++) {
      var parent = new ScopeRecord.ParentRef(2, "wide", i);
      scopes.add(scope(2 + i, "in", List.of(), parent, "Joiner.awaitAllSuccessfulOrThrow"));
    }

    var html =
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> runView(new TraceModel(scopes)));

    assertThat(html).contains("t" + N);
    assertThat(counted.handedOut.get()).isLessThanOrEqualTo(5 * BOUND);
  }

  private static String runView(TraceModel model) {
    return RunPage.render(model, Run.of(model), SlowCancel.DEFAULT_THRESHOLD);
  }

  private static ScopeRecord scope(
      long id, String name, List<TaskRecord> tasks, ScopeRecord.ParentRef parent, String joiner) {
    return new ScopeRecord(
        id, name, "main", 1, T0, CANCEL.plusNanos(id), tasks, parent, null, null, joiner, null);
  }
}
