package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;

/**
 * What the owner's {@code join()} calls did, for one scope (#399): the three {@code join*} fields
 * of {@link ScopeClosedEvent}, and from them the cause a {@code close()} cancels the scope for
 * (#250). {@code TracedScope} has its own copy of this rule; both must give the same answers.
 *
 * <p>The JDK completes a join once every subtask ended or the scope was cancelled, and only then
 * calls the joiner's {@code result()}, or its {@code timeout()} when the deadline has passed. So a
 * {@code join()} that threw {@code InterruptedException} before either was called is incomplete:
 * the owner may join again, and {@code close()} cancels the scope if it does not. Anything else
 * that {@code join()} returned or threw is final.
 *
 * <p>Not thread-safe, and need not be: only the owner's calls reach it, and the JDK calls {@code
 * result()} and {@code timeout()} from the owner's {@code join()}. It keeps the exception's class
 * name, never the exception.
 */
final class JoinRecord {

  /** The JDK has not called the joiner's {@code result()} or {@code timeout()} yet. */
  private static final int WAITING = 0;

  /** The joiner is in {@code result()} or {@code timeout()}, inside the owner's {@code join()}. */
  private static final int ANSWERING = 1;

  /** The joiner answered: the JDK's join is complete. */
  private static final int ANSWERED = 2;

  private int joiner = WAITING;

  /** {@code null} until a {@code join()} ended. */
  private String outcome;

  private String exceptionType;
  private boolean timedOut;

  /** The JDK is about to call the joiner's {@code timeout()} or, if not, its {@code result()}. */
  void answering(boolean timeout) {
    joiner = ANSWERING;
    if (timeout) timedOut = true;
  }

  /** The joiner's {@code result()} or {@code timeout()} returned or threw. */
  void answered() {
    joiner = ANSWERED;
  }

  /**
   * An owner's {@code join()} ended.
   *
   * @param thrown what it threw, {@code null} when it returned.
   */
  void joinEnded(Throwable thrown) {
    // A join() the joiner itself called, inside the one that is still running: the JDK refuses it.
    if (joiner == ANSWERING) return;
    if (outcome != null && !outcome.equals(ScopeClosedEvent.JOIN_INTERRUPTED)) return;
    if (thrown == null) {
      outcome = ScopeClosedEvent.JOIN_RETURNED;
    } else if (thrown instanceof InterruptedException && joiner == WAITING) {
      outcome = ScopeClosedEvent.JOIN_INTERRUPTED;
    } else {
      outcome = ScopeClosedEvent.JOIN_THREW;
      exceptionType = thrown.getClass().getName();
    }
  }

  /**
   * {@link ScopeClosedEvent#joinOutcome}; {@code null} for a scope its joiner closes from inside
   * {@code result()} or {@code timeout()}, before that {@code join()} has ended.
   */
  String outcome() {
    if (joiner == ANSWERING) return null;
    return outcome == null ? ScopeClosedEvent.JOIN_NOT_CALLED : outcome;
  }

  /** {@link ScopeClosedEvent#joinExceptionType}. */
  String exceptionType() {
    return exceptionType;
  }

  /** {@link ScopeClosedEvent#joinTimedOut}. */
  boolean timedOut() {
    return timedOut;
  }

  /**
   * The cause a {@code close()} would cancel the scope for (#250): {@code owner-interrupted} when
   * the owner's last {@code join()} was interrupted, {@code close} when none was called, {@code
   * null} when one completed and {@code close()} cancels nothing.
   */
  String closeCause() {
    if (joiner != WAITING) return null;
    if (outcome == null) return ScopeCancelledEvent.CAUSE_CLOSE;
    return outcome.equals(ScopeClosedEvent.JOIN_INTERRUPTED)
        ? ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED
        : null;
  }
}
