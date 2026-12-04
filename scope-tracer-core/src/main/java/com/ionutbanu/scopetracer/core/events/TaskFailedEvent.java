package com.ionutbanu.scopetracer.core.events;

import java.io.PrintWriter;
import java.io.StringWriter;
import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;

/**
 * Emitted when a forked subtask terminates by throwing anything, an {@link Error} or its own {@link
 * InterruptedException} in a scope that was not cancelled included (#91). {@code exceptionType} is
 * the fully qualified class name of the throwable; {@code exceptionMessage} is the value of {@link
 * Throwable#getMessage()}, which may be {@code null} when the exception carries no message.
 */
@Name("com.ionutbanu.scopetracer.TaskFailed")
@Label("Task failed")
@Category({"scope-tracer"})
public final class TaskFailedEvent extends Event implements TracedScopeEvent {

  @Label("Scope ID")
  public long scopeId;

  @Label("Scope name")
  public String scopeName;

  @Label("Task ID")
  public long taskId;

  @Label("Thread name")
  public String threadName;

  @Label("Exception type")
  public String exceptionType;

  @Label("Exception message")
  public String exceptionMessage;

  @Label("Stack trace")
  public String exceptionStackTrace;

  /**
   * Formats {@code e}'s stack trace as a string, capped at 4 096 characters. Returns {@code null}
   * on any internal error so that JFR emission is never interrupted by formatting failures, also
   * when the exception's own {@code toString()} or {@code getMessage()} throws an {@link Error}.
   *
   * <pre>{@code
   * var ev = new TaskFailedEvent();
   * ev.exceptionStackTrace = TaskFailedEvent.formatStackTrace(exception);
   * }</pre>
   *
   * <p>Kept for binary compatibility; the same as {@link #formatStackTrace(Throwable)}.
   *
   * @param e the exception; its trace is printed with {@link Throwable#printStackTrace}.
   * @return the formatted trace, or {@code null} when formatting it throws.
   */
  public static String formatStackTrace(Exception e) {
    return formatStackTrace((Throwable) e);
  }

  /**
   * Formats {@code t}'s stack trace as a string, capped at 4 096 characters, for any {@link
   * Throwable} a task may end with, an {@link Error} included (#91). Returns {@code null} on any
   * internal error so that JFR emission is never interrupted by formatting failures, also when the
   * throwable's own {@code toString()} or {@code getMessage()} throws.
   *
   * <pre>{@code
   * var ev = new TaskFailedEvent();
   * ev.exceptionStackTrace = TaskFailedEvent.formatStackTrace(new AssertionError("boom"));
   * }</pre>
   *
   * @param t the throwable; its trace is printed with {@link Throwable#printStackTrace}.
   * @return the formatted trace, or {@code null} when formatting it throws.
   */
  public static String formatStackTrace(Throwable t) {
    try {
      Throwable e = t;
      var sw = new StringWriter();
      e.printStackTrace(new PrintWriter(sw));
      var trace = sw.toString();
      return trace.length() <= 4096 ? trace : trace.substring(0, 4096) + "\n... (truncated)";
    } catch (Throwable ignored) {
      return null;
    }
  }
}
