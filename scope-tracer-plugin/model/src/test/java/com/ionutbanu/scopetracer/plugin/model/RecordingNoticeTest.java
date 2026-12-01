package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The "Tasks" view's notice for a recording that lacks events (#68). */
class RecordingNoticeTest {

  @Test
  void agentRecordingWithAScopeOpenAtExitHadNotFinished() throws IOException {
    assertThat(RecordingNotice.text(golden("v0.6.0-contract")))
        .isEqualTo(
            "Some scopes had not finished when the recording ended (scopes with no close event:"
                + " 1; tasks in them with no completion event: 1).");
  }

  @Test
  void completeRecordingHasNoNotice() throws IOException {
    assertThat(RecordingNotice.text(golden("v0.1.0-nested-failed-cancelled"))).isNull();
  }

  @Test
  void modelWithoutMissingCountsHasNoNotice() {
    assertThat(RecordingNotice.text(new PluginTraceModel(List.of(), null))).isNull();
  }

  @Test
  void everyCountNonZeroGivesBothSentencesMissingFirst() {
    var model = new PluginTraceModel(List.of(), new PluginMissingEvents(2, 3, 1, 4, 5, 6));

    assertThat(RecordingNotice.text(model))
        .isEqualTo(
            "Events are missing from this recording (tasks with no completion event although"
                + " their scope closed: 1; completion events with no TaskForked event: 4; scopes"
                + " with no ScopeOpened event: 5, holding 6 events). Some scopes had not finished"
                + " when the recording ended (scopes with no close event: 2; tasks in them with no"
                + " completion event: 3).");
  }

  @Test
  void onlyCompletionsWithoutForkGivesTheMissingSentenceWithThatItem() {
    var model = new PluginTraceModel(List.of(), new PluginMissingEvents(0, 0, 0, 1, 0, 0));

    assertThat(RecordingNotice.text(model))
        .isEqualTo(
            "Events are missing from this recording (completion events with no TaskForked event:"
                + " 1).");
  }

  private static PluginTraceModel golden(String name) throws IOException {
    String dir = System.getProperty(AnalyzerJsonContractTest.GOLDEN_DIR_PROPERTY);
    assertThat(dir).as("system property set by model/build.gradle.kts").isNotNull();
    return TraceModelJsonParser.parse(
        Files.readString(Path.of(dir, name + ".json"), StandardCharsets.UTF_8));
  }
}
