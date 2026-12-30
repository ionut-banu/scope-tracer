package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.TaskWords.TaskKey;
import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * What the cancels of one kind of run did: how many runs had one and why, and how soon the tasks
 * running at the time ended. A recorded cancel is a scope with a {@code cancelTime}, at any depth.
 *
 * <p>A task that ran on for longer than the threshold is in no time here, stuck ({@link
 * RunFacts#stuck}, which {@link Finding.IgnoredCancel} reports) or only waiting on one that is: its
 * time would be that of the task below it.
 *
 * <pre>{@code
 * var facts = CancelFacts.of(kind, context);
 * System.out.println(facts.cancelledRuns() + " cancelled, the tasks within " + facts.max());
 * }</pre>
 *
 * @param cancelledRuns runs with a recorded cancel.
 * @param by those runs by cause, only the causes that occur. A run can have several, so the values
 *     are never added.
 * @param onPurpose whether there is a recorded cancel and each is a joiner's, of a scope that got
 *     its answer ({@link RunVerdict#answered}).
 * @param ended tasks running at a recorded cancel that completed within the threshold after it.
 * @param p95 the nearest-rank 95th percentile of the time those took; {@code null} under {@link
 *     #P95_FROM}.
 * @param max the longest of those times; {@code null} when there is none.
 * @param unknownEnd tasks running at a recorded cancel with no completion, other than stuck ones:
 *     it was dropped, or the recording ended first.
 * @param unrecordedRuns runs with no recorded cancel in which a task was cancelled, a deadline
 *     passed or the owner ended a scope: an older recording, or a {@code TracedScope}'s deadline.
 */
record CancelFacts(
    int cancelledRuns,
    Map<Cause, Integer> by,
    boolean onPurpose,
    int ended,
    Duration p95,
    Duration max,
    int unknownEnd,
    int unrecordedRuns) {

  /** Why a scope was cancelled. */
  enum Cause {
    JOINER,
    TIMEOUT,
    OWNER_INTERRUPTED,
    CLOSE,
    /** One this version does not know. */
    OTHER;

    private static Cause of(String cancelCause) {
      if (CancelCause.isJoiner(cancelCause)) return JOINER;
      if (ScopeCancelledEvent.CAUSE_TIMEOUT.equals(cancelCause)) return TIMEOUT;
      if (ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED.equals(cancelCause)) return OWNER_INTERRUPTED;
      if (ScopeCancelledEvent.CAUSE_CLOSE.equals(cancelCause)) return CLOSE;
      return OTHER;
    }
  }

  /** The smallest number of values a p95 is given for: under it, it is the largest of them. */
  static final int P95_FROM = 20;

  static CancelFacts of(KindSummary kind, SlowCancel.Context context) {
    int cancelledRuns = 0;
    int unrecordedRuns = 0;
    int unknownEnd = 0;
    boolean onPurpose = true;
    var by = new EnumMap<Cause, Integer>(Cause.class);
    var times = new ArrayList<Long>();
    for (var run : kind.runs()) {
      var cancelled = run.scopes().stream().filter(s -> s.cancelTime() != null).toList();
      if (cancelled.isEmpty()) {
        if (run.scopes().stream().anyMatch(CancelFacts::cancelledUnrecorded)) unrecordedRuns++;
        continue;
      }
      cancelledRuns++;
      var stuck = new HashSet<TaskKey>();
      for (var s : RunFacts.stuck(run, context)) {
        stuck.add(new TaskKey(s.scope().scopeId(), s.task().taskId()));
      }
      var causes = EnumSet.noneOf(Cause.class);
      for (var scope : cancelled) {
        var cause = Cause.of(scope.cancelCause());
        causes.add(cause);
        onPurpose &= cause == Cause.JOINER && RunVerdict.answered(scope);
        for (var task : scope.tasks()) {
          var note = SlowCancel.note(scope, task, context);
          if (note != null && !note.stillRunning() && !note.slow()) {
            times.add(note.after().toNanos());
          } else if (task.completionTime() == null
              && !task.forkTime().isAfter(scope.cancelTime())
              && !scope.neverStarted(task)
              && !stuck.contains(new TaskKey(scope.scopeId(), task.taskId()))) {
            unknownEnd++;
          }
        }
      }
      for (var cause : causes) by.merge(cause, 1, Integer::sum);
    }
    times.sort(null);
    return new CancelFacts(
        cancelledRuns,
        Collections.unmodifiableMap(by),
        onPurpose && cancelledRuns > 0,
        times.size(),
        times.size() < P95_FROM ? null : nearestRank(times, 95),
        times.isEmpty() ? null : nearestRank(times, 100),
        unknownEnd,
        unrecordedRuns);
  }

  private static Duration nearestRank(List<Long> sorted, int percent) {
    return Duration.ofNanos(RepeatedScopeStats.nearestRank(sorted, percent));
  }

  /** Whether {@code scope}, which has no recorded cancel, shows that something was cancelled. */
  private static boolean cancelledUnrecorded(ScopeRecord scope) {
    return JoinThrow.deadlinePassed(scope)
        || JoinThrow.ownerEnded(scope)
        || scope.tasks().stream().anyMatch(t -> t.outcome() instanceof TaskOutcome.Cancelled);
  }
}
