package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;

import com.ionutbanu.scopetracer.analyzer.RunStory.Step;
import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the cause diagram and the clock both write about a task of one run: its label and what
 * happened to it, in the same words.
 *
 * <p>Nothing is attributed here. The cancelling task, a rethrow and a task that kept running are
 * those of the {@link RunStory} steps and the root cause is {@link RunFacts#rootCause}, so the
 * limits are theirs.
 */
final class TaskWords {

  /** Task ids are only unique within one scope. */
  record TaskKey(long scopeId, long taskId) {}

  /**
   * What happened to a task.
   *
   * @param css the class that colours it.
   */
  record State(String text, String css) {}

  static final String NEVER_STARTED = "never started";

  private final SlowCancel.Context context;
  private final Map<Long, Step> cancels = new HashMap<>();
  private final Map<TaskKey, Step> rethrown = new HashMap<>();
  private final Set<TaskKey> ignored = new HashSet<>();

  /** {@code null} when there is none or the run did not fail. */
  private final TaskKey rootCause;

  /**
   * @param steps the run's {@link RunStory}, made with {@code context}.
   */
  TaskWords(Run run, List<Step> steps, SlowCancel.Context context) {
    this.context = context;
    for (var s : steps) {
      var task = new TaskKey(s.scopeId(), s.taskId());
      switch (s.kind()) {
        case CANCELLED -> cancels.put(s.scopeId(), s);
        case RETHROWN -> rethrown.put(task, s);
        case IGNORED_CANCEL -> ignored.add(task);
        case OPENED, OPENED_NESTED, FAILED, SET_TIME, CLOSED -> {}
      }
    }
    rootCause =
        switch (RunVerdict.of(run, run.root())) {
          case FAILED, FAILED_WITHOUT_THROWING, FAILED_THROW_UNKNOWN, TIMED_OUT ->
              RunFacts.rootCause(run)
                  .map(t -> new TaskKey(t.scope().scopeId(), t.task().taskId()))
                  .orElse(null);
          case SUCCEEDED, CANCELLED, CANCELLED_CAUSE_UNKNOWN, UNFINISHED -> null;
        };
  }

  /** The scope's {@code CANCELLED} step, or {@code null}. */
  Step cancelled(ScopeRecord scope) {
    return cancels.get(scope.scopeId());
  }

  /** The task's {@code RETHROWN} step, or {@code null}. */
  Step rethrown(ScopeRecord scope, TaskRecord task) {
    return rethrown.get(new TaskKey(scope.scopeId(), task.taskId()));
  }

  /** The task the scope's {@code CANCELLED} step names, or -1. */
  long cancellingTaskId(ScopeRecord scope) {
    var step = cancelled(scope);
    return step == null ? -1 : step.causeTaskId();
  }

  /** {@link #cancellingTaskId} if it cancelled {@code task}, or -1. */
  long cancelledBy(ScopeRecord scope, TaskRecord task) {
    return HtmlRenderer.cancelledBy(scope.cancelTime(), cancellingTaskId(scope), task);
  }

  /**
   * The task that is said to have finished last, or -1: there are several, and the joiner waits for
   * all of them. The same for every task of a scope, and slow enough to be asked for once.
   */
  static long finishedLast(ScopeRecord scope) {
    return scope.tasks().size() < 2 || JoinThrow.ANY_SUCCESSFUL.equals(scope.joiner())
        ? -1
        : HtmlRenderer.criticalTaskId(scope);
  }

  /**
   * @param finishedLast {@link #finishedLast} of {@code scope}.
   */
  State state(ScopeRecord scope, TaskRecord task, long finishedLast) {
    var key = new TaskKey(scope.scopeId(), task.taskId());
    if (ignored.contains(key)) {
      var note = SlowCancel.note(scope, task, context);
      return new State(
          "kept running " + (note.stillRunning() ? "at least " : "") + formatDuration(note.after()),
          "ignored");
    }
    if (scope.neverStarted(task)) return new State(NEVER_STARTED, "unknown");
    boolean late = RunFacts.afterCancel(scope, task);
    return switch (task.outcome()) {
      case null -> new State("no end recorded", "unknown");
      case TaskOutcome.Failed f -> {
        String more = late ? " after the cancel" : "";
        if (rethrown.containsKey(key)) more = " (rethrown)";
        if (key.equals(rootCause)) more = " (root cause)";
        yield new State("failed" + more, "failed");
      }
      case TaskOutcome.Cancelled c -> {
        long by = cancelledBy(scope, task);
        yield new State(by == -1 ? "cancelled" : "cancelled ← #" + by, "cancelled");
      }
      case TaskOutcome.Success s -> {
        if (late) yield new State("success after the cancel", "success");
        yield task.taskId() == finishedLast
            ? new State("success, finished last", "critical")
            : new State("success", "success");
      }
    };
  }

  /**
   * How the owner's {@code close()} cancelled the scope, or {@code null}. A deadline is left out:
   * the scope's verdict says it.
   */
  static String ownersCancel(ScopeRecord scope) {
    return ScopeCancelledEvent.CAUSE_TIMEOUT.equals(scope.cancelCause())
        ? null
        : CancelCause.text(scope.cancelCause());
  }

  /** {@code #N label}, or {@code task #N}, unescaped, the label cut to {@code max} characters. */
  static String label(TaskRecord task, int max) {
    String number = "#" + task.taskId();
    if (unnamed(task)) return "task " + number;
    String name = SvgText.clean(RunWords.shortName(task));
    return number + " " + SvgText.cut(name, max - number.length() - 1);
  }

  /** {@code #N} and the whole name, unescaped. */
  static String title(TaskRecord task) {
    return "#" + task.taskId() + (unnamed(task) ? "" : " " + task.taskName());
  }

  static boolean unnamed(TaskRecord task) {
    return task.taskName() == null || task.taskName().isBlank();
  }
}
