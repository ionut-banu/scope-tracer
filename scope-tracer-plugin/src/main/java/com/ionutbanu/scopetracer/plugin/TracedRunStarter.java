package com.ionutbanu.scopetracer.plugin;

import com.intellij.execution.ExecutionManager;
import com.intellij.execution.ProgramRunnerUtil;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.project.Project;
import com.ionutbanu.scopetracer.plugin.model.RunActionState;
import java.io.IOException;
import java.nio.file.Path;
import org.jetbrains.annotations.Nullable;

/**
 * Starts one traced run of a configuration: the Tools menu entry ({@link RunWithScopeTracerAction})
 * with the selected configuration, the gutter and editor context-menu entries with the one their
 * context offers. Both ask {@link RunActionState} first, and both end here, so a JUnit run and an
 * application run are traced the same way (#64), and a Gradle run through the same lifecycle, with
 * an init script instead of the program patcher (#193).
 *
 * <p>The starter builds the launch's {@code ExecutionEnvironment} itself and fixes its execution id
 * before starting it, so the request knows which launch is its own (#238): a launch that never
 * starts (a declined "stop and rerun?" prompt) cannot hand the request to a later ordinary Run.
 */
final class TracedRunStarter {

  private TracedRunStarter() {}

  /** The kind of {@code settings}, as {@link RunActionState#decide} takes it. */
  static RunActionState.Selection selectionOf(@Nullable RunnerAndConfigurationSettings settings) {
    if (settings == null) {
      return new RunActionState.Selection.None();
    }
    var configuration = settings.getConfiguration();
    if (configuration instanceof ApplicationConfiguration) {
      return new RunActionState.Selection.Application();
    }
    for (var kind : TracedConfigurationKind.EP_NAME.getExtensionList()) {
      var selection = kind.selectionOf(configuration);
      if (selection != null) {
        return selection;
      }
    }
    return new RunActionState.Selection.Other(
        settings.getName(), settings.getType().getDisplayName());
  }

  /**
   * Decides, then either explains (an information notification) or starts the traced run with the
   * platform's Run executor. On the EDT.
   */
  static void runOrExplain(Project project, @Nullable RunnerAndConfigurationSettings settings) {
    var decision = RunActionState.decide(true, selectionOf(settings));
    if (settings == null || !decision.runs()) {
      if (decision.explanation() != null) {
        ScopeTracerNotifier.notify(
            project, "Scope Tracer", decision.explanation(), NotificationType.INFORMATION);
      }
      return;
    }
    start(project, settings);
  }

  private static void start(Project project, RunnerAndConfigurationSettings settings) {
    var profile = settings.getConfiguration();
    var executor = DefaultRunExecutor.getRunExecutorInstance();

    var builder = ExecutionEnvironmentBuilder.createOrNull(executor, settings);
    if (builder == null) {
      // No runner for the configuration: the click does what a plain start would, with no request
      // made, so there is nothing to release.
      ProgramRunnerUtil.executeConfiguration(settings, executor);
      return;
    }
    // Built as executeConfiguration(settings, executor) builds it, so the launch behaves as before.
    var environment = builder.contentToReuse(null).dataContext(null).activeTarget().build();
    // Fixed now, and kept by the start below (assignNewId false): the callbacks of this launch, and
    // only of this one, carry it.
    environment.assignNewExecutionId();
    long executionId = environment.getExecutionId();

    // No JDK lookup here: the analyzer's JDK is chosen when the run ends, in the analysis's
    // background task, with the JDK the run itself used (seen by the patcher) first.
    Path recordingDirectory;
    try {
      recordingDirectory = TracedRunDirectories.create(project);
    } catch (IOException ex) {
      ScopeTracerNotifier.notify(
          project, "Scope Tracer", String.valueOf(ex.getMessage()), NotificationType.ERROR);
      return;
    }

    var active =
        new TracedRuns.Active(
            project, recordingDirectory, settings.getName(), settings.getUniqueID(), executionId);
    // The project's service releases the request when the project closes, and the subscription
    // cannot outlive it either.
    var connection = project.getMessageBus().connect(ProjectTracedRuns.getInstance(project));
    active.connection(connection);
    // Every platform callback is forwarded to the lifecycle, which decides what it means.
    connection.subscribe(
        ExecutionManager.EXECUTION_TOPIC, new TracedRunListener(profile, active, executionId));

    // A repeated click replaces the earlier request: release it so it leaks nothing.
    var previous = TracedRuns.register(profile, active);
    if (previous != null) {
      // A Gradle request whose build is running keeps its directory until that build ends
      // (#193): its abandon releases nothing now, but it is still replaced.
      boolean live = previous.lifecycle().isLive();
      var release = previous.lifecycle().abandon();
      TracedRuns.apply(profile, previous, release);
      if (live) {
        ScopeTracerNotifier.notify(
            project,
            "Scope Tracer",
            "An earlier traced run of this configuration is replaced by this one;"
                + " its trace will not be shown.",
            NotificationType.INFORMATION);
      }
    }

    // A Gradle configuration's launches carry the request's id to the task manager extension.
    TracedRuns.mark(profile, active);

    try {
      // showSettings true, as before: a configuration set to show its settings before launch still
      // does, and cancelling that dialog ends in processNotStarted for the own id.
      ProgramRunnerUtil.executeConfiguration(environment, true, false);
    } catch (RuntimeException ex) {
      TracedRuns.apply(profile, active, active.lifecycle().abandon());
      throw ex;
    }
  }
}
