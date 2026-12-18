package com.ionutbanu.scopetracer.analyzer.model;

import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;

/**
 * The cause of a scope's cancellation, {@link ScopeRecord#cancelCause()} (#250): how it is read
 * from a {@code ScopeCancelled} event, and the text the report shows for it. The one place the
 * analyzer names a cause's display text.
 *
 * <pre>{@code
 * String text = CancelCause.text(scope.cancelCause()); // "close() before join()", or null
 * }</pre>
 */
public final class CancelCause {

  /** What {@value ScopeCancelledEvent#CAUSE_OWNER_INTERRUPTED} reads as in the report. */
  public static final String OWNER_INTERRUPTED_TEXT = "close() after interrupted join()";

  /** What {@value ScopeCancelledEvent#CAUSE_CLOSE} reads as in the report. */
  public static final String CLOSE_TEXT = "close() before join()";

  /** What {@value ScopeCancelledEvent#CAUSE_TIMEOUT} reads as in the report (#66). */
  public static final String TIMEOUT_TEXT = "timed out";

  private CancelCause() {}

  /**
   * The cause of a {@code ScopeCancelled} event: its {@code cause} field verbatim, or {@value
   * ScopeCancelledEvent#CAUSE_JOINER} when the event has no such field (recorded before #250, when
   * the joiner was the only cause) or the field is {@code null}.
   *
   * @param hasField whether the event has a {@code cause} field.
   * @param value the field's value when it has one.
   * @return the cause; never {@code null}.
   */
  public static String read(boolean hasField, String value) {
    return hasField && value != null ? value : ScopeCancelledEvent.CAUSE_JOINER;
  }

  /**
   * Whether a cancel with this cause is one the joiner asked for, the only kind whose cancelling
   * task the report names (#252) and whose cancelling fork #260 excuses: {@value
   * ScopeCancelledEvent#CAUSE_JOINER}, or {@code null}, which only a {@link ScopeRecord} built by
   * hand with the constructors from before #250 has.
   *
   * @param cause a scope's {@link ScopeRecord#cancelCause()}.
   * @return whether the scope's joiner cancelled it.
   */
  public static boolean isJoiner(String cause) {
    return cause == null || ScopeCancelledEvent.CAUSE_JOINER.equals(cause);
  }

  /**
   * The text shown after the cancel time: {@value #OWNER_INTERRUPTED_TEXT} for {@value
   * ScopeCancelledEvent#CAUSE_OWNER_INTERRUPTED}, {@value #CLOSE_TEXT} for {@value
   * ScopeCancelledEvent#CAUSE_CLOSE}, {@value #TIMEOUT_TEXT} for {@value
   * ScopeCancelledEvent#CAUSE_TIMEOUT}; {@code null} for {@value ScopeCancelledEvent#CAUSE_JOINER},
   * {@code null}, and a value this version does not know (cancelled, cause unknown).
   *
   * @param cause a scope's {@link ScopeRecord#cancelCause()}.
   * @return the text, or {@code null} when nothing is shown.
   */
  public static String text(String cause) {
    if (cause == null) return null;
    return switch (cause) {
      case ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED -> OWNER_INTERRUPTED_TEXT;
      case ScopeCancelledEvent.CAUSE_CLOSE -> CLOSE_TEXT;
      case ScopeCancelledEvent.CAUSE_TIMEOUT -> TIMEOUT_TEXT;
      default -> null;
    };
  }
}
