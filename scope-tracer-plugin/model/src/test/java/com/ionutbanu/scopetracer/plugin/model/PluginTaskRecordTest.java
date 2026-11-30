package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The Thread column of the "Tasks" view (#203). */
class PluginTaskRecordTest {

  private static PluginTaskRecord task(String threadName, long threadId) {
    return new PluginTaskRecord(1L, "t", threadName, threadId, null, null, null, null);
  }

  @Test
  void noNameAndNoIdIsUnknown() {
    assertThat(task(null, -1L).displayThread()).isEqualTo("<unknown>");
  }

  @Test
  void blankNameAndNoIdIsUnknown() {
    assertThat(task("", -1L).displayThread()).isEqualTo("<unknown>");
  }

  @Test
  void nameWithAnIdIsTheName() {
    assertThat(task("worker", 7L).displayThread()).isEqualTo("worker");
  }

  @Test
  void blankNameWithAnIdIsShownAsToday() {
    assertThat(task("", 7L).displayThread()).isEqualTo("");
  }
}
