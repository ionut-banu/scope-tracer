package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope.Joiner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Whether {@code join()} threw, and each scope's verdict. */
class RunVerdictTest {

  private static final String ALL_UNTIL = "Joiner.allUntil";
  private static final String AWAIT_ALL_OR_THROW = "Joiner.awaitAllSuccessfulOrThrow";
  private static final String ALL_OR_THROW = "Joiner.allSuccessfulOrThrow";
  private static final String ANY_OR_THROW = "Joiner.anySuccessfulOrThrow";
  private static final String CUSTOM = "com.acme.MyJoiner";

  private static final String JOINER = ScopeCancelledEvent.CAUSE_JOINER;
  private static final String TIMEOUT = ScopeCancelledEvent.CAUSE_TIMEOUT;
  private static final String INTERRUPTED = ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED;
  private static final String CLOSE = ScopeCancelledEvent.CAUSE_CLOSE;

  // ── builders ───────────────────────────────────────────────────────────────

  /** A task forked at 1 ms; {@code endMs} null: no completion. */
  private static TaskRecord task(long id, Integer endMs, TaskOutcome outcome) {
    return RepeatedScopeStatsTest.task(id, "t" + id, null, 1, endMs, outcome);
  }

  private static TaskRecord ok(long id, int endMs) {
    return task(id, endMs, new TaskOutcome.Success());
  }

  private static TaskRecord failed(long id, int endMs) {
    return task(id, endMs, RepeatedScopeStatsTest.failure());
  }

  private static TaskRecord cancelledTask(long id, int endMs) {
    return task(id, endMs, new TaskOutcome.Cancelled());
  }

  private static TaskRecord running(long id) {
    return task(id, null, null);
  }

  /** A root scope open from 0 to 100 ms, not cancelled. */
  private static ScopeRecord scope(String joiner, TaskRecord... tasks) {
    return scope(1, null, joiner, 100, null, null, tasks);
  }

  /** A root scope cancelled at 10 ms. */
  private static ScopeRecord cancelled(String joiner, String cause, TaskRecord... tasks) {
    return scope(1, null, joiner, 100, 10, cause, tasks);
  }

  private static ScopeRecord scope(
      long id,
      ScopeRecord.ParentRef parent,
      String joiner,
      Integer closeMs,
      Integer cancelMs,
      String cause,
      TaskRecord... tasks) {
    return new ScopeRecord(
        id,
        "s",
        "main",
        1L,
        T0,
        closeMs == null ? null : T0.plusMillis(closeMs),
        List.of(tasks),
        parent,
        cancelMs == null ? null : T0.plusMillis(cancelMs),
        null,
        joiner,
        cause);
  }

  private static ScopeRecord.ParentRef under(long parentId) {
    return new ScopeRecord.ParentRef(parentId, "s", 1);
  }

  /** A nested scope closed at 50 ms with one failed task. */
  private static ScopeRecord nested(String joiner) {
    return scope(2, under(1), joiner, 50, null, null, failed(1, 20));
  }

  /** The run whose first scope is {@code root}, holding {@code others} too. */
  private static Run run(ScopeRecord root, ScopeRecord... others) {
    var scopes = new java.util.ArrayList<>(List.of(root));
    scopes.addAll(Arrays.asList(others));
    return Run.of(new TraceModel(scopes)).get(0);
  }

  private static JoinThrow join(ScopeRecord scope) {
    return JoinThrow.of(run(scope), scope);
  }

  private static RunVerdict verdict(ScopeRecord scope) {
    return RunVerdict.of(run(scope), scope);
  }

  /** Rule 6: the nested scope of {@link #nested} under a parent whose one task is given. */
  private static JoinThrow nestedUnder(String joiner, TaskRecord parentTask) {
    var child = nested(joiner);
    return JoinThrow.of(run(scope(null, parentTask), child), child);
  }

  // ── a failure that counts ──────────────────────────────────────────────────

  @Test
  void failureAfterAJoinersCancelDoesNotCount() {
    for (var cause : Arrays.asList(JOINER, null)) {
      var after = cancelled(AWAIT_ALL_OR_THROW, cause, failed(1, 11));
      assertThat(join(after)).isEqualTo(JoinThrow.NO);
      assertThat(verdict(after)).isEqualTo(RunVerdict.SUCCEEDED);
    }
  }

  @Test
  void failureBeforeOrAtAJoinersCancelCounts() {
    for (int end : new int[] {9, 10}) {
      var scope = cancelled(AWAIT_ALL_OR_THROW, JOINER, failed(1, end));
      assertThat(join(scope)).isEqualTo(JoinThrow.YES);
      assertThat(verdict(scope)).isEqualTo(RunVerdict.FAILED);
    }
  }

  @Test
  void failureCountsWithoutACancelTimeAndUnderOtherCauses() {
    assertThat(join(scope(AWAIT_ALL_OR_THROW, failed(1, 11)))).isEqualTo(JoinThrow.YES);
    assertThat(join(cancelled(AWAIT_ALL_OR_THROW, TIMEOUT, failed(1, 11))))
        .isEqualTo(JoinThrow.YES);
    assertThat(join(cancelled(AWAIT_ALL_OR_THROW, "later", failed(1, 11))))
        .isEqualTo(JoinThrow.YES);
    // Under owner-interrupted and close neither rule 2 nor the verdict shows the count, so the
    // count itself is asked for
    for (var cause : List.of(INTERRUPTED, CLOSE, TIMEOUT, "later")) {
      var task = failed(1, 11);
      assertThat(JoinThrow.counts(cancelled(null, cause, task), task)).as(cause).isTrue();
    }
  }

  // ── JoinThrow ──────────────────────────────────────────────────────────────

  @Test
  void noCountedFailureIsNo() {
    assertThat(join(scope(AWAIT_ALL_OR_THROW))).isEqualTo(JoinThrow.NO);
    assertThat(join(scope(null, ok(1, 2), cancelledTask(2, 3), running(3))))
        .isEqualTo(JoinThrow.NO);
  }

  @Test
  void ownerInterruptedOrCloseIsNoWhateverTheJoiner() {
    for (var cause : List.of(INTERRUPTED, CLOSE)) {
      for (var joiner : Arrays.asList(AWAIT_ALL_OR_THROW, ALL_OR_THROW, ANY_OR_THROW, null)) {
        assertThat(join(cancelled(joiner, cause, failed(1, 5)))).isEqualTo(JoinThrow.NO);
      }
    }
  }

  @Test
  void allUntilDoesNotThrow() {
    assertThat(join(scope(ALL_UNTIL, failed(1, 5)))).isEqualTo(JoinThrow.NO);
    assertThat(join(cancelled(ALL_UNTIL, TIMEOUT, failed(1, 5)))).isEqualTo(JoinThrow.NO);
  }

  @Test
  void allSuccessfulJoinersThrow() {
    assertThat(join(scope(AWAIT_ALL_OR_THROW, failed(1, 5)))).isEqualTo(JoinThrow.YES);
    assertThat(join(scope(ALL_OR_THROW, failed(1, 5)))).isEqualTo(JoinThrow.YES);
  }

  @Test
  void anySuccessfulThrowsAfterATimeoutEvenWithASuccess() {
    assertThat(join(cancelled(ANY_OR_THROW, TIMEOUT, failed(1, 5), ok(2, 20))))
        .isEqualTo(JoinThrow.YES);
  }

  @Test
  void anySuccessfulDoesNotThrowWhenTheJoinerCancelledOrATaskSucceeded() {
    // The success's event was dropped, and the joiner's cancel alone says there was one
    assertThat(join(cancelled(ANY_OR_THROW, JOINER, failed(1, 5), running(2))))
        .isEqualTo(JoinThrow.NO);
    assertThat(join(scope(ANY_OR_THROW, failed(1, 5), ok(2, 6)))).isEqualTo(JoinThrow.NO);
  }

  @Test
  void anySuccessfulIsUnknownWhenATaskHasNoCompletion() {
    assertThat(join(scope(ANY_OR_THROW, failed(1, 5), running(2)))).isEqualTo(JoinThrow.UNKNOWN);
  }

  @Test
  void anySuccessfulThrowsWhenNothingSucceeded() {
    assertThat(join(scope(ANY_OR_THROW, failed(1, 5), failed(2, 6)))).isEqualTo(JoinThrow.YES);
    // A task forked into the cancelled scope never started, so it cannot have been the success
    var scope = cancelled(ANY_OR_THROW, "later", failed(1, 5), neverStarted(2));
    assertThat(scope.neverStarted(scope.tasks().get(1))).isTrue();
    assertThat(join(scope)).isEqualTo(JoinThrow.YES);
  }

  private static TaskRecord neverStarted(long id) {
    return RepeatedScopeStatsTest.task(id, "t" + id, null, 20, null, null);
  }

  @Test
  void anyOtherJoinerNestedFollowsTheParentTask() {
    for (var joiner : Arrays.asList(CUSTOM, null, "Joiner.a or Joiner.b")) {
      assertThat(nestedUnder(joiner, failed(1, 50))).isEqualTo(JoinThrow.YES);
      assertThat(nestedUnder(joiner, failed(1, 60))).isEqualTo(JoinThrow.YES);
      assertThat(nestedUnder(joiner, ok(1, 60))).isEqualTo(JoinThrow.NO);
    }
  }

  @Test
  void anyOtherJoinerAtRootIsUnknown() {
    assertThat(join(scope(CUSTOM, failed(1, 5)))).isEqualTo(JoinThrow.UNKNOWN);
    assertThat(join(scope(null, failed(1, 5)))).isEqualTo(JoinThrow.UNKNOWN);
  }

  @Test
  void nestedIsUnknownWhenTheStructureCannotSay() {
    assertThat(nestedUnder(CUSTOM, running(1))).isEqualTo(JoinThrow.UNKNOWN);
    assertThat(nestedUnder(CUSTOM, cancelledTask(1, 60))).isEqualTo(JoinThrow.UNKNOWN);
    // The parent task is not recorded
    assertThat(nestedUnder(CUSTOM, ok(7, 60))).isEqualTo(JoinThrow.UNKNOWN);
    // The parent failed before the nested scope closed, so its failure is not the rethrow
    assertThat(nestedUnder(CUSTOM, failed(1, 40))).isEqualTo(JoinThrow.UNKNOWN);
    // No closeTime
    var open = scope(2, under(1), CUSTOM, null, null, null, failed(1, 20));
    assertThat(JoinThrow.of(run(scope(null, ok(1, 60)), open), open)).isEqualTo(JoinThrow.UNKNOWN);
  }

  @Test
  void joinerNamesAreComparedExactly() {
    for (var joiner :
        List.of("com.acme.allUntil", "com.acme.Joiner.allSuccessfulOrThrow", "Joiner.allUntilX")) {
      assertThat(join(scope(joiner, failed(1, 5)))).isEqualTo(JoinThrow.UNKNOWN);
      assertThat(nestedUnder(joiner, failed(1, 60))).isEqualTo(JoinThrow.YES);
    }
  }

  @Test
  void onlyTheScopesOwnParentTaskCounts() {
    var root = scope(1, null, null, 100, null, null, failed(1, 90));
    var middle = scope(2, under(1), null, 80, null, null, ok(1, 70));
    var leaf = scope(3, under(2), CUSTOM, 50, null, null, failed(1, 20));
    // All three scopes are named "s"
    assertThat(JoinThrow.of(run(root, middle, leaf), leaf)).isEqualTo(JoinThrow.NO);
  }

  // ── RunVerdict ─────────────────────────────────────────────────────────────

  @Test
  void openScopeIsUnfinished() {
    assertThat(verdict(scope(1, null, null, null, 10, TIMEOUT, ok(1, 5))))
        .isEqualTo(RunVerdict.UNFINISHED);
  }

  @Test
  void taskWithoutCompletionIsUnfinished() {
    assertThat(verdict(cancelled(null, TIMEOUT, running(1)))).isEqualTo(RunVerdict.UNFINISHED);
  }

  @Test
  void neverStartedForkIsNotUnfinished() {
    assertThat(verdict(cancelled(ALL_UNTIL, JOINER, ok(1, 5), neverStarted(2))))
        .isEqualTo(RunVerdict.SUCCEEDED);
  }

  @Test
  void timeoutBeatsFailure() {
    assertThat(verdict(cancelled(AWAIT_ALL_OR_THROW, TIMEOUT, failed(1, 5))))
        .isEqualTo(RunVerdict.TIMED_OUT);
  }

  @Test
  void ownerInterruptedOrCloseIsCancelled() {
    assertThat(verdict(cancelled(AWAIT_ALL_OR_THROW, INTERRUPTED, failed(1, 5))))
        .isEqualTo(RunVerdict.CANCELLED);
    assertThat(verdict(cancelled(AWAIT_ALL_OR_THROW, CLOSE, failed(1, 5))))
        .isEqualTo(RunVerdict.CANCELLED);
  }

  @Test
  void countedFailureFollowsJoinThrow() {
    assertThat(verdict(scope(ALL_OR_THROW, failed(1, 5)))).isEqualTo(RunVerdict.FAILED);
    assertThat(verdict(scope(CUSTOM, failed(1, 5)))).isEqualTo(RunVerdict.FAILED_THROW_UNKNOWN);
    assertThat(verdict(scope(ALL_UNTIL, failed(1, 5), ok(2, 6))))
        .isEqualTo(RunVerdict.FAILED_WITHOUT_THROWING);
  }

  @Test
  void anySuccessfulWithAFailedMirrorSucceeded() {
    assertThat(verdict(cancelled(ANY_OR_THROW, JOINER, failed(1, 5), ok(2, 10))))
        .isEqualTo(RunVerdict.SUCCEEDED);
    // NO without a recorded success: the success's event was dropped
    var dropped = scope(1, null, ANY_OR_THROW, 100, 10, JOINER, failed(1, 5), neverStarted(2));
    assertThat(verdict(dropped)).isEqualTo(RunVerdict.FAILED_WITHOUT_THROWING);
  }

  @Test
  void cancelledTaskWithoutAKnownCauseIsCauseUnknown() {
    assertThat(verdict(scope(null, cancelledTask(1, 5))))
        .isEqualTo(RunVerdict.CANCELLED_CAUSE_UNKNOWN);
    assertThat(verdict(cancelled(null, "later", cancelledTask(1, 15))))
        .isEqualTo(RunVerdict.CANCELLED_CAUSE_UNKNOWN);
    assertThat(verdict(cancelled(null, "", cancelledTask(1, 15))))
        .isEqualTo(RunVerdict.CANCELLED_CAUSE_UNKNOWN);
    assertThat(verdict(cancelled(null, JOINER, cancelledTask(1, 15))))
        .isEqualTo(RunVerdict.SUCCEEDED);
  }

  @Test
  void otherwiseSucceeded() {
    assertThat(verdict(scope(null))).isEqualTo(RunVerdict.SUCCEEDED);
    assertThat(verdict(scope(null, ok(1, 5)))).isEqualTo(RunVerdict.SUCCEEDED);
    assertThat(verdict(cancelled(CUSTOM, JOINER, failed(1, 15)))).isEqualTo(RunVerdict.SUCCEEDED);
  }

  @Test
  void aNestedScopeDoesNotChangeTheRootsVerdict() {
    var root = scope(null, ok(1, 60));
    var child = nested(ALL_OR_THROW);
    var run = run(root, child);
    assertThat(RunVerdict.of(run, run.root())).isEqualTo(RunVerdict.SUCCEEDED);
    assertThat(RunVerdict.of(run, child)).isEqualTo(RunVerdict.FAILED);
  }

  // ── recordings ─────────────────────────────────────────────────────────────

  private static Path recordings() throws URISyntaxException {
    return Path.of(RunVerdictTest.class.getResource("/recordings").toURI());
  }

  /** The verdict of every scope of a committed recording, by scope name. */
  private static Map<String, RunVerdict> verdicts(String file)
      throws IOException, URISyntaxException {
    var verdicts = new LinkedHashMap<String, RunVerdict>();
    for (var run : Run.of(JfrParser.parse(recordings().resolve(file)))) {
      for (var scope : run.scopes()) {
        assertThat(verdicts.put(scope.name(), RunVerdict.of(run, scope))).isNull();
      }
    }
    return verdicts;
  }

  @Test
  void v020NestedAndFailed() throws Exception {
    assertThat(verdicts("v0.2.0-nested-and-failed.jfr"))
        .containsOnly(
            Map.entry("legacy-failing", RunVerdict.FAILED_THROW_UNKNOWN),
            Map.entry("legacy-outer", RunVerdict.SUCCEEDED),
            Map.entry("legacy-inner", RunVerdict.SUCCEEDED));
  }

  @Test
  void v070Joiners() throws Exception {
    var model = JfrParser.parse(recordings().resolve("v0.7.0-joiners.jfr"));
    var found =
        Run.of(model).stream()
            .flatMap(run -> run.scopes().stream().map(scope -> RunVerdict.of(run, scope)))
            .toList();
    assertThat(found).hasSize(13).containsOnly(RunVerdict.SUCCEEDED);
  }

  @Test
  void v070CancelCause() throws Exception {
    assertThat(verdicts("v0.7.0-cancel-cause.jfr"))
        .contains(
            Map.entry("fail-fast", RunVerdict.FAILED),
            Map.entry("interrupted-owner", RunVerdict.CANCELLED),
            Map.entry("no-join", RunVerdict.CANCELLED),
            Map.entry("calm", RunVerdict.SUCCEEDED));
  }

  @Test
  void v060Contract() throws Exception {
    assertThat(verdicts("v0.6.0-contract.jfr"))
        .contains(
            Map.entry("contract-failing", RunVerdict.FAILED_THROW_UNKNOWN),
            Map.entry("contract-open", RunVerdict.UNFINISHED));
  }

  @Test
  void everyRecordingGivesAVerdictForEveryScope() throws Exception {
    List<Path> files;
    try (var list = Files.list(recordings())) {
      files = list.filter(f -> f.toString().endsWith(".jfr")).toList();
    }
    assertThat(files).isNotEmpty();
    for (var file : files) {
      var model = JfrParser.parse(file);
      var seen = 0;
      for (var run : Run.of(model)) {
        for (var scope : run.scopes()) {
          assertThat(RunVerdict.of(run, scope)).as("%s %s", file, scope.name()).isNotNull();
          assertThat(JoinThrow.of(run, scope)).as("%s %s", file, scope.name()).isNotNull();
          seen++;
        }
      }
      assertThat(seen).as(file.toString()).isEqualTo(model.scopes().size());
    }
  }

  // ── an empty anySuccessfulOrThrow scope (#397) ─────────────────────────────

  @Test
  void anEmptyAnySuccessfulScopeThrew() {
    for (var scope :
        List.of(
            scope(ANY_OR_THROW),
            cancelled(ANY_OR_THROW, "later"),
            cancelled(ANY_OR_THROW, ""),
            nested(2, ANY_OR_THROW))) {
      assertThat(join(scope)).isEqualTo(JoinThrow.YES);
      assertThat(verdict(scope)).isEqualTo(RunVerdict.FAILED);
    }
  }

  @Test
  void anEmptyAnySuccessfulScopeThatWasCancelledReadsByItsCancel() {
    assertThat(verdict(cancelled(ANY_OR_THROW, TIMEOUT))).isEqualTo(RunVerdict.TIMED_OUT);
    assertThat(verdict(cancelled(ANY_OR_THROW, INTERRUPTED))).isEqualTo(RunVerdict.CANCELLED);
    assertThat(verdict(cancelled(ANY_OR_THROW, CLOSE))).isEqualTo(RunVerdict.CANCELLED);
    assertThat(verdict(cancelled(ANY_OR_THROW, JOINER))).isEqualTo(RunVerdict.SUCCEEDED);
    for (var cause : List.of(TIMEOUT, INTERRUPTED, CLOSE, JOINER)) {
      assertThat(join(cancelled(ANY_OR_THROW, cause))).isEqualTo(JoinThrow.NO);
    }
  }

  @Test
  void anOpenEmptyAnySuccessfulScopeIsUnfinished() {
    var open = scope(1, null, ANY_OR_THROW, null, null, null);
    assertThat(verdict(open)).isEqualTo(RunVerdict.UNFINISHED);
    assertThat(join(open)).isEqualTo(JoinThrow.NO);
  }

  @Test
  void anEmptyScopeWithAnotherJoinerSucceeded() {
    var others =
        Arrays.asList(
            ALL_UNTIL,
            AWAIT_ALL_OR_THROW,
            ALL_OR_THROW,
            CUSTOM,
            "com.acme.anySuccessfulOrThrow",
            ANY_OR_THROW + "Mine",
            null);
    for (var joiner : others) {
      assertThat(join(scope(joiner))).as("%s", joiner).isEqualTo(JoinThrow.NO);
      assertThat(verdict(scope(joiner))).as("%s", joiner).isEqualTo(RunVerdict.SUCCEEDED);
    }
  }

  private static ScopeRecord nested(long id, String joiner) {
    return scope(id, under(1), joiner, 50, null, null);
  }

  /** Real scopes: the JDK throws for the joined ones, and cancels the one closed without join(). */
  @Test
  void recordedEmptyAnySuccessfulScopes(@TempDir Path dir) throws Exception {
    var jfr =
        TestRecordings.record(
            dir.resolve("empty.jfr"),
            (r, f) -> {
              try (var scope = anyScope("joined")) {
                assertThatThrownBy(scope::join).isInstanceOf(ExecutionException.class);
              }
              try (var scope = anyScope("not-joined")) {
                assertThat(scope).isNotNull();
              }
              try (var root = TracedScope.open("rethrown")) {
                root.fork(
                    () -> {
                      try (var child = anyScope("child")) {
                        return child.join();
                      }
                    });
                assertThatThrownBy(root::join).isInstanceOf(ExecutionException.class);
              }
              try (var root = TracedScope.open("caught")) {
                root.fork(
                    () -> {
                      try (var child = anyScope("child")) {
                        return child.join();
                      } catch (ExecutionException e) {
                        return "fallback";
                      }
                    });
                root.join();
              }
            });

    var model = JfrParser.parse(jfr);
    var found = new LinkedHashMap<String, RunVerdict>();
    for (var run : Run.of(model)) found.put(run.root().name(), RunVerdict.of(run, run.root()));
    assertThat(found)
        .containsExactly(
            Map.entry("joined", RunVerdict.FAILED),
            Map.entry("not-joined", RunVerdict.CANCELLED),
            Map.entry("rethrown", RunVerdict.FAILED),
            Map.entry("caught", RunVerdict.SUCCEEDED));
    var json = TraceModelJson.toJson(model);
    assertThat(json.substring(json.indexOf("\"kinds\"")))
        .contains("\"key\":\"joined\"", "\"failed\":1", "\"failure\":1", "\"threw\":1")
        .contains(
            "{\"type\":\"failedSameWay\"",
            "\"label\":null,\"callSite\":null,\"exceptionType\":null,\"message\":null");
  }

  private static TracedScope<Object, Object, ExecutionException> anyScope(String name) {
    return TracedScope.open(name, Joiner.anySuccessfulOrThrow());
  }
}
