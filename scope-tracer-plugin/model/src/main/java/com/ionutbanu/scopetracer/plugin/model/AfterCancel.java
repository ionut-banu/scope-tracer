package com.ionutbanu.scopetracer.plugin.model;

import java.time.Duration;

/**
 * The "Tasks" view's texts for a cancelled scope (#65, #250), the plugin's counterpart of the HTML
 * report's: when the scope was cancelled, and how long after that each task still running then
 * ended, and how. Milliseconds are {@link Duration#toMillis()}, as the view writes every duration.
 *
 * <p>A task was running at cancellation when it was forked at or before the scope's {@code
 * cancelTime} {@code C} and completed strictly after it. A task that completed at {@code C}, was
 * forked after it, or has no completion gets no text.
 */
public final class AfterCancel {

  /** What the cause {@code owner-interrupted} reads as (#250), as in the HTML report. */
  public static final String OWNER_INTERRUPTED_TEXT = "close() after interrupted join()";

  /** What the cause {@code close} reads as (#250), as in the HTML report. */
  public static final String CLOSE_TEXT = "close() before join()";

  private AfterCancel() {}

  /**
   * The text of a scope's cancel cause (#250): {@value #OWNER_INTERRUPTED_TEXT} for {@code
   * owner-interrupted}, {@value #CLOSE_TEXT} for {@code close}; {@code null} for {@code joiner}, no
   * cause, and a value this version does not know.
   */
  public static String causeText(String cancelCause) {
    if (cancelCause == null) {
      return null;
    }
    return switch (cancelCause) {
      case "owner-interrupted" -> OWNER_INTERRUPTED_TEXT;
      case "close" -> CLOSE_TEXT;
      default -> null;
    };
  }

  /**
   * {@code cancelled +<ms>ms}, {@code C} from the scope's open, followed by the cause's text in
   * parentheses when it has one ({@code cancelled +12ms (close() before join())}, #250); {@code
   * null} when the scope has no {@code cancelTime} (or no {@code openTime}).
   */
  public static String scope(PluginScopeRecord scope) {
    if (scope.cancelTime() == null || scope.openTime() == null) {
      return null;
    }
    String text =
        "cancelled +" + Duration.between(scope.openTime(), scope.cancelTime()).toMillis() + "ms";
    String cause = causeText(scope.cancelCause());
    return cause == null ? text : text + " (" + cause + ")";
  }

  /**
   * {@code stopped +<ms>ms after cancel} for a cancelled task, {@code returned ...} for a success
   * and {@code threw ...} for a failure, the time from {@code C} to its completion; {@code null}
   * when the scope has no {@code cancelTime} or the task was not running at it.
   */
  public static String task(PluginScopeRecord scope, PluginTaskRecord task) {
    var cancelTime = scope.cancelTime();
    if (cancelTime == null
        || task.outcome() == null
        || task.forkTime() == null
        || task.completionTime() == null
        || task.forkTime().isAfter(cancelTime)
        || !task.completionTime().isAfter(cancelTime)) {
      return null;
    }
    String verb =
        switch (task.outcome()) {
          case PluginTaskOutcome.Cancelled c -> "stopped";
          case PluginTaskOutcome.Success s -> "returned";
          case PluginTaskOutcome.Failed f -> "threw";
        };
    return verb
        + " +"
        + Duration.between(cancelTime, task.completionTime()).toMillis()
        + "ms after cancel";
  }
}
