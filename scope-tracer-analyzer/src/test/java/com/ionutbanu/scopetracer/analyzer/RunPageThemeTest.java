package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The colours of the run view's page (#414), read from its whole stylesheet: only the palettes'
 * variables, defined alike in light and dark, and the contrast of what the page adds.
 */
class RunPageThemeTest {

  private static final String LIGHT = ":root";
  private static final String DARK = ":root[data-theme=\"dark\"]";
  private static final String DARK_BY_PREFERENCE = ":root:not([data-theme=\"light\"])";
  private static final List<String> PALETTES = List.of(LIGHT, DARK, DARK_BY_PREFERENCE);

  private static final double TEXT = 4.5;
  private static final double MARK = 3;

  /** A rule with the {@code @media} it is in, or an empty string. */
  private record Rule(String media, String selector, Map<String, String> declarations) {}

  private static String page() {
    var scopes = new ArrayList<>(RunPageTest.failingRun(1, "order", 0));
    scopes.addAll(RunPageTest.failingRun(4, "order", 1000));
    return RunPageTest.render(new TraceModel(scopes));
  }

  private static String css() {
    var html = page();
    assertThat(html.split("<style", -1)).hasSize(2);
    return html.substring(html.indexOf("<style>") + 7, html.indexOf("</style>"));
  }

  private static List<Rule> rules() {
    var rules = new ArrayList<Rule>();
    var css = css().replaceAll("(?s)/\\*.*?\\*/", "");
    var token = Pattern.compile("\\s*(?:(@media[^{]*)\\{|(\\})|([^{}]+)\\{([^}]*)\\})");
    var m = token.matcher(css);
    String media = "";
    int at = 0;
    while (m.find(at) && m.start() == at) {
      at = m.end();
      if (m.group(1) != null) media = m.group(1).strip();
      else if (m.group(2) != null) media = "";
      else rules.add(new Rule(media, m.group(3).strip(), declarations(m.group(4))));
    }
    assertThat(css.substring(at)).as("all of the stylesheet was read").isBlank();
    return rules;
  }

  private static Map<String, String> declarations(String body) {
    var result = new LinkedHashMap<String, String>();
    for (var declaration : body.split(";")) {
      if (declaration.isBlank()) continue;
      var pair = declaration.split(":", 2);
      result.put(pair[0].strip(), pair[1].strip());
    }
    return result;
  }

  private static Map<String, String> palette(String selector) {
    var all = new LinkedHashMap<String, String>();
    for (var rule : rules()) {
      if (!rule.selector().equals(selector)) continue;
      rule.declarations()
          .forEach(
              (name, value) -> {
                if (name.startsWith("--")) all.put(name, value);
              });
    }
    return all;
  }

  /** The value of {@code property} in the last rule for exactly {@code selector}. */
  private static String value(String selector, String property) {
    String found = null;
    for (var rule : rules()) {
      if (!List.of(rule.selector().split(",\\s*")).contains(selector)) continue;
      found = rule.declarations().getOrDefault(property, found);
    }
    assertThat(found).as("%s of %s", property, selector).isNotNull();
    return found;
  }

  /** The variable {@code property} of {@code selector} is made of. */
  private static String variable(String selector, String property) {
    var m = Pattern.compile("var\\((--[a-z-]+)\\)").matcher(value(selector, property));
    assertThat(m.find()).as("%s of %s is a variable", property, selector).isTrue();
    return m.group(1);
  }

  private static void contrast(String what, String colour, String on, double least) {
    for (var name : List.of(LIGHT, DARK)) {
      var palette = palette(name);
      assertThat(palette).containsKeys(colour, on);
      assertThat(ratio(palette.get(colour), palette.get(on)))
          .as("%s: %s on %s in %s", what, colour, on, name)
          .isGreaterThanOrEqualTo(least);
    }
  }

  // ── the palettes ───────────────────────────────────────────────────────────

  @Test
  void allPalettesDefineTheSameVariables() {
    var light = palette(LIGHT);
    var dark = palette(DARK);
    assertThat(light).containsKeys("--bg", "--ignored-text", "--deadline-line");
    assertThat(dark.keySet()).isEqualTo(light.keySet());
    assertThat(palette(DARK_BY_PREFERENCE)).isEqualTo(dark);
  }

  @Test
  void everyVariableUsedIsDefined() {
    var used = Pattern.compile("var\\((--[a-z-]+)\\)").matcher(page()).results();
    assertThat(palette(LIGHT).keySet()).containsAll(used.map(m -> m.group(1)).toList());
  }

  @Test
  void noLiteralColourOutsideThePalettes() {
    var colour =
        Pattern.compile(
            "#[0-9a-fA-F]{3,8}\\b|\\b(rgb|hsl|hwb|lab|lch|oklab|oklch|color)a?\\(|"
                + "\\b(black|white|red|green|blue|gr[ae]y|orange|yellow|purple|silver)\\b");
    for (var rule : rules()) {
      if (PALETTES.contains(rule.selector())) continue;
      rule.declarations()
          .forEach(
              (name, value) -> assertThat(value).as(rule.selector()).doesNotContainPattern(colour));
    }
    var fills = List.of("#4caf50", "#e53935", "#fb8c00", "#9e9e9e", "#1565c0", "#d97706");
    var html = page();
    var body = html.substring(html.indexOf("<body>")).replaceAll("(?s)<script.*?</script>", "");
    var styles = Pattern.compile("\\s(?:style|fill|stroke)=\"([^\"]*)\"").matcher(body);
    while (styles.find()) {
      var literal = Pattern.compile("#[0-9a-fA-F]{3,8}\\b").matcher(styles.group(1));
      while (literal.find()) assertThat(fills).contains(literal.group());
    }
  }

  @Test
  void nothingMoves() {
    assertThat(css())
        .doesNotContain("transition")
        .doesNotContain("animation")
        .doesNotContain("@keyframes")
        .doesNotContain("scroll-behavior");
  }

  // ── contrast ───────────────────────────────────────────────────────────────

  @Test
  void theVerdictsOfTheStripAreReadable() {
    var on = variable("nav a", "background");
    contrast("name", variable("nav a", "color"), on, TEXT);
    contrast("duration", variable("nav .took", "color"), on, TEXT);
    for (var verdict : List.of("success", "failed", "cancelled", "unknown")) {
      var css = "nav ." + verdict;
      contrast(css, variable(css + " .verdict", "color"), on, TEXT);
      contrast(css, variable(css, "border-left-color"), on, MARK);
    }
    contrast("the run shown", variable("nav a[aria-current]", "box-shadow"), on, MARK);
  }

  @Test
  void theStepsAreReadable() {
    var number = variable(".steps button", "color");
    for (var tone : RunWords.Tone.values()) {
      var css = ".steps .tone-" + tone.name().toLowerCase(java.util.Locale.ROOT);
      contrast(css, number, variable(css, "background"), TEXT);
    }
    var current = ".steps [aria-current]";
    contrast("the current step", "--fg", variable(current, "background"), TEXT);
    contrast("its mark", variable(current, "box-shadow"), variable(current, "background"), MARK);
    contrast("lede", variable(".lede", "color"), "--bg", TEXT);
  }

  @Test
  void theControlsAreReadable() {
    for (var css : List.of(".player button", "#export-json")) {
      contrast(css, variable(css, "color"), variable(css, "background"), TEXT);
      contrast(
          css + ":hover", variable(css, "color"), variable(css + ":hover", "background"), TEXT);
    }
    var disabled = ".player [aria-disabled=\"true\"]";
    contrast(disabled, variable(disabled, "color"), variable(disabled, "background"), TEXT);
    contrast("the status", variable(".player span", "color"), "--bg", TEXT);
  }

  /** Every colour of text a row can hold, on what marks it. */
  @Test
  void theMarkedRowIsReadable() {
    var on = variable(".marked td", "background");
    for (var text :
        List.of(
            "--fg",
            "--muted",
            "--subtle",
            "--link",
            "--success-text",
            "--failed-text",
            "--cancelled-text",
            "--unknown-text",
            "--critical-text")) {
      contrast("the marked row", text, on, TEXT);
    }
    contrast("its mark", variable(".marked td:first-child", "box-shadow"), on, MARK);
    assertThat(value(".marked td:first-child", "font-weight")).isEqualTo("bold");
  }

  @Test
  void theMarksAreVisible() {
    var focus = variable(":focus-visible", "outline");
    for (var on : List.of("--bg", "--input-bg", "--th-bg", "--hover-bg")) {
      contrast("focus", focus, on, MARK);
    }
    contrast("diagram", variable(".cause .current circle", "stroke"), "--bg", MARK);
    contrast("clock", variable(".clock .current rect", "stroke"), "--bg", MARK);
  }

  private static double ratio(String a, String b) {
    double la = luminance(a);
    double lb = luminance(b);
    return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
  }

  private static double luminance(String hex) {
    int v = Integer.parseInt(hex.substring(1), 16);
    double[] c = {(v >> 16 & 255) / 255.0, (v >> 8 & 255) / 255.0, (v & 255) / 255.0};
    for (int i = 0; i < 3; i++) {
      c[i] = c[i] <= 0.03928 ? c[i] / 12.92 : Math.pow((c[i] + 0.055) / 1.055, 2.4);
    }
    return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
  }
}
