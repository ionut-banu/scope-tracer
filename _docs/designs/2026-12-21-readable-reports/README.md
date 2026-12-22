# Readable reports: prototype and spike workload

Throwaway reference material for [the design](../2026-12-21-readable-reports-design.md). Nothing here is built, tested or shipped, and none of it is code to port: where it and the design disagree, the design wins.

## `prototype/`

- `index.html` is the clickable prototype. It's one self-contained page: open it in a browser. It has thirteen cases. The first, "A busy recording", has 400 orders, 1,496 runs of four kinds and 2,292 scopes, and opens on the overview. The other twelve are small recordings from the demos and the gallery. Variant D is the run view the design adopts.
- `template.html` and `overview.js` are its source, readable as text. `overview.js` is the overview for large recordings (kinds, merged shapes, findings); `template.html` holds variants A–D of the run view.
- Each case's "today's report" link points at an `originals/` folder that isn't committed. Those were copies of the current reports for comparison: regenerate them from `docs/gallery/reports/` and the demos if you need them.

## `Workload.java`

The program behind the "busy recording" case. 400 orders run on 8 threads, each through price quotes, order processing (fraud check, inventory, payment), a shipping estimate with a 150 ms timeout, and dispatch. It mixes in realistic trouble: fraud-check failures, a warehouse call that ignores the cancel, timeouts. It uses random delays and `Thread.sleep`, so every run differs; phase 4 of the design adds a deterministic equivalent to the demos.

Recorded on JDK 27 with the agent, from the repository root after `mvn -q -DskipTests install`:

```bash
java --enable-preview \
     -javaagent:scope-tracer-agent/target/scope-tracer-agent-<version>-agent.jar=record=$PWD/orders.jfr \
     _docs/designs/2026-12-21-readable-reports/Workload.java 400
```

That leaves `orders.jfr` and the agent's report, `orders.html`, in the current directory; `.jfr` files are gitignored here. The analyzer's JSON (`java -jar scope-tracer-analyzer/target/scope-tracer-analyzer-<version>-executable.jar orders.jfr orders.json --format=json`) is what the prototype's first case was built from.
