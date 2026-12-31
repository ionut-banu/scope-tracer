package com.ionutbanu.scopetracer.demos;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The committed gallery against the scenarios that produced it. It runs nothing and times nothing:
 * the committed reports hold times, so only their shape is compared here, and {@code GalleryMain
 * --check} (a CI step) is what regenerates and compares the markup.
 */
class GalleryTest {

  private static final long PAGE_BUDGET = 40 * 1024;
  private static final long REPORT_BUDGET = 220 * 1024;

  /** For {@code many-runs}, which holds 64 runs. */
  private static final long OVERVIEW_BUDGET = 1536 * 1024;

  /**
   * The heading after the banner, with only the zero-size definitions of the diagram and the clock
   * between: they must be outside the runs, which can be hidden.
   */
  static final Pattern BANNER_THEN_HEADING =
      Pattern.compile(
          Pattern.quote(GalleryMain.BANNER)
              + "(<svg class=\"(cause|clock)-defs\" width=\"0\" height=\"0\"[^>]*>"
              + "<defs>((?!</defs>).)*</defs></svg>\n){2}"
              + "<h1>scope-tracer report</h1>");

  private static Path repositoryRoot() {
    var dir = Path.of("").toAbsolutePath();
    while (dir != null && !Files.isDirectory(dir.resolve("docs"))) {
      dir = dir.getParent();
    }
    assertThat(dir).as("a directory with docs/ above the working directory").isNotNull();
    return dir;
  }

  private static String read(String relative) throws IOException {
    return Files.readString(repositoryRoot().resolve(relative), StandardCharsets.UTF_8);
  }

  private static List<String> committedFiles() {
    var files = new ArrayList<String>();
    files.add("docs/gallery/index.html");
    GalleryCatalog.ALL.forEach(s -> files.add(s.reportFile()));
    return files;
  }

  @Test
  void theCatalogHasTheTenSectionsInOrder() {
    assertThat(GalleryCatalog.ALL)
        .extracting(GalleryScenario::id)
        .containsExactly(
            "fail-fast",
            "all-successful",
            "any-successful",
            "await-all",
            "custom-joiner",
            "timeout",
            "nested",
            "ignores-interrupt",
            "order-processing",
            "many-runs");
  }

  @Test
  void everyScenarioHasACommittedReportAndASectionWithItsOwnLink() throws Exception {
    var page = read("docs/gallery/index.html");
    for (var s : GalleryCatalog.ALL) {
      assertThat(repositoryRoot().resolve(s.reportFile())).as(s.id()).isRegularFile();
      assertThat(page)
          .contains("<section id=\"" + s.id() + "\">")
          .contains("<iframe src=\"" + s.reportHref() + "\" loading=\"lazy\"")
          .contains("<a href=\"" + s.reportHref() + "\">Open the full " + s.id() + " report</a>");
    }
    assertThat(page).contains("../example/order-processing-report.html");
  }

  @Test
  void theCommittedPageIsThePageTheGeneratorWrites() throws Exception {
    var generated = GalleryPage.render(repositoryRoot(), GalleryCatalog.ALL);

    assertThat(read("docs/gallery/index.html")).isEqualTo(generated);
  }

  @Test
  void aSnippetIsTheSourceBetweenItsMarkersAndChangingTheSourceChangesThePage(@TempDir Path copy)
      throws Exception {
    for (var s : GalleryCatalog.ALL) {
      var target = copy.resolve(s.sourceFile());
      Files.createDirectories(target.getParent());
      Files.copy(
          repositoryRoot().resolve(s.sourceFile()),
          target,
          java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
    assertThat(GalleryPage.render(copy, GalleryCatalog.ALL))
        .isEqualTo(read("docs/gallery/index.html"));

    var source = copy.resolve(GalleryCatalog.ALL.get(0).sourceFile());
    Files.writeString(
        source,
        Files.readString(source).replace("inventory service unavailable", "inventory is down"));

    var changed = GalleryPage.render(copy, GalleryCatalog.ALL);
    assertThat(changed).contains("inventory is down").isNotEqualTo(read("docs/gallery/index.html"));
  }

  @Test
  void aMissingMarkerIsAnErrorNotAnEmptySnippet() {
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> Snippets.extract(List.of("a", "b"), "nope", "X.java"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("gallery:begin nope")
        .hasMessageContaining("X.java");
  }

  @Test
  void snippetsAreDedentedAndKeepTheirRelativeIndentation() {
    var lines =
        List.of(
            "class A {",
            "  void m() {",
            "    // gallery:begin x",
            "    try (var s = open()) {",
            "      s.go();",
            "    }",
            "",
            "    // gallery:end x",
            "  }",
            "}");

    assertThat(Snippets.extract(lines, "x", "A.java"))
        .isEqualTo("try (var s = open()) {\n  s.go();\n}\n");
  }

  @Test
  void everyCommittedReportShowsTheShapeItsScenarioDeclares() throws Exception {
    for (var s : GalleryCatalog.ALL) {
      var observed = ReportRows.observe(read(s.reportFile()));

      assertThat(s.shape().structureProblems(observed)).as(s.id()).isEmpty();
    }
  }

  @Test
  void theReportParserReadsNestingFromTheRenderedReport() throws Exception {
    var observed = ReportRows.observe(read("docs/gallery/reports/nested.html"));

    assertThat(observed)
        .extracting(
            Shape.ObservedScope::name, Shape.ObservedScope::parent, Shape.ObservedScope::parentTask)
        .containsExactlyInAnyOrder(
            org.assertj.core.groups.Tuple.tuple("request", null, null),
            org.assertj.core.groups.Tuple.tuple("checkout", "request", "handle-checkout"),
            org.assertj.core.groups.Tuple.tuple("payment", "checkout", "take-payment"));
  }

  /** One entry for each scope, and none for the overview's section of a kind of run. */
  @Test
  void theReportParserReadsAnOverview() throws Exception {
    var html = read("docs/gallery/reports/many-runs.html");
    assertThat(html).contains("<div id=\"overview\">", "<section class=\"kind-section\"");

    var observed = ReportRows.observe(html);

    assertThat(observed).hasSize(88);
    assertThat(observed.stream().filter(s -> s.parent() == null)).hasSize(64);
    assertThat(observed).extracting(Shape.ObservedScope::name).doesNotContain("");
  }

  /** The text over the report names a finding of each kind (#440). */
  @Test
  void theOverviewShowsWhatEachKindWasWrittenToShow() throws Exception {
    var html = read("docs/gallery/reports/many-runs.html");

    assertThat(html)
        .contains("<h1>64 runs of 3 kinds over ")
        .contains("</b> kept running after the cancel in 4 runs, for ")
        .contains("4 runs failed the same way: ")
        .contains("4 runs reached a deadline")
        .contains("5 runs had a task fail and another answer, so they still succeeded.");
  }

  /** The text beside the report says that it names the deadline, and not when it was (#399). */
  @Test
  void theTimeoutReportNamesTheDeadline() throws Exception {
    var html = read("docs/gallery/reports/timeout.html");
    int headline = html.indexOf("<h2 class=\"headline\">");

    assertThat(html.substring(headline, html.indexOf("</h2>", headline)))
        .contains("timeout</b> reached its deadline");
    assertThat(html)
        .contains("The recording does not say when that was.")
        .doesNotContain("does not say why");
  }

  @Test
  void theOrderReportHasNineRootScopesAndOneDeclinedOrder() throws Exception {
    var html = read("docs/example/order-processing-report.html");
    var observed = ReportRows.observe(html);

    assertThat(observed).hasSize(19);
    assertThat(observed.stream().filter(s -> s.parent() == null)).hasSize(9);
    assertThat(
            observed.stream()
                .filter(s -> s.name().startsWith("order-processing-"))
                .filter(s -> s.tasks().stream().anyMatch(t -> t.outcome().equals("failed"))))
        .extracting(Shape.ObservedScope::name)
        .containsExactly("order-processing-ORD-002");
    assertThat(observed).noneMatch(s -> s.name().equals("order-dispatch-ORD-002"));
  }

  @Test
  void theExampleReportOpensOnOrderTwoWhichHasACancelledSibling() throws Exception {
    var html = read("docs/example/order-processing-report.html");
    assertThat(html)
        .containsOnlyOnce(" data-first>")
        .containsOnlyOnce("<article class=\"run\" id=\"run-3\" data-first>");
    int start = html.indexOf("id=\"run-3\"");
    var run = html.substring(start, html.indexOf("</article>", start));

    int headline = run.indexOf("<h2 class=\"headline\">");
    assertThat(run.substring(headline, run.indexOf("</h2>", headline)))
        .contains("order-processing-ORD-002")
        .contains("fraud-check");
    assertThat(run)
        .contains("data-scope=\"order-processing-ORD-002\"")
        .contains("data-outcome=\"failed\"")
        .contains("<span class=\"outcome-failed\">")
        .contains("<span class=\"outcome-cancelled\">");
    // the landing page's frame names no run, so it shows this one
    assertThat(read("docs/index.html"))
        .contains("<iframe class=\"preview\" src=\"example/order-processing-report.html\"")
        .doesNotContain("order-processing-report.html#");
  }

  @Test
  void theExampleReportStartsWithTheBannerTheCommandInserts() throws Exception {
    assertThat(read("docs/example/order-processing-report.html"))
        .contains("<body>\n" + GalleryMain.BANNER)
        .containsPattern(BANNER_THEN_HEADING);
    for (var s : GalleryCatalog.ALL) {
      if (!s.banner()) {
        assertThat(read(s.reportFile())).doesNotContain("This is an example report");
      }
    }
  }

  @Test
  void removingTheCriticalPathNoteFromACommittedReportFailsTheCheck() throws Exception {
    var committed = read("docs/gallery/reports/all-successful.html");
    assertThat(committed).contains("critical-path-note\">");
    var without = committed.replaceAll(" ?<span class=\"critical-path-note\">.*?</span>", "");

    assertThat(ReportSkeleton.firstDifference(committed, without, false)).isNotNull();
    assertThat(ReportSkeleton.firstDifference(committed, committed, false)).isNull();
  }

  @Test
  void noFileLoadsAnythingFromTheNetwork() throws Exception {
    for (var file : committedFiles()) {
      assertThat(NetworkCheck.problems(read(file))).as(file).isEmpty();
    }
  }

  /**
   * The text over fail-fast sends the reader to its last boxes. The frame is as wide as {@code
   * main}, less its border and the margins and scroll bar of the report inside; what has to fit is
   * the diagram.
   */
  @Test
  void theDiagramOfFailFastFitsInTheGallerysFrame() throws Exception {
    int main = number("main \\{ max-width: (\\d+)px", read("docs/gallery/index.html"));
    int diagram =
        number(
            "<div class=\"cause\"[^>]*>\\s*<svg width=\"(\\d+)\"",
            read("docs/gallery/reports/fail-fast.html"));
    assertThat(main).as("in a window of 1200 px").isLessThanOrEqualTo(1200 - 2 * 20 - 15);
    assertThat(diagram).isLessThanOrEqualTo(main - 2 - 2 * 32 - 15);
  }

  private static int number(String pattern, String text) {
    var found = Pattern.compile(pattern).matcher(text);
    assertThat(found.find()).as(pattern).isTrue();
    return Integer.parseInt(found.group(1));
  }

  @Test
  void theSizeBudgetsHold() throws Exception {
    var root = repositoryRoot();
    assertThat(Files.size(root.resolve("docs/gallery/index.html")))
        .isLessThanOrEqualTo(PAGE_BUDGET);
    for (var s : GalleryCatalog.ALL) {
      assertThat(Files.size(root.resolve(s.reportFile())))
          .as(s.id())
          .isLessThanOrEqualTo(s.id().equals("many-runs") ? OVERVIEW_BUDGET : REPORT_BUDGET);
    }
  }

  @Test
  void noFileHoldsAnAbsolutePath() throws Exception {
    var checkout = repositoryRoot().toString();
    for (var file : committedFiles()) {
      var text = read(file);
      assertThat(text)
          .as(file)
          .doesNotContain(checkout)
          .doesNotContain("/Users/")
          .doesNotContain("/home/");
      assertThat(text).as(file).doesNotContainPattern("[A-Za-z]:\\\\\\\\");
    }
  }

  @Test
  void thePageSaysWhatItNeedsToSay() throws Exception {
    var page = read("docs/gallery/index.html");

    assertThat(page)
        .contains("JDK 27")
        .contains("<code>TracedScope</code>")
        .contains("The Java agent gives the same report")
        .contains("https://github.com/ionut-banu/scope-tracer#readme")
        .contains("names the joiner each scope was opened with")
        .doesNotContain("no event records which joiner")
        .contains("name=\"viewport\"")
        .contains("prefers-color-scheme: dark")
        .doesNotContain("/releases/download/");
  }
}
