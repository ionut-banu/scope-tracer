package com.ionutbanu.scopetracer.plugin;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.text.StringUtil;
import com.ionutbanu.scopetracer.plugin.model.GradleTracing;
import com.ionutbanu.scopetracer.plugin.model.TracedRunLifecycle;
import java.io.IOException;
import java.nio.file.Files;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.gradle.service.task.GradleTaskExecutionContext;
import org.jetbrains.plugins.gradle.service.task.GradleTaskManagerExtension;
import org.jetbrains.plugins.gradle.settings.GradleExecutionSettings;

/**
 * Adds the init script that traces the {@code Test} tasks of the one Gradle launch "Run with Scope
 * Tracer" asked for (#193). IntelliJ calls this, in the IDE's JVM, before every Gradle execution;
 * the launch is the request's when its settings carry the request's id, which IntelliJ copies from
 * the run configuration's user data ({@link TracedRuns#REQUEST_ID}), and the lifecycle still hands
 * it out once ({@link TracedRunLifecycle#shouldPatch}). Every other execution is left as it is. The
 * script ({@link GradleTracing}) is written into the run's recording directory, so it is deleted
 * with it and never left in the project or in Gradle's user home.
 *
 * <p>Nothing here fails the build: a failure is a warning, and the build runs untraced.
 */
public final class ScopeTracerGradleTaskManagerExtension implements GradleTaskManagerExtension {

  private static final Logger LOG = Logger.getInstance(ScopeTracerGradleTaskManagerExtension.class);

  @Override
  public void configureTasks(
      @NotNull GradleExecutionSettings settings, @NotNull GradleTaskExecutionContext context) {
    TracedRuns.Active active;
    try {
      active = TracedRuns.byRequestId(settings.getUserData(TracedRuns.REQUEST_ID));
      if (active == null) {
        return;
      }
      if (!active.lifecycle().shouldPatch(TracedRunLifecycle.RUN_EXECUTOR_ID)) {
        return;
      }
    } catch (RuntimeException e) {
      LOG.warn("Scope Tracer: could not look up the traced run", e);
      return;
    }
    try {
      var agentJar = BundledAgent.extract();
      active.agentJar(agentJar);
      active.lifecycle().agentJarExtracted();

      var directory = active.recordingDirectory();
      var script = GradleTracing.initScriptFile(directory);
      Files.createDirectories(script.getParent());
      Files.writeString(script, GradleTracing.initScript(agentJar, directory));
      settings.addInitScript(script);
      // From here the directory and the jar are the build's: a new click must not delete them.
      active.lifecycle().initScriptHandedToBuild();
    } catch (IOException | RuntimeException e) {
      LOG.warn("Scope Tracer: could not add the init script", e);
      ScopeTracerNotifier.notify(
          active.project(),
          "Scope Tracer: running without tracing",
          StringUtil.escapeXmlEntities(String.valueOf(e.getMessage())),
          NotificationType.WARNING);
      TracedRuns.applyRefused(active);
    }
  }
}
