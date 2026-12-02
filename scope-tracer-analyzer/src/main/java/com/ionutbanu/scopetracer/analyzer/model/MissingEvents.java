package com.ionutbanu.scopetracer.analyzer.model;

/**
 * What a recording lacks, as counts: the events the model needed and the file does not hold. Two
 * tiers, because the data can prove loss for one and not the other (spec §2, "Event loss").
 *
 * <p><b>Had not finished</b> ({@link #anyUnfinished()}): a scope with no {@code ScopeClosed}, and
 * the tasks in such a scope with no completion event. They were still running when the recording
 * was written (a dump of a running program, a {@code dumponexit} with a scope open on a daemon
 * thread), or JFR dropped their end events; the recording cannot tell which, so this is never
 * called loss.
 *
 * <p><b>Missing</b> ({@link #anyMissing()}): a task with no completion event in a scope that has a
 * {@code ScopeClosed} ({@code ScopeClosed} is emitted after every task thread has finished, so the
 * completion is not in the file), unless the JDK never started it because the scope was cancelled
 * ({@link ScopeRecord#neverStarted(TaskRecord)}): it was forked at or after the scope's {@code
 * cancelTime}, or it is the fork whose own {@code onFork} made the joiner cancel; such a task is
 * counted nowhere; a completion event whose scope has a {@code ScopeOpened} but whose {@code
 * TaskForked} is not in the file; and the events of a scope with no {@code ScopeOpened}. The last
 * two cannot be placed in the model and are left out of it.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * MissingEvents missing = JfrParser.parse(Path.of("recording.jfr")).missingEvents();
 * if (missing.anyMissing()) {
 *   System.out.println(missing.tasksWithoutCompletionInClosedScopes() + " completions missing");
 * }
 * if (missing.anyUnfinished()) {
 *   System.out.println(missing.scopesWithoutClose() + " scopes had not closed");
 * }
 * }</pre>
 *
 * @param scopesWithoutClose scopes in the model with no {@code ScopeClosed} ({@code closeTime}
 *     null), nested ones included, counted by {@code scopeId}.
 * @param tasksWithoutCompletionInOpenScopes tasks in the model with no completion event, in a scope
 *     with no {@code ScopeClosed}.
 * @param tasksWithoutCompletionInClosedScopes tasks in the model with no completion event, in a
 *     scope that has a {@code ScopeClosed}, except a task the JDK never started because that scope
 *     was cancelled ({@link ScopeRecord#neverStarted(TaskRecord)}).
 * @param completionsWithoutFork distinct {@code (scopeId, taskId)} pairs with a completion event
 *     ({@code TaskSucceeded}, {@code TaskFailed} or {@code TaskCancelled}) whose scope has a {@code
 *     ScopeOpened} and no {@code TaskForked} for that task; left out of the model.
 * @param scopesWithoutOpen distinct {@code scopeId}s with at least one scope-tracer event and no
 *     {@code ScopeOpened}; left out of the model.
 * @param eventsWithoutOpen the number of scope-tracer events (of the seven types) carrying one of
 *     those {@code scopeId}s.
 */
public record MissingEvents(
    long scopesWithoutClose,
    long tasksWithoutCompletionInOpenScopes,
    long tasksWithoutCompletionInClosedScopes,
    long completionsWithoutFork,
    long scopesWithoutOpen,
    long eventsWithoutOpen) {

  /** Nothing missing and nothing unfinished: every count is zero. */
  public static final MissingEvents NONE = new MissingEvents(0, 0, 0, 0, 0, 0);

  /**
   * Whether any event is missing from the recording: a task with no completion although its scope
   * closed, a completion with no {@code TaskForked}, or a scope with no {@code ScopeOpened}.
   */
  public boolean anyMissing() {
    return tasksWithoutCompletionInClosedScopes > 0
        || completionsWithoutFork > 0
        || scopesWithoutOpen > 0
        || eventsWithoutOpen > 0;
  }

  /**
   * Whether any scope had not finished when the recording ended: a scope with no {@code
   * ScopeClosed}, or a task in one with no completion event.
   */
  public boolean anyUnfinished() {
    return scopesWithoutClose > 0 || tasksWithoutCompletionInOpenScopes > 0;
  }
}
