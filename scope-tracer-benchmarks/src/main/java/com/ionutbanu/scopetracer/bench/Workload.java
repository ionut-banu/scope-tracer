package com.ionutbanu.scopetracer.bench;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;

/**
 * The code every benchmark runs: open a scope, fork tasks that return at once, join, close. One
 * implementation per way of tracing it. {@link #PLAIN} is the JDK's {@link StructuredTaskScope},
 * which is the untraced baseline and what the agent instruments; {@link #TRACED} is {@link
 * TracedScope}. Both name the scope {@code bench}, use virtual threads and the same joiner, so the
 * only difference between them is the tracing.
 */
interface Workload {

  /** Tasks forked by each inner scope of {@link #nested()}, and by the outer one. */
  int NESTED_FANOUT = 4;

  /** Opens one scope, forks {@code tasks} tasks, joins and closes it. */
  void scope(int tasks) throws Exception;

  /**
   * An outer scope that forks {@link #NESTED_FANOUT} tasks, each of which opens an inner scope that
   * forks {@link #NESTED_FANOUT} tasks: five scopes and twenty tasks.
   */
  void nested() throws Exception;

  Workload PLAIN =
      new Workload() {
        @Override
        public void scope(int tasks) throws Exception {
          try (var scope = open()) {
            for (int i = 0; i < tasks; i++) {
              scope.fork(() -> 1);
            }
            scope.join();
          }
        }

        @Override
        public void nested() throws Exception {
          try (var outer = open()) {
            for (int i = 0; i < NESTED_FANOUT; i++) {
              outer.fork(
                  () -> {
                    scope(NESTED_FANOUT);
                    return 1;
                  });
            }
            outer.join();
          }
        }

        private StructuredTaskScope<Integer, Void, java.util.concurrent.ExecutionException> open() {
          return StructuredTaskScope.open(
              Joiner.<Integer>awaitAllSuccessfulOrThrow(),
              c -> c.withName("bench").withThreadFactory(Thread.ofVirtual().factory()));
        }
      };

  Workload TRACED =
      new Workload() {
        @Override
        public void scope(int tasks) throws Exception {
          try (var scope = TracedScope.<Integer>open("bench")) {
            for (int i = 0; i < tasks; i++) {
              scope.fork(() -> 1);
            }
            scope.join();
          }
        }

        @Override
        public void nested() throws Exception {
          try (var outer = TracedScope.<Integer>open("bench")) {
            for (int i = 0; i < NESTED_FANOUT; i++) {
              outer.fork(
                  () -> {
                    scope(NESTED_FANOUT);
                    return 1;
                  });
            }
            outer.join();
          }
        }
      };
}
