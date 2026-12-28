package com.ionutbanu.scopetracer.plugin.model;

import java.time.Instant;
import java.util.List;

/**
 * The analyzer's trace JSON. {@code missing} is {@code null} for a JSON written before the analyzer
 * had the {@code missing} key (#68), and {@code repeatedScopes} for one written before it had the
 * {@code repeatedScopes} key (#263); {@code []} parses as an empty list. {@code recordingEnd}
 * (#251) is the latest start time of any event in the recording, {@code null} for a JSON written
 * before the analyzer had the key or from a recording with no event. {@code kinds} (#393) are the
 * kinds of run in the recording and {@code slowCancelNanos} the slow-cancel threshold they were
 * computed with; both are {@code null} for a JSON written before the analyzer had the keys.
 */
public record PluginTraceModel(
    List<PluginScopeRecord> scopes,
    PluginMissingEvents missing,
    List<PluginRepeatedScope> repeatedScopes,
    Instant recordingEnd,
    List<PluginKind> kinds,
    Long slowCancelNanos) {

  /** A trace with no {@code missing} counts, no {@code repeatedScopes} and no recording end. */
  public PluginTraceModel(List<PluginScopeRecord> scopes) {
    this(scopes, null, null, null);
  }

  /** A trace with no {@code repeatedScopes} and no recording end. */
  public PluginTraceModel(List<PluginScopeRecord> scopes, PluginMissingEvents missing) {
    this(scopes, missing, null, null);
  }

  /** A trace with no recording end. */
  public PluginTraceModel(
      List<PluginScopeRecord> scopes,
      PluginMissingEvents missing,
      List<PluginRepeatedScope> repeatedScopes) {
    this(scopes, missing, repeatedScopes, null);
  }

  /** A trace with no {@code kinds} and no slow-cancel threshold. */
  public PluginTraceModel(
      List<PluginScopeRecord> scopes,
      PluginMissingEvents missing,
      List<PluginRepeatedScope> repeatedScopes,
      Instant recordingEnd) {
    this(scopes, missing, repeatedScopes, recordingEnd, null, null);
  }
}
