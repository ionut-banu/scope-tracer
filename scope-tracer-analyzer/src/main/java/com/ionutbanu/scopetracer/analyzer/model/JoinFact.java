package com.ionutbanu.scopetracer.analyzer.model;

import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import java.util.Set;

/**
 * What a scope's {@code ScopeClosed} event says the owner's {@code join()} did (#399), {@link
 * ScopeRecord#join()}. A scope has one only when the recording says so: none for a recording made
 * before the fields existed, for a producer that did not know, and for a scope with no {@code
 * ScopeClosed}.
 *
 * <pre>{@code
 * for (var scope : model.scopes()) {
 *   if (scope.join() != null && scope.join().threw()) {
 *     System.out.println(scope.name() + ": " + scope.join().exceptionType());
 *   }
 * }
 * }</pre>
 *
 * @param outcome {@code returned}, {@code threw}, {@code interrupted} or {@code not-called}; never
 *     {@code null}.
 * @param exceptionType the binary class name of what {@code join()} threw; {@code null} when it did
 *     not throw, or the recording does not name it.
 * @param timedOut whether {@code join()} found the scope's deadline passed, whether it then
 *     returned or threw. {@code false} makes no claim.
 */
public record JoinFact(String outcome, String exceptionType, boolean timedOut) {

  private static final Set<String> KNOWN =
      Set.of(
          ScopeClosedEvent.JOIN_RETURNED,
          ScopeClosedEvent.JOIN_THREW,
          ScopeClosedEvent.JOIN_INTERRUPTED,
          ScopeClosedEvent.JOIN_NOT_CALLED);

  /**
   * The fact three field values give, or {@code null} when they record none: {@code outcome} is
   * {@code null}, blank or a value this version does not know. A blank {@code exceptionType} reads
   * as {@code null}.
   */
  public static JoinFact read(String outcome, String exceptionType, boolean timedOut) {
    if (outcome == null || !KNOWN.contains(outcome)) return null;
    boolean named = exceptionType != null && !exceptionType.isBlank();
    return new JoinFact(outcome, named ? exceptionType : null, timedOut);
  }

  /** Whether {@code join()} threw, other than for an interrupt of its owner. */
  public boolean threw() {
    return ScopeClosedEvent.JOIN_THREW.equals(outcome);
  }

  /** Whether no {@code join()} completed: its owner was interrupted in it, or never called it. */
  public boolean incomplete() {
    return ScopeClosedEvent.JOIN_INTERRUPTED.equals(outcome) || notCalled();
  }

  /** Whether the scope was closed and its owner never called {@code join()}. */
  public boolean notCalled() {
    return ScopeClosedEvent.JOIN_NOT_CALLED.equals(outcome);
  }
}
