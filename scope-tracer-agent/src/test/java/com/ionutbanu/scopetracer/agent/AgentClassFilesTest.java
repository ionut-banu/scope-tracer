package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * No class of the agent's own is stamped with the preview minor version 0xFFFF (#65, F1). javac
 * stamps a class that names a preview API, and a stamped class built on JDK 27 cannot be loaded on
 * JDK 28: the advice would swallow the error on every scope open and lose the events it was to
 * emit, while README promises that the agent traces fully on JDK 28 early-access builds.
 *
 * <p>Before #65 no agent class named a preview API (the advice classes take the scope and its
 * arguments as {@code Object}), so the list of classes allowed to be stamped, {@link
 * #STAMPED_ON_MAIN}, is empty. A class added to it needs the reason it cannot avoid the preview
 * API. The same bytes can be read by hand with {@code od -An -tx1 -j4 -N4 <class>}: {@code ff ff 00
 * 47} is a preview-stamped Java 27 class, {@code 00 00 00 47} a plain one.
 */
class AgentClassFilesTest {

  /** The agent classes that were preview-stamped on {@code main} before #65: none. */
  private static final Set<String> STAMPED_ON_MAIN = Set.of();

  @Test
  void noAgentClassIsPreviewStamped() throws Exception {
    var stamped = new TreeSet<String>();
    int[] seen = {0};
    forEachAgentClass(
        (name, bytes) -> {
          seen[0]++;
          int minor = ((bytes[4] & 0xFF) << 8) | (bytes[5] & 0xFF);
          if (minor == 0xFFFF) stamped.add(name);
        });

    assertThat(seen[0]).as("agent classes read").isGreaterThan(20);
    assertThat(stamped).as("preview-stamped agent classes").isSubsetOf(STAMPED_ON_MAIN);
  }

  /** The joiner's handler in particular, the class that #65 first wrote against {@code Joiner}. */
  @Test
  void theJoinerHandlerIsNotPreviewStamped() throws IOException {
    try (InputStream in =
        CancelRecordingJoiner.class.getResourceAsStream("CancelRecordingJoiner.class")) {
      assertThat(in).isNotNull();
      byte[] header = in.readNBytes(8);
      assertThat(new byte[] {header[4], header[5]}).isEqualTo(new byte[] {0, 0});
    }
  }

  @FunctionalInterface
  interface ClassVisitor {
    void visit(String name, byte[] bytes) throws IOException;
  }

  /**
   * Every {@code .class} under {@code com/ionutbanu/scopetracer/agent} where the agent's own are.
   */
  private static void forEachAgentClass(ClassVisitor visitor) throws Exception {
    URI location = AgentState.class.getProtectionDomain().getCodeSource().getLocation().toURI();
    Path root = Path.of(location);
    if (Files.isDirectory(root)) {
      visit(root, visitor);
    } else {
      try (var jar = FileSystems.newFileSystem(root, Map.of())) {
        visit(jar.getPath("/"), visitor);
      }
    }
  }

  private static void visit(Path root, ClassVisitor visitor) throws IOException {
    Path agent = root.resolve("com/ionutbanu/scopetracer/agent");
    try (Stream<Path> files = Files.walk(agent)) {
      for (Path f : files.filter(p -> p.toString().endsWith(".class")).toList()) {
        visitor.visit(root.relativize(f).toString(), Files.readAllBytes(f));
      }
    }
  }
}
