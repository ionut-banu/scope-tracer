package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.bytebuddy.dynamic.ClassFileLocator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The bootstrap copy's entry from {@link BootstrapEntry} under a renamed jar (issue #123): the
 * advice bytes come from the jar {@code BootstrapEntry} appended, and when that jar cannot be read
 * the agent does not trace. It never falls back to the system class loader, which would read
 * whatever {@code -cp} has under the advice classes' names (criterion 8).
 */
class ScopeTracerAgentTest {

  private static final String WARN_NOT_TRACING = "[scope-tracer] WARN not tracing: ";
  private static final String EXPERIMENTAL = "net.bytebuddy.experimental";

  private String experimentalBefore;

  @BeforeEach
  void rememberExperimental() {
    experimentalBefore = System.getProperty(EXPERIMENTAL);
    ScopeTracerAgent.STARTED.set(false);
  }

  /** {@code ScopeTracerAgent.start} sets the property for the JVM; a test must not leak it. */
  @AfterEach
  void restoreExperimental() {
    ScopeTracerAgent.STARTED.set(false);
    if (experimentalBefore == null) {
      System.clearProperty(EXPERIMENTAL);
    } else {
      System.setProperty(EXPERIMENTAL, experimentalBefore);
    }
  }

  /** Calls {@code premainFromAppendedJar} with stderr captured; the lines it printed. */
  private static List<String> enterWith(Path jar, List<String> calls) {
    Instrumentation inst =
        (Instrumentation)
            Proxy.newProxyInstance(
                ScopeTracerAgentTest.class.getClassLoader(),
                new Class<?>[] {Instrumentation.class},
                (self, method, args) -> {
                  calls.add(method.getName());
                  throw new UnsupportedOperationException(method.getName());
                });
    var bytes = new ByteArrayOutputStream();
    PrintStream original = System.err;
    System.setErr(new PrintStream((OutputStream) bytes, true, StandardCharsets.UTF_8));
    try {
      assertThatCode(() -> ScopeTracerAgent.premainFromAppendedJar("html=false", inst, jar))
          .doesNotThrowAnyException();
    } finally {
      System.setErr(original);
    }
    return bytes.toString(StandardCharsets.UTF_8).lines().toList();
  }

  @Test
  void appendedJarThatDoesNotExistWarnsOnceAndInstrumentsNothing(@TempDir Path dir) {
    Path missing = dir.resolve("gone.jar");
    var calls = new ArrayList<String>();
    List<String> lines = enterWith(missing, calls);

    assertThat(lines)
        .singleElement()
        .asString()
        .startsWith(WARN_NOT_TRACING)
        .contains("cannot read the advice classes from " + missing + ": ")
        .contains("Exception");
    assertThat(calls).as("Instrumentation calls").isEmpty();
  }

  @Test
  void appendedFileThatIsNotAJarWarnsOnceAndInstrumentsNothing(@TempDir Path dir) throws Exception {
    Path notAJar = Files.writeString(dir.resolve("agent.jar"), "not a zip file");
    var calls = new ArrayList<String>();
    List<String> lines = enterWith(notAJar, calls);

    assertThat(lines)
        .singleElement()
        .asString()
        .startsWith(WARN_NOT_TRACING)
        .contains("cannot read the advice classes from " + notAJar + ": ")
        .contains("ZipException");
    assertThat(calls).as("Instrumentation calls").isEmpty();
  }

  // --- issue #121, criterion 11: closing the jar locator ---

  private static final String CLOSE_FAILURE = "close failed on purpose";
  private static final String INSTALL_FAILURE = "install failed on purpose";

  /**
   * A jar locator that finds nothing (the advice classes' own loader already has their bytes in a
   * unit test) and whose {@code close()} throws, as {@code JarFile.close()} could.
   */
  private static final ClassFileLocator CLOSE_THROWS =
      new ClassFileLocator() {
        @Override
        public Resolution locate(String name) {
          return new Resolution.Illegal(name);
        }

        @Override
        public void close() throws IOException {
          throw new IOException(CLOSE_FAILURE);
        }
      };

  /**
   * An {@code Instrumentation} on which ByteBuddy's {@code installOn} succeeds: retransformation
   * supported, no class loaded yet. Every call is recorded; {@code addTransformer} throws {@code
   * IllegalStateException} when {@code failInstall} is set.
   */
  private static Instrumentation fakeInstrumentation(List<String> calls, boolean failInstall) {
    return (Instrumentation)
        Proxy.newProxyInstance(
            ScopeTracerAgentTest.class.getClassLoader(),
            new Class<?>[] {Instrumentation.class},
            (self, method, args) -> {
              calls.add(method.getName());
              return switch (method.getName()) {
                case "addTransformer" -> {
                  if (failInstall) throw new IllegalStateException(INSTALL_FAILURE);
                  yield null;
                }
                case "isRetransformClassesSupported", "isRedefineClassesSupported" -> true;
                case "getAllLoadedClasses", "getInitiatedClasses" -> new Class<?>[0];
                case "isModifiableClass", "isModifiableModule", "isNativeMethodPrefixSupported" ->
                    false;
                case "hashCode" -> System.identityHashCode(self);
                case "equals" -> self == args[0];
                case "toString" -> "fake Instrumentation";
                default -> method.getReturnType() == boolean.class ? Boolean.FALSE : null;
              };
            });
  }

  /** {@code start} under a renamed jar with {@link #CLOSE_THROWS}; the lines it printed. */
  private static List<String> startWithClosingFailure(Path dir, Instrumentation inst) {
    var bytes = new ByteArrayOutputStream();
    PrintStream original = System.err;
    System.setErr(new PrintStream((OutputStream) bytes, true, StandardCharsets.UTF_8));
    try {
      assertThatCode(
              () ->
                  ScopeTracerAgent.start(
                      "html=false", inst, dir.resolve("agent.jar"), jar -> CLOSE_THROWS))
          .doesNotThrowAnyException();
    } finally {
      System.setErr(original);
    }
    return bytes.toString(StandardCharsets.UTF_8).lines().toList();
  }

  @Test
  void closeThatThrowsAfterASuccessfulInstallIsIgnoredSilently(@TempDir Path dir) {
    var calls = new ArrayList<String>();
    List<String> lines = startWithClosingFailure(dir, fakeInstrumentation(calls, false));

    assertThat(lines).as("stderr").isEmpty();
    assertThat(calls).as("Instrumentation calls").contains("addTransformer");
  }

  @Test
  void installThatThrowsIsNamedAndNotHiddenByAFailingClose(@TempDir Path dir) {
    var calls = new ArrayList<String>();
    List<String> lines = startWithClosingFailure(dir, fakeInstrumentation(calls, true));

    assertThat(lines)
        .as("ByteBuddy's installOn wraps the exception out of addTransformer")
        .containsExactly(
            WARN_NOT_TRACING
                + "instrumentation failed: IllegalStateException: Could not install class file"
                + " transformer; caused by IllegalStateException: "
                + INSTALL_FAILURE);
    assertThat(lines.get(0)).doesNotContain("IOException").doesNotContain(CLOSE_FAILURE);
    assertThat(calls).as("Instrumentation calls").contains("addTransformer");
  }

  // --- issue #132, line D: a cause, and an escaped path ---

  @Test
  void adviceJarThatCannotBeOpenedNamesTheCauseAndEscapesThePath(@TempDir Path dir) {
    Path jar = dir.resolve("a\nb.jar");
    var bytes = new ByteArrayOutputStream();
    PrintStream original = System.err;
    System.setErr(new PrintStream((OutputStream) bytes, true, StandardCharsets.UTF_8));
    try {
      ScopeTracerAgent.start(
          "html=false",
          fakeInstrumentation(new ArrayList<>(), false),
          jar,
          j -> {
            throw new IllegalStateException("cannot open", new IOException("disk gone"));
          });
    } finally {
      System.setErr(original);
    }

    assertThat(bytes.toString(StandardCharsets.UTF_8).lines().toList())
        .containsExactly(
            WARN_NOT_TRACING
                + "cannot read the advice classes from "
                + dir
                + "/a\\nb.jar: IllegalStateException: cannot open; caused by IOException: disk"
                + " gone");
  }

  // --- issue #128, criterion 1: no ByteBuddy type in a signature of ScopeTracerAgent ---

  /**
   * Under a renamed {@code -javaagent} jar the JVM looks {@code premain} up with {@code
   * getDeclaredMethod}, which resolves the signature of every method {@code ScopeTracerAgent}
   * declares. A copy of the class on {@code -cp} with no ByteBuddy beside it (the thin jar) then
   * aborts the JVM if any of them names a ByteBuddy type. Nested classes may.
   */
  @Test
  void noMethodOfScopeTracerAgentNamesAByteBuddyType() {
    var offending = new ArrayList<String>();
    for (Method method : ScopeTracerAgent.class.getDeclaredMethods()) {
      var types = new ArrayList<Class<?>>();
      types.add(method.getReturnType());
      types.addAll(List.of(method.getParameterTypes()));
      types.addAll(List.of(method.getExceptionTypes()));
      for (Class<?> type : types) {
        while (type.isArray()) type = type.getComponentType();
        if (isByteBuddy(type.getName())) offending.add(method + " names " + type.getName());
      }
    }
    assertThat(ScopeTracerAgent.class.getDeclaredMethods()).isNotEmpty();
    assertThat(offending).isEmpty();
  }

  private static boolean isByteBuddy(String name) {
    return name.startsWith("net.bytebuddy.")
        || name.startsWith("com.ionutbanu.scopetracer.shaded.net.bytebuddy.");
  }

  @Test
  void byteBuddyNamesAreRecognisedRelocatedOrNot() {
    assertThat(isByteBuddy(ClassFileLocator.class.getName())).isTrue();
    assertThat(isByteBuddy("com.ionutbanu.scopetracer.shaded.net.bytebuddy.asm.Advice")).isTrue();
    assertThat(isByteBuddy(Path.class.getName())).isFalse();
  }

  // --- issue #124: a second -javaagent ---

  private static final String ALREADY_ATTACHED =
      "the agent is already attached, and the first one's arguments apply";

  /** {@code start} with stderr captured; the lines it printed. */
  private static List<String> startCapturing(String args, Instrumentation inst) {
    var bytes = new ByteArrayOutputStream();
    PrintStream original = System.err;
    System.setErr(new PrintStream((OutputStream) bytes, true, StandardCharsets.UTF_8));
    try {
      assertThatCode(() -> ScopeTracerAgent.start(args, inst, null, jar -> CLOSE_THROWS))
          .doesNotThrowAnyException();
    } finally {
      System.setErr(original);
    }
    return bytes.toString(StandardCharsets.UTF_8).lines().toList();
  }

  @Test
  void secondStartWarnsOnceAndTouchesNothing() {
    var first = new ArrayList<String>();
    assertThat(startCapturing("html=false", fakeInstrumentation(first, false))).isEmpty();
    assertThat(first).contains("addTransformer");

    var second = new ArrayList<String>();
    assertThat(startCapturing("record=b.jfr,bogus", fakeInstrumentation(second, false)))
        .containsExactly(
            "[scope-tracer] WARN ignoring another -javaagent (arguments 'record=b.jfr,bogus'): "
                + ALREADY_ATTACHED);
    assertThat(second).as("Instrumentation calls").isEmpty();
  }

  @Test
  void secondStartWithoutArgumentsSaysSoAndThirdWarnsAgain() {
    startCapturing("html=false", fakeInstrumentation(new ArrayList<>(), false));

    assertThat(startCapturing(null, fakeInstrumentation(new ArrayList<>(), false)))
        .containsExactly("[scope-tracer] WARN ignoring another -javaagent: " + ALREADY_ATTACHED);
    assertThat(startCapturing("", fakeInstrumentation(new ArrayList<>(), false)))
        .containsExactly("[scope-tracer] WARN ignoring another -javaagent: " + ALREADY_ATTACHED);
  }

  @Test
  void argumentsInTheWarningAreEscaped() {
    startCapturing("html=false", fakeInstrumentation(new ArrayList<>(), false));

    assertThat(startCapturing("record=a\nb", fakeInstrumentation(new ArrayList<>(), false)))
        .containsExactly(
            "[scope-tracer] WARN ignoring another -javaagent (arguments 'record=a\\nb'): "
                + ALREADY_ATTACHED);
  }

  @Test
  void refuseIfStartedIsFalseAndSilentBeforeTheFirstStart() {
    var bytes = new ByteArrayOutputStream();
    PrintStream original = System.err;
    System.setErr(new PrintStream((OutputStream) bytes, true, StandardCharsets.UTF_8));
    try {
      assertThat(ScopeTracerAgent.refuseIfStarted("record")).isFalse();
      assertThat(ScopeTracerAgent.STARTED).isFalse();
    } finally {
      System.setErr(original);
    }
    assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
  }
}
