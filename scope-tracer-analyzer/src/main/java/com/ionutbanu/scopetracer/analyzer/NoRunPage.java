package com.ionutbanu.scopetracer.analyzer;

import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.util.List;

/**
 * The page of a model with no run: a recording with no scopes, or a hand-built model whose scopes
 * are all on or under a parent loop. It says so and draws nothing, so it needs no script, and its
 * policy lets none run.
 */
final class NoRunPage {

  private NoRunPage() {}

  /** The whole page of {@code model}, which has no {@link Run}. */
  static String render(TraceModel model) {
    var sb = new StringBuilder();
    sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"UTF-8\"/>\n")
        .append(ReportScript.NO_SCRIPT_META)
        .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
    ReportStyles.appendBase(sb);
    sb.append("</style>\n</head>\n<body>\n<h1>scope-tracer report</h1>\n");
    ReportSummary.renderRecordingNotice(sb, model.missingEvents());
    if (model.scopes().isEmpty()) {
      sb.append("<p class=\"summary\">No scopes found in recording.</p>\n");
    } else {
      ReportSummary.renderNoRunNotice(sb, model, List.of());
    }
    return sb.append("</body>\n</html>\n").toString();
  }
}
