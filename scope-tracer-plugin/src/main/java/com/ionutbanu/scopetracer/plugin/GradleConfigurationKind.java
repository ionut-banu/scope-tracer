package com.ionutbanu.scopetracer.plugin;

import com.intellij.execution.configurations.RunConfiguration;
import com.ionutbanu.scopetracer.plugin.model.RunActionState;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration;

/**
 * Gradle run configurations count as runnable (#193): any task list, traced through {@link
 * ScopeTracerGradleTaskManagerExtension}. The gutter and editor context-menu entry offers only the
 * ones Gradle's test producers create ("run as test"), so it is not on a build script's task
 * gutter. Registered only in {@code scope-tracer-gradle.xml}, the optional config file loaded when
 * the bundled Gradle plugin is present, so this class, which names {@link GradleRunConfiguration},
 * is never loaded without it.
 */
public final class GradleConfigurationKind implements TracedConfigurationKind {

  @Override
  public RunActionState.@Nullable Selection selectionOf(RunConfiguration configuration) {
    return configuration instanceof GradleRunConfiguration
        ? new RunActionState.Selection.Gradle()
        : null;
  }

  @Override
  public boolean offeredForTests(RunConfiguration configuration) {
    return configuration instanceof GradleRunConfiguration gradle && gradle.isRunAsTest();
  }
}
