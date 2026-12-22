package com.ionutbanu.scopetracer.plugin.model;

/**
 * What one recording's trace holds in the way of scopes (#246), from the number of scopes and the
 * analyzer's {@code missing} counts: the same distinction the analyzer's command line makes between
 * its two warnings for a model with no scopes.
 */
public enum ScopeContent {
  /** At least one scope, whatever else is missing: {@link RecordingNotice} covers that. */
  SCOPES,
  /**
   * No scopes and no unplaced events, or no {@code missing} object to say so (JSON from an analyzer
   * older than #68).
   */
  NO_ACTIVITY,
  /** No scopes, but events that could not be placed because their ScopeOpened is missing. */
  UNPLACED_EVENTS;

  /** What {@code model} holds. */
  public static ScopeContent of(PluginTraceModel model) {
    if (!model.scopes().isEmpty()) {
      return SCOPES;
    }
    var missing = model.missing();
    return missing != null && missing.eventsWithoutOpen() > 0 ? UNPLACED_EVENTS : NO_ACTIVITY;
  }
}
