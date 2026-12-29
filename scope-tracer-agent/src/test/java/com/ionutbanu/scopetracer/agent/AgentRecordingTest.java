package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Which main modules make a JVM a JDK tool, in which the agent records nothing (#365), and which
 * thread starts the recording (#169).
 */
class AgentRecordingTest {

  private static final String MAIN_MODULE = "jdk.module.main";

  @ParameterizedTest
  @ValueSource(strings = {"jdk.jcmd", "java.base", "jdk.compiler"})
  void jdkModulesAreTools(String module) {
    assertThat(AgentRecording.isJdkTool(module)).isTrue();
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"com.example.app", "jdkfoo", "javax.thing"})
  void everythingElseIsNot(String module) {
    assertThat(AgentRecording.isJdkTool(module)).isFalse();
  }

  // --- issue #169: the thread that starts the recording ---

  @AfterEach
  void closeTheRecording() {
    ownRecordings().forEach(Recording::close);
  }

  private static List<Recording> ownRecordings() {
    return FlightRecorder.getFlightRecorder().getRecordings().stream()
        .filter(r -> r.getName().equals(AgentRecording.NAME))
        .toList();
  }

  private static AgentConfig recordTo(Path jfr) {
    return AgentConfig.parse("record=" + jfr);
  }

  /** Runs {@code body} with stderr captured; the lines it printed. */
  private static List<String> stderrOf(Runnable body) {
    var bytes = new ByteArrayOutputStream();
    PrintStream original = System.err;
    System.setErr(new PrintStream((OutputStream) bytes, true, StandardCharsets.UTF_8));
    try {
      body.run();
    } finally {
      System.setErr(original);
    }
    return bytes.toString(StandardCharsets.UTF_8).lines().toList();
  }

  @Test
  void recordStartsOnANamedThreadThatFinishWaitsFor(@TempDir Path dir) {
    Path jfr = dir.resolve("t.jfr");
    var threads = new ArrayList<Thread>();
    var started = new AtomicReference<AgentRecording.Start>();

    assertThat(
            stderrOf(
                () ->
                    started.set(
                        AgentRecording.begin(
                            recordTo(jfr),
                            t -> {
                              threads.add(t);
                              t.start();
                            }))))
        .as("nothing is printed before finish")
        .isEmpty();
    assertThat(stderrOf(() -> started.get().finish()))
        .containsExactly("[scope-tracer] recording to " + jfr);

    assertThat(threads)
        .singleElement()
        .extracting(Thread::getName)
        .isEqualTo("scope-tracer-record-start");
    assertThat(threads.get(0).isAlive()).isFalse();
    assertThat(ownRecordings()).hasSize(1);
  }

  @Test
  void aThreadThatCannotBeStartedLeavesTheStartToFinish(@TempDir Path dir) {
    Path jfr = dir.resolve("t.jfr");

    var lines =
        stderrOf(
            () -> {
              var start =
                  AgentRecording.begin(
                      recordTo(jfr),
                      t -> {
                        throw new OutOfMemoryError("unable to create native thread");
                      });
              assertThat(ownRecordings()).isEmpty();
              start.finish();
            });

    assertThat(lines).containsExactly("[scope-tracer] recording to " + jfr);
    assertThat(ownRecordings()).hasSize(1);
  }

  @Test
  void noThreadWithoutRecordAndNoneInAJdkTool(@TempDir Path dir) {
    var threads = new ArrayList<Thread>();
    assertThat(stderrOf(() -> AgentRecording.begin(AgentConfig.parse(""), threads::add).finish()))
        .isEmpty();

    String before = System.getProperty(MAIN_MODULE);
    System.setProperty(MAIN_MODULE, "jdk.jcmd");
    try {
      assertThat(
              stderrOf(
                  () ->
                      AgentRecording.begin(recordTo(dir.resolve("t.jfr")), threads::add).finish()))
          .containsExactly(
              "[scope-tracer] nothing is recorded: this is a JDK tool (module jdk.jcmd)");
    } finally {
      if (before == null) System.clearProperty(MAIN_MODULE);
      else System.setProperty(MAIN_MODULE, before);
    }
    assertThat(threads).isEmpty();
    assertThat(ownRecordings()).isEmpty();
    assertThat(dir).isEmptyDirectory();
  }

  @Test
  void anErrorOnTheThreadIsOneWarningAndNotAnUncaughtException() {
    var uncaught = new AtomicReference<Throwable>();
    var start =
        new AgentRecording.Start(
            () -> {
              throw new NoClassDefFoundError("jdk/jfr/Recording");
            });

    var lines =
        stderrOf(
            () -> {
              start.onItsOwnThread(
                  t -> {
                    t.setUncaughtExceptionHandler((thread, e) -> uncaught.set(e));
                    t.start();
                  });
              start.finish();
            });

    assertThat(lines)
        .containsExactly(
            "[scope-tracer] WARN not recording: NoClassDefFoundError: jdk/jfr/Recording");
    assertThat(uncaught).hasNullValue();
  }

  @Test
  void anInterruptNeitherEndsTheWaitNorIsLost() {
    var release = new CountDownLatch(1);
    var finished = new AtomicReference<Thread>();
    var start =
        new AgentRecording.Start(
            () -> {
              try {
                release.await();
              } catch (InterruptedException e) {
                throw new IllegalStateException(e);
              }
              return new AgentRecording.Outcome(false, "started");
            });
    start.onItsOwnThread(
        t -> {
          finished.set(t);
          t.start();
        });

    // Interrupted before the wait: a plain join() throws at once, with the thread still alive. It
    // is
    // released only once finish() waits for it again.
    Thread waiter = Thread.currentThread();
    waiter.interrupt();
    Thread.ofVirtual()
        .start(
            () -> {
              while (waiter.getState() != Thread.State.WAITING) Thread.onSpinWait();
              release.countDown();
            });
    var lines = stderrOf(start::finish);

    assertThat(Thread.interrupted()).as("interrupt status").isTrue();
    assertThat(finished.get().isAlive()).isFalse();
    assertThat(lines).containsExactly("[scope-tracer] started");
  }
}
