package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import com.ionutbanu.scopetracer.core.events.TaskCancelledEvent;
import com.ionutbanu.scopetracer.core.events.TaskFailedEvent;
import com.ionutbanu.scopetracer.core.events.TaskForkedEvent;
import com.ionutbanu.scopetracer.core.events.TaskSucceededEvent;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What {@link JfrParser} counts as missing from a recording, and as not finished when it was
 * written (#68, spec §2 "Event loss"), and the notice {@link HtmlRenderer} draws from the counts.
 * Recordings are real: released fixtures, {@link TestRecordings}, a fixture rewritten with the
 * JDK's {@link RecordingFile#write}, or core events committed under a {@code Recording}.
 */
class JfrParserMissingEventsTest {

  private static final String V010 = "recordings/v0.1.0-nested-failed-cancelled.jfr";
  private static final String V020 = "recordings/v0.2.0-nested-and-failed.jfr";
  private static final String V060 = "recordings/v0.6.0-contract.jfr";

  /**
   * Recorded with the agent on JDK 27 (#65); see {@code TraceModelJsonContractTest}. The tests that
   * read it fail with a missing resource until it is committed.
   */
  private static final String V070 = "recordings/v0.7.0-cancelled.jfr";

  private static final String PREFIX = "com.ionutbanu.scopetracer.";

  @TempDir Path tempDir;

  // --- no loss ---

  /** Failed and cancelled tasks have a completion: nothing is missing, and there is no notice. */
  @ParameterizedTest
  @ValueSource(strings = {V010, V020})
  void oldRecordingsMissNothing(String fixture) throws Exception {
    var model = JfrParser.parse(resource(fixture));

    assertThat(model.missingEvents()).isEqualTo(MissingEvents.NONE);
    assertThat(HtmlRenderer.render(model)).doesNotContain("recording-notice");
  }

  // --- had not finished ---

  /** {@code contract-open} was still running at {@code dumponexit} (made by the 0.6.0 agent). */
  @Test
  void agentRecordingWithAScopeOpenAtExitIsUnfinished() throws Exception {
    var model = JfrParser.parse(resource(V060));

    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(1, 1, 0, 0, 0, 0));
    var html = HtmlRenderer.render(model);
    assertThat(html)
        .contains("data-kind=\"unfinished\"")
        .contains("Scopes with no close event: 1; tasks in them with no completion event: 1.")
        .doesNotContain("data-kind=\"missing\"");
  }

  /** One closed scope, then two chains two deep, dumped while the innermost tasks block. */
  @Test
  void nestedScopesLeftOpenAreUnfinished() throws Exception {
    var jfr = TestRecordings.leftOpen(tempDir.resolve("left-open.jfr"), "x", 2, 2);

    assertThat(JfrParser.parse(jfr).missingEvents()).isEqualTo(new MissingEvents(4, 4, 0, 0, 0, 0));
  }

  @Test
  void scopeWithoutTasksLeftOpenIsUnfinishedWithZeroTasks() throws Exception {
    var jfr = TestRecordings.scopeWithoutTasksLeftOpen(tempDir.resolve("no-tasks.jfr"));
    var model = JfrParser.parse(jfr);

    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(1, 0, 0, 0, 0, 0));
    assertThat(HtmlRenderer.render(model))
        .contains("data-kind=\"unfinished\"")
        .contains("Scopes with no close event: 1; tasks in them with no completion event: 0.")
        .doesNotContain("data-kind=\"missing\"");
  }

  // --- missing ---

  @Test
  void tasksWithoutCompletionInAClosedScopeAreMissing() throws Exception {
    var jfr = TestRecordings.tasksWithoutCompletion(tempDir.resolve("dropped.jfr"), 2);
    var model = JfrParser.parse(jfr);

    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 2, 0, 0, 0));
    var html = HtmlRenderer.render(model);
    assertThat(html)
        .contains(
            "<ul>\n<li>Tasks with no completion event although their scope closed: 2. The report"
                + " draws them as incomplete.</li>\n</ul>")
        .doesNotContain("data-kind=\"unfinished\"");
    assertThat(ReportParts.between(html, "<div id=\"recording-notice\"", "</ul>").split("<li>", -1))
        .hasSize(2);
  }

  @Test
  void fixtureWithoutTaskSucceededMissesTwoCompletions() throws Exception {
    var model = JfrParser.parse(without(V020, "TaskSucceeded"));

    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 2, 0, 0, 0));
  }

  @Test
  void fixtureWithoutTaskForkedHasThreeCompletionsWithoutFork() throws Exception {
    var model = JfrParser.parse(without(V020, "TaskForked"));

    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 0, 3, 0, 0));
    assertThat(model.scopes()).hasSize(3).allSatisfy(s -> assertThat(s.tasks()).isEmpty());
  }

  @Test
  void fixtureWithoutScopeOpenedHasNoScopesAndNineEventsLeftOut() throws Exception {
    var model = JfrParser.parse(without(V020, "ScopeOpened"));

    assertThat(model.scopes()).isEmpty();
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 0, 0, 3, 9));
    var html = HtmlRenderer.render(model);
    int notice = html.indexOf("<div id=\"recording-notice\"");
    assertThat(notice).isNotNegative();
    assertThat(notice).isLessThan(html.indexOf("No scopes found in recording."));
    assertThat(html)
        .contains("<li>Scopes with no ScopeOpened event: 3, holding 9 events.")
        .contains("script-src 'none'")
        .doesNotContain("data-kind=\"unfinished\"", "<script", "trace-data", "class=\"legend");
  }

  /** Events with no ScopeOpened next to a complete scope: the scope is drawn, the rest counted. */
  @Test
  void eventsWithoutOpenNextToACompleteScopeAreCounted() throws Exception {
    var jfr = TestRecordings.orphans(tempDir.resolve("orphans.jfr"), 1, true, 2);
    var model = JfrParser.parse(jfr);

    assertThat(model.scopes()).hasSize(1);
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 0, 0, 1, 3));
    assertThat(HtmlRenderer.render(model))
        .contains(
            "<li>Scopes with no ScopeOpened event: 1, holding 3 events. They are left out of the"
                + " report. A scope opened before the recording started has no ScopeOpened event"
                + " either.</li>");
  }

  /**
   * Two scopes named alike, keyed apart by {@code scopeId}: one closed with every completion, one
   * closed with a task missing its completion. One completion is missing, not none or two.
   */
  @Test
  void sameNamedScopesCountTheirOwnMissingCompletion() throws Exception {
    var jfr =
        TestRecordings.record(
            tempDir.resolve("twins.jfr"),
            (r, f) -> {
              opened(1, "twin");
              forked(1, "twin", 1);
              succeeded(1, "twin", 1);
              closed(1, "twin");
              opened(2, "twin");
              forked(2, "twin", 1);
              forked(2, "twin", 2);
              succeeded(2, "twin", 1);
              closed(2, "twin");
            });
    TraceModel model = JfrParser.parse(jfr);

    assertThat(model.scopes()).extracting(ScopeRecord::name).containsExactly("twin", "twin");
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 1, 0, 0, 0));
  }

  // --- ScopeCancelled (#65) ---

  /** A scope cancelled by its joiner, with every event present: nothing missing. */
  @Test
  void cancelledScopeWithNothingDroppedMissesNothing() throws Exception {
    var model = JfrParser.parse(cancelledScope(tempDir.resolve("cancelled.jfr")));

    assertThat(model.scopes())
        .singleElement()
        .satisfies(s -> assertThat(s.cancelTime()).isNotNull());
    assertThat(model.missingEvents()).isEqualTo(MissingEvents.NONE);
  }

  /** With its ScopeOpened dropped, the scope's ScopeCancelled is one of the events left out. */
  @Test
  void cancelledScopeWithoutScopeOpenedCountsItsScopeCancelled() throws Exception {
    var full = cancelledScope(tempDir.resolve("cancelled.jfr"));
    var model = JfrParser.parse(without(full, "ScopeOpened"));

    assertThat(model.scopes()).isEmpty();
    // TaskForked x2, TaskFailed, ScopeCancelled, TaskSucceeded, ScopeClosed
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 0, 0, 1, 6));
    assertThat(JfrParser.parseCounting(without(full, "ScopeOpened")).scopeTracerEvents())
        .isEqualTo(6);
  }

  /**
   * One scope by hand, as a joiner that cancels emits it: two forks, a failure, the scope's {@code
   * ScopeCancelled}, a task that returns after it, the close.
   */
  private static Path cancelledScope(Path jfr) throws Exception {
    return TestRecordings.record(
        jfr,
        (r, f) -> {
          opened(1, "cancelled");
          forked(1, "cancelled", 1);
          forked(1, "cancelled", 2);
          var failed = new com.ionutbanu.scopetracer.core.events.TaskFailedEvent();
          failed.scopeId = 1;
          failed.scopeName = "cancelled";
          failed.taskId = 1;
          failed.threadName = Thread.currentThread().getName();
          failed.exceptionType = "java.lang.IllegalStateException";
          failed.commit();
          var cancel = new ScopeCancelledEvent();
          cancel.scopeId = 1;
          cancel.scopeName = "cancelled";
          cancel.threadName = Thread.currentThread().getName();
          cancel.commit();
          succeeded(1, "cancelled", 2);
          closed(1, "cancelled");
        });
  }

  /** #65: the cancelled fixture with nothing dropped misses nothing. Needs {@link #V070}. */
  @Test
  void cancelledFixtureMissesNothing() throws Exception {
    assertThat(JfrParser.parse(resource(V070)).missingEvents())
        .isEqualTo(new MissingEvents(0, 0, 0, 0, 0, 0));
  }

  /**
   * #65, after #68: the cancelled fixture without its {@code ScopeOpened} events counts its {@code
   * ScopeCancelled} events among the events left out, and the CLI's line says so. Needs {@link
   * #V070}.
   */
  @Test
  void cancelledFixtureWithoutScopeOpenedCountsItsScopeCancelled() throws Exception {
    var jfr = without(V070, "ScopeOpened");
    long scopeTracerEvents = 0;
    long cancels = 0;
    try (var file = new RecordingFile(jfr)) {
      while (file.hasMoreEvents()) {
        var name = file.readEvent().getEventType().getName();
        if (name.startsWith(PREFIX)) scopeTracerEvents++;
        if (name.equals(PREFIX + "ScopeCancelled")) cancels++;
      }
    }

    var parsed = JfrParser.parseCounting(jfr);
    assertThat(cancels).isEqualTo(2);
    assertThat(parsed.model().scopes()).isEmpty();
    assertThat(parsed.scopeTracerEvents()).isEqualTo(scopeTracerEvents);
    assertThat(parsed.model().missingEvents())
        .isEqualTo(new MissingEvents(0, 0, 0, 0, 3, scopeTracerEvents));

    var err = new java.io.ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            new String[] {jfr.toString(), tempDir.resolve("without-open.html").toString()},
            new java.io.PrintStream(java.io.OutputStream.nullOutputStream()),
            new java.io.PrintStream(err, true, java.nio.charset.StandardCharsets.UTF_8));
    assertThat(code).isZero();
    assertThat(err.toString(java.nio.charset.StandardCharsets.UTF_8))
        .contains("holds " + scopeTracerEvents + " scope-tracer events but no ScopeOpened event");
  }

  // --- a task forked after its scope was cancelled (#248) ---

  /**
   * A closed scope its joiner cancelled at T, and task 2 forked at or after T with no completion:
   * the JDK does not start a task forked into a cancelled scope. Neither missing nor unfinished,
   * and the report has no notice.
   */
  @Test
  void taskForkedAfterCancelWithoutCompletionIsNotMissing() throws Exception {
    var model = JfrParser.parse(afterCancel(tempDir.resolve("after-cancel.jfr")));

    var scope = onlyScope(model);
    var forkedAfter = task(scope, 2);
    assertThat(forkedAfter.completionTime()).isNull();
    assertThat(forkedAfter.forkTime()).isAfterOrEqualTo(scope.cancelTime());
    var missing = model.missingEvents();
    assertThat(missing.tasksWithoutCompletionInClosedScopes()).isZero();
    assertThat(missing.anyMissing()).isFalse();
    assertThat(missing.anyUnfinished()).isFalse();
    assertThat(missing).isEqualTo(MissingEvents.NONE);
    assertThat(HtmlRenderer.render(model)).doesNotContain("recording-notice");
  }

  /**
   * The task is still in the model, drawn as before: thread {@code <unknown>}, no completion. Only
   * the counts change, and neither the CLI nor {@code JfrParser}'s WARN counts it.
   */
  @Test
  void taskForkedAfterCancelIsStillDrawnAsIncompleteAndNotWarnedAbout() throws Exception {
    var jfr = afterCancel(tempDir.resolve("after-cancel.jfr"));
    var model = JfrParser.parse(jfr);

    var forkedAfter = task(onlyScope(model), 2);
    assertThat(forkedAfter.threadName()).isNull();
    assertThat(forkedAfter.threadId()).isEqualTo(-1L);
    assertThat(forkedAfter.outcome()).isNull();
    var html = HtmlRenderer.render(model);
    int row =
        html.indexOf(
            "<tr data-scope-id=\"" + onlyScope(model).scopeId() + "\" data-task-id=\"2\">");
    assertThat(row).isNotNegative();
    assertThat(html.substring(row, html.indexOf("</tr>", row)))
        .contains("<td>&lt;unknown&gt;</td>");
    assertThat(JfrParser.incompleteTasks(model)).isZero();
    assertThat(AnalyzerMain.warnings(jfr, model, -1)).isEmpty();

    var err = new java.io.ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            new String[] {jfr.toString(), tempDir.resolve("after-cancel.html").toString()},
            new java.io.PrintStream(java.io.OutputStream.nullOutputStream()),
            new java.io.PrintStream(err, true, java.nio.charset.StandardCharsets.UTF_8));
    assertThat(code).isZero();
    assertThat(err.toString(java.nio.charset.StandardCharsets.UTF_8)).isEmpty();
  }

  /**
   * Task 3 forked before T with no completion: a dropped completion is still found. Task 1 fails
   * and the joiner cancels on its thread, as {@code onComplete} does; on the owner's thread the
   * cancel would be an {@code onFork} cancel by task 3 (#260).
   */
  @Test
  void taskForkedBeforeCancelWithoutCompletionIsStillMissing() throws Exception {
    var jfr =
        TestRecordings.record(
            tempDir.resolve("before-cancel.jfr"),
            (r, f) -> {
              opened(1, "s");
              forked(1, "s", 1);
              forked(1, "s", 3);
              onTaskThread(
                  () -> {
                    failed(1, "s", 1);
                    scopeCancelled(1, "s");
                  });
              closed(1, "s");
            });
    var model = JfrParser.parse(jfr);

    var scope = onlyScope(model);
    assertThat(task(scope, 3).forkTime()).isBefore(scope.cancelTime());
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 1, 0, 0, 0));
    assertThat(JfrParser.incompleteTasks(model)).isEqualTo(1);
    assertThat(HtmlRenderer.render(model))
        .contains("data-kind=\"missing\"")
        .contains("Events are missing from this recording.")
        .contains(
            "<li>Tasks with no completion event although their scope closed: 1. The report"
                + " draws them as incomplete.</li>");
  }

  /**
   * The after-cancel recording without its {@code ScopeCancelled} (a 0.6.x recording, a cancel by
   * timeout): the task with no completion is missing, and the notice is the one it always was.
   */
  @Test
  void withoutScopeCancelledTheTaskIsMissingAsBefore() throws Exception {
    var model =
        JfrParser.parse(
            without(afterCancel(tempDir.resolve("after-cancel.jfr")), "ScopeCancelled"));

    assertThat(onlyScope(model).cancelTime()).isNull();
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 1, 0, 0, 0));
    assertThat(JfrParser.incompleteTasks(model)).isEqualTo(1);
    var html = HtmlRenderer.render(model);
    assertThat(html)
        .contains(
            "<ul>\n<li>Tasks with no completion event although their scope closed: 1. The report"
                + " draws them as incomplete.</li>\n</ul>")
        .doesNotContain("data-kind=\"unfinished\"");
    assertThat(ReportParts.between(html, "<div id=\"recording-notice\"", "</ul>").split("<li>", -1))
        .hasSize(2);
  }

  /**
   * Two tasks forked before T and two after, none with a completion: the first two count. The
   * cancel is on task 1's thread, an {@code onComplete} cancel.
   */
  @Test
  void mixedForksBeforeAndAfterCancelCountOnlyThoseBefore() throws Exception {
    var jfr =
        TestRecordings.record(
            tempDir.resolve("mixed.jfr"),
            (r, f) -> {
              opened(1, "s");
              forked(1, "s", 1);
              forked(1, "s", 3);
              forked(1, "s", 5);
              onTaskThread(
                  () -> {
                    failed(1, "s", 1);
                    scopeCancelled(1, "s");
                  });
              forked(1, "s", 2);
              forked(1, "s", 4);
              closed(1, "s");
            });
    var model = JfrParser.parse(jfr);

    var scope = onlyScope(model);
    assertThat(scope.tasks()).hasSize(5);
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 2, 0, 0, 0));
    assertThat(JfrParser.incompleteTasks(model)).isEqualTo(2);
  }

  /**
   * A failed task, a sibling cancelled by the scope's cancellation, and a fork after it: the
   * failure and the {@code TaskCancelled} keep their completions, and nothing is missing.
   */
  @Test
  void failedAndCancelledSiblingsAreUnaffected() throws Exception {
    var jfr =
        TestRecordings.record(
            tempDir.resolve("siblings.jfr"),
            (r, f) -> {
              opened(1, "s");
              forked(1, "s", 1);
              forked(1, "s", 2);
              failed(1, "s", 1);
              scopeCancelled(1, "s");
              var stopped = new TaskCancelledEvent();
              stopped.scopeId = 1;
              stopped.scopeName = "s";
              stopped.taskId = 2;
              stopped.threadName = Thread.currentThread().getName();
              stopped.commit();
              forked(1, "s", 3);
              closed(1, "s");
            });
    var model = JfrParser.parse(jfr);

    var scope = onlyScope(model);
    assertThat(task(scope, 1).outcome()).isInstanceOf(TaskOutcome.Failed.class);
    assertThat(task(scope, 1).completionTime()).isNotNull();
    assertThat(task(scope, 2).outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    assertThat(task(scope, 2).completionTime()).isNotNull();
    assertThat(task(scope, 3).completionTime()).isNull();
    assertThat(model.missingEvents()).isEqualTo(MissingEvents.NONE);
  }

  /**
   * The rule on the model, at its edges: a fork at exactly {@code cancelTime} is not counted, one a
   * nanosecond before it is; a task that has a completion is never counted, whenever it was forked.
   */
  @Test
  void forkAtCancelTimeIsNotCountedAndANanosecondBeforeIs() {
    var cancel = T0.plusMillis(10);
    var scope =
        new ScopeRecord(
            1,
            "s",
            "main",
            1,
            T0,
            T0.plusMillis(20),
            List.of(
                incomplete(1, cancel),
                incomplete(2, cancel.minusNanos(1)),
                new TaskRecord(
                    3,
                    null,
                    "w",
                    2,
                    cancel.plusMillis(1),
                    cancel.plusMillis(2),
                    new TaskOutcome.Success())),
            null,
            cancel);

    assertThat(scope.notStartedAfterCancel(scope.tasks().get(0))).isTrue();
    assertThat(scope.notStartedAfterCancel(scope.tasks().get(1))).isFalse();
    assertThat(scope.notStartedAfterCancel(scope.tasks().get(2))).isFalse();
    var model = new TraceModel(List.of(scope));
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 1, 0, 0, 0));
    assertThat(JfrParser.incompleteTasks(model)).isEqualTo(1);
  }

  /**
   * A scope with a {@code cancelTime} and no {@code ScopeClosed}: a task forked after the cancel
   * with no completion stays in "had not finished", as before.
   */
  @Test
  void forkAfterCancelInAScopeWithoutCloseIsStillUnfinished() {
    var cancel = T0.plusMillis(10);
    var scope =
        new ScopeRecord(
            1,
            "s",
            "main",
            1,
            T0,
            null,
            List.of(incomplete(1, cancel.plusMillis(1))),
            null,
            cancel);

    assertThat(scope.notStartedAfterCancel(scope.tasks().get(0))).isFalse();
    var model = new TraceModel(List.of(scope));
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(1, 1, 0, 0, 0, 0));
    assertThat(JfrParser.incompleteTasks(model)).isEqualTo(1);
  }

  // --- the fork whose own onFork cancels (#260) ---

  /**
   * One scope by hand as a joiner that cancels in {@code onFork} for the second fork leaves it, on
   * the threads the JDK uses: the owner opens, forks task 1 and task 2, and commits the {@code
   * ScopeCancelled} itself; task 1 is cancelled on its own thread; task 2 never runs. Then a second
   * scope of the same name whose cancel is on task 1's thread, as {@code onComplete} makes it, with
   * task 2's completion dropped.
   */
  private static Path onFork(Path jfr) throws Exception {
    return TestRecordings.record(
        jfr,
        (r, f) -> {
          opened(1, "on-fork");
          forked(1, "on-fork", 1);
          forked(1, "on-fork", 2);
          scopeCancelled(1, "on-fork");
          onTaskThread(() -> cancelled(1, "on-fork", 1));
          closed(1, "on-fork");
        });
  }

  /** Not missing, not unfinished, no notice, no WARN count, no CLI warning; drawn as before. */
  @Test
  void theForkWhoseOwnOnForkCancelledIsNotMissingNorWarnedAbout() throws Exception {
    var jfr = onFork(tempDir.resolve("on-fork.jfr"));
    var model = JfrParser.parse(jfr);

    var scope = onlyScope(model);
    assertThat(scope.cancelThreadId()).isEqualTo(scope.ownerThreadId());
    var cancelling = task(scope, 2);
    assertThat(cancelling.forkTime()).isBeforeOrEqualTo(scope.cancelTime());
    assertThat(cancelling.completionTime()).isNull();
    assertThat(cancelling.threadId()).isEqualTo(-1L);
    assertThat(scope.cancelledByItsOwnFork(cancelling)).isTrue();
    assertThat(scope.notStartedAfterCancel(cancelling)).isFalse();
    assertThat(scope.neverStarted(cancelling)).isTrue();
    assertThat(scope.cancelledByItsOwnFork(task(scope, 1))).isFalse();
    assertThat(task(scope, 1).outcome()).isInstanceOf(TaskOutcome.Cancelled.class);
    assertThat(model.missingEvents()).isEqualTo(MissingEvents.NONE);
    assertThat(JfrParser.incompleteTasks(model)).isZero();
    assertThat(AnalyzerMain.warnings(jfr, model, -1)).isEmpty();

    var html = HtmlRenderer.render(model);
    assertThat(html).doesNotContain("recording-notice").doesNotContain("cancelled ← #1");
    assertThat(row(html, scope, 1)).contains("cancelled ← #2</span>");
    String row2 = row(html, scope, 2);
    assertThat(row2)
        .contains("<td>&lt;unknown&gt;</td>")
        .contains("<span class=\"outcome-unknown\">")
        .contains("never started: its fork cancelled the scope")
        .doesNotContain("outcome-cancelled")
        .doesNotContain("after-cancel");
    assertThat(row(html, scope, 1)).contains("cancelled ← #2</span>");

    var err = new java.io.ByteArrayOutputStream();
    int code =
        AnalyzerMain.run(
            new String[] {jfr.toString(), tempDir.resolve("on-fork.html").toString()},
            new java.io.PrintStream(java.io.OutputStream.nullOutputStream()),
            new java.io.PrintStream(err, true, java.nio.charset.StandardCharsets.UTF_8));
    assertThat(code).isZero();
    assertThat(err.toString(java.nio.charset.StandardCharsets.UTF_8)).isEmpty();
  }

  /**
   * The same recording with its {@code ScopeCancelled} dropped (or made before 0.7.0): nothing says
   * the cancel came from {@code onFork}, and task 2 is missing as it was before #260.
   */
  @Test
  void withoutScopeCancelledTheForkThatCancelledIsMissingAsBefore() throws Exception {
    var jfr = without(onFork(tempDir.resolve("on-fork.jfr")), "ScopeCancelled");
    var model = JfrParser.parse(jfr);

    assertThat(onlyScope(model).cancelThreadId()).isNull();
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 1, 0, 0, 0));
    assertThat(JfrParser.incompleteTasks(model)).isEqualTo(1);
    assertThat(AnalyzerMain.warnings(jfr, model, -1))
        .singleElement()
        .asString()
        .contains("1 task without a completion event");
  }

  /**
   * Two scopes named alike in one recording: the one cancelled on its owner's thread excuses its
   * last fork, the one cancelled on a task's thread does not; the parser keeps them apart by id.
   */
  @Test
  void sameNamedScopesAreJudgedByTheirOwnCancelThread() throws Exception {
    var jfr =
        TestRecordings.record(
            tempDir.resolve("same-name.jfr"),
            (r, f) -> {
              opened(1, "same");
              forked(1, "same", 1);
              forked(1, "same", 2);
              scopeCancelled(1, "same");
              onTaskThread(() -> cancelled(1, "same", 1));
              closed(1, "same");
              opened(2, "same");
              forked(2, "same", 1);
              forked(2, "same", 2);
              onTaskThread(
                  () -> {
                    failed(2, "same", 1);
                    scopeCancelled(2, "same");
                  });
              closed(2, "same");
            });
    var model = JfrParser.parse(jfr);

    assertThat(model.scopes()).hasSize(2);
    var byId = new java.util.HashMap<Long, ScopeRecord>();
    model.scopes().forEach(s -> byId.put(s.scopeId(), s));
    assertThat(byId.get(1L).cancelledByItsOwnFork(task(byId.get(1L), 2))).isTrue();
    assertThat(byId.get(2L).cancelledByItsOwnFork(task(byId.get(2L), 2))).isFalse();
    assertThat(model.missingEvents()).isEqualTo(new MissingEvents(0, 0, 1, 0, 0, 0));
    assertThat(JfrParser.incompleteTasks(model)).isEqualTo(1);
  }

  private static String row(String html, ScopeRecord scope, long taskId) {
    int at =
        html.indexOf(
            "<tr data-scope-id=\"" + scope.scopeId() + "\" data-task-id=\"" + taskId + "\">");
    assertThat(at).as("row %d of %s", taskId, scope.name()).isNotNegative();
    return html.substring(at, html.indexOf("</tr>", at));
  }

  /**
   * One scope by hand, as the default joiner and a fork after its cancel leave it: task 1 fails,
   * the joiner cancels, the owner forks task 2, which never runs, and the scope closes.
   */
  private static Path afterCancel(Path jfr) throws Exception {
    return TestRecordings.record(
        jfr,
        (r, f) -> {
          opened(1, "after-cancel");
          forked(1, "after-cancel", 1);
          failed(1, "after-cancel", 1);
          scopeCancelled(1, "after-cancel");
          forked(1, "after-cancel", 2);
          closed(1, "after-cancel");
        });
  }

  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

  private static TaskRecord incomplete(long taskId, Instant forkTime) {
    return new TaskRecord(taskId, null, null, -1, forkTime, null, null);
  }

  private static ScopeRecord onlyScope(TraceModel model) {
    assertThat(model.scopes()).hasSize(1);
    return model.scopes().get(0);
  }

  private static TaskRecord task(ScopeRecord scope, long taskId) {
    return scope.tasks().stream()
        .filter(t -> t.taskId() == taskId)
        .findFirst()
        .orElseThrow(() -> new AssertionError("no task " + taskId + " in " + scope.name()));
  }

  // --- harness ---

  /** {@code fixture} rewritten by the JDK with every event of {@code type} dropped. */
  private Path without(String fixture, String type) throws Exception {
    return without(resource(fixture), type);
  }

  /** {@code recording} rewritten by the JDK with every event of {@code type} dropped. */
  private Path without(Path recording, String type) throws Exception {
    var dest = tempDir.resolve(recording.getFileName() + "-without-" + type + ".jfr");
    try (var file = new RecordingFile(recording)) {
      file.write(dest, e -> !e.getEventType().getName().equals(PREFIX + type));
    }
    return dest;
  }

  /** Runs {@code body} on a new thread, as a task's thread, and waits for it. */
  static void onTaskThread(Runnable body) {
    var thread = new Thread(body, "task");
    thread.start();
    try {
      thread.join();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }

  private static void opened(long scopeId, String name) {
    var e = new ScopeOpenedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void forked(long scopeId, String name, long taskId) {
    var e = new TaskForkedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void succeeded(long scopeId, String name, long taskId) {
    var e = new TaskSucceededEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void failed(long scopeId, String name, long taskId) {
    var e = new TaskFailedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.threadName = Thread.currentThread().getName();
    e.exceptionType = "java.lang.IllegalStateException";
    e.commit();
  }

  private static void cancelled(long scopeId, String name, long taskId) {
    var e = new TaskCancelledEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void scopeCancelled(long scopeId, String name) {
    var e = new ScopeCancelledEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void closed(long scopeId, String name) {
    var e = new ScopeClosedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }
}
