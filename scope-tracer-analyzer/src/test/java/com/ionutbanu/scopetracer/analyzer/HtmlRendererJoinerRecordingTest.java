package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportParts.clock;
import static com.ionutbanu.scopetracer.analyzer.ReportParts.exact;
import static com.ionutbanu.scopetracer.analyzer.ReportParts.traceData;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The joiner in reports of real recordings (#156): real {@code TracedScope}s under a real recording
 * (spec §4), parsed and rendered. Each scope's metadata line names its own joiner, whatever the
 * scope's outcome, and the joiner changes nothing else the report draws.
 */
class HtmlRendererJoinerRecordingTest {

  private static final String SEP = " &nbsp;|&nbsp; ";

  @TempDir Path tempDir;

  /**
   * A failure that cancels a blocked sibling, under the default joiner and under {@code
   * allSuccessfulOrThrow}, and a race under {@code anySuccessfulOrThrow}: the metadata lines now
   * tell the three apart, and the cancel marker, the after-cancel text and {@code cancelled ← #N}
   * are drawn as without the joiner.
   */
  @Test
  void scopesThatFailedAlikeNowDifferInTheirJoiner() throws Exception {
    var model =
        record(
            () -> {
              failAndCancel(TracedScope.open("fail-default"));
              failAndCancel(TracedScope.open("fail-all", Joiner.<String>allSuccessfulOrThrow()));
              var losersRunning = new CountDownLatch(1);
              try (var scope = TracedScope.open("race", Joiner.<String>anySuccessfulOrThrow())) {
                scope.fork(
                    "winner",
                    () -> {
                      losersRunning.await();
                      return "won";
                    });
                scope.fork("loser", () -> block(losersRunning));
                scope.join();
              }
            });
    String html = HtmlRenderer.render(model);
    var meta = metaLines(html);

    assertThat(meta.get("fail-default"))
        .contains("tasks: 2" + SEP + "joiner: Joiner.awaitAllSuccessfulOrThrow")
        .contains(SEP + "cancelled: +");
    assertThat(meta.get("fail-all"))
        .contains("tasks: 2" + SEP + "joiner: Joiner.allSuccessfulOrThrow")
        .contains(SEP + "cancelled: +");
    assertThat(meta.get("race"))
        .contains("tasks: 2" + SEP + "joiner: Joiner.anySuccessfulOrThrow")
        .contains(SEP + "cancelled: +");
    assertThat(meta.get("fail-default")).isNotEqualTo(meta.get("fail-all"));
    assertThat(html).contains("cancelled ← #");
    assertOnlyTheJoinerPartsDiffer(model, html);
  }

  /**
   * {@code outer} ({@code anySuccessfulOrThrow}) has a task that opens {@code inner} (a custom
   * class) whose task opens {@code leaf} (default joiner); then two scopes named {@code twin} with
   * different joiners. Each scope keeps its own joiner, and each section's line shows it.
   */
  @Test
  void nestedAndSameNamedScopesKeepTheirOwnJoiners() throws Exception {
    var model =
        record(
            () -> {
              try (var outer = TracedScope.open("outer", Joiner.<String>anySuccessfulOrThrow())) {
                outer.fork(
                    () -> {
                      try (var inner = TracedScope.open("inner", new Custom())) {
                        inner.fork(
                            () -> {
                              try (var leaf = TracedScope.open("leaf")) {
                                leaf.fork(() -> "leaf");
                                leaf.join();
                              }
                              return "inner";
                            });
                        inner.join();
                      }
                      return "outer";
                    });
                outer.join();
              }
              try (var twin = TracedScope.open("twin", Joiner.<String>allSuccessfulOrThrow())) {
                twin.fork(() -> "a");
                twin.join();
              }
              try (var twin = TracedScope.open("twin", new Custom())) {
                twin.fork(() -> "b");
                twin.join();
              }
            });

    String custom = Custom.class.getName();
    var byName = new LinkedHashMap<String, String>();
    for (var s : model.scopes()) {
      if (!s.name().equals("twin")) byName.put(s.name(), s.joiner());
    }
    assertThat(byName)
        .containsEntry("outer", "Joiner.anySuccessfulOrThrow")
        .containsEntry("inner", custom)
        .containsEntry("leaf", "Joiner.awaitAllSuccessfulOrThrow");
    var twins = model.scopes().stream().filter(s -> s.name().equals("twin")).toList();
    assertThat(twins).hasSize(2);
    assertThat(twins.get(0).scopeId()).isNotEqualTo(twins.get(1).scopeId());
    assertThat(twins)
        .extracting(ScopeRecord::joiner)
        .containsExactly("Joiner.allSuccessfulOrThrow", custom);

    String html = HtmlRenderer.render(model);
    var lines = sections(html);
    assertThat(lines)
        .anySatisfy(
            l -> assertThat(l).startsWith("outer|").contains("joiner: Joiner.anySuccessfulOrThrow"))
        .anySatisfy(l -> assertThat(l).startsWith("inner|").contains("joiner: " + custom))
        .anySatisfy(
            l ->
                assertThat(l)
                    .startsWith("leaf|")
                    .contains("joiner: Joiner.awaitAllSuccessfulOrThrow"))
        .anySatisfy(
            l -> assertThat(l).startsWith("twin|").contains("joiner: Joiner.allSuccessfulOrThrow"))
        .anySatisfy(l -> assertThat(l).startsWith("twin|").contains("joiner: " + custom));
    assertOnlyTheJoinerPartsDiffer(model, html);
  }

  /** A custom joiner: a static nested class. */
  static final class Custom implements Joiner<String, String, RuntimeException> {
    @Override
    public boolean onComplete(Subtask<String> subtask) {
      return false;
    }

    @Override
    public String result() {
      return "custom";
    }

    @Override
    public String timeout() {
      return "custom";
    }
  }

  // --- harness ---

  @FunctionalInterface
  interface Body {
    void run() throws Exception;
  }

  private TraceModel record(Body body) throws Exception {
    var jfr = tempDir.resolve("joiner-report-" + System.nanoTime() + ".jfr");
    return JfrParser.parse(TestRecordings.record(jfr, (r, f) -> body.run()));
  }

  /** One task throws once its sibling is blocked; the joiner cancels the sibling. */
  private static void failAndCancel(TracedScope<String, ?, ExecutionException> scope)
      throws Exception {
    var siblingRunning = new CountDownLatch(1);
    try (scope) {
      scope.fork(
          "fails",
          () -> {
            siblingRunning.await();
            throw new IllegalStateException("fails");
          });
      scope.fork("blocked", () -> block(siblingRunning));
      try {
        scope.join();
      } catch (ExecutionException expected) {
        // the failure
      }
    }
  }

  private static String block(CountDownLatch running) throws InterruptedException {
    running.countDown();
    new CountDownLatch(1).await();
    return "never";
  }

  /** {@code name -> metadata line} for root scopes with distinct names. */
  private static Map<String, String> metaLines(String html) {
    var byName = new LinkedHashMap<String, String>();
    for (String l : sections(html)) {
      byName.putIfAbsent(l.substring(0, l.indexOf('|')), l.substring(l.indexOf('|') + 1));
    }
    return byName;
  }

  /** {@code name|metadata line} of every scope section, in document order. */
  private static List<String> sections(String html) {
    return Pattern.compile(
            "<h2>([^<]*?)(?: <a | <span |</h2>)(?:(?!<h2>).)*?<div class=\"scope-meta\">(.*?)</div>",
            Pattern.DOTALL)
        .matcher(html)
        .results()
        .map(m -> m.group(1).trim() + "|" + m.group(2))
        .toList();
  }

  /**
   * The report of {@code model} with its scopes' joiners set to {@code null} is {@code html} with
   * the joiner parts taken out (an answered {@code anySuccessfulOrThrow} scope keeps its joiner,
   * which makes it a success, #383, and its parts are taken out of both): the metadata lines'
   * {@code joiner:} parts, and the {@code "joiner"} values of the embedded trace data, which is the
   * JSON. Its {@code kinds} are left out: a run's verdict depends on the joiner.
   */
  private static void assertOnlyTheJoinerPartsDiffer(TraceModel model, String html) {
    var stripped =
        model.scopes().stream()
            .map(
                s ->
                    new ScopeRecord(
                        s.scopeId(),
                        s.name(),
                        s.ownerThreadName(),
                        s.ownerThreadId(),
                        s.openTime(),
                        s.closeTime(),
                        s.tasks(),
                        s.parent(),
                        s.cancelTime(),
                        s.cancelThreadId(),
                        RunVerdict.answered(s) ? s.joiner() : null,
                        s.cancelCause(),
                        s.timeout(),
                        s.join()))
            .toList();
    String without =
        HtmlRenderer.render(new TraceModel(stripped, model.leftOut(), model.recordingEnd()));
    assertThat(JoinerText.strip(exact(html), model.scopes()))
        .isEqualTo(JoinerText.strip(exact(without), stripped));
    assertThat(JoinerText.strip(clock(html), model.scopes()))
        .isEqualTo(JoinerText.strip(clock(without), stripped));
    assertThat(TestJson.withoutKinds(JoinerText.strip(traceData(html), model.scopes())))
        .isEqualTo(TestJson.withoutKinds(JoinerText.strip(traceData(without), stripped)));
  }
}
