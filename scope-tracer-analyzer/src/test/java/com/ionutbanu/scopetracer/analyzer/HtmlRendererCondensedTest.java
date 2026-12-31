package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.LOAD;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.child;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.failure;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.ok;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.scope;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.task;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The condensed report of a recording with more scopes than the limit (#117). */
class HtmlRendererCondensedTest {

  private static final Duration SLOW = Duration.ofSeconds(1);

  /** Scope {@code i} is open for {@code 10 + i % 90} ms, so the longest-lived are the 89s. */
  private static ScopeRecord plain(int i, String name) {
    int open = i * 100;
    return scope(i + 1, name, open, open + 10 + i % 90, ok(1, "t", LOAD, open, open + 5));
  }

  private static ScopeRecord failed(int i, String name) {
    int open = i * 100;
    return scope(i + 1, name, open, open + 5, task(1, "t", LOAD, open, open + 3, failure()));
  }

  private static TraceModel model(int n, int failedEvery) {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < n; i++) {
      scopes.add(
          failedEvery > 0 && i % failedEvery == 0 ? failed(i, "w-" + i) : plain(i, "w-" + i));
    }
    return new TraceModel(scopes);
  }

  private static List<String> shownNames(String html) {
    var names = new ArrayList<String>();
    var m = Pattern.compile("<section id=\"scope-\\d+\" data-scope=\"([^\"]*)\"").matcher(html);
    while (m.find()) names.add(m.group(1));
    return names;
  }

  @Test
  void atTheLimitEveryScopeIsDrawnAndTheReportIsTheOneWithNoLimit() {
    var model = model(50, 10);

    var atLimit = HtmlRenderer.render(model, SLOW, 50);

    assertThat(atLimit).isEqualTo(HtmlRenderer.render(model, SLOW, HtmlRenderer.UNLIMITED));
    assertThat(atLimit).isEqualTo(HtmlRenderer.render(model, SLOW));
    assertThat(atLimit).doesNotContain("condensed-notice");
    assertThat(atLimit).contains("id=\"trace-data\"").contains("id=\"export-json\"");
    assertThat(shownNames(atLimit)).hasSize(50);
  }

  @Test
  void aRootScopeWithAFailedNestedScopeIsShownWithItsChild() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 400; i++) scopes.add(plain(i, "w-" + i));
    var parent = new ScopeRecord.ParentRef(1, "w-0", 1);
    scopes.add(child(1000, "inner", 5, 8, parent, task(1, "t", LOAD, 5, 7, failure())));
    scopes.sort(java.util.Comparator.comparing(ScopeRecord::openTime));

    var html = HtmlRenderer.render(new TraceModel(scopes), SLOW, 300);

    // w-0 lasts 10 ms, as short as any, and is not among the 100 slowest
    assertThat(shownNames(html)).hasSize(1 + 100).startsWith("w-0");
    assertThat(ReportParts.exact(html))
        .contains("<div class=\"child-scope\">\n<section>\n<h2>inner ");
  }

  @Test
  void aCondensedOverviewEmbedsNoTraceAndHasNoExportButton() {
    var html = HtmlRenderer.render(model(500, 100), SLOW, 10);

    assertThat(html).doesNotContain("id=\"trace-data\"").doesNotContain("id=\"export-json\"");
    assertThat(html.length()).isLessThan(HtmlRenderer.render(model(500, 100), SLOW).length() / 2);
  }

  @Test
  void textFromTheRecordingIsStillEscapedInACondensedOverview() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 20; i++) scopes.add(plain(i, i == 0 ? "</script><b>x" : "w-" + i));
    scopes.set(0, failed(0, "</script><b>x"));

    var html = HtmlRenderer.render(new TraceModel(scopes), SLOW, 5);

    assertThat(html).contains("&lt;/script&gt;&lt;b&gt;x").doesNotContain("</script><b>");
  }

  @Test
  void theRepeatedScopesSectionStillCoversEveryScope() {
    var html = HtmlRenderer.render(repeated(500), SLOW, 10);

    assertThat(html).contains("<section id=\"repeated-scopes\">").contains("500 instances");
  }

  private static TraceModel repeated(int n) {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < n; i++) scopes.add(plain(i, "order-1"));
    return new TraceModel(scopes);
  }

  @Test
  void aLimitBelowOneIsRejected() {
    assertThatThrownBy(() -> HtmlRenderer.render(model(2, 0), SLOW, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theDefaultLimitIsWhatRenderUses() {
    var model = model(HtmlRenderer.DEFAULT_MAX_SCOPES + 1, 0);

    assertThat(HtmlRenderer.render(model)).contains("This report is condensed.");
    assertThat(HtmlRenderer.render(model, SLOW)).contains("This report is condensed.");
    assertThat(HtmlRenderer.render(model(HtmlRenderer.DEFAULT_MAX_SCOPES, 0)))
        .doesNotContain("condensed-notice");
  }

  /** A root scope of {@code ms} milliseconds opened at {@code open}, with one task. */
  private static ScopeRecord longFailed(long id, String name, int open, int ms) {
    return scope(id, name, open, open + ms, task(1, "t", LOAD, open, open + ms, failure()));
  }

  @Test
  void aFailedRootThatIsAlsoAmongTheLongestIsDrawnOnceAndTheSlowestAreTheOthers() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 400; i++) scopes.add(plain(i, "w-" + i));
    scopes.add(longFailed(5000, "long-failed", 100_000, 5000)); // longest of all
    var html = HtmlRenderer.render(new TraceModel(scopes), SLOW, 300);

    var names = shownNames(html);
    assertThat(names.stream().filter("long-failed"::equals)).hasSize(1);
    assertThat(names).hasSize(1 + 100).doesNotHaveDuplicates();
  }
}
