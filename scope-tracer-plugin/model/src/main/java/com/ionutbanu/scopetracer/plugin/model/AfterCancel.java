package com.ionutbanu.scopetracer.plugin.model;

import java.time.Duration;

/**
 * The "Tasks" view's texts for a scope its joiner cancelled (#65), the plugin's counterpart of the
 * HTML report's: when the scope was cancelled, and how long after that each task still running then
 * ended, and how. Milliseconds are {@link Duration#toMillis()}, as the view writes every duration.
 *
 * <p>A task was running at cancellation when it was forked at or before the scope's {@code
 * cancelTime} {@code C} and completed strictly after it. A task that completed at {@code C}, was
 * forked after it, or has no completion gets no text.
 */
public final class AfterCancel {

  private AfterCancel() {}

  /**
   * {@code cancelled +<ms>ms}, {@code C} from the scope's open; {@code null} when the scope has no
   * {@code cancelTime} (or no {@code openTime}).
   */
  public static String scope(PluginScopeRecord scope) {
    if (scope.cancelTime() == null || scope.openTime() == null) {
      return null;
    }
    return "cancelled +" + Duration.between(scope.openTime(), scope.cancelTime()).toMillis() + "ms";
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
