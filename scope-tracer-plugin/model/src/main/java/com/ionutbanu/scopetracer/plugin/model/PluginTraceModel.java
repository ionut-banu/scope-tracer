package com.ionutbanu.scopetracer.plugin.model;

import java.util.List;

/**
 * The analyzer's trace JSON. {@code missing} is {@code null} for a JSON written before the analyzer
 * had the {@code missing} key (#68).
 */
public record PluginTraceModel(List<PluginScopeRecord> scopes, PluginMissingEvents missing) {

  /** A trace with no {@code missing} counts. */
  public PluginTraceModel(List<PluginScopeRecord> scopes) {
    this(scopes, null);
  }
}
