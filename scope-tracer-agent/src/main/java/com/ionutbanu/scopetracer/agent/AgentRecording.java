package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.events.TracedScopeEvent;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;
import java.util.function.Supplier;
import jdk.jfr.Event;
import jdk.jfr.Recording;

/**
 * The agent's own JFR recording, started in {@code premain} when the {@code record} argument is
 * given ({@link #begin}, on a thread of its own beside the instrumentation, #169), so a program run
 * with only {@code -javaagent:...=record} leaves a {@code .jfr} (and, at exit, its report) without
 * any {@code -XX:StartFlightRecording}.
 *
 * <p>The recording is named {@value #NAME}, enables only the scope-tracer events with their own
 * defaults, is dumped to its destination when the JVM exits, and is capped at {@code maxsize}
 * ({@value #MAX_SIZE_BYTES} bytes by default, the size JFR itself applies to {@code
 * -XX:StartFlightRecording} when no limit is given) and, when {@code maxage} is given, at that age.
 * Past either cap JFR drops the oldest data. The report is written by the same listener that writes
 * one for any other recording with a destination.
 *
 * <p>A JDK tool ({@code jcmd}, {@code jps}, {@code jfr}, {@code javac}, ...) that inherits {@code
 * JAVA_TOOL_OPTIONS} gets no recording: it would empty or replace the file a service records to.
 */
final class AgentRecording {

  /** The recording's name, as {@code jcmd <pid> JFR.check} shows it. */
  static final String NAME = "scope-tracer";

  /** 250 MB, JFR's own default {@code maxsize} for {@code -XX:StartFlightRecording}. */
  static final long MAX_SIZE_BYTES = 250L * 1024 * 1024;

  /** The thread that starts the recording; it has ended before {@code main} starts. */
  static final String THREAD_NAME = "scope-tracer-record-start";

  private static final DateTimeFormatter TIMESTAMP =
      DateTimeFormatter.ofPattern("yyyy_MM_dd_HH_mm_ss");

  /** How many {@code -N} suffixes are tried before the default name is given up on. */
  private static final int MAX_NAME_ATTEMPTS = 1_000;

  private AgentRecording() {}

  /**
   * Whether {@code mainModule}, the value of the {@code jdk.module.main} system property, names a
   * JDK module, which makes this JVM a JDK tool. {@code null} (the class path, {@code -jar}, a
   * source file) and a user's own module do not.
   */
  static boolean isJdkTool(String mainModule) {
    return mainModule != null && (mainModule.startsWith("jdk.") || mainModule.startsWith("java."));
  }

  /**
   * Begins the agent's recording, so it can start while {@code premain} goes on: with {@code
   * record}, and not in a JDK tool ({@link #isJdkTool}), a thread named {@value #THREAD_NAME} does
   * it. Otherwise no thread is created and nothing happens until {@link Start#finish}. Never
   * throws.
   *
   * @return the start in progress; the caller must call {@link Start#finish} on it.
   */
  static Start begin(AgentConfig config) {
    return begin(config, Thread::start);
  }

  /** {@link #begin(AgentConfig)}; a test can replace how the thread is started. */
  static Start begin(AgentConfig config, Consumer<Thread> starter) {
    if (!config.record()) return new Start(null);
    var start = new Start(() -> start(config));
    // start() checks this again: here it only decides that a tool gets no thread
    if (!isJdkTool(mainModule())) start.onItsOwnThread(starter);
    return start;
  }

  /**
   * One start of the agent's recording, on a thread of its own when {@link #onItsOwnThread} could
   * start one and in {@link #finish} otherwise. What it has to say is printed by {@code finish}, so
   * the lines come in the same order whichever thread was faster.
   */
  static final class Start {

    /** {@code null}: no recording was asked for. */
    private final Supplier<Outcome> work;

    /** {@code null}: the work was not begun and is done in {@link #finish}. */
    private Thread thread;

    // Written by whichever thread does the work, read after it was joined.
    private Outcome outcome;
    private Throwable failure;

    Start(Supplier<Outcome> work) {
      this.work = work;
    }

    void onItsOwnThread(Consumer<Thread> starter) {
      try {
        // Everything is inherited from the premain thread, so JFR's own threads, which inherit it
        // in turn, are what they were when premain itself started the recording.
        var t = new Thread(this::work, THREAD_NAME);
        starter.accept(t);
        thread = t;
      } catch (Throwable t) {
        // no thread to be had (OutOfMemoryError): finish() does it
      }
    }

    private void work() {
      try {
        outcome = work.get();
      } catch (Throwable t) {
        failure = t;
      }
    }

    /**
     * Returns once the recording is running, or could not be started, and prints the one line that
     * says so; does nothing when none was asked for. An interrupt does not end the wait: the thread
     * must be gone before {@code main}. The interrupt status is kept.
     */
    void finish() {
      if (work == null) return;
      if (thread == null) {
        work();
      } else {
        joinUninterruptibly(thread);
      }
      if (outcome == null) {
        AgentLog.warn("not recording: " + AgentLog.describe(failure));
      } else if (outcome.warning()) {
        AgentLog.warn(outcome.line());
      } else {
        AgentLog.info(outcome.line());
      }
    }

    private static void joinUninterruptibly(Thread thread) {
      boolean interrupted = false;
      while (true) {
        try {
          thread.join();
          break;
        } catch (InterruptedException e) {
          interrupted = true;
        }
      }
      if (interrupted) Thread.currentThread().interrupt();
    }
  }

  /** How a start ended: the line to print, and whether it is a warning. */
  record Outcome(boolean warning, String line) {}

  private static String mainModule() {
    return System.getProperty("jdk.module.main");
  }

  /**
   * Starts the recording, unless this JVM is a JDK tool ({@link #isJdkTool}): a tool gets one line
   * saying so and nothing is created. Prints nothing. A location that cannot be written gives one
   * warning and no recording, and the program runs as it would without the argument.
   */
  private static Outcome start(AgentConfig config) {
    String mainModule = mainModule();
    if (isJdkTool(mainModule)) {
      return new Outcome(
          false,
          "nothing is recorded: this is a JDK tool (module " + AgentLog.path(mainModule) + ")");
    }
    Path configured = config.recordPath();
    Path where = configured;
    Path dest = null;
    boolean claimed = false;
    Recording recording = null;
    try {
      Path userDir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
      where = configured == null ? userDir : userDir.resolve(configured);
      claimed = configured == null || Files.isDirectory(where);
      String defaultName = defaultFileName(ProcessHandle.current().pid(), LocalDateTime.now());
      dest = resolveDestination(configured, userDir, defaultName);
      recording = new Recording();
      recording.setName(NAME);
      for (Class<?> type : TracedScopeEvent.class.getPermittedSubclasses()) {
        recording.enable(type.asSubclass(Event.class));
      }
      recording.setToDisk(true);
      recording.setMaxSize(config.maxSizeBytes());
      if (config.maxAge() != null) recording.setMaxAge(config.maxAge());
      recording.setDumpOnExit(true);
      recording.setDestination(dest);
      recording.start();
      return new Outcome(false, "recording to " + AgentLog.copyablePath(dest));
    } catch (Throwable t) {
      if (recording != null) {
        try {
          recording.close();
        } catch (Throwable ignored) {
          // nothing else to release
        }
      }
      if (claimed && dest != null) {
        try {
          Files.deleteIfExists(dest);
        } catch (Throwable ignored) {
          // the empty file is left behind, as JFR itself would leave it
        }
      }
      return new Outcome(
          true,
          "not recording: cannot record to "
              + AgentLog.path(dest != null ? dest : where)
              + ": "
              + AgentLog.describe(t));
    }
  }

  /**
   * The default file name, after JFR's own {@code hotspot-pid-<pid>-id-<n>-<timestamp>.jfr}: {@code
   * scope-tracer-<pid>-<yyyy_MM_dd_HH_mm_ss>.jfr}.
   */
  static String defaultFileName(long pid, LocalDateTime now) {
    return "scope-tracer-" + pid + "-" + TIMESTAMP.format(now) + ".jfr";
  }

  /**
   * Where the agent's recording goes, as an absolute path.
   *
   * <ul>
   *   <li>{@code configured} is {@code null} ({@code record}, {@code record=}): {@code defaultName}
   *       in {@code userDir}.
   *   <li>{@code configured} is an existing directory: {@code defaultName} in it.
   *   <li>otherwise {@code configured} itself, resolved against {@code userDir} when relative, with
   *       its parent directories created. An existing file there is replaced when the recording is
   *       written, as JFR's {@code filename=} does.
   * </ul>
   *
   * <p>A default name is never written over an existing file: the file is created here, empty, and
   * if one of that name already exists {@code -1}, {@code -2}, ... is added before {@code .jfr}.
   *
   * @throws IOException if the location cannot be created or written.
   */
  static Path resolveDestination(Path configured, Path userDir, String defaultName)
      throws IOException {
    if (configured == null) {
      return claimUnique(userDir.toAbsolutePath(), defaultName);
    }
    Path absolute = userDir.toAbsolutePath().resolve(configured);
    if (Files.isDirectory(absolute)) {
      return claimUnique(absolute, defaultName);
    }
    Path parent = absolute.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    return absolute;
  }

  private static Path claimUnique(Path dir, String defaultName) throws IOException {
    String stem =
        defaultName.endsWith(".jfr")
            ? defaultName.substring(0, defaultName.length() - 4)
            : defaultName;
    for (int n = 0; n < MAX_NAME_ATTEMPTS; n++) {
      Path candidate = dir.resolve(n == 0 ? stem + ".jfr" : stem + "-" + n + ".jfr");
      try {
        return Files.createFile(candidate);
      } catch (FileAlreadyExistsException e) {
        // taken: try the next suffix
      }
    }
    throw new FileAlreadyExistsException(dir.resolve(defaultName).toString());
  }
}
