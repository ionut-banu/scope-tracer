package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import net.bytebuddy.jar.asm.ClassWriter;
import net.bytebuddy.jar.asm.Label;
import net.bytebuddy.jar.asm.Opcodes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The check that keeps a transformed scope class the JVM would refuse away from it (issue #131):
 * {@link ClassFileCheck}'s rules, and what {@link RejectedClassGuard} hands the JVM.
 */
class RejectedClassGuardTest {

  private static final String SCOPE = "java/util/concurrent/StructuredTaskScope";
  private static final String SCOPE_IMPL = "java/util/concurrent/StructuredTaskScopeImpl";
  private static final String LINE = "[scope-tracer] WARN cannot instrument ";
  private static final String INCOMPLETE = ", the trace will be incomplete: ";

  // --- ClassFileCheck ---

  @ParameterizedTest
  @ValueSource(strings = {SCOPE, SCOPE_IMPL, "java/lang/String", "java/lang/Thread"})
  void theJdksOwnClassesPass(String name) throws Exception {
    assertThat(ClassFileCheck.problem(jdkClass(name))).isNull();
  }

  @Test
  void aWellFormedHandlerPasses() {
    assertThat(ClassFileCheck.problem(withHandler(0, 1, 1))).isNull();
  }

  @Test
  void anEmptyRangeIsTheJvmsIllegalRange() {
    // what #123 produced: a suppress handler around advice with no code
    assertThat(ClassFileCheck.problem(withHandler(0, 0, 1)))
        .isEqualTo("Illegal exception table range (0 to 0) in method m()V");
  }

  @Test
  void aRangePastTheCodeAndAHandlerPastTheCodeAreIllegal() {
    assertThat(ClassFileCheck.problem(withHandler(1, 0, 1)))
        .startsWith("Illegal exception table range (1 to 0)");
    assertThat(ClassFileCheck.problem(withHandler(0, 1, 2)))
        .isEqualTo("Illegal exception table handler (2) in method m()V");
  }

  @Test
  void truncatedOrForeignBytesAreMalformedAndNeverThrow() throws Exception {
    byte[] scope = jdkClass(SCOPE);
    for (int cut : new int[] {0, 3, 10, scope.length / 2, scope.length - 1}) {
      byte[] truncated = Arrays.copyOf(scope, cut);
      assertThatCode(() -> ClassFileCheck.problem(truncated)).doesNotThrowAnyException();
      assertThat(ClassFileCheck.problem(truncated)).as("cut at %d", cut).isNotNull();
    }
    assertThat(ClassFileCheck.problem("not a class".getBytes(StandardCharsets.UTF_8)))
        .isEqualTo("Incompatible magic value");
  }

  // --- RejectedClassGuard ---

  @ParameterizedTest
  @ValueSource(strings = {SCOPE, SCOPE_IMPL})
  void aGoodTransformationIsHandedOnAsItIs(String name) throws Exception {
    var guard = new RejectedClassGuard(new CannotInstrument());
    byte[] original = jdkClass(name);
    byte[] transformed = original.clone();
    var result = new byte[1][];
    List<String> lines = stderrOf(() -> result[0] = guard.check(name, original, transformed));

    assertThat(result[0]).isSameAs(transformed);
    assertThat(lines).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {SCOPE, SCOPE_IMPL})
  void aRejectedTransformationIsWithheldAndNamedOnce(String name) {
    var guard = new RejectedClassGuard(new CannotInstrument());
    byte[] original = withHandler(0, 1, 1);
    byte[] transformed = withHandler(0, 0, 1);
    var results = new byte[3][];
    List<String> lines =
        stderrOf(
            () -> {
              for (int i = 0; i < 3; i++) results[i] = guard.check(name, original, transformed);
            });

    assertThat(Arrays.asList(results)).containsOnlyNulls();
    assertThat(lines)
        .containsExactly(
            LINE
                + name.replace('/', '.')
                + INCOMPLETE
                + RejectedClassGuard.REASON
                + "Illegal exception table range (0 to 0) in method m()V");
  }

  @Test
  void aClassAlreadyNamedIsStillWithheldWithoutASecondLine() {
    var lines = new CannotInstrument();
    var guard = new RejectedClassGuard(lines);
    List<String> printed =
        stderrOf(
            () -> {
              lines.warn("java.util.concurrent.StructuredTaskScopeImpl", "no method matched x");
              assertThat(guard.check(SCOPE_IMPL, withHandler(0, 1, 1), withHandler(0, 0, 1)))
                  .isNull();
            });

    assertThat(printed).hasSize(1).allMatch(l -> l.endsWith("no method matched x"));
  }

  @Test
  void anotherClassIsNeverChecked() {
    var guard = new RejectedClassGuard(new CannotInstrument());
    byte[] broken = withHandler(0, 0, 1);
    List<String> lines =
        stderrOf(
            () -> {
              assertThat(guard.check("com/acme/Foo", withHandler(0, 1, 1), broken))
                  .isSameAs(broken);
              assertThat(guard.check(SCOPE + "$Joiner", withHandler(0, 1, 1), broken))
                  .isSameAs(broken);
              assertThat(guard.check(null, withHandler(0, 1, 1), broken)).isSameAs(broken);
            });

    assertThat(lines).isEmpty();
  }

  @Test
  void aProblemTheOriginalAlreadyHadIsNotTheTransformationsAndPassesOn() {
    var guard = new RejectedClassGuard(new CannotInstrument());
    byte[] original = withHandler(0, 0, 1);
    byte[] transformed = withHandler(0, 0, 1);
    List<String> lines =
        stderrOf(() -> assertThat(guard.check(SCOPE, original, transformed)).isSameAs(transformed));

    assertThat(lines).isEmpty();
  }

  @Test
  void noTransformationAndUnreadableInputPassOnAndNeverThrow() {
    var guard = new RejectedClassGuard(new CannotInstrument());
    byte[] broken = withHandler(0, 0, 1);
    List<String> lines =
        stderrOf(
            () -> {
              assertThat(guard.check(SCOPE, broken, null)).isNull();
              assertThat(guard.check(SCOPE, broken, broken)).isSameAs(broken);
              // the original cannot be read: the check cannot tell, so the bytes pass on
              assertThat(guard.check(SCOPE, null, broken)).isSameAs(broken);
            });

    assertThat(lines).isEmpty();
  }

  // --- helpers ---

  private static byte[] jdkClass(String internalName) throws Exception {
    try (InputStream in = ClassLoader.getSystemResourceAsStream(internalName + ".class")) {
      assertThat(in).as(internalName).isNotNull();
      return in.readAllBytes();
    }
  }

  /**
   * A class with one method {@code m()V} whose code is {@code nop; return} (two bytes) and one
   * exception table entry {@code start, end, handler}, written as given: ASM writes the table
   * without checking it.
   */
  private static byte[] withHandler(int start, int end, int handler) {
    var cw = new ClassWriter(0);
    cw.visit(Opcodes.V1_5, Opcodes.ACC_PUBLIC, "T", null, "java/lang/Object", null);
    var mv = cw.visitMethod(Opcodes.ACC_STATIC, "m", "()V", null, null);
    mv.visitCode();
    Label[] at = {new Label(), new Label(), new Label()};
    mv.visitTryCatchBlock(at[start], at[end], at[handler], "java/lang/Throwable");
    mv.visitLabel(at[0]);
    mv.visitInsn(Opcodes.NOP);
    mv.visitLabel(at[1]);
    mv.visitInsn(Opcodes.RETURN);
    mv.visitLabel(at[2]);
    mv.visitMaxs(1, 0);
    mv.visitEnd();
    cw.visitEnd();
    return cw.toByteArray();
  }

  /** Runs {@code body} with stderr captured; the lines printed. */
  private static List<String> stderrOf(Runnable body) {
    var bytes = new ByteArrayOutputStream();
    PrintStream original = System.err;
    System.setErr(new PrintStream((OutputStream) bytes, true, StandardCharsets.UTF_8));
    try {
      assertThatCode(body::run).doesNotThrowAnyException();
    } finally {
      System.setErr(original);
    }
    return bytes.toString(StandardCharsets.UTF_8).lines().toList();
  }
}
