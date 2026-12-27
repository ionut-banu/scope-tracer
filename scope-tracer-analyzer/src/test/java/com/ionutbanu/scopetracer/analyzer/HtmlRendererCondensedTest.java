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
  private static final Pattern SECTION = Pattern.compile("<section id=\"scope-(\\d+)\"");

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

    var atLimit = ClassicReport.render(model, SLOW, 50);

    assertThat(atLimit).isEqualTo(ClassicReport.render(model, SLOW, HtmlRenderer.UNLIMITED));
    assertThat(atLimit).isEqualTo(ClassicReport.render(model, SLOW));
    assertThat(atLimit).doesNotContain("condensed");
    assertThat(atLimit).contains("id=\"trace-data\"").contains("id=\"export-json\"");
    assertThat(SECTION.matcher(atLimit).results().count()).isEqualTo(50);
  }

  @Test
  void aboveTheLimitTheReportSaysSoAndHowManyScopesItLeavesOut() {
    var model = model(500, 0);

    var html = ClassicReport.render(model, SLOW, 499);

    assertThat(html).contains("<div id=\"condensed-notice\"");
    assertThat(html).contains("This report is condensed.");
    assertThat(html).contains("holds 500 scopes, more than the limit of 499");
    assertThat(html).contains("<strong>400 of the 500 scopes are not drawn.</strong>");
    assertThat(html).contains("--max-scopes=unlimited").contains("--format=json");
    assertThat(html).contains("500 root scopes, 0 nested; 500 tasks");
    assertThat(html).contains("500 success, 0 failed, 0 cancelled, 0 incomplete");
    assertThat(html).contains("root scope duration over 500 closed: p50 ");
    assertThat(SECTION.matcher(html).results().count()).isEqualTo(CondensedReport.SLOWEST);
  }

  @Test
  void theSlowestRootScopesAreTheOnesShownLongestFirst() {
    var html = ClassicReport.render(model(500, 0), SLOW, 499);

    var names = shownNames(html);
    assertThat(names).hasSize(100);
    // i % 90 == 89 lasts 99 ms, the longest: i = 89, 179, 269, 359, 449 (five of them), then 88s.
    assertThat(names.subList(0, 5))
        .containsExactlyInAnyOrder("w-89", "w-179", "w-269", "w-359", "w-449");
    assertThat(names).doesNotContain("w-0");
  }

  @Test
  void everyFailedRootScopeIsShownBeforeTheSlowestAndCountedOnce() {
    var model = model(500, 100); // i = 0, 100, ... 400 fail

    var html = ClassicReport.render(model, SLOW, 499);

    var names = shownNames(html);
    assertThat(names.subList(0, 5)).containsExactly("w-0", "w-100", "w-200", "w-300", "w-400");
    assertThat(names).hasSize(5 + 100).doesNotHaveDuplicates();
    assertThat(html)
        .contains("root scopes with a failed, cancelled or unfinished scope in them: 5 of 5");
    assertThat(html).contains("slowest of the other root scopes: 100");
    assertThat(html).contains("495 success, 5 failed");
  }

  @Test
  void theListOfFailedScopesIsCappedAndTheNoticeSaysHowManyWereLeftOut() {
    var model = model(1000, 2); // 500 fail

    var html = ClassicReport.render(model, SLOW, 999);

    assertThat(html)
        .contains(
            "200 of the 500 root scopes with a failed, cancelled or unfinished scope somewhere in them");
    assertThat(html).contains("(the first 200, failed first)");
    assertThat(shownNames(html)).hasSize(200 + 100);
    assertThat(html).contains("<strong>700 of the 1000 scopes are not drawn.</strong>");
  }

  @Test
  void aRootScopeWithAFailedNestedScopeIsShownWithItsChild() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 300; i++) scopes.add(plain(i, "w-" + i));
    var parent = new ScopeRecord.ParentRef(1, "w-0", 1);
    scopes.add(child(1000, "inner", 5, 8, parent, task(1, "t", LOAD, 5, 7, failure())));
    scopes.sort(java.util.Comparator.comparing(ScopeRecord::openTime));

    var html = ClassicReport.render(new TraceModel(scopes), SLOW, 300);

    assertThat(shownNames(html).get(0)).isEqualTo("w-0");
    assertThat(html).contains("<div class=\"child-scope\">").contains("inner");
    assertThat(html).contains("<strong>199 of the 301 scopes are not drawn.</strong>");
  }

  @Test
  void aCondensedReportEmbedsNoTraceAndHasNoExportButton() {
    var html = ClassicReport.render(model(500, 100), SLOW, 10);

    assertThat(html).doesNotContain("id=\"trace-data\"").doesNotContain("id=\"export-json\"");
    assertThat(html.length()).isLessThan(ClassicReport.render(model(500, 100), SLOW).length() / 2);
  }

  @Test
  void theFilterAndThePolicyAreUnchangedAndEveryOverviewLinkHasItsSection() {
    var html = ClassicReport.render(model(500, 100), SLOW, 10);

    var full = ClassicReport.render(model(5, 0), SLOW);
    int a = full.indexOf("<meta http-equiv=\"Content-Security-Policy\"");
    int b = html.indexOf("<meta http-equiv=\"Content-Security-Policy\"");
    assertThat(html.substring(b, html.indexOf("\n", b)))
        .isEqualTo(full.substring(a, full.indexOf("\n", a)));
    assertThat(html).contains("id=\"search\"").contains("id=\"errors-only\"");
    assertThat(html.split("<script", -1)).hasSize(2);
    var links = Pattern.compile("<a href=\"#scope-(\\d+)\"").matcher(html).results().toList();
    assertThat(links).hasSize(105);
    for (var link : links) assertThat(html).contains("<section id=\"scope-" + link.group(1) + "\"");
  }

  @Test
  void textFromTheRecordingIsStillEscapedInACondensedReport() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 20; i++) scopes.add(plain(i, i == 0 ? "</script><b>x" : "w-" + i));
    scopes.set(0, failed(0, "</script><b>x"));

    var html = ClassicReport.render(new TraceModel(scopes), SLOW, 5);

    assertThat(html).contains("&lt;/script&gt;&lt;b&gt;x").doesNotContain("</script><b>");
  }

  @Test
  void theRepeatedScopesSectionStillCoversEveryScope() {
    var html = ClassicReport.render(repeated(500), SLOW, 10);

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

    assertThat(ClassicReport.render(model)).contains("This report is condensed.");
    assertThat(ClassicReport.render(model, SLOW)).contains("This report is condensed.");
    assertThat(ClassicReport.render(model(HtmlRenderer.DEFAULT_MAX_SCOPES, 0)))
        .doesNotContain("condensed");
  }

  /** A root scope of {@code ms} milliseconds opened at {@code open}, with one task. */
  private static ScopeRecord longFailed(long id, String name, int open, int ms) {
    return scope(id, name, open, open + ms, task(1, "t", LOAD, open, open + ms, failure()));
  }

  @Test
  void aFailedRootThatIsAlsoAmongTheLongestIsDrawnOnceAndTheSlowestAreTheOthers() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 300; i++) scopes.add(plain(i, "w-" + i));
    scopes.add(longFailed(5000, "long-failed", 100_000, 5000)); // longest of all
    var html = ClassicReport.render(new TraceModel(scopes), SLOW, 300);

    var names = shownNames(html);
    assertThat(names.stream().filter("long-failed"::equals)).hasSize(1);
    assertThat(names.get(0)).isEqualTo("long-failed");
    assertThat(names).hasSize(1 + 100).doesNotHaveDuplicates();
    assertThat(html).contains("slowest of the other root scopes: 100");
    assertThat(html).contains(" then the 100 slowest of the other closed root scopes");
  }

  @Test
  void
      failedComeBeforeCancelledBeforeUnfinishedWhateverTheOpenOrderAndCompleteOnesAreNotProblems() {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(scope(1, "unfinished-first", 0, null, task(1, "t", LOAD, 0, null, failure())));
    scopes.add(
        scope(
            2,
            "cancelled-second",
            10,
            20,
            task(
                1,
                "t",
                LOAD,
                10,
                15,
                new com.ionutbanu.scopetracer.analyzer.model.TaskOutcome.Cancelled())));
    scopes.add(longFailed(3, "failed-third", 30, 5));
    for (int i = 0; i < 20; i++) scopes.add(plain(100 + i, "w-" + i));

    var html = ClassicReport.render(new TraceModel(scopes), SLOW, 5);

    assertThat(shownNames(html).subList(0, 3))
        .containsExactly("failed-third", "cancelled-second", "unfinished-first");
    assertThat(html).contains("3 of the 3 root scopes with a failed, cancelled or unfinished");
    assertThat(html)
        .contains("root scopes with a failed, cancelled or unfinished scope in them: 3 of 3");
  }

  @Test
  void unfinishedRootsThatFallOffTheCappedListAreNotDrawnAsSlowestAndDoNotBreakTheSelection() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 250; i++) {
      scopes.add(
          scope(1 + i, "open-" + i, i * 10, null, task(1, "t", LOAD, i * 10, null, failure())));
    }
    for (int i = 0; i < 150; i++) scopes.add(plain(1000 + i, "w-" + i));

    var html = ClassicReport.render(new TraceModel(scopes), SLOW, 300);

    var names = shownNames(html);
    assertThat(names).hasSize(200 + 100).doesNotHaveDuplicates();
    assertThat(names.subList(0, 200)).allMatch(n -> n.startsWith("open-"));
    assertThat(names.subList(200, 300)).allMatch(n -> n.startsWith("w-"));
    assertThat(html).contains("200 of the 250 root scopes with a failed");
    assertThat(html)
        .contains("<strong>100 of the 400 scopes are not drawn.</strong>".replace("100", "100"));
  }

  @Test
  void theSummaryCountsNestedScopesTasksIncompleteRootsAndGivesTheRightPercentiles() {
    var a = scope(1, "a", 0, 10, ok(1, "t", LOAD, 0, 5));
    var inner =
        child(2, "inner", 1, 4, new ScopeRecord.ParentRef(1, "a", 1), ok(1, "t", LOAD, 1, 3));
    var b = longFailed(3, "b", 20, 10);
    var c = scope(4, "c", 30, null, task(1, "t", LOAD, 30, null, failure()));
    var d = scope(5, "d", 40, 60, ok(1, "t", LOAD, 40, 50));

    var html = ClassicReport.render(new TraceModel(List.of(a, inner, b, c, d)), SLOW, 3);

    assertThat(html).contains("<li>4 root scopes, 1 nested; 5 tasks</li>");
    assertThat(html)
        .contains(
            "<li>root scopes by their own tasks: 2 success, 1 failed, 0 cancelled, 1 incomplete</li>");
    assertThat(html)
        .contains("<li>root scope duration over 3 closed: p50 10.00ms, max 20.00ms</li>");
    assertThat(html).contains("<strong>0 of the 5 scopes are not drawn.</strong>");
  }
}
