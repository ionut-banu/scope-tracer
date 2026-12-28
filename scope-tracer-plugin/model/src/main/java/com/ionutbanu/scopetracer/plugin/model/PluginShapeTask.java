package com.ionutbanu.scopetracer.plugin.model;

/**
 * The tasks of one fork point in a {@link PluginShapeScope}, over all runs (#393).
 *
 * @param label what to show for the row
 * @param callSite the exact call site of the fork, or {@code null} when the recording has none
 * @param runs how many tasks there are, which can exceed the number of runs
 * @param p50Nanos median duration of those that succeeded, or {@code null} when none did
 * @param rootCauses runs that failed because of one of these tasks
 * @param cancelled tasks that were cancelled
 * @param setter tasks that set the time of their scope
 * @param setterEligible tasks whose scope has a task that set its time
 * @param stuck tasks that kept running after their scope was cancelled, longer than {@link
 *     PluginTraceModel#slowCancelNanos()}
 */
public record PluginShapeTask(
    String label,
    CallSite callSite,
    int runs,
    Long p50Nanos,
    int rootCauses,
    int cancelled,
    int setter,
    int setterEligible,
    int stuck) {}
