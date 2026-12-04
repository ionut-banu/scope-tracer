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
    ChildJvm.Result result;
    try (var child = ChildJvm.startCommand(tempDir, command)) {
      result = child.finish();
    }
    assertThat(result.exitCode()).as(result.stderr()).isZero();
    String out = result.stdout();
    String err = result.stderr();

    assertThat(out.strip()).as("stderr:%n%s", err).isEqualTo(PoolFlagSubject.READ);
  }
}
