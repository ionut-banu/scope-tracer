package com.ionutbanu.scopetracer.agent.util;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Names the joiner a plain scope was opened with, for {@code ScopeOpenedEvent.joiner} (#156): the
 * agent's copy of core's {@code JoinerNames}, which {@code TracedScope} uses, so a recording does
 * not reveal which producer made it.
 *
 * <ul>
 *   <li>A joiner made by one of the JDK's own factories is {@code Joiner.<factory>}, the name of
 *       the public static method of the running JDK's {@code StructuredTaskScope.Joiner} that makes
 *       it ({@code Joiner.awaitAllSuccessfulOrThrow}). Which class each factory returns is
 *       discovered once per JVM, lazily on the first scope the filter keeps (never in {@code
 *       premain}, so the agent does not load {@code StructuredTaskScope} before the application
 *       does), by calling every public static {@code Joiner} factory with a throwing {@link Proxy}
 *       for each interface parameter. A factory with a parameter that is not an interface, or that
 *       throws, is skipped. When two differently named factories return one class, that class is
 *       named by both, sorted and joined by {@code " or "}.
 *   <li>Any other joiner is named by {@link Class#getName()}, the JVM binary name, uncut. A hidden
 *       class is cut at its first {@code /}.
 * </ul>
 *
 * <p>Nothing here throws: a joiner that cannot be named is {@code null}, and a discovery that fails
 * as a whole leaves every joiner named by its class.
 *
 * <p>Names no preview API: {@code Joiner} is looked up by name and the joiner is taken as {@code
 * Object}, so the class is not stamped with the preview minor version ({@code
 * AgentClassFilesTest}). {@code ProducerJoinerIT} runs one program under each producer and fails if
 * this copy and core's stop agreeing.
 *
 * <p>This class must be accessible from the bootstrap classloader (it is included in the agent
 * fat-jar listed on {@code Boot-Class-Path}).
 */
public final class JoinerNames {

  /** The JDK's joiner interface, looked up by name. */
  static final String JOINER_INTERFACE = "java.util.concurrent.StructuredTaskScope$Joiner";

  /** What every built-in name starts with. */
  static final String PREFIX = "Joiner.";

  /** How many times the built-in names have been discovered in this JVM: at most once. */
  static final AtomicInteger DISCOVERIES = new AtomicInteger();

  /**
   * The naming function {@link #name(Object)} calls; a test replaces it with one that throws or
   * counts, and puts {@link #DEFAULT_NAMER} back.
   */
  static volatile Function<Object, String> namer;

  static final Function<Object, String> DEFAULT_NAMER =
      joiner -> nameOf(joiner.getClass(), BuiltIns.NAMES);

  static {
    namer = DEFAULT_NAMER;
  }

  private JoinerNames() {}

  /** Discovered on first use: the JVM runs a class initializer once, however many threads race. */
  private static final class BuiltIns {
    static final Map<Class<?>, String> NAMES = discovered();

    private static Map<Class<?>, String> discovered() {
      DISCOVERIES.incrementAndGet();
      return discoverOrEmpty(JOINER_INTERFACE);
    }
  }

  /**
   * The joiner name of {@code joiner}, or {@code null} when it is {@code null} or naming it failed.
   * Never throws. Called by {@code ScopeOpenAdvice}, which is inlined into the JDK, hence public.
   */
  public static String name(Object joiner) {
    if (joiner == null) return null;
    try {
      return namer.apply(joiner);
    } catch (Throwable t) {
      return null;
    }
  }

  /**
   * The name of a joiner of class {@code cls}: its built-in name in {@code builtIns}, else its
   * binary name, cut at the first {@code /} for a hidden class.
   */
  static String nameOf(Class<?> cls, Map<Class<?>, String> builtIns) {
    String builtIn = builtIns.get(cls);
    if (builtIn != null) return builtIn;
    String name = cls.getName();
    if (cls.isHidden()) {
      int slash = name.indexOf('/');
      if (slash >= 0) name = name.substring(0, slash);
    }
    return name;
  }

  /**
   * {@link #discover(Class)} of the interface named {@code interfaceName}, loaded by the bootstrap
   * loader; an empty map when anything about it fails, so every joiner is then named by its class.
   */
  static Map<Class<?>, String> discoverOrEmpty(String interfaceName) {
    try {
      return discover(Class.forName(interfaceName, false, null));
    } catch (Throwable t) {
      return Map.of();
    }
  }

  /**
   * Calls every public static method of {@code iface} that returns {@code iface}, and maps the
   * class of each result to the method's name, with {@link #PREFIX}. An interface parameter gets a
   * {@link Proxy} that throws if called; a method with any other parameter, or that throws or
   * returns {@code null}, is skipped. A class two differently named methods return gets both names,
   * sorted, joined by {@code " or "}.
   *
   * @throws RuntimeException when {@code iface} itself cannot be searched (say it is {@code null})
   */
  static Map<Class<?>, String> discover(Class<?> iface) {
    var names = new HashMap<Class<?>, TreeSet<String>>();
    for (Method method : iface.getDeclaredMethods()) {
      int mods = method.getModifiers();
      if (!Modifier.isPublic(mods)
          || !Modifier.isStatic(mods)
          || method.isSynthetic()
          || method.getReturnType() != iface) {
        continue;
      }
      Object joiner;
      try {
        Object[] args = arguments(method);
        if (args == null) continue;
        joiner = method.invoke(null, args);
      } catch (Throwable t) {
        continue;
      }
      if (joiner == null) continue;
      names.computeIfAbsent(joiner.getClass(), k -> new TreeSet<>()).add(method.getName());
    }
    var result = new HashMap<Class<?>, String>();
    for (var entry : names.entrySet()) {
      var joined = new StringBuilder();
      for (String factory : entry.getValue()) {
        if (!joined.isEmpty()) joined.append(" or ");
        joined.append(PREFIX).append(factory);
      }
      result.put(entry.getKey(), joined.toString());
    }
    return Map.copyOf(result);
  }

  /** A throwing proxy per parameter, or {@code null} when a parameter is not an interface. */
  private static Object[] arguments(Method method) {
    Class<?>[] types = method.getParameterTypes();
    Object[] args = new Object[types.length];
    for (int i = 0; i < types.length; i++) {
      Class<?> type = types[i];
      if (!type.isInterface()) return null;
      ClassLoader loader =
          type.getClassLoader() != null
              ? type.getClassLoader()
              : ClassLoader.getSystemClassLoader();
      args[i] =
          Proxy.newProxyInstance(
              loader,
              new Class<?>[] {type},
              (proxy, m, a) -> {
                throw new UnsupportedOperationException(
                    "scope-tracer: a joiner factory called its argument while being discovered");
              });
    }
    return args;
  }
}
