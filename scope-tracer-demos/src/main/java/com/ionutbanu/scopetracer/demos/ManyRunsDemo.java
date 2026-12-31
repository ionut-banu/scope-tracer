package com.ionutbanu.scopetracer.demos;

import static com.ionutbanu.scopetracer.demos.GalleryScenarios.fail;
import static com.ionutbanu.scopetracer.demos.GalleryScenarios.work;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.StructuredTaskScope.CancelledByTimeoutException;
import java.util.concurrent.StructuredTaskScope.Joiner;

/**
 * A small shop serving 64 requests of three kinds, a new one every 100 ms: a recording with too
 * many runs to read one by one, so the report opens on the overview of its kinds of run.
 *
 * <p>What to look for in the report:
 *
 * <ul>
 *   <li>{@code checkout}: every sixth payment is declined by its fraud check, which cancels the
 *       card authorisation beside it. The shipping quote ignores the cancel, so a declined checkout
 *       takes as long as a good one.
 *   <li>{@code product-page}: every fifth has slow reviews and reaches its deadline.
 *   <li>{@code price}: three suppliers race. Every fourth time the first one refuses, and the next
 *       one's answer is used.
 * </ul>
 *
 * <p>What a run does depends only on its number, never on chance: the gallery's {@code many-runs}
 * report is recorded from this code and has to come out the same every time, by the timing rules of
 * {@link GalleryScenarios}. For the same reason the slowest run of each kind is slower than the
 * next by 100 ms or more, unless both did the same.
 *
 * <p>Run with (setup for {@code $JARS}: "Run a demo" under "Demos" in {@code README.md}):
 *
 * <pre>{@code
 * java --enable-preview -cp "$JARS" com.ionutbanu.scopetracer.demos.ManyRunsDemo
 * }</pre>
 *
 * Produces {@code target/many-runs.jfr} and {@code target/many-runs.html} in about ten seconds.
 */
public final class ManyRunsDemo {

  static final int CHECKOUTS = 24;

  /** How many product pages are asked for, and how many prices. */
  static final int OTHERS = 20;

  private static final long BETWEEN_REQUESTS_MILLIS = 100;

  private ManyRunsDemo() {}

  public static void main(String[] args) throws Exception {
    System.out.println("=== ManyRunsDemo ===");

    DemoRunner.run("many-runs", ManyRunsDemo::serve);
  }

  /** One request. */
  private interface Request {
    void handle(int n) throws Exception;
  }

  /** All the requests; what {@code main} records and the gallery regenerates. */
  static void serve() throws Exception {
    try (var requests = Executors.newVirtualThreadPerTaskExecutor()) {
      var handled = new ArrayList<Future<?>>();
      for (int i = 1; i <= CHECKOUTS; i++) {
        int n = i;
        var kinds = new ArrayList<Request>();
        kinds.add(ManyRunsDemo::checkout);
        if (n <= OTHERS) {
          kinds.add(ManyRunsDemo::productPage);
          kinds.add(ManyRunsDemo::price);
        }
        for (var kind : kinds) {
          handled.add(
              requests.submit(
                  () -> {
                    kind.handle(n);
                    return null;
                  }));
          Thread.sleep(BETWEEN_REQUESTS_MILLIS);
        }
      }
      for (var request : handled) request.get();
    }
  }

  // gallery:begin many-runs
  private static void checkout(int n) throws Exception {
    try (var scope = TracedScope.open("checkout-" + n)) {
      scope.fork("reserve-stock", () -> work(50, "reserved"));
      scope.fork("payment", () -> pay(n));
      scope.fork("shipping-quote", () -> workWithoutStopping(n == 13 ? 700 : 450, "quote"));
      scope.join();
    } catch (ExecutionException e) {
      // declined; the quote ignored its interrupt, and close() waited for it
    }
  }

  private static String pay(int n) throws Exception {
    boolean declined = n % 6 == 0;
    try (var scope = TracedScope.open("payment-" + n)) {
      scope.fork(
          "fraud-check",
          () -> declined ? fail(200, new IllegalStateException("declined")) : work(200, "clear"));
      scope.fork("card-auth", () -> work(300, "authorised"));
      scope.join();
      return "paid";
    }
  }

  private static void productPage(int n) throws Exception {
    boolean slow = n % 5 == 0;
    try (var scope =
        TracedScope.open(
            "product-page-" + n,
            Joiner.<String>awaitAllSuccessfulOrThrow(),
            configuration -> configuration.withTimeout(Duration.ofMillis(450)))) {
      scope.fork("details", () -> work(150, "details"));
      scope.fork("reviews", () -> work(slow ? 2000 : 300, "reviews"));
      scope.join();
    } catch (ExecutionException e) {
      if (!(e.getCause() instanceof CancelledByTimeoutException)) throw e;
    }
  }

  private static void price(int n) throws Exception {
    boolean refuses = n % 4 == 0;
    long late = n == 7 ? 350 : 0;
    try (var scope = TracedScope.open("price-" + n, Joiner.<String>anySuccessfulOrThrow())) {
      scope.fork(
          "supplier-a",
          () -> refuses ? fail(150, new IllegalStateException("refused")) : work(150 + late, "a"));
      scope.fork("supplier-b", () -> work(300 + late, "b"));
      scope.fork("supplier-c", () -> work(2000, "c"));
      scope.join();
    }
  }

  // gallery:end many-runs

  /** Like {@link GalleryScenarios#work}, but an interrupt does not stop it. */
  private static <T> T workWithoutStopping(long millis, T value) {
    long end = System.nanoTime() + millis * 1_000_000;
    while (System.nanoTime() < end) {
      try {
        Thread.sleep(Math.max(1, (end - System.nanoTime()) / 1_000_000));
      } catch (InterruptedException e) {
        // swallowed: this is the task that ignores the cancel
      }
    }
    return value;
  }
}
