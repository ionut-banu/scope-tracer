package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.TimeUnit;
import jdk.jfr.Recording;

/**
 * The program of {@link ProducerNestingIT} (#241), the same for both producers: {@code args[1]} is
 * {@code agent} (plain {@link StructuredTaskScope}s, run with {@code -javaagent}) or {@code traced}
 * ({@link TracedScope}, no agent). The recording is written to {@code args[0]}.
 *
 * <p>Scope {@value #OUTER} has a fork that opens {@value #INNER}, which runs its own task and
 * closes, and then that fork blocks until the recording has been dumped: the dump is made while the
 * task is running, so it has no completion event. Then {@value #SIBLING} is opened on the main
 * thread, outside any task, and must have no parent. Latches only, no {@code Thread.sleep}.
 */
public final class ProducerNestingSubject {

  static final String OUTER = "nesting-outer";
  static final String INNER = "nesting-inner";
  static final String SIBLING = "nesting-sibling";

  private static boolean traced;

  private ProducerNestingSubject() {}

  public static void main(String[] args) throws Exception {
    traced = args[1].equals("traced");
    var inside = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try (var outer = open(OUTER)) {
        outer.fork(
            () -> {
              try (var inner = open(INNER)) {
                inner.fork(() -> "inner");
                inner.join();
              }
              inside.countDown();
              release.await();
              return "outer";
            });
        if (!inside.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("task stuck");
        try (var sibling = open(SIBLING)) {
          sibling.fork(() -> "sibling");
          sibling.join();
        }
        recording.stop();
        recording.dump(Path.of(args[0]));
        release.countDown();
        outer.join();
      }
    }
  }

  /** The one thing both producers differ in: how a scope is opened and forked into. */
  private interface Scope extends AutoCloseable {
    void fork(java.util.concurrent.Callable<String> task);

    void join() throws Exception;

    @Override
    void close() throws Exception;
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  private static Scope open(String name) {
    if (traced) {
      TracedScope scope = TracedScope.open(name);
      return new Scope() {
        public void fork(java.util.concurrent.Callable<String> task) {
          scope.fork(task);
        }

        public void join() throws Exception {
          try {
            scope.join();
          } catch (Exception e) {
            throw e;
          } catch (Throwable t) {
            throw new IllegalStateException(t);
          }
        }

        public void close() {
          scope.close();
        }
      };
    }
    StructuredTaskScope scope = StructuredTaskScope.open(cfg -> cfg.withName(name));
    return new Scope() {
      public void fork(java.util.concurrent.Callable<String> task) {
        scope.fork(task);
      }

      public void join() throws Exception {
        try {
          scope.join();
        } catch (Exception e) {
          throw e;
        } catch (Throwable t) {
          throw new IllegalStateException(t);
        }
      }

      public void close() {
        scope.close();
      }
    };
  }
}
