package com.ionutbanu.scopetracer.plugin.model;

import java.util.List;

/**
 * One merged scope of a {@link PluginKind}'s {@code shape} (#393). The shape is a flat list, the
 * root first and each scope followed by everything under it; the two indexes say where a scope
 * belongs.
 *
 * @param parentScope index into the shape of the scope this one is nested in, {@code null} for the
 *     root
 * @param parentTask index into that scope's {@code tasks} of the task that opened this one, {@code
 *     null} for the root
 * @param key the key of the scopes' own name, {@code ""} for unnamed ones
 * @param joiner the most common joiner, or {@code null} when unknown
 * @param instances how many scopes there are, over all runs
 * @param p50Nanos their median duration, or {@code null} when none closed
 * @param threw scopes whose {@code join()} threw for a failed task, or for having forked none
 * @param ownerCancelled scopes that their owner's {@code close()} cancelled
 * @param tasks the merged tasks, in the analyzer's order
 */
public record PluginShapeScope(
    Integer parentScope,
    Integer parentTask,
    String key,
    String joiner,
    int instances,
    Long p50Nanos,
    int threw,
    int ownerCancelled,
    List<PluginShapeTask> tasks) {}
