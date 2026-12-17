package com.ionutbanu.scopetracer.plugin;

import com.intellij.execution.configurations.RunProfile;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.UserDataHolder;
import com.intellij.util.messages.MessageBusConnection;
import com.ionutbanu.scopetracer.plugin.model.AnalyzerJdkChooser;
import com.ionutbanu.scopetracer.plugin.model.RunRequests;
import com.ionutbanu.scopetracer.plugin.model.TracedRunLifecycle;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Hands a "Run with Scope Tracer" request from the action to {@link ScopeTracerProgramPatcher},
 * which only sees the run profile, or to the Gradle task manager extension, which only sees the run
 * configuration's user data ({@link #REQUEST_ID}, #193), and carries out the releases that {@link
 * TracedRunLifecycle} decides on. All decisions are in the lifecycle; this class only holds the
 * resources and frees them. The registry is static, because the Gradle extension has no project to
 * ask, but each project releases its own requests when it closes ({@link ProjectTracedRuns}, #238).
 */
final class TracedRuns {

  private static final Logger LOG = Logger.getInstance(TracedRuns.class);

  /**
   * The request's id, put in the run configuration's user data for the request's lifetime. IntelliJ
   * copies a Gradle run configuration's user data into the {@code GradleExecutionSettings} of each
   * of its launches, which is how the task manager extension finds the request; a launch after the
   * request is released finds no id, or an id no request has, and is not traced.
   */
  static final Key<String> REQUEST_ID = Key.create("scopeTracer.requestId");

  /** Everything the patcher and the lifecycle callbacks need for one request. */
  static final class Active {
    private final TracedRunLifecycle lifecycle;
    private final Project project;
    private final Path recordingDirectory;
    private final String configurationName;
    private final String configurationKey;
    private final String requestId = UUID.randomUUID().toString();
    private volatile MessageBusConnection connection;
    private volatile Path agentJar;
    private volatile AnalyzerJdkChooser.Candidate tracedRunJdk;

    /**
     * @param recordingDirectory the run's own new temp directory, which every JVM of the run writes
     *     its recording into.
     * @param configurationName the configuration's name, for the tabs of a run that leaves several
     *     recordings.
     * @param configurationKey identifies the configuration across runs, so a new run's tabs replace
     *     the previous run's.
     * @param executionId the execution id of the launch the request started, fixed before it was
     *     started: the only launch it traces.
     */
    Active(
        Project project,
        Path recordingDirectory,
        String configurationName,
        String configurationKey,
        long executionId) {
      this.lifecycle = new TracedRunLifecycle(executionId);
      this.project = project;
      this.recordingDirectory = recordingDirectory;
      this.configurationName = configurationName;
      this.configurationKey = configurationKey;
    }

    TracedRunLifecycle lifecycle() {
      return lifecycle;
    }

    Project project() {
      return project;
    }

    Path recordingDirectory() {
      return recordingDirectory;
    }

    void connection(MessageBusConnection connection) {
      this.connection = connection;
    }

    void agentJar(Path agentJar) {
      this.agentJar = agentJar;
    }

    /**
     * The JDK the traced run used, seen by the patcher; the analyzer's first automatic choice when
     * the run ends.
     */
    void tracedRunJdk(AnalyzerJdkChooser.Candidate tracedRunJdk) {
      this.tracedRunJdk = tracedRunJdk;
    }
  }

  private static final RunRequests<RunProfile, Active> ACTIVE =
      new RunRequests<>(active -> active.requestId, active -> active.project);

  private TracedRuns() {}

  /**
   * Registers a request, returning the one it replaces (or {@code null}). Its project's {@link
   * ProjectTracedRuns} must exist already: it is the parent of the request's subscription and
   * releases the request when the project closes.
   */
  static Active register(RunProfile profile, Active active) {
    return ACTIVE.register(profile, active);
  }

  static Active get(RunProfile profile) {
    return ACTIVE.get(profile);
  }

  /** The registered request with id {@code requestId}, or {@code null}. */
  static Active byRequestId(String requestId) {
    return ACTIVE.byRequestId(requestId);
  }

  /**
   * Tracing could not be set up for {@code active}, from a caller that does not have its run
   * profile (the Gradle task manager extension): its {@link TracedRunLifecycle#patchRefused}
   * release is carried out for the profile it is registered under.
   */
  static void applyRefused(Active active) {
    var profile = ACTIVE.keyOf(active);
    if (profile != null) {
      apply(profile, active, active.lifecycle().patchRefused());
    }
  }

  /**
   * {@code project} is closing ({@link ProjectTracedRuns#dispose}): every request of it is removed
   * and its {@link TracedRunLifecycle#projectClosed} release carried out, whatever state it is in.
   * No project service is asked, nothing is opened or shown, and nothing is thrown.
   */
  static void projectClosed(Project project) {
    for (var entry : ACTIVE.removeOwnedBy(project)) {
      try {
        releaseOnClose(entry.key(), entry.request(), entry.request().lifecycle().projectClosed());
      } catch (RuntimeException e) {
        LOG.warn("Scope Tracer: could not release a traced run of a closed project", e);
      }
    }
  }

  private static void releaseOnClose(
      RunProfile profile, Active active, TracedRunLifecycle.Release release) {
    for (var resource : release.resources()) {
      try {
        // No project service is asked on this path: the project is closing.
        free(
            profile,
            active,
            resource,
            () -> TracedRunDirectories.deleteRecursively(active.recordingDirectory));
      } catch (RuntimeException e) {
        LOG.warn("Scope Tracer: could not release " + resource + " of a closed project's run", e);
      }
    }
  }

  /**
   * Frees one resource of a request. The recording directory is deleted by {@code
   * deleteRecordingDirectory}, which is how the two callers differ.
   */
  private static void free(
      RunProfile profile,
      Active active,
      TracedRunLifecycle.Resource resource,
      Runnable deleteRecordingDirectory) {
    switch (resource) {
      case SUBSCRIPTION -> {
        var connection = active.connection;
        if (connection != null) {
          connection.disconnect();
        }
        unmark(profile, active);
      }
      case RECORDING_DIRECTORY -> deleteRecordingDirectory.run();
      case AGENT_JAR -> {
        var agentJar = active.agentJar;
        if (agentJar != null) {
          BundledAgent.cleanUp(agentJar);
        }
      }
    }
  }

  /** Removes this request's own mark only: a newer request of the configuration has its own. */
  private static void unmark(RunProfile profile, Active active) {
    if (profile instanceof UserDataHolder holder
        && active.requestId.equals(holder.getUserData(REQUEST_ID))) {
      holder.putUserData(REQUEST_ID, null);
    }
  }

  /** Marks {@code profile}'s launches as belonging to {@code active} ({@link #REQUEST_ID}). */
  static void mark(RunProfile profile, Active active) {
    if (profile instanceof UserDataHolder holder) {
      holder.putUserData(REQUEST_ID, active.requestId);
    }
  }

  /** Carries out a release the lifecycle asked for. */
  static void apply(RunProfile profile, Active active, TracedRunLifecycle.Release release) {
    if (release.isNothing()) {
      return;
    }
    ACTIVE.remove(profile, active);
    for (var resource : release.resources()) {
      free(
          profile,
          active,
          resource,
          () -> TracedRunDirectories.delete(active.project, active.recordingDirectory));
    }
    if (release.notice() != null) {
      ScopeTracerNotifier.notify(
          active.project, "Scope Tracer", release.notice(), NotificationType.WARNING);
    }
    if (release.openRecording()) {
      TracedRunRecordings.open(
          active.project,
          active.recordingDirectory,
          active.tracedRunJdk,
          active.configurationName,
          active.configurationKey);
    }
  }
}
