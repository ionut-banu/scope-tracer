package com.ionutbanu.scopetracer.plugin.model;

import java.time.Instant;
import java.util.List;

/**
 * One scope of a {@link PluginTraceModel}, as the analyzer's JSON gives it. {@code cancelTime} is
 * when the scope's joiner cancelled it (#65), {@code null} when it did not or the recording has no
 * {@code ScopeCancelled} event, and when the JSON, from an analyzer older than that key, has none.
 */
public record PluginScopeRecord(
    long scopeId,
    String name,
    String ownerThreadName,
    long ownerThreadId,
    Instant openTime,
    Instant closeTime,
    PluginParentRef parent,
    List<PluginTaskRecord> tasks,
    Instant cancelTime) {

  /** A scope its joiner did not cancel: {@code cancelTime} {@code null}. */
  public PluginScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      PluginParentRef parent,
      List<PluginTaskRecord> tasks) {
    this(scopeId, name, ownerThreadName, ownerThreadId, openTime, closeTime, parent, tasks, null);
  }
}
