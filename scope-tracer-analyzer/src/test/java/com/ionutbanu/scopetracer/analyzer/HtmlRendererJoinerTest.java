package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportParts.clock;
import static com.ionutbanu.scopetracer.analyzer.ReportParts.exact;
import static com.ionutbanu.scopetracer.analyzer.ReportParts.traceData;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The scope's joiner in the report (#156): {@code &nbsp;|&nbsp; joiner: <name>} in the scope's
 * metadata line, right after {@code tasks: N} and before any {@code cancelled:} part, HTML-escaped,
 * and, from #278, in the tree row, the bar's title and a mixed group (tested in {@code
 * HtmlRendererJoinerPlacesTest}). A scope with no joiner renders as before.
 */
class HtmlRendererJoinerTest {

  private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
  private static final String SEP = " &nbsp;|&nbsp; ";

  @Test
  void theJoinerFollowsTheTaskCount() {
    var html = HtmlRenderer.render(model(scope(1, "named", null, "Joiner.allSuccessfulOrThrow")));

    assertThat(metaLines(html))
        .singleElement()
        .asString()
        .endsWith("tasks: 2" + SEP + "joiner: Joiner.allSuccessfulOrThrow");
  }

  @Test
  void theJoinerComesBeforeTheCancelledPart() {
    var html =
        HtmlRenderer.render(
            model(scope(1, "cancelled", T0.plusMillis(5), "Joiner.anySuccessfulOrThrow")));

    assertThat(metaLines(html))
        .singleElement()
        .asString()
        .contains("tasks: 2" + SEP + "joiner: Joiner.anySuccessfulOrThrow" + SEP + "cancelled: +");
  }

  @Test
  void theJoinerIsEscaped() {
    var html = HtmlRenderer.render(model(scope(1, "odd", null, "com.acme.<Odd>&\"Jöiner€\"")));

    assertThat(metaLines(html))
        .singleElement()
        .asString()
        .endsWith("joiner: com.acme.&lt;Odd&gt;&amp;&quot;Jöiner€&quot;");
  }

  @Test
  void aScopeWithNoJoinerHasNone() {
    var html = HtmlRenderer.render(model(scope(1, "plain", T0.plusMillis(5), null)));

    assertThat(metaLines(html)).singleElement().asString().doesNotContain("joiner");
    assertThat(html).doesNotContain("joiner:");
  }

  /**
   * The same model with and without joiners differs only in the metadata lines (and in the trace
   * data embedded for "Export JSON", which is {@code TraceModelJson}'s output and so carries the
   * joiner as the JSON does): removing each {@code joiner: ...} part, and writing the embedded
   * {@code "joiner"} values as {@code null}, gives the unnamed report byte for byte. Two scopes,
   * one nested in the other and one cancelled, so the bars, the marker and the tables are drawn.
   */
  @Test
  void nothingOutsideTheMetadataLineChanges() {
    var outer = scope(1, "outer", T0.plusMillis(5), "Joiner.anySuccessfulOrThrow");
    var inner =
        new ScopeRecord(
            2,
            "inner",
            "vt-1",
            21,
            T0.plusMillis(1),
            T0.plusMillis(4),
            List.of(task(1, T0.plusMillis(2), T0.plusMillis(3))),
            new ScopeRecord.ParentRef(1, "outer", 1),
            null,
            null,
            "com.acme.Checkout$1Quorum");
    var named = HtmlRenderer.render(new TraceModel(List.of(outer, inner)));
    var unnamed =
        HtmlRenderer.render(new TraceModel(List.of(withoutJoiner(outer), withoutJoiner(inner))));

    assertThat(named).isNotEqualTo(unnamed);
    var scopes = List.of(outer, inner);
    assertThat(JoinerText.strip(exact(named), scopes)).isEqualTo(exact(unnamed));
    assertThat(JoinerText.strip(clock(named), scopes)).isEqualTo(clock(unnamed));
    assertThat(TestJson.withoutKinds(JoinerText.strip(traceData(named), scopes)))
        .isEqualTo(TestJson.withoutKinds(traceData(unnamed)));
  }

  // --- harness ---

  private static List<String> metaLines(String html) {
    return Pattern.compile("<div class=\"scope-meta\">(.*?)</div>")
        .matcher(html)
        .results()
        .map(m -> m.group(1))
        .toList();
  }

  private static TraceModel model(ScopeRecord scope) {
    return new TraceModel(List.of(scope));
  }

  private static ScopeRecord scope(long id, String name, Instant cancelTime, String joiner) {
    return new ScopeRecord(
        id,
        name,
        "main",
        1,
        T0,
        T0.plusMillis(10),
        List.of(
            task(1, T0.plusMillis(1), T0.plusMillis(4)),
            task(2, T0.plusMillis(1), T0.plusMillis(9))),
        null,
        cancelTime,
        null,
        joiner);
  }

  private static TaskRecord task(long id, Instant fork, Instant end) {
    return new TaskRecord(id, "t" + id, "vt-" + id, 20 + id, fork, end, new TaskOutcome.Success());
  }

  private static ScopeRecord withoutJoiner(ScopeRecord s) {
    return new ScopeRecord(
        s.scopeId(),
        s.name(),
        s.ownerThreadName(),
        s.ownerThreadId(),
        s.openTime(),
        s.closeTime(),
        s.tasks(),
        s.parent(),
        s.cancelTime(),
        s.cancelThreadId());
  }
}
