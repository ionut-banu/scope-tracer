package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The analyzer's half of the JSON contract with the plugin (#94, spec §3 "Plugin"): for each
 * fixture recording, {@code TraceModelJson.toJson(JfrParser.parse(fixture))} is byte for byte the
 * checked-in golden file {@code src/test/resources/contract/<fixture>.json}. The plugin's {@code
 * :model} test ({@code AnalyzerJsonContractTest}) parses the same files, so a change to the JSON
 * fails here until the goldens are regenerated, and then fails there until the parser follows.
 *
 * <p>The goldens are written only by regenerating, from {@code scope-tracer-analyzer}:
 *
 * <pre>{@code
 * mvn -pl scope-tracer-analyzer -am -Dtest=TraceModelJsonContractTest \
 *     -Dsurefire.failIfNoSpecifiedTests=false -Dscopetracer.regenerateGoldens=true test
 * }</pre>
 *
 * (run from the repository root). Without {@value #REGENERATE} the test only reads them.
 *
 * <p>The fixtures:
 *
 * <ul>
 *   <li>{@code recordings/v0.1.0-nested-failed-cancelled.jfr} and {@code
 *       recordings/v0.2.0-nested-and-failed.jfr}: made by those tags, described on {@code
 *       JfrParserEventOrderTest}. They predate the {@code callSite*} fields, so every task's {@code
 *       callSite} is {@code null}.
 *   <li>{@code recordings/v0.6.0-contract.jfr}: made by tag {@code v0.6.0} with the agent, as "Run
 *       with Scope Tracer" does. The program is checked in verbatim as {@code
 *       recordings/v0.6.0-contract.java.txt} (class {@code com.acme.contract.ContractFixture}; the
 *       call-site lines in the recording are that file's lines). It opens, in order: {@code
 *       contract-root}, whose three tasks are a lambda forked from the nested class {@code
 *       ContractFixture$Forks} (call site with class, method and line), a named {@code Callable}
 *       class {@code ContractFixture$Inventory} (call site with the class only), and a task that
 *       opens {@code contract-child}, whose task opens {@code contract-grandchild} (two levels of
 *       nesting); {@code contract-failing}, whose second task throws {@code
 *       IllegalStateException("contract failure")} once the first is running, which cancels the
 *       first; a scope named {@code quote" back\slash /path}, a newline, {@code next-line ünïcødé
 *       €}; and {@code contract-open}, opened on a daemon thread whose task is still blocked when
 *       {@code main} returns, so the scope has no close and the task no completion. It was recorded
 *       on Temurin 27.0.1 with the released {@code scope-tracer-agent-0.6.0-agent.jar} (SHA-1
 *       {@code 8d0c182527d4c3a5ff7df20106cbfe8c043258c2}, the GitHub release asset):
 *       <pre>{@code
 * javac --release 27 --enable-preview -d classes ContractFixture.java
 * java -javaagent:scope-tracer-agent-0.6.0-agent.jar=html=false --enable-preview \
 *     -XX:StartFlightRecording=filename=full.jfr,dumponexit=true \
 *     -cp classes com.acme.contract.ContractFixture
 * jfr scrub --include-events 'com.ionutbanu.scopetracer.*' full.jfr v0.6.0-contract.jfr
 * }</pre>
 *       The {@code -javaagent} and {@code -XX:StartFlightRecording} arguments are the ones {@code
 *       TracedLaunch} adds. {@code jfr scrub} keeps only the scope-tracer events: the rest of a
 *       default recording (environment variables, system processes, flags) is machine-specific and
 *       not input to the analyzer.
 *   <li>{@code recordings/v0.7.0-cancelled.jfr} (#65): made with this branch's agent fat-jar, the
 *       first with {@code ScopeCancelled}. The program is {@code
 *       recordings/v0.7.0-cancelled.java.txt} (class {@code com.acme.cancelled.CancelledFixture},
 *       plain scopes, latches only): {@code fail-fast} (default joiner: {@code Fails} throws,
 *       {@code Interrupted} blocks and is cancelled, {@code Stubborn} swallows every interrupt and
 *       returns after it was interrupted), {@code race} ({@code anySuccessfulOrThrow}: {@code
 *       Winner} returns, {@code Loser} blocks and is cancelled) and {@code calm} (default joiner,
 *       both tasks return). Recorded on a JDK 27 from the repository root, after {@code mvn -q
 *       -DskipTests package}:
 *       <pre>{@code
 * mkdir -p /tmp/v070/classes
 * cp scope-tracer-analyzer/src/test/resources/recordings/v0.7.0-cancelled.java.txt \
 *     /tmp/v070/CancelledFixture.java
 * javac --release 27 --enable-preview -d /tmp/v070/classes /tmp/v070/CancelledFixture.java
 * java -javaagent:scope-tracer-agent/target/scope-tracer-agent-0.7.0-SNAPSHOT-agent.jar=html=false \
 *     --enable-preview -XX:StartFlightRecording=filename=/tmp/v070/full.jfr,dumponexit=true \
 *     -cp /tmp/v070/classes com.acme.cancelled.CancelledFixture
 * jfr scrub --include-events 'com.ionutbanu.scopetracer.*' /tmp/v070/full.jfr \
 *     scope-tracer-analyzer/src/test/resources/recordings/v0.7.0-cancelled.jfr
 * }</pre>
 *       It was recorded on Temurin 27.0.1.0.2+1 with {@code
 *       scope-tracer-agent-0.7.0-SNAPSHOT-agent.jar} built from commit {@code a2a1f24} (SHA-1
 *       {@code 38799fbfbc9c2e290fbf9d1fe67da49ee642f289}). Regenerating the goldens (above) then
 *       added {@code contract/v0.7.0-cancelled.json}.
 *   <li>{@code recordings/v0.7.0-repeated.jfr} (#263): made with this branch's agent fat-jar, the
 *       first with repeated scopes, so its golden's {@code repeatedScopes} is not empty (the other
 *       four goldens' is {@code []}). The program is {@code recordings/v0.7.0-repeated.java.txt}
 *       (class {@code com.acme.repeated.RepeatedFixture}, plain scopes, latches only, every task a
 *       lambda named by its call site): roots {@code order-1} to {@code order-5} (default joiner),
 *       each forking {@code load} (line 47), which opens a nested scope {@code fetch} with one task
 *       (line 61), two shards from one fork call in a loop (line 49) and {@code price} (line 51);
 *       in {@code order-5}, {@code price} waits until every other task of that scope has returned
 *       and then throws {@code IllegalStateException("declined")}. Then one scope {@code once}. The
 *       golden therefore has two groups, {@code order} (5 instances, 1 failed, 4 with a critical
 *       path, a shard row of 10 runs) and {@code order › fetch} (5 instances), and none for {@code
 *       once}. Recorded on a JDK 27 from the repository root, after {@code mvn -q -DskipTests
 *       package}:
 *       <pre>{@code
 * mkdir -p /tmp/v070r/classes
 * cp scope-tracer-analyzer/src/test/resources/recordings/v0.7.0-repeated.java.txt \
 *     /tmp/v070r/RepeatedFixture.java
 * javac --release 27 --enable-preview -d /tmp/v070r/classes /tmp/v070r/RepeatedFixture.java
 * java -javaagent:scope-tracer-agent/target/scope-tracer-agent-0.7.0-SNAPSHOT-agent.jar=html=false \
 *     --enable-preview -XX:StartFlightRecording=filename=/tmp/v070r/full.jfr,dumponexit=true \
 *     -cp /tmp/v070r/classes com.acme.repeated.RepeatedFixture
 * jfr scrub --include-events 'com.ionutbanu.scopetracer.*' /tmp/v070r/full.jfr \
 *     scope-tracer-analyzer/src/test/resources/recordings/v0.7.0-repeated.jfr
 * }</pre>
 *       It was recorded on Temurin 27.0.1.0.2+1 with {@code
 *       scope-tracer-agent-0.7.0-SNAPSHOT-agent.jar} built from commit {@code 91d15d2} (SHA-1
 *       {@code f2a0d3129859f7065d53f8823cbf55f843c565e4}). Regenerating the goldens (above) then
 *       added {@code contract/v0.7.0-repeated.json}.
 *   <li>{@code recordings/v0.7.0-joiners.jfr} (#156): made with this branch's agent fat-jar, the
 *       first whose {@code ScopeOpened} events name their joiner, so its golden's scopes have a
 *       {@code joiner} (the other five goldens' is {@code null} on every scope). The program is
 *       {@code recordings/v0.7.0-joiners.java.txt} (class {@code com.acme.joiners.JoinersFixture},
 *       plain scopes, one task per scope, which returns): one scope per public {@code Joiner}
 *       factory of JDK 27, named after it ({@code awaitAllSuccessfulOrThrow}, {@code
 *       anySuccessfulOrThrow}, {@code allSuccessfulOrThrow}, {@code allUntil}); {@code
 *       allSuccessfulOrThrow-mapped}, the function-taking overload; a scope opened with {@code
 *       StructuredTaskScope.open()} and no name, which the agent names {@code
 *       JoinersFixture#unnamed}; {@code first-wins} (the static nested class {@code
 *       JoinersFixture$FirstWins}); {@code anonymous} ({@code JoinersFixture$1}); {@code outer}
 *       ({@code anySuccessfulOrThrow}), whose task opens {@code inner} (the local record {@code
 *       JoinersFixture$1Quorum}), whose task opens {@code leaf} (the default joiner); and two
 *       scopes named {@code twin}, with {@code allSuccessfulOrThrow} and with {@code FirstWins}.
 *       Recorded on a JDK 27 from the repository root, after {@code mvn -q -DskipTests package}:
 *       <pre>{@code
 * mkdir -p /tmp/v070j/classes
 * cp scope-tracer-analyzer/src/test/resources/recordings/v0.7.0-joiners.java.txt \
 *     /tmp/v070j/JoinersFixture.java
 * javac --release 27 --enable-preview -d /tmp/v070j/classes /tmp/v070j/JoinersFixture.java
 * java -javaagent:scope-tracer-agent/target/scope-tracer-agent-0.7.0-SNAPSHOT-agent.jar=html=false \
 *     --enable-preview -XX:StartFlightRecording=filename=/tmp/v070j/full.jfr,dumponexit=true \
 *     -cp /tmp/v070j/classes com.acme.joiners.JoinersFixture
 * jfr scrub --include-events 'com.ionutbanu.scopetracer.*' /tmp/v070j/full.jfr \
 *     scope-tracer-analyzer/src/test/resources/recordings/v0.7.0-joiners.jfr
 * }</pre>
 *       It was recorded on Temurin 27.0.1.0.2+1 with {@code
 *       scope-tracer-agent-0.7.0-SNAPSHOT-agent.jar} built from commit {@code f36308b} (SHA-1
 *       {@code d1c31d7eb3cc5265585a706fe80e376f66c8c1cd}). Regenerating the goldens (above) then
 *       added {@code contract/v0.7.0-joiners.json} and wrote {@code "joiner":null} into every scope
 *       of the other five.
 *   <li>{@code recordings/v0.7.0-cancel-cause.jfr} (#250): made with this branch's agent fat-jar,
 *       the first whose {@code ScopeCancelled} events carry a {@code cause}, so its golden's {@code
 *       cancelCause} values are other than {@code joiner} (the other six goldens' is {@code joiner}
 *       on every cancelled scope, read from a recording without the field, and {@code null} on the
 *       rest). The program is {@code recordings/v0.7.0-cancel-cause.java.txt} (class {@code
 *       com.acme.cancelcause.CancelCauseFixture}, plain scopes, latches only, every scope opened on
 *       {@code main}): {@code fail-fast} (default joiner: {@code Fails} throws, {@code Blocked} is
 *       cancelled; cause {@code joiner}), {@code interrupted-owner} (a helper thread interrupts
 *       {@code main} in {@code join()}, then {@code close()} cancels: {@code Blocked} stops, {@code
 *       Stubborn} returns after the interrupt; cause {@code owner-interrupted}), {@code no-join}
 *       ({@code close()} without {@code join()} while {@code Blocked} runs, which cancels and
 *       throws {@code IllegalStateException}; cause {@code close}) and {@code calm} (one task
 *       returns, nothing cancelled). Recorded on a JDK 27 from the repository root, after {@code
 *       mvn -q -DskipTests package}:
 *       <pre>{@code
 * mkdir -p /tmp/v070c/classes
 * cp scope-tracer-analyzer/src/test/resources/recordings/v0.7.0-cancel-cause.java.txt \
 *     /tmp/v070c/CancelCauseFixture.java
 * javac --release 27 --enable-preview -d /tmp/v070c/classes /tmp/v070c/CancelCauseFixture.java
 * java -javaagent:scope-tracer-agent/target/scope-tracer-agent-0.7.0-SNAPSHOT-agent.jar=html=false \
 *     --enable-preview -XX:StartFlightRecording=filename=/tmp/v070c/full.jfr,dumponexit=true \
 *     -cp /tmp/v070c/classes com.acme.cancelcause.CancelCauseFixture
 * jfr scrub --include-events 'com.ionutbanu.scopetracer.*' /tmp/v070c/full.jfr \
 *     scope-tracer-analyzer/src/test/resources/recordings/v0.7.0-cancel-cause.jfr
 * }</pre>
 *       It was recorded on Temurin 27.0.1.0.2+1 with {@code
 *       scope-tracer-agent-0.7.0-SNAPSHOT-agent.jar} built from commit {@code e529f47} (SHA-1
 *       {@code 43b3d8bb0e5017ccd517b052c2a949254738acef}). Regenerating the goldens (above) then
 *       added {@code contract/v0.7.0-cancel-cause.json}; the {@code "cancelCause"} key in the other
 *       six was added by regenerating them in the same change.
 *   <li>{@code recordings/v0.8.0-findings.jfr} (#381): made with this branch's agent fat-jar, the
 *       first with many runs of several kinds. The program is {@code
 *       recordings/v0.8.0-findings.java.txt} (class {@code com.acme.findings.FindingsFixture},
 *       plain scopes, 95 runs one after another on {@code main}): {@code order-1} to {@code
 *       order-30} (default joiner, three tasks, two of which open {@code payment} and {@code
 *       inventory}; every fifth is declined in {@code payment}, and in {@code order-10} and {@code
 *       order-20} a task of {@code inventory} spins for 300 ms after its interrupt), {@code
 *       quote-1} to {@code quote-30} ({@code anySuccessfulOrThrow}, three mirrors; the first fails
 *       in quotes 3, 6 and 9), {@code ship-1} to {@code ship-30} (a 50 ms timeout, which ships 7,
 *       14 and 21 miss) and {@code audit-1} to {@code audit-5} ({@code allUntil}, one task of two
 *       fails). {@code FindingsFixtureTest} pins what the recording holds. Record it with at least
 *       2 processors: with a single virtual-thread carrier the spinning warehouse-B task never
 *       yields and the program hangs. Recorded on a JDK 27 from the repository root, after {@code
 *       mvn -q -DskipTests package}, with {@code JAVA_TOOL_OPTIONS} and {@code _JAVA_OPTIONS}
 *       unset:
 *       <pre>{@code
 * mkdir -p /tmp/v080f/classes
 * cp scope-tracer-analyzer/src/test/resources/recordings/v0.8.0-findings.java.txt \
 *     /tmp/v080f/FindingsFixture.java
 * javac --release 27 --enable-preview -d /tmp/v080f/classes /tmp/v080f/FindingsFixture.java
 * java -javaagent:scope-tracer-agent/target/scope-tracer-agent-0.8.0-SNAPSHOT-agent.jar=html=false \
 *     --enable-preview -XX:StartFlightRecording=filename=/tmp/v080f/full.jfr,dumponexit=true \
 *     -cp /tmp/v080f/classes com.acme.findings.FindingsFixture
 * jfr scrub --include-events 'com.ionutbanu.scopetracer.*' /tmp/v080f/full.jfr \
 *     scope-tracer-analyzer/src/test/resources/recordings/v0.8.0-findings.jfr
 * }</pre>
 *       It was recorded on Temurin 27.0.1.1+4 with {@code
 *       scope-tracer-agent-0.8.0-SNAPSHOT-agent.jar} built from commit {@code 9465401} (SHA-1
 *       {@code 7b75a086edae1194831a4760e374f75a050dce3a}). Regenerating the goldens (above) then
 *       added {@code contract/v0.8.0-findings.json}.
 *   <li>{@code recordings/v0.8.0-join-outcome.jfr} (#399): made with this branch's agent fat-jar,
 *       the first whose {@code ScopeClosed} events say what {@code join()} did. The program is
 *       {@code recordings/v0.8.0-join-outcome.java.txt} (class {@code
 *       com.acme.joinoutcome.JoinOutcomeFixture}, plain scopes, latches only, every scope opened on
 *       {@code main}): one scope for each way {@code join()} can end, as its Javadoc lists them.
 *       Recorded on a JDK 27 from the repository root, after {@code mvn -q -DskipTests package},
 *       with {@code JAVA_TOOL_OPTIONS} and {@code _JAVA_OPTIONS} unset:
 *       <pre>{@code
 * mkdir -p /tmp/v080j/classes
 * cp scope-tracer-analyzer/src/test/resources/recordings/v0.8.0-join-outcome.java.txt \
 *     /tmp/v080j/JoinOutcomeFixture.java
 * javac --release 27 --enable-preview -d /tmp/v080j/classes /tmp/v080j/JoinOutcomeFixture.java
 * java -javaagent:scope-tracer-agent/target/scope-tracer-agent-0.8.0-SNAPSHOT-agent.jar=html=false \
 *     --enable-preview -XX:StartFlightRecording=filename=/tmp/v080j/full.jfr,dumponexit=true \
 *     -cp /tmp/v080j/classes com.acme.joinoutcome.JoinOutcomeFixture
 * jfr scrub --include-events 'com.ionutbanu.scopetracer.*' /tmp/v080j/full.jfr \
 *     scope-tracer-analyzer/src/test/resources/recordings/v0.8.0-join-outcome.jfr
 * }</pre>
 *       It was recorded on Temurin 27.0.1.1+4 with the {@code
 *       scope-tracer-agent-0.8.0-SNAPSHOT-agent.jar} of the change that added the fields, on top of
 *       commit {@code a2f24af}. Regenerating the goldens (above) then added {@code
 *       contract/v0.8.0-join-outcome.json}; the three keys, {@code null}, in the other eight were
 *       added by regenerating them in the same change.
 * </ul>
 */
class TraceModelJsonContractTest {

  /** Set to {@code true} to rewrite the goldens from the fixtures instead of comparing. */
  static final String REGENERATE = "scopetracer.regenerateGoldens";

  /** Where the goldens live in the source tree, relative to the module (surefire's directory). */
  private static final Path GOLDEN_SOURCE_DIR = Path.of("src/test/resources/contract");

  private static final String HOW_TO_REGENERATE =
      "The analyzer's JSON no longer matches the golden file that the plugin's :model contract"
          + " test parses. If the change is intended, regenerate the goldens from the repository"
          + " root with `mvn -pl scope-tracer-analyzer -am -Dtest=TraceModelJsonContractTest"
          + " -Dsurefire.failIfNoSpecifiedTests=false -D"
          + REGENERATE
          + "=true test`, then make the plugin's TraceModelJsonParser and AnalyzerJsonContractTest"
          + " follow in the same issue (spec §3, Plugin).";

  @ParameterizedTest
  @ValueSource(
      strings = {
        "v0.1.0-nested-failed-cancelled",
        "v0.2.0-nested-and-failed",
        "v0.6.0-contract",
        "v0.7.0-cancelled",
        "v0.7.0-repeated",
        "v0.7.0-joiners",
        "v0.7.0-cancel-cause",
        "v0.8.0-findings",
        "v0.8.0-join-outcome"
      })
  void analyzerJsonIsTheGoldenFile(String fixture) throws Exception {
    String json =
        TraceModelJson.toJson(JfrParser.parse(resource("recordings/" + fixture + ".jfr")));
    byte[] actual = json.getBytes(StandardCharsets.UTF_8);

    if (Boolean.getBoolean(REGENERATE)) {
      Files.createDirectories(GOLDEN_SOURCE_DIR);
      Files.write(GOLDEN_SOURCE_DIR.resolve(fixture + ".json"), actual);
      return;
    }

    byte[] golden = golden(fixture);
    assertThat(json).as(HOW_TO_REGENERATE).isEqualTo(new String(golden, StandardCharsets.UTF_8));
    assertThat(actual).as(HOW_TO_REGENERATE).isEqualTo(golden);
  }

  private static byte[] golden(String fixture) throws IOException {
    String name = "contract/" + fixture + ".json";
    try (InputStream in =
        TraceModelJsonContractTest.class.getClassLoader().getResourceAsStream(name)) {
      assertThat(in)
          .as("missing golden %s: regenerate the goldens, see TraceModelJsonContractTest", name)
          .isNotNull();
      return in.readAllBytes();
    }
  }
}
