package com.ionutbanu.scopetracer.analyzer;

/**
 * The vertical marker lines of a scope's timeline (#65 cancel, #66 deadline), written in one place
 * for the detail view and the tree view. The two views have always written them with different line
 * breaks, and a report that draws no marker must stay byte for byte as it was, so the caller says
 * which layout it wants.
 */
final class SvgMarker {

  private SvgMarker() {}

  /**
   * Appends {@code <line class="cssClass" x1=x y1=y1 x2=x y2=y2>} with a {@code <title>}.
   *
   * @param x the x coordinate, already formatted.
   * @param title the {@code <title>} text, already escaped.
   * @param breakLines {@code true} for the detail view's layout (the title on its own line, a break
   *     before the closing tag), {@code false} for the tree view's one-line layout.
   */
  static void line(
      StringBuilder sb,
      String cssClass,
      String x,
      int y1,
      int y2,
      String title,
      boolean breakLines) {
    sb.append("<line class=\"")
        .append(cssClass)
        .append("\" x1=\"")
        .append(x)
        .append("\" y1=\"")
        .append(y1)
        .append("\" x2=\"")
        .append(x)
        .append("\" y2=\"")
        .append(y2)
        .append(breakLines ? "\">\n<title>" : "\"><title>")
        .append(title)
        .append(breakLines ? "</title>\n</line>\n" : "</title></line>\n");
  }
}
