package com.ionutbanu.scopetracer.analyzer.model;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Represents one {@code TracedScope} lifetime as reconstructed from JFR events.
 *
 * <p>The shorter constructors are the compatibility surface for code written against an earlier
 * version, which leave out the components added since (each defaults to {@code null}).
 *
 * @param scopeId globally unique monotonic ID; mirrors the {@code scopeId} stamped on every JFR
 *     event by this scope. Used as the primary key for parent-child lookup — it is unambiguous even
 *     when multiple scopes share the same name.
 * @param name the scope name supplied at construction.
 * @param ownerThreadName thread that opened and closed the scope.
 * @param ownerThreadId JFR Java thread ID of the owner thread; {@code -1} if unknown.
 * @param openTime when {@code ScopeOpenedEvent} was emitted.
 * @param closeTime when {@code ScopeClosedEvent} was emitted; {@code null} for truncated
 *     recordings.
 * @param tasks subtasks in fork order; unmodifiable.
 * @param parent reference to the parent scope and task; {@code null} for root scopes.
 * @param cancelTime the {@code startTime} of the earliest {@code ScopeCancelled} event of this
 *     scope: when its {@code Joiner} first asked to cancel it, or, for the causes of #250, when its
 *     owner entered the {@code close()} in which the JDK cancelled it. {@code null} when the scope
 *     has none: not cancelled, cancelled by a timeout of a scope traced by {@code TracedScope}
 *     (which records none), recorded before the event existed, or its event was dropped by JFR.
 * @param cancelThreadId the Java thread id of the thread that emitted the earliest {@code
 *     ScopeCancelled} of this scope, the one {@code cancelTime} is read from: the thread on which
 *     the {@code Joiner} asked to cancel, or the owner's for a {@code close()} cause. {@code null}
 *     when unknown: the scope has no {@code cancelTime}, or its event carries no thread. The report
 *     names the task of this scope that completed on this thread at or before {@code cancelTime} as
 *     the one whose completion made the joiner cancel the scope.
 * @param joiner the joiner the scope was opened with, as its {@code ScopeOpened} event names it
 *     (#156): {@code Joiner.<factory>} for one of the JDK's own, otherwise the joiner's binary
 *     class name. {@code null} when the event has no {@code joiner} field (a recording made before
 *     it existed), or the field is {@code null}, empty or blank (the producer could not name it).
 * @param cancelCause the {@code cause} of the earliest {@code ScopeCancelled} event of this scope,
 *     the one {@code cancelTime} is read from (#250), verbatim: {@code joiner}, {@code
 *     owner-interrupted}, {@code close}, or a value a later version adds, which the report shows as
 *     cancelled with no cause. {@code joiner} when that event has no {@code cause} field (recorded
 *     before it existed, when the joiner was the only cause). {@code null} when the scope has no
 *     {@code cancelTime}, and in a record built with the constructors from before this component,
 *     whose cancel is read as the joiner's ({@link CancelCause#isJoiner(String)}).
 * @param timeout the timeout the scope was opened with, as its {@code ScopeOpened} event's {@code
 *     timeoutNanos} gives it (#66): {@code null} when none was recorded (no timeout, a producer
 *     that cannot read it, a recording from before the field, or {@code 0}), {@link Duration#ZERO}
 *     for {@code -1} (a zero or negative timeout, which the JDK accepts), otherwise the configured
 *     duration.
 * @param join what the owner's {@code join()} did, as the scope's {@code ScopeClosed} event says
 *     (#399). {@code null} when it is not recorded: a recording made before those fields, a
 *     producer that did not know, or a scope with no {@code closeTime}.
 */
public record ScopeRecord(
    long scopeId,
    String name,
    String ownerThreadName,
    long ownerThreadId,
    Instant openTime,
    Instant closeTime,
    List<TaskRecord> tasks,
    ParentRef parent,
    Instant cancelTime,
    Long cancelThreadId,
    String joiner,
    String cancelCause,
    Duration timeout,
    JoinFact join) {

  /**
   * The answers of {@link #findCancellingFork()} for the scopes asked about last, each in the place
   * its {@code scopeId} gives it. That method reads every task, and {@link
   * #cancelledByItsOwnFork(TaskRecord)} is asked once per task, so without this a scope's tasks
   * would be read a quadratic number of times (#378). There are several places because a walk of a
   * run goes from a scope to those inside it and back (#404), and a fixed number so that nothing
   * accumulates. The scope is held weakly and matched by identity ({@code equals} and {@code
   * hashCode} read every task); one that lost its place is only computed again. A record cannot
   * hold this in an instance field.
   */
  private static final AtomicReferenceArray<CancellingFork> CANCELLING_FORKS =
      new AtomicReferenceArray<>(256);

  private record CancellingFork(WeakReference<ScopeRecord> scope, TaskRecord fork) {}

  /**
   * A scope whose {@code join} is not recorded: the components before {@code join} was added, which
   * every caller written before it still uses. {@code join} is {@code null}.
   *
   * <pre>{@code
   * var scope =
   *     new ScopeRecord(
   *         1, "checkout", "main", 1, open, close, tasks, null, null, null, joiner, null, timeout);
   * }</pre>
   */
  public ScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      List<TaskRecord> tasks,
      ParentRef parent,
      Instant cancelTime,
      Long cancelThreadId,
      String joiner,
      String cancelCause,
      Duration timeout) {
    this(
        scopeId,
        name,
        ownerThreadName,
        ownerThreadId,
        openTime,
        closeTime,
        tasks,
        parent,
        cancelTime,
        cancelThreadId,
        joiner,
        cancelCause,
        timeout,
        null);
  }

  /**
   * A scope whose timeout is not given: the components before {@code timeout} was added, which
   * every caller written before it still uses. {@code timeout} is {@code null}.
   *
   * <pre>{@code
   * var scope =
   *     new ScopeRecord(
   *         1, "checkout", "main", 1, open, close, tasks, null, cancelTime, threadId, joiner, "joiner");
   * }</pre>
   */
  public ScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      List<TaskRecord> tasks,
      ParentRef parent,
      Instant cancelTime,
      Long cancelThreadId,
      String joiner,
      String cancelCause) {
    this(
        scopeId,
        name,
        ownerThreadName,
        ownerThreadId,
        openTime,
        closeTime,
        tasks,
        parent,
        cancelTime,
        cancelThreadId,
        joiner,
        cancelCause,
        null);
  }

  /**
   * A scope whose cancel cause is not given: the components before {@code cancelCause} was added,
   * which every caller written before it still uses. {@code cancelCause} is {@code null}.
   *
   * <pre>{@code
   * var scope =
   *     new ScopeRecord(
   *         1, "checkout", "main", 1, open, close, tasks, null, cancelTime, threadId, joiner);
   * }</pre>
   */
  public ScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      List<TaskRecord> tasks,
      ParentRef parent,
      Instant cancelTime,
      Long cancelThreadId,
      String joiner) {
    this(
        scopeId,
        name,
        ownerThreadName,
        ownerThreadId,
        openTime,
        closeTime,
        tasks,
        parent,
        cancelTime,
        cancelThreadId,
        joiner,
        null);
  }

  /**
   * A scope whose joiner is not named: the components before {@code joiner} was added, which every
   * caller written before it still uses.
   *
   * <pre>{@code
   * var scope =
   *     new ScopeRecord(1, "checkout", "main", 1, open, close, tasks, null, cancelTime, threadId);
   * }</pre>
   */
  public ScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      List<TaskRecord> tasks,
      ParentRef parent,
      Instant cancelTime,
      Long cancelThreadId) {
    this(
        scopeId,
        name,
        ownerThreadName,
        ownerThreadId,
        openTime,
        closeTime,
        tasks,
        parent,
        cancelTime,
        cancelThreadId,
        null);
  }

  /**
   * A scope with no {@code cancelTime}: the components before {@code cancelTime} was added, which
   * every caller written before it still uses.
   *
   * <pre>{@code
   * var scope = new ScopeRecord(1, "checkout", "main", 1, open, close, tasks, null);
   * }</pre>
   */
  public ScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      List<TaskRecord> tasks,
      ParentRef parent) {
    this(scopeId, name, ownerThreadName, ownerThreadId, openTime, closeTime, tasks, parent, null);
  }

  /**
   * Whether {@code task}, one of this scope's tasks, was forked into it after its joiner had
   * cancelled it, and so never ran: this scope has a {@code closeTime} and a {@code cancelTime},
   * and the task has no {@code completionTime} and a {@code forkTime} at or after the {@code
   * cancelTime}, whatever the cancel's cause. The JDK does not start a task forked into a cancelled
   * scope, so such a task has no completion event although none was dropped (spec §2, "Event
   * loss"). {@link TraceModel#missingEvents()} does not count it, nor does the analyzer's warning
   * about tasks without a completion event.
   *
   * <p>False for a task forked before the {@code cancelTime}, whose completion was dropped; for
   * every task of a scope with no {@code cancelTime} (cancelled some other way, or recorded before
   * {@code ScopeCancelled} existed); and for every task of a scope with no {@code closeTime}, which
   * had not finished.
   *
   * <pre>{@code
   * long neverRan = scope.tasks().stream().filter(scope::notStartedAfterCancel).count();
   * }</pre>
   *
   * @param task a task of this scope.
   * @return whether the task was forked after this scope's cancellation and has no completion.
   */
  public boolean notStartedAfterCancel(TaskRecord task) {
    return closeTime != null
        && cancelTime != null
        && task.completionTime() == null
        && task.forkTime() != null
        && !task.forkTime().isBefore(cancelTime);
  }

  /**
   * Whether {@code task}, one of this scope's tasks, is the fork whose own {@code onFork} made the
   * joiner cancel this scope, and so never ran (#260). The JDK calls {@code onFork} inside {@code
   * fork()}, on the owner's thread, after both producers have committed the task's {@code
   * TaskForked}; when it returns {@code true} the JDK cancels the scope and does not start the
   * task, which has no completion event although none was dropped. {@code onComplete} is called on
   * a subtask's thread instead, so a {@code ScopeCancelled} on the owner's thread can only come
   * from {@code onFork}.
   *
   * <p>True when all of these hold: this scope has a {@code closeTime} and a {@code cancelTime};
   * its {@code cancelThreadId} is not {@code null}, its {@code ownerThreadId} is not {@code -1},
   * and the two are equal; the task has no {@code completionTime} and a {@code forkTime} at or
   * before the {@code cancelTime}; and no other task of this scope forked at or before the {@code
   * cancelTime} has a higher {@code taskId}, because the owner forks one task at a time. When the
   * latest of them sits exactly on the {@code cancelTime} tick and the one before it, strictly
   * earlier, has no completion either, the earlier one is taken: the fork on the tick is excused as
   * {@link #notStartedAfterCancel(TaskRecord)} whichever it was (#271). Only this scope's own
   * cancel counts: a parent's or a child's cancel excuses nothing, even on this scope's owner
   * thread. If the cancelling fork's own {@code TaskForked} was dropped, the fork before it is
   * taken for it, and is excused when its completion was dropped too; the recording cannot reveal
   * that double loss.
   *
   * <p>Asked about the tasks of one scope in turn, this takes amortised constant time.
   *
   * <p>The rule is valid only for a cancel the joiner asked for: false unless {@code cancelCause}
   * is {@code joiner} ({@link CancelCause#isJoiner(String)}). The {@code owner-interrupted} and
   * {@code close} causes of #250 are committed on the owner's thread too, at {@code close()} entry,
   * and excuse no fork; nor does a cause this version does not know.
   *
   * <pre>{@code
   * scope.tasks().stream()
   *     .filter(scope::cancelledByItsOwnFork)
   *     .forEach(t -> System.out.println("#" + t.taskId() + " cancelled the scope in onFork"));
   * }</pre>
   *
   * @param task a task of this scope.
   * @return whether the task's own fork made this scope's joiner cancel it and it has no
   *     completion.
   */
  public boolean cancelledByItsOwnFork(TaskRecord task) {
    if (closeTime == null
        || cancelTime == null
        || !CancelCause.isJoiner(cancelCause)
        || cancelThreadId == null
        || ownerThreadId == -1
        || cancelThreadId.longValue() != ownerThreadId
        || task.completionTime() != null
        || task.forkTime() == null
        || task.forkTime().isAfter(cancelTime)) {
      return false;
    }
    var cancelling = cancellingFork();
    return cancelling != null && cancelling.taskId() == task.taskId();
  }

  /** {@link #findCancellingFork()}, computed once while this scope keeps its place. */
  private TaskRecord cancellingFork() {
    int place = Math.floorMod(scopeId, CANCELLING_FORKS.length());
    var last = CANCELLING_FORKS.get(place);
    if (last != null && last.scope().refersTo(this)) {
      return last.fork();
    }
    var fork = findCancellingFork();
    CANCELLING_FORKS.set(place, new CancellingFork(new WeakReference<>(this), fork));
    return fork;
  }

  /**
   * The fork taken for the one whose {@code onFork} cancelled this scope: the task with the highest
   * {@code taskId} forked at or before {@code cancelTime}. When that task sits exactly on the
   * {@code cancelTime} tick and has no completion, the clock cannot say whether it is the
   * cancelling fork or a fork made after the cancel, which is already excused as {@link
   * #notStartedAfterCancel(TaskRecord)} either way; the highest {@code taskId} strictly before the
   * tick is taken instead, when it has no completion (one with a completion ran, so did not
   * cancel). #271.
   */
  private TaskRecord findCancellingFork() {
    TaskRecord top = null;
    TaskRecord before = null;
    for (var t : tasks) {
      var fork = t.forkTime();
      if (fork == null || fork.isAfter(cancelTime)) {
        continue;
      }
      if (top == null || t.taskId() > top.taskId()) {
        top = t;
      }
      if (fork.isBefore(cancelTime) && (before == null || t.taskId() > before.taskId())) {
        before = t;
      }
    }
    if (top != null
        && top.forkTime().equals(cancelTime)
        && top.completionTime() == null
        && before != null
        && before.completionTime() == null) {
      return before;
    }
    return top;
  }

  /**
   * Whether {@code task}, one of this scope's tasks, was never started by the JDK because of this
   * scope's cancellation, and so has no completion event although none was dropped: forked after
   * the cancel ({@link #notStartedAfterCancel(TaskRecord)}), or the fork whose own {@code onFork}
   * caused it ({@link #cancelledByItsOwnFork(TaskRecord)}). {@link TraceModel#missingEvents()} does
   * not count such a task, nor does the analyzer's warning about tasks without a completion event.
   *
   * <pre>{@code
   * long missing =
   *     scope.tasks().stream()
   *         .filter(t -> t.completionTime() == null && !scope.neverStarted(t))
   *         .count();
   * }</pre>
   *
   * @param task a task of this scope.
   * @return whether the task never ran because this scope was cancelled.
   */
  public boolean neverStarted(TaskRecord task) {
    return notStartedAfterCancel(task) || cancelledByItsOwnFork(task);
  }

  /**
   * A scope whose cancelling thread is unknown: the components before {@code cancelThreadId} was
   * added, which every caller written before it still uses. Its cancelled tasks name no cancelling
   * task.
   *
   * <pre>{@code
   * var scope = new ScopeRecord(1, "checkout", "main", 1, open, close, tasks, null, cancelTime);
   * }</pre>
   */
  public ScopeRecord(
      long scopeId,
      String name,
      String ownerThreadName,
      long ownerThreadId,
      Instant openTime,
      Instant closeTime,
      List<TaskRecord> tasks,
      ParentRef parent,
      Instant cancelTime) {
    this(
        scopeId,
        name,
        ownerThreadName,
        ownerThreadId,
        openTime,
        closeTime,
        tasks,
        parent,
        cancelTime,
        null);
  }

  /**
   * Identifies the task inside a parent scope that directly contains this scope.
   *
   * @param parentScopeId {@code scopeId} of the parent {@code TracedScope}. Used as the lookup key
   *     in the renderer; unambiguous even when multiple scopes share the same name.
   * @param scopeName display name of the parent scope (used for breadcrumb rendering only).
   * @param taskId task ID within the parent scope that opened this scope.
   */
  public record ParentRef(long parentScopeId, String scopeName, long taskId) {}
}
