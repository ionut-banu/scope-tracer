package com.ionutbanu.scopetracer.agent;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Reads {@code StructuredTaskScope.isCancelled()} of a scope the agent holds as {@code Object}
 * (#91). The method is looked up by name, once, the first time it is needed, so this class names no
 * preview API and is not stamped with the preview minor version (see {@link
 * CancelRecordingJoiner}).
 *
 * <p>{@code isCancelled()} may be called from any thread; the JDK sets the flag before it
 * interrupts any subtask, so a task interrupted by a cancel always sees {@code true}.
 */
final class ScopeCancellation {

  private ScopeCancellation() {}

  /** {@code isCancelled()} as {@code (Object) -> boolean}; {@code null} when it cannot be found. */
  private static final class Holder {
    static final MethodHandle IS_CANCELLED = find();

    private static MethodHandle find() {
      try {
        Class<?> scope = Class.forName("java.util.concurrent.StructuredTaskScope", false, null);
        return MethodHandles.publicLookup()
            .findVirtual(scope, "isCancelled", MethodType.methodType(boolean.class))
            .asType(MethodType.methodType(boolean.class, Object.class));
      } catch (Throwable notFound) {
        return null;
      }
    }
  }

  /**
   * Whether {@code scope} is cancelled.
   *
   * @param scope a {@code StructuredTaskScope}, or {@code null}.
   * @param unknown what to return when it cannot be read: no scope, no such method on the running
   *     JDK, or the call threw.
   * @return the scope's {@code isCancelled()}, or {@code unknown}.
   */
  static boolean isCancelled(Object scope, boolean unknown) {
    MethodHandle isCancelled = Holder.IS_CANCELLED;
    if (scope == null || isCancelled == null) return unknown;
    try {
      return (boolean) isCancelled.invokeExact(scope);
    } catch (Throwable unreadable) {
      return unknown;
    }
  }
}
