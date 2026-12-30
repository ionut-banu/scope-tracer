package com.ionutbanu.scopetracer.analyzer;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Which runs {@link OverviewPage} holds, by {@link Run#number}: every one up to the limit of
 * scopes. Above it up to {@link #PROBLEMS} from the problem findings, one from each in turn so that
 * a large finding does not hide a small one, then up to {@link #SLOWEST} others, the slowest of
 * each kind in turn so that every kind has runs to open.
 *
 * @param held the numbers of the runs, in order.
 * @param leavesOut whether the recording has any other run.
 */
record RunSelection(Set<Integer> held, boolean leavesOut) {

  static final int PROBLEMS = 200;
  static final int SLOWEST = 100;

  /**
   * @param scopes how many scopes the recording has.
   */
  static RunSelection of(RecordingSummary summary, int scopes, int maxScopes) {
    var runs = summary.kinds().stream().flatMap(kind -> kind.runs().stream()).toList();
    var held = new TreeSet<Integer>();
    if (scopes <= maxScopes) {
      for (var run : runs) held.add(run.number());
    } else {
      holdInTurn(held, PROBLEMS, problems(summary));
      holdInTurn(held, held.size() + SLOWEST, summary.kinds().stream().map(RunSelection::slowest));
    }
    return new RunSelection(Collections.unmodifiableSet(held), held.size() < runs.size());
  }

  /** Adds one run of each list in turn, passing over those held already, up to {@code size}. */
  private static void holdInTurn(Set<Integer> held, int size, Stream<Iterator<Integer>> lists) {
    var turns = lists.collect(Collectors.toCollection(ArrayDeque::new));
    while (held.size() < size && !turns.isEmpty()) {
      var list = turns.remove();
      while (list.hasNext()) {
        if (held.add(list.next())) {
          turns.add(list);
          break;
        }
      }
    }
  }

  private static Stream<Iterator<Integer>> problems(RecordingSummary summary) {
    var numbers = new HashMap<Long, Integer>();
    for (var kind : summary.kinds()) {
      for (var run : kind.runs()) numbers.put(run.root().scopeId(), run.number());
    }
    return summary.findings().values().stream()
        .flatMap(List::stream)
        .filter(RecordingSummary::isProblem)
        .map(finding -> finding.runs().stream().map(numbers::get).iterator());
  }

  private static Iterator<Integer> slowest(KindSummary kind) {
    return kind.runs().stream()
        .filter(run -> run.duration().isPresent())
        .sorted(
            Comparator.comparing((Run run) -> run.duration().get())
                .reversed()
                .thenComparing(Run::number))
        .map(Run::number)
        .iterator();
  }

  boolean holds(Run run) {
    return held.contains(run.number());
  }
}
