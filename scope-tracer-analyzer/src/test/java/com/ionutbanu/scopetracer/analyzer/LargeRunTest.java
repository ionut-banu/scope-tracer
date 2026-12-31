package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * One run whose root has tens of thousands of tasks, each with a scope inside (#404, #440). The
 * time limits are several times what these take, and well under what they took when the work grew
 * with the square of the tasks. {@link CancellingForkScalingTest} counts the same work.
 */
class LargeRunTest {

  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final Instant END = T0.plusSeconds(1);
  private static final String ALL = "Joiner.allSuccessfulOrThrow";
  private static final String JOINER = ScopeCancelledEvent.CAUSE_JOINER;

  /**
   * A root and {@code n} scopes in its tasks. With {@code cancelled} each of them was cancelled by
   * its own last fork, and no task has a completion.
   */
  private static TraceModel wide(int n, boolean cancelled) {
    var tasks = new ArrayList<TaskRecord>();
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= n; i++) {
      var at = T0.plusNanos(i);
      tasks.add(task(i, at, cancelled));
      var in = new ScopeRecord.ParentRef(1, "root", i);
      var own = List.of(task(1, at.plusNanos(1), cancelled));
      scopes.add(
          cancelled
              ? cancelledScope(1 + i, at, at.plusNanos(3), own, in)
              : new ScopeRecord(1 + i, "in", "w", 1 + i, at, at.plusNanos(3), own, in));
    }
    scopes.addFirst(
        cancelled
            ? cancelledScope(1, T0, END, tasks, null)
            : new ScopeRecord(1, "root", "main", 1, T0, END, tasks, null));
    return new TraceModel(scopes);
  }

  private static TaskRecord task(long id, Instant fork, boolean cancelled) {
    return cancelled
        ? new TaskRecord(id, "t", "w", 100, fork, null, null)
        : new TaskRecord(id, "t", "w", 100, fork, fork.plusNanos(1), new TaskOutcome.Success());
  }

  private static ScopeRecord cancelledScope(
      long id, Instant open, Instant close, List<TaskRecord> tasks, ScopeRecord.ParentRef in) {
    var cancel = close.minusNanos(1);
    return new ScopeRecord(id, "in", "w", id, open, close, tasks, in, cancel, id, ALL, JOINER);
  }

  @Test
  void theSummaryOfScopesThatTheirOwnForkCancelled() {
    var model = wide(40_000, true);

    var kinds =
        assertTimeoutPreemptively(
            Duration.ofSeconds(8),
            () -> KindSummary.of(Run.of(model), SlowCancel.Context.of(model)));

    assertThat(kinds).hasSize(1);
  }

  @Test
  void theReportOfScopesThatTheirOwnForkCancelled() {
    var model = wide(20_000, true);

    var html = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> HtmlRenderer.render(model));

    assertThat(html).contains("<article class=\"run\"", "never started");
  }

  @Test
  void theReportOfARunWithManyScopes() {
    var model = wide(20_000, false);

    var html = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> HtmlRenderer.render(model));

    assertThat(html).contains("<article class=\"run\"", "in (20000)");
  }
}
