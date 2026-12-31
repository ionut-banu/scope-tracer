package com.ionutbanu.scopetracer.plugin.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Small traces with {@code kinds}, for the tests of the "What to Look At" tab (#445). */
final class Findings {

  static final Instant T0 = Instant.parse("2026-12-31T10:00:00Z");
  static final CallSite PAYMENT = CallSite.exact("com.acme.Workload", "payment", 66);

  private Findings() {}

  static PluginKind kind(String key, int runs, Map<String, Integer> verdicts, PluginFinding... f) {
    return new PluginKind(
        key,
        runs,
        verdicts,
        new PluginPercentiles(0, null, null, null, null),
        Map.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of(f));
  }

  static PluginTraceModel model(List<PluginScopeRecord> scopes, PluginKind... kinds) {
    return new PluginTraceModel(scopes, null, null, null, List.of(kinds), 100_000_000L);
  }

  /** A trace of {@code kind} alone, whose runs' scopes are roots 1, 2, 3, ... with no task. */
  static PluginTraceModel model(PluginKind kind) {
    var scopes = new ArrayList<PluginScopeRecord>();
    for (long id = 1; id <= kind.runs(); id++) scopes.add(scope(id, null));
    return model(scopes, kind);
  }

  static PluginScopeRecord scope(long id, Long parent, PluginTaskRecord... tasks) {
    return new PluginScopeRecord(
        id,
        "scope-" + id,
        "main",
        1,
        T0,
        T0.plusMillis(10),
        parent == null ? null : new PluginParentRef(parent, "scope-" + parent, 1),
        List.of(tasks),
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  static PluginTaskRecord task(long id, String name, CallSite callSite) {
    return new PluginTaskRecord(
        id, name, "", 7, T0, T0.plusMillis(5), new PluginTaskOutcome.Success(), callSite);
  }

  /** The run ids 1 to {@code n}. */
  static List<Long> runs(int n) {
    var ids = new ArrayList<Long>();
    for (long id = 1; id <= n; id++) ids.add(id);
    return ids;
  }
}
