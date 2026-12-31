package com.ionutbanu.scopetracer.plugin.model;

import static com.ionutbanu.scopetracer.plugin.model.Findings.scope;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The {@code N} of the report's {@code #run-N}, worked out from the JSON's scopes (#445). */
class RunNumbersTest {

  @Test
  void rootsAreNumberedInTheJsonsOrderAndNestedScopesAreNot() {
    var numbers =
        RunNumbers.of(List.of(scope(9, 5L), scope(5, null), scope(6, 5L), scope(2, null)));

    assertThat(numbers.ofRuns(List.of(2L, 5L))).containsExactly(2, 1);
    assertThat(numbers.ofRuns(List.of(9L, 6L, 77L))).isEmpty();
  }

  @Test
  void aScopeWhoseParentIsNotInTheRecordingIsARoot() {
    var numbers = RunNumbers.of(List.of(scope(1, null), scope(2, 99L), scope(3, 2L)));

    assertThat(numbers.ofRuns(List.of(1L, 2L, 3L))).containsExactly(1, 2);
  }

  @Test
  void ofScopesWithOneIdOnlyTheFirstCounts() {
    var numbers =
        RunNumbers.of(
            List.of(scope(1, null), scope(1, null), scope(2, 1L), scope(2, null), scope(3, null)));

    assertThat(numbers.ofRuns(List.of(1L, 2L, 3L))).containsExactly(1, 2);
  }

  @Test
  void scopesOnAParentLoopHaveNoNumber() {
    var numbers =
        RunNumbers.of(
            List.of(scope(1, 2L), scope(2, 1L), scope(3, 3L), scope(4, 1L), scope(5, null)));

    assertThat(numbers.ofRuns(List.of(1L, 2L, 3L, 4L, 5L))).containsExactly(1);
  }

  @Test
  void aDeepChainIsOneRunAndOverflowsNothing() {
    var scopes = new ArrayList<PluginScopeRecord>();
    for (long id = 10_000; id >= 2; id--) scopes.add(scope(id, id - 1));
    scopes.add(scope(1, null));

    long start = System.nanoTime();
    var numbers = RunNumbers.of(scopes);

    assertThat(numbers.ofRuns(List.of(1L, 2L, 10_000L))).containsExactly(1);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
  }

  /**
   * Real reports of the analyzer: every article {@code run-N} holds the scopes of the root numbered
   * {@code N} here, and all of them. This is what notices a change of the page's numbering.
   */
  @ParameterizedTest
  @CsvSource({"many-runs.html, 64", "nested.html, 1", "example, 9"})
  void theNumbersAreThoseOfTheReportsArticles(String report, int runs) throws IOException {
    var html =
        Files.readString(
            report.equals("example")
                ? ReportInChrome.exampleReport()
                : ReportInChrome.galleryDir().resolve(report));
    var data =
        Pattern.compile("(?s)<script type=\"application/json\" id=\"trace-data\">(.*?)</script>")
            .matcher(html);
    assertThat(data.find()).isTrue();
    var scopes = TraceModelJsonParser.parse(data.group(1)).scopes();
    var byNumber = subtreesByNumber(scopes);

    var articles = new HashMap<Integer, TreeSet<Long>>();
    var article =
        Pattern.compile("(?s)<article class=\"run\" id=\"run-(\\d+)\"[^>]*>(.*?)</article>")
            .matcher(html);
    while (article.find()) {
      var ids = new TreeSet<Long>();
      var id = Pattern.compile("data-scope-id=\"(\\d+)\"").matcher(article.group(2));
      while (id.find()) ids.add(Long.valueOf(id.group(1)));
      articles.put(Integer.valueOf(article.group(1)), ids);
    }
    assertThat(articles).hasSize(runs).isEqualTo(byNumber);
  }

  /** The ids of each root and everything under it, by the root's number. */
  private static Map<Integer, TreeSet<Long>> subtreesByNumber(List<PluginScopeRecord> scopes) {
    var numbers = RunNumbers.of(scopes);
    var children = new HashMap<Long, List<Long>>();
    for (var s : scopes) {
      if (s.parent() != null) {
        children
            .computeIfAbsent(s.parent().parentScopeId(), k -> new ArrayList<>())
            .add(s.scopeId());
      }
    }
    var result = new HashMap<Integer, TreeSet<Long>>();
    for (var s : scopes) {
      for (int number : numbers.ofRuns(List.of(s.scopeId()))) {
        var ids = new TreeSet<Long>();
        var todo = new ArrayDeque<>(List.of(s.scopeId()));
        while (!todo.isEmpty()) {
          var id = todo.pop();
          ids.add(id);
          todo.addAll(children.getOrDefault(id, List.of()));
        }
        result.put(number, ids);
      }
    }
    return result;
  }
}
