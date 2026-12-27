package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The kinds of run of a recording with their findings, those that need attention first: by the
 * number of runs in a problem finding, then the number of runs, both largest first, then the key. A
 * kind with no problem finding has no such run, so it comes after every kind that has one.
 *
 * <p>A problem finding is any but {@link Finding.Slowest} and {@link Finding.FailedButAnswered}.
 *
 * <p>As for {@link KindSummary}, do not call {@code equals}, {@code hashCode} or {@code toString}
 * on a summary of deeply nested scopes.
 *
 * <pre>{@code
 * var summary = RecordingSummary.of(model, SlowCancel.DEFAULT_THRESHOLD);
 * for (var kind : summary.kinds()) {
 *   System.out.println(kind.key() + ": " + summary.findings().get(kind.key()));
 * }
 * }</pre>
 *
 * @param kinds the kinds, those that need attention first.
 * @param findings the findings of each kind by its key, possibly none, in the order of {@code
 *     kinds}.
 */
record RecordingSummary(List<KindSummary> kinds, Map<String, List<Finding>> findings) {

  /** The summary of {@code model}, with tasks slow after a cancel by {@code slowCancel}. */
  static RecordingSummary of(TraceModel model, Duration slowCancel) {
    var context = new SlowCancel.Context(model.recordingEnd(), slowCancel);
    var kinds = new ArrayList<>(KindSummary.of(Run.of(model), context));
    var byKey = new HashMap<String, List<Finding>>();
    var problemRuns = new HashMap<String, Long>();
    for (var kind : kinds) {
      var found = Finding.of(kind, context);
      byKey.put(kind.key(), found);
      problemRuns.put(
          kind.key(),
          found.stream()
              .filter(RecordingSummary::isProblem)
              .flatMap(f -> f.runs().stream())
              .distinct()
              .count());
    }
    kinds.sort(
        Comparator.comparing((KindSummary k) -> problemRuns.get(k.key()), Comparator.reverseOrder())
            .thenComparing(k -> k.runs().size(), Comparator.reverseOrder())
            .thenComparing(KindSummary::key));
    var findings = new LinkedHashMap<String, List<Finding>>();
    for (var kind : kinds) findings.put(kind.key(), byKey.get(kind.key()));
    return new RecordingSummary(List.copyOf(kinds), Collections.unmodifiableMap(findings));
  }

  private static boolean isProblem(Finding finding) {
    return switch (finding) {
      case Finding.FailedSameWay f -> true;
      case Finding.IgnoredCancel f -> true;
      case Finding.HitDeadline f -> true;
      case Finding.HiddenFailure f -> true;
      case Finding.Unfinished f -> true;
      case Finding.Slowest f -> false;
      case Finding.FailedButAnswered f -> false;
    };
  }
}
