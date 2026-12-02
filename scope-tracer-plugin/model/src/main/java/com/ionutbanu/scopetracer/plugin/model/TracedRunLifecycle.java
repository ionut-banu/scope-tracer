package com.ionutbanu.scopetracer.plugin.model;

import java.util.ArrayList;
import java.util.List;

/**
 * The state of one "Run with Scope Tracer" request, from the click until everything it set up is
 * let go. It answers two questions for the IntelliJ glue: does this launch get patched, and what is
 * released (and is the recording opened) when a lifecycle callback arrives. Pure logic with no
 * IntelliJ dependency so it runs as ordinary JUnit.
 *
 * <p>The platform hands the program patcher only the executor and the run configuration, not the
 * {@code ExecutionEnvironment}, so at patch time a launch cannot be told apart from another launch
 * of the same configuration. The starter therefore builds the launch's environment itself and gives
 * its execution id to the request before starting it ({@link #TracedRunLifecycle(long)}, #238). The
 * rules do not depend on the order of {@code processStartScheduled}, {@code processStarting}, the
 * patcher, {@code processNotStarted}, {@code processStarted} and {@code processTerminated}:
 *
 * <ul>
 *   <li>Only the Run executor is ever patched, and only once ({@link #shouldPatch}).
 *   <li>Only the Run-executor launch of the configuration with the request's own execution id is
 *       the traced one. Its {@code processNotStarted} or {@code processTerminated} releases
 *       everything; those of any other execution id, any other executor or any other configuration
 *       change nothing.
 *   <li>If a Run launch of the configuration with another execution id starts before the own launch
 *       was seen and before the patcher has been asked, the own launch is not coming first (a
 *       declined "stop and rerun?" prompt never starts it), and the patcher could be called for the
 *       other one, so the request gives up: it releases everything with a notice and nothing is
 *       patched (when in doubt, do not patch). A request whose launch never starts is thus released
 *       at the earliest of its own {@code processNotStarted}, such a launch, a new click ({@link
 *       #abandon}) and the project closing ({@link #projectClosed}); there is no timer.
 *   <li>Without an own execution id (the no-argument constructor), the first Run-executor launch of
 *       the configuration that any callback mentions is claimed as the traced one instead, and a
 *       second one before the patcher has been asked gives up as above.
 *   <li>If a Run launch of <em>another</em> run profile shows up before the configuration's own
 *       launch was seen or the patcher was asked, IntelliJ has handed the run to a build tool (it
 *       builds its own run profile for it) and the patcher will never be called: the request
 *       releases everything and returns a notice that names the setting to change ({@link
 *       #delegatedLaunchSeen}, #196). The delegated run itself is left alone.
 *   <li>A new click abandons the request ({@link #abandon}); once a Gradle init script was handed
 *       to the build, its directory and agent jar are released only when that build ends (#193).
 *   <li>The project closing releases everything in every state, opens nothing and shows nothing
 *       ({@link #projectClosed}).
 *   <li>Every release is returned once; after it every method answers "nothing to do".
 * </ul>
 *
 * <p>Methods are synchronized: the platform delivers callbacks from several threads.
 */
public final class TracedRunLifecycle {

  /** The id of the platform's Run executor ({@code DefaultRunExecutor.EXECUTOR_ID}). */
  public static final String RUN_EXECUTOR_ID = "Run";

  /** Something the action set up for the run and must let go of. */
  public enum Resource {
    /** The message-bus connection listening for the run's lifecycle. */
    SUBSCRIPTION,
    /**
     * The run's temporary recording directory and every {@code .jfr} file in it: one per JVM the
     * run started, a forked test JVM included (#64).
     */
    RECORDING_DIRECTORY,
    /** The agent jar extracted for the run. Only present if it was extracted. */
    AGENT_JAR
  }

  /**
   * What the glue must do now.
   *
   * @param resources what to release. {@link Resource#RECORDING_DIRECTORY} is absent when {@code
   *     openRecording} is true, because opening the recordings takes over the directory ({@link
   *     RunRecordings} decides what in it is deleted and when).
   * @param openRecording whether to open the run's recordings in the tool window (or warn that the
   *     run wrote none).
   * @param notice a warning to show the user, or {@code null}.
   */
  public record Release(List<Resource> resources, boolean openRecording, String notice) {
    /** The answer to a callback that does not concern this request. */
    public static final Release NOTHING = new Release(List.of(), false, null);

    public boolean isNothing() {
      return resources.isEmpty() && !openRecording && notice == null;
    }
  }

  /**
   * Where one platform callback came from.
   *
   * @param executorId the callback's executor id.
   * @param executionId the {@code ExecutionEnvironment}'s execution id.
   * @param sameConfiguration whether the environment's run profile is the one this request is for.
   */
  public record Launch(String executorId, long executionId, boolean sameConfiguration) {}

  private boolean finished;
  private boolean abandonedWhileBuildRuns;
  private boolean patchHandedOut;
  private boolean patchApplied;
  private boolean initScriptHandedToBuild;
  private boolean agentJarExtracted;
  private Long claimedExecutionId;
  private final Long ownExecutionId;

  /**
   * A request that does not know its own launch: the first Run launch of the configuration that a
   * callback mentions is claimed as the traced one.
   */
  public TracedRunLifecycle() {
    this.ownExecutionId = null;
  }

  /**
   * A request whose launch has execution id {@code ownExecutionId}, fixed before the launch was
   * started: only that launch is traced, and only its end or failure to start releases the request.
   */
  public TracedRunLifecycle(long ownExecutionId) {
    this.ownExecutionId = ownExecutionId;
  }

  /**
   * Whether the patcher should patch this launch now. {@code true} at most once, and only for the
   * Run executor; any other call is "do not patch" and does not consume the request.
   */
  public synchronized boolean shouldPatch(String executorId) {
    if (finished
        || abandonedWhileBuildRuns
        || patchHandedOut
        || !RUN_EXECUTOR_ID.equals(executorId)) {
      return false;
    }
    patchHandedOut = true;
    return true;
  }

  /** The glue extracted the agent jar; it must be cleaned up on release. */
  public synchronized void agentJarExtracted() {
    agentJarExtracted = true;
  }

  /** Patching succeeded: the run is traced and its recording is opened when it ends. */
  public synchronized void patchApplied() {
    patchApplied = true;
  }

  /**
   * The Gradle init script, which lives in the recording directory and names the agent jar, was
   * handed to the build (#193): the run is traced, as after {@link #patchApplied}, and from now on
   * the directory and the jar are the running build's until it ends ({@link #abandon}).
   */
  public synchronized void initScriptHandedToBuild() {
    patchApplied = true;
    initScriptHandedToBuild = true;
  }

  /**
   * Whether the request still has a run to follow: neither released nor abandoned. A new click that
   * replaces a live request says so.
   */
  public synchronized boolean isLive() {
    return !finished && !abandonedWhileBuildRuns;
  }

  /**
   * Patching was refused or failed. The run starts untraced, so everything is released now and the
   * run's termination opens nothing.
   */
  public synchronized Release patchRefused() {
    if (abandonedWhileBuildRuns) {
      return Release.NOTHING;
    }
    return finish(false, null);
  }

  /**
   * {@code processStartScheduled}, {@code processStarting} or {@code processStarted} for a launch
   * of the configuration. The own launch is claimed; a Run launch of another execution id before
   * the own launch was seen and before the patcher was asked releases everything with a notice.
   */
  public synchronized Release launchSeen(Launch launch) {
    if (finished || abandonedWhileBuildRuns || !isRunOfConfiguration(launch)) {
      return Release.NOTHING;
    }
    if (ownExecutionId != null) {
      if (ownExecutionId == launch.executionId()) {
        claimedExecutionId = ownExecutionId;
        return Release.NOTHING;
      }
      if (claimedExecutionId != null || patchHandedOut) {
        return Release.NOTHING;
      }
    } else {
      if (claimedExecutionId == null) {
        claimedExecutionId = launch.executionId();
        return Release.NOTHING;
      }
      if (claimedExecutionId == launch.executionId() || patchHandedOut) {
        return Release.NOTHING;
      }
    }
    return finish(
        false,
        "The configuration was started again before the traced run had been launched, so it"
            + " runs without tracing.");
  }

  /**
   * A start callback ({@code processStartScheduled}, {@code processStarting} or {@code
   * processStarted}) for a launch of another run profile. If it is a Run launch that arrives before
   * the configuration's own launch was seen and before the patcher was asked, the run was delegated
   * to {@code tool}: everything is released at once, nothing is opened, and the notice says the run
   * is not traced. Any other launch, and any later callback, changes nothing.
   */
  public synchronized Release delegatedLaunchSeen(Launch launch, DelegatedTool tool) {
    if (finished
        || abandonedWhileBuildRuns
        || launch.sameConfiguration()
        || !RUN_EXECUTOR_ID.equals(launch.executorId())
        || claimedExecutionId != null
        || patchHandedOut) {
      return Release.NOTHING;
    }
    return finish(false, tool.notice());
  }

  /**
   * {@code processNotStarted}: the launch failed or was cancelled before a process existed. Also
   * after {@link #abandon} kept the directory for a build.
   */
  public synchronized Release notStarted(Launch launch) {
    if (finished || !isTheTracedLaunch(launch)) {
      return Release.NOTHING;
    }
    return finish(false, null);
  }

  /**
   * {@code processTerminated}: the process ended. After {@link #abandon} kept the directory for a
   * running build, its end releases everything and opens nothing.
   */
  public synchronized Release terminated(Launch launch) {
    if (finished || !isTheTracedLaunch(launch)) {
      return Release.NOTHING;
    }
    return finish(patchApplied && !abandonedWhileBuildRuns, null);
  }

  /**
   * A new click for the same configuration replaces this request: the recording is not opened, even
   * if a process is still running. Everything is released now, unless the Gradle init script was
   * already handed to the build ({@link #initScriptHandedToBuild}, #193): deleting the directory
   * would delete the script before Gradle reads it, or the agent jar under a running test JVM, and
   * fail the build. Then nothing is released now; the request keeps following its own launch,
   * ignores every other, and releases everything when that launch ends or fails to start (the
   * project closing deletes the directory too).
   */
  public synchronized Release abandon() {
    if (finished || abandonedWhileBuildRuns) {
      return Release.NOTHING;
    }
    if (initScriptHandedToBuild) {
      abandonedWhileBuildRuns = true;
      return Release.NOTHING;
    }
    return finish(false, null);
  }

  /**
   * The project the request was made in is closing: everything is released now, in every state,
   * whether or not a run is still going (a Gradle build the request was abandoned to included). The
   * recording is not opened and nothing is shown; after it every method answers "nothing to do".
   */
  public synchronized Release projectClosed() {
    return finish(false, null);
  }

  private boolean isRunOfConfiguration(Launch launch) {
    return launch.sameConfiguration() && RUN_EXECUTOR_ID.equals(launch.executorId());
  }

  private boolean isTheTracedLaunch(Launch launch) {
    if (!isRunOfConfiguration(launch)) {
      return false;
    }
    if (ownExecutionId != null) {
      return ownExecutionId == launch.executionId();
    }
    return claimedExecutionId == null || claimedExecutionId == launch.executionId();
  }

  private Release finish(boolean openRecording, String notice) {
    if (finished) {
      return Release.NOTHING;
    }
    finished = true;
    abandonedWhileBuildRuns = false;
    var resources = new ArrayList<Resource>();
    resources.add(Resource.SUBSCRIPTION);
    if (!openRecording) {
      resources.add(Resource.RECORDING_DIRECTORY);
    }
    if (agentJarExtracted) {
      resources.add(Resource.AGENT_JAR);
    }
    return new Release(List.copyOf(resources), openRecording, notice);
  }
}
