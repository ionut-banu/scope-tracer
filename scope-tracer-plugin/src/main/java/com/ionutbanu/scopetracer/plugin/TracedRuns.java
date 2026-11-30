package com.ionutbanu.scopetracer.plugin;

import com.intellij.execution.configurations.RunProfile;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.UserDataHolder;
import com.intellij.util.messages.MessageBusConnection;
import com.ionutbanu.scopetracer.plugin.model.AnalyzerJdkChooser;
import com.ionutbanu.scopetracer.plugin.model.TracedRunLifecycle;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hands a "Run with Scope Tracer" request from the action to {@link ScopeTracerProgramPatcher},
 * which only sees the run profile, or to the Gradle task manager extension, which only sees the run
 * configuration's user data ({@link #REQUEST_ID}, #193), and carries out the releases that {@link
 * TracedRunLifecycle} decides on. All decisions are in the lifecycle; this class only holds the
 * resources and frees them.
 */
final class TracedRuns {

  /**
   * The request's id, put in the run configuration's user data for the request's lifetime. IntelliJ
   * copies a Gradle run configuration's user data into the {@code GradleExecutionSettings} of each
   * of its launches, which is how the task manager extension finds the request; a launch after the
   * request is released finds no id, or an id no request has, and is not traced.
   */
  static final Key<String> REQUEST_ID = Key.create("scopeTracer.requestId");

  /** Everything the patcher and the lifecycle callbacks need for one request. */
  static final class Active {
    private final TracedRunLifecycle lifecycle = new TracedRunLifecycle();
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
     */
    Active(
        Project project,
        Path recordingDirectory,
        String configurationName,
        String configurationKey) {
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

  private static final Map<RunProfile, Active> ACTIVE = new ConcurrentHashMap<>();

  private TracedRuns() {}

  /** Registers a request, returning the one it replaces (or {@code null}). */
  static Active register(RunProfile profile, Active active) {
    return ACTIVE.put(profile, active);
  }

  static Active get(RunProfile profile) {
    return ACTIVE.get(profile);
  }

  /** The registered request with id {@code requestId}, or {@code null}. */
  static Active byRequestId(String requestId) {
    if (requestId == null) {
      return null;
    }
    for (var active : ACTIVE.values()) {
      if (active.requestId.equals(requestId)) {
        return active;
      }
    }
    return null;
  }

  /**
   * Tracing could not be set up for {@code active}, from a caller that does not have its run
   * profile (the Gradle task manager extension): its {@link TracedRunLifecycle#patchRefused}
   * release is carried out for the profile it is registered under.
   */
  static void applyRefused(Active active) {
    for (var entry : ACTIVE.entrySet()) {
      if (entry.getValue() == active) {
        apply(entry.getKey(), active, active.lifecycle().patchRefused());
        return;
      }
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
      switch (resource) {
        case SUBSCRIPTION -> {
          var connection = active.connection;
          if (connection != null) {
            connection.disconnect();
          }
          // Only this request's own mark: a newer request of the configuration has its own.
          if (profile instanceof UserDataHolder holder
              && active.requestId.equals(holder.getUserData(REQUEST_ID))) {
            holder.putUserData(REQUEST_ID, null);
          }
        }
        case RECORDING_DIRECTORY ->
            TracedRunDirectories.delete(active.project, active.recordingDirectory);
        case AGENT_JAR -> {
          var agentJar = active.agentJar;
          if (agentJar != null) {
            BundledAgent.cleanUp(agentJar);
          }
        }
      }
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
