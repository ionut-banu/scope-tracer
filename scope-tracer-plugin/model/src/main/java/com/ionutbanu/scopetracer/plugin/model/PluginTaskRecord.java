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
   * The text of the "Tasks" view's Thread column, the HTML report's rule (#243): {@code threadName}
   * when not blank, else {@code vt-<threadId>} when the id is above 0, else {@value
   * #UNKNOWN_THREAD}.
   */
  public String displayThread() {
    return displayThread(threadName, threadId);
  }

  /** The shared rule behind {@link #displayThread()} and {@link PluginScopeRecord}'s owner cell. */
  static String displayThread(String name, long id) {
    if (name != null && !name.isBlank()) {
      return name;
    }
    if (id > 0) {
      return "vt-" + id;
    }
    return UNKNOWN_THREAD;
  }
}
