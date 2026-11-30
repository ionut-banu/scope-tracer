package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * The nesting detection {@link JfrParser} used before #92, kept as the reference the linear {@link
 * ScopeNesting} is compared with in {@link ScopeNestingTest}. The method body is the old one,
 * copied verbatim from {@code main} at e92828d; only {@code ForkData} and {@code CompletionData}
 * are cut down to the components it reads. It tests every scope against every completion in every
 * other scope, and when two tasks qualify it returns whichever {@code HashMap} order reaches first,
 * so it is compared only on inputs where no thread id executes more than one task.
 */
final class QuadraticNestingReference {

  private QuadraticNestingReference() {}

  record ForkData(Instant forkTime) {}

  record CompletionData(Instant completionTime, long executingThreadId) {}

  /**
   * Detects parent-child relationships between scopes. Scope B is a child of task T in scope A
   * when: (1) B's owner thread ID matches the executing thread ID of T's completion event, and (2)
   * B's {@code [openTime, closeTime]} interval is contained within T's {@code [forkTime,
   * completionTime]}.
   */
  static Map<Long, ScopeRecord.ParentRef> detectNesting(
      Map<Long, Instant> scopeOpens,
      Map<Long, Instant> scopeCloses,
      Map<Long, Long> scopeOwnerThreadIds,
      Map<Long, Map<Long, ForkData>> forks,
      Map<Long, Map<Long, CompletionData>> completions,
      Map<Long, String> scopeNames) {

    var parentRefs = new HashMap<Long, ScopeRecord.ParentRef>();

    for (var scopeBId : scopeOpens.keySet()) {
      long ownerThreadId = scopeOwnerThreadIds.getOrDefault(scopeBId, -1L);
      if (ownerThreadId == -1L) continue;

      Instant bOpen = scopeOpens.get(scopeBId);
      Instant bClose = scopeCloses.get(scopeBId);

      outer:
      for (var scopeAId : completions.keySet()) {
        if (scopeAId.equals(scopeBId) || !scopeOpens.containsKey(scopeAId)) continue;
        var aForks = forks.getOrDefault(scopeAId, Map.of());
        for (var entry : completions.get(scopeAId).entrySet()) {
          long taskId = entry.getKey();
          var completion = entry.getValue();
          if (completion.executingThreadId() != ownerThreadId) continue;

          var forkData = aForks.get(taskId);
          if (forkData == null) continue;

          Instant tFork = forkData.forkTime();
          Instant tDone = completion.completionTime();

          boolean openedAfterFork = bOpen != null && bOpen.compareTo(tFork) >= 0;
          boolean closedBeforeCompletion =
              bClose == null || tDone == null || bClose.compareTo(tDone) <= 0;

          if (openedAfterFork && closedBeforeCompletion) {
            String parentName = scopeNames.getOrDefault(scopeAId, "<unknown>");
            parentRefs.put(scopeBId, new ScopeRecord.ParentRef(scopeAId, parentName, taskId));
            break outer;
          }
        }
      }
    }

    return parentRefs;
  }
}
