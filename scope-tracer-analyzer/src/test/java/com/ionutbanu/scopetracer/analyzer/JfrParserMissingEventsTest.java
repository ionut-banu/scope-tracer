package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import com.ionutbanu.scopetracer.core.events.TaskForkedEvent;
import com.ionutbanu.scopetracer.core.events.TaskSucceededEvent;
import java.nio.file.Path;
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
    assertThat(html.split("<li>", -1)).hasSize(2);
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
        .doesNotContain("data-kind=\"unfinished\"");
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

  private static void closed(long scopeId, String name) {
    var e = new ScopeClosedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }
}
