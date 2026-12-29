package com.ionutbanu.scopetracer.analyzer;

/** CSS that several parts of the run view need, each in its own stylesheet. */
final class RunStyles {

  private RunStyles() {}

  /** The colour of a task that kept running after its scope's cancel, in both palettes. */
  static final String IGNORED_TEXT =
      """
      :root { --ignored-text: #8e2d7a; }
      @media (prefers-color-scheme: dark) { :root:not([data-theme="light"]) { --ignored-text: #f48fd0; } }
      :root[data-theme="dark"] { --ignored-text: #f48fd0; }
      """;
}
