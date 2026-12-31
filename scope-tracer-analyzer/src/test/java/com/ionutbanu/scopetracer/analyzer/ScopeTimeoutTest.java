package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportParts.body;
import static com.ionutbanu.scopetracer.analyzer.ReportParts.clockRow;
import static com.ionutbanu.scopetracer.analyzer.ReportParts.clockScope;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Scope timeouts (#66) in the analyzer: {@code ScopeOpened.timeoutNanos} read into {@code
 * ScopeRecord.timeout}, the {@code timeout:} metadata segment, the deadline marker and its
 * conditions, and the JSON key. Hand-built recordings and models; the producers' side is {@code
 * ProducerTimeoutIT}'s.
 */
class ScopeTimeoutTest {

  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final String SEP = " &nbsp;|&nbsp; ";

  @TempDir Path tempDir;

  // --- JfrParser ---

  @Test
  void timeoutNanosIsReadAsADuration() throws Exception {
    var model = JfrParser.parse(record("t", 2_000_000_000L));

    assertThat(model.scopes().get(0).timeout()).isEqualTo(Duration.ofSeconds(2));
  }

  /** Zero is no timeout recorded; -1 is a zero or negative one, kept apart from it. */
  @Test
  void zeroIsNoTimeoutAndMinusOneIsAZeroTimeout() throws Exception {
    assertThat(JfrParser.parse(record("none", 0)).scopes().get(0).timeout()).isNull();
    assertThat(JfrParser.parse(record("zero", -1)).scopes().get(0).timeout())
        .isEqualTo(Duration.ZERO);
  }

  /** Every recording from before the field has none: the key is absent from the event type. */
  @Test
  void aRecordingWithoutTheFieldHasNoTimeout() throws Exception {
    var model = JfrParser.parse(TestRecordings.resource("recordings/v0.7.0-cancelled.jfr"));

    assertThat(model.scopes()).isNotEmpty().allSatisfy(s -> assertThat(s.timeout()).isNull());
  }

  // --- the report ---

  @Test
  void theMetadataLineNamesTheTimeoutAfterTheJoiner() {
    var html = HtmlRenderer.render(new TraceModel(List.of(scope(Duration.ofMillis(50), 100))));

    assertThat(html).contains(SEP + "timeout: 50.00ms");
    assertThat(html).doesNotContain("timeout: null");
  }

  @Test
  void aScopeWithoutATimeoutHasNoSegmentAndNoMarker() {
    var html = HtmlRenderer.render(new TraceModel(List.of(scope(null, 100))));

    assertThat(body(html)).doesNotContain("timeout:").doesNotContain("deadline-marker");
  }

  @Test
  void aDeadlineBeforeTheCloseDrawsAMarkerWithItsTitle() {
    var html = HtmlRenderer.render(new TraceModel(List.of(scope(Duration.ofMillis(40), 100))));

    assertThat(html)
        .contains("<line class=\"deadline-marker\"")
        .contains("<title>deadline +40.00ms</title>")
        .contains("--deadline-line: #00796b")
        .contains("--deadline-line: #4db6ac");
  }

  @Test
  void aDeadlineAfterTheCloseDrawsNoMarkerButTheSegmentStays() {
    var html = HtmlRenderer.render(new TraceModel(List.of(scope(Duration.ofSeconds(60), 100))));

    assertThat(body(html)).contains(SEP + "timeout: ").doesNotContain("deadline-marker");
  }

  @Test
  void aZeroTimeoutDrawsNoMarker() {
    var html = HtmlRenderer.render(new TraceModel(List.of(scope(Duration.ZERO, 100))));

    assertThat(body(html)).contains(SEP + "timeout: ").doesNotContain("deadline-marker");
  }

  @Test
  void aTimeoutCancelNamesItsCauseInTheMarkerTitle() {
    var html =
        HtmlRenderer.render(
            new TraceModel(List.of(scope(Duration.ofMillis(40), 100, T0.plusMillis(40)))));

    assertThat(html).contains("<title>scope cancelled +40.00ms (timed out)</title>");
  }

  // --- a nested scope (#351) ---

  /** A parent scope whose one task opened a child scope with a 20 ms timeout. */
  private static TraceModel nested(Duration childTimeout, long childCloseMillis) {
    var parentTask =
        new TaskRecord(
            1, "t", "w", 11, T0.plusMillis(1), T0.plusMillis(80), new TaskOutcome.Success());
    var parent =
        new ScopeRecord(1, "parent", "main", 1, T0, T0.plusMillis(90), List.of(parentTask), null);
    var childTask =
        new TaskRecord(
            1,
            "c",
            "w2",
            12,
            T0.plusMillis(11),
            T0.plusMillis(childCloseMillis - 1),
            new TaskOutcome.Success());
    var child =
        new ScopeRecord(
            2,
            "child",
            "w",
            11,
            T0.plusMillis(10),
            T0.plusMillis(10 + childCloseMillis),
            List.of(childTask),
            new ScopeRecord.ParentRef(1, "parent", 1),
            null,
            -1L,
            null,
            null,
            childTimeout);
    return new TraceModel(List.of(parent, child));
  }

  @Test
  void aNestedScopesDeadlineIsDrawnOnItsOwnRows() {
    var html = HtmlRenderer.render(nested(Duration.ofMillis(20), 40));

    for (var row : List.of(clockScope(html, 2), clockRow(html, 2, 1))) {
      assertThat(row)
          .contains("<line class=\"deadline-marker\"")
          .contains("<title>deadline +20.00ms</title></line>");
    }
    for (var row : List.of(clockScope(html, 1), clockRow(html, 1, 1))) {
      assertThat(row).doesNotContain("deadline-marker");
    }
  }

  @Test
  void aNestedScopeHasNoDeadlineMarkerAfterItsCloseAtItsOpenOrWithoutATimeout() {
    var late = HtmlRenderer.render(nested(Duration.ofSeconds(60), 40));
    var zero = HtmlRenderer.render(nested(Duration.ZERO, 40));
    var none = HtmlRenderer.render(nested(null, 40));

    for (var html : List.of(late, zero, none)) {
      assertThat(body(html)).doesNotContain("deadline-marker");
    }
  }

  // --- JSON ---

  @Test
  void theJsonKeyIsNanosOrNullRightAfterTheCause() {
    var timed = TraceModelJson.toJson(new TraceModel(List.of(scope(Duration.ofMillis(50), 100))));
    var plain = TraceModelJson.toJson(new TraceModel(List.of(scope(null, 100))));
    var zero = TraceModelJson.toJson(new TraceModel(List.of(scope(Duration.ZERO, 100))));

    assertThat(timed).contains("\"cancelCause\":null,\"timeoutNanos\":50000000,\"joinOutcome\":");
    assertThat(plain).contains("\"cancelCause\":null,\"timeoutNanos\":null,\"joinOutcome\":");
    assertThat(zero).contains("\"timeoutNanos\":0,");
  }

  // --- helpers ---

  private static ScopeRecord scope(Duration timeout, long closeMillis) {
    return scope(timeout, closeMillis, null);
  }

  private static ScopeRecord scope(Duration timeout, long closeMillis, Instant cancelTime) {
    var tasks =
        List.of(
            new TaskRecord(
                1,
                "a",
                "w1",
                11,
                T0.plusMillis(1),
                T0.plusMillis(closeMillis - 1),
                cancelTime == null ? new TaskOutcome.Success() : new TaskOutcome.Cancelled()));
    return new ScopeRecord(
        1,
        "s",
        "main",
        1,
        T0,
        T0.plusMillis(closeMillis),
        tasks,
        null,
        cancelTime,
        -1L,
        null,
        cancelTime == null ? null : "timeout",
        timeout);
  }

  private Path record(String name, long timeoutNanos) throws Exception {
    return TestRecordings.record(
        tempDir.resolve(name + ".jfr"),
        (r, f) -> {
          var opened = new ScopeOpenedEvent();
          opened.scopeId = 1;
          opened.scopeName = name;
          opened.threadName = Thread.currentThread().getName();
          opened.timeoutNanos = timeoutNanos;
          opened.commit();
          var closed = new ScopeClosedEvent();
          closed.scopeId = 1;
          closed.scopeName = name;
          closed.threadName = Thread.currentThread().getName();
          closed.commit();
        });
  }
}
