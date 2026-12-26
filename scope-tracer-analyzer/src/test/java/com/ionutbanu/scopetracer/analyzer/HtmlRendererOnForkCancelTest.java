package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * #267: a scope cancelled in {@code onFork} names the fork that never started as the cancelling
 * task ({@code cancelled ← #N} on the tasks the cancel stopped) and says so on that fork's own row.
 * Hand-built models; the same rule on a real recording is in {@link JfrParserCancelThreadTest}.
 */
class HtmlRendererOnForkCancelTest {

  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final Instant CANCEL = T0.plusMillis(10);
  private static final Instant CLOSE = T0.plusMillis(20);
  private static final long OWNER = 1;
  private static final String NEVER = "never started: its fork cancelled the scope";

  @Test
  void theTasksTheOnForkCancelStoppedNameTheForkThatNeverStarted() {
    var scope =
        scope(
            1,
            OWNER,
            OWNER,
            CLOSE,
            cancelled(1, T0.plusMillis(1), T0.plusMillis(15)),
            cancelled(2, T0.plusMillis(2), T0.plusMillis(16)),
            incomplete(3, T0.plusMillis(5)));

    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(3);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    assertThat(row(html, 1, 1)).contains("cancelled ← #3</span>");
    assertThat(row(html, 1, 2)).contains("cancelled ← #3</span>");
    assertThat(html).contains("task 1 | w | cancelled ← #3");
    assertThat(
            HtmlRenderer.taskBarTitle(
                scope,
                scope.tasks().get(0),
                -1,
                3,
                SlowCancel.Context.of(new TraceModel(List.of(scope)))))
        .contains("cancelled ← #3");
  }

  @Test
  void theCancellingForkSaysItNeverStartedInTheRowAndTheBarTitle() {
    var scope =
        scope(
            1,
            OWNER,
            OWNER,
            CLOSE,
            cancelled(1, T0.plusMillis(1), T0.plusMillis(15)),
            incomplete(2, T0.plusMillis(5)));

    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    assertThat(row(html, 1, 2))
        .contains("<span class=\"outcome-unknown\">" + NEVER + "</span>")
        .doesNotContain("outcome-cancelled")
        .doesNotContain("cancelled ← #");
    assertThat(html).contains("task 2 | &lt;unknown&gt; | " + NEVER);
  }

  @Test
  void aTaskThatEndedBeforeTheCancelStaysPlainCancelled() {
    var scope =
        scope(
            1,
            OWNER,
            OWNER,
            CLOSE,
            cancelled(1, T0.plusMillis(1), T0.plusMillis(4)),
            incomplete(2, T0.plusMillis(5)));

    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    assertThat(row(html, 1, 1)).contains("<span class=\"outcome-cancelled\">cancelled</span>");
    assertThat(html).doesNotContain("cancelled ← #");
  }

  /** Not closed, or the latest fork has a completion: the fork is not identifiable. */
  @Test
  void whenTheForkIsNotIdentifiableNothingIsNamed() {
    var open =
        scope(
            1,
            OWNER,
            OWNER,
            null,
            cancelled(1, T0.plusMillis(1), T0.plusMillis(15)),
            incomplete(2, T0.plusMillis(5)));
    var completed =
        scope(
            2,
            OWNER,
            OWNER,
            CLOSE,
            incomplete(1, T0.plusMillis(1)),
            cancelled(2, T0.plusMillis(5), T0.plusMillis(15)));
    var unknownOwner =
        scope(
            3,
            -1,
            -1L,
            CLOSE,
            cancelled(1, T0.plusMillis(1), T0.plusMillis(15)),
            incomplete(2, T0.plusMillis(5)));
    var noCancelThread =
        scope(
            4,
            OWNER,
            null,
            CLOSE,
            cancelled(1, T0.plusMillis(1), T0.plusMillis(15)),
            incomplete(2, T0.plusMillis(5)));

    for (var scope : List.of(open, completed, unknownOwner, noCancelThread)) {
      assertThat(HtmlRenderer.cancellingTaskId(scope)).as(scope.name()).isEqualTo(-1);
    }
    var html = ClassicReport.render(new TraceModel(List.of(open, completed, unknownOwner)));
    assertThat(html).doesNotContain("cancelled ← #").doesNotContain(NEVER);
  }

  /** A task completing on a thread other than the owner's is still named by #252's rule. */
  @Test
  void anOnCompleteCancelIsStillNamedByTheCompletingTask() {
    var failing =
        new TaskRecord(
            1,
            null,
            "w",
            11,
            T0.plusMillis(1),
            CANCEL,
            new TaskOutcome.Failed("java.lang.IllegalStateException", "x", null));
    var scope =
        scope(
            1,
            OWNER,
            11L,
            CLOSE,
            failing,
            cancelled(2, T0.plusMillis(2), T0.plusMillis(15)),
            incomplete(3, T0.plusMillis(12)));

    assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(1);
    var html = ClassicReport.render(new TraceModel(List.of(scope)));
    assertThat(row(html, 1, 2)).contains("cancelled ← #1</span>");
    assertThat(html).doesNotContain(NEVER);
  }

  /**
   * Two scopes with one name, one cancelled in {@code onFork} and one not; and a parent whose
   * cancel is on its child's owner thread. Only the scope's own cancel names its own fork.
   */
  @Test
  void aParentsCancelOnTheChildsOwnerThreadNamesNothingInTheChild() {
    var task = new TaskRecord(1, null, "t", 10, T0.plusMillis(1), CANCEL, failure());
    var parent =
        new ScopeRecord(
            1,
            "same",
            "main",
            OWNER,
            T0,
            CLOSE,
            List.of(task, cancelled(2, T0.plusMillis(2), T0.plusMillis(15))),
            null,
            CANCEL,
            10L);
    // the child's owner thread is task 1's thread, 10; it has no cancel of its own
    var child =
        new ScopeRecord(
            2,
            "same",
            "t",
            10,
            T0.plusMillis(2),
            T0.plusMillis(18),
            List.of(
                cancelled(1, T0.plusMillis(3), T0.plusMillis(15)), incomplete(2, T0.plusMillis(4))),
            new ScopeRecord.ParentRef(1, "same", 1),
            null,
            null);
    var sibling = scope(3, OWNER, OWNER, CLOSE, incomplete(1, T0.plusMillis(5)));

    assertThat(HtmlRenderer.cancellingTaskId(parent)).isEqualTo(1);
    assertThat(HtmlRenderer.cancellingTaskId(child)).isEqualTo(-1);
    assertThat(HtmlRenderer.cancellingTaskId(sibling)).isEqualTo(1);
    var html = ClassicReport.render(new TraceModel(List.of(parent, child, sibling)));
    assertThat(row(html, 1, 2)).contains("cancelled ← #1</span>");
    assertThat(row(html, 2, 1)).contains("<span class=\"outcome-cancelled\">cancelled</span>");
    assertThat(row(html, 3, 1)).contains(NEVER);
  }

  private static String row(String html, long scopeId, long taskId) {
    int at = html.indexOf("<tr data-scope-id=\"" + scopeId + "\" data-task-id=\"" + taskId + "\">");
    assertThat(at).as("row %d of scope %d", taskId, scopeId).isNotNegative();
    return html.substring(at, html.indexOf("</tr>", at));
  }

  private static ScopeRecord scope(
      long id, long ownerThread, Long cancelThread, Instant close, TaskRecord... tasks) {
    return new ScopeRecord(
        id, "s" + id, "main", ownerThread, T0, close, List.of(tasks), null, CANCEL, cancelThread);
  }

  private static TaskRecord cancelled(long id, Instant fork, Instant completion) {
    return new TaskRecord(id, null, "w", 10 + id, fork, completion, new TaskOutcome.Cancelled());
  }

  private static TaskRecord incomplete(long id, Instant fork) {
    return new TaskRecord(id, null, null, -1, fork, null, null);
  }

  private static TaskOutcome failure() {
    return new TaskOutcome.Failed("java.lang.IllegalStateException", "x", null);
  }
}
