package com.ionutbanu.scopetracer.analyzer;

import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.JoinFact;
import com.ionutbanu.scopetracer.core.events.ScopeClosedEvent;
import com.ionutbanu.scopetracer.core.events.ScopeOpenedEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The three {@code join()} fields of {@code ScopeClosed} (#399) as {@link JfrParser} reads them:
 * each behind {@code hasField}, and a {@code joinOutcome} that is absent, {@code null}, blank or
 * unknown as not recorded.
 */
class JfrParserJoinTest {

  private static final String EXECUTION_EXCEPTION = "java.util.concurrent.ExecutionException";

  @TempDir Path tempDir;

  @Test
  void aRecordedJoinIsTheScopesFact() throws Exception {
    assertThat(joinOf(() -> closed("threw", EXECUTION_EXCEPTION, true)))
        .isEqualTo(new JoinFact("threw", EXECUTION_EXCEPTION, true));
    for (var outcome : List.of("returned", "interrupted", "not-called")) {
      assertThat(joinOf(() -> closed(outcome, null, false)))
          .isEqualTo(new JoinFact(outcome, null, false));
    }
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " \t", "later", "RETURNED", "returned "})
  void anOutcomeThatIsNotKnownIsNotRecorded(String outcome) throws Exception {
    assertThat(joinOf(() -> closed(outcome, EXECUTION_EXCEPTION, true))).isNull();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " "})
  void aTypeThatNamesNothingIsNone(String type) throws Exception {
    assertThat(joinOf(() -> closed("threw", type, false)))
        .isEqualTo(new JoinFact("threw", null, false));
  }

  @Test
  void eachFieldIsReadOnlyWhereItExists() throws Exception {
    assertThat(
            joinOf(
                () -> {
                  var event = new OutcomeOnly();
                  event.scopeId = 1;
                  event.scopeName = "s";
                  event.joinOutcome = "threw";
                  event.commit();
                }))
        .isEqualTo(new JoinFact("threw", null, false));
    assertThat(
            joinOf(
                () -> {
                  var event = new NoJoinFields();
                  event.scopeId = 1;
                  event.scopeName = "s";
                  event.commit();
                }))
        .isNull();
  }

  @Test
  void aScopeWithNoCloseHasNoFactAndIsUnfinished() throws Exception {
    var model = JfrParser.parse(record(() -> {}));
    var run = Run.of(model).get(0);

    assertThat(run.root().join()).isNull();
    assertThat(RunVerdict.of(run, run.root())).isEqualTo(RunVerdict.UNFINISHED);
  }

  /** Every recording made before the fields existed parses, and none of its scopes has a fact. */
  @Test
  void theCheckedInRecordingsFromBeforeTheFieldsHaveNoFact() throws Exception {
    var dir = Path.of(JfrParserJoinTest.class.getResource("/recordings").toURI());
    try (var files = Files.list(dir)) {
      var old =
          files
              .filter(f -> f.toString().endsWith(".jfr"))
              .filter(f -> !f.endsWith("v0.8.0-join-outcome.jfr"))
              .toList();
      assertThat(old).hasSizeGreaterThanOrEqualTo(8);
      for (var file : old) {
        assertThat(JfrParser.parse(file).scopes())
            .as("%s", file)
            .isNotEmpty()
            .allSatisfy(s -> assertThat(s.join()).isNull());
      }
    }
  }

  // ── recordings made by hand ────────────────────────────────────────────────

  private JoinFact joinOf(Runnable close) throws Exception {
    var scopes = JfrParser.parse(record(close)).scopes();
    assertThat(scopes).hasSize(1);
    return scopes.get(0).join();
  }

  private Path record(Runnable close) throws Exception {
    return TestRecordings.record(
        tempDir.resolve("join-" + System.nanoTime() + ".jfr"),
        (r, f) -> {
          var opened = new ScopeOpenedEvent();
          opened.scopeId = 1;
          opened.scopeName = "s";
          opened.threadName = "main";
          opened.commit();
          close.run();
        });
  }

  private static void closed(String outcome, String type, boolean timedOut) {
    var event = new ScopeClosedEvent();
    event.scopeId = 1;
    event.scopeName = "s";
    event.joinOutcome = outcome;
    event.joinExceptionType = type;
    event.joinTimedOut = timedOut;
    event.commit();
  }

  /** {@code ScopeClosed} as written before #399. */
  @Name("com.ionutbanu.scopetracer.ScopeClosed")
  @Label("Scope Closed")
  @Category("Scope Tracer")
  static final class NoJoinFields extends Event {
    long scopeId;
    String scopeName;
    long taskId;
    String threadName;
  }

  /** {@code ScopeClosed} with one of the three fields. */
  @Name("com.ionutbanu.scopetracer.ScopeClosed")
  @Label("Scope Closed")
  @Category("Scope Tracer")
  static final class OutcomeOnly extends Event {
    long scopeId;
    String scopeName;
    long taskId;
    String threadName;
    String joinOutcome;
  }
}
