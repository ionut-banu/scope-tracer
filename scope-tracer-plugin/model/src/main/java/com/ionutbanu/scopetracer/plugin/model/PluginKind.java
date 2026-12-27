package com.ionutbanu.scopetracer.plugin.model;

import java.util.List;
import java.util.Map;

/**
 * One kind of run of the analyzer's {@code kinds} (#393, spec §3 "Analyzer"): the runs whose root
 * scopes share a key, the shape they have in common and what went differently, as the analyzer
 * computed them.
 *
 * @param key the root scope's key, {@code ""} for unnamed roots
 * @param runs how many runs there are
 * @param verdicts runs by how they ended ({@code succeeded}, {@code timedOut}, ...); every verdict
 *     is there, zeros included
 * @param durationNanos durations of the runs that closed; {@code n} is how many closed
 * @param endedBy runs by what decided when they ended ({@code setter}, {@code deadline}, ...);
 *     every value is there, zeros included
 * @param setters the root's tasks its time waited for, most often first
 * @param deepestSetters the same, followed down through the nested scopes
 * @param shape the scopes of all these runs merged, a flat list, the root first
 * @param findings what went differently, in the analyzer's order
 */
public record PluginKind(
    String key,
    int runs,
    Map<String, Integer> verdicts,
    PluginPercentiles durationNanos,
    Map<String, Integer> endedBy,
    List<PluginShare> setters,
    List<PluginShare> deepestSetters,
    List<PluginShapeScope> shape,
    List<PluginFinding> findings) {}
