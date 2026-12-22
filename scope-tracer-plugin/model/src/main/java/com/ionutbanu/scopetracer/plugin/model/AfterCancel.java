package com.ionutbanu.scopetracer.plugin.model;

import java.time.Duration;
import java.time.Instant;

/**
 * The "Tasks" view's texts for a cancelled scope (#65, #250), the plugin's counterpart of the HTML
 * report's: when the scope was cancelled, and how long after that each task still running then
 * ended, and how. Milliseconds are {@link Duration#toMillis()}, as the view writes every duration.
 *
 * <p>A task was running at cancellation when it was forked at or before the scope's {@code
 * cancelTime} {@code C} and completed strictly after it. A task that completed at {@code C}, was
 * forked after it, or has no completion gets no text, except a task with no completion in a scope
 * with no {@code closeTime}, measured to the recording's end as a lower bound (#251): {@code still
 * running at least +<ms>ms after cancel}. A task is slow (#251) when its time after cancel is
 * greater than {@link #SLOW_THRESHOLD}, and its text then ends with {@value #SLOW_SUFFIX}.
 */
public final class AfterCancel {

  /** What the cause {@code owner-interrupted} reads as (#250), as in the HTML report. */
  public static final String OWNER_INTERRUPTED_TEXT = "close() after interrupted join()";

  /** What the cause {@code close} reads as (#250), as in the HTML report. */
  public static final String CLOSE_TEXT = "close() before join()";

  /** What the cause {@code timeout} reads as (#66), as in the HTML report. */
  public static final String TIMEOUT_TEXT = "timed out";

  /**
   * A task is slow when it kept running longer than this, 100 ms, after the cancellation (#251).
   */
  public static final Duration SLOW_THRESHOLD = Duration.ofMillis(100);

  /** What a slow task's text ends with. */
  public static final String SLOW_SUFFIX = " (slow)";

  private AfterCancel() {}

  /**
   * The text of a scope's cancel cause (#250): {@value #OWNER_INTERRUPTED_TEXT} for {@code
   * owner-interrupted}, {@value #CLOSE_TEXT} for {@code close}, {@value #TIMEOUT_TEXT} for {@code
   * timeout}; {@code null} for {@code joiner}, no cause, and a value this version does not know.
   */
  public static String causeText(String cancelCause) {
    if (cancelCause == null) {
      return null;
    }
    return switch (cancelCause) {
      case "owner-interrupted" -> OWNER_INTERRUPTED_TEXT;
      case "close" -> CLOSE_TEXT;
      case "timeout" -> TIMEOUT_TEXT;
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
   * {@link #task(PluginScopeRecord, PluginTaskRecord, Instant)} with no known recording end: a task
   * with no completion gets no text.
   */
  public static String task(PluginScopeRecord scope, PluginTaskRecord task) {
    return task(scope, task, null);
  }

  /**
   * {@code stopped +<ms>ms after cancel} for a cancelled task, {@code returned ...} for a success
   * and {@code threw ...} for a failure, the time from {@code C} to its completion; {@code still
   * running at least +<ms>ms after cancel} for a task with no completion in a scope with no {@code
   * closeTime}, the time from {@code C} to {@code recordingEnd}; each followed by {@value
   * #SLOW_SUFFIX} when that time is greater than {@link #SLOW_THRESHOLD}. {@code null} when the
   * scope has no {@code cancelTime}, the task was not running at it, or the time is a lower bound
   * and the scope has a {@code closeTime} or {@code recordingEnd} is {@code null} or not after
   * {@code C}.
   */
  public static String task(PluginScopeRecord scope, PluginTaskRecord task, Instant recordingEnd) {
    var cancelTime = scope.cancelTime();
    if (cancelTime == null || task.forkTime() == null || task.forkTime().isAfter(cancelTime)) {
      return null;
    }
    if (task.completionTime() == null) {
      if (scope.closeTime() != null || recordingEnd == null || !recordingEnd.isAfter(cancelTime)) {
        return null;
      }
      return text("still running at least", Duration.between(cancelTime, recordingEnd));
    }
    if (task.outcome() == null || !task.completionTime().isAfter(cancelTime)) {
      return null;
    }
    String verb =
        switch (task.outcome()) {
          case PluginTaskOutcome.Cancelled c -> "stopped";
          case PluginTaskOutcome.Success s -> "returned";
          case PluginTaskOutcome.Failed f -> "threw";
        };
    return text(verb, Duration.between(cancelTime, task.completionTime()));
  }

  private static String text(String verb, Duration after) {
    return verb
        + " +"
        + after.toMillis()
        + "ms after cancel"
        + (after.compareTo(SLOW_THRESHOLD) > 0 ? SLOW_SUFFIX : "");
  }
}
