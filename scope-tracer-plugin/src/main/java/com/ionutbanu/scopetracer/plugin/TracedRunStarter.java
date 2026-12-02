package com.ionutbanu.scopetracer.plugin;

import com.intellij.execution.ExecutionListener;
import com.intellij.execution.ExecutionManager;
import com.intellij.execution.ProgramRunnerUtil;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.ionutbanu.scopetracer.plugin.model.DelegatedTool;
import com.ionutbanu.scopetracer.plugin.model.RunActionState;
import com.ionutbanu.scopetracer.plugin.model.TracedRunLifecycle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import org.jetbrains.annotations.NotNull;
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

  private static final Logger LOG = Logger.getInstance(TracedRunStarter.class);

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
        // Notification content is HTML; a configuration name may contain '<' or '&'.
        ScopeTracerNotifier.notify(
            project,
            "Scope Tracer",
            StringUtil.escapeXmlEntities(decision.explanation()),
            NotificationType.INFORMATION);
      }
      return;
    }
    start(project, settings);
  }

  private static DelegatedTool toolOf(RunProfile runProfile) {
    var names = new ArrayList<String>();
    for (Class<?> type = runProfile.getClass(); type != null; type = type.getSuperclass()) {
      names.add(type.getName());
    }
    return DelegatedTool.of(names);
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
        ExecutionManager.EXECUTION_TOPIC,
        new ExecutionListener() {
          private TracedRunLifecycle.Launch launch(
              String callback, String executorId, ExecutionEnvironment env) {
            var launch =
                new TracedRunLifecycle.Launch(
                    executorId, env.getExecutionId(), env.getRunProfile() == profile);
            if (LOG.isDebugEnabled()) {
              // What the platform sends, for the manual script's step 0 (#238).
              LOG.debug(
                  "Scope Tracer: "
                      + callback
                      + " for the request of execution id "
                      + executionId
                      + ": executor "
                      + executorId
                      + ", execution id "
                      + launch.executionId()
                      + ", profile "
                      + env.getRunProfile().getName());
            }
            return launch;
          }

          /**
           * The configuration's own launch is claimed; a Run launch of another profile before it is
           * how a run IntelliJ hands to Gradle or Maven shows up (#196), and ends the request with
           * a notice. The classes are only named, never loaded.
           */
          private void launchSeen(String callback, String executorId, ExecutionEnvironment env) {
            var launch = launch(callback, executorId, env);
            var lifecycle = active.lifecycle();
            if (launch.sameConfiguration()) {
              TracedRuns.apply(profile, active, lifecycle.launchSeen(launch));
            } else {
              TracedRuns.apply(
                  profile,
                  active,
                  lifecycle.delegatedLaunchSeen(launch, toolOf(env.getRunProfile())));
            }
          }

          @Override
          public void processStartScheduled(
              @NotNull String executorId, @NotNull ExecutionEnvironment env) {
            launchSeen("processStartScheduled", executorId, env);
          }

          @Override
          public void processStarting(
              @NotNull String executorId, @NotNull ExecutionEnvironment env) {
            launchSeen("processStarting", executorId, env);
          }

          @Override
          public void processStarted(
              @NotNull String executorId,
              @NotNull ExecutionEnvironment env,
              @NotNull ProcessHandler handler) {
            launchSeen("processStarted", executorId, env);
          }

          @Override
          public void processNotStarted(
              @NotNull String executorId,
              @NotNull ExecutionEnvironment env,
              @Nullable Throwable cause) {
            TracedRuns.apply(
                profile,
                active,
                active.lifecycle().notStarted(launch("processNotStarted", executorId, env)));
          }

          @Override
          public void processTerminated(
              @NotNull String executorId,
              @NotNull ExecutionEnvironment env,
              @NotNull ProcessHandler handler,
              int exitCode) {
            TracedRuns.apply(
                profile,
                active,
                active.lifecycle().terminated(launch("processTerminated", executorId, env)));
          }
        });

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
            "An earlier traced run of this configuration is replaced by this one; its trace will not be shown.",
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
