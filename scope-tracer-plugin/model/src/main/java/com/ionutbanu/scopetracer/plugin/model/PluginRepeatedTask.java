package com.ionutbanu.scopetracer.plugin.model;

/**
 * One task row of a {@link PluginRepeatedScope} (#263), as the analyzer wrote it: every task of one
 * key in every instance of the group, pooled.
 *
 * @param label what the report shows for the row
 * @param runs pooled tasks that ran
 * @param failed runs that failed
 * @param cancelled runs that were cancelled
 * @param unfinished runs with no completion
 * @param durationNanos durations of the runs that succeeded; {@code n} is how many succeeded
 * @param critical instances whose critical task is this row's
 */
public record PluginRepeatedTask(
    String label,
    int runs,
    int failed,
    int cancelled,
    int unfinished,
    PluginPercentiles durationNanos,
    int critical) {}
