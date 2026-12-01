package com.ionutbanu.scopetracer.plugin.model;

import java.util.ArrayList;

/**
 * The sentence the "Tasks" view shows above its table when a recording lacks events (#68), worded
 * from the analyzer's {@code missing} counts. Two tiers, each only when it has something: events
 * missing from the recording, then scopes that had not finished when it ended.
 */
public final class RecordingNotice {

  /** Where the label's link goes: the buffer-tuning section of the published event schema. */
  public static final String BUFFER_TUNING_URL =
      "https://github.com/ionut-banu/scope-tracer/blob/main/docs/jfr-events.md"
          + "#high-volume-recordings-jfr-buffer-tuning";

  private RecordingNotice() {}

  /**
   * The notice for {@code model}, or {@code null} when there is nothing to say: no {@code missing}
   * counts, or all of them zero.
   */
  public static String text(PluginTraceModel model) {
    var missing = model.missing();
    if (missing == null) {
      return null;
    }
    var parts = new ArrayList<String>();
    if (missing.anyMissing()) {
      var items = new ArrayList<String>();
      if (missing.tasksWithoutCompletionInClosedScopes() > 0) {
        items.add(
            "tasks with no completion event although their scope closed: "
                + missing.tasksWithoutCompletionInClosedScopes());
      }
      if (missing.completionsWithoutFork() > 0) {
        items.add(
            "completion events with no TaskForked event: " + missing.completionsWithoutFork());
      }
      if (missing.scopesWithoutOpen() > 0) {
        items.add(
            "scopes with no ScopeOpened event: "
                + missing.scopesWithoutOpen()
                + ", holding "
                + missing.eventsWithoutOpen()
                + " events");
      }
      if (!items.isEmpty()) {
        parts.add("Events are missing from this recording (" + String.join("; ", items) + ").");
      }
    }
    if (missing.anyUnfinished()) {
      parts.add(
          "Some scopes had not finished when the recording ended (scopes with no close event: "
              + missing.scopesWithoutClose()
              + "; tasks in them with no completion event: "
              + missing.tasksWithoutCompletionInOpenScopes()
              + ").");
    }
    return parts.isEmpty() ? null : String.join(" ", parts);
  }
}
