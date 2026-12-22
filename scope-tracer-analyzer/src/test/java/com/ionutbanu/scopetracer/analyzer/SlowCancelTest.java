package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The slow-cancel rule (#251) and the duration syntax of {@code --slow-cancel}. */
class SlowCancelTest {

  private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
  private static final Instant CANCEL = T0.plusMillis(100);
  private static final Duration ONE_SECOND = Duration.ofSeconds(1);

  private static TaskRecord task(Instant fork, Instant done, TaskOutcome outcome) {
    return new TaskRecord(1, "t", null, -1L, fork, done, outcome);
  }

  private static ScopeRecord scope(Instant close, TaskRecord... tasks) {
    return new ScopeRecord(1, "s", "main", 1, T0, close, List.of(tasks), null, CANCEL);
  }

  private static SlowCancel.Context ctx(Instant end) {
    return new SlowCancel.Context(end, ONE_SECOND);
  }

  // --- the duration syntax ---

  @Test
  void everyUnitIsRead() {
    assertThat(SlowCancel.parseDuration("10ns")).isEqualTo(Duration.ofNanos(10));
    assertThat(SlowCancel.parseDuration("10us")).isEqualTo(Duration.ofNanos(10_000));
    assertThat(SlowCancel.parseDuration("500ms")).isEqualTo(Duration.ofMillis(500));
    assertThat(SlowCancel.parseDuration("2s")).isEqualTo(Duration.ofSeconds(2));
    assertThat(SlowCancel.parseDuration("1m")).isEqualTo(Duration.ofMinutes(1));
    assertThat(SlowCancel.parseDuration("3h")).isEqualTo(Duration.ofHours(3));
    assertThat(SlowCancel.parseDuration("1d")).isEqualTo(Duration.ofDays(1));
  }

  @Test
  void theSmallestAndLargestDurationsThatFitInNanosecondsAreRead() {
    assertThat(SlowCancel.parseDuration("1ns")).isEqualTo(Duration.ofNanos(1));
    assertThat(SlowCancel.parseDuration(Long.MAX_VALUE + "ns"))
        .isEqualTo(Duration.ofNanos(Long.MAX_VALUE));
    assertThat(SlowCancel.parseDuration("106751d")).isNotNull();
    assertThat(SlowCancel.parseDuration("106752d")).isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "5",
        "s",
        "0s",
        "0ns",
        "-1s",
        "+1s",
        "1.5s",
        "1 s",
        " 1s",
        "1s ",
        "1S",
        "1sec",
        "1w",
        "1e3ms",
        "99999999999999999999s",
        "9223372036854775808ns",
        "9223372036854775807us",
        "9223372036854775807d"
      })
  void aMalformedZeroOrTooLongDurationIsRejected(String text) {
    assertThat(SlowCancel.parseDuration(text)).isNull();
  }

  // --- the default threshold ---

  @Test
  void defaultThresholdIsOneHundredMilliseconds() {
    assertThat(SlowCancel.DEFAULT_THRESHOLD).isEqualTo(Duration.ofMillis(100));
  }

  private static SlowCancel.Note noteUnderTheDefault(Duration after) {
    var t = task(T0, CANCEL.plus(after), new TaskOutcome.Success());
    var s = scope(T0.plusSeconds(5), t);
    return SlowCancel.note(s, t, SlowCancel.Context.of(new TraceModel(List.of(s))));
  }

  @Test
  void taskReturning101msAfterCancelIsSlowByDefault() {
    assertThat(noteUnderTheDefault(Duration.ofMillis(101)).slow()).isTrue();
    assertThat(noteUnderTheDefault(Duration.ofMillis(100).plusNanos(1)).slow()).isTrue();
  }

  @Test
  void taskReturning100msAfterCancelIsNotSlow() {
    assertThat(noteUnderTheDefault(Duration.ofMillis(100)).slow()).isFalse();
  }

  // --- the rule ---

  @Test
  void eachOutcomeNamesItsVerbAndIsSlowOnlyPastTheThreshold() {
    var cancelled = task(T0, CANCEL.plusMillis(1500), new TaskOutcome.Cancelled());
    var success = task(T0, CANCEL.plusMillis(1500), new TaskOutcome.Success());
    var failed = task(T0, CANCEL.plusMillis(20), new TaskOutcome.Failed("E", null, null));
    var s = scope(T0.plusSeconds(5), cancelled, success, failed);

    var a = SlowCancel.note(s, cancelled, ctx(null));
    assertThat(a.text()).isEqualTo("stopped +1.500s after cancel");
    assertThat(a.slow()).isTrue();
    assertThat(a.stillRunning()).isFalse();
    assertThat(SlowCancel.note(s, success, ctx(null)).text())
        .isEqualTo("returned +1.500s after cancel");
    var f = SlowCancel.note(s, failed, ctx(null));
    assertThat(f.text()).isEqualTo("threw +20.00ms after cancel");
    assertThat(f.slow()).isFalse();
  }

  @Test
  void exactlyTheThresholdIsNotSlow() {
    var t = task(T0, CANCEL.plus(ONE_SECOND), new TaskOutcome.Success());
    var s = scope(T0.plusSeconds(5), t);

    assertThat(SlowCancel.note(s, t, ctx(null)).slow()).isFalse();
    assertThat(SlowCancel.note(s, t, new SlowCancel.Context(null, ONE_SECOND.minusNanos(1))).slow())
        .isTrue();
  }

  @Test
  void aTaskNotRunningAtTheCancellationHasNoNote() {
    var before = task(T0, CANCEL.minusMillis(5), new TaskOutcome.Success());
    var atCancel = task(T0, CANCEL, new TaskOutcome.Success());
    var forkedAfter = task(CANCEL.plusMillis(1), CANCEL.plusSeconds(9), new TaskOutcome.Success());
    var s = scope(T0.plusSeconds(20), before, atCancel, forkedAfter);

    assertThat(SlowCancel.note(s, before, ctx(null))).isNull();
    assertThat(SlowCancel.note(s, atCancel, ctx(null))).isNull();
    assertThat(SlowCancel.note(s, forkedAfter, ctx(null))).isNull();
  }

  @Test
  void aScopeWithNoCancelTimeHasNoNotes() {
    var t = task(T0, T0.plusSeconds(9), new TaskOutcome.Success());
    var s = new ScopeRecord(1, "s", "main", 1, T0, T0.plusSeconds(10), List.of(t), null);

    assertThat(SlowCancel.note(s, t, ctx(T0.plusSeconds(30)))).isNull();
  }

  @Test
  void aTaskWithNoCompletionInAnUnclosedScopeIsALowerBoundToTheRecordingEnd() {
    var t = task(T0, null, null);
    var s = scope(null, t);

    var note = SlowCancel.note(s, t, ctx(CANCEL.plusMillis(4200)));

    assertThat(note.text()).isEqualTo("still running at least +4.200s after cancel");
    assertThat(note.stillRunning()).isTrue();
    assertThat(note.slow()).isTrue();
    assertThat(SlowCancel.note(s, t, ctx(CANCEL.plusMillis(400))).slow()).isFalse();
  }

  @Test
  void aTaskWithNoCompletionHasNoNoteWhenTheEndIsUnknownOrNotAfterTheCancelOrTheScopeIsClosed() {
    var t = task(T0, null, null);
    var open = scope(null, t);
    var closed = scope(T0.plusSeconds(9), t);
    var forkedAfter = task(CANCEL.plusMillis(1), null, null);

    assertThat(SlowCancel.note(open, t, ctx(null))).isNull();
    assertThat(SlowCancel.note(open, t, ctx(CANCEL))).isNull();
    assertThat(SlowCancel.note(open, t, ctx(CANCEL.minusMillis(1)))).isNull();
    assertThat(SlowCancel.note(closed, t, ctx(CANCEL.plusSeconds(9)))).isNull();
    assertThat(SlowCancel.note(scope(null, forkedAfter), forkedAfter, ctx(CANCEL.plusSeconds(9))))
        .isNull();
  }

  @Test
  void aTaskWithACompletionInAnUnclosedScopeKeepsItsOrdinaryText() {
    var t = task(T0, CANCEL.plusSeconds(2), new TaskOutcome.Success());
    var s = scope(null, t);

    assertThat(SlowCancel.note(s, t, ctx(CANCEL.plusSeconds(30))).text())
        .isEqualTo("returned +2.000s after cancel");
  }

  @Test
  void slowTasksListsEveryOneAgainstTheGivenThreshold() {
    var quick = task(T0, CANCEL.plusMillis(300), new TaskOutcome.Success());
    var slow = task(T0, CANCEL.plusMillis(3000), new TaskOutcome.Cancelled());
    var model = new TraceModel(List.of(scope(T0.plusSeconds(9), quick, slow)));

    assertThat(SlowCancel.slowTasks(model, ONE_SECOND))
        .extracting(SlowCancel.Slow::task)
        .containsExactly(slow);
    assertThat(SlowCancel.slowTasks(model, Duration.ofMillis(200)))
        .extracting(SlowCancel.Slow::task)
        .containsExactly(quick, slow);
    assertThat(SlowCancel.slowTasks(model, Duration.ofSeconds(3))).isEmpty();
  }

  @Test
  void aStillRunningTaskAtExactlyTheThresholdIsNotSlowAndJustAboveIs() {
    var t = task(T0, null, null);
    var s = scope(null, t);

    assertThat(SlowCancel.note(s, t, ctx(CANCEL.plus(ONE_SECOND))).slow()).isFalse();
    assertThat(SlowCancel.note(s, t, ctx(CANCEL.plus(ONE_SECOND).plusNanos(1))).slow()).isTrue();
  }
}
