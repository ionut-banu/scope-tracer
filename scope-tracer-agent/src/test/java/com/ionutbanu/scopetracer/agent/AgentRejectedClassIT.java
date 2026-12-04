package com.ionutbanu.scopetracer.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A transformed scope class the JVM would refuse is withheld and named, and the program runs as
 * without the agent (issue #131). Before, the JVM threw {@code ClassFormatError: Illegal exception
 * table range} at the program's first {@code StructuredTaskScope.open}, and scope-tracer said
 * nothing.
 *
 * <p>The refusal is made with #123's mechanism, which ByteBuddy reports as a success: a helper
 * agent listed before scope-tracer renames one advice method in the advice class as it is loaded,
 * so ByteBuddy takes the advice method from the loaded class and its code from the jar's bytes,
 * does not find it there, and leaves an empty {@code suppress} handler range in every advised
 * method. Measured on {@code main} before #131: every case below exited 1 with that {@code
 * ClassFormatError}.
 */
class AgentRejectedClassIT {

  private static final String SCOPE = "java.util.concurrent.StructuredTaskScope";
  private static final String SCOPE_IMPL = "java.util.concurrent.StructuredTaskScopeImpl";
  private static final String CANNOT = ChildJvm.AGENT_PREFIX + " WARN cannot instrument ";
  private static final String INCOMPLETE = ", the trace will be incomplete: ";
  private static final String REJECTED =
      INCOMPLETE + "the JVM would reject the transformed class: Illegal exception table range (";
  private static final String RECORDING_TO = ChildJvm.AGENT_PREFIX + " recording to ";
  private static final String SUBJECT = "mixed-tree";

  /** Renames {@code <advice class>.<method>} to {@code <method>X} in the class as it is loaded. */
  private static final String RENAMER =
      """
      import java.lang.classfile.ClassFile;
      import java.lang.classfile.MethodModel;
      import java.lang.instrument.ClassFileTransformer;
      import java.lang.instrument.Instrumentation;
      import java.security.ProtectionDomain;

      public final class RenamesAdviceMethod {
        public static void premain(String args, Instrumentation inst) {
          String[] a = args.split(":");
          String target = "com/ionutbanu/scopetracer/agent/advice/" + a[0];
          String method = a[1];
          inst.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(Module m, ClassLoader l, String name, Class<?> c,
                ProtectionDomain pd, byte[] bytes) {
              if (!target.equals(name)) return null;
              var cf = ClassFile.of();
              return cf.transformClass(cf.parse(bytes), (cb, ce) -> {
                if (ce instanceof MethodModel mm && mm.methodName().equalsString(method)) {
                  cb.withMethod(method + "X", mm.methodTypeSymbol(), mm.flags().flagsMask(),
                      mb -> mm.forEach(mb::with));
                } else {
                  cb.with(ce);
                }
              });
            }
          });
        }
      }
      """;

  /** An agent whose {@code premain} loads both scope classes. */
  private static final String LOADER =
      """
      public final class LoadsScopeClasses {
        public static void premain(String args, java.lang.instrument.Instrumentation inst)
            throws Exception {
          Class.forName("java.util.concurrent.StructuredTaskScope");
          Class.forName("java.util.concurrent.StructuredTaskScopeImpl");
        }
      }
      """;

  /** An agent whose {@code premain} retransforms both scope classes, twice. */
  private static final String RETRANSFORMER =
      """
      public final class RetransformsScopeClasses {
        public static void premain(String args, java.lang.instrument.Instrumentation inst)
            throws Exception {
          Class<?> scope = Class.forName("java.util.concurrent.StructuredTaskScope");
          Class<?> impl = Class.forName("java.util.concurrent.StructuredTaskScopeImpl");
          inst.retransformClasses(scope, impl);
          inst.retransformClasses(scope, impl);
        }
      }
      """;

  private static Path fatJar;

  @BeforeAll
  static void requireFatJar() {
    String agent = ChildJvm.agentJar();
    assumeTrue(
        agent != null && ChildJvm.testClassesDir() != null,
        "Skipping agent IT: run 'mvn verify' to build the fat-jar and execute these tests.");
    fatJar = Path.of(agent);
  }

  @Test
  void rejectedOpenIsWithheldNamedOnceAndTheProgramRuns(@TempDir Path dir) throws Exception {
    String renamer = renamer(dir, "ScopeOpenAdvice:onOpen");
    Path jfr = dir.resolve("t.jfr");
    var with = run(dir, List.of(renamer, javaagent("record=" + jfr)));

    assertSameProgram(with, run(dir, List.of(renamer)));
    assertThat(with.agentLines()).containsExactly(RECORDING_TO + jfr, lineFor(with, SCOPE));
    assertThat(lineFor(with, SCOPE))
        .startsWith(CANNOT + SCOPE + REJECTED + "0 to 0) in method open(");
    assertThat(linesFor(with, SCOPE_IMPL)).isEmpty();
    assertThat(ScopeEvents.read(jfr).events()).as("scope-tracer events").isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
      strings = {
        "ScopeConstructorAdvice:onConstruct",
        "ForkAdvice:onFork",
        "ScopeCloseAdvice:onClose"
      })
  void rejectedImplIsWithheldNamedOnceAndOpensAreStillRecorded(String advice, @TempDir Path dir)
      throws Exception {
    String renamer = renamer(dir, advice);
    Path jfr = dir.resolve("t.jfr");
    var with = run(dir, List.of(renamer, javaagent("record=" + jfr)));

    assertSameProgram(with, run(dir, List.of(renamer)));
    assertThat(with.agentLines())
        .containsExactly(
            RECORDING_TO + jfr,
            lineFor(with, SCOPE_IMPL),
            ChildJvm.WRITTEN + dir.resolve("t.html"));
    assertThat(lineFor(with, SCOPE_IMPL)).startsWith(CANNOT + SCOPE_IMPL + REJECTED);
    assertThat(linesFor(with, SCOPE)).isEmpty();
    var events = ScopeEvents.read(jfr);
    assertThat(events.ofType(ScopeEvents.SCOPE_OPENED)).isNotEmpty();
    assertThat(events.ofType(ScopeEvents.TASK_FORKED)).isEmpty();
    assertThat(events.ofType(ScopeEvents.SCOPE_CLOSED)).isEmpty();
  }

  @Test
  void retransformedAgainAndVerboseStillOneLine(@TempDir Path dir) throws Exception {
    String renamer = renamer(dir, "ScopeConstructorAdvice:onConstruct");
    String retransformer =
        "-javaagent:" + helperAgent(dir, "RetransformsScopeClasses", RETRANSFORMER);
    var with = run(dir, List.of(renamer, javaagent("html=false"), retransformer));
    var verbose = run(dir, List.of(renamer, javaagent("verbose,html=false"), retransformer));

    var without = run(dir, List.of(renamer, retransformer));
    assertSameProgram(with, without);
    assertSameProgram(verbose, without);
    assertThat(with.agentLines()).containsExactly(lineFor(with, SCOPE_IMPL));
    assertThat(verbose.agentLines()).containsExactly(lineFor(verbose, SCOPE_IMPL));
  }

  @Test
  void alreadyLoadedClassIsWithheldBeforeTheRecordingStarts(@TempDir Path dir) throws Exception {
    String renamer = renamer(dir, "ScopeOpenAdvice:onOpen");
    String loader = "-javaagent:" + helperAgent(dir, "LoadsScopeClasses", LOADER);
    Path jfr = dir.resolve("t.jfr");
    var with = run(dir, List.of(renamer, loader, javaagent("record=" + jfr)));

    assertSameProgram(with, run(dir, List.of(renamer, loader)));
    assertThat(with.agentLines()).containsExactly(lineFor(with, SCOPE), RECORDING_TO + jfr);
    assertThat(lineFor(with, SCOPE)).startsWith(CANNOT + SCOPE + REJECTED);
  }

  // --- helpers ---

  private static ChildJvm.Result run(Path dir, List<String> jvmArgs) throws Exception {
    return ChildJvm.run(dir, jvmArgs, SUBJECT);
  }

  private static List<String> linesFor(ChildJvm.Result run, String type) {
    return run.agentLines().stream().filter(l -> l.startsWith(CANNOT + type + ",")).toList();
  }

  private static String lineFor(ChildJvm.Result run, String type) {
    List<String> lines = linesFor(run, type);
    assertThat(lines).as("lines for %s in%n%s", type, run.stderr()).hasSize(1);
    return lines.get(0);
  }

  /**
   * Same exit code (0), byte-identical stdout, and stderr equal once the agent's own lines and
   * ByteBuddy's {@code verbose} listing are removed. A {@code ClassFormatError} would change all
   * three.
   */
  private static void assertSameProgram(ChildJvm.Result with, ChildJvm.Result without) {
    assertThat(with.exitCode())
        .as("exit code; stderr:%n%s", with.stderr())
        .isEqualTo(without.exitCode())
        .isZero();
    assertThat(with.stdout()).as("stdout").isEqualTo(without.stdout());
    assertThat(programStderr(with.stderr())).isEqualTo(programStderr(without.stderr()));
    assertThat(with.stderr()).doesNotContain("ClassFormatError").doesNotContain("VerifyError");
  }

  private static List<String> programStderr(String stderr) {
    return stderr
        .lines()
        .filter(l -> !l.startsWith(ChildJvm.AGENT_PREFIX) && !l.startsWith("[Byte Buddy]"))
        .toList();
  }

  private static String javaagent(String args) {
    return "-javaagent:" + fatJar + (args.isEmpty() ? "" : "=" + args);
  }

  private static String renamer(Path dir, String adviceAndMethod) throws Exception {
    return "-javaagent:" + helperAgent(dir, "RenamesAdviceMethod", RENAMER) + "=" + adviceAndMethod;
  }

  /** A {@code -javaagent} jar holding {@code className}, with retransformation allowed. */
  private static Path helperAgent(Path dir, String className, String source) throws Exception {
    Path jar = dir.resolve(className + ".jar");
    if (Files.exists(jar)) return jar;
    Path src = dir.resolve(className + "-src").resolve(className + ".java");
    Path classes = Files.createDirectories(dir.resolve(className + "-classes"));
    Files.createDirectories(src.getParent());
    Files.writeString(src, source);
    var err = new ByteArrayOutputStream();
    int rc =
        ToolProvider.getSystemJavaCompiler()
            .run(null, null, err, "-d", classes.toString(), src.toString());
    assertThat(rc).as(err.toString(StandardCharsets.UTF_8)).isZero();
    var manifest = new Manifest();
    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    manifest.getMainAttributes().putValue("Premain-Class", className);
    manifest.getMainAttributes().putValue("Can-Retransform-Classes", "true");
    try (var out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
      var entries = new ArrayList<Path>();
      try (var files = Files.walk(classes)) {
        files.filter(Files::isRegularFile).forEach(entries::add);
      }
      for (Path file : entries) {
        out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
        out.write(Files.readAllBytes(file));
        out.closeEntry();
      }
    }
    return jar;
  }
}
