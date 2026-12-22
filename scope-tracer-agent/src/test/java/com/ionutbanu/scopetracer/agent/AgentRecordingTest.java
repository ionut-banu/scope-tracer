package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** Which main modules make a JVM a JDK tool, in which the agent records nothing (#365). */
class AgentRecordingTest {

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
}
