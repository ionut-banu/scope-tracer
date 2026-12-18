package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which consecutive root scopes the report folds into one collapsible group, and its statistics.
 */
final class ScopeGrouping {

  private ScopeGrouping() {}

  /**
   * Strips a trailing numeric suffix (e.g. {@code "order-19"} → {@code "order"}) to group
   * repeatedly-named scopes. Names without a numeric suffix are returned unchanged.
   */
  static String groupKey(String name) {
    int lastDash = name.lastIndexOf('-');
    if (lastDash <= 0) return name;
    String suffix = name.substring(lastDash + 1);
    boolean numericSuffix = !suffix.isEmpty() && suffix.chars().allMatch(Character::isDigit);
    return numericSuffix ? name.substring(0, lastDash) : name;
  }

  /**
   * Extracts the trailing numeric suffix from a scope name (the part after the last {@code -} when
   * it consists entirely of digits), or {@code ""} when the name has no such suffix.
   *
   * <p>Examples: {@code "order-processing-001"} → {@code "001"}, {@code "checkout-flow"} → {@code
   * ""}.
   */
  private static String numericSuffix(String name) {
    int lastDash = name.lastIndexOf('-');
    if (lastDash < 0) return "";
    String suffix = name.substring(lastDash + 1);
    return (!suffix.isEmpty() && suffix.chars().allMatch(Character::isDigit)) ? suffix : "";
  }

  /**
   * Returns the set of numeric suffixes that appear across ≥ 2 distinct base names in {@code
   * rootScopes}. Such suffixes are "correlated" — they identify pipeline stages of the same request
   * instance (e.g. {@code "001"} shared by {@code order-processing-001} and {@code
   * order-dispatch-001}).
   */
  static Set<String> findCorrelatedSuffixes(List<ScopeRecord> rootScopes) {
    var suffixToBaseNames = new HashMap<String, Set<String>>();
    for (var scope : rootScopes) {
      String suffix = numericSuffix(scope.name());
      if (!suffix.isEmpty()) {
        suffixToBaseNames.computeIfAbsent(suffix, k -> new HashSet<>()).add(groupKey(scope.name()));
      }
    }
    var correlated = new HashSet<String>();
    for (var entry : suffixToBaseNames.entrySet()) {
      if (entry.getValue().size() >= 2) correlated.add(entry.getKey());
    }
    return correlated;
  }

  /**
   * Returns the effective group key for {@code scope} given the pre-computed set of correlated
   * suffixes. Correlated-suffix scopes are keyed by their suffix; all others by their base name.
   */
  static String effectiveKey(ScopeRecord scope, Set<String> correlatedSuffixes) {
    String suffix = numericSuffix(scope.name());
    return (!suffix.isEmpty() && correlatedSuffixes.contains(suffix))
        ? suffix
        : groupKey(scope.name());
  }

  /** Returns a one-line stat summary for use in a group {@code <summary>} element. */
  static String computeGroupStats(List<ScopeRecord> group) {
    long succeeded =
        group.stream().filter(s -> "success".equals(HtmlRenderer.scopeOutcome(s))).count();
    long failed = group.stream().filter(s -> "failed".equals(HtmlRenderer.scopeOutcome(s))).count();
    var durations =
        group.stream()
            .filter(s -> s.closeTime() != null)
            .map(s -> Duration.between(s.openTime(), s.closeTime()).toNanos())
            .sorted()
            .toList();
    var out = new StringBuilder();
    out.append(succeeded).append("/").append(group.size()).append(" success");
    if (failed > 0) out.append(", ").append(failed).append(" failed");
    if (!durations.isEmpty()) {
      out.append(" · median ")
          .append(formatDuration(Duration.ofNanos(RepeatedScopeStats.median(durations))));
    }
    return out.toString();
  }
}
