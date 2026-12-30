package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.CauseDiagram.LABEL_FONT;
import static com.ionutbanu.scopetracer.analyzer.CauseDiagram.SMALL_FONT;
import static com.ionutbanu.scopetracer.analyzer.SvgText.characters;
import static com.ionutbanu.scopetracer.analyzer.SvgText.clean;
import static com.ionutbanu.scopetracer.analyzer.SvgText.cut;
import static com.ionutbanu.scopetracer.analyzer.SvgText.escape;
import static com.ionutbanu.scopetracer.analyzer.SvgText.width;

import com.ionutbanu.scopetracer.analyzer.KindSummary.ShapeScope;
import com.ionutbanu.scopetracer.analyzer.KindSummary.ShapeTask;
import com.ionutbanu.scopetracer.analyzer.OverviewWords.Label;
import com.ionutbanu.scopetracer.analyzer.OverviewWords.Line;
import com.ionutbanu.scopetracer.analyzer.ScopeLayout.Arrow;
import com.ionutbanu.scopetracer.analyzer.ScopeLayout.Node;
import com.ionutbanu.scopetracer.analyzer.ScopeLayout.Unit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The shape the runs of one kind share, as an SVG: a box for each fork point, inside its scope,
 * with how long its tasks usually take and what went differently there. It is laid out as {@link
 * CauseDiagram} lays out one run, by {@link ScopeLayout}.
 *
 * <p>Every line is one of {@link OverviewWords} and every number one of {@link KindSummary}, so the
 * limits are theirs.
 */
final class ShapeDiagram {

  /**
   * CSS rules for {@link #render}, for a page with {@link ReportStyles#HEAD}, {@link
   * CauseDiagram#DEFS} for the arrowheads and {@link CauseDiagram#STYLESHEET}, which colours those
   * and has the colour of an ignored cancel.
   */
  static final String STYLESHEET =
      """
      .kind-shape { margin: 0 0 1rem; }
      .kind-shape figcaption { color: var(--muted); font-size: 0.85rem; overflow-wrap: anywhere; }
      .kind-shape .scroll { overflow-x: auto; margin-bottom: 0.5rem; }
      .kind-shape svg { display: block; }
      .kind-shape text { font-family: monospace; fill: var(--fg); }
      .kind-shape rect { rx: 5px; stroke: var(--muted); stroke-width: 1.5px; }
      .kind-shape .scope > rect { fill: none; stroke-dasharray: 6px 4px; }
      .kind-shape .box > rect { fill: var(--input-bg); }
      .kind-shape .box > rect.failed { stroke: var(--failed-text); stroke-width: 3px; }
      .kind-shape .box > rect.ignored { stroke: var(--ignored-text); stroke-width: 3px; }
      .kind-shape .box > rect.critical { stroke: var(--critical-text); stroke-width: 3px; }
      .kind-shape text.about { fill: var(--muted); }
      .kind-shape text.failed { fill: var(--failed-text); }
      .kind-shape text.ignored { fill: var(--ignored-text); }
      .kind-shape text.critical { fill: var(--critical-text); }
      .kind-shape text.cancelled { fill: var(--cancelled-text); }
      .kind-shape .arrow path { fill: none; stroke: var(--muted); stroke-width: 1.5px; }
      .kind-shape .throws path { stroke: var(--failed-text); stroke-width: 2px; }
      """
          + (".kind-shape text { font-size: " + SMALL_FONT + "px; }\n")
          + (".kind-shape text.name { font-size: " + LABEL_FONT + "px; font-weight: bold; }\n");

  // Sizes in pixels
  private static final int MIN_BOX_WIDTH = 224;
  private static final int BOX_PAD = 10;
  private static final int HEADER_X = 12;
  private static final int MAX_HEADER = 300; // a longer name or joiner does not widen its scope
  private static final int FIRST_LINE = 19; // from the top of a scope or a box
  private static final int LINE = 15;
  private static final int BELOW_LINES = 10;
  private static final int WORD_GAP = 6; // from an arrow to its word
  private static final int WORD_SPACE = 12; // on both sides of the word of a throw

  /** What a label has at least besides its suffix, for some of the name and a number. */
  private static final int LABEL_CELLS = 10;

  /**
   * What is drawn of a scope besides its boxes, unescaped and uncut.
   *
   * @param joiner {@code null} when unknown.
   * @param threw the words at the arrow back, {@code null} for no arrow.
   */
  private record Header(String name, String joiner, List<String> lines, String threw) {

    int height() {
      return heightOf(1 + (joiner == null ? 0 : 1) + lines.size());
    }

    /** All of it, as a screen reader says it. */
    String full() {
      return Stream.of(Stream.of(name), Stream.ofNullable(joiner), lines.stream())
              .flatMap(s -> s)
              .collect(Collectors.joining(", "))
          + (threw == null ? "" : ", " + threw);
    }
  }

  private record Box(ShapeTask task, List<Line> lines, String css) {}

  private final StringBuilder sb;
  private final KindSummary kind;
  private final OverviewWords words;

  /** Every scope, one before those under it. */
  private final List<Node<Header, Box>> nodes = new ArrayList<>();

  private Map<String, Label> labels;
  private ScopeLayout layout;

  private ShapeDiagram(StringBuilder sb, KindSummary kind, OverviewWords words) {
    this.sb = sb;
    this.kind = kind;
    this.words = words;
  }

  /**
   * Appends the figure of {@code kind}, or a line that its shape is too large for one.
   *
   * @param words those of the recording {@code kind} is of.
   * @return whether the shape was drawn.
   */
  static boolean render(StringBuilder sb, KindSummary kind, OverviewWords words) {
    if (tooLarge(kind.shape())) {
      sb.append("<p class=\"diagram-note\">")
          .append(OverviewWords.SHAPE_TOO_LARGE)
          .append("</p>\n");
      return false;
    }
    new ShapeDiagram(sb, kind, words).render();
    return true;
  }

  /** Counts with a loop, as the shape can be of any depth. */
  private static boolean tooLarge(ShapeScope root) {
    var left = new ArrayDeque<>(List.of(root));
    int scopes = 1;
    int boxes = 0;
    while (!left.isEmpty()) {
      var tasks = left.pop().tasks();
      boxes += tasks.size();
      if (boxes > CauseDiagram.MAX_BOXES) return true;
      for (var task : tasks) {
        scopes += task.children().size();
        if (scopes > CauseDiagram.MAX_SCOPES) return true;
        left.addAll(task.children());
      }
    }
    return false;
  }

  private void render() {
    var root = node(kind.shape(), true);
    size();
    layout.place(root);
    int width = root.width + 2 * ScopeLayout.MARGIN;
    int height = root.height + 2 * ScopeLayout.MARGIN;
    sb.append("<figure class=\"kind-shape\">\n<div class=\"scroll\" tabindex=\"0\">\n<svg width=\"")
        .append(width)
        .append("\" height=\"")
        .append(height)
        .append("\" viewBox=\"0 0 ")
        .append(width)
        .append(' ')
        .append(height)
        .append("\" role=\"group\" aria-label=\"")
        .append(escape(OverviewWords.shapeName(kind)))
        .append("\">\n");
    writeScope(root);
    nodes.forEach(this::writeArrows);
    sb.append("</svg>\n</div>\n<figcaption>")
        .append(OverviewWords.caption(kind))
        .append("</figcaption>\n</figure>\n");
  }

  // ── what to draw ───────────────────────────────────────────────────────────

  private Node<Header, Box> node(ShapeScope scope, boolean row) {
    boolean blank = scope.joiner() == null || scope.joiner().isBlank();
    var header =
        new Header(
            clean(OverviewWords.scopeName(scope)),
            blank ? null : clean(RunWords.joinerName(scope.joiner())),
            OverviewWords.scopeLines(kind, scope),
            nodes.isEmpty() || scope.threw() == 0 ? null : OverviewWords.joinThrew(scope));
    var node = new Node<Header, Box>(header, row);
    nodes.add(node);
    for (var task : scope.tasks()) {
      var lines = words.boxLines(kind, scope, task);
      var unit = new Unit<Header, Box>(new Box(task, lines, colour(scope, task, lines)));
      node.units.add(unit);
      for (var child : task.children()) unit.children.add(node(child, !row));
    }
    return node;
  }

  /** The class of the outline; a line of the box says the same in words. */
  private static String colour(ShapeScope scope, ShapeTask task, List<Line> lines) {
    if (task.rootCauses() > 0) return "failed";
    if (task.stuck() > 0) return "ignored";
    boolean most = 2L * task.setterCount() > task.setterEligible() && scope.tasks().size() > 1;
    return most && lines.stream().anyMatch(l -> l.css().equals("critical"))
        ? "critical"
        : "neutral";
  }

  // ── sizes ──────────────────────────────────────────────────────────────────

  /** Makes {@link #layout} and {@link #labels}, and says what room each scope needs. */
  private void size() {
    int throwsWord =
        nodes.stream()
            .filter(n -> n.scope.threw() != null)
            .mapToInt(n -> pixels(n.scope.threw(), SMALL_FONT))
            .max()
            .orElse(0);
    int opensAfterThrows = WORD_GAP + throwsWord + WORD_SPACE;
    var boxes = nodes.stream().flatMap(n -> n.units.stream()).map(u -> u.box).toList();

    // Both arrows have to start under the box, also where rails go around the first scope
    int boxWidth =
        throwsWord == 0
            ? MIN_BOX_WIDTH
            : Math.max(
                MIN_BOX_WIDTH,
                ScopeLayout.RAILS + ScopeLayout.THROWS_X + opensAfterThrows + WORD_SPACE);
    var uncut = words.labels(kind);
    int boxHeight = 0;
    for (var box : boxes) {
      for (var line : box.lines()) {
        boxWidth = Math.max(boxWidth, pixels(line.text(), SMALL_FONT) + 2 * BOX_PAD);
      }
      String suffix = uncut.get(box.task().taskKey()).suffix();
      if (!suffix.isEmpty()) {
        int least = pixels(clean(suffix) + " ".repeat(LABEL_CELLS), LABEL_FONT);
        boxWidth = Math.max(boxWidth, least + 2 * BOX_PAD);
      }
      boxHeight = Math.max(boxHeight, heightOf(1 + box.lines().size()));
    }
    boxWidth += boxWidth % 2; // even, so that the middle is a whole pixel
    labels = words.labels(kind, boxWidth - 2 * BOX_PAD, LABEL_FONT);
    layout = new ScopeLayout(boxWidth, boxHeight, WORD_GAP, opensAfterThrows);

    int opensWord = WORD_GAP + pixels(OverviewWords.OPENS, SMALL_FONT) + WORD_SPACE;
    for (var node : nodes) {
      var header = node.scope;
      node.header = header.height();
      // As wide as a box, as the arrow to it starts in the middle of one
      node.minWidth = Math.max(boxWidth, HEADER_X + textWidth(header) + ScopeLayout.PAD);
      if (header.threw() != null) {
        node.minWidth =
            Math.max(node.minWidth, ScopeLayout.THROWS_X + opensAfterThrows + opensWord);
      }
      node.beside =
          2 * ScopeLayout.BESIDE_THROWS_WORD
              + Math.max(
                  opensWord,
                  node.units.stream()
                      .flatMap(u -> u.children.stream())
                      .filter(c -> c.scope.threw() != null)
                      .mapToInt(c -> pixels(c.scope.threw(), SMALL_FONT))
                      .max()
                      .orElse(0));
    }
  }

  private static int textWidth(Header header) {
    int most = pixels(header.name(), LABEL_FONT);
    if (header.joiner() != null) most = Math.max(most, pixels(header.joiner(), SMALL_FONT));
    most = Math.min(most, MAX_HEADER);
    for (var line : header.lines()) most = Math.max(most, pixels(line, SMALL_FONT));
    return most;
  }

  private static int pixels(String text, double font) {
    return (int) Math.ceil(width(text, font));
  }

  private static int heightOf(int lines) {
    return FIRST_LINE + (lines - 1) * LINE + BELOW_LINES;
  }

  // ── markup ─────────────────────────────────────────────────────────────────

  /** The container with its header, its boxes and the scopes inside it. */
  private void writeScope(Node<Header, Box> node) {
    var header = node.scope;
    open("scope", header.full());
    int room = node.width - HEADER_X - ScopeLayout.PAD;
    String name = cut(header.name(), characters(room, LABEL_FONT));
    String joiner =
        header.joiner() == null ? null : cut(header.joiner(), characters(room, SMALL_FONT));
    if (!name.equals(header.name()) || !Objects.equals(joiner, header.joiner())) {
      title(joiner == null ? header.name() : header.name() + ", " + header.joiner());
    }
    ScopeLayout.writeRect(sb, "neutral", node.x, node.y, node.width, node.height);
    int x = node.x + HEADER_X;
    int y = node.y + FIRST_LINE;
    SvgText.write(sb, "name", x, y, name);
    if (joiner != null) SvgText.write(sb, "about", x, y += LINE, joiner);
    for (var line : header.lines()) SvgText.write(sb, "about", x, y += LINE, line);
    sb.append('\n');
    for (var unit : node.units) {
      writeBox(unit);
      unit.children.forEach(this::writeScope);
    }
    sb.append("</g>\n");
  }

  private void writeBox(Unit<Header, Box> unit) {
    var box = unit.box;
    var label = labels.get(box.task().taskKey());
    String full = clean(label.full()) + label.suffix();
    open(
        "box",
        full + ", " + box.lines().stream().map(Line::text).collect(Collectors.joining(", ")));
    if (!label.text().equals(full)) title(full);
    ScopeLayout.writeRect(sb, box.css(), unit.x, unit.y, layout.boxWidth(), layout.boxHeight());
    int x = unit.x + BOX_PAD;
    int y = unit.y + FIRST_LINE;
    SvgText.write(sb, "name", x, y, label.text());
    for (var line : box.lines()) SvgText.write(sb, line.css(), x, y += LINE, line.text());
    sb.append("</g>\n");
  }

  private void open(String css, String label) {
    sb.append("<g class=\"")
        .append(css)
        .append("\" role=\"group\" aria-label=\"")
        .append(escape(label))
        .append("\">");
  }

  private void title(String full) {
    sb.append("<title>").append(escape(full)).append("</title>");
  }

  private void writeArrows(Node<Header, Box> node) {
    for (var unit : node.units) {
      for (var child : unit.children) {
        String threw = child.scope.threw();
        writeArrow("opens", layout.opens(node, unit, child, threw != null), OverviewWords.OPENS);
        if (threw != null) writeArrow("throws", layout.throwsBack(node, unit, child), threw);
      }
    }
  }

  /**
   * @param css also names the arrowhead.
   */
  private void writeArrow(String css, Arrow arrow, String word) {
    sb.append("<g class=\"arrow ")
        .append(css)
        .append("\" aria-hidden=\"true\"><path d=\"")
        .append(arrow.path())
        .append("\" marker-end=\"url(#cause-")
        .append(css)
        .append(")\"/>");
    SvgText.write(
        sb, css.equals("throws") ? "failed" : "about", arrow.wordX(), arrow.wordY(), word);
    sb.append("</g>\n");
  }
}
