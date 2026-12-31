package com.ionutbanu.scopetracer.demos;

import static com.ionutbanu.scopetracer.demos.Shape.cancelled;
import static com.ionutbanu.scopetracer.demos.Shape.failed;
import static com.ionutbanu.scopetracer.demos.Shape.nested;
import static com.ionutbanu.scopetracer.demos.Shape.scope;
import static com.ionutbanu.scopetracer.demos.Shape.succeeded;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.demos.Shape.ExpectedScope;
import com.ionutbanu.scopetracer.demos.Shape.TimingCheck;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The ten sections of the gallery, in page order: the code of each, the shape its report must show,
 * and the text around it. The report names each scope's joiner (#156) but not what a joiner decides
 * (an {@code allUntil} predicate, a custom joiner's logic), so each section says what the report
 * does show and where it stops.
 */
final class GalleryCatalog {

  private GalleryCatalog() {}

  private static final String SCENARIOS_SOURCE =
      "scope-tracer-demos/src/main/java/com/ionutbanu/scopetracer/demos/GalleryScenarios.java";
  private static final String ORDERS_SOURCE =
      "scope-tracer-demos/src/main/java/com/ionutbanu/scopetracer/demos/OrderProcessingDemo.java";

  private static final String MANY_RUNS_SOURCE =
      "scope-tracer-demos/src/main/java/com/ionutbanu/scopetracer/demos/ManyRunsDemo.java";

  /** The timeout of the {@code timeout} scenario; its snippet shows the same number. */
  static final long TIMEOUT_MILLIS = 450;

  static final List<GalleryScenario> ALL =
      List.of(
          failFast(),
          allSuccessful(),
          anySuccessful(),
          awaitAll(),
          customJoiner(),
          timeout(),
          nestedScopes(),
          ignoresInterrupt(),
          orderProcessing(),
          manyRuns());

  private static GalleryScenario scenario(
      String id,
      String heading,
      String lookFor,
      String cannotShow,
      Shape shape,
      GalleryScenario.Body body) {
    return new GalleryScenario(
        id,
        heading,
        lookFor,
        cannotShow,
        SCENARIOS_SOURCE,
        "docs/gallery/reports/" + id + ".html",
        "reports/" + id + ".html",
        false,
        false,
        shape,
        body);
  }

  private static GalleryScenario failFast() {
    return scenario(
        "fail-fast",
        "fail-fast: one failure cancels the rest",
        """
        <code>TracedScope.open(name)</code> uses the JDK's default joiner, which cancels the \
        scope at the first failure. The headline names the task that failed, \
        <b>inventory-check</b>, and what it threw. In the diagram an arrow leads from its red \
        box to the two tasks it cancelled, <b>recommendations</b> and <b>reviews</b>, both \
        marked <code>cancelled ← #2</code>, the number of the task that caused it; on the \
        clock their orange bars end with the red one. <b>profile</b> finished before the \
        failure and stays green, but its result is lost: <code>join()</code> throws.""",
        """
        The first step and the diagram name the scope's joiner, \
        <code>awaitAllSuccessfulOrThrow</code>: that is what tells this report apart from the \
        failure case of <code>allSuccessfulOrThrow()</code> below, whose tasks would look the \
        same.""",
        Shape.of(
                scope(
                    "fail-fast",
                    succeeded("profile"),
                    failed(
                        "inventory-check", "IllegalStateException: inventory service unavailable"),
                    cancelled("recommendations"),
                    cancelled("reviews")))
            .with(
                cancelledWithin("fail-fast", "inventory-check", 50, "recommendations", "reviews"),
                cancelMarkedFirst("fail-fast")),
        GalleryScenarios::failFast);
  }

  private static GalleryScenario allSuccessful() {
    return scenario(
        "all-successful",
        "all-successful: wait for everything, keep the results",
        """
        <code>Joiner.allSuccessfulOrThrow()</code> waits for every task and returns their \
        results. Nothing fails, so nothing is cancelled. The line under the headline names the \
        task that finished last, <b>shipping</b>: that is what the scope was waiting for. Its \
        box and its bar have an amber outline, and on the clock the scope's bar ends with it.""",
        """
        The report shows that the scope waited for the slowest task. It does not show that the \
        results were collected: a recording holds events, not values.""",
        Shape.of(
                scope(
                    "all-successful",
                    succeeded("product"),
                    succeeded("pricing"),
                    succeeded("shipping")))
            .with(finishesLast("all-successful", "shipping", 100)),
        GalleryScenarios::allSuccessful);
  }

  private static GalleryScenario anySuccessful() {
    return scenario(
        "any-successful",
        "any-successful: the first success wins",
        """
        <code>Joiner.anySuccessfulOrThrow()</code> returns the first result and cancels the \
        rest. Follow the steps: <b>mirror-1</b> fails first and cancels nothing (a failure is \
        not the answer this joiner is waiting for), then <b>mirror-2</b> returns, and only \
        then are <b>mirror-3</b> and <b>mirror-4</b> cancelled. The headline says that the \
        scope succeeded, although one of its tasks failed.""",
        """
        Compare with fail-fast above: there a failure cancels the siblings, here a success \
        does. The report can say why, because it knows the JDK's own joiners by name; for a \
        joiner of your own it says only after which task it cancelled, as in custom-joiner \
        below.""",
        Shape.of(
                scope(
                    "any-successful",
                    failed("mirror-1", "ConnectException: mirror-1 refused"),
                    succeeded("mirror-2"),
                    cancelled("mirror-3"),
                    cancelled("mirror-4")))
            .with(
                endsBefore("any-successful", "mirror-1", "mirror-2", 100),
                cancelledWithin("any-successful", "mirror-2", 50, "mirror-3", "mirror-4"),
                cancelMarkedFirst("any-successful")),
        GalleryScenarios::anySuccessful);
  }

  private static GalleryScenario awaitAll() {
    return scenario(
        "await-all",
        "await-all: a failure cancels nothing",
        """
        <code>Joiner.allUntil(subtask -> false)</code> never asks to cancel, so it is the one \
        policy here where a failure leaves the siblings alone. The headline says that \
        <b>metadata</b> failed and that <code>join()</code> did not throw. Look for the red \
        <b>metadata</b> bar on the clock with <b>no orange bar</b> beside it: \
        <b>transcript</b> kept running and succeeded, and the scope lasted until the slowest \
        task. Nothing is cancelled because the predicate is false for every subtask, so the \
        joiner never cancels the scope; the failure is just an outcome, reported by the \
        subtask's state.""",
        """
        The report shows the scope outliving the failure, and names the joiner, \
        <code>allUntil</code>. It does not show the predicate: that is code, and a recording \
        holds events.""",
        Shape.of(
                scope(
                    "await-all",
                    succeeded("thumbnail"),
                    failed("metadata", "IllegalStateException: metadata unreadable"),
                    succeeded("transcript")))
            .with(closesAfterAllTasks("await-all")),
        GalleryScenarios::awaitAll);
  }

  private static GalleryScenario customJoiner() {
    return scenario(
        "custom-joiner",
        "custom-joiner: your own rule for when to stop",
        """
        A <code>Joiner</code> can be anything; this one is a quorum that cancels the scope \
        once 2 of 3 replicas have answered. Look for the two green boxes and the single orange \
        one: the arrow leads from <b>replica-2</b> to <b>replica-3</b>, which is cancelled at \
        the instant <b>replica-2</b> completes, because <code>onComplete</code> returned \
        <code>true</code>. JDK 27 requires the joiner to implement <code>timeout()</code> as \
        well.""",
        """
        The report shows the cancellation, the task that triggered it, and the joiner's class \
        in the first step \
        (<code>com.ionutbanu.scopetracer.demos.GalleryScenarios$1Quorum</code>, a local \
        record). It does not show the quorum rule: what a custom joiner decides is its code, \
        which a recording does not hold.""",
        Shape.of(
                scope(
                    "custom-joiner",
                    succeeded("replica-1"),
                    succeeded("replica-2"),
                    cancelled("replica-3")))
            .with(
                cancelledWithin("custom-joiner", "replica-2", 50, "replica-3"),
                cancelMarkedFirst("custom-joiner")),
        GalleryScenarios::customJoiner);
  }

  private static GalleryScenario timeout() {
    return scenario(
        "timeout",
        "timeout: the scope runs out of time",
        """
        <code>withTimeout(450 ms)</code> cancels the scope when the time is up, whatever the \
        tasks are doing. The headline says that <b>timeout</b> reached its deadline. Look for \
        one green box (<b>fast</b>, done before the deadline) and two orange ones that no arrow \
        leads to: no task ended them, the deadline did. In the code, <code>join()</code> throws \
        an <code>ExecutionException</code> whose cause is \
        <code>StructuredTaskScope.CancelledByTimeoutException</code>.""",
        """
        The report names the deadline, but not when it was: <code>TracedScope</code> learns of \
        it only from <code>join()</code>, because the JDK does not let a wrapper read the \
        timeout. Only the Java agent records the moment, and its report marks it on the \
        clock.""",
        Shape.of(scope("timeout", succeeded("fast"), cancelled("slow-1"), cancelled("slow-2")))
            .with(closesBetween("timeout", TIMEOUT_MILLIS - 20, TIMEOUT_MILLIS + 100)),
        GalleryScenarios::timeout);
  }

  private static GalleryScenario nestedScopes() {
    return scenario(
        "nested",
        "nested: a scope inside a task inside a scope",
        """
        A task can open a scope of its own, and the report shows who opened what. Three \
        scopes: <b>request</b>, <b>checkout</b> (opened by the task <b>handle-checkout</b>) \
        and <b>payment</b> (opened by <b>take-payment</b>). In the diagram each scope is drawn \
        inside the one it belongs to, with an arrow from the task that opened it; on the clock \
        it is indented under that task. The amber outlines lead down to <b>card-auth</b>, the \
        task that everything above it waited for. Under "Exact numbers" the heading of a \
        nested scope says <code>↳ task n of &lt;parent&gt;</code>, and the row of the task \
        that opened it names the scope: <code>↳ &lt;child&gt;</code>.""",
        """
        Nothing here fails, so this report says nothing about how a failure travels up through \
        the levels; the order-processing section below does.""",
        Shape.of(
            scope("request", succeeded("handle-checkout"), succeeded("load-session")),
            nested(
                "checkout",
                "request",
                "handle-checkout",
                succeeded("take-payment"),
                succeeded("reserve-stock")),
            nested(
                "payment",
                "checkout",
                "take-payment",
                succeeded("fraud-check"),
                succeeded("card-auth"))),
        GalleryScenarios::nested);
  }

  private static GalleryScenario ignoresInterrupt() {
    return scenario(
        "ignores-interrupt",
        "ignores-interrupt: a task that does not stop when asked",
        """
        Cancelling a scope interrupts its tasks; it cannot make them stop. \
        <b>reserve-stock</b> fails at once, <b>price-lookup</b> is interrupted and ends with \
        it, but <b>stubborn</b> swallows the interrupt and works on. Look at the clock for the \
        dashed line where the scope was cancelled, the bar of <b>stubborn</b>, striped from \
        there on, and the scope's bar ending with it: <code>close()</code> waits for every \
        task. The line under the headline and a step of its own say how long it kept running.""",
        """
        The report shows that <b>stubborn</b> was running when the scope was cancelled and \
        returned anyway; it does not show why. A task that caught the interrupt and one that \
        never reached a blocking call look the same.""",
        Shape.of(
                scope(
                    "ignores-interrupt",
                    failed("reserve-stock", "IllegalStateException: out of stock"),
                    cancelled("price-lookup"),
                    succeeded("stubborn")))
            .with(
                ignoresInterruptTiming("ignores-interrupt"),
                cancelMarkedFirst("ignores-interrupt"),
                endsAfterTheCancel("ignores-interrupt", "stubborn")),
        GalleryScenarios::ignoresInterrupt);
  }

  private static GalleryScenario orderProcessing() {
    return new GalleryScenario(
        "order-processing",
        "order-processing: a pipeline, one order declined",
        """
        The order pipeline from <code>OrderProcessingDemo</code>: five orders, each a \
        fulfilment scope (validation, a nested <b>payment-pipeline</b> scope, a nested \
        <b>inventory-reservation</b> scope) and, if it succeeded, a dispatch scope. That makes \
        nine runs, one for each link of the strip at the top. The report opens on the one that \
        failed, ORD-002, which is declined by its fraud check: step through it to see the \
        failure travel up from <b>fraud-check</b> through <b>payment-pipeline-002</b> to \
        <b>order-processing-ORD-002</b> and cancel the inventory branch. The strip has no \
        dispatch for that order.""",
        """
        This is the report that the landing page shows. Every scope in it has the JDK's \
        default joiner, <code>awaitAllSuccessfulOrThrow</code>. A recording of a few runs is \
        easy to read one at a time; a real service gives you hundreds, and then the report \
        opens on an overview, as in many-runs below.""",
        ORDERS_SOURCE,
        "docs/example/order-processing-report.html",
        "../example/order-processing-report.html",
        true,
        true,
        orderShape(),
        OrderProcessingDemo::runOrders);
  }

  private static GalleryScenario manyRuns() {
    return new GalleryScenario(
        "many-runs",
        "many-runs: an overview of 64 requests",
        """
        <code>ManyRunsDemo</code> is a small shop that serves 64 requests: too many to read one \
        by one. With more than twelve runs the report opens on an overview of the kinds of run, \
        those with problems first. For each kind it says how often it ran and how long it took, \
        draws the shape its runs share, and lists the runs that went differently. Look at \
        <b>checkout</b>: four were declined by their <b>fraud-check</b>, and in those four \
        <b>shipping-quote</b> kept running after the cancel. Four of <b>product-page</b> \
        reached their deadline, and in <b>price</b> a supplier refused five times and another \
        one answered. Click a run in a list or a bar of a chart to open that run as in the \
        reports above; "Next run" goes through the rest of the list.""",
        """
        The overview groups runs by the name of their first scope without the number at its \
        end, so requests with unrelated names stay apart. As in the timeout section, \
        <code>TracedScope</code> does not record when a deadline passed, so the report cannot \
        say how long the tasks of a <b>product-page</b> ran on after it.""",
        MANY_RUNS_SOURCE,
        "docs/gallery/reports/many-runs.html",
        "reports/many-runs.html",
        false,
        false,
        manyRunsShape(),
        ManyRunsDemo::serve);
  }

  // ── Shapes ───────────────────────────────────────────────────────────────────

  /** The order pipeline: ORD-002 is declined by its fraud check (see {@code draws}). */
  static Shape orderShape() {
    var scopes = new ArrayList<ExpectedScope>();
    for (var n : List.of("001", "002", "003", "004", "005")) {
      var order = "ORD-" + n;
      var declined = n.equals("002");
      var fulfilment = "order-processing-" + order;
      scopes.add(
          scope(
              fulfilment,
              succeeded("validate-order"),
              declined ? failed("payment", "declined") : succeeded("payment"),
              declined ? cancelled("inventory") : succeeded("inventory")));
      scopes.add(
          nested(
              "payment-pipeline-" + n,
              fulfilment,
              "payment",
              declined ? failed("fraud-check", "declined") : succeeded("fraud-check"),
              succeeded("card-authorisation")));
      scopes.add(
          nested(
              "inventory-reservation-" + n,
              fulfilment,
              "inventory",
              succeeded("warehouse-A"),
              declined ? cancelled("warehouse-B") : succeeded("warehouse-B")));
      if (!declined) {
        scopes.add(
            scope(
                "order-dispatch-" + order,
                succeeded("assign-courier"),
                succeeded("generate-label"),
                succeeded("notify-customer")));
      }
    }
    return new Shape(scopes, List.of());
  }

  /**
   * The requests of {@link ManyRunsDemo}. The timing checks are for what the overview says of a
   * whole kind: which task set the time, which runs are the slowest, and what ran on after a
   * cancel.
   */
  private static Shape manyRunsShape() {
    var scopes = new ArrayList<ExpectedScope>();
    var inOrder = new ArrayList<String>();
    var timing = new ArrayList<TimingCheck>();
    for (int n = 1; n <= ManyRunsDemo.CHECKOUTS; n++) {
      var checkout = "checkout-" + n;
      var payment = "payment-" + n;
      boolean declined = n % 6 == 0;
      inOrder.add(checkout);
      scopes.add(
          scope(
              checkout,
              succeeded("reserve-stock"),
              declined ? failed("payment", "declined") : succeeded("payment"),
              succeeded("shipping-quote")));
      scopes.add(
          nested(
              payment,
              checkout,
              "payment",
              declined ? failed("fraud-check", "declined") : succeeded("fraud-check"),
              declined ? cancelled("card-auth") : succeeded("card-auth")));
      timing.add(finishesLast(checkout, "shipping-quote", 50));
      timing.add(
          declined
              ? cancelledWithin(payment, "fraud-check", 50, "card-auth")
              : finishesLast(payment, "card-auth", 50));
      if (n > ManyRunsDemo.OTHERS) continue;

      var page = "product-page-" + n;
      boolean slow = n % 5 == 0;
      inOrder.add(page);
      scopes.add(
          scope(page, succeeded("details"), slow ? cancelled("reviews") : succeeded("reviews")));
      timing.add(finishesLast(page, "reviews", 50));

      var price = "price-" + n;
      boolean refuses = n % 4 == 0;
      inOrder.add(price);
      scopes.add(
          scope(
              price,
              refuses ? failed("supplier-a", "refused") : succeeded("supplier-a"),
              refuses ? succeeded("supplier-b") : cancelled("supplier-b"),
              cancelled("supplier-c")));
      timing.add(
          refuses
              ? cancelledWithin(price, "supplier-b", 50, "supplier-c")
              : cancelledWithin(price, "supplier-a", 50, "supplier-b", "supplier-c"));
    }
    timing.add(opensInOrder(inOrder));
    timing.add(slowest("checkout-", 50, "checkout-13"));
    timing.add(
        slowest(
            "product-page-",
            50,
            "product-page-5",
            "product-page-10",
            "product-page-15",
            "product-page-20"));
    timing.add(slowest("price-", 50, "price-7"));
    return new Shape(scopes, timing);
  }

  // ── Timing checks ────────────────────────────────────────────────────────────

  private static TaskRecord task(TraceModel model, String scope, String task) {
    return Shape.byName(model).get(scope).tasks().stream()
        .filter(t -> task.equals(t.taskName()))
        .findFirst()
        .orElseThrow();
  }

  private static long millis(Instant from, Instant to) {
    return Duration.between(from, to).toMillis();
  }

  /** Each named task ends within {@code limit} ms of {@code reference} (before or after). */
  static TimingCheck cancelledWithin(String scope, String reference, long limit, String... names) {
    return model -> {
      var problems = new ArrayList<String>();
      var anchor = task(model, scope, reference).completionTime();
      for (var name : names) {
        var gap = Math.abs(millis(anchor, task(model, scope, name).completionTime()));
        if (gap > limit) {
          problems.add(
              name + " ended " + gap + " ms from " + reference + ", expected at most " + limit);
        }
      }
      return problems;
    };
  }

  /** {@code first} ends at least {@code gap} ms before {@code second}. */
  static TimingCheck endsBefore(String scope, String first, String second, long gap) {
    return model -> {
      var actual =
          millis(
              task(model, scope, first).completionTime(),
              task(model, scope, second).completionTime());
      return actual >= gap
          ? List.of()
          : List.of(first + " ended " + actual + " ms before " + second + ", expected " + gap);
    };
  }

  /** {@code last} is the task that ends last, at least {@code gap} ms after the next one. */
  static TimingCheck finishesLast(String scope, String last, long gap) {
    return model -> {
      var tasks =
          Shape.byName(model).get(scope).tasks().stream()
              .sorted(
                  java.util.Comparator.comparing(
                      TaskRecord::completionTime, java.util.Comparator.reverseOrder()))
              .toList();
      if (!last.equals(tasks.get(0).taskName())) {
        return List.of(tasks.get(0).taskName() + " ended last, expected " + last);
      }
      var actual = millis(tasks.get(1).completionTime(), tasks.get(0).completionTime());
      return actual >= gap
          ? List.of()
          : List.of(last + " ended " + actual + " ms after the next task, expected " + gap);
    };
  }

  /** The root scopes open in the order of {@code names}, which numbers the runs of the report. */
  static TimingCheck opensInOrder(List<String> names) {
    return model -> {
      var actual =
          model.scopes().stream().filter(s -> s.parent() == null).map(ScopeRecord::name).toList();
      return actual.equals(names)
          ? List.of()
          : List.of("the runs opened in the order " + actual + ", expected " + names);
    };
  }

  /**
   * Of the scopes whose name starts with {@code prefix}, each of {@code names} lasted at least
   * {@code gap} ms longer than any other.
   */
  static TimingCheck slowest(String prefix, long gap, String... names) {
    return model -> {
      var slow = List.of(names);
      var problems = new ArrayList<String>();
      var others =
          model.scopes().stream()
              .filter(s -> s.name().startsWith(prefix) && !slow.contains(s.name()))
              .mapToLong(s -> millis(s.openTime(), s.closeTime()))
              .max()
              .orElseThrow();
      for (var name : slow) {
        var s = Shape.byName(model).get(name);
        var actual = millis(s.openTime(), s.closeTime()) - others;
        if (actual < gap) {
          problems.add(name + " lasted " + actual + " ms longer than the next, expected " + gap);
        }
      }
      return problems;
    };
  }

  /** The scope closes after its last task completed. */
  static TimingCheck closesAfterAllTasks(String scope) {
    return model -> {
      var s = Shape.byName(model).get(scope);
      var lastEnd = s.tasks().stream().map(TaskRecord::completionTime).max(Instant::compareTo);
      return lastEnd.isPresent() && s.closeTime().isBefore(lastEnd.get())
          ? List.of("scope closed before its last task ended")
          : List.of();
    };
  }

  /** The scope's length, from open to close, is between {@code min} and {@code max} ms. */
  static TimingCheck closesBetween(String scope, long min, long max) {
    return model -> {
      var s = Shape.byName(model).get(scope);
      var actual = millis(s.openTime(), s.closeTime());
      return actual >= min && actual <= max
          ? List.of()
          : List.of("scope lasted " + actual + " ms, expected " + min + " to " + max);
    };
  }

  /**
   * The scope has a {@code cancelTime} (#65), at or before the completion of each of its cancelled
   * tasks: the report draws the cancel marker before the orange rows end.
   */
  static TimingCheck cancelMarkedFirst(String scope) {
    return model -> {
      var s = Shape.byName(model).get(scope);
      if (s.cancelTime() == null) {
        return List.of("scope " + scope + " has no cancelTime");
      }
      var problems = new ArrayList<String>();
      for (var t : s.tasks()) {
        if (t.outcome() instanceof TaskOutcome.Cancelled
            && t.completionTime().isBefore(s.cancelTime())) {
          problems.add(
              t.taskName()
                  + " ended "
                  + millis(t.completionTime(), s.cancelTime())
                  + " ms before the scope was cancelled");
        }
      }
      return problems;
    };
  }

  /** {@code name} completes after the scope's {@code cancelTime}: it was still running then. */
  static TimingCheck endsAfterTheCancel(String scope, String name) {
    return model -> {
      var cancelTime = Shape.byName(model).get(scope).cancelTime();
      if (cancelTime == null) {
        return List.of("scope " + scope + " has no cancelTime");
      }
      return task(model, scope, name).completionTime().isAfter(cancelTime)
          ? List.of()
          : List.of(name + " ended at or before the scope was cancelled");
    };
  }

  private static TimingCheck ignoresInterruptTiming(String scope) {
    return model -> {
      var problems = new ArrayList<String>();
      var s = Shape.byName(model).get(scope);
      var failedAt = task(model, scope, "reserve-stock").completionTime();
      var pickedUpAt = task(model, scope, "price-lookup").completionTime();
      var stubbornAt = task(model, scope, "stubborn").completionTime();
      if (millis(s.openTime(), failedAt) > 100 || millis(s.openTime(), pickedUpAt) > 100) {
        problems.add(
            "the failure and the cancellation came more than 100 ms after the scope opened");
      }
      if (millis(failedAt, stubbornAt) < 500) {
        problems.add("stubborn ended less than 500 ms after the failure");
      }
      if (s.closeTime().isBefore(stubbornAt)) {
        problems.add("the scope closed before stubborn ended");
      }
      return problems;
    };
  }
}
