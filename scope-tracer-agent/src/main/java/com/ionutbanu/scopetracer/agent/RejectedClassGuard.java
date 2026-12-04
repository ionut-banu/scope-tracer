package com.ionutbanu.scopetracer.agent;

import java.lang.instrument.IllegalClassFormatException;
import java.security.ProtectionDomain;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.agent.builder.ResettableClassFileTransformer;

/**
 * Keeps a transformed {@code java.util.concurrent.StructuredTaskScope} or {@code
 * java.util.concurrent.StructuredTaskScopeImpl} that the JVM would refuse away from the JVM (issue
 * #131). ByteBuddy reports such a transformation as a success, so no listener can see it, and the
 * JVM's {@code ClassFormatError} only comes at the program's first {@code StructuredTaskScope.open}
 * (#123). Instead, the transformer ByteBuddy installs is wrapped: the bytes it returns for one of
 * the two scope classes go through {@link ClassFileCheck} first, and when they fail it the wrapper
 * returns {@code null}, so the JVM keeps the class as it was, and prints one line:
 *
 * <pre>{@code
 * [scope-tracer] WARN cannot instrument java.util.concurrent.StructuredTaskScope, the trace will be incomplete: the JVM would reject the transformed class: Illegal exception table range (0 to 0) in method open(...)...
 * }</pre>
 *
 * <p>The program then runs exactly as without the agent, and that class's events are lost, as when
 * ByteBuddy cannot transform it (#121). The line shares {@link CannotInstrument} with the
 * listeners, so a class gets at most one {@code cannot instrument} line per JVM.
 *
 * <p>Only a problem the transformation introduced counts: when the original bytes fail the check
 * too, the transformed bytes are passed on unchanged, so a gap in the check can never turn a
 * working trace off. Every other class is passed on unchecked and costs one string comparison. It
 * keeps no {@code Class} or {@code ClassLoader} reference and never throws: a failure inside the
 * check passes the transformed bytes on, as before #131.
 */
final class RejectedClassGuard implements AgentBuilder.TransformerDecorator {

  static final String REASON = "the JVM would reject the transformed class: ";

  private static final String SCOPE = TransformFailureListener.SCOPE.replace('.', '/');
  private static final String SCOPE_IMPL = TransformFailureListener.SCOPE_IMPL.replace('.', '/');

  /** The one the agent installs, sharing the listeners' once-per-class state. */
  static final RejectedClassGuard INSTANCE = new RejectedClassGuard(CannotInstrument.SHARED);

  private final CannotInstrument lines;

  RejectedClassGuard(CannotInstrument lines) {
    this.lines = lines;
  }

  @Override
  public ResettableClassFileTransformer decorate(ResettableClassFileTransformer transformer) {
    return new Guarded(transformer, this);
  }

  /**
   * What the wrapper returns to the JVM for {@code internalName}, whose bytes were {@code original}
   * and which ByteBuddy turned into {@code transformed} ({@code null}: not transformed).
   */
  byte[] check(String internalName, byte[] original, byte[] transformed) {
    try {
      if (transformed == null || transformed == original) return transformed;
      if (!SCOPE.equals(internalName) && !SCOPE_IMPL.equals(internalName)) return transformed;
      String problem = ClassFileCheck.problem(transformed);
      if (problem == null) return transformed;
      // not the transformation's doing: a gap in the check, not a reason to stop tracing
      if (ClassFileCheck.problem(original) != null) return transformed;
      lines.warn(internalName.replace('/', '.'), REASON + problem);
      return null;
    } catch (Throwable t) {
      return transformed;
    }
  }

  /**
   * ByteBuddy's transformer with {@link #check} applied to its result. {@code WithDelegation}
   * forwards everything else ({@code reset}, the transformer iterator) to it.
   */
  static final class Guarded extends ResettableClassFileTransformer.WithDelegation {

    private final RejectedClassGuard guard;

    Guarded(ResettableClassFileTransformer transformer, RejectedClassGuard guard) {
      super(transformer);
      this.guard = guard;
    }

    @Override
    public byte[] transform(
        Module module,
        ClassLoader loader,
        String internalName,
        Class<?> redefined,
        ProtectionDomain domain,
        byte[] classFile)
        throws IllegalClassFormatException {
      return guard.check(
          internalName,
          classFile,
          classFileTransformer.transform(
              module, loader, internalName, redefined, domain, classFile));
    }

    @Override
    public byte[] transform(
        ClassLoader loader,
        String internalName,
        Class<?> redefined,
        ProtectionDomain domain,
        byte[] classFile)
        throws IllegalClassFormatException {
      return guard.check(
          internalName,
          classFile,
          classFileTransformer.transform(loader, internalName, redefined, domain, classFile));
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof Guarded g
          && g.guard == guard
          && g.classFileTransformer.equals(classFileTransformer);
    }

    @Override
    public int hashCode() {
      return classFileTransformer.hashCode();
    }
  }
}
