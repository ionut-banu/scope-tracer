package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.FindingTest.ANY;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.JOINER;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.TIMEOUT;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.cancelled;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.failed;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.ok;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.running;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.s;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.CancelFacts.Cause;
import com.ionutbanu.scopetracer.analyzer.model.JoinFact;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** What the cancels of a kind of run did, on hand-built models. */
class CancelFactsTest {

  private static final String CLOSE = ScopeCancelledEvent.CAUSE_CLOSE;
  private static final String INTERRUPTED = ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED;

  /** The facts of the one kind of {@code scopes}, with a recording that ended at 2 s. */
  private static CancelFacts facts(ScopeRecord... scopes) {
    var context = new SlowCancel.Context(T0.plusMillis(2000), SlowCancel.DEFAULT_THRESHOLD);
    var kinds = KindSummary.of(Run.of(new TraceModel(List.of(scopes))), context);
    assertThat(kinds).hasSize(1);
    return CancelFacts.of(kinds.get(0), context);
  }

  private static TaskRecord[] endingAfter(int tasks) {
    return IntStream.rangeClosed(1, tasks)
        .mapToObj(i -> cancelled(i, i, 0, 10 + i))
        .toArray(TaskRecord[]::new);
  }

  static ScopeRecord joined(ScopeRecord s, String outcome, String type, boolean timedOut) {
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
        s.cancelCause(),
        s.timeout(),
        new JoinFact(outcome, type, timedOut));
  }

  @Test
  void nothingCancelled() {
    assertThat(facts(s(1).of(ok(1, 1, 0, 5))))
        .isEqualTo(new CancelFacts(0, Map.of(), false, 0, null, null, 0, 0));
  }

  @Test
  void runsAreCountedOncePerCauseAtAnyDepth() {
    var facts =
        facts(
            s(1).cancel(10, JOINER).of(ok(1, 1, 0, 5), ok(2, 1, 0, 5)),
            s(11, "x").under(1, 1).cancel(4, JOINER).of(),
            s(12, "x").under(1, 2).cancel(4, CLOSE).of(),
            s(2).of(ok(1, 1, 0, 5)),
            s(21, "x").under(2, 1).cancel(4, TIMEOUT).of(),
            s(3).cancel(10, INTERRUPTED).of(),
            s(4).cancel(10, "sun-spots").of(),
            s(5).of());

    assertThat(facts.cancelledRuns()).isEqualTo(4);
    assertThat(facts.by())
        .containsExactly(
            Map.entry(Cause.JOINER, 1),
            Map.entry(Cause.TIMEOUT, 1),
            Map.entry(Cause.OWNER_INTERRUPTED, 1),
            Map.entry(Cause.CLOSE, 1),
            Map.entry(Cause.OTHER, 1));
    assertThat(facts.unrecordedRuns()).isZero();
  }

  @Test
  void endedIsEveryTaskRunningAtTheCancelThatCompletedWithinTheThreshold() {
    var facts =
        facts(
            s(1).cancel(10, JOINER)
                .of(
                    ok(1, 1, 0, 10), // completed at the cancel
                    ok(2, 1, 0, 12),
                    failed(3, 1, 0, 13),
                    cancelled(4, 1, 10, 110), // forked at it, and exactly the threshold
                    ok(5, 1, 11, 30), // forked after it
                    running(6, 1, 10), // never started, forked at it
                    running(8, 1, 11), // nor this one, forked after it
                    cancelled(7, 1, 0, 111))); // slow

    assertThat(facts.ended()).isEqualTo(3);
    assertThat(facts.max()).isEqualTo(Duration.ofMillis(100));
    assertThat(facts.p95()).isNull();
    assertThat(facts.unknownEnd()).isZero();
  }

  @Test
  void aTaskWaitingOnAStuckOneIsLeftOutToo() {
    var facts =
        facts(
            s(1).cancel(10, JOINER).of(cancelled(1, 1, 0, 505), cancelled(2, 2, 0, 15)),
            s(11, "x").under(1, 1).cancel(12, INTERRUPTED).of(cancelled(1, 3, 0, 500)));

    assertThat(facts.ended()).isEqualTo(1);
    assertThat(facts.max()).isEqualTo(Duration.ofMillis(5));
  }

  @Test
  void thePercentileIsGivenFromTwentyTasks() {
    var nineteen = facts(s(1).cancel(10, JOINER).of(endingAfter(19)));
    assertThat(nineteen.ended()).isEqualTo(19);
    assertThat(nineteen.p95()).isNull();
    assertThat(nineteen.max()).isEqualTo(Duration.ofMillis(19));

    var twenty = facts(s(1).cancel(10, JOINER).of(endingAfter(20)));
    assertThat(twenty.ended()).isEqualTo(20);
    assertThat(twenty.p95()).isEqualTo(Duration.ofMillis(19));
    assertThat(twenty.max()).isEqualTo(Duration.ofMillis(20));
  }

  @Test
  void anUnknownEndIsADroppedCompletionOrAScopeThatHadNotFinished() {
    // Dropped: the scope closed. Forked after the cancel: never started
    assertThat(facts(s(1).cancel(10, CLOSE).of(running(1, 1, 0), running(2, 1, 11))).unknownEnd())
        .isEqualTo(1);
    // Stuck: a finding says it, and no time here holds its lower bound
    var stuck = facts(s(1).close(null).cancel(10, JOINER).of(running(1, 1, 0)));
    assertThat(stuck.unknownEnd()).isZero();
    assertThat(stuck.ended()).isZero();
    // The recording ended 100 ms after the cancel, which is not slow
    assertThat(facts(s(1).close(null).cancel(1900, JOINER).of(running(1, 1, 0))).unknownEnd())
        .isEqualTo(1);
    // Waiting on the stuck task below it
    assertThat(
            facts(
                    s(1).close(null).cancel(10, JOINER).of(running(1, 1, 0)),
                    s(11, "x").under(1, 1).close(null).cancel(12, JOINER).of(running(1, 2, 0)))
                .unknownEnd())
        .isEqualTo(1);
  }

  @Test
  void onPurposeIsEveryCancelBeingOfAnAnsweredScope() {
    var answered = s(1).joiner(ANY).cancel(5, JOINER).of(ok(1, 1, 0, 5), cancelled(2, 2, 0, 6));

    assertThat(facts(answered, s(2).of()).onPurpose()).isTrue();
    assertThat(facts(answered, s(2).cancel(5, JOINER).of(ok(1, 1, 0, 5))).onPurpose()).isFalse();
    assertThat(facts(answered, s(2).joiner(ANY).cancel(5, TIMEOUT).of(ok(1, 1, 0, 4))).onPurpose())
        .isFalse();
    assertThat(facts(s(2).of()).onPurpose()).isFalse();
  }

  @Test
  void unrecordedRunsShowACancelTheRecordingHasNoEventFor() {
    var facts =
        facts(
            s(1).of(cancelled(1, 1, 0, 5), cancelled(2, 1, 0, 5)),
            joined(s(2).of(), "threw", null, true),
            joined(s(3).of(), "interrupted", null, false),
            joined(s(4).of(), "returned", null, false),
            // Has a recorded cancel, so it is in the other count
            s(5).cancel(3, JOINER).of(cancelled(1, 1, 0, 5)));

    assertThat(facts.unrecordedRuns()).isEqualTo(3);
    assertThat(facts.cancelledRuns()).isEqualTo(1);
  }
}
