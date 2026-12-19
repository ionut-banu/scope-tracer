package com.ionutbanu.scopetracer.bench;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.results.format.ResultFormatType;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.ChainedOptionsBuilder;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

/**
 * Runs the overhead benchmarks of {@link ScopeBench} for every way of tracing and writes one JSON
 * file per way, plus {@code overhead.md}, a table of every result with the derived cost of an open,
 * a fork and a join.
 *
 * <p>Args: {@code [--smoke] [--out=<dir>] [--agent-jar=<path>]}. {@code --smoke} is one short fork
 * of one workload per variant: it checks the harness and the events, not the timings.
 */
public final class BenchMain {

  /** One way of running the workload. */
  record Variant(String label, String api, String agentArgs, String expect, boolean filterVariant) {

    boolean usesAgent() {
      return agentArgs != null;
    }
  }

  /** The ways of tracing, in the order of the table. */
  static final List<Variant> VARIANTS =
      List.of(
          new Variant("baseline", "plain", null, "none", false),
          new Variant("traced-scope", "traced", null, "full", false),
          new Variant("agent", "plain", "", "full", false),
          new Variant("agent-sample-0.1", "plain", "sample.rate=0.1", "sampled", true),
          new Variant("agent-exclude-all", "plain", "exclude.name=**", "none", true));

  /** One benchmark result: the table's row. */
  record Row(
      String variant,
      String benchmark,
      String tasks,
      String recording,
      double nsPerOp,
      double nsError,
      double bytesPerOp) {}

  private BenchMain() {}

  public static void main(String[] args) throws Exception {
    boolean smoke = false;
    Path out = Path.of("target", "bench");
    Path agentJar = null;
    for (String arg : args) {
      if (arg.equals("--smoke")) {
        smoke = true;
      } else if (arg.startsWith("--out=")) {
        out = Path.of(arg.substring("--out=".length()));
      } else if (arg.startsWith("--agent-jar=")) {
        agentJar = Path.of(arg.substring("--agent-jar=".length()));
      } else {
        throw new IllegalArgumentException("unknown argument: " + arg);
      }
    }
    if (agentJar == null) {
      agentJar = defaultAgentJar();
    }
    List<Row> rows = run(smoke, out, agentJar);
    System.out.println("Wrote " + out.resolve("overhead.md"));
    System.out.println(Files.readString(out.resolve("overhead.md")));
    if (rows.isEmpty()) {
      throw new IllegalStateException("no benchmark results");
    }
  }

  /** The agent fat-jar the build left next to this module, whatever its version. */
  private static Path defaultAgentJar() throws IOException {
    Path dir = Path.of("..", "scope-tracer-agent", "target");
    try (var jars = Files.newDirectoryStream(dir, "scope-tracer-agent-*-agent.jar")) {
      for (Path jar : jars) {
        return jar;
      }
    }
    throw new IllegalStateException("no agent jar in " + dir + "; build it or pass --agent-jar=");
  }

  /** Runs every variant and returns all rows; also writes the JSON files and the table. */
  static List<Row> run(boolean smoke, Path out, Path agentJar) throws IOException, RunnerException {
    if (!Files.isRegularFile(agentJar)) {
      throw new IllegalStateException(
          "no agent jar at "
              + agentJar
              + "; build it first: mvn -q -DskipTests install, or pass --agent-jar=");
    }
    Files.createDirectories(out);
    List<Row> rows = new ArrayList<>();
    for (Variant variant : VARIANTS) {
      boolean oneWorkload = smoke || variant.filterVariant();
      ChainedOptionsBuilder options =
          new OptionsBuilder()
              .include(ScopeBench.class.getSimpleName() + (oneWorkload ? ".scope" : ""))
              .mode(org.openjdk.jmh.annotations.Mode.AverageTime)
              .timeUnit(TimeUnit.NANOSECONDS)
              .addProfiler(GCProfiler.class)
              .forks(smoke ? 1 : 3)
              .warmupIterations(smoke ? 1 : 5)
              .warmupTime(smoke ? TimeValue.milliseconds(100) : TimeValue.seconds(1))
              .measurementIterations(smoke ? 1 : 8)
              .measurementTime(smoke ? TimeValue.milliseconds(100) : TimeValue.seconds(1))
              .resultFormat(ResultFormatType.JSON)
              .result(out.resolve("overhead-" + variant.label() + ".json").toString())
              .jvmArgsAppend(jvmArgs(variant, agentJar));
      if (oneWorkload) {
        // The filter and the sampler are measured on one workload, with events on.
        options.param("recording", "on").param("tasks", "4");
      }
      Collection<RunResult> results = new Runner(options.build()).run();
      for (RunResult r : results) {
        var gc = r.getSecondaryResults().get("gc.alloc.rate.norm");
        var params = r.getParams();
        rows.add(
            new Row(
                variant.label(),
                params.getBenchmark().substring(params.getBenchmark().lastIndexOf('.') + 1),
                params.getParam("tasks"),
                params.getParam("recording"),
                r.getPrimaryResult().getScore(),
                r.getPrimaryResult().getScoreError(),
                gc == null ? Double.NaN : gc.getScore()));
      }
    }
    Files.writeString(out.resolve("overhead.md"), table(rows));
    return rows;
  }

  private static String[] jvmArgs(Variant variant, Path agentJar) {
    List<String> args = new ArrayList<>();
    args.add("--enable-preview");
    args.add("-Dbench.api=" + variant.api());
    args.add("-Dbench.expect=" + variant.expect());
    // JFR buffers as in the stress tests: events must not be dropped on the way to disk.
    args.add("-XX:FlightRecorderOptions=stackdepth=64,threadbuffersize=1M,memorysize=64M");
    if (variant.usesAgent()) {
      String options = variant.agentArgs().isEmpty() ? "" : "=" + variant.agentArgs();
      args.add("-javaagent:" + agentJar.toAbsolutePath().normalize() + options);
    }
    return args.toArray(String[]::new);
  }

  /** The markdown: every row, then what one open+join+close and one fork cost, from the rows. */
  static String table(List<Row> rows) {
    var sb = new StringBuilder();
    sb.append("| variant | benchmark | tasks | recording | ns/op | ± | B/op |\n");
    sb.append("| --- | --- | ---: | --- | ---: | ---: | ---: |\n");
    for (Row r : rows) {
      sb.append(
          String.format(
              "| %s | %s | %s | %s | %,.0f | %,.0f | %,.0f |%n",
              r.variant(),
              r.benchmark(),
              r.tasks() == null ? "" : r.tasks(),
              r.recording(),
              r.nsPerOp(),
              r.nsError(),
              r.bytesPerOp()));
    }
    sb.append(
        "\nDerived from `scope` at 0 and 1000 tasks: one open+join+close is the 0-task row;\n");
    sb.append("one fork is (1000-task row - 0-task row) / 1000.\n\n");
    sb.append(
        "| variant | recording | open+join+close ns | fork ns | open+join+close B | fork B |\n");
    sb.append("| --- | --- | ---: | ---: | ---: | ---: |\n");
    for (Row zero : rows) {
      if (!zero.benchmark().equals("scope") || !"0".equals(zero.tasks())) {
        continue;
      }
      for (Row wide : rows) {
        if (wide.benchmark().equals("scope")
            && "1000".equals(wide.tasks())
            && wide.variant().equals(zero.variant())
            && wide.recording().equals(zero.recording())) {
          sb.append(
              String.format(
                  "| %s | %s | %,.0f | %,.0f | %,.0f | %,.0f |%n",
                  zero.variant(),
                  zero.recording(),
                  zero.nsPerOp(),
                  (wide.nsPerOp() - zero.nsPerOp()) / 1000,
                  zero.bytesPerOp(),
                  (wide.bytesPerOp() - zero.bytesPerOp()) / 1000));
        }
      }
    }
    return sb.toString();
  }

  /** For tests: the table printer. */
  static void print(PrintStream out, List<Row> rows) {
    out.print(table(rows));
  }
}
