package com.ionutbanu.scopetracer.core;

/**
 * The one rule that turns a stack frame's class and method names into the pieces of a label, shared
 * by {@link TracedScope}'s {@code TaskNameDeriver} and the agent's two derivers, so a recording
 * does not reveal which producer made it. Public only so the agent, which bundles core, can call
 * it; it is not meant for application code.
 *
 * <pre>{@code
 * FrameLabel.simpleName("com.acme.Checkout$Inner");        // "Checkout"
 * FrameLabel.methodName("lambda$charge$0");                 // "charge"
 * FrameLabel.methodName("run");                            // "run"
 * }</pre>
 *
 * <p>Neither method throws for a non-null argument.
 */
public final class FrameLabel {

  private FrameLabel() {}

  /**
   * The simple name of a binary class name: the package stripped, then cut at the first {@code $}
   * (so a frame in {@code Outer$Inner}, or in a lambda body of {@code Outer}, is {@code Outer}). A
   * name that starts with {@code $} is not cut.
   *
   * @param className the class name as {@code StackWalker.StackFrame#getClassName()} reports it
   * @return the label's class part
   */
  public static String simpleName(String className) {
    int dot = className.lastIndexOf('.');
    String simple = dot >= 0 ? className.substring(dot + 1) : className;
    int dollar = simple.indexOf('$');
    return dollar > 0 ? simple.substring(0, dollar) : simple;
  }

  /**
   * The method a frame stands for: a {@code lambda$name$N} synthetic method is unwrapped to {@code
   * name}, any other method name is returned as it is.
   *
   * @param methodName the name as {@code StackWalker.StackFrame#getMethodName()} reports it
   * @return the label's method part
   */
  public static String methodName(String methodName) {
    if (!methodName.startsWith("lambda$")) return methodName;
    String inner = methodName.substring("lambda$".length());
    int lastDollar = inner.lastIndexOf('$');
    return lastDollar > 0 ? inner.substring(0, lastDollar) : inner;
  }
}
