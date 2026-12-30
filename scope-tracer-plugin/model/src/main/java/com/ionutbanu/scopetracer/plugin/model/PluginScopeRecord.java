package com.ionutbanu.scopetracer.plugin.model;

import java.time.Instant;
import java.util.List;

/**
 * One scope of a {@link PluginTraceModel}, as the analyzer's JSON gives it. The shorter
 * constructors are the compatibility surface for code written before the later components. {@code
 * cancelTime} is when the scope's joiner cancelled it (#65), {@code null} when it did not or the
 * recording has no {@code ScopeCancelled} event, and when the JSON, from an analyzer older than
 * that key, has none. {@code joiner} is the joiner the scope was opened with (#156), {@code
 * Joiner.<factory>} for one of the JDK's own and otherwise its binary class name; {@code null} when
 * the recording does not name it, and when the JSON, from an analyzer older than that key, has
 * none. {@code cancelCause} is why the scope was cancelled (#250): {@code joiner}, {@code
 * owner-interrupted}, {@code close}, or a value a later analyzer adds; {@code null} when the scope
 * has no {@code cancelTime}, and {@code joiner} for a scope with a {@code cancelTime} whose JSON,
 * from an analyzer older than that key, has none ({@link TraceModelJsonParser}). {@code
 * timeoutNanos} is the timeout the scope was opened with (#66), in nanoseconds: {@code null} when
 * none was recorded (and for JSON from an analyzer older than that key), {@code 0} for a zero or
 * negative one, otherwise the timeout. {@code joinOutcome} is what the owner's {@code join()} did
 * (#399): {@code returned}, {@code threw}, {@code interrupted}, {@code not-called}, or a value a
 * later analyzer adds; {@code joinExceptionType} is the binary class name of what it threw, {@code
 * null} when it did not throw or the recording does not name it; {@code joinTimedOut} is whether it
 * found the scope's deadline passed. All three are {@code null} when the recording does not say,
 * and for JSON from an analyzer older than those keys.
 */
public record PluginScopeRecord(
    long scopeId,
    String name,
    String ownerThreadName,
    long ownerThreadId,
    Instant openTime,
    Instant closeTime,
    PluginParentRef parent,
    List<PluginTaskRecord> tasks,
    Instant cancelTime,
    String joiner,
    String cancelCause,
    Long timeoutNanos,
    String joinOutcome,
    String joinExceptionType,
    Boolean joinTimedOut) {

  /**
   * A scope whose {@code join()} is not recorded: {@code null} for each of its three components.
   */
  public PluginScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      PluginParentRef parent,
      List<PluginTaskRecord> tasks,
      Instant cancelTime,
      String joiner,
      String cancelCause,
      Long timeoutNanos) {
    this(
        scopeId,
        name,
        ownerThreadName,
        ownerThreadId,
        openTime,
        closeTime,
        parent,
        tasks,
        cancelTime,
        joiner,
        cancelCause,
        timeoutNanos,
        null,
        null,
        null);
  }

  /** A scope whose timeout is not given: {@code timeoutNanos} {@code null}. */
  public PluginScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      PluginParentRef parent,
      List<PluginTaskRecord> tasks,
      Instant cancelTime,
      String joiner,
      String cancelCause) {
    this(
        scopeId,
        name,
        ownerThreadName,
        ownerThreadId,
        openTime,
        closeTime,
        parent,
        tasks,
        cancelTime,
        joiner,
        cancelCause,
        null);
  }

  /** A scope whose cancel cause is not given: {@code cancelCause} {@code null}. */
  public PluginScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      PluginParentRef parent,
      List<PluginTaskRecord> tasks,
      Instant cancelTime,
      String joiner) {
    this(
        scopeId,
        name,
        ownerThreadName,
        ownerThreadId,
        openTime,
        closeTime,
        parent,
        tasks,
        cancelTime,
        joiner,
        null);
  }

  /** A scope whose joiner is not named: {@code joiner} {@code null}. */
  public PluginScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      PluginParentRef parent,
      List<PluginTaskRecord> tasks,
      Instant cancelTime) {
    this(
        scopeId,
        name,
        ownerThreadName,
        ownerThreadId,
        openTime,
        closeTime,
        parent,
        tasks,
        cancelTime,
        null);
  }

  /** A scope its joiner did not cancel: {@code cancelTime} {@code null}. */
  public PluginScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      PluginParentRef parent,
      List<PluginTaskRecord> tasks) {
    this(scopeId, name, ownerThreadName, ownerThreadId, openTime, closeTime, parent, tasks, null);
  }

  /**
   * The "Tasks" view's text for this scope's row, in its "Scope / Task" cell: {@code <name> ·
   * <joiner>}, or the name alone when the joiner is {@code null} or blank. The joiner never starts
   * the text, so a class name cannot make Swing render the cell as HTML.
   */
  public String rowText() {
    if (joiner == null || joiner.isBlank()) {
      return name;
    }
    return name + " · " + joiner;
  }

  /** The owner-thread cell of the scope's row, by the same rule as a task's thread (#243). */
  public String displayOwnerThread() {
    return PluginTaskRecord.displayThread(ownerThreadName, ownerThreadId);
  }
}
