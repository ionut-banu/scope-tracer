package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicReference;
import jdk.jfr.Recording;

/**
 * The scopes of {@link ProducerCloseIT}, the same program for every producer (#89). {@code args[1]}
 * picks it: {@code agent} uses plain {@link StructuredTaskScope}s and is run with {@code
 * -javaagent}; {@code traced} uses {@link TracedScope} without the agent; {@code plain} uses plain
 * scopes without the agent. The recording, of every scope-tracer event, is written to {@code
 * args[0]}.
 *
 * <p>Scopes, by name: {@value #NON_OWNER} (a task blocked on a latch that is never released; a
 * thread that is not the owner closes the scope, then the owner closes it without having joined,
 * closes it again, and the other thread closes it once more), {@value #JOINED} (joined; the other
 * thread closes it, then the owner) and {@value #UNJOINED} (the owner forks, closes without joining
 * and closes again). Each prints one line, {@code <name>: <outcome of each close>}, which must be
 * the same for every producer. Only the owner's close cancelling the task, by interrupting it, ends
 * the blocked task: a producer whose owner close does not reach the JDK leaves the scope open, and
 * {@code main}'s exit then waits for the task forever, the hang of #89.
 */
public final class ProducerCloseSubject {

  static final String NON_OWNER = "close-non-owner";
  static final String JOINED = "close-non-owner-joined";
  static final String UNJOINED = "close-unjoined";
  static final String OTHER_THREAD = "non-owner";

  private static boolean traced;

  private ProducerCloseSubject() {}

  public static void main(String[] args) throws Throwable {
    traced = "traced".equals(args[1]);
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      nonOwner();
      joined();
      unjoined();
      recording.stop();
      recording.dump(Path.of(args[0]));
    }
  }

  private static void nonOwner() throws Throwable {
    var running = new CountDownLatch(1);
    var never = new CountDownLatch(1);
    var s = open(NON_OWNER);
    s.fork(
        () -> {
          running.countDown();
          never.await(); // only the owner's close ends it, by interrupting it
          return "released";
        });
    running.await();
    String first = closeOnAnotherThread(s);
    String owner = closeHere(s);
    String again = closeHere(s);
    String late = closeOnAnotherThread(s);
    System.out.println(NON_OWNER + ": " + first + " | " + owner + " | " + again + " | " + late);
  }

  private static void joined() throws Throwable {
    var s = open(JOINED);
    s.fork(() -> "done");
    s.join();
    String first = closeOnAnotherThread(s);
    String owner = closeHere(s);
    System.out.println(JOINED + ": " + first + " | " + owner);
  }

  private static void unjoined() throws Throwable {
    var s = open(UNJOINED);
    s.fork(() -> "done");
    String first = closeHere(s);
    String again = closeHere(s);
    System.out.println(UNJOINED + ": " + first + " | " + again);
  }

  // --- helpers ---

  /** A plain or a traced scope, whichever this run uses. */
  record Scope(StructuredTaskScope<Object, ?, ?> plainScope, TracedScope<Object, ?, ?> tracedScope)
      implements AutoCloseable {
    Subtask<Object> fork(Callable<Object> task) {
      return plainScope != null ? plainScope.fork(task) : tracedScope.fork(task);
    }

    Object join() throws Throwable {
      return plainScope != null ? plainScope.join() : tracedScope.join();
    }

    @Override
    public void close() {
      if (plainScope != null) plainScope.close();
      else tracedScope.close();
    }
  }

  private static Scope open(String name) {
    return traced
        ? new Scope(null, TracedScope.open(name))
        : new Scope(
            StructuredTaskScope.open(
                StructuredTaskScope.Joiner.awaitAllSuccessfulOrThrow(), c -> c.withName(name)),
            null);
  }

  /** {@code returned}, or the exception's class and message. */
  private static String closeHere(Scope s) {
    try {
      s.close();
      return "returned";
    } catch (RuntimeException e) {
      return e.getClass().getName() + ": " + e.getMessage();
    }
  }

  private static String closeOnAnotherThread(Scope s) throws InterruptedException {
    var outcome = new AtomicReference<String>();
    Thread.ofPlatform().name(OTHER_THREAD).start(() -> outcome.set(closeHere(s))).join();
    return outcome.get();
  }
}
