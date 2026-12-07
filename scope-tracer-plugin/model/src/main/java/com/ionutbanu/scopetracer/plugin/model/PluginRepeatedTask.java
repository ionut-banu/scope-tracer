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
 * @param callSite the call site the row's key is made from, shared by every pooled task, or {@code
 *     null} when the row is keyed by a name or by none, or the JSON is from an analyzer older than
 *     #274; exact (a fully qualified binary class name), as a task's structured call site is
 */
public record PluginRepeatedTask(
    String label,
    int runs,
    int failed,
    int cancelled,
    int unfinished,
    PluginPercentiles durationNanos,
    int critical,
    CallSite callSite) {}
