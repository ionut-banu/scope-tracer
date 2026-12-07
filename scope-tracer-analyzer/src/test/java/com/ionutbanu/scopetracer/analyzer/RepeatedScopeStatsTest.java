package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.RepeatedScopeStats.Group;
import com.ionutbanu.scopetracer.analyzer.RepeatedScopeStats.Percentiles;
import com.ionutbanu.scopetracer.analyzer.RepeatedScopeStats.TaskRow;
import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The statistics behind the repeated-scopes section (#67), on hand-built models. */
class RepeatedScopeStatsTest {

  static final Instant T0 = Instant.parse("2024-01-01T10:00:00.000Z");
  static final long MS = 1_000_000L;
  static final CallSite LOAD = new CallSite("com.acme.Checkout", "load", 12);
  static final CallSite PAY = new CallSite("com.acme.Checkout", "pay", 20);

  // ── builders ───────────────────────────────────────────────────────────────

  /** A task forked at {@code forkMs} after T0, ending at {@code endMs} (null: no completion). */
  static TaskRecord task(
      long id, String name, CallSite site, int forkMs, Integer endMs, TaskOutcome outcome) {
    return new TaskRecord(
        id,
        name,
        "worker-" + id,
        100 + id,
        T0.plusMillis(forkMs),
        endMs == null ? null : T0.plusMillis(endMs),
        endMs == null ? null : outcome,
        site);
  }

  static TaskRecord ok(long id, String name, CallSite site, int forkMs, int endMs) {
    return task(id, name, site, forkMs, endMs, new TaskOutcome.Success());
  }

  static TaskOutcome failure() {
    return new TaskOutcome.Failed("java.lang.IllegalStateException", "x", null);
  }

  static ScopeRecord scope(long id, String name, int openMs, Integer closeMs, TaskRecord... tasks) {
    return child(id, name, openMs, closeMs, null, tasks);
  }

  static ScopeRecord child(
      long id,
      String name,
      int openMs,
      Integer closeMs,
      ScopeRecord.ParentRef parent,
      TaskRecord... tasks) {
    return new ScopeRecord(
        id,
        name,
        "main",
        1L,
        T0.plusMillis(openMs),
        closeMs == null ? null : T0.plusMillis(closeMs),
        List.of(tasks),
        parent,
        null);
  }

  static ScopeRecord cancelled(
      long id, String name, int openMs, int closeMs, int cancelMs, TaskRecord... tasks) {
    return new ScopeRecord(
        id,
        name,
        "main",
        1L,
        T0.plusMillis(openMs),
        T0.plusMillis(closeMs),
        List.of(tasks),
        null,
        T0.plusMillis(cancelMs));
  }

  /** {@code n} root scopes {@code name-1 .. name-n} of the given durations, each with one task. */
  static TraceModel durations(String name, int... durationsMs) {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < durationsMs.length; i++) {
      int open = i * 1000;
      scopes.add(
          scope(
              i + 1,
              name + "-" + (i + 1),
              open,
              open + durationsMs[i],
              ok(1, "t", LOAD, open, open + 1)));
    }
    return new TraceModel(scopes);
  }

  static Group only(TraceModel model) {
    var groups = RepeatedScopeStats.of(model);
    assertThat(groups).hasSize(1);
    return groups.get(0);
  }

  static TaskRow row(Group group, String label) {
    return group.tasks().stream().filter(r -> r.label().equals(label)).findFirst().orElseThrow();
  }

  // ── percentiles ────────────────────────────────────────────────────────────

  @Test
  void fiveDurationsGiveP50P95AndMaxButNoP99() {
    var group = only(durations("order-ORD", 10, 20, 30, 40, 50));

    assertThat(group.key()).isEqualTo("order-ORD");
    assertThat(group.instances()).isEqualTo(5);
    assertThat(group.duration()).isEqualTo(new Percentiles(5, 30 * MS, 50 * MS, null, 50 * MS));
  }

  @Test
  void fourDurationsGiveNoP95() {
    var group = only(durations("order-ORD", 10, 20, 30, 40));

    assertThat(group.duration()).isEqualTo(new Percentiles(4, 25 * MS, null, null, 40 * MS));
  }

  @Test
  void hundredDurationsGiveTheMeanMedianAndNearestRankP95AndP99() {
    var ms = new int[100];
    for (int i = 0; i < 100; i++) ms[i] = i + 1;

    var group = only(durations("req", ms));

    assertThat(group.duration())
        .isEqualTo(new Percentiles(100, 50_500_000L, 95 * MS, 99 * MS, 100 * MS));
  }

  @Test
  void ninetyNineDurationsGiveNoP99() {
    var ms = new int[99];
    for (int i = 0; i < 99; i++) ms[i] = i + 1;

    assertThat(only(durations("req", ms)).duration().p99()).isNull();
  }

  @Test
  void percentilesOfNoValuesAreAllNullAndOfOneValueAreThatValue() {
    assertThat(Percentiles.of(List.of())).isEqualTo(new Percentiles(0, null, null, null, null));
    assertThat(Percentiles.of(List.of(7L))).isEqualTo(new Percentiles(1, 7L, null, null, 7L));
  }

  /** The integer nearest rank gives the index the report's floating-point p95 gave before #67. */
  @Test
  void nearestRankEqualsThePreviousFloatingPointP95() {
    for (int n = 1; n <= 20_000; n++) {
      var values = new ArrayList<Long>(n);
      for (long v = 0; v < n; v++) values.add(v);
      int previous = Math.min((int) Math.ceil(n * 0.95) - 1, n - 1);
      assertThat(RepeatedScopeStats.nearestRank(values, 95)).as("n=%d", n).isEqualTo(previous);
    }
  }

  // ── scope keys and groups ──────────────────────────────────────────────────

  @Test
  void nonConsecutiveOccurrencesGroupAndASingleOneDoesNot() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "a-1", 0, 10, ok(1, "t", LOAD, 0, 5)),
                scope(2, "b-1", 20, 30, ok(1, "t", LOAD, 20, 25)),
                scope(3, "a-2", 40, 50, ok(1, "t", LOAD, 40, 45))));

    var group = only(model);

    assertThat(group.key()).isEqualTo("a");
    assertThat(group.instances()).isEqualTo(2);
  }

  @Test
  void theSameNameTwiceIsAGroup() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "checkout", 0, 10, ok(1, "t", LOAD, 0, 5)),
                scope(2, "checkout", 20, 30, ok(1, "t", LOAD, 20, 25))));

    assertThat(only(model).key()).isEqualTo("checkout");
  }

  @Test
  void aNonNumericSuffixIsItsOwnKey() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "req-abc", 0, 10, ok(1, "t", LOAD, 0, 5)),
                scope(2, "req-def", 20, 30, ok(1, "t", LOAD, 20, 25))));

    assertThat(RepeatedScopeStats.of(model)).isEmpty();
  }

  @Test
  void theCorrelatedSuffixRuleDoesNotLeakIn() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "order-processing-ORD-001", 0, 10, ok(1, "t", LOAD, 0, 5)),
                scope(2, "order-dispatch-ORD-001", 10, 20, ok(1, "t", LOAD, 10, 15)),
                scope(3, "order-processing-ORD-002", 20, 30, ok(1, "t", LOAD, 20, 25)),
                scope(4, "order-dispatch-ORD-002", 30, 40, ok(1, "t", LOAD, 30, 35))));

    assertThat(RepeatedScopeStats.of(model))
        .extracting(Group::key, Group::instances)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("order-dispatch-ORD", 2),
            org.assertj.core.groups.Tuple.tuple("order-processing-ORD", 2));
  }

  @Test
  void nestedScopesAreKeyedByTheirParentsKey() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= 3; i++) {
      int open = i * 1000;
      scopes.add(scope(i, "request-" + i, open, open + 100, ok(1, "h", LOAD, open, open + 90)));
      scopes.add(
          child(
              10 + i,
              "fetch",
              open + 1,
              open + 50,
              new ScopeRecord.ParentRef(i, "request-" + i, 1),
              ok(1, "f", PAY, open + 1, open + 40)));
    }
    scopes.add(scope(20, "batch-1", 9000, 9100, ok(1, "h", LOAD, 9000, 9090)));
    scopes.add(
        child(
            21,
            "fetch",
            9001,
            9050,
            new ScopeRecord.ParentRef(20, "batch-1", 1),
            ok(1, "f", PAY, 9001, 9040)));

    var groups = RepeatedScopeStats.of(new TraceModel(scopes));

    assertThat(groups)
        .extracting(Group::key, Group::instances)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("request", 3),
            org.assertj.core.groups.Tuple.tuple("request › fetch", 3));
  }

  @Test
  void twoNestedScopesUnderOneRootAreTwoInstances() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "batch-1", 0, 100, ok(1, "a", LOAD, 0, 90), ok(2, "b", PAY, 0, 90)),
                child(
                    2,
                    "fetch",
                    1,
                    50,
                    new ScopeRecord.ParentRef(1, "batch-1", 1),
                    ok(1, "f", LOAD, 1, 40)),
                child(
                    3,
                    "fetch",
                    2,
                    60,
                    new ScopeRecord.ParentRef(1, "batch-1", 2),
                    ok(1, "f", LOAD, 2, 40))));

    var group = only(model);

    assertThat(group.key()).isEqualTo("batch › fetch");
    assertThat(group.instances()).isEqualTo(2);
  }

  /** The parent is found by its id: the name in the ParentRef is never read. */
  @Test
  void theParentIsMatchedByIdNotByName() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "request", 0, 100, ok(1, "h", LOAD, 0, 90)),
                scope(2, "request", 200, 300, ok(1, "h", LOAD, 200, 290)),
                scope(3, "batch", 400, 500, ok(1, "h", LOAD, 400, 490)),
                child(
                    4,
                    "fetch",
                    1,
                    50,
                    new ScopeRecord.ParentRef(1, "request", 1),
                    ok(1, "f", PAY, 1, 40)),
                child(
                    5,
                    "fetch",
                    401,
                    450,
                    new ScopeRecord.ParentRef(3, "request", 1),
                    ok(1, "f", PAY, 401, 440))));

    var byId = new java.util.HashMap<Long, ScopeRecord>();
    model.scopes().forEach(s -> byId.put(s.scopeId(), s));

    assertThat(RepeatedScopeStats.scopeKey(model.scopes().get(4), byId)).isEqualTo("batch › fetch");
    assertThat(RepeatedScopeStats.of(model)).extracting(Group::key).containsExactly("request");
  }

  @Test
  void aParentNotInTheModelCountsAsNoParent() {
    var model =
        new TraceModel(
            List.of(
                child(
                    1,
                    "fetch-1",
                    0,
                    10,
                    new ScopeRecord.ParentRef(99, "gone", 1),
                    ok(1, "f", PAY, 0, 5)),
                scope(2, "fetch-2", 20, 30, ok(1, "f", PAY, 20, 25))));

    assertThat(only(model).key()).isEqualTo("fetch");
  }

  // ── task keys ──────────────────────────────────────────────────────────────

  @Test
  void aTaskIsMatchedByItsCallSiteWhateverItsName() {
    var names = new String[] {"load", "shard-1", null, "load", "x"};
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 5; i++) {
      int open = i * 1000;
      scopes.add(scope(i + 1, "checkout", open, open + 10, ok(1, names[i], LOAD, open, open + 5)));
    }

    var group = only(new TraceModel(scopes));

    assertThat(group.tasks()).hasSize(1);
    assertThat(group.tasks().get(0).runs()).isEqualTo(5);
    assertThat(group.tasks().get(0).label()).isEqualTo("load");
  }

  /** A row keyed by a call site carries it (#274); a row keyed by a name or by nothing has none. */
  @Test
  void aRowCarriesItsCallSiteOnlyWhenItsKeyIsOne() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 3; i++) {
      int open = i * 1000;
      scopes.add(
          scope(
              i + 1,
              "checkout",
              open,
              open + 10,
              ok(1, "load", LOAD, open, open + 5),
              ok(2, "named", null, open, open + 6),
              ok(3, null, null, open, open + 7)));
    }

    var group = only(new TraceModel(scopes));

    assertThat(group.tasks())
        .extracting(TaskRow::label, TaskRow::callSite)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("load", LOAD),
            org.assertj.core.groups.Tuple.tuple("named", null),
            org.assertj.core.groups.Tuple.tuple("(unnamed)", null));
  }

  @Test
  void withoutACallSiteATaskIsMatchedByNameAndWithNeitherIsUnnamed() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 3; i++) {
      int open = i * 1000;
      scopes.add(
          scope(
              i + 1,
              "checkout",
              open,
              open + 10,
              ok(1, "Pay#run:7", null, open, open + 5),
              ok(2, null, null, open, open + 6),
              ok(3, " ", null, open, open + 7)));
    }

    var group = only(new TraceModel(scopes));

    assertThat(group.tasks())
        .extracting(TaskRow::label, TaskRow::runs)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("Pay#run:7", 3),
            org.assertj.core.groups.Tuple.tuple("(unnamed)", 6));
  }

  @Test
  void aForkInALoopIsOneRowAndEachInstanceCountsOnceForItsShare() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 5; i++) {
      int open = i * 1000;
      scopes.add(
          scope(
              i + 1,
              "batch",
              open,
              open + 10,
              ok(1, "shard-1", LOAD, open, open + 5),
              ok(2, "shard-2", LOAD, open, open + 6),
              ok(3, "shard-3", LOAD, open, open + 7)));
    }

    var group = only(new TraceModel(scopes));

    assertThat(group.tasks()).hasSize(1);
    var row = group.tasks().get(0);
    assertThat(row.runs()).isEqualTo(15);
    assertThat(row.duration().n()).isEqualTo(15);
    assertThat(row.critical()).isEqualTo(5);
    assertThat(group.withCriticalPath()).isEqualTo(5);
    assertThat(row.label()).isEqualTo("shard-1");
  }

  @Test
  void theLabelFallsBackToTheCallSiteThenToUnnamed() {
    assertThat(RepeatedScopeStats.callSiteLabel(LOAD)).isEqualTo("Checkout#load:12");
    assertThat(RepeatedScopeStats.callSiteLabel(new CallSite("com.acme.Plain$Named", null, null)))
        .isEqualTo("Plain$Named");
    assertThat(RepeatedScopeStats.callSiteLabel(new CallSite("Top", "run", null)))
        .isEqualTo("Top#run");
    var model =
        new TraceModel(
            List.of(
                scope(1, "s", 0, 10, ok(1, null, LOAD, 0, 5)),
                scope(2, "s", 20, 30, ok(1, null, LOAD, 20, 25))));
    assertThat(only(model).tasks()).extracting(TaskRow::label).containsExactly("Checkout#load:12");
  }

  // ── task rows ──────────────────────────────────────────────────────────────

  @Test
  void taskPercentilesAreOverSucceededRunsOnly() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 10; i++) {
      int open = i * 1000;
      var load =
          i < 2
              ? task(1, "load", LOAD, open, open + 99, failure())
              : ok(1, "load", LOAD, open, open + 10 + i);
      scopes.add(scope(i + 1, "checkout", open, open + 100, load));
    }

    var row = only(new TraceModel(scopes)).tasks().get(0);

    assertThat(row.runs()).isEqualTo(10);
    assertThat(row.failed()).isEqualTo(2);
    assertThat(row.duration().n()).isEqualTo(8);
    assertThat(row.duration().max()).isEqualTo(19 * MS);
    assertThat(row.duration().p95()).isEqualTo(19 * MS);
  }

  @Test
  void aTaskWithNoSucceededRunHasNoPercentiles() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "s", 0, 10, task(1, "a", LOAD, 0, 5, new TaskOutcome.Cancelled())),
                scope(2, "s", 20, 30, task(1, "a", LOAD, 20, 25, failure()))));

    var row = only(model).tasks().get(0);

    assertThat(row.duration()).isEqualTo(new Percentiles(0, null, null, null, null));
    assertThat(row.cancelled()).isEqualTo(1);
    assertThat(row.failed()).isEqualTo(1);
  }

  // ── outcome rates ──────────────────────────────────────────────────────────

  private static ScopeRecord cancelledScope(
      long id, int openMs, Integer closeMs, int cancelMs, TaskRecord... tasks) {
    return new ScopeRecord(
        id,
        "s",
        "main",
        1L,
        T0.plusMillis(openMs),
        closeMs == null ? null : T0.plusMillis(closeMs),
        List.of(tasks),
        null,
        T0.plusMillis(cancelMs));
  }

  @Test
  void anUnclosedInstanceWhoseTasksAllSucceededIsIncomplete() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 6; i++) {
      int open = i * 1000;
      scopes.add(
          scope(i + 1, "s", open, i == 2 ? null : open + 10, ok(1, "a", LOAD, open, open + 5)));
    }

    var group = only(new TraceModel(scopes));

    assertThat(group.success()).isEqualTo(5);
    assertThat(group.incomplete()).isEqualTo(1);
  }

  @Test
  void anUnclosedInstanceWithAFailedTaskIsIncomplete() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "s", 0, null, task(1, "a", LOAD, 0, 5, failure())),
                scope(2, "s", 20, 30, ok(1, "a", LOAD, 20, 25))));

    var group = only(model);

    assertThat(group.failed()).isZero();
    assertThat(group.incomplete()).isEqualTo(1);
    assertThat(group.success()).isEqualTo(1);
  }

  @Test
  void aCancelledInstanceWhoseOnlyUnfinishedTaskNeverRanIsCancelled() {
    var model =
        new TraceModel(
            List.of(
                cancelledScope(
                    1, 0, 10, 4, ok(1, "a", LOAD, 0, 3), task(2, "b", PAY, 5, null, null)),
                scope(2, "s", 20, 30, ok(1, "a", LOAD, 20, 25))));

    var group = only(model);

    assertThat(group.cancelled()).isEqualTo(1);
    assertThat(group.incomplete()).isZero();
  }

  @Test
  void aCancelledInstanceWhoseUnfinishedTaskStartedBeforeTheCancelStaysIncomplete() {
    var model =
        new TraceModel(
            List.of(
                cancelledScope(1, 0, 10, 4, task(1, "a", LOAD, 0, null, null)),
                scope(2, "s", 20, 30, ok(1, "a", LOAD, 20, 25))));

    var group = only(model);

    assertThat(group.cancelled()).isZero();
    assertThat(group.incomplete()).isEqualTo(1);
  }

  @Test
  void outcomesAreTheReportsScopeOutcomeAndDurationsAreOverClosedInstances() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 10; i++) {
      int open = i * 1000;
      TaskRecord t =
          switch (i) {
            case 0, 1 -> task(1, "a", LOAD, open, open + 5, failure());
            case 2 -> task(1, "a", LOAD, open, open + 5, new TaskOutcome.Cancelled());
            case 3 -> task(1, "a", LOAD, open, null, null);
            default -> ok(1, "a", LOAD, open, open + 5);
          };
      scopes.add(scope(i + 1, "s", open, i == 3 ? null : open + 10 + i, t));
    }

    var group = only(new TraceModel(scopes));

    assertThat(group.instances()).isEqualTo(10);
    assertThat(group.failed()).isEqualTo(2);
    assertThat(group.cancelled()).isEqualTo(1);
    assertThat(group.success()).isEqualTo(6);
    assertThat(group.incomplete()).isEqualTo(1);
    assertThat(group.duration().n()).isEqualTo(9);
    assertThat(group.duration().max()).isEqualTo(19 * MS);
  }

  @Test
  void anySuccessfulShapedInstancesAreCancelledNotFailed() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 5; i++) {
      int open = i * 1000;
      scopes.add(
          cancelled(
              i + 1,
              "mirror",
              open,
              open + 20,
              open + 5,
              ok(1, "fast", LOAD, open, open + 5),
              task(2, "slow", PAY, open, open + 6, new TaskOutcome.Cancelled())));
    }

    var group = only(new TraceModel(scopes));

    assertThat(group.cancelled()).isEqualTo(5);
    assertThat(group.failed()).isZero();
    assertThat(group.withCriticalPath()).isZero();
  }

  // ── critical-path share ────────────────────────────────────────────────────

  /** Four instances where A ends last in three and B in one, and one with a failed task. */
  static TraceModel criticalModel() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 4; i++) {
      int open = i * 1000;
      int aEnd = i == 3 ? 5 : 9;
      int bEnd = i == 3 ? 9 : 5;
      scopes.add(
          scope(
              i + 1,
              "s",
              open,
              open + 10,
              ok(1, "A", LOAD, open, open + aEnd),
              ok(2, "B", PAY, open, open + bEnd)));
    }
    scopes.add(
        scope(
            5,
            "s",
            4000,
            4010,
            ok(1, "A", LOAD, 4000, 4009),
            task(2, "B", PAY, 4000, 4005, failure())));
    return new TraceModel(scopes);
  }

  @Test
  void theCriticalShareIsOverInstancesWithACriticalPath() {
    var group = only(criticalModel());

    assertThat(group.instances()).isEqualTo(5);
    assertThat(group.withCriticalPath()).isEqualTo(4);
    assertThat(row(group, "A").critical()).isEqualTo(3);
    assertThat(row(group, "B").critical()).isEqualTo(1);
  }

  @Test
  void anInstanceWithACancelTimeHasNoCriticalPathEvenWhenAllSucceeded() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "s", 0, 10, ok(1, "A", LOAD, 0, 9)),
                cancelled(2, "s", 100, 110, 105, ok(1, "A", LOAD, 100, 104))));

    var group = only(model);

    assertThat(group.withCriticalPath()).isEqualTo(1);
    assertThat(row(group, "A").critical()).isEqualTo(1);
  }

  // ── missing events ─────────────────────────────────────────────────────────

  @Test
  void missingEventsAreLeftOutOfPercentilesAndTheDenominator() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "s", 0, 10, ok(1, "A", LOAD, 0, 9)),
                // no closeTime: not in the percentiles, no critical path
                scope(2, "s", 100, null, ok(1, "A", LOAD, 100, 109)),
                // a task with no completion: unfinished, no critical path
                scope(
                    3,
                    "s",
                    200,
                    210,
                    ok(1, "A", LOAD, 200, 209),
                    task(2, "B", PAY, 200, null, null)),
                // B forked after the cancel and never ran: in no column
                cancelled(
                    4,
                    "s",
                    300,
                    310,
                    305,
                    ok(1, "A", LOAD, 300, 305),
                    task(2, "B", PAY, 306, null, null))));

    var group = only(model);

    assertThat(model.scopes().get(3).notStartedAfterCancel(model.scopes().get(3).tasks().get(1)))
        .isTrue();
    assertThat(group.duration().n()).isEqualTo(3);
    // only scope 1: 2 has no close, 3 an unfinished task, 4 a cancelTime
    assertThat(group.withCriticalPath()).isEqualTo(1);
    assertThat(row(group, "A").critical()).isEqualTo(1);
    var b = row(group, "B");
    assertThat(b.runs()).isEqualTo(1);
    assertThat(b.unfinished()).isEqualTo(1);
  }

  @Test
  void aGroupWithNoClosedInstanceHasCountsAndNoPercentiles() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "s", 0, null, task(1, "A", LOAD, 0, null, null)),
                scope(2, "s", 100, null, task(1, "A", LOAD, 100, null, null))));

    var group = only(model);

    assertThat(group.instances()).isEqualTo(2);
    assertThat(group.incomplete()).isEqualTo(2);
    assertThat(group.duration()).isEqualTo(new Percentiles(0, null, null, null, null));
    assertThat(group.tasks().get(0).unfinished()).isEqualTo(2);
  }

  // ── order and size ─────────────────────────────────────────────────────────

  @Test
  void groupsAreOrderedByCountThenKeyAndRowsByFirstAppearance() {
    var model =
        new TraceModel(
            List.of(
                scope(1, "zeta-1", 0, 10, ok(1, "late", PAY, 0, 9)),
                scope(2, "beta-1", 10, 20, ok(1, "x", LOAD, 10, 19)),
                scope(
                    3, "zeta-2", 20, 30, ok(1, "first", LOAD, 20, 21), ok(2, "late", PAY, 20, 29)),
                scope(4, "alpha-1", 30, 40, ok(1, "x", LOAD, 30, 39)),
                scope(5, "zeta-3", 40, 50, ok(1, "late", PAY, 40, 49)),
                scope(6, "alpha-2", 50, 60, ok(1, "x", LOAD, 50, 59)),
                scope(7, "beta-2", 60, 70, ok(1, "x", LOAD, 60, 69))));

    var groups = RepeatedScopeStats.of(model);

    assertThat(groups).extracting(Group::key).containsExactly("zeta", "alpha", "beta");
    // "late" first appeared in zeta-1, "first" in zeta-2; "first" is never critical: still shown
    assertThat(groups.get(0).tasks()).extracting(TaskRow::label).containsExactly("late", "first");
    assertThat(row(groups.get(0), "first").critical()).isZero();
  }

  @Test
  void theNumberOfRowsDoesNotGrowWithTheNumberOfInstances() {
    assertThat(rowsOf(10)).isEqualTo(rowsOf(10_000)).isEqualTo(3);
  }

  static TraceModel manyInstances(int n) {
    var scopes = new ArrayList<ScopeRecord>(n);
    for (int i = 0; i < n; i++) {
      int open = i * 100;
      scopes.add(
          scope(
              i + 1,
              "req-" + i,
              open,
              open + 50,
              ok(1, "a", LOAD, open, open + 10 + i % 7),
              ok(2, "b", PAY, open, open + 10 + i % 11),
              ok(3, "c", new CallSite("com.acme.C", "c", 3), open, open + 10 + i % 13)));
    }
    return new TraceModel(scopes);
  }

  private static int rowsOf(int n) {
    return only(manyInstances(n)).tasks().size();
  }
}
