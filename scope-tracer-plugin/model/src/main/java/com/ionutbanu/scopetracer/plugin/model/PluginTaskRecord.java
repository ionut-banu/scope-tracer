package com.ionutbanu.scopetracer.plugin.model;

import java.time.Instant;

/**
 * One task of a {@link PluginScopeRecord}, as the analyzer's JSON gives it. {@code threadName} is
 * {@code null} and {@code threadId} is {@code -1} for a task with no completion event, whose thread
 * is unknown (#203).
 */
public record PluginTaskRecord(
    long taskId,
    String taskName,
    String threadName,
    long threadId,
    Instant forkTime,
    Instant completionTime,
    PluginTaskOutcome outcome,
    CallSite callSite) {

  /** What the "Tasks" view shows for a task whose thread is unknown. */
  public static final String UNKNOWN_THREAD = "<unknown>";

  /**
   * The text of the "Tasks" view's Thread column: {@value #UNKNOWN_THREAD} when the thread is
   * unknown ({@code threadName} null or blank and {@code threadId} {@code 0} or below), otherwise
   * {@code threadName} as it is, which is {@code ""} for an unnamed thread with a known id.
   */
  public String displayThread() {
    if ((threadName == null || threadName.isBlank()) && threadId <= 0) {
      return UNKNOWN_THREAD;
    }
    return threadName;
  }
}
