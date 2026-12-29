package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;

/**
 * Which of the owner's {@code join()} calls {@link JoinRecord} keeps (#399), and the cause it gives
 * a {@code close()} (#250). {@code TracedScope}'s own copy has the same test.
 */
class JoinRecordTest {

  private final JoinRecord join = new JoinRecord();

  /** The JDK's join() that waited to the end: the joiner answers, then join() ends. */
  private void completes(boolean timeout, Throwable thrown) {
    join.answering(timeout);
    join.answered();
    join.joinEnded(thrown);
  }

  private void assertRecorded(String outcome, String exceptionType, boolean timedOut) {
    assertThat(join.outcome()).isEqualTo(outcome);
    assertThat(join.exceptionType()).isEqualTo(exceptionType);
    assertThat(join.timedOut()).isEqualTo(timedOut);
  }

  @Test
  void noJoinIsNotCalledAndCloseCancels() {
    assertRecorded("not-called", null, false);
    assertThat(join.closeCause()).isEqualTo("close");
  }

  @Test
  void aJoinThatReturnedIsReturnedAndCloseCancelsNothing() {
    completes(false, null);
    assertRecorded("returned", null, false);
    assertThat(join.closeCause()).isNull();
  }

  @Test
  void aJoinThatThrewKeepsTheClassName() {
    completes(false, new ExecutionException(new IllegalStateException()));
    assertRecorded("threw", "java.util.concurrent.ExecutionException", false);
    assertThat(join.closeCause()).isNull();
  }

  @Test
  void anInterruptedJoinIsInterruptedAndCloseCancels() {
    join.joinEnded(new InterruptedException());
    assertRecorded("interrupted", null, false);
    assertThat(join.closeCause()).isEqualTo("owner-interrupted");
  }

  @Test
  void aLaterJoinThatCompletesReplacesAnInterruptedOne() {
    join.joinEnded(new InterruptedException());
    join.joinEnded(new InterruptedException());
    completes(false, null);
    assertRecorded("returned", null, false);
    assertThat(join.closeCause()).isNull();
  }

  @Test
  void aCompletedJoinIsFinal() {
    completes(false, null);
    join.joinEnded(new IllegalStateException("Already joined or scope is closed"));
    assertRecorded("returned", null, false);
  }

  @Test
  void aJoinThatThrewIsFinal() {
    completes(false, new ExecutionException(new IllegalStateException()));
    join.joinEnded(new IllegalStateException("Already joined or scope is closed"));
    assertRecorded("threw", "java.util.concurrent.ExecutionException", false);
  }

  /** The joiner's own {@code InterruptedException}: the JDK's join is complete. */
  @Test
  void anInterruptedExceptionFromTheJoinerIsThrew() {
    completes(false, new InterruptedException());
    assertRecorded("threw", "java.lang.InterruptedException", false);
    assertThat(join.closeCause()).isNull();
  }

  @Test
  void timeoutHavingBeenCalledIsTimedOutWhetherJoinReturnedOrThrew() {
    completes(true, null);
    assertRecorded("returned", null, true);

    var threw = new JoinRecord();
    threw.answering(true);
    threw.answered();
    threw.joinEnded(new InterruptedException());
    assertThat(threw.outcome()).isEqualTo("threw");
    assertThat(threw.timedOut()).isTrue();
  }

  /** The joiner's {@code result()} calls {@code join()}, which the JDK refuses, or closes. */
  @Test
  void insideTheJoinerNothingIsDecidedYet() {
    join.joinEnded(new InterruptedException());
    join.answering(false);
    join.joinEnded(new IllegalStateException("Already joined or scope is closed"));
    assertThat(join.outcome()).isNull();
    assertThat(join.closeCause()).isNull();
    join.answered();
    join.joinEnded(null);
    assertRecorded("returned", null, false);
  }
}
