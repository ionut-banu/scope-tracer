package com.ionutbanu.scopetracer.plugin.model;

import java.util.List;

/**
 * One group of the analyzer's {@code repeatedScopes} (#263, spec §3 "Repeated scopes"): a scope key
 * with two or more instances, and the statistics the report's "Repeated scopes" section shows for
 * it, as the analyzer computed them. {@link RepeatedScopesTable} formats it for "Tasks".
 *
 * @param key the scope key ({@code order}, {@code order › fetch})
 * @param instances how many instances have it
 * @param success instances that succeeded
 * @param failed instances that failed
 * @param cancelled instances that were cancelled
 * @param incomplete instances that are incomplete
 * @param durationNanos durations of the instances that closed; {@code n} is how many closed
 * @param withCriticalPath instances that have a critical path
 * @param tasks the task rows, in the analyzer's order
 */
public record PluginRepeatedScope(
    String key,
    int instances,
    int success,
    int failed,
    int cancelled,
    int incomplete,
    PluginPercentiles durationNanos,
    int withCriticalPath,
    List<PluginRepeatedTask> tasks) {}
