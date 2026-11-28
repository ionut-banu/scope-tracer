package com.ionutbanu.scopetracer.plugin.model;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The init script that traces the {@code Test} tasks of one "Run with Scope Tracer" run of a Gradle
 * run configuration (#193), and the note it leaves about the tasks it left untraced. Pure logic
 * with no IntelliJ or Gradle dependency so it runs as ordinary JUnit; the glue writes the script
 * into the run's recording directory and hands its path to Gradle.
 *
 * <p>The script is the resource {@code scope-tracer-init.gradle} beside this class, with the run's
 * values filled in. In each {@code Test} task, at execution time, it reads the task's own Java
 * launcher (the IDE does not know the test JVM's JDK) and leaves the task untraced when that JDK is
 * older than {@link TracedLaunch#MIN_JDK_MAJOR}, or when its JVM arguments already attach the agent
 * or start a JFR recording; otherwise it adds the same arguments {@link TracedLaunch} adds for an
 * IntelliJ-started run. A traced task is never up to date and never loaded from or stored in the
 * build cache.
 *
 * <pre>{@code
 * var script = GradleTracing.initScript(agentJar, recordingDirectory);
 * Files.writeString(GradleTracing.initScriptFile(recordingDirectory), script);
 * // when the run ends:
 * var notice = GradleTracing.untracedNotice(Files.readString(GradleTracing.untracedFile(dir)));
 * }</pre>
 */
public final class GradleTracing {

  /**
   * The subdirectory of the run's recording directory that holds the init script and the note. The
   * recording directory's own files are its recordings; a subdirectory is not listed with them, and
   * is deleted with the directory.
   */
  public static final String SUBDIRECTORY = "gradle";

  /** The init script's file name in {@link #SUBDIRECTORY}. */
  public static final String INIT_SCRIPT_FILE_NAME = "scope-tracer-init.gradle";

  /**
   * The note's file name in {@link #SUBDIRECTORY}: one line per task left untraced, the task's
   * path, a tab, and the reason.
   */
  public static final String UNTRACED_FILE_NAME = "untraced-tasks.txt";

  /** The template's resource name, beside this class. */
  static final String TEMPLATE = "scope-tracer-init.gradle";

  private GradleTracing() {}

  /** Where the init script for a run goes. */
  public static Path initScriptFile(Path recordingDirectory) {
    return recordingDirectory.resolve(SUBDIRECTORY).resolve(INIT_SCRIPT_FILE_NAME);
  }

  /** Where the init script writes its note about the tasks it left untraced. */
  public static Path untracedFile(Path recordingDirectory) {
    return recordingDirectory.resolve(SUBDIRECTORY).resolve(UNTRACED_FILE_NAME);
  }

  /**
   * The init script for one run.
   *
   * @param agentJar the agent jar extracted for the run.
   * @param recordingDirectory the run's own new temp directory; every test JVM writes its recording
   *     there as {@link TracedLaunch#RECORDING_FILE_NAME}.
   */
  public static String initScript(Path agentJar, Path recordingDirectory) {
    // TracedLaunch decides the arguments, as for a run IntelliJ starts itself; the script only
    // checks the task's own JDK and arguments, which the IDE cannot see.
    var plan =
        (TracedLaunch.Plan.Apply)
            TracedLaunch.plan(List.of(), TracedLaunch.MIN_JDK_MAJOR, agentJar, recordingDirectory);
    String agentArg = null;
    String recordingArg = null;
    for (var arg : plan.extraVmArgs()) {
      if (arg.startsWith("-javaagent:")) {
        agentArg = arg;
      } else if (arg.startsWith("-XX:StartFlightRecording")) {
        recordingArg = arg;
      }
    }
    if (agentArg == null || recordingArg == null) {
      throw new IllegalStateException("TracedLaunch planned no agent or recording: " + plan);
    }
    return template()
        .replace("@AGENT_ARG@", groovyString(agentArg))
        .replace("@RECORDING_ARG@", groovyString(recordingArg))
        .replace("@UNTRACED_FILE@", groovyString(untracedFile(recordingDirectory).toString()))
        .replace("@MIN_JDK@", Integer.toString(TracedLaunch.MIN_JDK_MAJOR));
  }

  /**
   * The warning for the tasks a run left untraced, from the note's text; {@code null} when it names
   * none. Plain text: the task paths and reasons come from the build, so the glue escapes it for a
   * notification.
   */
  public static String untracedNotice(String note) {
    var lines = new ArrayList<String>();
    if (note != null) {
      for (var line : note.split("\n")) {
        var trimmed = line.strip();
        if (trimmed.isEmpty()) {
          continue;
        }
        int tab = trimmed.indexOf('\t');
        var entry =
            tab < 0
                ? trimmed
                : trimmed.substring(0, tab).strip() + ": " + trimmed.substring(tab + 1).strip();
        if (!lines.contains(entry)) {
          lines.add(entry);
        }
      }
    }
    if (lines.isEmpty()) {
      return null;
    }
    var text = new StringBuilder();
    text.append(
        lines.size() == 1
            ? "This test task ran without tracing:"
            : "These " + lines.size() + " test tasks ran without tracing:");
    for (var line : lines) {
      text.append("\n").append(line).append(".");
    }
    return text.toString();
  }

  /** {@code value} as a Groovy single-quoted string literal, which interpolates nothing. */
  static String groovyString(String value) {
    var out = new StringBuilder("'");
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '\\' -> out.append("\\\\");
        case '\'' -> out.append("\\'");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.append('\'').toString();
  }

  static String template() {
    try (InputStream in = GradleTracing.class.getResourceAsStream(TEMPLATE)) {
      if (in == null) {
        throw new IllegalStateException("The init script template " + TEMPLATE + " is missing.");
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
