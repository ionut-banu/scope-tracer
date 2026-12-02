package com.ionutbanu.scopetracer.plugin.model;

/**
 * A {@code durationNanos} object of the analyzer's {@code repeatedScopes} (#263): how many
 * durations there were and their p50, p95, p99 and max in nanoseconds, each {@code null} when the
 * analyzer had too few values for it. Read as written; the plugin computes none of them.
 *
 * @param n how many durations the percentiles are over
 * @param p50 the median, or {@code null}
 * @param p95 the 95th percentile, or {@code null}
 * @param p99 the 99th percentile, or {@code null}
 * @param max the largest, or {@code null}
 */
public record PluginPercentiles(int n, Long p50, Long p95, Long p99, Long max) {}
