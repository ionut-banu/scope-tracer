package com.ionutbanu.scopetracer.analyzer;

/** Which scope names {@link RepeatedScopeStats} counts as instances of one scope. */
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
}
