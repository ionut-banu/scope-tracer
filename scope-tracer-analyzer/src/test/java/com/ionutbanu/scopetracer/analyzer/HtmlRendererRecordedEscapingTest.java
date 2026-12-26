package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.E;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.H;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.ISE;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.RAW_PARTS;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.detailTitle;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.tableRow;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.treeTitle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The escaping of #265 on real recordings (spec §4, the oracle): a {@link TracedScope} task that
 * throws an exception whose message is markup, in a nested scope and in a scope left open.
 */
class HtmlRendererRecordedEscapingTest {

  @TempDir Path tempDir;

  /**
   * With the default joiner, {@code boom} throws {@code IllegalStateException(H)} in the inner
   * scope and the joiner cancels {@code waiter}, which waits until interrupted. {@code nest} lets
   * the inner {@code join()}'s exception escape, so it fails too, with whatever message the JDK
   * gives that exception; whichever failed tasks carry {@code H}, each is escaped.
   */
  @Test
  void everyFailedTaskOfANestedFailureIsEscapedAndTheCancelledSiblingShowsNoneOfIt()
      throws Exception {
    var waiterRunning = new CountDownLatch(1);
    var jfr =
        TestRecordings.record(
            tempDir.resolve("hostile-nested.jfr"),
            (r, f) -> {
              try (var outer = TracedScope.open("hostile-outer")) {
                outer.fork(
                    "nest",
                    () -> {
                      try (var inner = TracedScope.open("hostile-inner")) {
                        inner.fork(
                            "waiter",
                            () -> {
                              waiterRunning.countDown();
                              new CountDownLatch(1).await();
                              return "never";
                            });
                        inner.fork(
                            "boom",
                            () -> {
                              waiterRunning.await();
                              throw new IllegalStateException(H);
                            });
                        inner.join();
                      }
                      return "not reached";
                    });
                assertThatThrownBy(outer::join).isInstanceOf(ExecutionException.class);
              }
            });

    var model = JfrParser.parse(jfr);
    var html = ClassicReport.render(model);
    var outer = scope(model, "hostile-outer");
    var inner = scope(model, "hostile-inner");

    var boom = task(inner, "boom");
    assertThat(boom.outcome()).isInstanceOf(TaskOutcome.Failed.class);
    var boomFailure = (TaskOutcome.Failed) boom.outcome();
    assertThat(boomFailure.exceptionType()).isEqualTo(ISE);
    assertThat(boomFailure.exceptionMessage()).isEqualTo(H);
    assertThat(task(outer, "nest").outcome()).isInstanceOf(TaskOutcome.Failed.class);
    assertThat(detailTitle(html, inner.scopeId(), boom.taskId()))
        .contains("failed: " + ISE + ": " + E);

    int carryingH = 0;
    for (var s : model.scopes()) {
      for (var t : s.tasks()) {
        if (!(t.outcome() instanceof TaskOutcome.Failed f)) continue;
        var message = f.exceptionMessage();
        var label =
            message == null || message.isBlank()
                ? f.exceptionType()
                : f.exceptionType() + ": " + message;
        if (message != null && message.contains(H)) carryingH++;
        var title = detailTitle(html, s.scopeId(), t.taskId());
        var row = tableRow(html, s.scopeId(), t.taskId());
        assertThat(title).contains("failed: " + ReportFormat.escape(label));
        assertThat(row)
            .contains(
                "<span class=\"outcome-failed\">failed: " + ReportFormat.escape(label) + "</span>");
        for (var part : RAW_PARTS) {
          assertThat(title).as("task %s, raw %s", t.taskName(), part).doesNotContain(part);
          assertThat(row).as("task %s, raw %s", t.taskName(), part).doesNotContain(part);
        }
      }
    }
    assertThat(carryingH).isPositive();

    var waiter = task(inner, "waiter");
    assertThat(waiter.outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    long by =
        HtmlRenderer.cancelledBy(inner.cancelTime(), HtmlRenderer.cancellingTaskId(inner), waiter);
    var note = SlowCancel.note(inner, waiter, SlowCancel.Context.of(model));
    var after = note == null ? null : note.text() + (note.slow() ? " · slow" : "");
    var waiterTitle = detailTitle(html, inner.scopeId(), waiter.taskId());
    assertThat(waiterTitle)
        .isEqualTo(
            "task "
                + waiter.taskId()
                + " | waiter | "
                + ReportFormat.escape(
                    ReportFormat.displayThread(waiter.threadName(), waiter.threadId()))
                + " | "
                + (by >= 0 ? "cancelled ← #" + by : "cancelled")
                + (after == null ? "" : " · " + after))
        .doesNotContain("pwned")
        .doesNotContain("&lt;")
        .doesNotContain("<");
    // the inner scope is nested, so its bars are in the outer scope's tree too, titled the same
    assertThat(treeTitle(html, inner.scopeId(), waiter.taskId())).isEqualTo(waiterTitle);
    assertThat(treeTitle(html, inner.scopeId(), boom.taskId()))
        .isEqualTo(detailTitle(html, inner.scopeId(), boom.taskId()));
  }

  /**
   * A scope left open: {@code boom} failed with {@code H} before the recording was dumped, {@code
   * stuck} had not completed. The default joiner cancels the scope when {@code boom} fails, so
   * {@code stuck} waits through interrupts until it is released after the dump.
   */
  @Test
  void aFailedTaskOfAScopeLeftOpenIsEscapedAndATaskWithNoCompletionIsIncomplete() throws Exception {
    var release = new CountDownLatch(1);
    var jfr =
        TestRecordings.record(
            tempDir.resolve("hostile-left-open.jfr"),
            (recording, f) -> {
              var owner =
                  Thread.ofPlatform()
                      .start(
                          () -> {
                            try (var scope = TracedScope.open("hostile-open")) {
                              scope.fork(
                                  "stuck",
                                  () -> {
                                    awaitThroughInterrupts(release);
                                    return "released";
                                  });
                              scope.fork(
                                  "boom",
                                  () -> {
                                    throw new IllegalStateException(H);
                                  });
                              scope.join();
                            } catch (Exception expected) {
                              // join throws for boom's failure; the scope is still closed
                            }
                          });
              await()
                  .atMost(Duration.ofSeconds(30))
                  .ignoreExceptions()
                  .until(
                      () -> {
                        recording.dump(f);
                        return task(scope(JfrParser.parse(f), "hostile-open"), "boom").outcome()
                            instanceof TaskOutcome.Failed;
                      });
              recording.stop();
              release.countDown();
              owner.join();
            });

    var model = JfrParser.parse(jfr);
    var open = scope(model, "hostile-open");
    assertThat(open.closeTime()).isNull();
    var boom = task(open, "boom");
    var stuck = task(open, "stuck");
    assertThat(((TaskOutcome.Failed) boom.outcome()).exceptionMessage()).isEqualTo(H);
    assertThat(stuck.outcome()).isNull();
    assertThat(stuck.completionTime()).isNull();

    var html = ClassicReport.render(model);
    var boomTitle = detailTitle(html, open.scopeId(), boom.taskId());
    assertThat(boomTitle).contains("failed: " + ISE + ": " + E);
    for (var part : RAW_PARTS) {
      assertThat(boomTitle).as("raw %s", part).doesNotContain(part);
    }
    assertThat(detailTitle(html, open.scopeId(), stuck.taskId()))
        .isEqualTo(
            "task "
                + stuck.taskId()
                + " | stuck | "
                + ReportFormat.escape(
                    ReportFormat.displayThread(stuck.threadName(), stuck.threadId()))
                + " | incomplete")
        .doesNotContain("pwned");
  }

  private static void awaitThroughInterrupts(CountDownLatch latch) {
    boolean interrupted = false;
    while (true) {
      try {
        latch.await();
        break;
      } catch (InterruptedException e) {
        interrupted = true;
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
  }

  private static ScopeRecord scope(TraceModel model, String name) {
    return model.scopes().stream()
        .filter(s -> name.equals(s.name()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no scope " + name + " in " + model.scopes()));
  }

  private static TaskRecord task(ScopeRecord scope, String name) {
    return scope.tasks().stream()
        .filter(t -> name.equals(t.taskName()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no task " + name + " in " + scope.tasks()));
  }
}
