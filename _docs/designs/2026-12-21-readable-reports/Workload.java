// Throwaway spike workload: many order runs under the agent, with realistic trouble mixed in.
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class Workload {
  static final AtomicInteger N = new AtomicInteger();

  public static void main(String[] a) throws Exception {
    int orders = Integer.parseInt(a.length > 0 ? a[0] : "400");
    try (var ex = Executors.newFixedThreadPool(8)) {
      for (int i = 0; i < orders; i++) ex.submit(Workload::one);
    }
  }

  static ThreadLocalRandom rng() { return ThreadLocalRandom.current(); }

  static void one() {
    String id = String.format("%03d", N.incrementAndGet());
    double amount = 20 + rng().nextInt(900);
    try {
      quote(id);
      if (fulfil(id, amount)) {
        shippingEstimate(id);
        dispatch(id);
      }
    } catch (Exception ignored) {
    }
  }

  static String quote(String id) throws Exception {
    try (var s = StructuredTaskScope.open(Joiner.<String>anySuccessfulOrThrow(), c -> c.withName("price-quote-" + id))) {
      s.fork(() -> mirror("eu", 30, 60));
      s.fork(() -> mirror("us", 40, 90));
      s.fork(() -> mirror("ap", 70, 120));
      return s.join();
    }
  }

  static String mirror(String m, int lo, int hi) throws InterruptedException {
    Thread.sleep(lo + rng().nextInt(hi - lo));
    if (rng().nextInt(12) == 0) throw new IllegalStateException("pricing-" + m + " returned 503");
    return m;
  }

  static boolean fulfil(String id, double amount) throws InterruptedException {
    try (var s = StructuredTaskScope.open(Joiner.awaitAllSuccessfulOrThrow(), c -> c.withName("order-processing-" + id))) {
      s.fork(() -> { Thread.sleep(15 + rng().nextInt(25)); return "valid"; });
      s.fork(() -> payment(id, amount));
      s.fork(() -> inventory(id));
      s.join();
      return true;
    } catch (ExecutionException e) {
      return false;
    }
  }

  static String payment(String id, double amount) throws Exception {
    try (var s = StructuredTaskScope.open(Joiner.awaitAllSuccessfulOrThrow(), c -> c.withName("payment-pipeline-" + id))) {
      var fraud = s.fork(() -> {
        Thread.sleep(80 + rng().nextInt(120));
        if (amount >= 500 && rng().nextInt(10) < 3)
          throw new RuntimeException("fraud-check: high-risk transaction declined for ORD-" + id);
        return "cleared";
      });
      var auth = s.fork(() -> { Thread.sleep(60 + rng().nextInt(90)); return "auth"; });
      s.join();
      Thread.sleep(30 + rng().nextInt(50));
      return "captured";
    } catch (ExecutionException e) {
      throw new RuntimeException(e.getCause().getMessage(), e.getCause());
    }
  }

  static String inventory(String id) throws Exception {
    try (var s = StructuredTaskScope.open(Joiner.awaitAllSuccessfulOrThrow(), c -> c.withName("inventory-reservation-" + id))) {
      s.fork(() -> warehouse("A"));
      s.fork(() -> warehouse("B"));
      s.join();
      Thread.sleep(20 + rng().nextInt(30));
      return "allocated";
    }
  }

  static int warehouse(String w) throws InterruptedException {
    if (w.equals("B")) {
      int r = rng().nextInt(20);
      if (r == 0) {
        // legacy stock API: a blocking call that does not respond to interrupts
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(260 + rng().nextInt(200));
        while (System.nanoTime() < end) Thread.onSpinWait();
        return 7;
      }
      if (r < 5) { Thread.sleep(160 + rng().nextInt(100)); return 9; }
    }
    Thread.sleep(40 + rng().nextInt(80));
    return 5 + rng().nextInt(95);
  }

  static String shippingEstimate(String id) throws Exception {
    try (var s = StructuredTaskScope.open(Joiner.awaitAllSuccessfulOrThrow(),
        c -> c.withName("shipping-estimate-" + id).withTimeout(Duration.ofMillis(150)))) {
      s.fork(() -> { Thread.sleep(40 + rng().nextInt(60)); return "dhl"; });
      s.fork(() -> { Thread.sleep(rng().nextInt(10) == 0 ? 400 : 50 + rng().nextInt(70)); return "ups"; });
      s.join();
      return "ok";
    } catch (ExecutionException e) {
      if (e.getCause() instanceof StructuredTaskScope.CancelledByTimeoutException) return "default";
      throw e;
    }
  }

  static void dispatch(String id) throws Exception {
    try (var s = StructuredTaskScope.open(Joiner.awaitAllSuccessfulOrThrow(), c -> c.withName("order-dispatch-" + id))) {
      s.fork(() -> { Thread.sleep(50 + rng().nextInt(100)); return "courier"; });
      s.fork(() -> { Thread.sleep(35 + rng().nextInt(65)); return "label"; });
      s.fork(() -> { Thread.sleep(20 + rng().nextInt(40)); return "notified"; });
      s.join();
    }
  }
}
