package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RunPageTest.failingRun;
import static com.ionutbanu.scopetracer.analyzer.RunPageTest.manySteps;
import static com.ionutbanu.scopetracer.analyzer.RunPageTest.model;
import static com.ionutbanu.scopetracer.analyzer.RunPageTest.ok;
import static com.ionutbanu.scopetracer.analyzer.RunPageTest.render;
import static com.ionutbanu.scopetracer.analyzer.RunPageTest.scope;
import static com.ionutbanu.scopetracer.analyzer.RunPageTest.task;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.io.File;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the script of the run view's page does in a browser (#414), and how the page is laid out:
 * {@code run-page/harness.js} uses the pages in headless Chrome, once, and each test reads its part
 * of what was seen. The pages are used as they are written, with their policy: they are in frames
 * of the harness's page, which may look into them as Chrome is told to treat files as one origin.
 *
 * <p>Needs Chrome: {@code $CHROME}, or {@code google-chrome}, {@code chromium} and the like on the
 * {@code PATH}. Without one the tests are skipped, and fail when {@code CI} is set.
 */
class RunPageBrowserTest {

  /** The run {@code runs.html} shows first: of the five, the second fails. */
  private static final int FIRST = 2;

  /** Those that name no element, so that the first run is shown. */
  private static final List<String> NOWHERE =
      List.of(
          "",
          "#",
          "#run-0",
          "#run-6",
          "#run-13",
          "#run-01",
          "#run-abc",
          "#scope-99",
          "#%zz",
          "#\"><b>",
          "#.box",
          "#run-1,#run-3",
          "#trace");

  @TempDir static Path tmp;

  private static String chrome;

  /** The runs of {@code runs.html}. */
  private static TraceModel runs;

  private static Map<String, Object> seen;

  @BeforeAll
  static void useThePages() throws Exception {
    chrome = chrome();
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(scope(1, "good", 0, 50, ok(1, "a", 1, 20), ok(2, "b", 1, 40)));
    scopes.addAll(failingRun(2, "order", 1000));
    scopes.add(
        scope(5, "open", 2000, null, ok(1, "a", 2001, 2010), task(2, "b", 2001, null, null)));
    scopes.addAll(failingRun(6, "order", 3000));
    scopes.add(manySteps(9, "many", 4000, 110));
    runs = new TraceModel(scopes);
    write("runs.html", render(runs));

    var twelve =
        IntStream.rangeClosed(1, RunPage.MAX_RUNS)
            .mapToObj(i -> scope(i, "order-" + i, i, i + 50, ok(1, "a", i + 1, i + 20)));
    write("twelve.html", render(new TraceModel(twelve.toList())));

    var wide = "w".repeat(200);
    var tasks = IntStream.rangeClosed(1, 4).mapToObj(i -> ok(i, wide + i, 1, 5 * i));
    write(
        "wide.html",
        render(
            model(
                scope(1, wide, 0, 90, tasks.toArray(TaskRecord[]::new)),
                scope(2, wide, 100, 190, ok(1, wide, 101, 150)))));
    write("narrow.html", render(model(row(1))));
    write("never.html", render(model(row(6))));
    var equal = IntStream.rangeClosed(1, 8).mapToObj(i -> ok(i, "same", 1, 5));
    write("folded.html", render(model(scope(1, "f", 0, 90, equal.toArray(TaskRecord[]::new)))));

    // Words at both ends of their arrows, a folded box, and bars of all colours
    var drawings = new ArrayList<>(failingRun(1, "order", 0));
    var stop = new TaskOutcome.Cancelled();
    var error = new TaskOutcome.Failed("java.lang.Error", "no", "at x");
    drawings.add(
        scope(
            4,
            "last fails",
            1000,
            1090,
            1050,
            2,
            null,
            task(1, "a", 1001, 1052, stop),
            task(2, "b", 1001, 1050, error)));
    var folds = IntStream.rangeClosed(1, 8).mapToObj(i -> ok(i, "same", 2001, 2005));
    drawings.add(scope(5, "f", 2000, 2090, folds.toArray(TaskRecord[]::new)));
    drawings.add(scope(6, "open", 3000, null, task(1, "a", 3001, null, null)));
    write("drawings.html", render(new TraceModel(drawings)));

    var fragments = new ArrayList<>(NOWHERE);
    fragments.addAll(
        List.of("#run-1", "#run-3", "#run-5", "#scope-2", "#scope-3", "#repeated-scopes"));
    var list =
        fragments.stream().map(f -> "'" + f + "'").collect(Collectors.joining(",", "[", "]"));
    String dom;
    // --dump-dom writes the DOM once the page has loaded. An image that never answers keeps it
    // loading until the harness is done; Chrome's virtual time ran out at random instead.
    try (var silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      write(
          "harness.html",
          "<!DOCTYPE html><meta charset=\"UTF-8\"><body><img id=\"hold\" alt=\"\" src=\"http://127.0.0.1:"
              + silent.getLocalPort()
              + "/\"><script>var FRAGMENTS = "
              + list
              + ";\n"
              + Files.readString(TestRecordings.resource("run-page/harness.js"))
              + "</script></body>");
      dom = dump("harness.html");
    }
    var result = Pattern.compile("(?s)<pre id=\"run-page-result\">(.*?)</pre>").matcher(dom);
    assertThat(result.find()).as("Chrome (%s) dumped a result", chrome).isTrue();
    seen =
        TestJson.object(
            result
                .group(1)
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&amp;", "&"));
    assertThat(seen.get("error")).as("harness error").isNull();
  }

  /** A scope whose diagram is a row of {@code boxes} boxes. */
  private static ScopeRecord row(int boxes) {
    var tasks = IntStream.rangeClosed(1, boxes).mapToObj(i -> ok(i, "t" + i, 1, 10 * i));
    return scope(1, "row", 0, 90, tasks.toArray(TaskRecord[]::new));
  }

  private static void write(String name, String text) throws Exception {
    Files.writeString(tmp.resolve(name), text);
  }

  /** The page at {@code address} after its scripts ran. */
  private static String dump(String address) throws Exception {
    var dom = Files.createTempFile(tmp, "dom", ".html");
    var process =
        new ProcessBuilder(
                chrome,
                "--headless",
                "--disable-gpu",
                "--no-sandbox",
                "--no-first-run",
                "--disable-background-networking",
                "--disable-component-update",
                "--allow-file-access-from-files",
                "--window-size=1300,900",
                "--user-data-dir=" + Files.createTempDirectory(tmp, "chrome-profile"),
                "--dump-dom",
                tmp.toUri() + address)
            .redirectOutput(dom.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    if (!process.waitFor(90, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new AssertionError("Chrome did not finish in 90 s on " + address);
    }
    return Files.readString(dom, StandardCharsets.UTF_8);
  }

  private static String chrome() {
    var fromEnv = System.getenv("CHROME");
    if (fromEnv != null && !fromEnv.isBlank()) return fromEnv;
    var path = System.getenv("PATH");
    for (var name :
        List.of("google-chrome", "google-chrome-stable", "chromium", "chromium-browser")) {
      for (var dir : (path == null ? "" : path).split(File.pathSeparator)) {
        var candidate = Path.of(dir, name);
        if (Files.isExecutable(candidate)) return candidate.toString();
      }
    }
    assertThat(System.getenv("CI"))
        .as("no Chrome found and CI is set: these tests must run")
        .isNull();
    assumeTrue(false, "no Chrome found; set CHROME to run these tests");
    return null;
  }

  private static Map<String, Object> at(String... path) {
    var value = seen;
    for (var key : path) {
      assertThat(value).containsKey(key);
      value = TestJson.object(value.get(key));
    }
    return value;
  }

  // ── the policy ─────────────────────────────────────────────────────────────

  /** Not through the harness: only the page itself, as a reader opens it. */
  @Test
  void theScriptRunsUnderThePagesOwnPolicy() throws Exception {
    var dom = dump("runs.html#run-3");
    assertThat(dom).contains("Content-Security-Policy");
    var shown =
        Pattern.compile("<article([^>]*)>")
            .matcher(dom)
            .results()
            .map(r -> r.group(1))
            .filter(a -> !a.contains(" hidden"))
            .toList();
    assertThat(shown).hasSize(1);
    assertThat(shown.get(0)).contains("id=\"run-3\"");
  }

  // ── the address ────────────────────────────────────────────────────────────

  private static void assertShown(Map<String, Object> look, int run) {
    assertThat(look)
        .containsEntry("shown", "run-" + run)
        .containsEntry("unhidden", 1L)
        .containsEntry("current", "#run-" + run)
        .containsEntry("otherCurrent", 1L)
        .containsEntry("failures", "");
  }

  @Test
  void aFragmentThatNamesNothingShowsTheFirstRun() {
    for (var fragment : NOWHERE) {
      var load = at("load", fragment);
      assertShown(load, FIRST);
      assertThat(load).as(fragment).containsEntry("top", 0L).containsEntry("focus", "none");
      var change = at("change", fragment);
      assertShown(change, FIRST);
      assertThat(change)
          .as(fragment)
          .containsEntry("focus", "headline run-" + FIRST)
          .containsEntry("headlineInView", true);
    }
  }

  @Test
  void withoutAFragmentThePageStaysAtTheTop() {
    assertThat(at("lowWindow")).containsEntry("headlineInView", false).containsEntry("top", 0L);
  }

  @Test
  void theFragmentOfARunShowsIt() {
    for (int n : List.of(1, 3, 5)) {
      var load = at("load", "#run-" + n);
      assertShown(load, n);
      assertThat(load).containsEntry("headlineInView", true).containsEntry("focus", "none");
      var change = at("change", "#run-" + n);
      assertShown(change, n);
      assertThat(change)
          .containsEntry("headlineInView", true)
          .containsEntry("focus", "headline run-" + n)
          .containsEntry("openExact", 0L);
    }
  }

  /** Too low for the headline to be there without the script's scroll. */
  @Test
  void theScriptItselfScrollsToTheHeadline() {
    var seen = at("tooLow");
    assertThat((Long) seen.get("scrolled")).isPositive();
    assertThat((Long) seen.get("top")).isBetween(-1L, (Long) seen.get("height") - 1);
  }

  @Test
  void aHeadlineScrolledToInASmallWindowHasRoomBelowIt() {
    var seen = at("smallWindow");
    assertThat((Long) seen.get("scrolled")).isPositive();
    assertThat((Long) seen.get("top")).isNotNegative();
    assertThat((Long) seen.get("bottom")).isLessThanOrEqualTo((Long) seen.get("height") / 2 + 1);
  }

  @Test
  void aHeadlineOverHalfTheWindowKeepsItsTopWhenReachedFromBelow() {
    var seen = at("tallFromBelow");
    assertThat((Long) seen.get("bottom") - (Long) seen.get("top"))
        .isGreaterThan((Long) seen.get("height") / 2);
    assertThat((Long) seen.get("top")).isBetween(-1L, 1L);
  }

  @Test
  void aHeadlineThatIsWellSeenDoesNotMove() {
    assertThat(at("wellSeen")).containsEntry("scrolled", 0L);
  }

  @Test
  void theWholeOfAClockTaskRowTakesTheClick() {
    var seen = at("wholeRow");
    assertThat((Long) seen.get("points")).isGreaterThan(500);
    assertThat(seen)
        .containsEntry("missed", 0L)
        .containsEntry("notPointers", 0L)
        .containsEntry("hiddenNumbers", 0L);
    assertThat((String) seen.get("marked")).startsWith("marked ");
  }

  @Test
  void theFragmentOfAScopeShowsItsRunWithItsNumbersOpen() {
    for (int k : List.of(2, 3)) {
      for (var when : List.of("load", "change")) {
        var look = at(when, "#scope-" + k);
        assertShown(look, k + 1);
        assertThat(look)
            .containsEntry("targetInView", true)
            .containsEntry("closedAround", 0L)
            .containsEntry("openExact", 1L)
            .containsEntry("focus", when.equals("load") ? "none" : "headline run-" + (k + 1));
      }
    }
  }

  @Test
  void theScriptItselfOpensAndScrollsToTheTarget() {
    assertThat(at("byTheScript"))
        .containsEntry("closedAround", 0L)
        .containsEntry("targetInView", true);
    assertThat((Long) at("byTheScript").get("top")).isPositive();
  }

  @Test
  void theFragmentOfSomethingOutsideTheRunsKeepsTheRun() {
    for (var when : List.of("load", "change")) {
      var look = at(when, "#repeated-scopes");
      assertShown(look, when.equals("load") ? FIRST : 1);
      assertThat(look)
          .containsEntry("targetInView", true)
          .containsEntry("closedAround", 0L)
          .containsEntry("focus", "none");
    }
  }

  @Test
  void backAndForwardWalkTheRuns() {
    var walk = TestJson.list(seen.get("walk")).stream().map(TestJson::object).toList();
    var expected = List.of(FIRST, 4, 1, 4, FIRST, 4);
    assertThat(walk).hasSameSizeAs(expected);
    for (int i = 0; i < walk.size(); i++) {
      assertShown(walk.get(i), expected.get(i));
      assertThat(walk.get(i)).as("look " + i).containsEntry("headlineInView", true);
      if (i > 0) assertThat(walk.get(i)).containsEntry("focus", "headline run-" + expected.get(i));
    }
  }

  // ── the step player ────────────────────────────────────────────────────────

  private static final Pattern STEP = Pattern.compile("data-step=\"(\\d+)\"");

  /** The diagram of run {@code n} as it is written. */
  private static String diagram(int n) {
    var html = render(runs);
    var article = html.substring(html.indexOf("id=\"run-" + n + "\""));
    int from = article.indexOf("<div class=\"cause\"");
    return article.substring(from, article.indexOf("</svg>", from));
  }

  /** {@code player} is what step {@code k} of run {@code n} should look like; 0 for all. */
  private static void assertStep(Map<String, Object> player, int n, int k, int steps) {
    var diagram = diagram(n);
    var later =
        STEP.matcher(diagram)
            .results()
            .map(r -> Long.parseLong(r.group(1)))
            .filter(s -> k > 0 && s > k)
            .map(Object.class::cast)
            .toList();
    var pending =
        Pattern.compile(
                "<g class=\"(box)\" data-scope-id=\"(\\d+)\" data-task-id=\"(\\d+)\"([^>]*)>")
            .matcher(diagram)
            .results()
            .filter(
                r -> {
                  var end = Pattern.compile("data-end-step=\"(\\d+)\"").matcher(r.group(4));
                  return k > 0 && end.find() && Integer.parseInt(end.group(1)) > k;
                })
            .map(r -> (Object) ("box pending " + r.group(2) + ":" + r.group(3)))
            .toList();
    var current = k == 0 ? List.of() : List.<Object>of((long) k);
    var disabled = new ArrayList<String>();
    if (k == 1) disabled.add("Back");
    if (k == steps) disabled.add("Next");
    if (k == 0) disabled.add("Show all");
    assertThat(player)
        .as("run %d at step %d", n, k)
        .containsEntry("status", k == 0 ? "All " + steps + " steps" : "Step " + k + " of " + steps)
        .containsEntry("disabled", String.join(",", disabled))
        .containsEntry("later", later)
        .containsEntry("gone", later)
        .containsEntry("pending", pending)
        .containsEntry("saysNotEnded", pending)
        .containsEntry("diagramPins", current)
        .containsEntry("clockPins", current)
        .containsEntry("marks", k == 0 ? 0L : 2L)
        .containsEntry("items", current)
        .containsEntry("anyItem", k == 0 ? 0L : 1L)
        .containsEntry("clockHides", 0L);
  }

  @Test
  void theButtonsStepThroughTheRun() {
    assertThat(seen).containsEntry("playerHidden", false);
    assertStep(at("steps", "start"), FIRST, 0, 9);
    for (int k = 1; k <= 10; k++) {
      assertStep(at("steps", "next " + k), FIRST, Math.min(k, 9), 9);
    }
    assertThat(at("steps")).containsEntry("focus", "button Next");
    assertStep(at("steps", "back from the end"), FIRST, 8, 9);
    assertStep(at("steps", "show all"), FIRST, 0, 9);
    assertStep(at("steps", "back from all"), FIRST, 9, 9);
    assertStep(at("steps", "back from 1"), FIRST, 1, 9);
  }

  /** The model has what the rule is about: at step 1 some are pending and one never started. */
  @Test
  void aTaskThatNeverStartedOrHasNoEndIsNotPending() {
    assertThat(diagram(FIRST)).contains("data-end-step=\"0\"");
    assertThat(TestJson.list(at("steps", "next 1").get("pending"))).hasSize(6);
    assertStep(at("steps", "no end"), 3, 1, 1);
    assertThat(diagram(3)).contains("no end recorded");
  }

  @Test
  void aStepOrANumberSelectsTheStep() {
    assertStep(at("steps", "item 3"), FIRST, 3, 9);
    assertStep(at("steps", "diagram pin 5"), FIRST, 5, 9);
    assertStep(at("steps", "clock pin 6"), FIRST, 6, 9);
    var strokes = TestJson.list(seen.get("pinStrokes")).stream().map(Long.class::cast).toList();
    assertThat(strokes.get(1)).as("diagram").isGreaterThan(strokes.get(0));
    assertThat(strokes.get(3)).as("clock").isGreaterThan(strokes.get(2));
  }

  @Test
  void eachRunKeepsItsOwnPlace() {
    assertThat(at("steps", "another run")).containsEntry("status", "All 3 steps");
    assertStep(at("steps", "after going away"), FIRST, 6, 9);
  }

  @Test
  void aRunWithoutADiagramStillMarksTheStep() {
    assertThat(at("noDiagram")).containsEntry("openBefore", false).containsEntry("openAt7", false);
    assertThat(at("noDiagram", "player"))
        .containsEntry("status", "none")
        .containsEntry("clockPins", List.of(7L))
        .containsEntry("items", List.of(7L));
    assertThat(at("noDiagram")).containsEntry("openAt105", true);
    assertThat(at("noDiagram", "at105"))
        .containsEntry("clockPins", List.of(105L))
        .containsEntry("items", List.of(105L));
  }

  @Test
  void theCurrentNumberIsBroughtIntoItsBox() {
    assertThat(at("sideways"))
        .containsEntry("before", 0L)
        .containsEntry("moved", true)
        .containsEntry("last", 0L)
        .containsEntry("first", 0L)
        .containsEntry("top", 0L);
  }

  @Test
  void whatCanBeFocusedShowsIt() {
    assertThat(TestJson.list(seen.get("unseenFocus"))).isEmpty();
  }

  // ── from a box or a row to its numbers ─────────────────────────────────────

  private static void assertMarked(String how, String ids, String from, int detail) {
    var seen = at("tasks", how);
    assertThat(seen)
        .as(how)
        .containsEntry("marked", "marked " + ids)
        .containsEntry("focus", "marked " + ids)
        .containsEntry("inView", true)
        .containsEntry("open", "run-" + FIRST)
        .containsEntry("heard", from + " " + ids + ",0," + detail + ",false")
        .containsEntry("back", from + " " + ids)
        .containsEntry("backTo", true);
  }

  @Test
  void aClickOnATaskOpensItsNumbers() {
    assertMarked("box", "3:2", "box", 1);
    assertMarked("row", "2:3", "row task", 1);
  }

  @Test
  void enterAndSpaceAreAClick() {
    assertMarked("enter", "3:2", "box", 0);
    assertMarked("space", "2:3", "row task", 0);
    assertMarked("spaceOnBox", "3:2", "box", 0);
    assertThat(at("tasks", "space"))
        .as("the page does not scroll")
        .containsEntry("prevented", true);
    assertMarked("closedClock", "2:3", "row task", 0);
  }

  @Test
  void noOtherKeyIsHandled() {
    assertThat(at("keys")).hasSize(10);
    assertThat(seen).as("Escape away from the marked row").containsEntry("escapeElsewhere", "Next");
    assertThat(new LinkedHashSet<>(at("keys").values())).containsExactly(false);
    assertThat(at("tasks", "otherKeys")).containsEntry("marked", "").containsEntry("heard", "");
  }

  @Test
  void aScopeAndAFoldedBoxDoNothing() {
    assertThat(at("tasks", "nothing")).containsEntry("marked", "").containsEntry("open", "");
    assertThat(at("folded")).containsEntry("marked", 0L).containsEntry("open", 0L);
  }

  @Test
  void aClickThatEndsASelectionIsLeftAlone() {
    assertThat(at("selection")).containsEntry("selected", true);
    assertThat(at("selection", "after")).containsEntry("marked", "").containsEntry("open", "");
    assertThat(at("selection", "player")).containsEntry("status", "All 9 steps");
    assertThat(at("selection", "enter")).containsEntry("marked", "marked 3:2");
    assertThat(at("selection", "next")).containsEntry("status", "Step 1 of 9");
    assertThat(at("selection", "step")).containsEntry("status", "Step 4 of 9");
  }

  @Test
  void steppingAndClickingKeepTheAddress() {
    assertThat(seen).containsEntry("addressKept", true).containsEntry("wrapped", 0L);
  }

  @Test
  void theTraceIsExported() {
    assertThat(seen).containsEntry("exportHidden", false);
    assertThat(at("exported"))
        .containsEntry("file", "scope-tracer-trace.json")
        .containsEntry("type", "application/json")
        .containsEntry("same", true);
  }

  // ── the drawings' stylesheet ────────────────────────────────────────────────

  /**
   * What {@link DrawingCss} takes the rules to say, a browser does: one that drops a rule, as for a
   * length with no unit, or lets another win would show here (#422).
   */
  @Test
  void theDrawingsHaveTheirSizesAnchorsAndCorners() {
    var expected = new TreeMap<String, Object>();
    for (var look : List.of("screen", "print")) {
      for (var text : List.of("name", "label")) {
        expected.put(look + " cause " + text, "13px " + (text.equals("name") ? "start" : "middle"));
      }
      expected.put(look + " cause about", "11.5px start");
      expected.put(look + " cause state", "11.5px middle");
      expected.put(look + " cause not-ended", "11.5px middle");
      expected.put(look + " cause digits", "11.5px middle");
      expected.put(look + " cause word", "11.5px start");
      expected.put(look + " cause word end", "11.5px end");
      expected.put(look + " cause scope rect", "5px");
      expected.put(look + " cause box rect", "5px");
      expected.put(look + " clock label", "12px start");
      expected.put(look + " clock note", "12px start");
      expected.put(look + " clock tick-label", "11px middle");
      expected.put(look + " clock digits", "11px middle");
      expected.put(look + " clock bar rect", "2px");
      expected.put(look + " clock pin rect", "9px");
      expected.put(look + " clock hatch rect", "auto");
      expected.put(look + " clock hit rect", "auto");
    }
    assertThat(new TreeMap<>(at("drawings"))).isEqualTo(expected);
    assertThat(at("drawn"))
        .containsEntry("folded", 1L)
        .containsEntry("barColours", 5L)
        .containsEntry("outlinedBars", 2L);
  }

  // ── layout and printing ────────────────────────────────────────────────────

  /** A row of four boxes: whole in a window of 1200 px, but not with the steps next to it. */
  @Test
  void theStepsAreBesideTheDiagramOrBelowIt() {
    assertBelow(at("at1200"), 1200);
    assertThat(at("at1200")).containsEntry("wholeDiagram", true);
    assertBeside(at("at1440"), 1440);
    assertBelow(at("at400"), 400);
    assertThat(at("at400")).containsEntry("wideTable", true).containsEntry("wholeDiagram", false);
    assertThat((Long) at("at400").get("scrollingTables")).isPositive();
    assertThat(at("strip400")).containsEntry("fits", true);
  }

  @Test
  void theStepsAreBesideANarrowDiagram() {
    assertBeside(at("narrow1200"), 1200);
    assertBeside(at("narrow900"), 900);
    assertBelow(at("narrow899"), 899);
  }

  @Test
  void theStepsAreBelowADiagramThatNeverFitsBesideThem() {
    assertBelow(at("never1200"), 1200);
    assertThat(at("never1200")).containsEntry("wholeDiagram", false);
    assertBelow(at("never2400"), 2400);
  }

  /** One pixel decides: the steps move below as soon as the diagram would be cut. */
  @Test
  void theDiagramIsNeverCutToMakeRoomForTheSteps() {
    var widths = at("turn");
    assertThat((Long) widths.get("beside")).isBetween(1201L, 1440L);
    assertThat(widths).containsEntry("cutBeside", 0L).containsEntry("backAndForth", 0L);
  }

  private static void assertBeside(Map<String, Object> layout, int width) {
    assertThat(layout)
        .containsEntry("width", (long) width)
        .containsEntry("fits", true)
        .containsEntry("wholeDiagram", true)
        .containsEntry("stepsRight", true)
        .containsEntry("stepsBelow", false)
        .containsEntry("staysInView", true);
  }

  private static void assertBelow(Map<String, Object> layout, int width) {
    assertThat(layout)
        .containsEntry("width", (long) width)
        .containsEntry("fits", true)
        .containsEntry("stepsRight", false)
        .containsEntry("stepsBelow", true)
        .containsEntry("staysInView", false);
    if (width >= 900) assertThat(layout).containsEntry("stepsFullWidth", true);
  }

  @Test
  void everyRunIsPrintedWithAllItsSteps() {
    assertThat(at("print"))
        .containsEntry("stepShowsOnScreen", true)
        .containsEntry("different", List.of())
        .containsEntry("shown", 5L)
        .containsEntry("unwanted", 0L)
        .containsEntry("exactOpen", 0L);
  }
}
