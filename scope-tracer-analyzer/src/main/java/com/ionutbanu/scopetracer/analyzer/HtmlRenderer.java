package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.displayThread;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.escape;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;

import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;

/**
 * Renders a {@link TraceModel} as a self-contained HTML report, one of two pages.
 *
 * <p>A <b>run</b> is a root scope (one with no parent in the model) and every scope under it.
 *
 * <p>A model of 1 to 12 runs gets the <b>run view</b>, whatever its number of scopes. It shows one
 * run at a time, with a headline that says what happened, the steps that led there, a diagram, a
 * clock and the exact numbers of every scope and task.
 *
 * <p>A model of more runs gets the <b>overview</b>: the kinds of run it has, how long they take,
 * what sets their time, whether cancelling worked and which runs went differently, each run opening
 * as in the run view. Above {@code maxScopes} scopes it still counts every run, but holds only a
 * selection of them.
 *
 * <p>Scopes in no run (one on a parent loop, or a second one with the same id, which no recording
 * gives) are not drawn, and a notice says how many. A model with no run at all, which a recording
 * with no scopes gives too, gets a small page that says so, with no script.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * String html = HtmlRenderer.render(model);
 * Files.writeString(Path.of("report.html"), html);
 * }</pre>
 */
public final class HtmlRenderer {

  static final String COLOR_SUCCESS = "#4caf50";
  static final String COLOR_CRITICAL_STROKE = "#d97706";
  static final String COLOR_FAILED = "#e53935";
  static final String COLOR_CANCELLED = "#fb8c00";
  static final String COLOR_INCOMPLETE = "#9e9e9e";
  static final String COLOR_SCOPE_BAR = "#1565c0";

  private HtmlRenderer() {}

  /**
   * A rendered report and how much of the recording it holds.
   *
   * <pre>{@code
   * var report = HtmlRenderer.report(model);
   * Files.writeString(Path.of("report.html"), report.html());
   * if (report.condensed()) {
   *   System.out.println(report.heldRuns() + " of " + report.runs() + " runs can be opened");
   * }
   * }</pre>
   *
   * @param html the full HTML document.
   * @param runs how many runs the model has.
   * @param heldRuns how many of them the document holds.
   */
  public record Report(String html, int runs, int heldRuns) {

    /** Whether the document leaves runs out, and says so in a notice. */
    public boolean condensed() {
      return heldRuns < runs;
    }
  }

  /**
   * Renders the trace model as a self-contained HTML document. The document contains inline CSS,
   * SVG, and JavaScript; no external resources are referenced.
   *
   * @param model the trace to render; must not be {@code null}.
   * @return the full HTML document as a string.
   * @throws IllegalArgumentException when one scope of the model has two tasks with the same {@code
   *     taskId}, which a model parsed from a recording never has.
   */
  public static String render(TraceModel model) {
    return report(model).html();
  }

  /**
   * The number of scopes up to which the report of a recording of more than 12 runs holds every run
   * (#117). With more scopes it holds a selection of the runs. A recording of 12 runs or fewer is
   * always drawn whole. {@link #render(TraceModel)} and the agent's report at exit use it.
   */
  public static final int DEFAULT_MAX_SCOPES = 2000;

  /**
   * A {@code maxScopes} with which the report holds every run, however many scopes there are. It
   * only matters above 12 runs, as any limit does.
   */
  public static final int UNLIMITED = Integer.MAX_VALUE;

  /**
   * {@link #render(TraceModel)} with the threshold past which a task that kept running after its
   * scope was cancelled is marked slow (#251); {@code render(model)} uses 100 ms. The marker is the
   * text {@code slow} in the task's Outcome cell and bar title. A task with no completion in a
   * cancelled scope with no close is measured to {@link TraceModel#recordingEnd()}, and its text
   * says {@code still running at least}.
   *
   * @param model the trace to render; must not be {@code null}.
   * @param slowCancel a task is slow when its time after cancel is greater than this; must not be
   *     {@code null}.
   * @return the full HTML document as a string.
   * @throws IllegalArgumentException when one scope of the model has two tasks with the same {@code
   *     taskId}, which a model parsed from a recording never has.
   */
  public static String render(TraceModel model, Duration slowCancel) {
    return render(model, slowCancel, DEFAULT_MAX_SCOPES);
  }

  /**
   * {@link #render(TraceModel, Duration)} with the number of scopes ({@code model.scopes().size()},
   * nested ones included) above which the overview has no embedded trace or export button and holds
   * at most {@value RunSelection#PROBLEMS} runs with a problem and the {@value
   * RunSelection#SLOWEST} slowest others (#117). A notice then says how many it leaves out. The
   * limit changes nothing for a model of 12 runs or fewer.
   *
   * @param model the trace to render; must not be {@code null}.
   * @param slowCancel see {@link #render(TraceModel, Duration)}.
   * @param maxScopes the limit, at least 1.
   * @return the full HTML document as a string.
   * @throws IllegalArgumentException when {@code maxScopes} is less than 1, or when one scope of
   *     the model has two tasks with the same {@code taskId}, which a model parsed from a recording
   *     never has.
   */
  public static String render(TraceModel model, Duration slowCancel, int maxScopes) {
    return report(model, slowCancel, maxScopes).html();
  }

  /**
   * {@link #render(TraceModel)} with what the page leaves out.
   *
   * @param model the trace to render; must not be {@code null}.
   * @return the document and how many of the runs it holds.
   * @throws IllegalArgumentException when one scope of the model has two tasks with the same {@code
   *     taskId}, which a model parsed from a recording never has.
   */
  public static Report report(TraceModel model) {
    return report(model, SlowCancel.DEFAULT_THRESHOLD, DEFAULT_MAX_SCOPES);
  }

  /**
   * {@link #render(TraceModel, Duration, int)} with what the page leaves out.
   *
   * @param model the trace to render; must not be {@code null}.
   * @param slowCancel see {@link #render(TraceModel, Duration)}.
   * @param maxScopes see {@link #render(TraceModel, Duration, int)}.
   * @return the document and how many of the runs it holds.
   * @throws IllegalArgumentException when {@code maxScopes} is less than 1, or when one scope of
   *     the model has two tasks with the same {@code taskId}, which a model parsed from a recording
   *     never has.
   */
  public static Report report(TraceModel model, Duration slowCancel, int maxScopes) {
    if (maxScopes < 1) throw new IllegalArgumentException("maxScopes must be at least 1");
    requireDistinctTaskIds(model);
    var runs = Run.of(model);
    if (runs.size() > RunPage.MAX_RUNS) {
      return OverviewPage.render(model, runs, slowCancel, maxScopes);
    }
    String html =
        runs.isEmpty() ? NoRunPage.render(model) : RunPage.render(model, runs, slowCancel);
    return new Report(SvgText.wellFormed(html), runs.size(), runs.size());
  }

  /** Tasks are found by their id within their scope, so a scope cannot hold one id twice. */
  private static void requireDistinctTaskIds(TraceModel model) {
    for (var scope : model.scopes()) {
      var ids = new HashSet<Long>();
      for (var task : scope.tasks()) {
        if (!ids.add(task.taskId())) {
          throw new IllegalArgumentException(
              "scope "
                  + scope.name()
                  + " (scopeId "
                  + scope.scopeId()
                  + ") has two tasks with taskId "
                  + task.taskId());
        }
      }
    }
  }

  // ── Shared by the clock and the exact numbers ──────────────────────────────────────────────────

  /**
   * The task outlined as the scope's critical path, or {@code -1}: {@link #lastToFinish}, unless
   * the recording cannot say which answer {@code join()} took ({@link #answerUnknown}).
   */
  static long criticalTaskId(ScopeRecord scope) {
    return answerUnknown(scope) ? -1L : lastToFinish(scope);
  }

  /**
   * Whether {@code scope} is an {@code anySuccessfulOrThrow} one with several successes and no
   * recorded cancel (#396): the first success answered {@code join()}, which need not be the last
   * to finish, and the recording does not say which it was.
   */
  static boolean answerUnknown(ScopeRecord scope) {
    return JoinThrow.ANY_SUCCESSFUL.equals(scope.joiner())
        && scope.tasks().size() > 1
        && lastToFinish(scope) != -1;
  }

  /**
   * The latest-completing task of a scope where every task succeeded and has a completion time, or
   * {@code -1}. Never of a scope its joiner cancelled (the last task to finish there is not what
   * the scope waited for) or one with no {@code ScopeClosed}, where missing data turns highlighting
   * off. Nor of one whose {@code join()} found the deadline passed, was interrupted or was never
   * called (#399): it did not wait for the last task.
   */
  private static long lastToFinish(ScopeRecord scope) {
    boolean allSucceeded =
        scope.closeTime() != null
            && scope.cancelTime() == null
            && !JoinThrow.deadlinePassed(scope)
            && !JoinThrow.ownerEnded(scope)
            && !scope.tasks().isEmpty()
            && scope.tasks().stream()
                .allMatch(
                    t -> t.outcome() instanceof TaskOutcome.Success && t.completionTime() != null);
    return allSucceeded
        ? scope.tasks().stream()
            .max(Comparator.comparing(TaskRecord::completionTime))
            .map(TaskRecord::taskId)
            .orElse(-1L)
        : -1L;
  }

  /**
   * The text of a task bar's {@code <title>}, escaped: id, name, thread, outcome (with {@code
   * cancelled ← #N}), the critical-path delta and the after-cancel text.
   */
  static String taskBarTitle(
      ScopeRecord scope,
      TaskRecord task,
      long criticalTaskId,
      long cancellingTaskId,
      SlowCancel.Context slowContext) {
    boolean isCritical = task.taskId() == criticalTaskId;
    String criticalDelta =
        isCritical && task.completionTime() != null
            ? formatDuration(Duration.between(scope.openTime(), task.completionTime()))
            : null;
    var afterCancel = SlowCancel.note(scope, task, slowContext);
    long triggerId = cancelledBy(scope.cancelTime(), cancellingTaskId, task);
    String tooltipName =
        (task.taskName() != null && !task.taskName().isBlank())
            ? " | " + escape(task.taskName())
            : "";
    return "task "
        + task.taskId()
        + tooltipName
        + " | "
        + escape(displayThread(task.threadName(), task.threadId()))
        + " | "
        + outcomeTooltip(
            task.outcome(),
            triggerId,
            isCritical,
            criticalDelta,
            neverStarted(task, cancellingTaskId))
        + (afterCancel == null ? "" : " · " + afterCancel.text())
        + (afterCancel != null && afterCancel.slow() ? " · slow" : "");
  }

  /**
   * The text of a scope lifetime bar's {@code <title>}, escaped: its name and {@link
   * #scopeDuration}, then {@code | joiner: <name>} when the scope has a joiner (#278).
   */
  static String scopeBarTitle(ScopeRecord scope) {
    return escape(scope.name())
        + " | "
        + scopeDuration(scope)
        + (scope.joiner() == null ? "" : " | joiner: " + escape(scope.joiner()));
  }

  /** How long the scope was open, or {@code no close recorded} (#412). */
  static String scopeDuration(ScopeRecord scope) {
    return scope.closeTime() == null
        ? "no close recorded"
        : formatDuration(Duration.between(scope.openTime(), scope.closeTime()));
  }

  static long scopeTimelineNs(ScopeRecord scope) {
    var closeTime = scope.closeTime() != null ? scope.closeTime() : scope.openTime();
    return Math.max(Duration.between(scope.openTime(), closeTime).toNanos(), 1L);
  }

  /**
   * Whether the scope's timeout falls within its drawn timeline of {@code scopeDurationNs}: it has
   * a positive timeout no later than the end of that timeline.
   */
  static boolean drawsDeadline(ScopeRecord scope, long scopeDurationNs) {
    var timeout = scope.timeout();
    return timeout != null
        && !timeout.isZero()
        && scopeDurationNs > 0
        && timeout.compareTo(Duration.ofNanos(scopeDurationNs)) <= 0;
  }

  /** The text of a deadline marker's {@code <title>}: {@code deadline +<timeout>}. */
  static String deadlineMarkerTitle(ScopeRecord scope) {
    return "deadline +" + formatDuration(scope.timeout());
  }

  /** The text of a cancel marker's {@code <title>}; the scope must have a {@code cancelTime}. */
  static String cancelMarkerTitle(ScopeRecord scope) {
    return "scope cancelled +"
        + formatDuration(Duration.between(scope.openTime(), scope.cancelTime()))
        + causeSuffix(scope);
  }

  /**
   * {@code " (<cause text>)"} for a scope the JDK cancelled in {@code close()} (#250), escaped; the
   * empty string for a joiner's cancel, an unknown cause and no cause.
   */
  static String causeSuffix(ScopeRecord scope) {
    String text = CancelCause.text(scope.cancelCause());
    return text == null ? "" : " (" + escape(text) + ")";
  }

  // ── Outcome helpers ──────────────────────────────────────────────────────────

  /**
   * Returns the outcome of a scope as a lowercase string for {@code data-outcome}, the summary
   * counts and the repeated-scopes section. A scope with no {@code closeTime} is {@code incomplete}
   * (it had not finished, or its {@code ScopeClosed} was dropped), whatever its tasks did. An
   * {@code anySuccessfulOrThrow} scope that got its answer ({@link
   * RunVerdict#answered(ScopeRecord)}) is {@code success}, although its other tasks failed or were
   * cancelled (#383). Otherwise the worst task: {@code failed}, then {@code cancelled}, then {@code
   * success} when every task succeeded. A closed scope with a {@code cancelTime} whose every
   * non-success task never started ({@link ScopeRecord#neverStarted(TaskRecord)}) is {@code
   * cancelled}; any other task without an outcome leaves it {@code incomplete}.
   *
   * <p>Never {@code success} against what the recording says {@code join()} did (#399): such a
   * scope is {@code failed} when it threw or found the deadline passed, and {@code cancelled} when
   * it was interrupted or never called.
   */
  static String scopeOutcome(ScopeRecord scope) {
    String outcome = outcomeOfTasks(scope);
    var join = scope.join();
    if (join == null || !"success".equals(outcome)) return outcome;
    if (join.threw() || join.timedOut()) return "failed";
    return join.incomplete() ? "cancelled" : outcome;
  }

  private static String outcomeOfTasks(ScopeRecord scope) {
    if (scope.closeTime() == null || scope.tasks().isEmpty()) return "incomplete";
    if (RunVerdict.answered(scope)) return "success";
    if (scope.tasks().stream().anyMatch(t -> t.outcome() instanceof TaskOutcome.Failed))
      return "failed";
    if (scope.tasks().stream().anyMatch(t -> t.outcome() instanceof TaskOutcome.Cancelled))
      return "cancelled";
    if (scope.tasks().stream().allMatch(t -> t.outcome() instanceof TaskOutcome.Success))
      return "success";
    if (scope.cancelTime() != null
        && scope.tasks().stream()
            .filter(t -> !(t.outcome() instanceof TaskOutcome.Success))
            .allMatch(scope::neverStarted)) {
      return "cancelled";
    }
    return "incomplete";
  }

  /**
   * The task whose completion made the scope's {@code Joiner} cancel it, or {@code -1} when the
   * recording does not say. It is the task of this scope that completed on the thread that emitted
   * the scope's earliest {@code ScopeCancelled} ({@link ScopeRecord#cancelThreadId()}), at or
   * before {@code cancelTime}: both producers emit that event on the thread that called the joiner,
   * which for {@code onComplete} is the thread of the task that just completed. Exactly one task
   * must match. A joiner's cancel on the owner's thread was asked for in {@code onFork}: the task
   * is then the fork that never started ({@link ScopeRecord#cancelledByItsOwnFork}), which has no
   * completion (#267). There is none when the scope has no {@code cancelTime} or no known cancel
   * thread, when that fork cannot be identified (scope not closed, its latest fork has a
   * completion), for a cancel whose cause is not the joiner's ({@code owner-interrupted}, {@code
   * close} or one this version does not know, #250, committed on the owner's thread, which for a
   * nested scope is a task thread of its parent), or when the completing task's completion event is
   * not in the recording. Only the scope's own tasks are considered, so a task of a parent or a
   * child scope is never named. Timestamps alone never decide it: JFR order across threads is not
   * time order.
   */
  static long cancellingTaskId(ScopeRecord scope) {
    var cancelTime = scope.cancelTime();
    var cancelThreadId = scope.cancelThreadId();
    if (cancelTime == null || cancelThreadId == null || cancelThreadId < 0) return -1L;
    // only a joiner's cancel is made by a task's completion: never for a close() cause (#250)
    if (!CancelCause.isJoiner(scope.cancelCause())) return -1L;
    if (cancelThreadId == scope.ownerThreadId()) {
      // asked for in onFork: no task of the scope completes on the owner's thread (#267)
      return scope.tasks().stream()
          .filter(scope::cancelledByItsOwnFork)
          .mapToLong(TaskRecord::taskId)
          .findFirst()
          .orElse(-1L);
    }
    long found = -1L;
    int matches = 0;
    for (var task : scope.tasks()) {
      if (task.threadId() == cancelThreadId
          && task.completionTime() != null
          && !task.completionTime().isAfter(cancelTime)) {
        found = task.taskId();
        matches++;
      }
    }
    return matches == 1 ? found : -1L;
  }

  /** Text of the fork whose own {@code onFork} cancelled its scope: it has no outcome (#267). */
  static final String NEVER_STARTED = "never started: its fork cancelled the scope";

  /** Whether {@code task} is the scope's cancelling task and has no completion (#267). */
  static boolean neverStarted(TaskRecord task, long cancellingTaskId) {
    return task.taskId() == cancellingTaskId && task.completionTime() == null;
  }

  /**
   * The task a cancelled task is shown as cancelled by ({@code cancelled ← #N}), or {@code -1} for
   * plain {@code cancelled}: the scope's cancelling task, for a cancelled task that completed at or
   * after {@code cancelTime}. A task that ended by its own {@code InterruptedException} before the
   * joiner cancelled the scope was not cancelled by it, and the cancelling task is never shown as
   * cancelled by itself (a task that threw its own {@code InterruptedException} is recorded as
   * cancelled, and its completion can tie with {@code cancelTime}).
   */
  static long cancelledBy(Instant cancelTime, long cancellingTaskId, TaskRecord task) {
    if (cancellingTaskId < 0
        || task.taskId() == cancellingTaskId
        || cancelTime == null
        || !(task.outcome() instanceof TaskOutcome.Cancelled)
        || task.completionTime() == null
        || task.completionTime().isBefore(cancelTime)) {
      return -1L;
    }
    return cancellingTaskId;
  }

  static String outcomeColor(TaskOutcome outcome) {
    if (outcome == null) return COLOR_INCOMPLETE;
    return switch (outcome) {
      case TaskOutcome.Success s -> COLOR_SUCCESS;
      case TaskOutcome.Failed f -> COLOR_FAILED;
      case TaskOutcome.Cancelled c -> COLOR_CANCELLED;
    };
  }

  private static String outcomeTooltip(
      TaskOutcome outcome,
      long triggerId,
      boolean isCritical,
      String criticalDelta,
      boolean neverStarted) {
    if (outcome == null) return neverStarted ? NEVER_STARTED : "incomplete";
    String base =
        switch (outcome) {
          case TaskOutcome.Success s -> "success";
          case TaskOutcome.Failed f -> "failed: " + escape(failedLabel(f));
          case TaskOutcome.Cancelled c ->
              triggerId >= 0 ? "cancelled ← #" + triggerId : "cancelled";
        };
    if (isCritical && criticalDelta != null) base += " · critical path +" + criticalDelta;
    return base;
  }

  /**
   * Returns the display label for a failed outcome: {@code "ClassName"} when no message is present,
   * or {@code "ClassName: message"} when one is available. Both parts are returned unescaped;
   * callers that embed the result in HTML must pass it through {@link #escape(String)}.
   */
  static String failedLabel(TaskOutcome.Failed f) {
    var msg = f.exceptionMessage();
    return (msg != null && !msg.isBlank()) ? f.exceptionType() + ": " + msg : f.exceptionType();
  }

  /**
   * The JSON embedded as the {@code trace-data} element: {@link TraceModelJson#toJson}'s, with
   * every {@code <} written as the JSON escape for U+003C (backslash, {@code u003c}). Inside a
   * {@code <script>} the HTML parser reacts to {@code </script} and to {@code <!--}, and a string
   * from the recording could contain either; with no {@code <} left, none can close the element
   * early or keep it open past its end. {@code JSON.parse} reads the escape back as {@code <}, so
   * the value is unchanged (#265). {@code slowCancel} is the one the page is rendered with, so the
   * two agree.
   */
  static String embeddedJson(TraceModel model, Duration slowCancel) {
    return TraceModelJson.toJson(model, slowCancel).replace("<", "\\u003c");
  }
}
