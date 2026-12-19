package com.ionutbanu.scopetracer.bench;

import java.util.concurrent.TimeUnit;
import jdk.jfr.Recording;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

/**
 * The overhead benchmarks. Which way the scope is traced is not in this class: {@link BenchMain}
 * starts the JVM with {@code -Dbench.api=plain|traced}, with or without {@code -javaagent}, and
 * with {@code -Dbench.expect} for the event check. Every benchmark is run under the three {@code
 * recording} modes of {@link RecordingMode}.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class ScopeBench {

  /** Base of both states: the recording mode, the workload and the event check. */
  @State(Scope.Benchmark)
  public abstract static class BaseState {

    /** {@code none}: no recording; {@code off}: recording, events disabled; {@code on}: enabled. */
    @Param({"none", "off", "on"})
    public String recording;

    Workload workload;
    private Recording jfr;

    abstract RecordingMode.Operation operation();

    abstract int scopesPerOp();

    abstract int tasksPerOp();

    @Setup
    public void setUp() throws Exception {
      workload =
          "traced".equals(System.getProperty("bench.api")) ? Workload.TRACED : Workload.PLAIN;
      String expect = System.getProperty("bench.expect", "none");
      if (!"none".equals(recording)) {
        RecordingMode.check(expect, operation(), scopesPerOp(), tasksPerOp());
      }
      jfr = RecordingMode.start(recording);
    }

    @TearDown
    public void tearDown() {
      if (jfr != null) {
        jfr.close();
      }
    }
  }

  /** One scope with {@code tasks} tasks. */
  @State(Scope.Benchmark)
  public static class ScopeState extends BaseState {

    /** 0 isolates open, join and close; 4 is request handling; 1000 is one wide scope. */
    @Param({"0", "4", "1000"})
    public int tasks;

    @Override
    RecordingMode.Operation operation() {
      return () -> workload.scope(tasks);
    }

    @Override
    int scopesPerOp() {
      return 1;
    }

    @Override
    int tasksPerOp() {
      return tasks;
    }
  }

  /** A scope whose tasks each open a scope. */
  @State(Scope.Benchmark)
  public static class NestedState extends BaseState {

    @Override
    RecordingMode.Operation operation() {
      return workload::nested;
    }

    @Override
    int scopesPerOp() {
      return 1 + Workload.NESTED_FANOUT;
    }

    @Override
    int tasksPerOp() {
      return Workload.NESTED_FANOUT + Workload.NESTED_FANOUT * Workload.NESTED_FANOUT;
    }
  }

  @Benchmark
  public void scope(ScopeState state) throws Exception {
    state.workload.scope(state.tasks);
  }

  @Benchmark
  public void nested(NestedState state) throws Exception {
    state.workload.nested();
  }
}
