package com.ionutbanu.scopetracer.plugin.model;

import java.util.List;

/**
 * One thing that went differently in some runs of a {@link PluginKind} (#393), one record per
 * {@code type} of the analyzer's {@code findings}. Each {@code callSite} is exact, or {@code null}
 * when the recording has none.
 */
public sealed interface PluginFinding {

  /** The {@code scopeId}s of the root scopes of the runs it is about. */
  List<Long> runs();

  /**
   * Runs that failed for the same cause. {@code label}, {@code callSite}, {@code exceptionType} and
   * {@code message} are all {@code null} for the runs whose cause the recording cannot name.
   */
  record FailedSameWay(
      List<Long> runs, String label, CallSite callSite, String exceptionType, String message)
      implements PluginFinding {}

  /**
   * A task that kept running after its scope was cancelled. {@code after} has one entry per time it
   * did, so it can be longer than {@code runs}.
   */
  record IgnoredCancel(List<Long> runs, String label, CallSite callSite, List<After> after)
      implements PluginFinding {

    /** How long it ran after the cancel, at least that long when {@code stillRunning}. */
    public record After(long nanos, boolean stillRunning) {}
  }

  /**
   * Runs in which a scope reached its deadline.
   *
   * @param timeoutNanos the timeout, or {@code null} when it differs or is unknown
   * @param label the task most often still running then, or {@code null} when none was
   * @param count how many of those tasks were
   */
  record HitDeadline(List<Long> runs, Long timeoutNanos, String label, CallSite callSite, int count)
      implements PluginFinding {}

  /** Runs in which this task failed and {@code join()} did not throw. */
  record HiddenFailure(List<Long> runs, String label, CallSite callSite) implements PluginFinding {}

  /** Runs that had not finished when the recording ended, or whose last events are missing. */
  record Unfinished(List<Long> runs) implements PluginFinding {}

  /**
   * The slowest runs, slowest first.
   *
   * @param overNanos each took longer than this
   * @param label the task that most often set their time, or {@code null} when none did
   * @param count in how many of them it did
   */
  record Slowest(List<Long> runs, long overNanos, String label, CallSite callSite, int count)
      implements PluginFinding {}

  /** Runs that got their answer from one task although another had failed. */
  record FailedButAnswered(List<Long> runs) implements PluginFinding {}
}
