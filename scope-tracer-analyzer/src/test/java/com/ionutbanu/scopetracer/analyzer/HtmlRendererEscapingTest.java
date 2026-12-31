package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportParts.barTitle;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord.ParentRef;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * No text from a recording can change the structure of the report (#265): a failed task's exception
 * type and message are escaped in the task bars' {@code <title>}s as in the table, and the embedded
 * {@code trace-data} JSON has no {@code <} that could end or reopen its element.
 */
class HtmlRendererEscapingTest {

  /**
   * A message that, written raw, swallows the rest of the page into an SVG {@code <title>}, closes
   * the chart early, runs a script, and keeps a {@code <script>} element open past its end tag.
   */
  static final String H =
      "<b>&\"x</b><p>p<div>d</svg><svg><script>document.title='pwned'</script></svg><!--<script>";

  static final String E = ReportFormat.escape(H);

  static final String ISE = "java.lang.IllegalStateException";

  /** Pieces of {@link #H} that are markup only while unescaped. */
  static final List<String> RAW_PARTS =
      List.of(
          "<b>",
          "</b>",
          "<p>p",
          "<div>d",
          "</svg><svg>",
          "<script>document",
          "</script></svg>",
          "<!--");

  private static final String TRACE_DATA_OPEN =
      "<script type=\"application/json\" id=\"trace-data\">";
  private static final Instant T0 = Instant.parse("2024-01-01T10:00:00.000Z");

  // ── models ───────────────────────────────────────────────────────────────────

  private static Instant ms(long n) {
    return T0.plusMillis(n);
  }

  private static TaskOutcome.Failed failed(String type, String message) {
    return new TaskOutcome.Failed(type, message, null);
  }

  /** One root scope whose only task, task 1 on {@code worker-1}, ended with {@code outcome}. */
  private static TraceModel single(TaskOutcome outcome) {
    var task = new TaskRecord(1, null, "worker-1", -1L, ms(10), ms(20), outcome);
    return new TraceModel(
        List.of(new ScopeRecord(1L, "root", "main", -1L, ms(0), ms(30), List.of(task), null)));
  }

  /**
   * A root scope (1) whose task 1 opened scope 2, in which task 1 ({@code boom}, on {@code
   * worker-1}) failed with an {@code IllegalStateException} carrying {@code message} and task 2
   * ({@code waiter}) was cancelled. Scope 2 is nested.
   */
  static TraceModel nested(String message) {
    var root =
        new ScopeRecord(
            1L,
            "root",
            "main",
            -1L,
            ms(0),
            ms(100),
            List.of(new TaskRecord(1, "nest", "nest-thread", -1L, ms(1), ms(90), ok())),
            null);
    var child =
        new ScopeRecord(
            2L,
            "child",
            "nest-thread",
            -1L,
            ms(5),
            ms(80),
            List.of(
                new TaskRecord(1, "boom", "worker-1", -1L, ms(6), ms(40), failed(ISE, message)),
                new TaskRecord(
                    2, "waiter", "worker-2", -1L, ms(6), ms(45), new TaskOutcome.Cancelled())),
            new ParentRef(1L, "root", 1L));
    return new TraceModel(List.of(root, child));
  }

  private static TaskOutcome ok() {
    return new TaskOutcome.Success();
  }

  // ── markup readers ───────────────────────────────────────────────────────────

  /** The content of the {@code trace-data} element, as the HTML parser would end it. */
  static String traceData(String html) {
    int start = html.indexOf(TRACE_DATA_OPEN);
    assertThat(start).as("trace-data element").isNotNegative();
    start += TRACE_DATA_OPEN.length();
    return html.substring(start, html.indexOf("</script>", start));
  }

  /** {@code html} with the {@code trace-data} element's content taken out. */
  static String withoutTraceData(String html) {
    var data = traceData(html);
    int start = html.indexOf(TRACE_DATA_OPEN) + TRACE_DATA_OPEN.length();
    return html.substring(0, start) + html.substring(start + data.length());
  }

  /** The embedded JSON with each JSON escape for {@code <} written back as {@code <}. */
  static String decoded(String traceData) {
    return traceData.replace("\\u003c", "<");
  }

  /**
   * {@code html} with the names the page itself sets in bold as plain text, so that a {@code </b>}
   * left in it is the recording's.
   */
  static String withoutOwnBold(String html) {
    return html.replaceAll("<b class=\"[a-z]+\"(?: title=\"[^\"]*\")?>([^<]*)</b>", "$1");
  }

  /** The table row of a task, from its {@code <tr>} to its {@code </tr>}. */
  static String tableRow(String html, long scopeId, long taskId) {
    var open = "<tr data-scope-id=\"" + scopeId + "\" data-task-id=\"" + taskId + "\">";
    int at = html.indexOf(open);
    assertThat(at).as("table row %d/%d", scopeId, taskId).isNotNegative();
    return html.substring(at, html.indexOf("</tr>", at));
  }

  static int count(String text, String token) {
    int n = 0;
    for (int at = text.indexOf(token); at >= 0; at = text.indexOf(token, at + token.length())) n++;
    return n;
  }

  // ── exception message ────────────────────────────────────────────────────────

  @Test
  void aFailedTasksBarTitleHasItsMessageEscapedAndTheMessageIsNowhereRaw() {
    var html = HtmlRenderer.render(single(failed(ISE, H)));

    assertThat(barTitle(html, 1, 1))
        .isEqualTo("task 1 | worker-1 | failed: java.lang.IllegalStateException: " + E);
    assertThat(tableRow(html, 1, 1))
        .contains("<span class=\"outcome-failed\">failed: " + ISE + ": " + E + "</span>");
    var outside = withoutOwnBold(withoutTraceData(html));
    assertThat(outside).doesNotContain(H);
    for (var part : RAW_PARTS) {
      assertThat(outside).as("raw %s", part).doesNotContain(part);
    }
  }

  // ── exception type ───────────────────────────────────────────────────────────

  /** Only a crafted recording has such a type; it is escaped with the message, as one label. */
  @Test
  void theExceptionTypeIsEscapedInTheTitleAndTheCellWithAndWithoutAMessage() {
    var withMessage = HtmlRenderer.render(single(failed("<i>T", "m")));
    assertThat(barTitle(withMessage, 1, 1)).endsWith(" | failed: &lt;i&gt;T: m");
    assertThat(tableRow(withMessage, 1, 1))
        .contains("<span class=\"outcome-failed\">failed: &lt;i&gt;T: m</span>");

    for (var none : new String[] {null, "", "   "}) {
      var html = HtmlRenderer.render(single(failed("<i>T", none)));
      assertThat(barTitle(html, 1, 1))
          .as("message %s", none == null ? "null" : "'" + none + "'")
          .isEqualTo("task 1 | worker-1 | failed: &lt;i&gt;T");
      assertThat(tableRow(html, 1, 1))
          .contains("<span class=\"outcome-failed\">failed: &lt;i&gt;T</span>");
      assertThat(withoutTraceData(html)).doesNotContain("<i>");
    }
  }

  @Test
  void theBarTitleOfANestedScopesTaskIsEscaped() {
    var html = HtmlRenderer.render(nested(H));

    assertThat(barTitle(html, 2, 1))
        .isEqualTo("task 1 | boom | worker-1 | failed: java.lang.IllegalStateException: " + E);
  }

  // ── structure ────────────────────────────────────────────────────────────────

  @Test
  void theMessageChangesNoCountOfTheReportsElements() {
    var hostile = HtmlRenderer.render(nested(H));
    var plain = HtmlRenderer.render(nested("boom"));

    for (var token :
        List.of(
            "<section",
            "<table",
            "<details",
            "<article",
            "<div",
            "<p",
            "<g",
            "<svg",
            "<title>",
            "</title>",
            "<script")) {
      assertThat(count(hostile, token)).as(token).isEqualTo(count(plain, token));
    }
    assertThat(count(plain, "<article")).isEqualTo(1);
    assertThat(count(hostile, "<script")).isEqualTo(2);
  }

  // ── embedded JSON ────────────────────────────────────────────────────────────

  @Test
  void theEmbeddedJsonHasNoLessThanSignAndDecodesToTheModelsJson() {
    var model = nested(H);
    var data = traceData(HtmlRenderer.render(model));

    assertThat(data).doesNotContain("<").contains("\\u003cb>");
    assertThat(decoded(data)).isEqualTo(TraceModelJson.toJson(model));
  }

  @Test
  void withNoLessThanSignTheEmbeddedJsonIsTheModelsJsonByteForByte() {
    var model = nested("boom & \"done\" > 0");
    var json = TraceModelJson.toJson(model);

    assertThat(json).doesNotContain("<");
    assertThat(traceData(HtmlRenderer.render(model))).isEqualTo(json);
  }

  /** {@code <!--<script>} anywhere would keep the element open past its own end tag. */
  @ParameterizedTest
  @ValueSource(strings = {"scope", "task", "thread"})
  void aCommentOpenerInANameCannotKeepTheTraceDataOpen(String where) {
    var bad = "x<!--<script>y";
    var task =
        new TaskRecord(
            1,
            where.equals("task") ? bad : "t",
            where.equals("thread") ? bad : "worker-1",
            -1L,
            ms(10),
            ms(20),
            ok());
    var model =
        new TraceModel(
            List.of(
                new ScopeRecord(
                    1L,
                    where.equals("scope") ? bad : "root",
                    "main",
                    -1L,
                    ms(0),
                    ms(30),
                    List.of(task),
                    null)));
    var html = HtmlRenderer.render(model);

    assertThat(count(html, "<script")).isEqualTo(2);
    assertThat(traceData(html)).doesNotContain("<").contains("x\\u003c!--\\u003cscript>y");
    assertThat(decoded(traceData(html))).isEqualTo(TraceModelJson.toJson(model));
    assertThat(withoutTraceData(html)).doesNotContain("<!--").contains("x&lt;!--&lt;script&gt;y");
  }

  // ── recordings of every released version ─────────────────────────────────────

  @ParameterizedTest
  @ValueSource(
      strings = {
        "recordings/v0.1.0-nested-failed-cancelled.jfr",
        "recordings/v0.2.0-nested-and-failed.jfr",
        "recordings/v0.6.0-contract.jfr",
        "recordings/v0.7.0-cancelled.jfr",
        "recordings/v0.7.0-repeated.jfr",
        "recordings/v0.7.0-cancel-cause.jfr",
        "recordings/v0.7.0-joiners.jfr",
        "recordings/v0.8.0-findings.jfr",
        "recordings/v0.8.0-join-outcome.jfr"
      })
  void everyReleasedRecordingEmbedsItsJsonWithNoLessThanSign(String fixture) throws Exception {
    var model = JfrParser.parse(TestRecordings.resource(fixture));
    var html = HtmlRenderer.render(model);
    var data = traceData(html);

    assertThat(data).doesNotContain("<");
    assertThat(decoded(data)).isEqualTo(TraceModelJson.toJson(model));
    assertThat(count(html, "<script")).isEqualTo(2);
  }
}
