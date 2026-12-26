package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The model's {@code recordingEnd} (#251): the latest start time of any event in the file, of any
 * type, read while the model is built.
 */
class JfrParserRecordingEndTest {

  @TempDir Path tempDir;

  /** An event of another type, which the parser otherwise skips. */
  @Name("test.recordingend.Marker")
  static class Marker extends Event {}

  private static Instant latestStart(Path jfr) throws Exception {
    Instant latest = null;
    try (var file = new RecordingFile(jfr)) {
      while (file.hasMoreEvents()) {
        var start = file.readEvent().getStartTime();
        if (latest == null || start.isAfter(latest)) latest = start;
      }
    }
    return latest;
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "recordings/v0.1.0-nested-failed-cancelled.jfr",
        "recordings/v0.2.0-nested-and-failed.jfr",
        "recordings/v0.6.0-contract.jfr",
        "recordings/v0.7.0-cancelled.jfr"
      })
  void everyFixtureEndsAtItsLatestEvent(String resource) throws Exception {
    var jfr = TestRecordings.resource(resource);

    var end = JfrParser.parse(jfr).recordingEnd();

    assertThat(end).isNotNull().isEqualTo(latestStart(jfr));
    var lastScopeEvent =
        JfrParser.parse(jfr).scopes().stream()
            .flatMap(
                s ->
                    Stream.concat(
                        Stream.of(s.openTime(), s.closeTime(), s.cancelTime()),
                        s.tasks().stream()
                            .flatMap(t -> Stream.of(t.forkTime(), t.completionTime()))))
            .filter(Objects::nonNull)
            .max(Instant::compareTo)
            .orElseThrow();
    assertThat(end).isAfterOrEqualTo(lastScopeEvent);
  }

  @Test
  void anEventOfAnotherTypeAfterTheLastScopeEventIsTheEnd() throws Exception {
    var both = tempDir.resolve("both.jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.enable(Marker.class);
      recording.start();
      var scope = new ScopeOpenedEvent();
      scope.scopeId = 1;
      scope.scopeName = "s";
      scope.threadName = Thread.currentThread().getName();
      scope.commit();
      new Marker().commit();
      recording.stop();
      recording.dump(both);
    }

    var model = JfrParser.parse(both);

    assertThat(model.scopes()).hasSize(1);
    assertThat(model.recordingEnd()).isEqualTo(latestStart(both));
    assertThat(model.recordingEnd()).isAfter(model.scopes().get(0).openTime());
  }

  @Test
  void aRecordingWithNoScopeTracerEventsStillHasAnEnd() throws Exception {
    var jfr = TestRecordings.empty(tempDir.resolve("empty.jfr"));

    var model = JfrParser.parse(jfr);

    assertThat(model.scopes()).isEmpty();
    assertThat(model.recordingEnd()).isEqualTo(latestStart(jfr));
  }

  @Test
  void aModelNotReadFromAFileHasNoEnd() {
    assertThat(new TraceModel(List.of()).recordingEnd()).isNull();
    assertThat(new TraceModel(List.of(), TraceModel.LeftOut.NONE).recordingEnd()).isNull();
  }

  @Test
  void aStuckCancelledScopeIsShownAsAtLeastUntilTheEnd() throws Exception {
    var jfr = TestRecordings.stuckAfterCancel(tempDir.resolve("stuck.jfr"));

    var model = JfrParser.parse(jfr);
    var scope = model.scopes().get(0);

    assertThat(scope.closeTime()).isNull();
    assertThat(scope.cancelTime()).isNotNull();
    assertThat(model.recordingEnd()).isAfterOrEqualTo(scope.cancelTime());
    var html = ClassicReport.render(model, Duration.ofNanos(1));
    assertThat(html).contains("still running at least +").contains("class=\"slow-cancel\"");
  }
}
