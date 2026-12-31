package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.H;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.RAW_PARTS;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.tableRow;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.withoutOwnBold;
import static com.ionutbanu.scopetracer.analyzer.ReportParts.drawn;
import static com.ionutbanu.scopetracer.analyzer.ReportParts.exact;
import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.MissingEvents;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import com.ionutbanu.scopetracer.core.events.TaskCancelledEvent;
import com.ionutbanu.scopetracer.core.events.TaskForkedEvent;
import com.ionutbanu.scopetracer.core.events.TaskSucceededEvent;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The cause of a scope's cancellation (#250) in the analyzer: read from {@code ScopeCancelled}'s
 * {@code cause} field ({@code joiner} when the field is absent), shown after the cancel time in the
 * metadata line and the cancel marker's title for {@code owner-interrupted} and {@code close}, and
 * nothing for {@code joiner} or a value this version does not know. Hand-built recordings and
 * models; the producers' side is {@code ProducerCloseCauseIT}'s.
 */
class CancelCauseTest {

  private static final String SEP = " &nbsp;|&nbsp; ";
  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final Pattern CAUSE_KEY = Pattern.compile(",\"cancelCause\":(null|\"[^\"]*\")");

  @TempDir Path tempDir;

  // --- JfrParser ---

  @ParameterizedTest
  @ValueSource(strings = {"owner-interrupted", "close", "joiner", "timeout", "", "  "})
  void theCauseIsReadVerbatim(String cause) throws Exception {
    var model = JfrParser.parse(recordCancel("verbatim", cause, false));

    var scope = model.scopes().get(0);
    assertThat(scope.cancelTime()).isNotNull();
    assertThat(scope.cancelCause()).isEqualTo(cause);
  }

  /** A {@code null} value is read as the field's absence: the joiner's. */
  @Test
  void aNullCauseIsTheJoiners() throws Exception {
    var model = JfrParser.parse(recordCancel("null-cause", null, false));
    assertThat(model.scopes().get(0).cancelCause()).isEqualTo("joiner");
  }

  /** {@code v0.7.0-cancelled} has no {@code cause} field: every cancelled scope is the joiner's. */
  @Test
  void aRecordingWithoutTheFieldIsReadAsTheJoiners() throws Exception {
    var model = JfrParser.parse(resource("recordings/v0.7.0-cancelled.jfr"));
    assertThat(model.scopes()).isNotEmpty();
    for (var scope : model.scopes()) {
      assertThat(scope.cancelCause())
          .as(scope.name())
          .isEqualTo(scope.cancelTime() == null ? null : "joiner");
    }
    assertThat(model.scopes()).anyMatch(s -> "joiner".equals(s.cancelCause()));
  }

  /** {@code v0.6.0-contract}, from before {@code ScopeCancelled}: no cancel, no cause. */
  @Test
  void aRecordingFromBeforeScopeCancelledStillParses() throws Exception {
    var model = JfrParser.parse(resource("recordings/v0.6.0-contract.jfr"));
    assertThat(model.scopes()).isNotEmpty().allMatch(s -> s.cancelCause() == null);
  }

  /** Two events for one scope: the earliest gives the time, the thread and the cause. */
  @Test
  void theEarliestEventGivesTheCause() throws Exception {
    var jfr =
        TestRecordings.record(
            tempDir.resolve("two.jfr"),
            (r, f) -> {
              opened(1, "two");
              scopeCancelled(1, "two", "close");
              scopeCancelled(1, "two", "joiner");
              closed(1, "two");
            });
    assertThat(JfrParser.parse(jfr).scopes().get(0).cancelCause()).isEqualTo("close");
  }

  /**
   * Every committed recording renders as on {@code main}: the embedded JSON gains the {@code
   * cancelCause} key and nothing else changes, since a cause read as {@code joiner} shows no text.
   * The comparison is with the same model built with the constructor from before the component.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "v0.1.0-nested-failed-cancelled",
        "v0.2.0-nested-and-failed",
        "v0.6.0-contract",
        "v0.7.0-cancelled",
        "v0.7.0-joiners",
        "v0.7.0-repeated"
      })
  void committedRecordingsRenderAsBeforeOutsideTheNewKey(String fixture) throws Exception {
    var model = JfrParser.parse(resource("recordings/" + fixture + ".jfr"));
    var before =
        new TraceModel(
            model.scopes().stream().map(s -> withCause(s, null)).toList(),
            model.leftOut(),
            model.recordingEnd());

    var html = HtmlRenderer.render(model);
    assertThat(html).doesNotContain(CancelCause.CLOSE_TEXT, CancelCause.OWNER_INTERRUPTED_TEXT);
    assertThat(CAUSE_KEY.matcher(html).replaceAll(""))
        .isEqualTo(CAUSE_KEY.matcher(HtmlRenderer.render(before)).replaceAll(""));
  }

  /**
   * {@code v0.7.0-cancel-cause} (its program is {@code recordings/v0.7.0-cancel-cause.java.txt}):
   * one scope per cause, recorded with the agent on a JDK 27. Each scope has the cause its program
   * gives; the two causes committed at {@code close()} entry are on the owner's thread, carry their
   * text in the report, and name no cancelling task. Needs the recording, which only a JDK 27 can
   * make: it fails until it is committed.
   */
  @Test
  void theCancelCauseFixtureHasOneScopePerCause() throws Exception {
    var model = JfrParser.parse(resource("recordings/v0.7.0-cancel-cause.jfr"));
    var scopes = model.scopes();

    assertThat(scopes)
        .extracting(ScopeRecord::name, ScopeRecord::cancelCause)
        .containsExactly(
            tuple("fail-fast", "joiner"),
            tuple("interrupted-owner", "owner-interrupted"),
            tuple("no-join", "close"),
            tuple("calm", null));
    assertThat(model.missingEvents()).isEqualTo(MissingEvents.NONE);
    assertThat(scopes.get(3).cancelTime()).isNull();

    String html = HtmlRenderer.render(model);
    for (var scope : scopes.subList(1, 3)) {
      assertThat(scope.cancelThreadId()).as(scope.name()).isEqualTo(scope.ownerThreadId());
      for (var task : scope.tasks()) {
        assertThat(scope.cancelledByItsOwnFork(task)).as(scope.name()).isFalse();
      }
      assertThat(HtmlRenderer.cancellingTaskId(scope)).as(scope.name()).isEqualTo(-1L);
      assertThat(html).contains("(" + CancelCause.text(scope.cancelCause()) + "), closed ");
    }
    assertThat(HtmlRenderer.cancellingTaskId(scopes.get(0))).isPositive();
    assertThat(html).contains("returned +").contains("stopped +");
  }

  // --- the text ---

  @Test
  void theTextOfEachCause() {
    assertThat(CancelCause.text("owner-interrupted")).isEqualTo("close() after interrupted join()");
    assertThat(CancelCause.text("close")).isEqualTo("close() before join()");
    assertThat(CancelCause.text("timeout")).isEqualTo("timed out");
    for (String none : new String[] {"joiner", null, "", " ", H}) {
      assertThat(CancelCause.text(none)).as("[%s]", none).isNull();
    }
    assertThat(CancelCause.read(false, "close")).isEqualTo("joiner");
    assertThat(CancelCause.read(true, null)).isEqualTo("joiner");
    assertThat(CancelCause.read(true, "close")).isEqualTo("close");
  }

  // --- HtmlRenderer ---

  @Test
  void theMetadataLineAndTheMarkerTitleCarryTheCause() {
    var html = HtmlRenderer.render(new TraceModel(List.of(cancelledScope("close"))));
    assertThat(html)
        .contains(SEP + "cancelled: +12.00ms (close() before join()), closed 3.00ms later</div>")
        .contains("<title>scope cancelled +12.00ms (close() before join())</title>");

    var interrupted =
        HtmlRenderer.render(new TraceModel(List.of(cancelledScope("owner-interrupted"))));
    assertThat(interrupted)
        .contains(
            SEP + "cancelled: +12.00ms (close() after interrupted join()), closed 3.00ms later")
        .contains("<title>scope cancelled +12.00ms (close() after interrupted join())</title>");

    var timedOut = HtmlRenderer.render(new TraceModel(List.of(cancelledScope("timeout"))));
    assertThat(timedOut)
        .contains(SEP + "cancelled: +12.00ms (timed out), closed 3.00ms later</div>")
        .contains("<title>scope cancelled +12.00ms (timed out)</title>");
  }

  /** {@code joiner}, no cause, and a value this version does not know: no text at all. */
  @ParameterizedTest
  @ValueSource(strings = {"joiner", "", "  "})
  void otherCausesAddNoText(String cause) {
    var html = HtmlRenderer.render(new TraceModel(List.of(cancelledScope(cause))));
    var none = HtmlRenderer.render(new TraceModel(List.of(cancelledScope(null))));

    assertThat(html).contains(SEP + "cancelled: +12.00ms, closed 3.00ms later</div>");
    assertThat(html).contains("<title>scope cancelled +12.00ms</title>");
    assertThat(exact(html)).isEqualTo(exact(none));
    assertThat(drawn(html)).isEqualTo(drawn(none)).hasSizeGreaterThan(5);
    assertThat(jsonWithoutCause(html)).isEqualTo(jsonWithoutCause(none));
  }

  /**
   * The cancel marker, the times and the after-cancel texts are drawn for every cause exactly as
   * for the joiner's: the exact numbers and what the clock draws differ only by the cause text, the
   * JSON by the key and its {@code kinds}, whose verdicts depend on the cause.
   */
  @ParameterizedTest
  @ValueSource(strings = {"owner-interrupted", "close"})
  void everythingElseIsDrawnAsForAJoinersCancel(String cause) {
    var html = HtmlRenderer.render(new TraceModel(List.of(cancelledScope(cause))));
    var joiner = HtmlRenderer.render(new TraceModel(List.of(cancelledScope("joiner"))));

    assertThat(html).contains("class=\"cancel-marker\"", "stopped +", "returned +");
    String text = " (" + CancelCause.text(cause) + ")";
    assertThat(exact(html).replace(text, "")).isEqualTo(exact(joiner));
    assertThat(drawn(html).stream().map(d -> d.replace(text, "")).toList())
        .isEqualTo(drawn(joiner));
    assertThat(jsonWithoutCause(html)).isEqualTo(jsonWithoutCause(joiner));
  }

  /** The embedded JSON without its causes and its {@code kinds}, whose verdicts depend on them. */
  private static String jsonWithoutCause(String html) {
    return TestJson.withoutKinds(CAUSE_KEY.matcher(ReportParts.traceData(html)).replaceAll(""));
  }

  /** An unknown cause holding markup is escaped in the embedded JSON as a joiner name is (#265). */
  @Test
  void anUnknownCauseWithMarkupIsEscapedAsAnyOtherString() throws Exception {
    var model = JfrParser.parse(recordCancel("hostile", H, false));
    var scope = model.scopes().get(0);
    assertThat(scope.cancelCause()).isEqualTo(H);

    var asJoiner = new TraceModel(List.of(withJoiner(withCause(scope, null), H)));
    String json = TraceModelJson.toJson(model);
    assertThat(jsonValue(json, "cancelCause"))
        .isEqualTo(jsonValue(TraceModelJson.toJson(asJoiner), "joiner"));
    assertThat(jsonValue(json, "cancelCause")).contains("\\\"x");

    String html = HtmlRenderer.render(model);
    for (var part : RAW_PARTS) assertThat(withoutOwnBold(html)).as(part).doesNotContain(part);
    assertThat(jsonValue(html, "cancelCause"))
        .isEqualTo(jsonValue(HtmlRenderer.render(asJoiner), "joiner"))
        .doesNotContain("<");
    assertThat(html).contains(SEP + "cancelled: +");
  }

  // --- #252: only a joiner's cancel names a task ---

  /**
   * Task 1 completes on the thread that then commits the scope's {@code ScopeCancelled}, task 2 is
   * cancelled after it. Under the joiner's cause task 2 is shown as cancelled by #1; under any
   * other it is plain {@code cancelled}.
   */
  @ParameterizedTest
  @ValueSource(strings = {"joiner", "owner-interrupted", "close", "timeout"})
  void onlyAJoinersCancelNamesTheCancellingTask(String cause) throws Exception {
    var model = JfrParser.parse(recordCancel("attribution", cause, true));
    var scope = model.scopes().get(0);
    var html = HtmlRenderer.render(model);
    var row = tableRow(html, scope.scopeId(), 2);

    if (cause.equals("joiner")) {
      assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(1L);
      assertThat(row).contains("cancelled ← #1");
    } else {
      assertThat(HtmlRenderer.cancellingTaskId(scope)).isEqualTo(-1L);
      assertThat(row).contains("<span class=\"outcome-cancelled\">cancelled</span>");
      assertThat(html).doesNotContain("cancelled ← #");
    }
  }

  // --- helpers ---

  /**
   * One closed scope named {@code name} with a {@code ScopeCancelled} carrying {@code cause}.
   * {@code tasks}: task 1 succeeds on a thread that then commits the {@code ScopeCancelled}, task 2
   * is cancelled on another thread after it.
   */
  private Path recordCancel(String name, String cause, boolean tasks) throws Exception {
    return TestRecordings.record(
        tempDir.resolve(name + ".jfr"),
        (r, f) -> {
          opened(1, name);
          if (tasks) {
            forked(1, name, 1);
            forked(1, name, 2);
            var x =
                Thread.ofPlatform()
                    .start(
                        () -> {
                          succeeded(1, name, 1);
                          scopeCancelled(1, name, cause);
                        });
            x.join();
            var y = Thread.ofPlatform().start(() -> cancelled(1, name, 2));
            y.join();
          } else {
            scopeCancelled(1, name, cause);
          }
          closed(1, name);
        });
  }

  /**
   * Opened at T0, cancelled at +12.00ms with {@code cause}, closed at +15ms; task 1 stopped by an
   * interrupt after the cancel, task 2 returned after it.
   */
  private static ScopeRecord cancelledScope(String cause) {
    var tasks =
        List.of(
            new TaskRecord(
                1, "a", "w1", 11, T0.plusMillis(1), T0.plusMillis(13), new TaskOutcome.Cancelled()),
            new TaskRecord(
                2, "b", "w2", 12, T0.plusMillis(2), T0.plusMillis(14), new TaskOutcome.Success()));
    return new ScopeRecord(
        1, "s", "main", 1, T0, T0.plusMillis(15), tasks, null, T0.plusMillis(12), 1L, null, cause);
  }

  private static ScopeRecord withCause(ScopeRecord s, String cause) {
    return new ScopeRecord(
        s.scopeId(),
        s.name(),
        s.ownerThreadName(),
        s.ownerThreadId(),
        s.openTime(),
        s.closeTime(),
        s.tasks(),
        s.parent(),
        s.cancelTime(),
        s.cancelThreadId(),
        s.joiner(),
        cause);
  }

  private static ScopeRecord withJoiner(ScopeRecord s, String joiner) {
    return new ScopeRecord(
        s.scopeId(),
        s.name(),
        s.ownerThreadName(),
        s.ownerThreadId(),
        s.openTime(),
        s.closeTime(),
        s.tasks(),
        s.parent(),
        s.cancelTime(),
        s.cancelThreadId(),
        joiner,
        s.cancelCause());
  }

  /** The raw JSON string value of the first {@code "key":"..."} in {@code text}, escapes kept. */
  private static String jsonValue(String text, String key) {
    var m = Pattern.compile("\"" + key + "\":\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(text);
    assertThat(m.find()).as(key).isTrue();
    return m.group(1);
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

  private static void cancelled(long scopeId, String name, long taskId) {
    var e = new TaskCancelledEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void scopeCancelled(long scopeId, String name, String cause) {
    var e = new ScopeCancelledEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.threadName = Thread.currentThread().getName();
    e.cause = cause;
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
