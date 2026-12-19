# What tracing costs

scope-tracer is meant to be left on, so this page says what it adds. The numbers come from JMH benchmarks in `scope-tracer-benchmarks`; nothing here is an estimate.

## Results

Not published yet. The figure has to come from named hardware, not from a shared CI runner or a cloud container, and the last full run has not been done on one. When it is, this section holds the table below with the JDK build, CPU model and core count, OS, commit, JMH settings and the raw JSON.

## What is measured

Every benchmark opens a scope named `bench` with the joiner `awaitAllSuccessfulOrThrow`, on virtual threads, forks tasks that return at once, joins and closes. The same code runs three ways:

| Variant | What it is |
| --- | --- |
| `baseline` | the JDK's `StructuredTaskScope`, nothing attached |
| `traced-scope` | `TracedScope` from `scope-tracer-core` |
| `agent` | the JDK's `StructuredTaskScope` with `-javaagent` |
| `agent-sample-0.1`, `agent-exclude-all` | the agent with `sample.rate=0.1`, and with `exclude.name=**` (every scope dropped at open) |

Each of the first three is run with JFR in three states: `none` (no recording), `off` (a recording that has scope-tracer's seven events disabled), `on` (events enabled). The sampler and filter variants run with events `on`, on the 4-task workload.

The workloads:

- `scope`, 4 tasks: many short scopes with a few tasks each, like request handling.
- `scope`, 1000 tasks: one wide scope.
- `scope`, 0 tasks: the cost of an open, join and close with nothing forked.
- `nested`: an outer scope with 4 tasks, each opening an inner scope with 4 tasks (5 scopes, 20 tasks).

Time is average time per operation (one scope, or one `nested` call). Allocation is `gc.alloc.rate.norm`, bytes per operation. The cost of one open, join and close is the 0-task row; the cost of one fork is the difference between the 1000-task and 0-task rows, divided by 1000.

Tasks here do nothing, so these numbers are the tracing cost with no real work to hide it: the worst case for the percentage, not the typical one.

## Is the trace real?

Before a traced variant's timings count, the benchmark JVM runs the workload 300 times under a recording with events on, reads the recording back and compares. `TracedScope` and the agent must have recorded exactly the `ScopeOpened` and `TaskForked` events the workload opened and forked; `agent-sample-0.1` some but not all; `agent-exclude-all` and `baseline` none. Any other result fails the run, so a benchmark that silently traced nothing does not produce a number. This check is not repeated at full volume, where JFR can drop events (see [jfr-events.md](jfr-events.md#high-volume-recordings-jfr-buffer-tuning)); the timings are with the events enabled and the drops, if any, are part of the cost.

## Reproduce

Needs JDK 27 and a checkout. From the repository root:

```
mvn -q -DskipTests install
mvn -q -Pbench -pl scope-tracer-benchmarks -am -DskipTests package dependency:build-classpath -Dmdep.outputFile=/tmp/bench-cp.txt
cd scope-tracer-benchmarks
java --enable-preview -cp "target/classes:$(cat /tmp/bench-cp.txt)" com.ionutbanu.scopetracer.bench.BenchMain --out=target/bench
```

It writes `overhead-<variant>.json` (JMH's own JSON) and `overhead.md` (every row, and the derived per-open and per-fork cost) to the `--out` directory. A full run is three forks of five one-second warm-up and eight one-second measurement iterations per row, about half an hour. Close other programs first, and note the machine: laptops on battery or with thermal limits give numbers that cannot be compared.

`--smoke` runs one 100 ms fork of one workload per variant, to check the harness and the event counts; it is what `mvn -Pbench -pl scope-tracer-benchmarks,scope-tracer-agent -am verify` runs, and its timings mean nothing.

## What is not measured

- Startup: the agent adds time before `main` (#169).
- The agent's own recording (`record`) and the auto-HTML report at exit.
- The analyzer and the IntelliJ plugin.
