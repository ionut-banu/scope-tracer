package com.ionutbanu.scopetracer.plugin;

import com.intellij.execution.configurations.RunConfiguration;
import com.ionutbanu.scopetracer.plugin.model.RunActionState;
import com.theoryinpractice.testng.configuration.TestNGConfiguration;
import org.jetbrains.annotations.Nullable;

/**
 * TestNG run configurations count as runnable (#195). Registered only in {@code
 * scope-tracer-testng.xml}, the optional config file loaded when the bundled TestNG plugin is
 * present, so this class, the one that names {@link TestNGConfiguration}, is never loaded without
 * it.
 */
public final class TestNGConfigurationKind implements TracedConfigurationKind {

  @Override
  public RunActionState.@Nullable Selection selectionOf(RunConfiguration configuration) {
    return configuration instanceof TestNGConfiguration
        ? new RunActionState.Selection.TestNG()
        : null;
  }
}
