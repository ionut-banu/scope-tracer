package com.ionutbanu.scopetracer.agent.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;

/**
 * The agent's two sites that turn a stack frame into a label (#97) - {@code TaskNameDeriver} and
 * {@code ScopeNameDeriver} - share {@code FrameLabel}'s rule with core's {@code TaskNameDeriver},
 * which {@code TaskNameDeriverTest} in core covers. This pins what the two agent sites say for the
 * same frames. The differences that remain are deliberate: the task label carries the line, the
 * scope label does not.
 */
class FrameLabelSitesTest {

  private static StackWalker.StackFrame frame(String cls, String method, int line) {
    return (StackWalker.StackFrame)
        Proxy.newProxyInstance(
            FrameLabelSitesTest.class.getClassLoader(),
            new Class<?>[] {StackWalker.StackFrame.class},
            (proxy, m, args) ->
                switch (m.getName()) {
                  case "getClassName" -> cls;
                  case "getMethodName" -> method;
                  case "getLineNumber" -> line;
                  default -> throw new UnsupportedOperationException(m.getName());
                });
  }

  private static void assertLabels(
      String cls, String method, String taskLabel, String scopeLabel, String pkg) {
    var f = frame(cls, method, 7);
    assertThat(TaskNameDeriver.format(TaskNameDeriver.toCallSite(f))).isEqualTo(taskLabel);
    var scope = ScopeNameDeriver.toDerivedFrame(f);
    assertThat(scope.displayName()).isEqualTo(scopeLabel);
    assertThat(scope.callerPackage()).isEqualTo(pkg);
  }

  @Test
  void aLambdaInAnInnerClass() {
    assertLabels("com.acme.Outer$Inner", "lambda$run$3", "Outer#run:7", "Outer#run", "com.acme");
  }

  @Test
  void aPlainMethodInTheUnnamedPackage() {
    assertLabels("Traced", "main", "Traced#main:7", "Traced#main", "");
  }

  @Test
  void aNestedLambdaKeepsTheEnclosingLambdaName() {
    assertLabels(
        "com.acme.Svc", "lambda$lambda$go$0$1", "Svc#lambda$go$0:7", "Svc#lambda$go$0", "com.acme");
  }
}
