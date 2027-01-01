package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.MS;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;

import com.ionutbanu.scopetracer.analyzer.KindSummary.ShapeScope;
import com.ionutbanu.scopetracer.analyzer.KindSummary.ShapeTask;
import com.ionutbanu.scopetracer.analyzer.KindSummary.Share;
import com.ionutbanu.scopetracer.analyzer.RunFacts.EndedBy;
import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Kinds of run and their merged shape. */
class KindSummaryTest {

  private static final String AWAIT_ALL = "Joiner.awaitAllSuccessfulOrThrow";
  private static final String ALL_UNTIL = "Joiner.allUntil";

  private static final String JOINER = ScopeCancelledEvent.CAUSE_JOINER;
  private static final String TIMEOUT = ScopeCancelledEvent.CAUSE_TIMEOUT;
  private static final String INTERRUPTED = ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED;
  private static final String CLOSE = ScopeCancelledEvent.CAUSE_CLOSE;

  // ── builders ───────────────────────────────────────────────────────────────

  private static CallSite site(int line) {
    return new CallSite("com.acme.Checkout", "run", line);
  }

  private static TaskRecord task(
      long id, String name, int line, int forkMs, Integer endMs, TaskOutcome outcome) {
    return RepeatedScopeStatsTest.task(
        id, name, line == 0 ? null : site(line), forkMs, endMs, outcome);
  }

  private static TaskRecord ok(long id, int line, int forkMs, int endMs) {
    return task(id, null, line, forkMs, endMs, new TaskOutcome.Success());
  }

  private static TaskRecord failed(long id, int line, int forkMs, int endMs) {
    return task(id, null, line, forkMs, endMs, RepeatedScopeStatsTest.failure());
  }

  private static TaskRecord cancelledTask(long id, int line, int forkMs, int endMs) {
    return task(id, null, line, forkMs, endMs, new TaskOutcome.Cancelled());
  }

  private static TaskRecord running(long id, int line, int forkMs) {
    return task(id, null, line, forkMs, null, null);
  }

  private static final class Scope {
    final long id;
    final String name;
    int openMs;
    Integer closeMs = 1000;
    Integer cancelMs;
    String cause;
    String joiner;
    ScopeRecord.ParentRef parent;

    Scope(long id, String name) {
      this.id = id;
      this.name = name;
    }

    Scope open(int openMs) {
      this.openMs = openMs;
      return this;
    }

    Scope close(Integer closeMs) {
      this.closeMs = closeMs;
      return this;
    }

    Scope joiner(String joiner) {
      this.joiner = joiner;
      return this;
    }

    Scope cancel(int cancelMs, String cause) {
      this.cancelMs = cancelMs;
      this.cause = cause;
      return this;
    }

    Scope under(long parentId, long taskId) {
      this.parent = new ScopeRecord.ParentRef(parentId, "p", taskId);
      return this;
    }

    ScopeRecord of(TaskRecord... tasks) {
      return new ScopeRecord(
          id,
          name,
          "main",
          1,
          T0.plusMillis(openMs),
          closeMs == null ? null : T0.plusMillis(closeMs),
          List.of(tasks),
          parent,
          cancelMs == null ? null : T0.plusMillis(cancelMs),
          null,
          joiner,
          cause);
    }
  }

  private static Scope s(long id, String name) {
    return new Scope(id, name);
  }

  private static List<KindSummary> kinds(ScopeRecord... scopes) {
    return kinds(new TraceModel(Arrays.asList(scopes)));
  }

  private static List<KindSummary> kinds(TraceModel model) {
    return KindSummary.of(Run.of(model), SlowCancel.Context.of(model));
  }

  private static KindSummary kind(ScopeRecord... scopes) {
    var kinds = kinds(scopes);
    assertThat(kinds).hasSize(1);
    return kinds.get(0);
  }

  /** The task row of {@code line} among the tasks of {@code scope}. */
  private static ShapeTask row(ShapeScope scope, int line) {
    var key = RepeatedScopeStats.taskKey(ok(1, line, 0, 1));
    return scope.tasks().stream().filter(t -> t.taskKey().equals(key)).findFirst().orElseThrow();
  }

  private static ShapeScope child(ShapeTask task, String key) {
    return task.children().stream().filter(c -> c.key().equals(key)).findFirst().orElseThrow();
  }

  private static List<Integer> lines(List<ShapeTask> tasks) {
    return tasks.stream().map(t -> t.callSite().line()).toList();
  }

  // ── kinds ──────────────────────────────────────────────────────────────────

  @Test
  void oneKindPerRootGroupKeyInOrderOfFirstAppearance() {
    var kinds =
        kinds(
            s(1, "ship-1").of(),
            s(2, "order-1").open(1).of(),
            s(3, "ship-2").open(2).of(),
            s(4, "ship-3").open(3).of());

    assertThat(kinds).extracting(KindSummary::key).containsExactly("ship", "order");
    assertThat(kinds.get(0).runs()).extracting(r -> r.root().scopeId()).containsExactly(1L, 3L, 4L);
    assertThat(kinds.get(0).shape().key()).isEqualTo("ship");
    assertThat(kinds.get(0).shape().instances()).isEqualTo(3);
  }

  @Test
  void unnamedRootsAndScopesHaveTheEmptyKey() {
    var kind =
        kind(
            s(1, null).of(ok(1, 1, 0, 5)),
            s(2, null).under(1, 1).of(),
            s(3, null).open(1).of(ok(1, 1, 1, 5)));

    assertThat(kind.key()).isEmpty();
    assertThat(kind.runs()).hasSize(2);
    assertThat(kind.shape().key()).isEmpty();
    assertThat(row(kind.shape(), 1).children()).extracting(ShapeScope::key).containsExactly("");
  }

  @Test
  void noRunsNoKinds() {
    assertThat(KindSummary.of(List.of(), new SlowCancel.Context(null, Duration.ZERO))).isEmpty();
  }

  @Test
  void verdictsAndEndedByAreOfTheRootInDeclarationOrder() {
    var kind =
        kind(
            s(1, "a-1").close(null).of(ok(1, 1, 0, 5)),
            // A failed nested scope does not count
            s(2, "a-2").open(1).joiner(AWAIT_ALL).of(failed(1, 1, 1, 5)),
            s(3, "a-3").open(2).of(ok(1, 1, 2, 5)),
            s(4, "a-4").open(3).of(ok(1, 1, 3, 5)),
            s(5, "inner").under(4, 1).open(3).joiner(AWAIT_ALL).of(failed(1, 2, 3, 4)));

    assertThat(kind.verdicts().entrySet())
        .extracting(e -> e.getKey(), e -> e.getValue())
        .containsExactly(
            tuple(RunVerdict.SUCCEEDED, 2),
            tuple(RunVerdict.FAILED, 1),
            tuple(RunVerdict.UNFINISHED, 1));
    assertThat(kind.endedBy().entrySet())
        .extracting(e -> e.getKey(), e -> e.getValue())
        .containsExactly(
            tuple(EndedBy.SETTER, 2), tuple(EndedBy.FAILURE, 1), tuple(EndedBy.UNFINISHED, 1));
  }

  @Test
  void durationLeavesOutRunsWhoseRootNeverClosed() {
    var kind =
        kind(
            s(1, "a-1").close(30).of(),
            s(2, "a-2").open(1).close(null).of(),
            // Closed, although a task has no completion: its duration counts
            s(3, "a-3").open(2).close(12).of(running(1, 1, 2)));

    assertThat(kind.verdicts()).containsEntry(RunVerdict.UNFINISHED, 2);
    assertThat(kind.duration().n()).isEqualTo(2);
    assertThat(kind.duration().p50()).isEqualTo(20 * MS);
    assertThat(kind.duration().max()).isEqualTo(30 * MS);
  }

  // ── setter shares ──────────────────────────────────────────────────────────

  @Test
  void sharesCountRunsWhoseRootHasASetterSortedByCountThenKey() {
    var kind =
        kind(
            s(1, "a-1").of(ok(1, 1, 0, 5), ok(2, 3, 0, 9)),
            s(2, "a-2").of(ok(1, 1, 0, 5), ok(2, 2, 0, 9)),
            s(3, "a-3").of(ok(1, 3, 0, 9)),
            s(4, "a-4").of(ok(1, 4, 0, 9)),
            s(5, "a-5").of(ok(1, 4, 0, 9)),
            s(6, "a-6").joiner(AWAIT_ALL).of(failed(1, 1, 0, 5)));

    assertThat(kind.setterShares())
        .extracting(sh -> sh.callSite().line(), Share::count, Share::of)
        .containsExactly(tuple(3, 2, 5), tuple(4, 2, 5), tuple(2, 1, 5));
    assertThat(kind.endedBy()).containsEntry(EndedBy.SETTER, 5);
  }

  @Test
  void deepestSharesCountTheEndOfTheSetterChainOverTheSameRuns() {
    var kind =
        kind(
            s(1, "a-1").of(ok(1, 1, 0, 9)),
            s(2, "in").under(1, 1).of(ok(1, 2, 0, 8)),
            s(3, "a-2").of(ok(1, 1, 0, 9)),
            s(4, "a-3").joiner(AWAIT_ALL).of(failed(1, 1, 0, 5)));

    assertThat(kind.setterShares())
        .extracting(sh -> sh.callSite().line(), Share::count, Share::of)
        .containsExactly(tuple(1, 2, 2));
    assertThat(kind.deepestSetterShares())
        .extracting(sh -> sh.callSite().line(), Share::count, Share::of)
        .containsExactly(tuple(1, 1, 2), tuple(2, 1, 2));
  }

  @Test
  void aKindWithoutASetterHasNoShares() {
    var kind = kind(s(1, "a").joiner(AWAIT_ALL).of(failed(1, 1, 0, 5)));

    assertThat(kind.setterShares()).isEmpty();
    assertThat(kind.deepestSetterShares()).isEmpty();
  }

  @Test
  void labelsAreTheFirstNameElseTheCallSiteElseUnnamed() {
    var success = new TaskOutcome.Success();
    var kind =
        kind(
            s(1, "a-1")
                .of(
                    task(1, " ", 1, 0, 5, success),
                    task(2, "named", 0, 0, 5, success),
                    task(3, null, 2, 0, 5, success),
                    task(4, null, 0, 0, 9, success)),
            s(2, "a-2").of(task(1, "late", 1, 0, 9, success)),
            s(3, "a-3").of(task(1, "later", 1, 0, 9, success)));

    assertThat(kind.shape().tasks())
        .extracting(ShapeTask::taskKey, ShapeTask::label, ShapeTask::callSite)
        .containsExactlyInAnyOrder(
            tuple("site:com.acme.Checkout#run:1", "late", site(1)),
            tuple("name:named", "named", null),
            tuple("site:com.acme.Checkout#run:2", "Checkout#run:2", site(2)),
            tuple("unnamed", "(unnamed)", null));
    // Shares: unnamed once, and line 1 twice, labelled from the setter tasks
    assertThat(kind.setterShares())
        .extracting(Share::taskKey, Share::label, Share::callSite)
        .containsExactly(
            tuple("site:com.acme.Checkout#run:1", "late", site(1)),
            tuple("unnamed", "(unnamed)", null));
  }

  @Test
  void aNameKeyedShareHasNoCallSite() {
    var kind = kind(s(1, "a").of(task(1, "n", 0, 0, 5, new TaskOutcome.Success())));

    assertThat(kind.setterShares()).containsExactly(new Share("name:n", "n", null, 1, 1));
  }

  // ── shape ──────────────────────────────────────────────────────────────────

  @Test
  void scopesMergeByThePathOfOpeningTaskAndGroupKey() {
    var kind =
        kind(
            s(1, "root-1").of(ok(1, 1, 0, 90), ok(2, 2, 0, 90)),
            s(2, "request-1").under(1, 1).of(),
            s(3, "request-2").under(1, 1).open(1).of(),
            s(4, "request-3").under(1, 2).of(),
            s(5, "other").under(1, 2).of(),
            s(6, "root-2").open(5).of(ok(1, 1, 5, 90)),
            s(7, "request-9").under(6, 1).open(6).of(ok(1, 3, 6, 7)),
            s(8, "leaf").under(7, 1).open(6).of());

    var first = row(kind.shape(), 1);
    assertThat(first.children()).extracting(ShapeScope::key).containsExactly("request");
    assertThat(child(first, "request").instances()).isEqualTo(3);
    var second = row(kind.shape(), 2);
    assertThat(second.children())
        .extracting(ShapeScope::key, ShapeScope::instances)
        .containsExactly(tuple("other", 1), tuple("request", 1));
    assertThat(row(child(first, "request"), 3).children())
        .extracting(ShapeScope::key)
        .containsExactly("leaf");
  }

  @Test
  void forksOnOneLineAreOneTaskCountingTasks() {
    var kind = kind(s(1, "a").of(ok(1, 1, 0, 5), ok(2, 1, 0, 5), ok(3, 1, 0, 5)));

    assertThat(kind.shape().tasks()).extracting(ShapeTask::runs).containsExactly(3);
  }

  @Test
  void aTaskThatNeverStartedIsCountedNowhere() {
    // Task 2 of line 1 and the only task of line 2 were forked after the cancel
    var kind =
        kind(
            s(1, "a").cancel(10, JOINER).of(ok(1, 1, 0, 5), running(2, 1, 20), running(3, 2, 30)),
            // Hand-built: a scope under a task that never ran is left out too
            s(2, "in").under(1, 2).open(31).of(ok(1, 3, 31, 32)));

    assertThat(lines(kind.shape().tasks())).containsExactly(1);
    var only = row(kind.shape(), 1);
    assertThat(only.runs()).isEqualTo(1);
    assertThat(only.setterEligible()).isZero();
    assertThat(only.children()).isEmpty();
  }

  @Test
  void scopeAndTaskMediansAndCounts() {
    var kind =
        kind(
            s(1, "a-1").close(10).of(ok(1, 1, 0, 2), failed(2, 2, 0, 3), cancelledTask(3, 3, 0, 4)),
            s(2, "a-2")
                .open(5)
                .close(35)
                .of(ok(1, 1, 5, 11), failed(2, 1, 5, 105), cancelledTask(3, 1, 5, 105)),
            s(3, "a-3")
                .open(6)
                .close(null)
                // Hand-built: a success with no completion time has no duration
                .of(
                    running(1, 1, 6),
                    new TaskRecord(
                        2, null, "w", 102, T0, null, new TaskOutcome.Success(), site(1))));

    var shape = kind.shape();
    assertThat(shape.instances()).isEqualTo(3);
    assertThat(shape.p50Nanos()).isEqualTo(20 * MS);
    var first = row(shape, 1);
    assertThat(first.runs()).isEqualTo(6);
    assertThat(first.p50Nanos()).isEqualTo(4 * MS);
    assertThat(first.cancelled()).isEqualTo(1);
    assertThat(row(shape, 2).p50Nanos()).isNull();
    assertThat(row(shape, 2).cancelled()).isZero();
  }

  @Test
  void failedCountsTasksAndInRunsCountsRuns() {
    var kind =
        kind(
            // Two failures, of which one is the root cause
            s(1, "a")
                .joiner(AWAIT_ALL)
                .of(failed(1, 1, 0, 50), failed(2, 1, 0, 60), ok(3, 2, 0, 5)),
            s(2, "in").under(1, 3).of(ok(1, 3, 0, 1)),
            s(3, "in").under(1, 3).of(ok(1, 3, 0, 1), ok(2, 3, 0, 1)),
            s(4, "a").of(ok(1, 1, 0, 5), cancelledTask(2, 1, 0, 6), running(3, 1, 0)),
            // Line 1 never started here
            s(5, "a").cancel(10, JOINER).of(ok(1, 2, 0, 5), running(2, 1, 20)));

    var shape = kind.shape();
    assertThat(shape.inRuns()).isEqualTo(3);
    var first = row(shape, 1);
    assertThat(first.runs()).isEqualTo(5);
    assertThat(first.inRuns()).isEqualTo(2);
    assertThat(first.failed()).isEqualTo(2);
    assertThat(first.rootCauses()).isEqualTo(1);
    var second = row(shape, 2);
    assertThat(second.inRuns()).isEqualTo(2);
    assertThat(second.failed()).isZero();
    var in = child(second, "in");
    assertThat(in.instances()).isEqualTo(2);
    assertThat(in.inRuns()).isEqualTo(1);
    assertThat(row(in, 3).runs()).isEqualTo(3);
    assertThat(row(in, 3).inRuns()).isEqualTo(1);
  }

  @Test
  void aScopeThatNeverClosedHasNoMedian() {
    assertThat(kind(s(1, "a").close(null).of()).shape().p50Nanos()).isNull();
  }

  @Test
  void joinerIsTheMostCommonThenFirstByName() {
    assertThat(joinerOf("b.B", "b.B", "a.A", null, null, null)).isEqualTo("b.B");
    assertThat(joinerOf("b.B", "a.A")).isEqualTo("a.A");
    assertThat(joinerOf("a.A", "b.B")).isEqualTo("a.A");
    assertThat(joinerOf(null, null)).isNull();
  }

  private static String joinerOf(String... joiners) {
    var scopes =
        IntStream.range(0, joiners.length)
            .mapToObj(i -> s(i + 1, "a").open(i).joiner(joiners[i]).of())
            .toArray(ScopeRecord[]::new);
    return kind(scopes).shape().joiner();
  }

  @Test
  void threwAndOwnerCancelledCountInstances() {
    var kind =
        kind(
            s(1, "a-1").joiner(AWAIT_ALL).of(failed(1, 1, 0, 5), failed(2, 1, 0, 6)),
            s(2, "a-2").joiner(ALL_UNTIL).of(failed(1, 1, 0, 5)),
            // join() may have thrown: not counted
            s(3, "a-3").joiner("com.acme.Mine").of(failed(1, 1, 0, 5)),
            s(4, "a-4").cancel(3, INTERRUPTED).of(),
            s(5, "a-5").cancel(3, CLOSE).of(),
            s(6, "a-6").cancel(3, TIMEOUT).of(),
            s(7, "a-7").cancel(3, JOINER).of());

    assertThat(kind.shape().threw()).isEqualTo(1);
    assertThat(kind.shape().ownerCancelled()).isEqualTo(2);
  }

  @Test
  void rootCauseSetterAndStuckAreToldByScopeAndTaskId() {
    // Every scope uses task ids 1 and 2
    var kind =
        kind(
            // Root cause: task 1 here, not task 1 of the child
            s(1, "a-1").joiner(AWAIT_ALL).of(failed(1, 1, 0, 50), ok(2, 2, 0, 5)),
            s(2, "in").under(1, 2).of(ok(1, 3, 0, 4)),
            // Setter: task 2 of the root, task 1 of the child
            s(3, "a-2").of(ok(1, 1, 0, 5), ok(2, 2, 0, 9)),
            s(4, "in").under(3, 2).of(ok(1, 3, 0, 8), ok(2, 4, 0, 2)),
            // Stuck: task 1 of the child only
            s(5, "a-3").cancel(10, JOINER).of(cancelledTask(1, 1, 0, 11), ok(2, 2, 0, 5)),
            s(6, "in").under(5, 2).cancel(10, JOINER).of(cancelledTask(1, 3, 0, 500)));

    var one = row(kind.shape(), 1);
    var two = row(kind.shape(), 2);
    var in = child(two, "in");
    assertThat(one.rootCauses()).isEqualTo(1);
    assertThat(row(in, 3).rootCauses()).isZero();
    assertThat(one.setterCount()).isZero();
    assertThat(one.setterEligible()).isEqualTo(1);
    assertThat(two.setterCount()).isEqualTo(1);
    assertThat(two.setterEligible()).isEqualTo(1);
    assertThat(row(in, 3).setterCount()).isEqualTo(2);
    assertThat(row(in, 3).setterEligible()).isEqualTo(2);
    assertThat(row(in, 4).setterCount()).isZero();
    assertThat(row(in, 4).setterEligible()).isEqualTo(1);
    assertThat(one.stuck()).isZero();
    assertThat(row(in, 3).stuck()).isEqualTo(1);
  }

  @Test
  void stuckUsesTheGivenThreshold() {
    var model =
        new TraceModel(List.of(s(1, "a").cancel(10, JOINER).of(cancelledTask(1, 1, 0, 40))));
    var runs = Run.of(model);
    var low = new SlowCancel.Context(null, Duration.ofMillis(20));
    var high = new SlowCancel.Context(null, Duration.ofMillis(30));

    assertThat(row(KindSummary.of(runs, low).get(0).shape(), 1).stuck()).isEqualTo(1);
    assertThat(row(KindSummary.of(runs, high).get(0).shape(), 1).stuck()).isZero();
  }

  @Test
  void tasksAreOrderedByMedianForkOffsetThenKey() {
    var kind =
        kind(
            // Line 1: offsets 1, 30, 30 (median 30). Line 2: 20. Lines 3 and 4: 40
            s(1, "a-1").of(ok(1, 1, 1, 50), ok(2, 4, 40, 50), ok(3, 3, 40, 50), ok(4, 2, 20, 50)),
            s(2, "a-2").open(100).of(ok(1, 1, 130, 150)),
            s(3, "a-3").open(200).of(ok(1, 1, 230, 250)));

    assertThat(lines(kind.shape().tasks())).containsExactly(2, 1, 3, 4);
  }

  @Test
  void childScopesAreOrderedByMedianOpenOffsetFromTheForkThenKey() {
    var kind =
        kind(
            s(1, "a-1").of(ok(1, 1, 100, 900)),
            // "late" opens 30 after the fork, "early" 20, "b" and "c" 40
            s(2, "c").under(1, 1).open(140).of(),
            s(3, "late").under(1, 1).open(130).of(),
            s(4, "b").under(1, 1).open(140).of(),
            s(5, "early").under(1, 1).open(120).of(),
            // "late" again, 30 and 30 after: its median stays above early's
            s(6, "a-2").of(ok(1, 1, 0, 900)),
            s(7, "late").under(6, 1).open(30).of());

    assertThat(row(kind.shape(), 1).children())
        .extracting(ShapeScope::key)
        .containsExactly("early", "late", "b", "c");
  }

  @Test
  void aScopeWhoseOpenerIsNotRecordedIsInNoNodeNorIsAnythingUnderIt() {
    var kind =
        kind(
            s(1, "a").of(ok(1, 1, 0, 9)),
            s(2, "lost").under(1, 7).of(ok(1, 2, 0, 5)),
            s(3, "below").under(2, 1).of(ok(1, 3, 0, 4)));

    assertThat(kind.runs()).hasSize(1);
    assertThat(kind.shape().instances()).isEqualTo(1);
    assertThat(row(kind.shape(), 1).children()).isEmpty();
  }

  @Test
  void tenThousandNestedScopes() throws Exception {
    int depth = 10_000;
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= depth; i++) {
      var scope = s(i, "deep-" + i);
      if (i > 1) scope.under(i - 1, 1);
      scopes.add(scope.of(ok(1, 1, 0, 5)));
    }

    var model = new TraceModel(scopes);
    // A stack too small for one frame per level: a recursive merge or build would overflow
    var result = new AtomicReference<ShapeScope>();
    var failure = new AtomicReference<Throwable>();
    var thread =
        new Thread(null, () -> result.set(kinds(model).get(0).shape()), "deep", 256 * 1024);
    thread.setUncaughtExceptionHandler((t, e) -> failure.set(e));
    thread.start();
    thread.join();
    assertThat(failure.get()).isNull();
    var shape = result.get();

    int levels = 0;
    while (shape != null) {
      levels++;
      var children = shape.tasks().get(0).children();
      shape = children.isEmpty() ? null : children.get(0);
    }
    assertThat(levels).isEqualTo(depth);
  }

  // ── recordings ─────────────────────────────────────────────────────────────

  private static List<KindSummary> fixture;
  private static List<String> source;

  @BeforeAll
  static void parseTheFixture() throws Exception {
    fixture = kinds(JfrParser.parse(resource("recordings/v0.8.0-findings.jfr")));
    source = Files.readAllLines(resource("recordings/v0.8.0-findings.java.txt"));
  }

  /** The line of the fixture's one fork call whose task is {@code body}. */
  private static int line(String body) {
    var call = "scope.fork(() -> " + body;
    var found =
        IntStream.range(0, source.size()).filter(i -> source.get(i).contains(call)).toArray();
    assertThat(found).as(call).hasSize(1);
    return found[0] + 1;
  }

  private static KindSummary fixtureKind(String key) {
    return fixture.stream().filter(k -> k.key().equals(key)).findFirst().orElseThrow();
  }

  private static ShapeTask fixtureTask(ShapeScope scope, String body) {
    int line = line(body);
    var found = scope.tasks().stream().filter(t -> t.callSite().line() == line).toList();
    assertThat(found).as(body).hasSize(1);
    return found.get(0);
  }

  private static void assertShares(List<Share> shares, int of, Object... bodyThenCount) {
    var expected = new ArrayList<Tuple>();
    for (int i = 0; i < bodyThenCount.length; i += 2) {
      expected.add(tuple(line((String) bodyThenCount[i]), bodyThenCount[i + 1], of));
    }
    assertThat(shares)
        .extracting(sh -> sh.callSite().line(), Share::count, Share::of)
        .containsExactlyElementsOf(expected);
  }

  @Test
  void fixtureHasFourKinds() {
    assertThat(fixture)
        .extracting(KindSummary::key, k -> k.runs().size())
        .containsExactly(
            tuple("order", 30), tuple("quote", 30), tuple("ship", 30), tuple("audit", 5));
  }

  @Test
  void fixtureOrders() {
    var order = fixtureKind("order");
    assertThat(order.verdicts())
        .containsExactly(entry(RunVerdict.SUCCEEDED, 24), entry(RunVerdict.FAILED, 6));
    assertThat(order.endedBy())
        .containsExactly(entry(EndedBy.SETTER, 24), entry(EndedBy.FAILURE, 6));
    assertShares(order.setterShares(), 24, "stock(", 16, "pay(", 8);
    assertShares(order.deepestSetterShares(), 24, "warehouseB(", 16, "auth(", 8);

    var shape = order.shape();
    assertThat(shape.tasks()).hasSize(3);
    var pay = fixtureTask(shape, "pay(");
    var stock = fixtureTask(shape, "stock(");
    assertThat(pay.children()).extracting(ShapeScope::key).containsExactly("payment");
    assertThat(stock.children()).extracting(ShapeScope::key).containsExactly("inventory");
    var payment = pay.children().get(0);
    var inventory = stock.children().get(0);
    assertThat(payment.tasks()).hasSize(2);
    assertThat(inventory.tasks()).hasSize(2);
    assertThat(List.of(shape, payment, inventory))
        .extracting(ShapeScope::instances)
        .containsExactly(30, 30, 30);
    assertThat(List.of(shape, payment, inventory))
        .extracting(ShapeScope::threw)
        .containsExactly(6, 6, 0);
    assertThat(inventory.ownerCancelled()).isEqualTo(6);
    assertThat(fixtureTask(payment, "fraud(").rootCauses()).isEqualTo(6);
    assertThat(fixtureTask(inventory, "warehouseB(").stuck()).isEqualTo(2);
    assertThat(fixtureTask(inventory, "warehouseB(").cancelled()).isEqualTo(4);
    assertThat(fixtureTask(inventory, "warehouseA(").cancelled()).isEqualTo(6);
  }

  @Test
  void fixtureFailuresAndRuns() {
    var shape = fixtureKind("order").shape();
    var payment = fixtureTask(shape, "pay(").children().get(0);
    assertThat(List.of(shape, payment)).extracting(ShapeScope::inRuns).containsExactly(30, 30);
    assertThat(fixtureTask(shape, "pay(").failed()).isEqualTo(6);
    assertThat(fixtureTask(shape, "pay(").rootCauses()).isZero();
    assertThat(fixtureTask(payment, "fraud(").failed()).isEqualTo(6);
    // It failed, but another answered
    var mirror = fixtureTask(fixtureKind("quote").shape(), "mirrorOne(");
    assertThat(mirror.failed()).isEqualTo(3);
    assertThat(mirror.rootCauses()).isZero();
    assertThat(mirror.inRuns()).isEqualTo(30);
  }

  @Test
  void fixtureQuotesShipsAndAudits() {
    var quote = fixtureKind("quote");
    assertShares(quote.setterShares(), 30, "mirrorOne(", 27, "mirrorTwo(", 3);
    assertThat(quote.endedBy()).containsExactly(entry(EndedBy.SETTER, 30));
    assertThat(fixtureTask(quote.shape(), "mirrorThree(").cancelled()).isEqualTo(30);

    var ship = fixtureKind("ship");
    assertThat(ship.verdicts())
        .containsExactly(entry(RunVerdict.SUCCEEDED, 27), entry(RunVerdict.TIMED_OUT, 3));
    assertThat(ship.endedBy())
        .containsExactly(entry(EndedBy.SETTER, 27), entry(EndedBy.DEADLINE, 3));

    var audit = fixtureKind("audit");
    assertThat(audit.verdicts()).containsExactly(entry(RunVerdict.FAILED_WITHOUT_THROWING, 5));
    assertThat(audit.setterShares()).isEmpty();
    assertThat(audit.deepestSetterShares()).isEmpty();
    assertThat(fixtureTask(audit.shape(), "badRow(").rootCauses()).isEqualTo(5);
  }

  @Test
  void everyRecordingSummarises() throws Exception {
    List<Path> recordings;
    try (var files = Files.list(resource("recordings"))) {
      recordings = files.filter(f -> f.toString().endsWith(".jfr")).sorted().toList();
    }
    assertThat(recordings).hasSizeGreaterThanOrEqualTo(8);
    for (var recording : recordings) {
      var kinds = kinds(JfrParser.parse(recording));
      assertThat(kinds).as(recording.toString()).isNotEmpty();
      var name = recording.getFileName().toString();
      if (name.startsWith("v0.1.0") || name.startsWith("v0.2.0")) {
        var scopes = new ArrayList<ShapeScope>();
        kinds.forEach(k -> scopes.add(k.shape()));
        for (int i = 0; i < scopes.size(); i++) {
          var scope = scopes.get(i);
          assertThat(scope.joiner()).isNull();
          for (var task : scope.tasks()) {
            assertThat(task.callSite()).isNull();
            scopes.addAll(task.children());
          }
        }
      }
    }
  }

  @Test
  void anEmptyAnySuccessfulScopeThatItsParentRethrewCountsAsThrown() {
    var kind =
        kind(
            s(1, "a").joiner("Joiner.awaitAllSuccessfulOrThrow").of(failed(1, 1, 0, 30)),
            s(2, "in").under(1, 1).joiner("Joiner.anySuccessfulOrThrow").close(25).of());

    assertThat(kind.verdicts()).containsEntry(RunVerdict.FAILED, 1);
    assertThat(kind.endedBy()).containsEntry(RunFacts.EndedBy.FAILURE, 1);
    var parent = kind.shape().tasks().get(0);
    assertThat(kind.shape().threw()).isEqualTo(1);
    assertThat(parent.rootCauses()).isZero();
    assertThat(child(parent, "in").threw()).isEqualTo(1);
  }

  @Test
  void anEmptyAnySuccessfulScopeThatItsParentCaughtStillCountsAsThrown() {
    var kind =
        kind(
            s(1, "a").of(ok(1, 1, 0, 30)),
            s(2, "in").under(1, 1).joiner("Joiner.anySuccessfulOrThrow").close(25).of());

    assertThat(kind.verdicts()).containsEntry(RunVerdict.SUCCEEDED, 1);
    assertThat(kind.shape().threw()).isZero();
    assertThat(child(kind.shape().tasks().get(0), "in").threw()).isEqualTo(1);
  }

  @Test
  void aShapeScopeCountsTheTasksThatOpenedItNotItsScopes() {
    var shape =
        kinds(
                s(1, "root").of(ok(1, 1, 0, 9), ok(2, 1, 0, 9)),
                s(2, "in").under(1, 1).of(),
                s(3, "in").under(1, 1).of(),
                // No opener on record: counts for no task
                s(4, "in").under(1, -1).of(),
                s(5, "root").of(ok(1, 1, 0, 9)),
                s(6, "in").under(5, 1).of())
            .get(0)
            .shape();

    assertThat(shape.openers()).isZero();
    var in = shape.tasks().get(0).children().get(0);
    assertThat(in.instances()).isEqualTo(3);
    assertThat(in.openers()).isEqualTo(2);
  }
}
