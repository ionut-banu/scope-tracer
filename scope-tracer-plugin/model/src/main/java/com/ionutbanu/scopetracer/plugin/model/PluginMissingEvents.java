package com.ionutbanu.scopetracer.plugin.model;

/**
 * The analyzer's {@code missing} object (#68): what the recording lacks, as counts. The first two
 * say what had not finished when the recording was written; the other four what is missing from it.
 * {@link RecordingNotice} words them.
 */
public record PluginMissingEvents(
    long scopesWithoutClose,
    long tasksWithoutCompletionInOpenScopes,
    long tasksWithoutCompletionInClosedScopes,
    long completionsWithoutFork,
    long scopesWithoutOpen,
    long eventsWithoutOpen) {

  /**
   * A task with no completion although its scope closed, a completion with no fork, or events of a
   * scope with no {@code ScopeOpened}.
   */
  public boolean anyMissing() {
    return tasksWithoutCompletionInClosedScopes > 0
        || completionsWithoutFork > 0
        || scopesWithoutOpen > 0
        || eventsWithoutOpen > 0;
  }

  /** A scope with no close event, or a task in one with no completion event. */
  public boolean anyUnfinished() {
    return scopesWithoutClose > 0 || tasksWithoutCompletionInOpenScopes > 0;
  }
}
