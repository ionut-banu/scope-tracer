package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * The agent's timeout bookkeeping (#66), called directly: the nanoseconds recorded for a duration,
 * and the hand-over from {@code scheduleTimeout} to the end of {@code open}. That the advice is
 * woven and the cause is committed from the JDK's timer is {@code ProducerTimeoutIT}'s to show.
 */
class TimeoutCauseTest {

  @Test
  void aPositiveDurationIsItsNanoseconds() {
    assertThat(TimeoutCause.toNanos(Duration.ofMillis(50))).isEqualTo(50_000_000L);
    assertThat(TimeoutCause.toNanos(Duration.ofNanos(1))).isEqualTo(1L);
  }

  @Test
  void aZeroOrNegativeDurationIsMinusOneSoItIsNotNoTimeout() {
    assertThat(TimeoutCause.toNanos(Duration.ZERO)).isEqualTo(-1L);
    assertThat(TimeoutCause.toNanos(Duration.ofNanos(-5))).isEqualTo(-1L);
    assertThat(TimeoutCause.toNanos(Duration.ofDays(-1))).isEqualTo(-1L);
  }

  @Test
  void aDurationTooLongForNanosSaturates() {
    assertThat(TimeoutCause.toNanos(Duration.ofSeconds(Long.MAX_VALUE))).isEqualTo(Long.MAX_VALUE);
    assertThat(TimeoutCause.toNanos(Duration.ofDays(365L * 1000))).isEqualTo(Long.MAX_VALUE);
  }

  @Test
  void theDurationIsGivenOnlyToTheScopeItWasScheduledFor() {
    var scope = new Object();
    TimeoutCause.atSchedule(scope, Duration.ofSeconds(2));

    assertThat(TimeoutCause.takeTimeoutNanos(new Object())).isZero();
    // read once: the other scope's take cleared it
    assertThat(TimeoutCause.takeTimeoutNanos(scope)).isZero();
  }

  @Test
  void theDurationIsReadOnceAndNothingScheduledIsZero() {
    var scope = new Object();
    TimeoutCause.atSchedule(scope, Duration.ofSeconds(2));

    assertThat(TimeoutCause.takeTimeoutNanos(scope)).isEqualTo(2_000_000_000L);
    assertThat(TimeoutCause.takeTimeoutNanos(scope)).isZero();
  }

  @Test
  void anArgumentThatIsNoDurationRecordsNothing() {
    var scope = new Object();
    TimeoutCause.atSchedule(scope, "PT2S");
    TimeoutCause.atSchedule(scope, null);

    assertThat(TimeoutCause.takeTimeoutNanos(scope)).isZero();
  }

  @Test
  void aNullScopeOrStateEmitsNothingAndThrowsNothing() {
    TimeoutCause.atTimeout(null, null);
    TimeoutCause.afterOpened(null, null);
    TimeoutCause.atTimeout(new Object(), null);
  }
}
