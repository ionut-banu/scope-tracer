package com.ionutbanu.scopetracer.plugin.model;

import java.util.List;

/**
 * The analyzer's trace JSON. {@code missing} is {@code null} for a JSON written before the analyzer
 * had the {@code missing} key (#68), and {@code repeatedScopes} for one written before it had the
 * {@code repeatedScopes} key (#263); {@code []} parses as an empty list.
 */
public record PluginTraceModel(
    List<PluginScopeRecord> scopes,
    PluginMissingEvents missing,
    List<PluginRepeatedScope> repeatedScopes) {

  /** A trace with no {@code missing} counts and no {@code repeatedScopes}. */
  public PluginTraceModel(List<PluginScopeRecord> scopes) {
    this(scopes, null, null);
  }

  /** A trace with no {@code repeatedScopes}. */
  public PluginTraceModel(List<PluginScopeRecord> scopes, PluginMissingEvents missing) {
    this(scopes, missing, null);
  }
}
