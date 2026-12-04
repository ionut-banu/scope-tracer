package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The decision of issue #122: whether the jar the bootstrap class path supplied the agent from is
 * the {@code -javaagent} jar. Only a different jar, not reachable from the class path, refuses;
 * every failure leaves the agent tracing.
 */
class BootPathCheckTest {

  private static final String ORIGINAL = "scope-tracer-agent-9.9.9-agent.jar";
  private static final BootstrapEntry.ClassPathAttribute NO_MANIFESTS = jar -> null;

  /** A jar with {@code Boot-Class-Path: ORIGINAL} and one entry holding {@code content}. */
  private static Path agentJar(Path dir, String name, String content) throws Exception {
    Path jar = dir.resolve(name);
    Files.createDirectories(jar.getParent());
    var manifest = new Manifest();
    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    manifest.getMainAttributes().putValue("Boot-Class-Path", ORIGINAL);
    try (var out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
      out.putNextEntry(new ZipEntry("content.txt"));
      out.write(content.getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
    }
    return jar;
  }

  /** The {@code jar:} URL of {@code ScopeTracerAgent.class} inside {@code jar}. */
  private static URL copyIn(Path jar) throws Exception {
    return URI.create(
            "jar:" + jar.toUri() + "!/com/ionutbanu/scopetracer/agent/ScopeTracerAgent.class")
        .toURL();
  }

  private static Callable<List<URL>> copies(URL... urls) {
    return () -> List.of(urls);
  }

  @Test
  void sameJarStarts(@TempDir Path dir) throws Exception {
    Path jar = agentJar(dir, ORIGINAL, "a");
    assertThat(BootPathCheck.mismatch(copyIn(jar), copies(copyIn(jar)), null, NO_MANIFESTS))
        .isNull();
  }

  @Test
  void identicalCopyStarts(@TempDir Path dir) throws Exception {
    Path boot = agentJar(dir, ORIGINAL, "a");
    Path agent = dir.resolve("agent.jar");
    Files.copy(boot, agent);
    assertThat(
            BootPathCheck.mismatch(
                copyIn(boot), copies(copyIn(boot), copyIn(agent)), "app.jar", NO_MANIFESTS))
        .isNull();
  }

  @Test
  void differentJarWithTheOriginalNameRefusesNamingBoth(@TempDir Path dir) throws Exception {
    Path boot = agentJar(dir, ORIGINAL, "old build");
    Path agent = agentJar(dir, "agent.jar", "new build");
    String reason =
        BootPathCheck.mismatch(
            copyIn(boot), copies(copyIn(boot), copyIn(agent)), "app.jar", NO_MANIFESTS);
    assertThat(reason)
        .isEqualTo(
            "the JVM put "
                + boot.toRealPath()
                + " on the bootstrap class path, because the Boot-Class-Path of the -javaagent"
                + " jar "
                + agent.toRealPath()
                + " names that file, and it is a different jar; remove "
                + boot.toRealPath()
                + " or replace it with a copy of "
                + agent.toRealPath());
  }

  @Test
  void differentJarUnderAnotherNameRefusesNamingXbootclasspath(@TempDir Path dir) throws Exception {
    Path boot = agentJar(dir, "boot/other.jar", "old build");
    Path agent = agentJar(dir, "agent.jar", "new build");
    assertThat(
            BootPathCheck.mismatch(
                copyIn(boot), copies(copyIn(boot), copyIn(agent)), null, NO_MANIFESTS))
        .startsWith("the bootstrap class path holds the agent at " + boot.toRealPath())
        .endsWith(
            "; remove "
                + boot.toRealPath()
                + " from -Xbootclasspath/a, or put "
                + agent.toRealPath()
                + " there instead");
  }

  @Test
  void checkPrintsOneWarningAndSaysNotToStart(@TempDir Path dir) throws Exception {
    Path boot = agentJar(dir, ORIGINAL, "old build");
    Path agent = agentJar(dir, "agent.jar", "new build");
    var bytes = new ByteArrayOutputStream();
    PrintStream original = System.err;
    System.setErr(new PrintStream((OutputStream) bytes, true, StandardCharsets.UTF_8));
    boolean start;
    try {
      start =
          BootPathCheck.check(
              copyIn(boot), copies(copyIn(boot), copyIn(agent)), null, NO_MANIFESTS);
    } finally {
      System.setErr(original);
    }
    assertThat(start).isFalse();
    assertThat(bytes.toString(StandardCharsets.UTF_8).lines().toList())
        .singleElement()
        .asString()
        .startsWith("[scope-tracer] WARN not tracing: the JVM put ");
  }

  /** The last copy is a {@code -cp} entry: it may not be the {@code -javaagent} jar, so start. */
  @Test
  void lastCopyOnTheClassPathStarts(@TempDir Path dir) throws Exception {
    Path boot = agentJar(dir, ORIGINAL, "fat");
    Path thin = agentJar(dir, "thin.jar", "thin");
    String classPath = boot + File.pathSeparator + thin;
    assertThat(
            BootPathCheck.mismatch(
                copyIn(boot), copies(copyIn(boot), copyIn(thin)), classPath, NO_MANIFESTS))
        .isNull();
  }

  /** The last copy is listed by a {@code -cp} jar's manifest {@code Class-Path}: start. */
  @Test
  void lastCopyListedByAClassPathManifestStarts(@TempDir Path dir) throws Exception {
    Path boot = agentJar(dir, ORIGINAL, "fat");
    Path thin = agentJar(dir, "thin.jar", "thin");
    Path app = agentJar(dir, "app.jar", "app");
    BootstrapEntry.ClassPathAttribute manifests =
        jar -> jar.getFileName().toString().equals("app.jar") ? "thin.jar" : null;
    assertThat(
            BootPathCheck.mismatch(
                copyIn(boot), copies(copyIn(boot), copyIn(thin)), app.toString(), manifests))
        .isNull();
  }

  @Test
  void bootCopyNotInAJarStarts(@TempDir Path dir) throws Exception {
    Path agent = agentJar(dir, "agent.jar", "a");
    URL directory = dir.resolve("classes/ScopeTracerAgent.class").toUri().toURL();
    assertThat(BootPathCheck.mismatch(directory, copies(copyIn(agent)), null, NO_MANIFESTS))
        .isNull();
    assertThat(BootPathCheck.mismatch(null, copies(copyIn(agent)), null, NO_MANIFESTS)).isNull();
  }

  @Test
  void noCopiesOrCopiesThatCannotBeListedStart(@TempDir Path dir) throws Exception {
    Path boot = agentJar(dir, ORIGINAL, "a");
    assertThat(BootPathCheck.mismatch(copyIn(boot), copies(), null, NO_MANIFESTS)).isNull();
    assertThat(BootPathCheck.mismatch(copyIn(boot), () -> null, null, NO_MANIFESTS)).isNull();
    assertThatCode(
            () ->
                assertThat(
                        BootPathCheck.mismatch(
                            copyIn(boot),
                            () -> {
                              throw new IllegalStateException("boom");
                            },
                            null,
                            NO_MANIFESTS))
                    .isNull())
        .doesNotThrowAnyException();
  }

  /** A jar that has gone missing cannot be compared: start, as before #122. */
  @Test
  void unreadableJarStarts(@TempDir Path dir) throws Exception {
    Path boot = agentJar(dir, ORIGINAL, "a");
    Path gone = dir.resolve("gone.jar");
    assertThat(
            BootPathCheck.mismatch(
                copyIn(boot), copies(copyIn(boot), copyIn(gone)), null, NO_MANIFESTS))
        .isNull();
  }
}
