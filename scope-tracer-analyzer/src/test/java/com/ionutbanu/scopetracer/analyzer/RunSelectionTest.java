package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.FindingTest.AWAIT_ALL;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.TIMEOUT;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.cancelled;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.failed;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.ok;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.s;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Which runs the page of the overview holds (#432). The number of a run is its scope's id here. */
class RunSelectionTest {

  private static RunSelection select(int maxScopes, List<ScopeRecord> scopes) {
    var summary = RecordingSummary.of(new TraceModel(scopes), SlowCancel.DEFAULT_THRESHOLD);
    return RunSelection.of(summary, scopes.size(), maxScopes);
  }

  /** Runs {@code from} to {@code to} of one kind, failed by the task on {@code line}. */
  private static Stream<ScopeRecord> failing(int from, int to, int line) {
    return IntStream.rangeClosed(from, to)
        .mapToObj(i -> s(i).joiner(AWAIT_ALL).of(failed(1, line, 0, 5)));
  }

  /** Runs that succeeded, the later the longer. */
  private static Stream<ScopeRecord> good(int from, int to) {
    return IntStream.rangeClosed(from, to).mapToObj(i -> s(i, "good").close(i).of(ok(1, 1, 0, 1)));
  }

  private static Integer[] numbers(int from, int to) {
    return IntStream.rangeClosed(from, to).boxed().toArray(Integer[]::new);
  }

  @Test
  void upToTheLimitEveryRunIsHeld() {
    var scopes = good(1, 400).toList();

    for (int limit : new int[] {400, 401, Integer.MAX_VALUE}) {
      var selection = select(limit, scopes);
      assertThat(selection.held()).containsExactly(numbers(1, 400));
      assertThat(selection.leavesOut()).isFalse();
    }
    var above = select(399, scopes);
    assertThat(above.held()).containsExactly(numbers(301, 400));
    assertThat(above.leavesOut()).isTrue();
  }

  @Test
  void aboveTheLimitFewRunsAreAllHeld() {
    var selection = select(1, Stream.concat(failing(1, 120, 1), good(121, 220)).toList());

    assertThat(selection.held()).containsExactly(numbers(1, 220));
    assertThat(selection.leavesOut()).isFalse();
  }

  /** The large finding is first in page order, and still each small one gives all its runs. */
  @Test
  void theFindingsGiveOneRunEachInTurn() {
    var selection =
        select(
            1,
            Stream.of(failing(1, 500, 1), failing(501, 510, 2), failing(511, 513, 3))
                .flatMap(x -> x)
                .toList());

    var held = selection.held();
    assertThat(held).hasSize(300).contains(numbers(501, 513)).contains(numbers(1, 187));
    // The slowest others: all take 1 s, so by number
    assertThat(held).contains(numbers(188, 287)).doesNotContain(288, 500);
    assertThat(selection.leavesOut()).isTrue();
  }

  /** Runs 1 to 150 failed and ran on after the cancel: a run held for one is not a turn lost. */
  @Test
  void aRunInTwoFindingsIsHeldOnce() {
    var both =
        IntStream.rangeClosed(1, 150)
            .mapToObj(
                i ->
                    s(i).joiner(AWAIT_ALL)
                        .cancel(10, FindingTest.JOINER)
                        .of(failed(1, 1, 0, 10), cancelled(2, 2, 0, 500)));
    var selection = select(1, Stream.concat(both, failing(151, 400, 3)).toList());

    // Two of three turns are for 1 to 150, so the third finding gives far fewer
    assertThat(selection.held()).hasSize(300).contains(numbers(1, 133)).contains(numbers(151, 217));
  }

  @Test
  void theSlowestOthersAreClosedAndByLengthThenNumber() {
    var scopes =
        IntStream.rangeClosed(1, 102)
            .mapToObj(i -> s(i, "good").close(i == 102 ? 900 : 100).of(ok(1, 1, 0, 1)))
            .toList();
    assertThat(select(1, scopes).held())
        .hasSize(100)
        .contains(numbers(1, 99))
        .contains(102)
        .doesNotContain(100, 101);

    // Unfinished is a problem, so those beyond the first 200 are not held for their time either
    var open = IntStream.rangeClosed(1, 250).mapToObj(i -> s(i).close(null).of()).toList();
    assertThat(select(1, open).held()).containsExactly(numbers(1, 200));
  }

  @Test
  void theSlowestFindingIsNoProblem() {
    var late = IntStream.rangeClosed(1, 5).mapToObj(i -> s(i, "late").cancel(10, TIMEOUT).of());
    var selection = select(1, Stream.concat(late, good(6, 1000)).toList());

    assertThat(selection.held()).hasSize(105).contains(numbers(1, 5)).contains(numbers(901, 1000));
  }

  /** Every run of the slow kind takes longer than any of the quick ones. */
  @Test
  void theSlowestOthersAreOfEachKindInTurn() {
    var quick = IntStream.rangeClosed(1, 200).mapToObj(i -> s(i, "quick").close(i).of());
    var slow = IntStream.rangeClosed(201, 400).mapToObj(i -> s(i, "slow").close(i * 9).of());
    var rare = IntStream.rangeClosed(401, 404).mapToObj(i -> s(i, "rare").close(1).of());

    assertThat(select(1, Stream.of(quick, slow, rare).flatMap(x -> x).toList()).held())
        .hasSize(100)
        .contains(numbers(153, 200))
        .contains(numbers(353, 400))
        .contains(numbers(401, 404));
  }

  /** The number is the place in the model, whatever the ids are. */
  @Test
  void aTieIsBrokenByTheNumberNotTheId() {
    var scopes =
        IntStream.rangeClosed(1, 101)
            .mapToObj(i -> s(1000 - i, i % 2 == 0 ? "even" : "odd").of(ok(1, 1, 0, 1)))
            .toList();
    assertThat(select(1, scopes).held()).containsExactly(numbers(1, 100));
  }

  @Test
  void nestedScopesCountForTheLimitButNotAsRuns() {
    var scopes =
        List.of(
            s(1, "a").of(ok(1, 1, 0, 9)), s(2, "n").under(1, 1).of(), s(3, "n").under(1, 1).of());
    assertThat(select(2, scopes)).isEqualTo(select(3, scopes));
    assertThat(select(2, scopes).held()).containsExactly(1);
  }
}
