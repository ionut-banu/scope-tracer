package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import java.util.Collection;
import java.util.regex.Pattern;

/**
 * Takes every place a report names a scope's joiner (#156, #278) out of its HTML, so a test can
 * show that a report with joiners differs from the one without only in those places.
 */
final class JoinerText {

  private static final Pattern JOINERS_LINE =
      Pattern.compile("<p class=\"repeated-meta\">joiners: [^\n]*</p>\n");

  private JoinerText() {}

  /**
   * The report with each joiner of {@code scopes} removed from the metadata line, the tree row, the
   * scope bar's title and the repeated-scopes group, and written as {@code null} in the embedded
   * JSON.
   */
  static String strip(String html, Collection<ScopeRecord> scopes) {
    String out = JOINERS_LINE.matcher(html).replaceAll("");
    for (var s : scopes) {
      if (s.joiner() == null) continue;
      String name = HtmlRenderer.escape(s.joiner());
      out =
          out.replace(" &nbsp;|&nbsp; joiner: " + name, "")
              .replace(" · joiner: " + name, "")
              .replace(" | joiner: " + name, "")
              .replace("\"joiner\":\"" + s.joiner() + "\"", "\"joiner\":null");
    }
    return out;
  }
}
