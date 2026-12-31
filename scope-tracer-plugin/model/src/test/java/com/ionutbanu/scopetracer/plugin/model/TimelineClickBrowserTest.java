package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What {@link TaskClick#script} does in a browser (#235), not only what its text says: the script
 * is installed into reports from the committed gallery (the analyzer's own output, checked up to
 * date by CI) in headless Chrome, a stub {@code window.cefQuery} stands in for the IDE, and {@code
 * timeline-click/harness.js} dispatches click events at real boxes, bars, rows, links, stack traces
 * and so on and records what the stub received. The report's own script runs as well.
 *
 * <p>Needs Chrome: {@code $CHROME}, or {@code google-chrome}, {@code chromium} and the like on the
 * {@code PATH} (preinstalled on GitHub's {@code ubuntu-latest}). Without one the test is skipped on
 * a developer's machine, and fails when the {@code CI} environment variable is set, so the CI job
 * cannot pass without having run it.
 */
class TimelineClickBrowserTest {

  private static final String GALLERY_PROPERTY = "scopetracer.gallery";
  private static final Gson GSON = new Gson();
  private static final Pattern PAIR = Pattern.compile("\\d+:\\d+");

  @TempDir Path tmp;

  /** The stub the page calls where the IDE's {@code JBCefJSQuery.inject("msg")} would. */
  private static final String BRIDGE =
      "window.cefQuery({request: msg, persistent: false,"
          + " onSuccess: function() {}, onFailure: function() {}});";

  @ParameterizedTest(name = "nested.html, script injected {0} time(s)")
  @ValueSource(ints = {1, 2})
  void aBarARowAndANestedBarSendTheirIds(int injections) throws Exception {
    var result = run("nested.html", injections);

    assertSendsOwnIds(result, "bar");
    assertSendsOwnIds(result, "box");
    assertSendsOwnIds(result, "rowCell");
    assertSendsOwnIds(result, "rowItself");
    assertThat(result.has("nestedBar")).as("nested.html has a bar in a nested scope").isTrue();
    assertSendsOwnIds(result, "nestedBar");
  }

  @ParameterizedTest(name = "nested.html, script injected {0} time(s)")
  @ValueSource(ints = {1, 2})
  void enterOnAFocusedBoxSendsItsIdsOnce(int injections) throws Exception {
    var result = run("nested.html", injections);

    assertThat(result.getAsJsonObject("enterOnBox").get("focused").getAsBoolean()).isTrue();
    assertSendsOwnIds(result, "enterOnBox");
  }

  /** The only committed report with more than one run, so the only one with a strip of runs. */
  @ParameterizedTest(name = "the example report, script injected {0} time(s)")
  @ValueSource(ints = {1, 2})
  void nothingIsSentForALinkOfTheRunStrip(int injections) throws Exception {
    var result = run("../../example/order-processing-report.html", injections);

    assertThat(result.getAsJsonObject("excluded").has("runStrip")).isTrue();
    assertNothingSent(result, "excluded");
    assertNothingSent(result, "unmarked");
    assertSendsOwnIds(result, "bar");
  }

  @ParameterizedTest(name = "nested.html, script injected {0} time(s)")
  @ValueSource(ints = {1, 2})
  void nothingIsSentForAnExcludedElement(int injections) throws Exception {
    var result = run("nested.html", injections);

    assertNothingSent(result, "excluded");
    assertNothingSent(result, "unmarked");
  }

  @ParameterizedTest(name = "nested.html, script injected {0} time(s)")
  @ValueSource(ints = {1, 2})
  void aClickThatEndsATextSelectionIsLeftToThePage(int injections) throws Exception {
    var result = run("nested.html", injections);

    assertThat(result.getAsJsonObject("selectedText").get("selected").getAsBoolean())
        .as("the selection the harness made")
        .isTrue();
    assertThat(sent(result.getAsJsonObject("selectedText"))).isEmpty();
    // the same click once the selection is gone is sent, so the guard is what held it back
    assertSendsOwnIds(result, "afterSelection");
  }

  @ParameterizedTest(name = "nested.html, script injected {0} time(s)")
  @ValueSource(ints = {1, 2})
  void aDoubleClickSendsOneMessage(int injections) throws Exception {
    var result = run("nested.html", injections);

    // injected twice, a single click still sends one message (assertSendsOwnIds checks the size)
    assertSendsOwnIds(result, "bar");
    assertSendsOwnIds(result, "doubleClick");
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"fail-fast.html"})
  void aFailedTasksStackTraceInsideItsRowSendsNothing(String report) throws Exception {
    var result = run(report, 1);

    assertThat(result.get("stackTraceIsInATaskRow").getAsBoolean())
        .as("the stack trace is inside a task row, so only the script's guard keeps it quiet")
        .isTrue();
    var excluded = result.getAsJsonObject("excluded");
    assertThat(sent(excluded, "stackTraceSummary")).isEmpty();
    assertThat(sent(excluded, "stackTraceBody")).isEmpty();
    assertSendsOwnIds(result, "rowCell");
  }

  /** A report of many runs opens on an overview; its address opens one run. */
  @ParameterizedTest(name = "many-runs.html, script injected {0} time(s)")
  @ValueSource(ints = {1, 2})
  void anOpenedRunOfAnOverviewSendsItsIdsAndTheOverviewNothing(int injections) throws Exception {
    var result = run("many-runs.html", "#run-20", injections);

    assertThat(result.get("opened").getAsString()).isEqualTo("run-20");
    assertSendsOwnIds(result, "bar");
    assertSendsOwnIds(result, "box");
    assertSendsOwnIds(result, "rowCell");
    assertThat(result.getAsJsonObject("enterOnBox").get("focused").getAsBoolean()).isTrue();
    assertSendsOwnIds(result, "enterOnBox");
    assertNothingSent(result, "excluded");
    assertNothingSent(result, "unmarked");
    assertNothingSent(result, "overview");
  }

  private static void assertSendsOwnIds(JsonObject result, String key) {
    var scenario = result.getAsJsonObject(key);
    var expected = scenario.get("expected").getAsString();
    assertThat(expected).as(key + ": the element's ids").matches(PAIR);
    assertThat(sent(scenario)).as(key).containsExactly(expected);
  }

  private static void assertNothingSent(JsonObject result, String group) {
    var scenarios = result.getAsJsonObject(group);
    assertThat(scenarios.keySet()).as(group + " scenarios ran").isNotEmpty();
    for (var key : scenarios.keySet()) {
      assertThat(sent(scenarios, key)).as(group + "." + key).isEmpty();
    }
  }

  private static List<String> sent(JsonObject scenario) {
    return sent(scenario, "sent");
  }

  private static List<String> sent(JsonObject scenarios, String key) {
    return GSON.fromJson(scenarios.get(key), com.google.gson.JsonArray.class).asList().stream()
        .map(e -> e.getAsString())
        .toList();
  }

  private JsonObject run(String report, int injections) throws IOException, InterruptedException {
    return run(report, "", injections);
  }

  /**
   * Loads the report, a path from the gallery's directory, at the fragment, with the script
   * installed {@code injections} times and the harness.
   */
  private JsonObject run(String report, String fragment, int injections)
      throws IOException, InterruptedException {
    var chrome = chrome();
    // A report's own Content-Security-Policy (#277) would also block the script this test injects;
    // the IDE runs TaskClick.script through executeJavaScript, which a page policy does not
    // restrict the same way, so the policy is stripped here and only the click logic is tested.
    var html =
        Files.readString(galleryDir().resolve(report))
            .replaceAll("<meta http-equiv=\"Content-Security-Policy\"[^>]*>", "");
    var script = new StringBuilder("window.__sent = [];\n");
    script.append("window.cefQuery = function(q) { window.__sent.push(q.request); };\n");
    for (int i = 0; i < injections; i++) {
      script.append(TaskClick.script(BRIDGE)).append('\n');
    }
    script.append(resource("timeline-click/harness.js"));
    int end = html.lastIndexOf("</body>");
    assertThat(end).as(report + " has a body to inject into").isPositive();
    var name = Path.of(report).getFileName();
    var page = tmp.resolve("page-" + name);
    Files.writeString(
        page, html.substring(0, end) + "<script>\n" + script + "</script>\n" + html.substring(end));

    var dom = tmp.resolve("dom-" + injections + "-" + name);
    var profile = Files.createTempDirectory(tmp, "chrome-profile");
    var process =
        new ProcessBuilder(
                chrome,
                "--headless",
                "--disable-gpu",
                "--no-sandbox",
                "--user-data-dir=" + profile,
                "--virtual-time-budget=3000",
                "--dump-dom",
                page.toUri() + fragment)
            .redirectOutput(dom.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    if (!process.waitFor(60, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new AssertionError("Chrome did not finish in 60 s on " + report);
    }
    var dumped = Files.readString(dom);
    var matcher =
        Pattern.compile("(?s)<pre id=\"timeline-click-result\">(.*?)</pre>").matcher(dumped);
    assertThat(matcher.find())
        .as("Chrome (%s, exit %d) dumped no result for %s", chrome, process.exitValue(), report)
        .isTrue();
    var result = GSON.fromJson(unescape(matcher.group(1)), JsonObject.class);
    assertThat(result.has("error")).as("harness error: " + result.get("error")).isFalse();
    assertThat(result.get("ownScriptRan").getAsBoolean()).as("the report's own script").isTrue();
    return result;
  }

  /** {@code --dump-dom} serialises the text node as HTML. */
  private static String unescape(String text) {
    return text.replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&amp;", "&");
  }

  private static String resource(String name) throws IOException {
    try (InputStream in =
        TimelineClickBrowserTest.class.getClassLoader().getResourceAsStream(name)) {
      assertThat(in).as(name).isNotNull();
      return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
  }

  private static Path galleryDir() {
    var dir = System.getProperty(GALLERY_PROPERTY);
    assertThat(dir)
        .as("system property " + GALLERY_PROPERTY + " (set by model/build.gradle.kts)")
        .isNotNull();
    return Paths.get(dir);
  }

  /** The Chrome binary, or a skip without one (a failure on CI). */
  private static String chrome() {
    var found = findChrome();
    if (found == null) {
      var onCi = System.getenv("CI") != null;
      assertThat(onCi)
          .as("no Chrome found ($CHROME, google-chrome, chromium) and CI is set: the test must run")
          .isFalse();
      assumeTrue(false, "no Chrome found; set CHROME to run the Timeline click tests");
    }
    return found;
  }

  private static String findChrome() {
    var fromEnv = System.getenv("CHROME");
    if (fromEnv != null && !fromEnv.isBlank()) {
      return fromEnv;
    }
    var names = List.of("google-chrome", "google-chrome-stable", "chromium", "chromium-browser");
    var path = System.getenv("PATH");
    if (path == null) {
      return null;
    }
    for (var name : names) {
      for (var dir : path.split(java.io.File.pathSeparator)) {
        var candidate = Paths.get(dir, name);
        if (Files.isExecutable(candidate)) {
          return candidate.toString();
        }
      }
    }
    return null;
  }
}
