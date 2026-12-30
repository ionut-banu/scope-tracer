package com.ionutbanu.scopetracer.analyzer;

import java.util.ArrayList;
import java.util.List;

/**
 * Where the scopes and boxes of a drawing are, and the lines of the arrows between a box and the
 * scopes opened from it. {@link CauseDiagram} draws one run with it, {@link ShapeDiagram} a kind of
 * run.
 *
 * <p>The root lays its boxes out in a row, a scope under it in a column, and so on by turns; the
 * scopes opened from a box are below it in a row and to the right of it in a column. Every
 * coordinate is a whole number of pixels, sizes first and positions after.
 *
 * <p>It recurses once per level, so a drawing has at most {@link CauseDiagram#MAX_SCOPES} scopes.
 *
 * @param boxWidth the width of every box.
 * @param boxHeight the height of every box.
 * @param wordGap from an arrow to the word at it, over whatever the drawing puts on the line.
 * @param opensAfterThrows in a row, from the arrow of a throw to that of the opening beside it.
 */
record ScopeLayout(int boxWidth, int boxHeight, int wordGap, int opensAfterThrows) {

  static final int MARGIN = 8;
  static final int PAD = 14;
  static final int MIN_SCOPE_WIDTH = 200;

  private static final int GAP = 24;

  // Under a box in a row: what the arrows to and from one child scope take
  private static final int BELOW = 58;
  private static final int BELOW_WORD = 32;
  static final int RAILS = 36; // left of the children, for those after the first
  static final int THROWS_X = 16;

  // Right of a box in a column: the same
  private static final int BESIDE_WORD = 18;
  static final int BESIDE_THROWS_WORD = 12;
  private static final int OPENS_Y = 14;
  private static final int THROWS_Y = 36;

  /**
   * A box with the scopes opened from it, or one scope whose opener is not recorded.
   *
   * @param <S> what the drawing keeps about a scope.
   * @param <B> what it keeps about a box.
   */
  static final class Unit<S, B> {
    /** {@code null} for a scope with no opener. */
    final B box;

    final List<Node<S, B>> children = new ArrayList<>();

    /** The room over the box. */
    int above;

    /** The corner of the box. */
    int x;

    int y;

    private int width;
    private int height;

    Unit(B box) {
      this.box = box;
    }
  }

  /** A scope: what the drawing asks for, and where it goes. */
  static final class Node<S, B> {
    final S scope;

    /** Whether the boxes are in a row; otherwise in a column. */
    final boolean row;

    final List<Unit<S, B>> units = new ArrayList<>();

    int minWidth;

    /** From the top to the boxes and the room over them. */
    int header;

    /** The room left of the boxes. */
    int left;

    /** In a column, the room between a box and the scopes opened from it. */
    int beside;

    int x;
    int y;
    int width;
    int height;

    Node(S scope, boolean row) {
      this.scope = scope;
      this.row = row;
    }

    /** Where the boxes start; those of a row are level, below the room over any of them. */
    private int top() {
      return row ? header + units.stream().mapToInt(u -> u.above).max().orElse(0) : header;
    }
  }

  /** The line of an arrow, the point on it that its word is at, and where the word starts. */
  record Arrow(String path, int x, int y, int wordX, int wordY) {}

  // ── sizes and positions ────────────────────────────────────────────────────

  /** Gives {@code root} and everything in it a size and a place. */
  <S, B> void place(Node<S, B> root) {
    measure(root);
    place(root, MARGIN, MARGIN);
  }

  private <S, B> void measure(Node<S, B> node) {
    int width = 0;
    int height = 0;
    for (var unit : node.units) {
      unit.children.forEach(this::measure);
      measure(unit, node);
      if (node.row) {
        width += unit.width + (width == 0 ? 0 : GAP);
        height = Math.max(height, unit.height);
      } else {
        width = Math.max(width, unit.width);
        height += unit.height + (height == 0 ? 0 : GAP);
      }
    }
    node.height = node.top() + height + PAD;
    node.width = Math.max(node.minWidth, node.left + width + 2 * PAD);
  }

  private <S, B> void measure(Unit<S, B> unit, Node<S, B> node) {
    var children = unit.children;
    if (unit.box == null) {
      unit.width = children.get(0).width;
      unit.height = children.get(0).height;
      return;
    }
    int widest = children.stream().mapToInt(c -> c.width).max().orElse(0);
    int stacked = children.stream().mapToInt(c -> c.height).sum();
    if (node.row) {
      unit.width = Math.max(boxWidth, rails(unit) + widest);
      unit.height = boxHeight + children.size() * BELOW + stacked;
    } else {
      unit.width = boxWidth + (children.isEmpty() ? 0 : node.beside + widest);
      unit.height =
          unit.above + Math.max(boxHeight, stacked + Math.max(0, children.size() - 1) * GAP);
    }
  }

  private static int rails(Unit<?, ?> unit) {
    return unit.children.size() > 1 ? RAILS : 0;
  }

  private <S, B> void place(Node<S, B> node, int x, int y) {
    node.x = x;
    node.y = y;
    int nextX = x + PAD + node.left;
    int nextY = y + node.top();
    for (var unit : node.units) {
      int childX = nextX;
      int childY = nextY;
      if (unit.box != null) {
        unit.x = nextX;
        unit.y = node.row ? nextY : nextY + unit.above;
        childX += node.row ? rails(unit) : boxWidth + node.beside;
        childY = node.row ? nextY + boxHeight + BELOW : unit.y;
      }
      for (var child : unit.children) {
        place(child, childX, childY);
        childY += child.height + (node.row ? BELOW : GAP);
      }
      if (node.row) nextX += unit.width + GAP;
      else nextY += unit.height + GAP;
    }
  }

  // ── arrows ─────────────────────────────────────────────────────────────────

  /**
   * From the box of {@code unit}, in {@code node}, to {@code child}, a scope opened from it. To the
   * first scope the line is straight; that of a later one goes around the scopes before it.
   *
   * @param thrown whether {@link #throwsBack} is drawn too.
   */
  <S, B> Arrow opens(Node<S, B> node, Unit<S, B> unit, Node<S, B> child, boolean thrown) {
    boolean first = child == unit.children.get(0);
    int bottom = unit.y + boxHeight;
    if (node.row) {
      int gap = child.y - BELOW;
      int x = thrown ? child.x + THROWS_X + opensAfterThrows : unit.x + boxWidth / 2;
      String path =
          first
              ? move(x, bottom) + "V" + child.y
              : move(unit.x + 24, bottom) + "V" + (gap + 7) + "H" + x + "V" + child.y;
      return below(path, x, gap);
    }
    int right = unit.x + boxWidth;
    int y = child.y + OPENS_Y;
    String start = first ? move(right, y) : move(right - 10, bottom) + "V" + y;
    int x = right + BESIDE_WORD;
    return new Arrow(start + "H" + child.x, x, y, x + wordGap, y - 4);
  }

  /** From {@code child} back to the box; as {@link #opens}. */
  <S, B> Arrow throwsBack(Node<S, B> node, Unit<S, B> unit, Node<S, B> child) {
    boolean first = child == unit.children.get(0);
    int bottom = unit.y + boxHeight;
    if (node.row) {
      int gap = child.y - BELOW;
      int x = child.x + THROWS_X;
      String path =
          first
              ? move(x, child.y) + "V" + bottom
              : move(x, child.y) + "V" + (gap + 14) + "H" + (unit.x + 10) + "V" + bottom;
      return below(path, x, gap);
    }
    int right = unit.x + boxWidth;
    int y = child.y + THROWS_Y;
    String path = move(child.x, y) + (first ? "H" + right : "H" + (right - 24) + "V" + bottom);
    return new Arrow(path, child.x - BESIDE_WORD, y, right + BESIDE_THROWS_WORD, y + 13);
  }

  private Arrow below(String path, int x, int gap) {
    int y = gap + BELOW_WORD;
    return new Arrow(path, x, y, x + wordGap, y + 4);
  }

  static String move(int x, int y) {
    return "M" + x + "," + y;
  }

  /** Appends the outline of a scope or a box, whose look the drawing's stylesheet gives. */
  static void writeRect(StringBuilder sb, String css, int x, int y, int width, int height) {
    sb.append("<rect class=\"")
        .append(css)
        .append("\" x=\"")
        .append(x)
        .append("\" y=\"")
        .append(y)
        .append("\" width=\"")
        .append(width)
        .append("\" height=\"")
        .append(height)
        .append("\"/>");
  }
}
