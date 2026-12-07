package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What the report and the CLI say about a task that kept running after its scope was cancelled
 * (#65), and which of them are slow (#251): the one place for the rule, so the detail view, the
 * tree view and the CLI's summary line cannot disagree.
 *
 * <p>A task was running at the cancellation when it was forked at or before the scope's {@code
 * cancelTime} {@code C}. If it has a completion strictly after {@code C}, its time after cancel is
 * the time from {@code C} to the completion. If it has none, its scope has no {@code closeTime} and
 * the recording ends after {@code C}, it was still running when the recording was written, or its
 * completion was dropped: the time is then a lower bound, from {@code C} to the recording's end. It
 * is slow when that time is greater than the threshold.
 *
 * <pre>{@code
 * var context = new SlowCancel.Context(model.recordingEnd(), SlowCancel.DEFAULT_THRESHOLD);
 * SlowCancel.Note note = SlowCancel.note(scope, task, context);
 * if (note != null && note.slow()) System.out.println(note.text());
 * }</pre>
 */
final class SlowCancel {

  /** The threshold when {@code --slow-cancel} is not given: one second. */
  static final Duration DEFAULT_THRESHOLD = Duration.ofSeconds(1);

  /** {@code <digits><ns|us|ms|s|m|h|d>}; the unit is required and lower case, as in JFR. */
  private static final Pattern DURATION = Pattern.compile("(\\d+)(ns|us|ms|s|m|h|d)");

  private SlowCancel() {}

  /**
   * What a note is measured against.
   *
   * @param recordingEnd the recording's end ({@link TraceModel#recordingEnd()}), or {@code null}
   *     when unknown, which gives a task with no completion no note.
   * @param threshold a task is slow when its time after cancel is greater than this.
   */
  record Context(Instant recordingEnd, Duration threshold) {

    /** The model's recording end and the default threshold. */
    static Context of(TraceModel model) {
      return new Context(model.recordingEnd(), DEFAULT_THRESHOLD);
    }
  }

  /**
   * The note for one task.
   *
   * @param text unescaped: {@code stopped +X after cancel}, {@code returned +X after cancel},
   *     {@code threw +X after cancel}, or {@code still running at least +X after cancel}.
   * @param after the time after cancel, a lower bound when {@code stillRunning}.
   * @param stillRunning whether the task has no completion and {@code after} is a lower bound.
   * @param slow whether {@code after} is greater than the threshold.
   */
  record Note(String text, Duration after, boolean stillRunning, boolean slow) {}

  /**
   * The note for {@code task} of {@code scope}, or {@code null} when the task was not running at
   * the cancellation or the recording cannot say how long it ran after it: the scope has no {@code
   * cancelTime}, the task was forked after it, completed at or before it, or has no completion and
   * the scope has a {@code closeTime} (a dropped event, or a task that never started), or the
   * recording's end is unknown or not after the cancel.
   */
  static Note note(ScopeRecord scope, TaskRecord task, Context context) {
    var cancelTime = scope.cancelTime();
    if (cancelTime == null || task.forkTime() == null || task.forkTime().isAfter(cancelTime)) {
      return null;
    }
    if (task.completionTime() == null) {
      var end = context.recordingEnd();
      if (scope.closeTime() != null || end == null || !end.isAfter(cancelTime)) return null;
      var after = Duration.between(cancelTime, end);
      return new Note(
          "still running at least +" + HtmlRenderer.formatDuration(after) + " after cancel",
          after,
          true,
          after.compareTo(context.threshold()) > 0);
    }
    if (task.outcome() == null || !task.completionTime().isAfter(cancelTime)) return null;
    String verb =
        switch (task.outcome()) {
          case TaskOutcome.Cancelled c -> "stopped";
          case TaskOutcome.Success s -> "returned";
          case TaskOutcome.Failed f -> "threw";
        };
    var after = Duration.between(cancelTime, task.completionTime());
    return new Note(
        verb + " +" + HtmlRenderer.formatDuration(after) + " after cancel",
        after,
        false,
        after.compareTo(context.threshold()) > 0);
  }

  /** One slow task, for the CLI's summary line. */
  record Slow(ScopeRecord scope, TaskRecord task, Note note) {}

  /**
   * Every slow task of {@code model}, in scope order and fork order, measured against {@code
   * threshold} and the model's recording end.
   */
  static List<Slow> slowTasks(TraceModel model, Duration threshold) {
    var context = new Context(model.recordingEnd(), threshold);
    var slow = new ArrayList<Slow>();
    for (var scope : model.scopes()) {
      if (scope.cancelTime() == null) continue;
      for (var task : scope.tasks()) {
        var note = note(scope, task, context);
        if (note != null && note.slow()) slow.add(new Slow(scope, task, note));
      }
    }
    return slow;
  }

  /**
   * A duration in JFR's syntax ({@code 500ms}, {@code 2s}, {@code 1m}; units {@code ns us ms s m h
   * d}, required, lower case).
   *
   * @return the duration, or {@code null} when {@code text} is malformed, zero, or too long to
   *     express in nanoseconds.
   */
  static Duration parseDuration(String text) {
    var m = DURATION.matcher(text);
    if (!m.matches()) return null;
    try {
      long n = Long.parseLong(m.group(1));
      Duration d =
          switch (m.group(2)) {
            case "ns" -> Duration.ofNanos(n);
            case "us" -> Duration.ofNanos(Math.multiplyExact(n, 1_000L));
            case "ms" -> Duration.ofMillis(n);
            case "s" -> Duration.ofSeconds(n);
            case "m" -> Duration.ofMinutes(n);
            case "h" -> Duration.ofHours(n);
            default -> Duration.ofDays(n);
          };
      d.toNanos(); // the report works in nanoseconds: throws for a duration that does not fit
      return d.isPositive() ? d : null;
    } catch (ArithmeticException | NumberFormatException e) {
      return null;
    }
  }
}
