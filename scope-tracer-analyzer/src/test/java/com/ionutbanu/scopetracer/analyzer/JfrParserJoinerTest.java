package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import com.ionutbanu.scopetracer.core.events.TaskForkedEvent;
import com.ionutbanu.scopetracer.core.events.TaskSucceededEvent;
import java.nio.file.Path;
import java.util.stream.Collectors;
import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code ScopeOpened.joiner} (#156) as {@link JfrParser} reads it: behind {@code hasField}, with an
 * absent field, a {@code null}, an empty and a blank string all giving {@link ScopeRecord#joiner()}
 * {@code null}. The events are committed by hand under a real {@link Recording}; a recording made
 * before the field existed is imitated with {@link LegacyScopeOpened}, an event of the same JFR
 * name without the field, as an old {@code ScopeOpenedEvent} class wrote it.
 */
class JfrParserJoinerTest {

  @TempDir Path tempDir;

  @Test
  void aNamedJoinerIsTheScopesJoiner() throws Exception {
    var model =
        record(
            () -> {
              opened(1, "named", "Joiner.anySuccessfulOrThrow");
              closed(1, "named");
            });

    assertThat(model.scopes())
        .singleElement()
        .extracting(ScopeRecord::joiner)
        .isEqualTo("Joiner.anySuccessfulOrThrow");
  }

  @Test
  void aScopeOpenedWithoutTheFieldHasNoJoiner() throws Exception {
    var model =
        record(
            () -> {
              legacyOpened(1, "old");
              closed(1, "old");
            });

    assertThat(model.scopes()).singleElement().extracting(ScopeRecord::joiner).isNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "\t \n"})
  void anEmptyOrBlankJoinerIsNone(String joiner) throws Exception {
    var model =
        record(
            () -> {
              opened(1, "blank", joiner);
              closed(1, "blank");
            });

    assertThat(model.scopes()).singleElement().extracting(ScopeRecord::joiner).isNull();
  }

  @Test
  void aNullJoinerIsNone() throws Exception {
    var model =
        record(
            () -> {
              opened(1, "null", null);
              closed(1, "null");
            });

    assertThat(model.scopes()).singleElement().extracting(ScopeRecord::joiner).isNull();
  }

  /**
   * One recording with a named joiner, one {@code ScopeOpened} without the field and one with
   * {@code null}: one named and two unnamed scopes, nothing reported missing.
   */
  @Test
  void aRecordingMixingBothGivesOneNamedScopeAndNoWarning() throws Exception {
    var model =
        record(
            () -> {
              opened(1, "with", "com.acme.Checkout$FirstWins");
              legacyOpened(2, "without");
              opened(3, "null", null);
              closed(1, "with");
              closed(2, "without");
              closed(3, "null");
            });

    var joiners =
        model.scopes().stream()
            .collect(Collectors.toMap(ScopeRecord::name, s -> String.valueOf(s.joiner())));
    assertThat(joiners)
        .containsEntry("with", "com.acme.Checkout$FirstWins")
        .containsEntry("without", "null")
        .containsEntry("null", "null");
    assertThat(model.missingEvents().scopesWithoutOpen()).isZero();
    assertThat(JfrParser.incompleteScopes(model)).isZero();
  }

  /** Two scopes with one name keep their own joiners, told apart by {@code scopeId}. */
  @Test
  void twoScopesWithOneNameKeepTheirOwnJoiners() throws Exception {
    var model =
        record(
            () -> {
              opened(7, "twin", "Joiner.allSuccessfulOrThrow");
              opened(8, "twin", "com.acme.Twin$1");
              closed(8, "twin");
              closed(7, "twin");
            });

    assertThat(model.scopes())
        .extracting(s -> s.scopeId() + "=" + s.joiner())
        .containsExactlyInAnyOrder("7=Joiner.allSuccessfulOrThrow", "8=com.acme.Twin$1");
  }

  /**
   * A scope whose {@code ScopeOpened} was dropped is left out and counted as today; its joiner is
   * inferred from nothing.
   */
  @Test
  void aScopeWithoutItsOpenIsLeftOutAndCounted() throws Exception {
    var model =
        record(
            () -> {
              opened(1, "kept", "Joiner.awaitAllSuccessfulOrThrow");
              forked(2, "dropped", 1);
              succeeded(2, "dropped", 1);
              closed(2, "dropped");
              closed(1, "kept");
            });

    assertThat(model.scopes())
        .singleElement()
        .satisfies(
            s -> {
              assertThat(s.name()).isEqualTo("kept");
              assertThat(s.joiner()).isEqualTo("Joiner.awaitAllSuccessfulOrThrow");
            });
    assertThat(model.missingEvents().scopesWithoutOpen()).isEqualTo(1);
    assertThat(model.missingEvents().eventsWithoutOpen()).isEqualTo(3);
  }

  /** Every released recording, and both 0.7.0 fixtures before #156, parse with no joiner. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "v0.1.0-nested-failed-cancelled",
        "v0.2.0-nested-and-failed",
        "v0.6.0-contract",
        "v0.7.0-cancelled",
        "v0.7.0-repeated"
      })
  void recordingsBeforeTheFieldHaveNoJoiner(String fixture) throws Exception {
    var model = JfrParser.parse(resource("recordings/" + fixture + ".jfr"));

    assertThat(model.scopes())
        .isNotEmpty()
        .allSatisfy(s -> assertThat(s.joiner()).as("joiner of %s", s.name()).isNull());
    assertThat(ClassicReport.render(model)).doesNotContain("joiner:");
  }

  // --- harness ---

  private TraceModel record(Runnable body) throws Exception {
    var jfr = tempDir.resolve("joiner.jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      body.run();
      recording.stop();
      recording.dump(jfr);
    }
    return JfrParser.parse(jfr);
  }

  private static void opened(long scopeId, String name, String joiner) {
    var e = new ScopeOpenedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = 0;
    e.threadName = Thread.currentThread().getName();
    e.joiner = joiner;
    e.commit();
  }

  private static void legacyOpened(long scopeId, String name) {
    var e = new LegacyScopeOpened();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = 0;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void forked(long scopeId, String name, long taskId) {
    var e = new TaskForkedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.taskName = "t" + taskId;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void succeeded(long scopeId, String name, long taskId) {
    var e = new TaskSucceededEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = taskId;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  private static void closed(long scopeId, String name) {
    var e = new ScopeClosedEvent();
    e.scopeId = scopeId;
    e.scopeName = name;
    e.taskId = 0;
    e.threadName = Thread.currentThread().getName();
    e.commit();
  }

  /** {@code ScopeOpenedEvent} as it was before #156: the same JFR name, no {@code joiner}. */
  @Name("com.ionutbanu.scopetracer.ScopeOpened")
  @Label("Scope opened")
  @Category({"scope-tracer"})
  static final class LegacyScopeOpened extends Event {
    @Label("Scope ID")
    long scopeId;

    @Label("Scope name")
    String scopeName;

    @Label("Task ID")
    long taskId;

    @Label("Thread name")
    String threadName;
  }
}
