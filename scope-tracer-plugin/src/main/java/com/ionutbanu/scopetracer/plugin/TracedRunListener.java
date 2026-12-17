package com.ionutbanu.scopetracer.plugin;

import com.intellij.execution.ExecutionListener;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.diagnostic.Logger;
import com.ionutbanu.scopetracer.plugin.model.DelegatedTool;
import com.ionutbanu.scopetracer.plugin.model.TracedRunLifecycle;
import java.util.ArrayList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Forwards every platform callback of the execution topic to the {@link TracedRunLifecycle} of one
 * traced-run request, which decides what it means, and carries out the release it answers with
 * ({@link TracedRuns#apply}). Subscribed by {@link TracedRunStarter} for the request's lifetime.
 */
final class TracedRunListener implements ExecutionListener {

  private static final Logger LOG = Logger.getInstance(TracedRunListener.class);

  private final RunProfile profile;
  private final TracedRuns.Active active;
  private final long executionId;

  /**
   * @param profile the run configuration the request was made for.
   * @param executionId the execution id of the launch the request started: the only launch it
   *     traces.
   */
  TracedRunListener(RunProfile profile, TracedRuns.Active active, long executionId) {
    this.profile = profile;
    this.active = active;
    this.executionId = executionId;
  }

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
   * The configuration's own launch is claimed; a Run launch of another profile before it is how a
   * run IntelliJ hands to Gradle or Maven shows up (#196), and ends the request with a notice. The
   * classes are only named, never loaded.
   */
  private void launchSeen(String callback, String executorId, ExecutionEnvironment env) {
    var launch = launch(callback, executorId, env);
    var lifecycle = active.lifecycle();
    if (launch.sameConfiguration()) {
      TracedRuns.apply(profile, active, lifecycle.launchSeen(launch));
    } else {
      TracedRuns.apply(
          profile, active, lifecycle.delegatedLaunchSeen(launch, toolOf(env.getRunProfile())));
    }
  }

  @Override
  public void processStartScheduled(@NotNull String executorId, @NotNull ExecutionEnvironment env) {
    launchSeen("processStartScheduled", executorId, env);
  }

  @Override
  public void processStarting(@NotNull String executorId, @NotNull ExecutionEnvironment env) {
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
      @NotNull String executorId, @NotNull ExecutionEnvironment env, @Nullable Throwable cause) {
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

  private static DelegatedTool toolOf(RunProfile runProfile) {
    var names = new ArrayList<String>();
    for (Class<?> type = runProfile.getClass(); type != null; type = type.getSuperclass()) {
      names.add(type.getName());
    }
    return DelegatedTool.of(names);
  }
}
