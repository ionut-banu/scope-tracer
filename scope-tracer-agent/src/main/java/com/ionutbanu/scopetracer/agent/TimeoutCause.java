package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.time.Duration;

/**
 * The agent's {@code timeout} cause of {@code ScopeCancelled} and the {@code timeoutNanos} of
 * {@code ScopeOpened} (#66), both read from the JDK's own timeout machinery, as measured on JDK 27:
 * {@code open} calls the private {@code StructuredTaskScopeImpl.scheduleTimeout(Duration)} on the
 * owner thread before it returns, and the JDK's timer thread later runs a callback ({@code
 * lambda$scheduleTimeout$0}) that sets the private {@code timeoutExpired} flag, when the scope is
 * not yet cancelled, and calls the private {@code cancel()}, which interrupts the tasks. The first
 * is where the duration is read; the callback's entry, on the timer's thread and before any
 * interrupt, is where the event is committed. (The agent does not read {@code timeoutExpired}
 * itself: ByteBuddy's field advice has no optional form, so a JDK without the field would stop the
 * scope class from being transformed at all.)
 *
 * <p>Public because the advice that calls it is inlined into {@code java.util.concurrent}. Nothing
 * here throws.
 */
public final class TimeoutCause {

  /** {@code timeoutNanos} for a zero or negative timeout, which the JDK accepts. */
  public static final long ZERO_OR_NEGATIVE = -1L;

  /** The duration {@code scheduleTimeout} was called with, and the scope it was called on. */
  private record Pending(Object scope, long nanos) {}

  private static final ThreadLocal<Pending> PENDING = new ThreadLocal<>();

  private TimeoutCause() {}

  /**
   * At the entry of {@code scheduleTimeout(Duration)} of {@code scope}, on the owner thread inside
   * {@code open}: remembers the timeout until {@link #takeTimeoutNanos} reads it. Keyed by the
   * scope, so a value left behind by an {@code open} that threw is never given to another scope.
   */
  public static void atSchedule(Object scope, Object duration) {
    try {
      PENDING.set(duration instanceof Duration d ? new Pending(scope, toNanos(d)) : null);
    } catch (Throwable ignored) {
      // a tracer failure loses the field; open() goes on unchanged
    }
  }

  /**
   * At {@code open}'s exit: the timeout recorded for {@code scope} ({@link #atSchedule}), cleared
   * either way; {@code 0} when there was none.
   */
  public static long takeTimeoutNanos(Object scope) {
    try {
      Pending pending = PENDING.get();
      PENDING.remove();
      return pending != null && pending.scope() == scope ? pending.nanos() : 0L;
    } catch (Throwable unreadable) {
      return 0L;
    }
  }

  /**
   * Nanoseconds, saturating at {@code Long.MAX_VALUE}; {@link #ZERO_OR_NEGATIVE} for a zero or
   * negative one.
   */
  static long toNanos(Duration duration) {
    if (duration.isZero() || duration.isNegative()) return ZERO_OR_NEGATIVE;
    try {
      return duration.toNanos();
    } catch (ArithmeticException tooLong) {
      return Long.MAX_VALUE;
    }
  }

  /**
   * At the entry of the timer callback of {@code scope}, whose captured state is {@code state}. The
   * callback sets the JDK's private {@code timeoutExpired} and calls {@code cancel()} only when the
   * scope is not yet cancelled, so a scope that is not cancelled here is about to be cancelled by
   * its timeout. A scope whose {@code isCancelled()} cannot be read is taken as cancelled: no event
   * rather than a guess. If another cause cancels it between this read and the JDK's own, the
   * once-guard still keeps one event, and the cause may then differ from the exception {@code
   * join()} throws.
   */
  public static void atTimeout(Object scope, ScopeState state) {
    try {
      if (state == null || ScopeCancellation.isCancelled(scope, true)) return;
      if (!state.claimCancel()) return;
      CancelRecordingJoiner.emit(state, ScopeCancelledEvent.CAUSE_TIMEOUT);
    } catch (Throwable ignored) {
      // a tracer failure loses the event; the timer goes on unchanged
    }
  }

  /**
   * Right after {@code ScopeOpened} is committed, on the owner thread: a scope that is already
   * cancelled was cancelled by its timeout (a zero or negative one can fire before {@code open}
   * returns), because no task, joiner call or {@code close()} can have happened yet. The timer's
   * own hook found no state to claim in that case.
   */
  public static void afterOpened(Object scope, ScopeState state) {
    try {
      if (state == null || !ScopeCancellation.isCancelled(scope, false)) return;
      if (!state.claimCancel()) return;
      CancelRecordingJoiner.emit(state, ScopeCancelledEvent.CAUSE_TIMEOUT);
    } catch (Throwable ignored) {
      // a tracer failure loses the event
    }
  }
}
