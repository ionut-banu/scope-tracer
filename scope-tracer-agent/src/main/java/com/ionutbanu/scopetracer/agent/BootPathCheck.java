package com.ionutbanu.scopetracer.agent;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Checks, in the bootstrap loader's copy of the agent, that the jar the bootstrap class path
 * supplied the agent from is the {@code -javaagent} jar, or a byte-identical copy of it (#122).
 *
 * <p>{@code Boot-Class-Path} names the fat-jar's original file name, resolved beside the {@code
 * -javaagent} jar. A renamed {@code agent.jar} next to a <em>different</em> file with that name (an
 * older build, say) has the JVM put that other file on the bootstrap class path. The bootstrap
 * loader is asked first by every loader, so every agent class, {@code ScopeTracerAgent} included,
 * then comes from the other file, and nothing can bring back the {@code -javaagent} jar's. The same
 * happens with a different agent jar on {@code -Xbootclasspath/a:}. The agent refuses then, as it
 * does when it cannot tell its own jar apart (#158): it prints one {@code WARN not tracing} line
 * and starts nothing.
 *
 * <p>The bootstrap copy is found with {@code ScopeTracerAgent.class.getResource}, which the
 * bootstrap loader serves for a jar the JVM put on its path at startup. The {@code -javaagent} jar
 * is the last copy of {@code ScopeTracerAgent.class} the system class loader lists, as in {@link
 * BootstrapEntry#chooseJar}: the JVM appends it after every {@code -cp} entry, unless it is already
 * reachable from {@code java.class.path}. When the last copy is reachable from it, the {@code
 * -javaagent} jar cannot be identified, and the agent traces as it did before #122.
 *
 * <p>Only a boot-path jar that carries this class can make the check: the JVM calls the {@code
 * premain} of the bootstrap loader's {@code ScopeTracerAgent}, so an older release there runs its
 * own unchecked {@code premain}.
 *
 * <p>The common case, the {@code -javaagent} jar under its original name, costs one resource lookup
 * and one {@code getSystemResources} call; no manifest and no file content is read unless the two
 * jars differ by real path. It never throws: anything that fails leaves the agent tracing, as
 * before #122.
 */
final class BootPathCheck {

  private BootPathCheck() {}

  /**
   * {@code true} when the agent may start: the bootstrap copy is the {@code -javaagent} jar's, or
   * cannot be told apart from it. Otherwise prints the {@code WARN not tracing} line and returns
   * {@code false}. Called only from the bootstrap loader's copy of {@code ScopeTracerAgent}.
   */
  static boolean ownJarOnBootPath() {
    URL bootCopy;
    try {
      bootCopy = ScopeTracerAgent.class.getResource("ScopeTracerAgent.class");
    } catch (Throwable t) {
      return true;
    }
    return check(
        bootCopy,
        BootstrapEntry::systemCopies,
        System.getProperty("java.class.path"),
        BootstrapEntry::classPathAttribute);
  }

  /**
   * {@link #ownJarOnBootPath} with its inputs passed in, so a test can supply them; prints the
   * warning {@link #mismatch} gives, if any.
   */
  static boolean check(
      URL bootCopy,
      Callable<List<URL>> copies,
      String classPath,
      BootstrapEntry.ClassPathAttribute manifests) {
    String reason = mismatch(bootCopy, copies, classPath, manifests);
    if (reason == null) {
      return true;
    }
    AgentLog.warn("not tracing: " + reason);
    return false;
  }

  /**
   * Why the agent must not start, or {@code null} when it may. {@code null} unless all of these
   * hold: {@code bootCopy} and the last of {@code copies} are both in local jars, the two jars
   * differ by real path, the last one is not reachable from {@code classPath} (a {@code -cp} entry
   * or a jar a manifest {@code Class-Path} lists, as {@link BootstrapEntry#reachedFrom} decides),
   * and their contents differ. Never throws; a failure anywhere gives {@code null}.
   *
   * @param bootCopy the URL of the bootstrap loader's {@code ScopeTracerAgent.class}; may be {@code
   *     null}.
   * @param copies every URL of {@code ScopeTracerAgent.class} on the system class loader, in search
   *     order; may throw.
   * @param classPath the value of {@code java.class.path}; may be {@code null}.
   */
  static String mismatch(
      URL bootCopy,
      Callable<List<URL>> copies,
      String classPath,
      BootstrapEntry.ClassPathAttribute manifests) {
    try {
      Path boot = BootstrapEntry.jarOf(bootCopy);
      if (boot == null) {
        return null;
      }
      boot = BootstrapEntry.realPath(boot);
      Path javaagent = BootstrapEntry.jarOf(BootstrapEntry.lastOf(copies.call()));
      if (javaagent == null) {
        return null;
      }
      javaagent = BootstrapEntry.realPath(javaagent);
      if (boot.equals(javaagent)) {
        return null;
      }
      if (BootstrapEntry.reachedFrom(javaagent, classPath, manifests) != null) {
        return null;
      }
      if (Files.mismatch(boot, javaagent) == -1L) {
        return null;
      }
      String bootName = boot.getFileName().toString();
      if (bootName.equals(BootstrapEntry.expectedName(javaagent))) {
        return "the JVM put "
            + AgentLog.path(boot)
            + " on the bootstrap class path, because the Boot-Class-Path of the -javaagent jar "
            + AgentLog.path(javaagent)
            + " names that file, and it is a different jar; remove "
            + AgentLog.path(boot)
            + " or replace it with a copy of "
            + AgentLog.path(javaagent);
      }
      return "the bootstrap class path holds the agent at "
          + AgentLog.path(boot)
          + ", a different jar from the -javaagent jar "
          + AgentLog.path(javaagent)
          + "; remove "
          + AgentLog.path(boot)
          + " from -Xbootclasspath/a, or put "
          + AgentLog.path(javaagent)
          + " there instead";
    } catch (Throwable t) {
      return null;
    }
  }
}
