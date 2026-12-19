package com.ionutbanu.scopetracer.bench;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** What the benchmark JVM's JFR does while a benchmark runs, and the check that events arrive. */
final class RecordingMode {

  /** The seven event names; one list for enabling, disabling and counting. */
  static final String[] EVENTS = {
    "ScopeOpened",
    "ScopeClosed",
    "ScopeCancelled",
    "TaskForked",
    "TaskSucceeded",
    "TaskFailed",
    "TaskCancelled"
  };

  private static final String PREFIX = "com.ionutbanu.scopetracer.";

  /** How many operations the event check runs. Enough that a 10% sample is never empty. */
  static final int CHECK_OPERATIONS = 300;

  private RecordingMode() {}

  /**
   * Starts a recording for the mode: {@code none} starts nothing, {@code off} records with
   * scope-tracer's events disabled, {@code on} with them enabled.
   */
  static Recording start(String mode) {
    if ("none".equals(mode)) {
      return null;
    }
    var recording = new Recording();
    for (String event : EVENTS) {
      if ("on".equals(mode)) {
        recording.enable(PREFIX + event);
      } else {
        recording.disable(PREFIX + event);
      }
    }
    // A bounded, rotating recording: the benchmark emits far more events than anyone needs to keep.
    recording.setToDisk(true);
    recording.setMaxSize(64L * 1024 * 1024);
    recording.start();
    return recording;
  }

  /**
   * Runs {@code operation} {@link #CHECK_OPERATIONS} times under a recording with the events on and
   * fails unless the recording holds what {@code bench.expect} says: {@code full} is exactly the
   * scopes and tasks the operations opened and forked, {@code sampled} is some but not all of them,
   * {@code none} is no scope-tracer event at all. This is what makes "the benchmark silently traced
   * nothing" a failed run instead of a good-looking number.
   */
  static void check(String expect, Operation operation, int scopesPerOp, int tasksPerOp)
      throws Exception {
    Path dump = Files.createTempFile("scope-tracer-bench-check", ".jfr");
    long opened;
    long forked;
    try (Recording recording = start("on")) {
      for (int i = 0; i < CHECK_OPERATIONS; i++) {
        operation.run();
      }
      recording.stop();
      recording.dump(dump);
      opened = count(dump, "ScopeOpened");
      forked = count(dump, "TaskForked");
    } finally {
      Files.deleteIfExists(dump);
    }
    long wantScopes = (long) CHECK_OPERATIONS * scopesPerOp;
    long wantTasks = (long) CHECK_OPERATIONS * tasksPerOp;
    boolean ok =
        switch (expect) {
          case "full" -> opened == wantScopes && forked == wantTasks;
          case "sampled" -> opened > 0 && opened < wantScopes;
          case "none" -> opened == 0 && forked == 0;
          default -> throw new IllegalArgumentException("bench.expect=" + expect);
        };
    if (!ok) {
      throw new IllegalStateException(
          "event check failed (bench.expect="
              + expect
              + "): "
              + opened
              + " ScopeOpened and "
              + forked
              + " TaskForked recorded, "
              + wantScopes
              + " and "
              + wantTasks
              + " opened and forked");
    }
  }

  private static long count(Path jfr, String event) throws IOException {
    long n = 0;
    for (RecordedEvent e : RecordingFile.readAllEvents(jfr)) {
      if ((PREFIX + event).equals(e.getEventType().getName())) {
        n++;
      }
    }
    return n;
  }

  /** One run of the workload. */
  @FunctionalInterface
  interface Operation {
    void run() throws Exception;
  }
}
