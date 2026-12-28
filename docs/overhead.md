# What tracing costs

scope-tracer is meant to be left on, so this page says what it adds. The numbers come from JMH benchmarks in `scope-tracer-benchmarks`, except those under [Startup](#startup); nothing here is an estimate.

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

## Startup

The agent works before `main`, so it adds a fixed time to every start. Median wall time of a whole JVM, from launch to exit, in milliseconds: "before" is the agent as of commit `59ccff5`, "after" is the same with the recording started beside the instrumentation (#169).

| | plain `main`, before | plain `main`, after | one scope, before | one scope, after |
| --- | ---: | ---: | ---: | ---: |
| no agent | 20 | 20 | 34 | 34 |
| agent | 259 | 261 | 373 | 379 |
| agent, `record` | 395 | 310 | 554 | 465 |
| agent, `record`, and `-XX:StartFlightRecording` | 490 | 409 | 650 | 558 |

Measured with Temurin 27.0.1 on Linux x86_64 (Ubuntu 24.04, 4 virtual cores of an Intel Xeon, 15 GB, a shared cloud machine): 25 runs of each, in random order, after one warm-up run of each. The plain `main` prints one line; the other program opens one scope and forks two tasks. These are not from the machine of the results above, and the two sets cannot be compared.

The table is one session. Over the sessions on an otherwise quiet machine, `record` made a whole start faster by about 20% for the plain `main` (18 to 22%) and by about 15% for the one-scope program (14.0 to 16.1%; the table's 16.1% is the highest).

- Without `record` the agent costs about 240 ms before `main`, and that is not reduced. Nearly all of it is ByteBuddy: loading its roughly 850 classes, reading the advice and building the transformer. It has to be in place before the program can open a scope, and no cheap way to avoid it was found.
- In the table's session, `record` adds about 50 ms on top for the plain `main` and 86 ms for the one-scope program. It used to add about 135 ms and 181 ms. For the plain `main`, nearly all of the earlier cost was the JDK initialising JFR. JFR now starts on a second thread while ByteBuddy installs, and `main` still starts only when both are done. This needs a second core to be free; a busy machine gains less.
- A program that opens a scope pays about 100 ms more at the first `open`, when the scope classes are instrumented. That is after `main` has started.
- The figures with `record` include writing the recording and, for the program with a scope, the HTML report at exit.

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

- The agent's own recording (`record`) while the program runs, and the auto-HTML report at exit on its own.
- The analyzer and the IntelliJ plugin.
