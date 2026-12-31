package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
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
 * <p>Needs Chrome, see {@link ReportInChrome}.
 */
class TimelineClickBrowserTest {

  private static final Gson GSON = new Gson();
  private static final Pattern PAIR = Pattern.compile("\\d+:\\d+");

  @TempDir Path tmp;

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
    var script = new StringBuilder();
    for (int i = 0; i < injections; i++) {
      script.append(TaskClick.script(ReportInChrome.BRIDGE)).append('\n');
    }
    script.append(ReportInChrome.resource("timeline-click/harness.js"));
    var result =
        ReportInChrome.run(
            ReportInChrome.galleryDir().resolve(report), fragment, script.toString(), tmp);
    assertThat(result.get("ownScriptRan").getAsBoolean()).as("the report's own script").isTrue();
    return result;
  }
}
