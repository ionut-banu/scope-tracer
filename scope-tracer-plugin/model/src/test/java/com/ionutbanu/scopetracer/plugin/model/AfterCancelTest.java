package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The "Tasks" view's after-cancel texts (#65), their cause (#250), and when a task gets none. */
class AfterCancelTest {

  private static final Instant OPEN = Instant.parse("2026-01-01T00:00:00Z");

  /** {@code C}: 250 ms after the open. */
  private static final Instant C = OPEN.plusMillis(250);

  private static PluginScopeRecord scope(Instant cancelTime) {
    return new PluginScopeRecord(
        1, "s", "main", 1, OPEN, OPEN.plusSeconds(1), null, List.of(), cancelTime);
  }

  private static PluginTaskRecord task(
      Instant fork, Instant completion, PluginTaskOutcome outcome) {
    return new PluginTaskRecord(1, "t", "vt", 10, fork, completion, outcome, null);
  }

  private static Instant ms(long millis) {
    return OPEN.plusMillis(millis);
  }

  @Test
  void scopeTextIsTheCancelTimeFromTheOpen() {
    assertThat(AfterCancel.scope(scope(C))).isEqualTo("cancelled +250ms");
  }

  private static PluginScopeRecord cancelledBy(String cause) {
    return new PluginScopeRecord(
        1, "s", "main", 1, OPEN, OPEN.plusSeconds(1), null, List.of(), C, null, cause);
  }

  /** #250: the cause's text in parentheses after the time, as in the HTML report. */
  @Test
  void scopeTextEndsWithTheCausesText() {
    assertThat(AfterCancel.scope(cancelledBy("owner-interrupted")))
        .isEqualTo("cancelled +250ms (close() after interrupted join())");
    assertThat(AfterCancel.scope(cancelledBy("close")))
        .isEqualTo("cancelled +250ms (close() before join())");
  }

  /** The cause {@code timeout} (#66) reads as {@code timed out}, as in the HTML report. */
  @Test
  void aTimeoutReadsAsTimedOut() {
    assertThat(AfterCancel.scope(cancelledBy("timeout"))).isEqualTo("cancelled +250ms (timed out)");
    assertThat(AfterCancel.causeText("timeout")).isEqualTo("timed out");
  }

  /** The joiner's cause, no cause and a value this version does not know add nothing. */
  @Test
  void otherCausesAddNoText() {
    for (String cause : new String[] {"joiner", null, "", " ", "<b>x</b>"}) {
      assertThat(AfterCancel.scope(cancelledBy(cause)))
          .as("[%s]", cause)
          .isEqualTo("cancelled +250ms");
      assertThat(AfterCancel.causeText(cause)).as("[%s]", cause).isNull();
    }
  }

  /** The after-cancel text of a task is the same whatever the cause. */
  @Test
  void taskTextIsTheSameForEveryCause() {
    var running = task(ms(10), ms(300), new PluginTaskOutcome.Cancelled());
    for (String cause : new String[] {"joiner", "owner-interrupted", "close", "timeout"}) {
      assertThat(AfterCancel.task(cancelledBy(cause), running))
          .as(cause)
          .isEqualTo("stopped +50ms after cancel");
    }
  }

  @Test
  void scopeTextIsNullForAnUncancelledScope() {
    assertThat(AfterCancel.scope(scope(null))).isNull();
    assertThat(
            AfterCancel.scope(
                new PluginScopeRecord(1, "s", "main", 1, OPEN, null, null, List.of())))
        .isNull();
  }

  /** {@code Duration.toMillis()}: truncated, as the view writes every duration. */
  @Test
  void millisecondsAreTruncated() {
    var scope = scope(C.plusNanos(999_999));
    assertThat(AfterCancel.scope(scope)).isEqualTo("cancelled +250ms");
    var running = task(ms(10), C.plusMillis(41), new PluginTaskOutcome.Success());
    assertThat(AfterCancel.task(scope, running)).isEqualTo("returned +40ms after cancel");
  }

  @Test
  void eachOutcomeHasItsOwnVerb() {
    var scope = scope(C);
    assertThat(AfterCancel.task(scope, task(ms(10), ms(300), new PluginTaskOutcome.Cancelled())))
        .isEqualTo("stopped +50ms after cancel");
    assertThat(AfterCancel.task(scope, task(ms(10), ms(340), new PluginTaskOutcome.Success())))
        .isEqualTo("returned +90ms after cancel");
    assertThat(
            AfterCancel.task(
                scope,
                task(ms(10), ms(251), new PluginTaskOutcome.Failed("java.io.IOException", "", ""))))
        .isEqualTo("threw +1ms after cancel");
  }

  @Test
  void noTaskTextInAnUncancelledScope() {
    assertThat(
            AfterCancel.task(scope(null), task(ms(10), ms(300), new PluginTaskOutcome.Cancelled())))
        .isNull();
  }

  /** Running at cancellation: forked at or before {@code C}, completed strictly after it. */
  @Test
  void runningAtCancellationBoundaries() {
    var scope = scope(C);
    var cancelled = new PluginTaskOutcome.Cancelled();
    assertThat(AfterCancel.task(scope, task(ms(10), C, cancelled))).as("completed at C").isNull();
    assertThat(AfterCancel.task(scope, task(ms(10), ms(100), new PluginTaskOutcome.Success())))
        .as("completed before C")
        .isNull();
    assertThat(AfterCancel.task(scope, task(C.plusNanos(1), ms(300), cancelled)))
        .as("forked after C")
        .isNull();
    assertThat(AfterCancel.task(scope, task(C, ms(300), cancelled)))
        .as("forked at C")
        .isEqualTo("stopped +50ms after cancel");
    assertThat(AfterCancel.task(scope, task(ms(10), null, null))).as("no completion").isNull();
    assertThat(AfterCancel.task(scope, task(ms(10), ms(300), null)))
        .as("completion without an outcome")
        .isNull();
  }

  // --- slow tasks and tasks still running at the end of the recording (#251) ---

  private static PluginScopeRecord unclosed(Instant cancelTime) {
    return new PluginScopeRecord(1, "s", "main", 1, OPEN, null, null, List.of(), cancelTime);
  }

  @Test
  void aTaskPastTheThresholdEndsWithSlow() {
    var cancelled = task(ms(10), C.plusMillis(1500), new PluginTaskOutcome.Cancelled());
    var success = task(ms(10), C.plusMillis(2000), new PluginTaskOutcome.Success());
    var failed = task(ms(10), C.plusMillis(101), new PluginTaskOutcome.Failed("E", null, null));

    assertThat(AfterCancel.task(scope(C), cancelled))
        .isEqualTo("stopped +1500ms after cancel (slow)");
    assertThat(AfterCancel.task(scope(C), success))
        .isEqualTo("returned +2000ms after cancel (slow)");
    assertThat(AfterCancel.task(scope(C), failed)).isEqualTo("threw +101ms after cancel (slow)");
  }

  @Test
  void theDefaultThresholdIsOneHundredMilliseconds() {
    assertThat(AfterCancel.SLOW_THRESHOLD).isEqualTo(Duration.ofMillis(100));
  }

  private static String successAfter(Duration after) {
    return AfterCancel.task(
        scope(C), task(ms(10), C.plus(after), new PluginTaskOutcome.Success()));
  }

  @Test
  void aTaskAtExactlyTheThresholdOrBelowIsNotSlow() {
    assertThat(successAfter(Duration.ofMillis(100))).isEqualTo("returned +100ms after cancel");
    assertThat(successAfter(Duration.ofMillis(99))).isEqualTo("returned +99ms after cancel");
  }

  @Test
  void aTaskOneNanosecondPastTheThresholdIsSlow() {
    assertThat(successAfter(Duration.ofMillis(100).plusNanos(1)))
        .isEqualTo("returned +100ms after cancel (slow)");
  }

  @Test
  void aTaskWithNoCompletionInAnUnclosedScopeIsALowerBoundToTheRecordingEnd() {
    var stuck = task(ms(10), null, null);

    assertThat(AfterCancel.task(unclosed(C), stuck, C.plusMillis(4200)))
        .isEqualTo("still running at least +4200ms after cancel (slow)");
    assertThat(AfterCancel.task(unclosed(C), stuck, C.plusMillis(50)))
        .isEqualTo("still running at least +50ms after cancel");
    assertThat(AfterCancel.task(unclosed(C), stuck, C.plusMillis(100)))
        .isEqualTo("still running at least +100ms after cancel");
    assertThat(AfterCancel.task(unclosed(C), stuck, C.plusMillis(100).plusNanos(1)))
        .isEqualTo("still running at least +100ms after cancel (slow)");
  }

  @Test
  void noLowerBoundWithoutAnEndAfterTheCancelOrInAClosedScopeOrForALateFork() {
    var stuck = task(ms(10), null, null);

    assertThat(AfterCancel.task(unclosed(C), stuck)).isNull();
    assertThat(AfterCancel.task(unclosed(C), stuck, null)).isNull();
    assertThat(AfterCancel.task(unclosed(C), stuck, C)).isNull();
    assertThat(AfterCancel.task(unclosed(C), stuck, C.minusMillis(1))).isNull();
    assertThat(AfterCancel.task(scope(C), stuck, C.plusSeconds(9))).isNull();
    assertThat(AfterCancel.task(unclosed(C), task(C.plusMillis(1), null, null), C.plusSeconds(9)))
        .isNull();
    assertThat(AfterCancel.task(unclosed(null), stuck, C.plusSeconds(9))).isNull();
  }

  @Test
  void aTaskWithACompletionInAnUnclosedScopeKeepsItsOrdinaryText() {
    var done = task(ms(10), C.plusMillis(40), new PluginTaskOutcome.Success());

    assertThat(AfterCancel.task(unclosed(C), done, C.plusSeconds(9)))
        .isEqualTo("returned +40ms after cancel");
  }
}
