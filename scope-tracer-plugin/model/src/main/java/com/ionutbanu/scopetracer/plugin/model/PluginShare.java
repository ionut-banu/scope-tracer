package com.ionutbanu.scopetracer.plugin.model;

/**
 * How often one fork point's task set the time of a run (#393).
 *
 * @param label what to show for the task
 * @param callSite the exact call site of the fork, or {@code null} when the recording has none
 * @param count the runs in which it did
 * @param of the runs in which any task did
 */
public record PluginShare(String label, CallSite callSite, int count, int of) {}
