package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The agent's type-pool reader passes ByteBuddy's experimental flag, not {@code false} (#182). In a
 * unit test the flag, a frozen static, is {@code false} or {@code true} depending on which test
 * class ran first, so only a child JVM with the real agent can pin it: there {@code premain} sets
 * the relocated property before ByteBuddy reads its first class, and the pool's reader must read a
 * class file above ByteBuddy's latest version ({@link PoolFlagSubject}).
 */
class AgentPoolFlagIT {

  @TempDir Path tempDir;

  @Test
  void thePoolsReaderReadsAClassFileAboveByteBuddysLatestVersionInTheRealAgent() throws Exception {
    String agent = ChildJvm.agentJar();
    assumeTrue(
        agent != null && ChildJvm.testClassesDir() != null,
        "Skipping agent IT: run 'mvn verify' to build the fat-jar and execute these tests.");
    var command = new ArrayList<String>();
    command.add(ChildJvm.javaHome().resolve("bin").resolve("java").toString());
    command.addAll(ChildJvm.previewFlags());
    command.add("-javaagent:" + agent);
    command.add("-cp");
    command.add(ChildJvm.testClassesDir());
    command.add(PoolFlagSubject.class.getName());
    var process = new ProcessBuilder(command).directory(tempDir.toFile()).start();
    String out = new String(process.getInputStream().readAllBytes());
    String err = new String(process.getErrorStream().readAllBytes());
    assertThat(process.waitFor()).as(err).isZero();

    assertThat(out.strip()).as("stderr:%n%s", err).isEqualTo(PoolFlagSubject.READ);
  }
}
