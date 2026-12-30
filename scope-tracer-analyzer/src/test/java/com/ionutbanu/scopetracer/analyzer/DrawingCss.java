package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What a drawing's stylesheet says about an element, for the tests that work out where its texts
 * are (#422). It knows the selectors the drawings use: tags and classes, with a space or a {@code
 * >} between them. {@link RunPageBrowserTest} asks a browser the same.
 */
final class DrawingCss {

  private static final Pattern RULE = Pattern.compile("([^{}]+)\\{([^{}]*)}");

  /** One selector of one rule, from the outermost element to the one it styles. */
  private record Rule(List<String> parts, String body) {}

  private final List<Rule> rules = new ArrayList<>();

  DrawingCss(String stylesheet) {
    var m = RULE.matcher(stylesheet);
    while (m.find()) {
      for (var selector : m.group(1).strip().split("\\s*,\\s*")) {
        // The palettes, which hold variables only
        if (selector.contains(":root")) continue;
        assertThat(selector).matches("[a-zA-Z0-9.> -]+");
        rules.add(new Rule(List.of(selector.split("\\s+")), m.group(2)));
      }
    }
    assertThat(rules).isNotEmpty();
  }

  /**
   * The value of {@code property} for an element, or {@code none} when no rule sets it.
   *
   * @param path the element after those it is in, each as {@code tag} or {@code tag.class.class}.
   */
  String value(String property, String none, List<String> path) {
    var declared = Pattern.compile("(?:^|;)\\s*" + property + ":\\s*([^;]+?)\\s*(?:;|$)");
    String value = none;
    int best = -1;
    for (var rule : rules) {
      var m = declared.matcher(rule.body());
      if (!m.find() || !matches(rule.parts(), rule.parts().size() - 1, path, path.size() - 1)) {
        continue;
      }
      int specificity = specificity(rule.parts());
      if (specificity < best) continue;
      best = specificity;
      value = m.group(1);
    }
    return value;
  }

  /** The value of {@code property} in pixels; a rule must set it, and with its unit. */
  double pixels(String property, List<String> path) {
    String value = value(property, "", path);
    assertThat(value).as("%s of %s", property, path).matches("\\d+(\\.\\d+)?px");
    return Double.parseDouble(value.substring(0, value.length() - 2));
  }

  /** Whether {@code parts} up to {@code part} match, the last of them the element {@code at}. */
  private static boolean matches(List<String> parts, int part, List<String> path, int at) {
    if (at < 0 || !matches(parts.get(part), path.get(at))) return false;
    if (part == 0) return true;
    if (parts.get(part - 1).equals(">")) return matches(parts, part - 2, path, at - 1);
    for (int above = at - 1; above >= 0; above--) {
      if (matches(parts, part - 1, path, above)) return true;
    }
    return false;
  }

  private static boolean matches(String compound, String element) {
    var has = List.of(element.split("\\."));
    var wanted = compound.split("\\.");
    return (wanted[0].isEmpty() || wanted[0].equals(has.get(0)))
        && has.subList(1, has.size()).containsAll(Arrays.asList(wanted).subList(1, wanted.length));
  }

  private static int specificity(List<String> parts) {
    int result = 0;
    for (var part : parts) {
      if (part.equals(">")) continue;
      result += 100 * (part.split("\\.").length - 1) + (part.startsWith(".") ? 0 : 1);
    }
    return result;
  }
}
