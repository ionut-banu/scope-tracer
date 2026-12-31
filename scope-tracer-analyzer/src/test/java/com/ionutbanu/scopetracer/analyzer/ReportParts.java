package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Cuts the parts of a run view, or of the runs of an overview, out of the page. A text that must
 * <em>not</em> be in the page is looked for in {@link #body} or in one of its parts: the stylesheet
 * has every class name, whether the page uses it or not.
 */
final class ReportParts {

  private static final String TRACE_DATA = "<script type=\"application/json\" id=\"trace-data\">";
  private static final Pattern SCRIPT = Pattern.compile("(?s)<script.*?</script>");
  private static final Pattern CLOCK =
      Pattern.compile("(?s)<div class=\"clock-scroll\".*?</svg>\n</div>");
  private static final Pattern EXACT =
      Pattern.compile("(?s)<details class=\"exact\">.*?(?=</article>)");

  private ReportParts() {}

  /** The page from its {@code <body>} on, without its scripts and the embedded trace. */
  static String body(String html) {
    int at = html.indexOf("<body>");
    assertThat(at).as("the page has a body").isNotNegative();
    return SCRIPT.matcher(html.substring(at)).replaceAll("");
  }

  /** The clocks of all runs. */
  static String clock(String html) {
    return all(html, CLOCK);
  }

  /** The exact numbers of all runs: every scope's heading, metadata line and table. */
  static String exact(String html) {
    return all(html, EXACT);
  }

  private static String all(String html, Pattern part) {
    var found = part.matcher(body(html)).results().map(r -> r.group()).toList();
    assertThat(found).as("%s", part).isNotEmpty();
    return String.join("\n", found);
  }

  /** A task's row in the table of its scope. */
  static String tableRow(String html, long scopeId, long taskId) {
    return between(
        exact(html),
        "<tr data-scope-id=\"" + scopeId + "\" data-task-id=\"" + taskId + "\">",
        "</tr>");
  }

  /** A task's row on the clock. */
  static String clockRow(String html, long scopeId, long taskId) {
    return between(
        clock(html),
        "<g class=\"row task\" data-scope-id=\"" + scopeId + "\" data-task-id=\"" + taskId + "\"",
        "</g>");
  }

  /** The row of a scope's lifetime on the clock. */
  static String clockScope(String html, long scopeId) {
    return between(
        clock(html), "<g class=\"row scope\" data-for-scope=\"" + scopeId + "\"", "</g>");
  }

  /** The text of the {@code <title>} of a task's bar on the clock. */
  static String barTitle(String html, long scopeId, long taskId) {
    return titleOfBar(clockRow(html, scopeId, taskId));
  }

  /** The text of the {@code <title>} of a scope's lifetime bar on the clock. */
  static String scopeBarTitle(String html, long scopeId) {
    return titleOfBar(clockScope(html, scopeId));
  }

  private static String titleOfBar(String row) {
    String bar = between(row, "<rect class=\"bar\"", "</rect>");
    return inside(bar, "<title>", "</title>");
  }

  /** The {@code style} of a task's bar on the clock: its fill, and the outline if it has one. */
  static String barStyle(String html, long scopeId, long taskId) {
    String bar = between(clockRow(html, scopeId, taskId), "<rect class=\"bar\"", ">");
    return inside(bar, " style=\"", "\"");
  }

  /** The titles of all of the clocks' cancel markers, one for each row a marker covers. */
  static List<String> markerTitles(String html, String markerClass) {
    return Pattern.compile("<line class=\"" + markerClass + "\"[^>]*><title>([^<]*)</title></line>")
        .matcher(clock(html))
        .results()
        .map(r -> r.group(1))
        .toList();
  }

  private static final Pattern DRAWN =
      Pattern.compile(
          "<rect class=\"(?:bar|hatch)\"[^>]*>(?:<title>[^<]*</title>)?"
              + "|<line class=\"[a-z]+-marker\"[^>]*><title>[^<]*</title>");

  /**
   * What the clocks draw against time: every bar, hatching and marker, with its place, its colour
   * and its title. Without the names and notes beside them, which say the verdict.
   */
  static List<String> drawn(String html) {
    return DRAWN.matcher(clock(html)).results().map(r -> r.group()).toList();
  }

  /** The embedded {@code trace-data}, as it is in the page. */
  static String traceData(String html) {
    return inside(html, TRACE_DATA, "</script>");
  }

  /** From {@code start} up to the first {@code end} after it, both included. */
  static String between(String text, String start, String end) {
    int from = text.indexOf(start);
    assertThat(from).as("%s in the page", start).isNotNegative();
    int to = text.indexOf(end, from + start.length());
    assertThat(to).as("%s after %s", end, start).isNotNegative();
    return text.substring(from, to + end.length());
  }

  private static String inside(String text, String start, String end) {
    String found = between(text, start, end);
    return found.substring(start.length(), found.length() - end.length());
  }

  static int count(String text, String part) {
    return text.split(Pattern.quote(part), -1).length - 1;
  }
}
