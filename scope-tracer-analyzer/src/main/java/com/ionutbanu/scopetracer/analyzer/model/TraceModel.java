package com.ionutbanu.scopetracer.analyzer.model;

import java.time.Instant;
import java.util.List;

/**
 * The complete trace parsed from a single {@code .jfr} recording. Scopes are sorted by {@link
 * ScopeRecord#openTime()}.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * TraceModel model = JfrParser.parse(Path.of("recording.jfr"));
 * for (ScopeRecord scope : model.scopes()) {
 *   System.out.println(scope.name() + ": " + scope.tasks().size() + " task(s)");
 * }
 * MissingEvents missing = model.missingEvents();
 * if (missing.anyMissing() || missing.anyUnfinished()) {
 *   System.out.println("incomplete recording: " + missing);
 * }
 * }</pre>
 *
 * @param scopes all {@code TracedScope} lifetimes found in the recording; unmodifiable.
 * @param leftOut what the recording held that {@code scopes} cannot show; {@link LeftOut#NONE} when
 *     the model was not read from a file, and in place of {@code null}.
 * @param recordingEnd the latest {@code startTime} of any event in the recording, of any type, the
 *     jdk.* ones included: the last moment the recording is known to cover (#251). A task with no
 *     completion in a cancelled scope with no close was still running at least until then; a later
 *     end gives a larger lower bound, still valid. {@code null} when the model was not read from a
 *     file, or the file held no event.
 */
public record TraceModel(List<ScopeRecord> scopes, LeftOut leftOut, Instant recordingEnd) {

  /** {@code null} for {@code leftOut} is {@link LeftOut#NONE}. */
  public TraceModel {
    if (leftOut == null) leftOut = LeftOut.NONE;
  }

  /** A model of {@code scopes} with nothing left out, as for a model not read from a file. */
  public TraceModel(List<ScopeRecord> scopes) {
    this(scopes, LeftOut.NONE, null);
  }

  /** A model with no known recording end: the components before {@code recordingEnd} was added. */
  public TraceModel(List<ScopeRecord> scopes, LeftOut leftOut) {
    this(scopes, leftOut, null);
  }

  /**
   * What the recording lacks. The first three counts are derived from {@link #scopes()}: scopes
   * with no {@code closeTime}, and tasks with no {@code completionTime} split by whether their
   * scope has a {@code closeTime}, leaving out a task the JDK never started because its closed
   * scope was cancelled ({@link ScopeRecord#neverStarted(TaskRecord)}): forked after the cancel, or
   * the fork whose own {@code onFork} caused it. The last three are {@link #leftOut()}'s.
   */
  public MissingEvents missingEvents() {
    long scopesWithoutClose = 0;
    long inOpenScopes = 0;
    long inClosedScopes = 0;
    for (var scope : scopes) {
      boolean closed = scope.closeTime() != null;
      if (!closed) scopesWithoutClose++;
      for (var task : scope.tasks()) {
        if (task.completionTime() != null || scope.neverStarted(task)) continue;
        if (closed) inClosedScopes++;
        else inOpenScopes++;
      }
    }
    return new MissingEvents(
        scopesWithoutClose,
        inOpenScopes,
        inClosedScopes,
        leftOut.completionsWithoutFork(),
        leftOut.scopesWithoutOpen(),
        leftOut.eventsWithoutOpen());
  }

  /**
   * Events in the recording that cannot be placed in {@link TraceModel#scopes()}, counted while the
   * file was read.
   *
   * <h2>Usage</h2>
   *
   * <pre>{@code
   * TraceModel.LeftOut leftOut = JfrParser.parse(Path.of("recording.jfr")).leftOut();
   * if (leftOut.scopesWithoutOpen() > 0) {
   *   System.out.println(leftOut.eventsWithoutOpen() + " events of scopes with no ScopeOpened");
   * }
   * }</pre>
   *
   * @param completionsWithoutFork distinct {@code (scopeId, taskId)} pairs with a completion event
   *     whose scope has a {@code ScopeOpened} and no {@code TaskForked} for that task.
   * @param scopesWithoutOpen distinct {@code scopeId}s with at least one scope-tracer event and no
   *     {@code ScopeOpened}.
   * @param eventsWithoutOpen the number of scope-tracer events carrying one of those {@code
   *     scopeId}s.
   */
  public record LeftOut(
      long completionsWithoutFork, long scopesWithoutOpen, long eventsWithoutOpen) {

    /** Nothing left out. */
    public static final LeftOut NONE = new LeftOut(0, 0, 0);
  }
}
