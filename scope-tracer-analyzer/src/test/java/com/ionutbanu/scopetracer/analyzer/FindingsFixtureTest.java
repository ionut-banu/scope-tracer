package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static java.util.stream.Collectors.counting;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Pins what {@code recordings/v0.8.0-findings.jfr} holds, for the tests that read it. Tasks are
 * told by the line of their fork call in {@code recordings/v0.8.0-findings.java.txt}. How the
 * recording was made is on {@link TraceModelJsonContractTest}.
 */
class FindingsFixtureTest {

  private static final Set<Integer> FAILING_ORDERS = Set.of(5, 10, 15, 20, 25, 30);

  private static TraceModel model;
  private static List<Run> runs;
  private static List<String> source;

  @BeforeAll
  static void parseTheFixture() throws Exception {
    model = JfrParser.parse(resource("recordings/v0.8.0-findings.jfr"));
    runs = Run.of(model);
    source = Files.readAllLines(resource("recordings/v0.8.0-findings.java.txt"));
  }

  @Test
  void fixtureHasTheExpectedRuns() {
    assertThat(model.missingEvents()).isEqualTo(MissingEvents.NONE);
    assertThat(runs).extracting(r -> r.root().name()).containsExactlyElementsOf(runNames());
    assertThat(runs.stream().mapToInt(r -> r.scopes().size()).sum()).isEqualTo(155);
    assertThat(runs.stream().flatMap(Run::tasks).count()).isEqualTo(370);

    for (var run : runs) {
      int n = number(run);
      var expected =
          switch (kind(run)) {
            case "order" -> FAILING_ORDERS.contains(n) ? RunVerdict.FAILED : RunVerdict.SUCCEEDED;
            case "quote" -> RunVerdict.SUCCEEDED;
            case "ship" -> isLate(n) ? RunVerdict.TIMED_OUT : RunVerdict.SUCCEEDED;
            default -> RunVerdict.FAILED_WITHOUT_THROWING;
          };
      assertThat(RunVerdict.of(run, run.root())).as(run.root().name()).isEqualTo(expected);
    }
  }

  @Test
  void everyRunOfAKindHasTheSameCallSites() {
    var sites =
        runs.stream()
            .flatMap(
                run ->
                    run.scopes().stream()
                        .flatMap(
                            s ->
                                s.tasks().stream()
                                    .map(t -> Map.entry(group(run, s), t.callSite().line()))))
            .collect(groupingBy(Map.Entry::getKey, mapping(Map.Entry::getValue, toSet())));

    assertThat(sites)
        .isEqualTo(
            Map.of(
                "order", lines("\"valid\"", "pay(", "stock("),
                "payment", lines("fraud(", "auth("),
                "inventory", lines("warehouseA(", "warehouseB("),
                "quote", lines("mirrorOne(", "mirrorTwo(", "mirrorThree("),
                "ship", lines("\"label\"", "book("),
                "audit", lines("\"row ok\"", "badRow(")));
  }

  @Test
  void sixOrdersFailInPayment() {
    for (var run : kindRuns("order")) {
      int n = number(run);
      if (!FAILING_ORDERS.contains(n)) {
        continue;
      }
      var payment = scope(run, "payment");
      var inventory = scope(run, "inventory");
      assertThat(RunVerdict.of(run, payment)).isEqualTo(RunVerdict.FAILED);
      assertThat(RunVerdict.of(run, inventory)).isEqualTo(RunVerdict.CANCELLED);
      assertThat(inventory.cancelCause()).isEqualTo("owner-interrupted");
      assertThat(task(run.root(), "stock(").outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
      assertThat(task(run.root(), "pay(").outcome()).isInstanceOf(TaskOutcome.Failed.class);

      var cause = RunFacts.rootCause(run).orElseThrow();
      assertThat(cause.scope()).isEqualTo(payment);
      assertThat(cause.task()).isEqualTo(task(payment, "fraud("));
      assertThat(cause.task().outcome())
          .isInstanceOfSatisfying(
              TaskOutcome.Failed.class,
              f -> assertThat(f.exceptionMessage()).isEqualTo("declined for ORD-" + n));
    }
  }

  @Test
  void onlyTheSpinningWarehouseIsStuck() {
    var context = SlowCancel.Context.of(model);
    var stuckRuns = new ArrayList<String>();
    for (var run : runs) {
      var stuck = RunFacts.stuck(run, context);
      if (stuck.isEmpty()) {
        continue;
      }
      stuckRuns.add(run.root().name());
      assertThat(stuck).hasSize(1);
      var only = stuck.get(0);
      assertThat(only.scope().name()).isEqualTo("inventory");
      assertThat(only.task()).isEqualTo(task(only.scope(), "warehouseB("));
      assertThat(only.after()).isGreaterThanOrEqualTo(Duration.ofMillis(300));
      assertThat(only.stillRunning()).isFalse();
    }
    assertThat(stuckRuns).containsExactly("order-10", "order-20");
  }

  @Test
  void theSecondMirrorAnswersWhenTheFirstFails() {
    var secondWon = new TreeSet<Integer>();
    var setters =
        kindRuns("quote").stream()
            .map(
                run -> {
                  var root = run.root();
                  var setter = RunFacts.setter(run, root).orElseThrow();
                  if (setter.equals(task(root, "mirrorTwo("))) {
                    secondWon.add(number(run));
                    assertThat(task(root, "mirrorOne(").outcome())
                        .isInstanceOf(TaskOutcome.Failed.class);
                  }
                  return setter.callSite().line();
                })
            .collect(groupingBy(line -> line, counting()));

    assertThat(secondWon).containsExactly(3, 6, 9);
    assertThat(setters).isEqualTo(Map.of(line("mirrorOne("), 27L, line("mirrorTwo("), 3L));
  }

  @Test
  void threeShipsMissTheDeadline() {
    var late = new ArrayList<Integer>();
    for (var run : kindRuns("ship")) {
      var root = run.root();
      if (RunVerdict.of(run, root) != RunVerdict.TIMED_OUT) {
        continue;
      }
      late.add(number(run));
      assertThat(root.cancelCause()).isEqualTo("timeout");
      assertThat(root.timeout()).isEqualTo(Duration.ofMillis(50));
      assertThat(RunFacts.endedBy(run, root)).isEqualTo(RunFacts.EndedBy.DEADLINE);
      var book = task(root, "book(");
      assertThat(book.outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
      assertThat(book.completionTime()).isAfter(root.cancelTime());
    }
    assertThat(late).containsExactly(7, 14, 21);
  }

  private static List<String> runNames() {
    var names = new ArrayList<String>();
    for (var kind : List.of("order", "quote", "ship")) {
      IntStream.rangeClosed(1, 30).forEach(n -> names.add(kind + "-" + n));
    }
    IntStream.rangeClosed(1, 5).forEach(n -> names.add("audit-" + n));
    return names;
  }

  private static boolean isLate(int ship) {
    return ship == 7 || ship == 14 || ship == 21;
  }

  private static String kind(Run run) {
    return run.root().name().split("-")[0];
  }

  private static int number(Run run) {
    return Integer.parseInt(run.root().name().split("-")[1]);
  }

  private static List<Run> kindRuns(String kind) {
    var found = runs.stream().filter(r -> kind(r).equals(kind)).toList();
    assertThat(found).isNotEmpty();
    return found;
  }

  /** A root's kind, else the nested scope's own name. */
  private static String group(Run run, ScopeRecord s) {
    return s.equals(run.root()) ? kind(run) : s.name();
  }

  private static ScopeRecord scope(Run run, String name) {
    return run.scopes().stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
  }

  /** The line of the fixture's one fork call whose task is {@code body}. */
  private static int line(String body) {
    var call = "scope.fork(() -> " + body;
    var found =
        IntStream.range(0, source.size()).filter(i -> source.get(i).contains(call)).toArray();
    assertThat(found).as(call).hasSize(1);
    return found[0] + 1;
  }

  private static Set<Integer> lines(String... bodies) {
    return List.of(bodies).stream().map(FindingsFixtureTest::line).collect(toSet());
  }

  private static TaskRecord task(ScopeRecord scope, String body) {
    int line = line(body);
    var found = scope.tasks().stream().filter(t -> t.callSite().line() == line).toList();
    assertThat(found).as("%s in %s", body, scope.name()).hasSize(1);
    return found.get(0);
  }
}
