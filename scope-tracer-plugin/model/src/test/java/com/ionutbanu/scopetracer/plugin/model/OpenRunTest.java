package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** "Show Run in Timeline" (#445): its script, its message, and when it is run. */
class OpenRunTest {

  @Test
  void theScriptHoldsTheNumbersAndTheFixedMessageOnly() {
    var script = OpenRun.script(List.of(12, 3), "bridge(msg);");

    assertThat(script).contains("[12, 3]").contains("bridge(msg);");
    assertThat(script).contains("'" + OpenRun.NONE_HELD + "'");
    assertThat(OpenRun.script(List.of(12, 3), "bridge(msg);")).isEqualTo(script);
  }

  @Test
  void theMessageIsNoTaskClick() {
    assertThat(OpenRun.NONE_HELD).isNotBlank();
    assertThat(TaskClick.parse(OpenRun.NONE_HELD)).isEmpty();
  }

  @Test
  void theNotificationIsAFixedText() {
    assertThat(OpenRun.NONE_HELD_TEXT)
        .isEqualTo(
            "The report leaves out every run of this row. The notice at the top of the Timeline"
                + " says why.");
  }

  @Test
  void aRequestOnALoadedPageIsCarriedOutAtOnce() {
    var run = new OpenRun();
    assertThat(run.reportShown()).isFalse();
    run.pageLoading();
    assertThat(run.reportShown()).isTrue();
    assertThat(run.pageLoaded()).isEmpty();

    assertThat(run.ask(List.of(4))).contains(List.of(4));
    assertThat(run.pageLoaded()).as("not again").isEmpty();
  }

  @Test
  void ofTheRequestsMadeWhileLoadingTheLatestIsCarriedOutOnce() {
    var run = new OpenRun();
    run.pageLoading();

    assertThat(run.ask(List.of(4))).isEmpty();
    assertThat(run.ask(List.of(5, 6))).isEmpty();
    assertThat(run.pageLoaded()).contains(List.of(5, 6));
    assertThat(run.pageLoaded()).isEmpty();
  }

  @Test
  void aRequestIsDroppedWhenAnotherReportOrAMessageIsShown() {
    var run = new OpenRun();
    run.pageLoading();
    run.ask(List.of(4));
    run.pageLoading();
    assertThat(run.pageLoaded()).isEmpty();

    run.pageLoading();
    run.ask(List.of(4));
    run.noPage();
    assertThat(run.reportShown()).isFalse();
    assertThat(run.pageLoaded()).as("the old page's load ends late").isEmpty();
    assertThat(run.ask(List.of(4))).as("there is no page").isEmpty();
    run.pageLoading();
    assertThat(run.pageLoaded()).isEmpty();
  }
}
