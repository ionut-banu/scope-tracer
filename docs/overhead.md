# What tracing costs

scope-tracer is meant to be left on, so this page says what it adds. The numbers come from JMH benchmarks in `scope-tracer-benchmarks`; nothing here is an estimate.

## Results

Measured on an Apple M2 Pro with 32 GB (macOS version not recorded), with Temurin 27.0.1 (`27.0.1.0.2+1`), the code of the benchmark commit `ee1234c` (#357). JMH 1.37: 3 forks, 5 warm-up and 8 measurement iterations of one second per row, `-prof gc`. Times are nanoseconds per operation, "±" is JMH's 99.9% confidence interval, and allocation is bytes per operation. The tasks do nothing, so these are the worst case for the percentage, not the typical one.

**One scope and what is in it.** Cost of an open, join and close with nothing forked, and of one fork (the 1000-task row minus the 0-task row, over 1000):

| Variant | JFR | open+join+close, ns | fork, ns | open+join+close, B | fork, B |
| --- | --- | ---: | ---: | ---: | ---: |
| baseline (untraced) | any | 15 | 340 | 160 | 317 |
| `TracedScope` | none | 32 | 2,865 | 352 | 1,401 |
| `TracedScope` | events off | 18 | 2,733 | 160 | 1,500 |
| `TracedScope` | events on | 1,594 | 4,174 | 416 | 1,516 |
| agent | none | 336 | 2,695 | 569 | 1,417 |
| agent | events off | 344 | 2,649 | 569 | 1,484 |
| agent | events on | 1,794 | 3,979 | 700 | 1,559 |

**Whole workloads**, ns per operation (one scope, or one `nested` call):

| Variant | JFR | scope, 4 tasks | scope, 1000 tasks | nested (5 scopes, 20 tasks) |
| --- | --- | ---: | ---: | ---: |
| baseline | events on | 10,893 ± 55 | 337,416 ± 2,083 | 38,900 ± 836 |
| `TracedScope` | none | 17,501 ± 142 | 2,865,305 ± 66,294 | 53,016 ± 665 |
| `TracedScope` | events off | 17,242 ± 223 | 2,732,715 ± 160,916 | 54,649 ± 308 |
| `TracedScope` | events on | 23,690 ± 676 | 4,175,754 ± 167,673 | 110,621 ± 4,963 |
| agent | none | 17,628 ± 102 | 2,694,969 ± 109,081 | 56,387 ± 493 |
| agent | events off | 17,513 ± 117 | 2,649,600 ± 102,577 | 57,600 ± 470 |
| agent | events on | 24,536 ± 546 | 3,981,048 ± 158,018 | 116,256 ± 5,072 |

(The baseline is the same with JFR none, off and on: 10,434, 10,948 and 10,893 ns for 4 tasks.)

**The agent's filter and sampler**, 4-task scope, events on (baseline 10,893 ns and 1,576 B; agent with everything traced 24,536 ns and 6,821 B):

| Agent arguments | ns | ± | B |
| --- | ---: | ---: | ---: |
| `sample.rate=0.1` | 11,898 | 122 | 2,272 |
| `exclude.name=**` (every scope dropped at open) | 10,654 | 294 | 1,824 |

What this says, for these tasks that do nothing:

- A scope with a few tasks takes about 7 µs longer traced (17.5 against 10.4 µs), and 13 µs longer with the events on. The agent and `TracedScope` cost about the same.
- Attached but with the events disabled in JFR, the cost is the same as with no recording at all: turning the events off does not make tracing cheaper, it only removes the 1.6 µs per scope and about 1.4 µs per fork that writing the events adds.
- Most of the cost is per fork: about 2.4 µs more and 1.1 kB more allocation per forked task even with the events off, which is what the instrumentation itself costs. A task that does real work, such as a network call, makes that small.
- A dropped scope costs almost nothing: `exclude.name=**` is within noise of the baseline in time, and about 250 bytes more per scope. `sample.rate=0.1` costs about 1 µs per scope on average: the 10% of scopes it keeps are traced in full, the rest are dropped.
- The agent adds about 0.3 µs to every scope it sees, before any event, and `TracedScope` adds 0.02 µs.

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
