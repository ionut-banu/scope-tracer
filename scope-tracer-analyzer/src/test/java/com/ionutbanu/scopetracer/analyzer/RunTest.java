package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Splitting a model into runs: a root scope and every scope under it. */
class RunTest {

  // ── builders ───────────────────────────────────────────────────────────────

  private static TaskRecord task(long id) {
    return RepeatedScopeStatsTest.ok(id, "t" + id, null, 1, 2);
  }

  private static ScopeRecord root(long id, TaskRecord... tasks) {
    return RepeatedScopeStatsTest.scope(id, "s" + id, 0, 100, tasks);
  }

  private static ScopeRecord child(
      long id, long parentId, long taskId, int openMs, TaskRecord... tasks) {
    return RepeatedScopeStatsTest.child(
        id, "s" + id, openMs, openMs + 1, ref(parentId, taskId), tasks);
  }

  private static ScopeRecord.ParentRef ref(long parentId, long taskId) {
    return new ScopeRecord.ParentRef(parentId, "s" + parentId, taskId);
  }

  private static List<Run> runs(ScopeRecord... scopes) {
    return Run.of(new TraceModel(List.of(scopes)));
  }

  private static Run onlyRun(ScopeRecord... scopes) {
    var runs = runs(scopes);
    assertThat(runs).hasSize(1);
    return runs.get(0);
  }

  private static List<Long> ids(List<ScopeRecord> scopes) {
    return scopes.stream().map(ScopeRecord::scopeId).toList();
  }

  // ── roots and order ────────────────────────────────────────────────────────

  @Test
  void rootsAreScopesWithoutAKnownParent() {
    var runs =
        runs(root(3, task(1)), child(4, 3, 1, 1), root(1, task(1)), child(5, 1, 1, 2), root(2));

    assertThat(runs).extracting(r -> r.root().scopeId()).containsExactly(3L, 1L, 2L);
    assertThat(ids(runs.get(0).scopes())).containsExactly(3L, 4L);
    assertThat(ids(runs.get(1).scopes())).containsExactly(1L, 5L);
    assertThat(ids(runs.get(2).scopes())).containsExactly(2L);
  }

  @Test
  void aScopeWhoseParentIsNotInTheModelIsARoot() {
    var orphan = child(2, 99, 1, 1, task(1));
    var below = child(3, 2, 1, 2);
    var runs = runs(root(1), orphan, below);

    assertThat(runs).hasSize(2);
    var run = runs.get(1);
    assertThat(run.root()).isSameAs(orphan);
    assertThat(ids(run.scopes())).containsExactly(2L, 3L);
    assertThat(run.parentScope(orphan)).isEmpty();
    assertThat(run.parentTask(orphan)).isEmpty();
    assertThat(run.depth(orphan)).isZero();
    assertThat(run.depth(below)).isEqualTo(1);
  }

  @Test
  void anEmptyModelHasNoRuns() {
    assertThat(runs()).isEmpty();
  }

  @Test
  void scopesAreDepthFirstInOpenOrder() {
    var run =
        onlyRun(
            root(1, task(1)),
            child(3, 1, 1, 5), // B
            child(2, 1, 1, 1, task(1)), // A
            child(4, 2, 1, 7)); // C, under A

    assertThat(ids(run.scopes())).containsExactly(1L, 2L, 4L, 3L);
  }

  @Test
  void equalOpenTimesKeepModelOrder() {
    var run = onlyRun(root(1, task(1)), child(3, 1, 1, 1), child(2, 1, 1, 1));

    assertThat(ids(run.scopes())).containsExactly(1L, 3L, 2L);
  }

  @Test
  void taskOrderBeatsOpenTime() {
    var run = onlyRun(root(1, task(1), task(2)), child(2, 1, 2, 1), child(3, 1, 1, 5));

    assertThat(ids(run.scopes())).containsExactly(1L, 3L, 2L);
  }

  @Test
  void aChildListedBeforeItsParentGivesTheSameScopes() {
    var root = root(1, task(1));
    var a = child(2, 1, 1, 1, task(1));
    var c = child(3, 2, 1, 2);

    assertThat(ids(onlyRun(c, a, root).scopes())).containsExactly(1L, 2L, 3L);
    assertThat(onlyRun(c, a, root).scopes()).isEqualTo(onlyRun(root, a, c).scopes());
  }

  // ── lookups ────────────────────────────────────────────────────────────────

  @Test
  void childrenAndParentsAreFoundByParentRef() {
    var t1 = task(1);
    var t2 = task(2);
    var root = root(1, t1, t2);
    var late = child(2, 1, 1, 5, task(1));
    var early = child(3, 1, 1, 1);
    var grandchild = child(4, 2, 1, 6);
    var run = onlyRun(root, late, early, grandchild);

    assertThat(ids(run.children(root, t1))).containsExactly(3L, 2L);
    assertThat(run.children(root, t2)).isEmpty();
    assertThat(run.parentScope(late)).containsSame(root);
    assertThat(run.parentTask(late)).containsSame(t1);
    assertThat(run.parentScope(grandchild)).containsSame(late);
    assertThat(run.parentScope(root)).isEmpty();
    assertThat(run.parentTask(root)).isEmpty();
  }

  @Test
  void taskIdsArePerScope() {
    var rootTask = task(1);
    var childTask = task(1);
    var root = root(1, rootTask);
    var a = child(2, 1, 1, 1, childTask);
    var b = child(3, 2, 1, 2);
    var run = onlyRun(root, a, b);

    assertThat(ids(run.children(root, rootTask))).containsExactly(2L);
    assertThat(ids(run.children(a, childTask))).containsExactly(3L);
    assertThat(run.parentTask(b)).containsSame(childTask);
  }

  @Test
  void aRunDoesNotAnswerForAnotherRunsScope() {
    var t = task(1);
    var other = root(3, t);
    var runs = runs(root(1), other, child(4, 3, 1, 1));

    assertThat(runs.get(0).children(other, t)).isEmpty();
  }

  @Test
  void depthCountsFromTheRoot() {
    var root = root(1, task(1));
    var a = child(2, 1, 1, 1, task(1));
    var b = child(3, 2, 1, 2);
    var run = onlyRun(root, a, b);

    assertThat(run.depth(root)).isZero();
    assertThat(run.depth(a)).isEqualTo(1);
    assertThat(run.depth(b)).isEqualTo(2);
  }

  @Test
  void sameAndNullNamesAreKeptApartByScopeId() {
    var t = task(1);
    var root = RepeatedScopeStatsTest.scope(1, "same", 0, 100, t);
    var a = RepeatedScopeStatsTest.child(2, "same", 1, 2, ref(1, 1), t);
    var b = RepeatedScopeStatsTest.child(3, "same", 2, 3, ref(2, 1));
    var nameless = RepeatedScopeStatsTest.child(4, null, 3, 4, ref(2, 1));
    var run = onlyRun(root, a, b, nameless);

    assertThat(ids(run.scopes())).containsExactly(1L, 2L, 3L, 4L);
    assertThat(ids(run.children(root, t))).containsExactly(2L);
    assertThat(ids(run.children(a, t))).containsExactly(3L, 4L);
  }

  @Test
  void tasksAreInScopeOrderThenForkOrder() {
    var run =
        onlyRun(
            root(1, task(1), task(2)),
            child(2, 1, 2, 1, task(3)),
            child(3, 1, 1, 2, task(4), task(5)));

    assertThat(run.tasks()).extracting(TaskRecord::taskId).containsExactly(1L, 2L, 4L, 5L, 3L);
    assertThat(onlyRun(root(1)).tasks()).isEmpty();
  }

  @Test
  void durationIsTheRootsOpenToClose() {
    var unfinished = RepeatedScopeStatsTest.task(1, "t", null, 1, null, null);
    var run =
        onlyRun(root(1, unfinished), RepeatedScopeStatsTest.child(2, "open", 1, null, ref(1, 1)));

    assertThat(run.duration()).contains(Duration.ofMillis(100));
  }

  @Test
  void durationIsEmptyWithoutClose() {
    assertThat(onlyRun(RepeatedScopeStatsTest.scope(1, "open", 0, null)).duration()).isEmpty();
  }

  // ── missing and malformed input ────────────────────────────────────────────

  @Test
  void childrenNamingAMissingTaskAreKeptLastInOpenOrder() {
    var t1 = task(1);
    var t2 = task(2);
    var root = root(1, t1, t2);
    var lateOrphan = child(2, 1, 9, 5, task(1));
    var earlyOrphan = child(3, 1, 8, 1);
    var ofLastTask = child(4, 1, 2, 7, task(1));
    var deeper = child(5, 4, 1, 8);
    var underOrphan = child(6, 2, 1, 6);
    var run = onlyRun(root, lateOrphan, earlyOrphan, ofLastTask, deeper, underOrphan);

    assertThat(ids(run.scopes())).containsExactly(1L, 4L, 5L, 3L, 2L, 6L);
    assertThat(run.parentScope(lateOrphan)).containsSame(root);
    assertThat(run.parentTask(lateOrphan)).isEmpty();
    assertThat(run.depth(lateOrphan)).isEqualTo(1);
    assertThat(run.depth(underOrphan)).isEqualTo(2);
    assertThat(run.children(root, t1)).isEmpty();
    assertThat(ids(run.children(root, t2))).containsExactly(4L);
  }

  @Test
  void aChildOfAScopeWithNoTasksIsKept() {
    var root = root(1);
    var orphan = child(2, 1, 1, 1);
    var run = onlyRun(root, orphan);

    assertThat(ids(run.scopes())).containsExactly(1L, 2L);
    assertThat(run.parentScope(orphan)).containsSame(root);
    assertThat(run.parentTask(orphan)).isEmpty();
    assertThat(run.depth(orphan)).isEqualTo(1);
  }

  @Test
  void parentLoopsAreInNoRun() {
    var runs =
        runs(
            child(1, 2, 1, 0, task(1)),
            child(2, 1, 1, 0, task(1)),
            child(3, 3, 1, 0, task(1)),
            child(4, 1, 1, 0),
            child(5, 3, 1, 0),
            root(6, task(1)),
            child(7, 6, 1, 1));

    assertThat(runs).hasSize(1);
    assertThat(ids(runs.get(0).scopes())).containsExactly(6L, 7L);
  }

  @Test
  void theFirstOfARepeatedScopeIdCounts() {
    var first = root(1, task(1));
    var a = child(2, 1, 1, 1, task(1));
    var runs =
        runs(
            first,
            a,
            root(1, task(1)), // a second root with the id
            child(2, 1, 1, 2), // a second child with the id
            child(1, 2, 1, 3)); // the root's id again, under its own child

    assertThat(runs).hasSize(1);
    assertThat(runs.get(0).scopes()).hasSize(2);
    assertThat(runs.get(0).scopes().get(0)).isSameAs(first);
    assertThat(runs.get(0).scopes().get(1)).isSameAs(a);
  }

  @Test
  void theSameRecordListedTwiceAppearsOnce() {
    var root = root(1, task(1));
    var a = child(2, 1, 1, 1);

    assertThat(ids(onlyRun(root, root, a, a).scopes())).containsExactly(1L, 2L);
  }

  @Test
  void aRepeatedTaskIdDoesNotRepeatAScope() {
    var run = onlyRun(root(1, task(1), task(1)), child(2, 1, 1, 1));

    assertThat(ids(run.scopes())).containsExactly(1L, 2L);
  }

  // ── scale and recordings ───────────────────────────────────────────────────

  @Test
  void aDeepChainDoesNotOverflow() {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(root(1, task(1)));
    for (int i = 2; i <= 20_000; i++) scopes.add(child(i, i - 1, 1, 1, task(1)));

    assertTimeout(
        Duration.ofSeconds(10),
        () -> {
          var run = onlyRun(scopes.toArray(ScopeRecord[]::new));
          assertThat(run.scopes()).hasSize(20_000);
          assertThat(run.depth(scopes.get(scopes.size() - 1))).isEqualTo(19_999);
        });
  }

  @Test
  void manyRootsAreQuick() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= 50_000; i++) scopes.add(root(i, task(1)));

    assertTimeout(
        Duration.ofSeconds(10), () -> assertThat(Run.of(new TraceModel(scopes))).hasSize(50_000));
  }

  /** Whatever the ids are, and without counting the nested scopes. */
  @Test
  void theNumberOfARunIsItsPlaceFromOne() {
    var runs = Run.of(new TraceModel(List.of(root(9, task(1)), root(3), root(5))));

    assertThat(runs).extracting(Run::number).containsExactly(1, 2, 3);
    assertThat(runs).extracting(r -> r.root().scopeId()).containsExactly(9L, 3L, 5L);
  }

  @Test
  void everyScopeOfEveryCommittedRecordingIsInExactlyOneRun()
      throws IOException, URISyntaxException {
    var dir = Path.of(RunTest.class.getResource("/recordings").toURI());
    List<Path> recordings;
    try (var files = Files.list(dir)) {
      recordings = files.filter(f -> f.toString().endsWith(".jfr")).toList();
    }
    assertThat(recordings).isNotEmpty();

    for (var recording : recordings) {
      var model = JfrParser.parse(recording);
      var inRuns =
          Run.of(model).stream()
              .flatMap(r -> r.scopes().stream())
              .map(ScopeRecord::scopeId)
              .collect(Collectors.toList());
      assertThat(inRuns)
          .as("%s", recording.getFileName())
          .isNotEmpty()
          .containsExactlyInAnyOrderElementsOf(ids(model.scopes()));
    }
  }
}
