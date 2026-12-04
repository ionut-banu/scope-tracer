package com.ionutbanu.scopetracer.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The shared cut rule of {@link FrameLabel} (#97), pinned on names no real class can all have. */
class FrameLabelTest {

  @Test
  void simpleNameStripsThePackage() {
    assertThat(FrameLabel.simpleName("com.acme.Checkout")).isEqualTo("Checkout");
  }

  @Test
  void simpleNameOfTheUnnamedPackageIsTheNameItself() {
    assertThat(FrameLabel.simpleName("Traced")).isEqualTo("Traced");
  }

  @Test
  void simpleNameIsCutAtTheFirstDollar() {
    assertThat(FrameLabel.simpleName("com.acme.Outer$Inner$1")).isEqualTo("Outer");
    assertThat(FrameLabel.simpleName("com.acme.Outer$$Lambda/0x1")).isEqualTo("Outer");
  }

  @Test
  void simpleNameStartingWithADollarIsNotCut() {
    assertThat(FrameLabel.simpleName("jdk.proxy1.$Proxy12")).isEqualTo("$Proxy12");
  }

  @Test
  void methodNameUnwrapsALambdaMethod() {
    assertThat(FrameLabel.methodName("lambda$main$0")).isEqualTo("main");
    assertThat(FrameLabel.methodName("lambda$lambda$main$0$1")).isEqualTo("lambda$main$0");
  }

  @Test
  void methodNameWithoutALastDollarIsWhatFollowsThePrefix() {
    assertThat(FrameLabel.methodName("lambda$main")).isEqualTo("main");
  }

  @Test
  void aPlainMethodNameIsUnchanged() {
    assertThat(FrameLabel.methodName("run")).isEqualTo("run");
    assertThat(FrameLabel.methodName("<init>")).isEqualTo("<init>");
  }
}
