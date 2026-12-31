package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.Gson;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What {@link OpenRun#script}, the very text the plugin runs, does to real reports in headless
 * Chrome (#445): an overview of 64 runs, and pages that show one run at a time, of 9 and of 1. See
 * {@link ReportInChrome} for the browser and {@code timeline-click/open-run.js} for the steps.
 */
class OpenRunBrowserTest {

  private static final Path OVERVIEW = ReportInChrome.galleryDir().resolve("many-runs.html");
  private static final Path NINE_RUNS = ReportInChrome.exampleReport();
  private static final Path ONE_RUN = ReportInChrome.galleryDir().resolve("nested.html");

  @TempDir Path tmp;

  /** What the page shows after a step. */
  record State(
      String hash,
      List<String> runs,
      boolean headlineInView,
      boolean overview,
      boolean barInView,
      int entries,
      List<String> sent) {}

  private record Result(List<State> states) {}

  @Test
  void aRunOpensFromTheOverviewAndTheLinkBackShowsTheOverview() throws Exception {
    var states = steps(OVERVIEW, Map.of("a", List.of(20)), "script:a", "click:.open-run a");

    assertThat(states.get(0).overview()).isTrue();
    assertThat(states.get(0).runs()).isEmpty();
    assertShows(states.get(1), "run-20");
    assertThat(states.get(1).barInView()).isTrue();
    assertThat(states.get(2).overview()).isTrue();
    assertThat(states.get(2).runs()).isEmpty();
  }

  @Test
  void anotherRunOpensFromAnOpenOne() throws Exception {
    var scripts = Map.of("a", List.of(20), "b", List.of(3));
    var states =
        steps(OVERVIEW, scripts, "script:a", "scrollAway", "script:b", "click:.open-run a");

    assertShows(states.get(3), "run-3");
    assertThat(states.get(3).barInView()).isTrue();
    assertThat(states.get(4).overview()).isTrue();
  }

  @Test
  void theSameRunAgainScrollsBackToItInAnOverview() throws Exception {
    var states = steps(OVERVIEW, Map.of("a", List.of(20)), "script:a", "scrollAway", "script:a");

    assertThat(states.get(2).barInView()).as("scrolled away").isFalse();
    assertShows(states.get(3), "run-20");
    assertThat(states.get(3).barInView()).isTrue();
    assertThat(states.get(3).entries()).isEqualTo(states.get(1).entries());
  }

  @Test
  void inAReportOfNineRunsTheRunReplacesTheOneShown() throws Exception {
    var scripts = Map.of("a", List.of(7), "b", List.of(2));
    var states = steps(NINE_RUNS, scripts, "script:a", "scrollAway", "script:a", "script:b");

    assertThat(states.get(0).runs()).containsExactly("run-3");
    assertShows(states.get(1), "run-7");
    assertThat(states.get(2).headlineInView()).as("scrolled away").isFalse();
    assertShows(states.get(3), "run-7");
    assertShows(states.get(4), "run-2");
  }

  @Test
  void theOnlyRunOfAReportScrollsIntoView() throws Exception {
    var states =
        steps(ONE_RUN, Map.of("a", List.of(1)), "scrollAway", "script:a", "scrollAway", "script:a");

    assertThat(states.get(1).headlineInView()).as("scrolled away").isFalse();
    assertShows(states.get(2), "run-1");
    assertThat(states.get(3).headlineInView()).as("scrolled away").isFalse();
    assertShows(states.get(4), "run-1");
  }

  @Test
  void theFirstRunThatThePageHoldsOpens() throws Exception {
    var states = steps(OVERVIEW, Map.of("a", List.of(999, 20, 5, 6)), "remove:run-20", "script:a");

    assertShows(states.get(2), "run-5");
  }

  @Test
  void withNoneOfTheRunsHeldTheAddressStaysAndTheIdeIsTold() throws Exception {
    var scripts = Map.of("a", List.of(3), "b", List.of(20, 999));
    var states = steps(OVERVIEW, scripts, "remove:run-20", "script:b", "script:a", "script:b");

    assertThat(states.get(2).sent()).containsExactly(OpenRun.NONE_HELD);
    assertThat(states.get(2).hash()).isEmpty();
    assertThat(states.get(2).overview()).isTrue();
    assertShows(states.get(3), "run-3");
    // the open run stays open
    assertThat(states.get(4).sent()).containsExactly(OpenRun.NONE_HELD);
    assertThat(states.get(4).hash()).isEqualTo("#run-3");
    assertThat(states.get(4).runs()).containsExactly("run-3");
  }

  private static void assertShows(State state, String run) {
    assertThat(state.hash()).isEqualTo("#" + run);
    assertThat(state.runs()).containsExactly(run);
    assertThat(state.headlineInView()).as("the headline of " + run + " is in view").isTrue();
    assertThat(state.overview()).isFalse();
    assertThat(state.sent()).isEmpty();
  }

  /** What the page shows when loaded, and after each step. */
  private List<State> steps(Path report, Map<String, List<Integer>> scripts, String... steps)
      throws Exception {
    var functions = new ArrayList<String>();
    new TreeMap<>(scripts)
        .forEach(
            (name, runs) ->
                functions.add(
                    name + ": function() {\n" + OpenRun.script(runs, ReportInChrome.BRIDGE) + "}"));
    var added =
        "window.__scripts = {"
            + String.join(",\n", functions)
            + "};\nwindow.__steps = "
            + new Gson().toJson(steps)
            + ";\n"
            + ReportInChrome.resource("timeline-click/open-run.js");
    var states =
        new Gson().fromJson(ReportInChrome.run(report, "", added, tmp), Result.class).states();
    assertThat(states).hasSize(steps.length + 1);
    return states;
  }
}
