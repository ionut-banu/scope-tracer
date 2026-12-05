package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The Thread column of the "Tasks" view (#203, #243). */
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
  void blankNameWithAnIdIsVtId() {
    assertThat(task("", 7L).displayThread()).isEqualTo("vt-7");
  }

  @Test
  void nullNameWithAnIdIsVtId() {
    assertThat(task(null, 10L).displayThread()).isEqualTo("vt-10");
  }

  @Test
  void whitespaceNameWithAnIdIsVtId() {
    assertThat(task("  ", 10L).displayThread()).isEqualTo("vt-10");
  }

  @Test
  void nameWithoutAnIdIsTheName() {
    assertThat(task("worker", -1L).displayThread()).isEqualTo("worker");
    assertThat(task("worker", 0L).displayThread()).isEqualTo("worker");
  }
}
