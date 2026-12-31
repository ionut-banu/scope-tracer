package com.ionutbanu.scopetracer.analyzer;

/** The vertical marker lines of a scope's timeline (#65 cancel, #66 deadline). */
final class SvgMarker {

  private SvgMarker() {}

  /**
   * Appends {@code <line class="cssClass" x1=x y1=y1 x2=x y2=y2>} with a {@code <title>}.
   *
   * @param x the x coordinate, already formatted.
   * @param title the {@code <title>} text, already escaped.
   */
  static void line(StringBuilder sb, String cssClass, String x, int y1, int y2, String title) {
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
        .append("\"><title>")
        .append(title)
        .append("</title></line>\n");
  }
}
