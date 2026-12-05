package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The owner-thread cell of a scope row in the "Tasks" view (#243). */
class PluginScopeRecordTest {

  private static PluginScopeRecord scope(String ownerThreadName, long ownerThreadId) {
    return new PluginScopeRecord(
        1L, "s", ownerThreadName, ownerThreadId, null, null, null, List.of());
  }

  @Test
  void namedOwnerIsTheName() {
    assertThat(scope("main", 1L).displayOwnerThread()).isEqualTo("main");
  }

  @Test
  void blankOwnerWithAnIdIsVtId() {
    assertThat(scope("", 22L).displayOwnerThread()).isEqualTo("vt-22");
  }

  @Test
  void blankOwnerWithoutAnIdIsUnknown() {
    assertThat(scope("", -1L).displayOwnerThread()).isEqualTo("<unknown>");
    assertThat(scope(null, 0L).displayOwnerThread()).isEqualTo("<unknown>");
  }
}
