# scope-tracer

[![CI](https://github.com/ionut-banu/scope-tracer/actions/workflows/ci.yml/badge.svg)](https://github.com/ionut-banu/scope-tracer/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/com.ionutbanu/scope-tracer-core.svg?label=maven%20central)](https://central.sonatype.com/artifact/com.ionutbanu/scope-tracer-core)
License: [Apache-2.0](LICENSE)

Visualise Java structured concurrency task trees, lifetimes, and cancellation propagation.

[![A scope-tracer report: one task succeeded, one failed with its exception, and the two siblings it cancelled](docs/img/readme-report.png)](https://ionut-banu.github.io/scope-tracer/gallery/reports/fail-fast.html)

A real report, from the [gallery](https://ionut-banu.github.io/scope-tracer/gallery/): a task failed with `IllegalStateException`, and the scope cancelled the two siblings still running. Click the image to open it live.

**[View a live example report →](https://ionut-banu.github.io/scope-tracer/example/order-processing-report.html)**
(no install needed — an order declined two scopes down, told in steps, a diagram and a clock)<br>
**[The gallery: what each join policy does →](https://ionut-banu.github.io/scope-tracer/gallery/)**
(fail-fast, any-successful, timeout, nested scopes and more, each as a real report)

---

## Quick start

Get a report of your own in one command on JDK 27, with nothing cloned and nothing built. This downloads the agent from the GitHub Release, writes a small program with a succeeding, a failing and a slow task, and runs it under the agent. When it exits there are `trial.jfr` and `trial.html` beside it:

```bash
curl -LO https://github.com/ionut-banu/scope-tracer/releases/download/v0.7.2/scope-tracer-agent-0.7.2-agent.jar

cat > Trial.java <<'EOF'
import java.util.concurrent.StructuredTaskScope;

public class Trial {
    public static void main(String[] args) throws InterruptedException {
        try (var scope = StructuredTaskScope.open()) {
            scope.fork(() -> { Thread.sleep(50); return "profile"; });
            scope.fork(() -> { Thread.sleep(100); throw new IllegalStateException("inventory unavailable"); });
            scope.fork(() -> { Thread.sleep(5_000); return "reviews"; });
            scope.join();
        } catch (Exception e) {
            System.out.println("scope failed: " + e.getCause());
        }
    }
}
EOF

java --enable-preview --source 27 -javaagent:scope-tracer-agent-0.7.2-agent.jar=record=trial.jfr Trial.java
```

It prints two lines on stderr, with absolute paths, around the program's own output:

```text
[scope-tracer] recording to /work/trial.jfr
scope failed: java.lang.IllegalStateException: inventory unavailable
[scope-tracer] HTML report written to /work/trial.html
```

Open `trial.html` in any browser: one task succeeded, one failed with `inventory unavailable`, and one was `cancelled ← #2`, the same shape as the image above. The file is fully self-contained, no server needed. It carries a Content-Security-Policy that allows only its own script (#277), so markup injected through a task or scope name cannot run script.

With [JBang](https://www.jbang.dev/) installed, there is nothing to download or clone: `jbang demo@ionut-banu/scope-tracer` runs a small program with the agent attached and leaves `scope-tracer-demo.jfr` and `scope-tracer-demo.html` in the current directory, and `jbang analyze@ionut-banu/scope-tracer recording.jfr report.html` turns a recording you already have into a report. JBang fetches JDK 27 itself if you have none. The first run asks whether you trust the source it is about to run (the demo's source file, and for `analyze` the released analyzer jar on GitHub); you have to answer it, `1` trusts it once. With no terminal, as on macOS when launched from a GUI, it is a pop-up, and if left unanswered for about 10 seconds JBang trusts the source for that run only.

### Trace your own program

The same `java` line, with your classpath and main class in place of `Trial.java`. Plain `StructuredTaskScope` code is enough, with no source change:

```bash
java --enable-preview -javaagent:scope-tracer-agent-0.7.2-agent.jar=record -cp <your-classpath> com.example.MyApp
```

Without a path, `record` writes `scope-tracer-<pid>-<yyyy_MM_dd_HH_mm_ss>.jfr` and its `.html` report in the working directory (never over an existing file); `record=<path>` names the `.jfr`, and the report lands beside it. The agent jar is also on Maven Central, the same file: `https://repo1.maven.org/maven2/com/ionutbanu/scope-tracer-agent/0.7.2/scope-tracer-agent-0.7.2-agent.jar`. Every agent argument is in [the agent reference](#the-agent).

### A report from a recording you made elsewhere

A `.jfr` from `jcmd <pid> JFR.stop`, from `-XX:StartFlightRecording`, or from the IntelliJ plugin turns into the same report with the analyzer. It needs a JDK 27 and no `--enable-preview`:

```bash
curl -LO https://github.com/ionut-banu/scope-tracer/releases/download/v0.7.2/scope-tracer-analyzer-0.7.2-executable.jar

java -jar scope-tracer-analyzer-0.7.2-executable.jar trial.jfr report.html
```

```text
Report written to /work/report.html
```

The analyzer's options, warnings and exit codes are in [the analyzer reference](#the-analyzer).

For a service running in a pod, see [Tracing a service in Kubernetes](#tracing-a-service-in-kubernetes).

### Requirements

- **JDK 27 or newer** for every scope-tracer jar (`java -version`). On JDK 26 or older the jars fail with `UnsupportedClassVersionError: ... has been compiled by a more recent version of the Java Runtime (class file version 71.0)`. 0.2.0 is the last release for JDK 26.
- **`--enable-preview`** for the program being traced, until JDK 28: `StructuredTaskScope` is a preview API on JDK 27, and without the flag it fails: compiling or running source (`java Trial.java`) stops with `StructuredTaskScope is a preview API and is disabled by default`, and running a class compiled with preview features stops with `Preview features are not enabled for Trial (class file version 71.65535)`. The analyzer needs none.
- **JDK 28 early-access builds with `--enable-preview`:** the agent of 0.5.0 and earlier prints `[scope-tracer] WARN cannot instrument java.util.concurrent.StructuredTaskScopeImpl, the trace will be incomplete: IllegalArgumentException: Unsupported class file version 72.65535` and records only `ScopeOpened`, so the report shows each scope with 0 tasks. Either run without `--enable-preview` (if the program uses no other preview feature), or add `-Dcom.ionutbanu.scopetracer.shaded.net.bytebuddy.validation=false` to the `java` command. Fixed in 0.6.0 (#176). Without the flag, 0.5.0 traces fully on 28 early access.
- **A POSIX shell with `curl`** for the quick start (macOS, Linux, WSL). It is not tested on Windows.
- **Maven 3.9+** only for the `TracedScope` section's build and for [Contributing](#contributing).

---

## What the report shows

A **run** is a scope that no other scope encloses, with every scope nested under it. A recording
with 1 to 12 runs opens on one run, the first that did not succeed:

- **Headline** — what happened: which task failed and with what exception, what was cancelled,
  or which task the scope waited for.
- **Steps** — the run in numbered sentences, in time order: what opened, failed, was cancelled,
  kept running after a cancel, or finished last. **Next** and **Back** go through them one at a time.
- **Diagram** — each task a box, each scope a frame around its tasks, with arrows for which task
  opened a scope, which failure travelled up and which task cancelled the others. A run with more
  than 40 scopes or boxes has the steps and the clock only. The steps are beside the diagram where
  all of it fits, and below it in a narrower window.
- **Clock** — every scope and task as a bar on one time axis, with the step numbers at their
  times. A dashed line marks a cancellation, and the bar of a task that ran on after it is striped.
- **Exact numbers** — a metadata line and a task table for each scope, described below. Click a
  box in the diagram or a row of the clock, or press Enter on it, to land on that task's row.

With more than one run, a strip at the top links to each, with its outcome and duration. **Repeated
scopes** (below) is a closed block at the end.

A recording with more than 12 runs opens on an **overview** instead. Runs whose names differ only
in the number at the end (`checkout-1`, `checkout-2`) are one **kind**. At the top are a search by
name and a table of the kinds, those with problems first. Then, for each kind:

- **How often and how long** — how many runs there were and how they ended, and a chart of their
  durations. A bar opens its slowest run.
- **Shape** — one diagram of what its runs have in common: the scopes, their tasks, how long each
  usually takes, and how often it failed or was cancelled.
- **What sets the time?** — the task that the runs usually wait for last.
- **Did cancelling work?** — whether the tasks stopped when their scope was cancelled, or kept
  running.
- **Runs that went differently** — those that failed the same way, ignored a cancel, hit a deadline,
  hid a failure or were much slower, each a link. **All runs** lists the runs of the kind.
- **Exact numbers** — the statistics of [repeated scopes](#repeated-scopes), described below.

Each run opens in the view described above, with "Previous run" and "Next run" through the list you
came from. Above 2,000 scopes the overview still counts every run, but
[holds 300 of them at most](#the-analyzer).

In both, "Exact numbers" of a run has, for each scope:

- **Metadata line** — owner thread, open time (UTC), total duration, task count, the joiner
  the scope was opened with (`joiner: Joiner.anySuccessfulOrThrow`, or your joiner's class
  name), and, when the
  scope was cancelled, when (`cancelled: +Xms`), why when it was not
  its joiner (`(close() after interrupted join())` when the owner was interrupted in
  `join()`, `(close() before join())` when `close()` came without `join()`), and how long
  `close()` waited after that (`closed Yms later`).
- **Task table** — one row per forked task: task ID, task name (explicit, derived from
  the `Callable` class, or `SimpleClass#method:line` from the call site), thread name,
  fork offset from scope open, duration, and outcome. Failed tasks show the exception
  type. Tasks that opened a nested scope show the child scope name. In all-success scopes
  the slowest task is
  annotated `← critical path +Xms`, unless the recording says that `join()` did not wait for
  it (a deadline, an interrupt, or no `join()`). In a cancelled scope, each task still running at the
  cancellation says how it ended and when: `stopped`, `returned` or `threw +Xms after
  cancel` — a task that swallowed the interrupt and returned reads `returned`, not as an
  ordinary success.
A nested scope is indented beneath the parent task that opened it.

#### Repeated scopes

When a recording holds the same scope more than once (a service handling many requests,
`order-ORD-001` to `order-ORD-500`, or a `fetch` scope nested in each of them), a
**Repeated scopes** section (in an overview, "Exact numbers" of each kind) sums them up per scope
name, with the trailing number dropped: how many there were, how many failed or were cancelled, and their
p50, p95, p99 and max duration; then, for each task (matched across instances by the line
that forked it), its failures and its own percentiles over successful runs, and in what share
of the instances it was the critical path. It answers "which task makes this scope slow, and
how often" without opening hundreds of sections. The numbers describe what is in the
recording: with the agent's `sample.rate` or a package filter, they describe that sample.

---

## `TracedScope`: tracing by wrapping the scope

If you would rather change the source than attach an agent, open a `TracedScope` instead of a `StructuredTaskScope`. It emits the same events, so the report is the same. (Never combine it with the agent in one JVM: every event would be emitted twice.)

### Add the dependency

```xml
<dependency>
  <groupId>com.ionutbanu</groupId>
  <artifactId>scope-tracer-core</artifactId>
  <version>0.7.2</version>
</dependency>
```

`TracedScope` is a preview API on JDK 27, so your own build needs `--enable-preview` and
`--release 27` to compile against it, and `--enable-preview` to run. Without them javac stops
with `... TracedScope.class uses preview features of Java SE 27`. In Maven:

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-compiler-plugin</artifactId>
  <configuration>
    <release>27</release>
    <compilerArgs>
      <arg>--enable-preview</arg>
    </compilerArgs>
  </configuration>
</plugin>
```

With plain `javac`: `javac --enable-preview --release 27 -cp scope-tracer-core-0.7.2.jar ...`.

### Open a `TracedScope` instead of a `StructuredTaskScope`

`TracedScope` mirrors JDK 27's `StructuredTaskScope`: the same type parameters, the same
`open` factories, `fork`, `join` and `close`. The differences are the entry point,
`TracedScope.open("name", ...)` with the scope's name as the first argument (there is no
constructor), and the JFR events it emits. `join()` throws what the plain scope's throws:
`ExecutionException` for the default joiner, with the failed task's exception as its cause.

```java
import com.ionutbanu.scopetracer.core.TracedScope;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope.Subtask;

Checkout checkout(Cart cart) throws ExecutionException, InterruptedException {
    try (var scope = TracedScope.open("checkout-flow")) {
        Subtask<Quote>       pricing   = scope.fork(() -> pricingService.quote(cart));
        Subtask<Reservation> inventory = scope.fork(() -> inventoryService.reserve(cart));
        scope.join();
        return new Checkout(pricing.get(), inventory.get());
    }
}
```

`TracedScope` emits seven JFR events at every lifecycle moment (scope opened/closed, task
forked/succeeded/failed/cancelled, and the scope cancelled: by its joiner, or by `close()`
after an interrupted `join()` that was not tried again, or without one). "Scope closed" says
what `join()` did: returned, threw and which exception class, was interrupted or never called,
and whether it found the scope's deadline passed. No other
configuration is required.

### Run under a JFR recording, then the analyzer

```bash
java --enable-preview \
     -XX:StartFlightRecording=filename=myapp.jfr,dumponexit=true \
     -cp <your-classpath> \
     com.example.MyApp

curl -LO https://github.com/ionut-banu/scope-tracer/releases/download/v0.7.2/scope-tracer-analyzer-0.7.2-executable.jar
java -jar scope-tracer-analyzer-0.7.2-executable.jar myapp.jfr report.html
```

Put your own classpath (including `scope-tracer-core-0.7.2.jar`, from Maven Central or your build) where `<your-classpath>` is, and your main class where `com.example.MyApp` is. Nothing writes a report at exit with `TracedScope`: the recording is only the `.jfr`, and the analyzer turns it into `report.html`, which you open in any browser. See [the analyzer reference](#the-analyzer) for its output, warnings and exit codes.

---

## IntelliJ plugin

`scope-tracer-plugin/` opens a recording inside IntelliJ IDEA: Tools → **Open .jfr Recording (Scope Tracer)…** loads a `.jfr` file into the **Scope Tracer** tool window. Its **Timeline** view, shown first, is the same HTML report the analyzer writes (for a few runs the headline, steps, diagram and clock, for many the overview, from which each run opens), in the IDE's embedded browser; clicking a task there, its box, its bar or its table row, jumps to the `fork` call that created it. Its **What to Look At** view lists what went differently, one row per finding of the analyzer: runs that failed the same way, tasks that ignored a cancel, deadlines reached, failures `join()` did not throw, runs not shown finishing, and, muted, the slowest runs and those that got their answer although a task failed. The number in its name counts the problems. Double-clicking a row that names its source, or Enter, goes to the `fork` call, and **Show Run in Timeline** opens a run that shows the finding, when the report holds one. Its **Tasks** view is a table of every task, where double-clicking a task goes to its `fork` call too; when the recording has scopes that occur more than once, a **Repeated scopes** block above that table shows the same numbers as the report's "Repeated scopes" section (instances, outcomes, duration percentiles and critical-path share, per scope key and per task). **Open in Browser** opens the report in your system browser. Without the IDE's embedded browser (JCEF, which is on by default) there is no Timeline: What to Look At and Tasks are shown, and Open in Browser still works. Install it from Settings → Plugins → Marketplace by searching for "Scope Tracer", or from its [Marketplace page](https://plugins.jetbrains.com/plugin/36628-scope-tracer). To build it yourself, see [Building the plugin](#building-the-plugin).

It needs IntelliJ IDEA 2026.3 or later, the first release that can open a JDK 27 project. The IDE itself runs on JBR 25, which cannot load the analyzer's Java 27 classes, so the plugin runs the bundled analyzer as a subprocess on a JDK 27 or newer that the IDE already knows: the JDK chosen on Settings → Tools → Scope Tracer if you chose one, otherwise the traced run's own JDK, the project SDK, or the newest JDK 27+ registered in Project Structure → SDKs. If there is none it says so, links to that settings page and offers **Download JDK…**, which opens IntelliJ's own JDK download dialog: pick version 27 or newer, wait for the download and run the action again. Nothing is downloaded unless you do that, and the plugin never asks for a path. If it was a "Run with Scope Tracer" that found no JDK, its recordings are kept and the message says where, so you can open them afterwards. To trace your own code from the IDE, select a Java application, JUnit, TestNG or Gradle run configuration and use Tools → **Run with Scope Tracer**: the plugin adds the agent, `--enable-preview` and a JFR recording to that run and opens the result when the run ends (the run configuration needs a JDK 27). For tests, the same item, `Run '<name>' with Scope Tracer`, is also in the run gutter icon's menu and the editor's context menu on a test class or method. Each JVM of the run writes its own recording, so tests that fork JVMs give one trace per JVM, each in its own tab of the tool window, and the next run of the same configuration replaces those tabs; recordings of different JVMs are never merged. A Gradle run configuration, including the one the test gutter makes in a project whose tests Gradle runs, runs through Gradle as usual: the plugin adds a temporary init script, deleted after the run, that gives every test JVM of its `Test` tasks the agent and its own recording. A `Test` task whose JDK is older than 27, or whose own JVM arguments already attach the agent or start a JFR recording, runs untraced, and a notice names it; nothing else in the build changes, except that a traced `Test` task always runs and is never taken from the build cache. Maven `mvn test` configurations are not traced yet. If IntelliJ hands an application run to Gradle or Maven (Settings → Build Tools → Gradle → "Build and run using", or Maven's "Delegate IDE build/run actions to Maven"), the program still runs but is not traced, and a notice names the setting to change. Do not run code that uses `TracedScope` this way: the plugin attaches the agent, and with both in one JVM every event is recorded twice. You can also open a `.jfr` you recorded yourself (see "A report from a recording you made elsewhere" in the quick start, and the agent and `TracedScope` sections).

---

## Tracing a service in Kubernetes

Add the agent to the pod once, then capture windows of activity with `jcmd` whenever you need them. This works for any Java service on JDK 27; `<pod>` and `<container>` below are yours; in a pod with more than one container, add `-c <container>` to `kubectl exec`, `cp` and `logs`. Attaching to a pod that is already running, without restarting it, is not supported yet ([#37](https://github.com/ionut-banu/scope-tracer/issues/37)).

### Add the agent

Copy the released agent jar into the image (or mount it from a volume at the same path), leaving the `ENTRYPOINT` as it is:

```dockerfile
COPY scope-tracer-agent-0.7.2-agent.jar /agent/scope-tracer-agent-0.7.2-agent.jar
```

and pass it to the JVM in the pod spec:

```yaml
env:
  - name: JAVA_TOOL_OPTIONS
    value: "--enable-preview -javaagent:/agent/scope-tracer-agent-0.7.2-agent.jar"
```

This `env` entry replaces a `JAVA_TOOL_OPTIONS` that the image already sets, so repeat the image's value in it. A Spring Boot fat jar run with `java -jar` needed nothing else.

### Capture a window

```bash
kubectl exec <pod> -- env -u JAVA_TOOL_OPTIONS jcmd 1 JFR.start name=trace filename=/tmp/trace.jfr
# ... let the requests you care about run ...
kubectl exec <pod> -- env -u JAVA_TOOL_OPTIONS jcmd 1 JFR.stop name=trace
kubectl logs <pod> | grep 'HTML report written'
```

`jcmd` is a Java program and picks up `JAVA_TOOL_OPTIONS`. From 0.8.0 a JDK tool does not start the agent's recording, so `jcmd` cannot replace a `record=<file>` recording this way. The commands above still unset the variable, because with a 0.7.x agent, or with `-XX:StartFlightRecording=filename=` in the variable, a tool can still replace the file. Any other JVM that shares a `record=<file>` path still replaces it ([#369](https://github.com/ionut-banu/scope-tracer/issues/369)).

The report is written in the background after `JFR.stop` returns. Once the log shows a new `[scope-tracer] HTML report written to /tmp/trace.html`, copy both files and open the `.jfr` with the [analyzer](#a-report-from-a-recording-you-made-elsewhere) or the [IntelliJ plugin](#intellij-plugin):

```bash
kubectl cp <pod>:/tmp/trace.jfr trace.jfr
kubectl cp <pod>:/tmp/trace.html trace.html
java -jar scope-tracer-analyzer-0.7.2-executable.jar trace.jfr report.html
```

A window leaves out a scope opened before `JFR.start` (the analyzer warns about events with no `ScopeOpened`), and shows a scope still open at `JFR.stop` as incomplete. Start and stop can be repeated without restarting the pod. The agent is not free between captures: its instrumentation costs about the same with no recording as with one whose events are off ([figures](docs/overhead.md)).

Code that uses [`TracedScope`](#tracedscope-tracing-by-wrapping-the-scope) needs no agent: put only `--enable-preview` in `JAVA_TOOL_OPTIONS` and use the same `jcmd` commands. There is no `.html` to copy; the analyzer makes the report.

### Record from startup instead

The agent can run its own recording from the start, here keeping at most the last hour or 100 MB:

```yaml
env:
  - name: JAVA_TOOL_OPTIONS
    value: "--enable-preview -javaagent:/agent/scope-tracer-agent-0.7.2-agent.jar=record=/recordings,maxsize=100MB,maxage=1h"
volumeMounts:
  - name: recordings
    mountPath: /recordings
```

```yaml
volumes:
  - name: recordings
    emptyDir: {}
```

The `.jfr` stays empty while the JVM runs: it is written only when the JVM exits normally or on `kubectl exec <pod> -- env -u JAVA_TOOL_OPTIONS jcmd 1 JFR.stop name=scope-tracer`, so `kubectl cp` from a running pod without either gets an empty file. From 0.8.0 `jcmd`, like every JDK tool, does not start the agent's recording; with a 0.7.x agent, or with `-XX:StartFlightRecording=filename=` in `JAVA_TOOL_OPTIONS`, a tool can still replace the file and the variable must be unset, as `env -u` does here. Any other JVM that shares a `record=<file>` path still replaces it ([#369](https://github.com/ionut-banu/scope-tracer/issues/369)). Without `jcmd`, stop the JVM normally (`SIGTERM`, not `SIGKILL`); Kubernetes restarts the container, the volume keeps the files, and you copy them afterwards. `kill 1` stops the JVM only when Java is pid 1:

```bash
kubectl exec <pod> -- kill 1
kubectl cp <pod>:/recordings recordings
```

Keep the path a directory: every run then gets its own file name, whereas `record=<file>` is emptied when the restarted JVM starts. The copy also holds the new run's still empty `.jfr`. An `emptyDir` survives a container restart, but a pod that is deleted or replaced (`kubectl delete pod`, a rollout) loses it; a `persistentVolumeClaim` in its place kept the files across `kubectl delete pod`.

### When it does not go to plan

- **No `jcmd` in the image** (slim JRE, or `jlink` without `jdk.jcmd`): use `record`, or run `kubectl debug -it <pod> --image=eclipse-temurin:27 --target=<container> --profile=general -- bash` and in that shell run `jcmd 1 JFR.start name=trace filename=/tmp/trace.jfr`, then `jcmd 1 JFR.stop name=trace` (the variable is not set there; the files are written in the service's container). With the default profile it could not attach when the service's container set a non-root `runAsUser`.
- **No `tar` in the image**, which `kubectl cp` needs: `kubectl exec <pod> -- cat /tmp/trace.jfr > trace.jfr`, and the same for the `.html`. A distroless image has no `cat` (or `env`) either: run `kubectl debug <pod> --image=eclipse-temurin:27 --target=<container> --profile=general -c dbg -- sleep 600`, then use `kubectl exec <pod> -c dbg -- jcmd ...` and `kubectl exec <pod> -c dbg -- cat /proc/1/root/tmp/trace.jfr > trace.jfr`.
- **Java is not pid 1** (a shell script started it): find its pid with `kubectl exec <pod> -- env -u JAVA_TOOL_OPTIONS jcmd -l` and use it in place of `1`.
- **Read-only root filesystem**: mount a writable `emptyDir` at `/tmp`. `jcmd` and JFR need it, not only the recording (Spring Boot's Tomcat does not start without it either).
- **The pod restarts or is evicted before you copy the file**: the recording is lost unless it is on a volume that outlives it.

---

## Reference

### The agent

Don't want to change source code? Use the agent. It instruments `StructuredTaskScope` at the bytecode level — any JDK 27+ application is traced without touching its source.

One flag is enough: with the `record` argument the agent starts a JFR recording of its own, and when the program exits it writes the `.jfr` and an HTML report next to it.

```bash
java --enable-preview \
     -javaagent:scope-tracer-agent-0.7.2-agent.jar=record \
     -cp <your-classpath> \
     com.example.MyApp
```

```text
[scope-tracer] recording to /work/scope-tracer-4242-2026_11_14_10_30_00.jfr
... your program's own output ...
[scope-tracer] HTML report written to /work/scope-tracer-4242-2026_11_14_10_30_00.html
```

The agent's lines go to stderr, prefixed `[scope-tracer]`; nothing is added to stdout. The
recording is named `scope-tracer`, holds only scope-tracer events and is capped at 250 MB.
`jcmd <pid> JFR.stop name=scope-tracer` writes both files at once instead of at exit.

A recording you start yourself gets its report at exit too, the same as one stopped with
`jcmd <pid> JFR.stop`:

```bash
java --enable-preview \
     -javaagent:scope-tracer-agent-0.7.2-agent.jar \
     -XX:StartFlightRecording=filename=myapp.jfr,dumponexit=true \
     -cp <your-classpath> \
     com.example.MyApp
# leaves myapp.jfr and myapp.html
```

The report is written while the JVM shuts down, so a large recording delays exit (about 3 s
for 10,000 scopes, measured on a laptop; the parse is most of it). A recording of more than 2,000
scopes and 12 runs gets a report that holds 300 of its runs at most (see
[the analyzer](#the-analyzer)); the `.jfr` holds everything.
`html=false` turns it off. A JVM killed outright
(`kill -9`, `Runtime.halt`) runs no shutdown hooks and gets no report; JFR leaves an empty
`.jfr` at the recording's path, and never a half-written report.

A report started by `jcmd <pid> JFR.stop` or `Recording.stop()` is written on a background thread,
so the stop returns at once. A program that exits right after the stop waits for the report still
being written.

| Argument | Meaning |
|----------|---------|
| `record` | Start the agent's own recording: `scope-tracer-<pid>-<yyyy_MM_dd_HH_mm_ss>.jfr` in the working directory, never written over an existing file. No effect in a JDK tool (module `jdk.*` or `java.*`). |
| `record=<path>` | The same, written to `<path>` (parent directories created, an existing file replaced). An existing directory means the default file name in it. `record=true` is `record`; `record=false` turns the recording off, as if the argument were absent (a file called `true` or `false` is `record=./true`). No effect in a JDK tool (module `jdk.*` or `java.*`). |
| `maxsize=<size>` | Cap the agent's own recording at this size, in JFR's syntax: `250MB`, `512k`, `1g`, a bare number is bytes. Default `250MB`. Past the cap JFR drops the oldest data. `maxsize=0` is rejected (it is JFR's "unlimited"). |
| `maxage=<duration>` | Keep only this much time of the agent's own recording, in JFR's syntax with a required unit: `ns us ms s m h d`, e.g. `1h`, `30m`. Default: no age limit. With both, whichever is reached first applies. |
| `html=false` | No HTML report, neither on `JFR.stop` nor at exit. `html` and `html=true` keep it. |
| `verbose` | Print every instrumented class and why an auto-HTML report was skipped (`verbose=false`, the default, prints neither, and beats `-Dscopetracer.agent.verbose=true`). |
| `output.dir=<path>` | Write the report to this directory (created if missing) instead of beside the `.jfr`. |
| `output.suffix=<ext>` | Report file suffix in place of `.jfr` (default `.html`). |
| `min.scopes=<N>` | No report for a recording with fewer than N scopes. |

Arguments are comma-separated: `-javaagent:...agent.jar=record,html=false`. A long-running service can bound its recording: `record,maxsize=100MB,maxage=1h`. `maxsize` and `maxage` apply only to the recording `record` starts. Without `record` they print one warning and change nothing: a recording of your own (`-XX:StartFlightRecording`, `jcmd <pid> JFR.start`) keeps its own `maxsize` and `maxage`, and `JFR.stop` and the report at exit work as before. A malformed, zero, negative or too large value prints one warning and keeps the default. If the `record`
location cannot be written, the agent prints one warning and runs without its own recording;
the program is still traced into any other recording.

A mistyped argument is never silent. An unknown key (`recrod`, `RECORD`: keys are case-sensitive),
a value with no key (`=x`), a `record`, `html` or `verbose` value that is not `true` or `false`
(ignoring case), a key that needs a value and has none (`output.dir=`), `min.scopes` below 1,
and `sample.rate` outside 0.0-1.0 or `NaN` each print one `[scope-tracer] WARN` line naming the
argument (the unknown-key line lists the known keys), and the agent carries on with the other
arguments. The JVM always starts and the program is unchanged. Out-of-range numbers are
clamped as before, and an `html` or `verbose` value that is not a boolean keeps the default.

If the agent cannot instrument `StructuredTaskScope` or `StructuredTaskScopeImpl` (ByteBuddy
reports an error transforming it, as a JDK that changed these classes could cause), it prints
one `[scope-tracer] WARN cannot instrument <class>, the trace will be incomplete: <reason>`
line per class, with or without `verbose`, and the program runs unchanged. The same line, at
most once per class, is printed when one of these classes loads but an instrumented method is
no longer found in it (`no method matched the constructor (Joiner, ThreadFactory, String)`), or
when `StructuredTaskScope.open` returns a class other than `StructuredTaskScopeImpl` (a JDK that
renamed it). A JDK change that keeps every instrumented method but changes what it does can
still give an incomplete trace with no line. The `<reason>` of
this line and of every other `WARN` that names an exception includes the exception's causes
(`IllegalStateException: Could not install class file transformer; caused by
UnsupportedOperationException: ...`), at most four entries, each cut at 1,000 characters.
Every path, argument value and message in a `WARN` line is escaped as the analyzer's are: a
line feed shows as `\n`, and a backslash as `\\`, so a Windows path reads `C:\\Users\\me\\x.jfr`.

Running `record` together with `-XX:StartFlightRecording` gives two recordings and two
reports. JFR shares its buffers between running recordings, so each file then also holds the
other's events: the agent's file gets the JDK events of the `-XX` recording, and the `-XX`
file gets the scope-tracer events whatever its own settings say.

With `TracedScope` (no agent attached) nothing writes a report at exit: the recording is
only the `.jfr`, and [the analyzer](#the-analyzer) turns it into the report.

The agent:
- Uses the name supplied to `Configuration.withName("my-scope")` when set (for example
  `StructuredTaskScope.open(cfg -> cfg.withName("my-scope"))`). When no name is configured
  the name is derived from the call-site stack frame (format: `SimpleClassName#methodName`).
- Emits the same seven JFR events as `TracedScope`, so the analyzer pipeline is identical.
- **Do not** combine with `TracedScope` — each scope would emit duplicate events.

**Known JDK limitation.** On JDK 26 and later (reported to OpenJDK; no bug ID yet), a JVM that receives SIGTERM while the agent is installing itself, roughly the first 200 ms of its life, may never exit and has to be stopped with `kill -9`. This is a JDK bug in the shutdown path, not something the agent does to your program: any agent that loads many classes in `premain` triggers it, and a reproducer with no scope-tracer code did not hang on JDK 21 (the agent itself needs JDK 27). A signal sent later exits normally. Start the JVM, wait until it has printed its first output, then stop it. SIGINT and SIGHUP were not measured.

### Capture filters & sampling

For production deployments where you don't want to capture every scope, the agent accepts
filter and sampling arguments. Filtered or sampled-out scopes produce **zero** JFR events
for their entire lifetime — no open, no fork, no completion, no close.

| Argument | Meaning |
|----------|---------|
| `include.name=<glob>` | Only capture scopes whose name matches the glob. |
| `exclude.name=<glob>` | Drop scopes whose name matches. Exclude wins over include. |
| `include.package=<glob>` | Only capture scopes opened from a class in a matching package. Fails closed when the stack walk yields no user frame. |
| `exclude.package=<glob>` | Drop scopes opened from a class in a matching package. |
| `sample.rate=<0.0-1.0>` | Capture only this fraction of scopes that survive include/exclude. `1.0` (default) keeps all; `0.0` drops everything; `0.01` keeps ~1%. |

Globs support `*`, `**` (both equivalent to `.*`: any characters, dots included) and `?` (one
character). The whole name must match, and patterns are **not** path-segment aware: `com.acme.*`
matches both `com.acme.foo` and `com.acme.foo.bar`.

The package glob is matched against the whole package name:

| `include.package=` | Takes |
|--------------------|-------|
| `com.acme.checkout*` | `com.acme.checkout`, its sub-packages, and also a sibling such as `com.acme.checkoutx` |
| `com.acme.**` (same as `com.acme.*`) | everything under `com.acme.`, not `com.acme` itself |
| `com.acme.checkout.**` | the sub-packages of `com.acme.checkout`, not `com.acme.checkout` itself |
| `com.acme.checkout` | that one package only |

No single value means "this package and everything below it". Give the key twice instead:
`include.package=com.acme.checkout,include.package=com.acme.checkout.**` takes `com.acme.checkout`
and its sub-packages but not `com.acme.checkoutx`. A repeated `include.package` or
`exclude.package` adds to the earlier ones (a scope matches if any of them does); the other keys
still keep the last value. `exclude.package=com.acme.checkout*` drops `com.acme.checkoutx` too.

Example — trace the checkout packages (and `com.acme.checkoutx`) at a 10% sample rate (quote the agent argument so
the shell does not expand the `*`):

```bash
java --enable-preview \
     "-javaagent:scope-tracer-agent-0.7.2-agent.jar=include.package=com.acme.checkout*,sample.rate=0.1" \
     -XX:StartFlightRecording=filename=checkout.jfr,dumponexit=true \
     -cp <your-classpath> com.acme.Main
```

Replace `<your-classpath>` and `com.acme.Main` with your own classpath and main class.

> **Note:** The agent jar is self-bootstrapped via `Boot-Class-Path` in its manifest. No
> extra JVM flags are needed for the bootstrap classloader setup. The jar can be renamed
> or copied (`COPY ... /agent.jar` in a Dockerfile, say): under another name the agent adds
> the jar to the bootstrap class path itself and says so in one `[scope-tracer]` line. The
> JVM then prints a warning of its own, `Sharing is only supported for boot loader classes
> because bootstrap classpath has been appended`, which only means class-data sharing is
> off for the application's classes. Keeping the original name
> (`scope-tracer-agent-<v>-agent.jar`), or adding `-Xbootclasspath/a:<path to the jar>`
> beside `-javaagent`, avoids it. A scope-tracer jar also on `-cp` (the thin jar, say) does
> not replace a renamed agent jar: the agent names the one it ignores in a second
> `[scope-tracer]` line. When the renamed jar is itself reachable from `-cp` together with
> another scope-tracer jar, directly or through a jar's manifest `Class-Path`, the agent
> cannot tell which is its own: it traces nothing and one `WARN not tracing` line names both
> jars and the fix. It compares jars by real path, so the agent jar listed under another path
> to the same file (`/tmp` against `/private/tmp`) also refuses, although the JVM would have
> added it. A renamed jar beside a *different* file with the original name (an older build) has
> the JVM load the agent from that file instead; the agent then traces nothing and one
> `WARN not tracing` line names both files. Remove the other file or replace it with a copy
> of the renamed one.

### The analyzer

`scope-tracer-analyzer-0.7.2-executable.jar` is a self-contained fat-jar, attached to every GitHub Release (and on Maven Central under `com/ionutbanu/scope-tracer-analyzer/0.7.2/`). It bundles all runtime dependencies, so no classpath assembly is needed, and it needs a JDK 27 but no `--enable-preview`:

```bash
java -jar scope-tracer-analyzer-0.7.2-executable.jar myapp.jfr report.html
```

On success it prints one line on stdout and nothing else (a path that contains a control
character or another character that would split the line is shown escaped, as below; any other
path is printed as it is):

```text
Report written to /home/me/myapp/report.html
```

Errors and warnings go to stderr, one line each, with control characters and backslashes in
paths and messages escaped (a line feed shows as `\n`, a backslash as `\\`) and messages cut at
1,000 characters. A warning is one line starting `analyzer: warning:`,
printed after the report is written, and the exit code stays 0. A recording with scopes gets
up to two warnings about missing or unfinished events. The first says events are missing: tasks with no completion event in a scope that
closed (drawn as incomplete), completion events with no `TaskForked`, and scopes with no
`ScopeOpened` (both left out of the report; a scope opened before the recording started has no
`ScopeOpened` either). The second says scopes had not finished: scopes with no close event and
their tasks with no completion event, drawn as incomplete (they were still running when the
recording was written, or JFR dropped their events — see
[JFR buffer tuning](docs/jfr-events.md#high-volume-recordings-jfr-buffer-tuning)). A recording
without scopes gets one of two others: it holds no scope-tracer events at all, which usually
means the program ran without the agent or `TracedScope`, or the recording did not enable
`com.ionutbanu.scopetracer.*`; or its scope-tracer events have no `ScopeOpened` to belong to,
usually because it started after those scopes were opened.

The HTML report says the same at the top, with counts, and keeps two things apart: events
missing from the recording although their scope finished (a task with no completion in a closed
scope, a completion with no `TaskForked`, events of a scope with no `ScopeOpened`, which the
report leaves out), and scopes that had not finished when the recording was written (still
running, as in a dump of a running program, or their end events dropped). A recording with
nothing missing has no notice. The plugin's "Tasks" view shows the same counts above its table.

If computing these warnings itself fails, after the report is written, one line
`analyzer: warning: could not check <input> for problems: <reason>` is printed instead, the
reason being the exception's simple name, message and causes, and the exit code is still 0. No
recording is known to cause this.

Exit codes:

| Code | Meaning |
| --- | --- |
| 0 | success (warnings do not change it) |
| 1 | wrong arguments, usage on stderr |
| 2 | a file or directory was not found: the input, or the directory the output goes in |
| 3 | an I/O error reading or writing: input that is not a JFR recording or is cut short in its header, an input that is a directory, an output that cannot be written |
| 4 | the JFR parser threw on content it had started to read, such as a recording cut short inside a chunk |

A script can test zero versus non-zero, or 3 and 4 for "the recording could not be read":
which of the two a damaged recording gets depends on where the damage is. These exit codes
are stable from 0.4.0; a later change to any code is listed in the CHANGELOG under "Changed".

Pass `--format=json` to write the parsed trace as JSON instead of an
HTML report (schema documented in `TraceModelJson`'s Javadoc) — intended for external
tools, such as an IDE plugin, that want the parsed trace without loading any scope-tracer
classes in-process:

```bash

java -jar scope-tracer-analyzer-0.7.2-executable.jar \
     myapp.jfr trace.json --format=json
```

Pass `--verbose` to see the analyzer's own diagnostics on stderr: its log lines at DEBUG and
up (with level and logger name, including one summary line per parse with the events read by
type, the scopes and tasks found and the time taken), and a stack trace when it exits 3 or 4.
Without it they are hidden, whatever `logback.*` system properties are set and whatever `logback.xml` or
`logback-test.xml` is on the class path. Options may come
before, between or after the two file arguments; an input path that starts with `-` is written
`./-x.jfr`:

```text
Usage: analyzer <input.jfr> <output> [--format=json] [--slow-cancel=<duration>] [--max-scopes=<n>|unlimited] [--verbose]
```

Pass `--slow-cancel=<duration>` to change when a task is called out for having kept running
after its scope was cancelled. The duration is in JFR's syntax (`500ms`, `2s`, `1m`; units
`ns us ms s m h d`, required); the default is 100 ms. A task that ran longer than that after
the cancellation gets a `slow` marker in the report, and the analyzer prints one more
`analyzer: warning:` line on stderr naming the slowest. A task with no completion event in a
cancelled scope that was never closed, as in a recording dumped from a stuck process, is shown as
`still running at least +X after cancel`, measured to the last event in the recording. With
`--format=json` the option also sets the threshold of the JSON's findings, written there as
`slowCancelNanos`. The exit code never changes.

A report of 1 to 12 runs draws every scope. One run of 1,000 tasks makes a 1.1 MB file, one of
20,000 tasks 21 MB, and one of 2,000 scopes 10.5 MB. An overview takes about 8.5 KB a scope: a
recording of 1,700 scopes in 1,100 runs makes 14.4 MB.
Above 2,000 scopes (nested ones included) an overview is condensed: it still counts every run, but
holds only up to 200 of those with a problem and the 100 slowest others, taken in turn from each
kind, and has no embedded trace or "Export JSON" button. The file then depends mostly on how large
those runs are and how many kinds there are: 2.9 MB for a recording of 2,270 scopes in 1,474 runs,
18.5 MB for 400 runs of 50 scopes. When it leaves runs out, a notice in the report and one
`analyzer: warning:` line say how many it holds. `--max-scopes=<n>` moves the limit (a whole number
of 1 or more, no leading zero) and `--max-scopes=unlimited` removes it; `--format=json` always holds
every scope. The limit changes nothing for 12 runs or fewer. The agent's report at exit, and the
plugin's Timeline, use the 2,000 limit.

Or use the programmatic API (put the `scope-tracer-analyzer` jar on the classpath). The
analyzer logs through SLF4J and brings no binding: your application's own decides where its
lines go.

```java
import com.ionutbanu.scopetracer.analyzer.HtmlRenderer;
import com.ionutbanu.scopetracer.analyzer.JfrParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

void writeReport() throws IOException {
    var model = JfrParser.parse(Path.of("myapp.jfr"));
    String html = HtmlRenderer.render(model);
    Files.writeString(Path.of("report.html"), html);
}
```

### JFR event schema

The seven events emitted by `TracedScope` and the agent are documented in
[docs/jfr-events.md](docs/jfr-events.md). That file lists every field, its type, and
when each event is emitted — useful when writing custom consumers of the raw `.jfr` file.

---

## Contributing

See [_docs/spec.md](_docs/spec.md) for architecture details, [AGENTS.md](AGENTS.md) for coding
conventions, and [CONTRIBUTING.md](CONTRIBUTING.md) for contributor
guidelines.

### Building from source

```bash
git clone <repo-url>
cd scope-tracer
mvn -q verify        # compile, test, style check
mvn spotless:apply   # auto-fix formatting if needed (the plugin: ./gradlew spotlessApply)
```

### Demos

Nine runnable examples, and the gallery generator, are included in `scope-tracer-demos`, next to a tenth, JBang-only one that needs no clone:

| Demo | What it shows |
|------|--------------|
| `ParallelFetchDemo` | Happy path — three tasks run in parallel, all succeed |
| `FailFastDemo` | Cancellation — one task fails, its sibling is interrupted |
| `NestedScopesDemo` | Nesting — a task inside the outer scope opens an inner scope |
| `AgentDemo` | Zero-code-change — plain `StructuredTaskScope`, traced by the agent |
| `LiveServiceDemo` | On-demand monitoring — long-running service; use `jcmd` to turn tracing on/off without restarting |
| `OrderProcessingDemo` | Multi-level nesting — e-commerce pipeline with payment and inventory sub-scopes; fraud failures; critical-path highlighting |
| `ManyRunsDemo` | A report of many runs — a shop that serves 64 requests of three kinds; declined payments, a task that ignores its cancel, a deadline and a race between suppliers |
| `LiveOrderProcessingDemo` | Live version of `OrderProcessingDemo` — runs until Ctrl+C; use `jcmd` to capture windows of the nested pipeline |
| `FilteringDemo` | The agent's capture filters and sampling — opens five kinds of scope (one of them ten times); the `include.name`, `exclude.name`, `include.package`, `exclude.package` and `sample.rate` arguments decide which reach the report |
| `ScopeTracerDemo` | Cancellation and nesting under the agent, with no clone or build: `jbang demo@ionut-banu/scope-tracer` (see the quick start); the source is `scope-tracer-demos/jbang/ScopeTracerDemo.java`, not part of the `mvn` demos below |
| `GalleryMain` | Not an example but the generator of the [gallery](https://ionut-banu.github.io/scope-tracer/gallery/): records one scenario per join policy, and `ManyRunsDemo`, under `TracedScope` and writes the page and its ten reports into `docs/` (see below) |

Seven demos write a `.jfr` and an `.html` file to `target/` and exit: `ParallelFetchDemo`,
`FailFastDemo`, `NestedScopesDemo`, `OrderProcessingDemo`, `ManyRunsDemo`, `AgentDemo` and
`FilteringDemo`.
The two live demos, `LiveServiceDemo` and `LiveOrderProcessingDemo`, run until Ctrl+C and print
ready-to-paste `jcmd` commands at startup. `AgentDemo`, `FilteringDemo` and the live demos use
plain `StructuredTaskScope` and need the agent (without it nothing is recorded); the others
use `TracedScope`.

**Run a demo:**

```bash
mvn -q -DskipTests package
VERSION=$(mvn help:evaluate -Dexpression=project.version -q -DforceStdout)
mvn -pl scope-tracer-demos -am -q -DskipTests package dependency:build-classpath -Dmdep.outputFile=/tmp/scope-tracer-cp.txt
CP=$(cat /tmp/scope-tracer-cp.txt)
JARS="scope-tracer-core/target/scope-tracer-core-${VERSION}.jar:\
scope-tracer-analyzer/target/scope-tracer-analyzer-${VERSION}.jar:\
scope-tracer-demos/target/scope-tracer-demos-${VERSION}.jar:$CP"

java --enable-preview -cp "$JARS" com.ionutbanu.scopetracer.demos.ParallelFetchDemo
java --enable-preview -cp "$JARS" com.ionutbanu.scopetracer.demos.FailFastDemo
java --enable-preview -cp "$JARS" com.ionutbanu.scopetracer.demos.NestedScopesDemo

# AgentDemo uses the agent — no TracedScope in source
java --enable-preview \
     -javaagent:scope-tracer-agent/target/scope-tracer-agent-${VERSION}-agent.jar \
     -cp "$JARS" com.ionutbanu.scopetracer.demos.AgentDemo

# OrderProcessingDemo — multi-level nesting; writes .jfr and .html then exits
java --enable-preview -cp "$JARS" com.ionutbanu.scopetracer.demos.OrderProcessingDemo

# ManyRunsDemo — 64 requests in about 8 s; its report opens on the overview
java --enable-preview -cp "$JARS" com.ionutbanu.scopetracer.demos.ManyRunsDemo

# LiveServiceDemo — long-running; copy the jcmd commands it prints, then Ctrl+C to stop
java --enable-preview \
     -javaagent:scope-tracer-agent/target/scope-tracer-agent-${VERSION}-agent.jar \
     -cp "$JARS" com.ionutbanu.scopetracer.demos.LiveServiceDemo

# LiveOrderProcessingDemo — live nested pipeline; copy the jcmd commands it prints, then Ctrl+C to stop
java --enable-preview \
     -javaagent:scope-tracer-agent/target/scope-tracer-agent-${VERSION}-agent.jar \
     -cp "$JARS" com.ionutbanu.scopetracer.demos.LiveOrderProcessingDemo

# FilteringDemo — the agent's filters; baseline first (all five scope names appear), then only *-flow
java --enable-preview \
     -javaagent:scope-tracer-agent/target/scope-tracer-agent-${VERSION}-agent.jar \
     -cp "$JARS" com.ionutbanu.scopetracer.demos.FilteringDemo
java --enable-preview \
     "-javaagent:scope-tracer-agent/target/scope-tracer-agent-${VERSION}-agent.jar=include.name=*-flow" \
     -cp "$JARS" com.ionutbanu.scopetracer.demos.FilteringDemo
```

The other scenarios are in `FilteringDemo`'s Javadoc.

**Regenerate the gallery** (from the repository root, with `$JARS` set as above): one command rewrites
`docs/gallery/index.html`, the nine reports in `docs/gallery/reports/` and
`docs/example/order-processing-report.html`; `--check` writes nothing and exits 1 when what is
committed no longer matches what the JDK and the renderer produce. Never run it with the agent:

```bash
java --enable-preview -cp "$JARS" com.ionutbanu.scopetracer.demos.GalleryMain
java --enable-preview -cp "$JARS" com.ionutbanu.scopetracer.demos.GalleryMain --check
```

**Using LiveServiceDemo** (in a second terminal while the service is running):

```bash
# capture a window of activity
jcmd <pid> JFR.start name=trace filename=/tmp/scope-trace.jfr

# ... wait for a few orders to process ...

# stop and dump
jcmd <pid> JFR.stop name=trace

# analyze
VERSION=$(mvn help:evaluate -Dexpression=project.version -q -DforceStdout)
java -jar scope-tracer-analyzer/target/scope-tracer-analyzer-${VERSION}-executable.jar \
     /tmp/scope-trace.jfr /tmp/report.html
open /tmp/report.html
```

You can repeat `JFR.start` / `JFR.stop` as many times as you like without restarting the
service. Each recording captures only the orders that ran during that window.

### Building the plugin

```bash
mvn -q -DskipTests package                 # builds the analyzer's -executable jar
cd scope-tracer-plugin && ./gradlew build  # compiles and tests the plugin; does not make the zip
./gradlew buildPlugin                      # the installable zip, for Install Plugin from Disk
./gradlew runIde                           # try it in a sandbox IDE
```

To install by hand (Settings, Plugins, Install Plugin from Disk), use `scope-tracer-plugin/build/distributions/scope-tracer-plugin-<version>.zip`. Run `./gradlew clean buildPlugin` first so no zip from an older version is left beside it.

Gradle runs on JDK 21; the plugin compiles with `--release 25` on a JDK 27 toolchain, which Gradle finds among the installed JDKs (it does not download one).

### Modules

| Module | Artifact | Purpose |
|--------|----------|---------|
| `scope-tracer-core` | `com.ionutbanu:scope-tracer-core` | `TracedScope` wrapper; emits JFR events |
| `scope-tracer-analyzer` | `com.ionutbanu:scope-tracer-analyzer` | Parses `.jfr` files; renders HTML/SVG reports |
| `scope-tracer-agent` | `com.ionutbanu:scope-tracer-agent` | Java agent; instruments `StructuredTaskScope` at bytecode level |
| `scope-tracer-demos` | — | Runnable example programs; run from a checkout (see "Demos") |
| `scope-tracer-stress-tests` | — | Concurrency stress tests; only built with `-Pstress` |
| `scope-tracer-benchmarks` | — | JMH overhead benchmarks of `TracedScope` and the agent (see [docs/overhead.md](docs/overhead.md)); only built with `-Pbench` |
| `scope-tracer-plugin` | — | IntelliJ plugin; separate Gradle build, not in the Maven reactor |

---

## License

[Apache License 2.0](LICENSE). Free for any use, including commercial — see
[NOTICE](NOTICE) for attribution requirements.
