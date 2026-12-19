package com.ionutbanu.scopetracer.bench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One short fork of one workload per way of tracing: the harness works and the events arrive. */
class BenchSmokeTest {

  @TempDir Path out;

  @Test
  void everyVariantRunsAndItsEventsCheckOut() throws Exception {
    Path agentJar = Path.of(System.getProperty("agentJar"));
    List<BenchMain.Row> rows = BenchMain.run(true, out, agentJar);
    assertThat(rows).extracting(BenchMain.Row::variant).containsAll(variantLabels());
    assertThat(rows).allSatisfy(r -> assertThat(r.nsPerOp()).isPositive());
    assertThat(rows).allSatisfy(r -> assertThat(r.bytesPerOp()).isNotNaN());
    for (BenchMain.Variant v : BenchMain.VARIANTS) {
      assertThat(out.resolve("overhead-" + v.label() + ".json")).isNotEmptyFile();
    }
    assertThat(Files.readString(out.resolve("overhead.md"))).contains("agent-sample-0.1");
  }

  @Test
  void anEventCheckThatSeesNothingFails() {
    assertThatThrownBy(() -> RecordingMode.check("full", () -> {}, 1, 4))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("event check failed");
  }

  private static List<String> variantLabels() {
    return BenchMain.VARIANTS.stream().map(BenchMain.Variant::label).toList();
  }
}
