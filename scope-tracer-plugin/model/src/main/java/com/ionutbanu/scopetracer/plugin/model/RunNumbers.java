package com.ionutbanu.scopetracer.plugin.model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The report's number of each run (#445), the {@code N} of its {@code #run-N}: the place of the
 * run's root scope, from 1, among the root scopes in the JSON's order. This is the analyzer's own
 * rule ({@code Run.of}): of scopes with one id only the first counts, and a root has no parent or
 * one that the recording does not hold. A scope that is no root, a scope on a parent loop included,
 * has no number.
 *
 * <pre>{@code
 * List<Integer> numbers = RunNumbers.of(model.scopes()).ofRuns(finding.runs());
 * }</pre>
 */
public final class RunNumbers {

  private final Map<Long, Integer> byRoot;

  private RunNumbers(Map<Long, Integer> byRoot) {
    this.byRoot = byRoot;
  }

  /** The numbers of the runs of {@code scopes}, all of a recording's in the JSON's order. */
  public static RunNumbers of(List<PluginScopeRecord> scopes) {
    var byId = new LinkedHashMap<Long, PluginScopeRecord>();
    for (var scope : scopes) byId.putIfAbsent(scope.scopeId(), scope);
    var byRoot = new HashMap<Long, Integer>();
    for (var scope : byId.values()) {
      if (scope.parent() == null || !byId.containsKey(scope.parent().parentScopeId())) {
        byRoot.put(scope.scopeId(), byRoot.size() + 1);
      }
    }
    return new RunNumbers(byRoot);
  }

  /** The numbers of the runs with these roots, in this order, without those that have none. */
  public List<Integer> ofRuns(List<Long> rootScopeIds) {
    var numbers = new ArrayList<Integer>(rootScopeIds.size());
    for (var id : rootScopeIds) {
      var number = byRoot.get(id);
      if (number != null) numbers.add(number);
    }
    return List.copyOf(numbers);
  }
}
