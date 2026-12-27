package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The report's Content-Security-Policy (#277): one script-src hash of the one filter script. */
class HtmlRendererCspTest {

  private static final Instant T0 = Instant.parse("2024-01-01T10:00:00.000Z");
  private static final String EVIL = "</script><script>alert(1)</script>";
  private static final Pattern META =
      Pattern.compile("<meta http-equiv=\"Content-Security-Policy\"[^>]*>");
  private static final Pattern SCRIPT_OPEN =
      Pattern.compile("<script[ >]", Pattern.CASE_INSENSITIVE);
  private static final Pattern HANDLER =
      Pattern.compile("<[^>]*\\son[a-z]+\\s*=", Pattern.CASE_INSENSITIVE);

  private static TaskRecord task(long id, String name, TaskOutcome outcome) {
    return new TaskRecord(id, null, name, -1L, T0.plusMillis(1), T0.plusMillis(10 + id), outcome);
  }

  private static TraceModel model(String text) {
    var tasks =
        List.of(
            task(1, "ok-" + text, new TaskOutcome.Success()),
            task(2, "bad-" + text, new TaskOutcome.Failed(text, text, text)),
            task(3, "cancelled", new TaskOutcome.Cancelled()));
    return new TraceModel(
        List.of(
            new ScopeRecord(1L, "scope-" + text, "main", -1L, T0, T0.plusMillis(40), tasks, null)));
  }

  /** A scope with no close and a task with no completion: the report shows its notice. */
  private static TraceModel unfinished() {
    var open = new TaskRecord(1L, null, "t", -1L, T0.plusMillis(1), null, null);
    return new TraceModel(
        List.of(new ScopeRecord(1L, "open", "main", -1L, T0, null, List.of(open), null)));
  }

  private static String filterScript(String html) {
    int start = html.lastIndexOf("<script>") + "<script>".length();
    return html.substring(start, html.indexOf("</script>", start));
  }

  private static String hashOf(String text) throws Exception {
    return Base64.getEncoder()
        .encodeToString(
            MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void oneMetaInTheHeadBeforeAnyScriptOrStyleCarriesOnlyTheScriptHash() throws Exception {
    var html = ClassicReport.render(model("x"));
    var m = META.matcher(html);
    assertThat(m.find()).isTrue();
    assertThat(m.find()).isFalse();
    assertThat(html)
        .contains(
            "<meta http-equiv=\"Content-Security-Policy\" content=\"script-src 'sha256-"
                + hashOf(filterScript(html))
                + "'\"/>");
    int meta = html.indexOf("Content-Security-Policy");
    assertThat(meta).isGreaterThan(html.indexOf("<head>"));
    assertThat(meta).isLessThan(html.indexOf("<style>"));
    assertThat(meta).isLessThan(html.indexOf("<script"));
    assertThat(meta).isLessThan(html.indexOf("</head>"));
  }

  @Test
  void theHashIsOfTheExactTextOfTheFilterScript() throws Exception {
    var html = ClassicReport.render(model("x"));
    var script = filterScript(html);
    assertThat(script).startsWith("\n(function(){").endsWith("})();\n");
    var content = META.matcher(html).results().findFirst().orElseThrow().group();
    assertThat(content).contains("'sha256-" + hashOf(script) + "'");
    assertThat(content).doesNotContain("unsafe-inline").doesNotContain("default-src");
  }

  @Test
  void theJsonElementStaysTypedDataAndIsNotTheHashedScript() {
    var html = ClassicReport.render(model("x"));
    assertThat(html).contains("<script type=\"application/json\" id=\"trace-data\">");
    assertThat(filterScript(html)).doesNotContain("trace-data\">");
  }

  @Test
  void noInlineEventHandlerAndNoJavascriptUrl() {
    var html = ClassicReport.render(unfinished());
    assertThat(HANDLER.matcher(html).find()).isFalse();
    assertThat(html.toLowerCase()).doesNotContain("javascript:");
  }

  @Test
  void injectedScriptTextFromTheRecordingStaysInertAndThePolicyRemains() throws Exception {
    var html = ClassicReport.render(model(EVIL));
    assertThat(SCRIPT_OPEN.matcher(html).results().count()).isEqualTo(2);
    assertThat(html).doesNotContain("<script>alert");
    assertThat(META.matcher(html).results().count()).isEqualTo(1);
    assertThat(html).contains("'sha256-" + hashOf(filterScript(html)) + "'");
  }

  @Test
  void anEmptyModelAndAReportWithARecordingNoticeCarryTheSamePolicy() {
    var empty = ClassicReport.render(new TraceModel(List.of()));
    var noisy = ClassicReport.render(unfinished());
    assertThat(noisy).contains("recording-notice");
    assertThat(META.matcher(empty).results().map(r -> r.group()).findFirst())
        .isEqualTo(META.matcher(noisy).results().map(r -> r.group()).findFirst());
  }
}
