package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The scope's joiner in the report's other places (#278): the tree view's scope row, the scope
 * lifetime bar's {@code <title>} and the repeated-scopes group that mixes joiners. A scope or group
 * with no joiner renders as before.
 */
class HtmlRendererJoinerPlacesTest {

  private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
  private static final String ANY = "Joiner.anySuccessfulOrThrow";
  private static final String ALL = "Joiner.allSuccessfulOrThrow";
  private static final String CUSTOM = "com.acme.Checkout$1Quorum";

  // --- scope bar title ---

  @Test
  void theBarTitleEndsWithTheJoiner() {
    assertThat(HtmlRenderer.scopeBarTitle(scope(1, "a", ANY, null)))
        .isEqualTo("a | 10.00ms | joiner: " + ANY);
  }

  @Test
  void theBarTitleIsAsBeforeWithoutAJoiner() {
    assertThat(HtmlRenderer.scopeBarTitle(scope(1, "a", null, null))).isEqualTo("a | 10.00ms");
  }

  @Test
  void theBarTitleEscapesTheJoiner() {
    assertThat(HtmlRenderer.scopeBarTitle(scope(1, "a", "x.<O>&\"Jö\"", null)))
        .isEqualTo("a | 10.00ms | joiner: x.&lt;O&gt;&amp;&quot;Jö&quot;");
  }

  @Test
  void anUnclosedScopeKeepsItsDurationRule() {
    var open = new ScopeRecord(1, "u", "main", 1, T0, null, List.of(), null, null, null, ANY);

    assertThat(HtmlRenderer.scopeBarTitle(open)).isEqualTo("u | 0ns | joiner: " + ANY);
  }

  // --- tree view ---

  @Test
  void everyTreeRowAndEveryBarShowsItsOwnJoiner() {
    var html = ClassicReport.render(nesting());
    var tree = trees(html).get(0);

    assertThat(rows(tree, "outer"))
        .allSatisfy(r -> assertThat(r).contains("tasks: 1 · joiner: " + ANY));
    assertThat(rows(tree, "inner"))
        .allSatisfy(r -> assertThat(r).contains("tasks: 1 · joiner: " + CUSTOM));
    assertThat(rows(tree, "leaf")).allSatisfy(r -> assertThat(r).doesNotContain("joiner"));
    assertThat(tree)
        .contains("<title>outer | 10.00ms | joiner: " + ANY + "</title>")
        .contains("<title>inner | 6.00ms | joiner: " + CUSTOM + "</title>")
        .contains("<title>leaf | 2.00ms</title>");
    // the detail view's bars say it too
    assertThat(html.replace(tree, ""))
        .contains("<title>inner | 6.00ms | joiner: " + CUSTOM + "</title>");
  }

  @Test
  void theParentRefStaysBeforeTheMeta() {
    var tree = trees(ClassicReport.render(nesting())).get(0);

    assertThat(tree)
        .contains(
            "inner <span class=\"parent-ref\">↳ task 1 of outer</span>"
                + " <span class=\"tree-meta\">6.00ms · tasks: 1 · joiner: "
                + CUSTOM
                + "</span>");
  }

  @Test
  void theTreeRowEscapesTheJoiner() {
    var scopes = new ArrayList<>(nesting().scopes());
    scopes.set(1, withJoiner(scopes.get(1), "x.<O>&\"Jö\""));
    var tree = trees(ClassicReport.render(new TraceModel(scopes))).get(0);

    assertThat(tree).contains("tasks: 1 · joiner: x.&lt;O&gt;&amp;&quot;Jö&quot;");
    assertThat(tree).doesNotContain("joiner: x.<O>");
  }

  @Test
  void aTreeOfScopesWithoutJoinersIsAsBefore() {
    var scopes = nesting().scopes().stream().map(s -> withJoiner(s, null)).toList();
    var html = ClassicReport.render(new TraceModel(scopes));

    assertThat(html).doesNotContain("joiner:");
    assertThat(JoinerText.strip(ClassicReport.render(nesting()), nesting().scopes()))
        .isEqualTo(html);
  }

  @Test
  void aCancelledAndAnUnclosedScopeShowTheirJoinerToo() {
    var cancelled =
        new ScopeRecord(
            1, "c", "main", 1, T0, T0.plusMillis(10), tasks(1), null, T0.plusMillis(4), null, ANY);
    var unclosed =
        new ScopeRecord(
            2,
            "n",
            "main",
            1,
            T0.plusMillis(1),
            null,
            tasks(1),
            new ScopeRecord.ParentRef(1, "c", 1),
            null,
            null,
            ALL);
    var tree = trees(ClassicReport.render(new TraceModel(List.of(cancelled, unclosed)))).get(0);

    assertThat(rows(tree, "c")).allSatisfy(r -> assertThat(r).contains("joiner: " + ANY));
    assertThat(rows(tree, "n"))
        .allSatisfy(r -> assertThat(r).contains("not closed · tasks: 1 · joiner: " + ALL));
  }

  // --- repeated scopes ---

  @Test
  void aGroupThatMixesJoinersSaysSoAndIsNotSplit() {
    var html =
        ClassicReport.render(
            new TraceModel(
                List.of(
                    scope(1, "twin", ALL, null),
                    scope(2, "twin", CUSTOM, null),
                    scope(3, "twin", CUSTOM, null))));

    assertThat(repeated(html))
        .contains("3 instances")
        .contains(
            "<p class=\"repeated-meta\">joiners: "
                + CUSTOM
                + " ×2 &nbsp;·&nbsp; "
                + ALL
                + " ×1</p>");
  }

  @Test
  void theCountsAreOrderedByInstancesThenName() {
    var html =
        ClassicReport.render(
            new TraceModel(
                List.of(
                    scope(1, "t", "b", null), scope(2, "t", "a", null), scope(3, "t", "c", null))));

    assertThat(repeated(html)).contains("joiners: a ×1 &nbsp;·&nbsp; b ×1 &nbsp;·&nbsp; c ×1");
  }

  @Test
  void aGroupWithOneJoinerNoneOrOneNamedAndOneNullHasNoLine() {
    for (var joiners :
        List.of(
            List.of(ANY, ANY),
            java.util.Arrays.<String>asList(null, null),
            java.util.Arrays.asList(ANY, null))) {
      var html =
          ClassicReport.render(
              new TraceModel(
                  List.of(
                      scope(1, "twin", joiners.get(0), null),
                      scope(2, "twin", joiners.get(1), null))));

      assertThat(repeated(html))
          .as(joiners.toString())
          .contains("2 instances")
          .doesNotContain("joiners:");
    }
  }

  @Test
  void theMixedLineEscapesTheJoiner() {
    var html =
        ClassicReport.render(
            new TraceModel(List.of(scope(1, "t", "x<&>", null), scope(2, "t", ANY, null))));

    assertThat(repeated(html)).contains("x&lt;&amp;&gt; ×1");
  }

  @Test
  void theMixedLineIsTheOnlyChangeToTheSection() {
    var model =
        new TraceModel(List.of(scope(1, "twin", ALL, null), scope(2, "twin", CUSTOM, null)));
    var unnamed = new TraceModel(model.scopes().stream().map(s -> withJoiner(s, null)).toList());

    assertThat(JoinerText.strip(ClassicReport.render(model), model.scopes()))
        .isEqualTo(ClassicReport.render(unnamed));
  }

  @Test
  void theJsonOfAGroupDoesNotChange() {
    var model =
        new TraceModel(List.of(scope(1, "twin", ALL, null), scope(2, "twin", CUSTOM, null)));
    var unnamed = new TraceModel(model.scopes().stream().map(s -> withJoiner(s, null)).toList());
    String json = TraceModelJson.toJson(model);
    String jsonUnnamed = TraceModelJson.toJson(unnamed);

    assertThat(repeatedScopesJson(json))
        .contains("\"key\":\"twin\"")
        .isEqualTo(repeatedScopesJson(jsonUnnamed));
    assertThat(json).doesNotContain("joiners");
  }

  // --- harness ---

  /** The {@code repeatedScopes} of {@code json}; {@code kinds}, further on, names joiners. */
  private static String repeatedScopesJson(String json) {
    return json.substring(json.indexOf("\"repeatedScopes\":"), json.indexOf(",\"recordingEnd\""));
  }

  private static String repeated(String html) {
    int from = html.indexOf("<section id=\"repeated-scopes\">");
    assertThat(from).isNotNegative();
    return html.substring(from, html.indexOf("</section>", from));
  }

  /** The tree views of the report, as {@code HtmlRendererTreeTest} cuts them. */
  private static List<String> trees(String html) {
    return HtmlRendererTreeTest.trees(html);
  }

  /** The title of each tree row of the scope called {@code name}: its label's {@code title}. */
  private static List<String> rows(String tree, String name) {
    var found =
        Pattern.compile(
                "<span class=\"tree-label\" style=\"[^\"]*\" title=\"("
                    + Pattern.quote(name)
                    + " [^\"]*)\"")
            .matcher(tree)
            .results()
            .map(m -> m.group(1))
            .toList();
    assertThat(found).as("rows of " + name).isNotEmpty();
    return found;
  }

  private static TraceModel nesting() {
    var outer = scope(1, "outer", ANY, null);
    var inner =
        new ScopeRecord(
            2,
            "inner",
            "main",
            1,
            T0.plusMillis(1),
            T0.plusMillis(7),
            tasks(1),
            new ScopeRecord.ParentRef(1, "outer", 1),
            null,
            null,
            CUSTOM);
    var leaf =
        new ScopeRecord(
            3,
            "leaf",
            "main",
            1,
            T0.plusMillis(2),
            T0.plusMillis(4),
            tasks(1),
            new ScopeRecord.ParentRef(2, "inner", 1),
            null,
            null,
            null);
    return new TraceModel(List.of(outer, inner, leaf));
  }

  private static ScopeRecord scope(long id, String name, String joiner, Instant cancel) {
    return new ScopeRecord(
        id,
        name,
        "main",
        1,
        T0.plusSeconds(id),
        T0.plusSeconds(id).plusMillis(10),
        tasks(1),
        null,
        cancel,
        null,
        joiner);
  }

  private static List<TaskRecord> tasks(long id) {
    return List.of(
        new TaskRecord(
            id, "t" + id, "vt", 20, T0.plusMillis(1), T0.plusMillis(3), new TaskOutcome.Success()));
  }

  private static ScopeRecord withJoiner(ScopeRecord s, String joiner) {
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
        s.cancelThreadId(),
        joiner);
  }
}
