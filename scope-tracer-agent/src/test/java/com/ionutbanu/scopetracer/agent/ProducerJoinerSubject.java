package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.core.TracedScope;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicInteger;
import jdk.jfr.Recording;

/**
 * The same program run three ways, for {@link ProducerJoinerIT} (#156): {@code args[1]} is {@code
 * "agent"} (plain {@link StructuredTaskScope}s, run with {@code -javaagent}), {@code "traced"}
 * ({@link TracedScope}, no agent) or {@code "plain"} (plain scopes, no agent, nothing recorded).
 * The recording is written to {@code args[0]}.
 *
 * <p>Every scope but the two default-joiner ones is named, under the agent with {@code withName},
 * so both producers record the same {@code scopeName}. The default {@code open()} scope has no name
 * under the agent, which derives {@value #DEFAULT_PLAIN} from this class's frame; {@code
 * TracedScope} is given that name.
 *
 * <p>Prints, one per line: {@code discoveriesBefore=<n>} (built-in discoveries before the first
 * scope), {@code expected <scope>=<name>} for each factory scope, worked out here from the running
 * JDK's factories, {@code outcome <scope>=<what join returned or threw>}, {@code proxyClass=<name>}
 * (the caller's own proxy joiner's class, which differs from JVM to JVM), {@code scopes=<n>} and
 * {@code discoveriesAfter=<n>}.
 */
public final class ProducerJoinerSubject {

  static final String DEFAULT_PLAIN = "ProducerJoinerSubject#defaultPlain";

  private static String mode;
  private static final AtomicInteger SCOPES = new AtomicInteger();

  private ProducerJoinerSubject() {}

  public static void main(String[] args) throws Exception {
    mode = args[1];
    if (mode.equals("plain")) {
      run();
    } else {
      try (var recording = new Recording()) {
        recording.enable("com.ionutbanu.scopetracer.*");
        recording.start();
        run();
        recording.stop();
        recording.dump(Path.of(args[0]));
      }
    }
  }

  private static void run() throws Exception {
    System.out.println("discoveriesBefore=" + discoveries());
    race();
    factories();
    defaultPlain();
    defaultConfig();
    custom();
    failures();
    System.out.println("scopes=" + SCOPES.get());
    System.out.println("discoveriesAfter=" + discoveries());
  }

  /** The first two scopes open at once, on two threads: discovery still runs once. */
  private static void race() throws Exception {
    var ready = new CountDownLatch(2);
    var go = new CountDownLatch(1);
    var threads = new ArrayList<Thread>();
    for (String name : List.of("race-a", "race-b")) {
      threads.add(
          Thread.ofPlatform()
              .start(
                  () -> {
                    ready.countDown();
                    try {
                      go.await();
                      scope(name, Joiner.awaitAllSuccessfulOrThrow(), List.of(() -> "ok"));
                    } catch (Exception e) {
                      throw new IllegalStateException(e);
                    }
                  }));
    }
    ready.await();
    go.countDown();
    for (var t : threads) t.join();
  }

  /** One scope per public static {@code Joiner} factory of the running JDK, overloads included. */
  private static void factories() throws Exception {
    var byClass = new HashMap<Class<?>, TreeSet<String>>();
    var made = new ArrayList<Map.Entry<String, Class<?>>>();
    for (Method m : Joiner.class.getDeclaredMethods()) {
      int mods = m.getModifiers();
      if (!Modifier.isPublic(mods) || !Modifier.isStatic(mods) || m.getReturnType() != Joiner.class)
        continue;
      Object[] args = arguments(m);
      if (args == null) continue;
      String name = "factory-" + m.getName() + "-" + m.getParameterCount();
      Object joiner = invoke(m, args);
      byClass.computeIfAbsent(joiner.getClass(), k -> new TreeSet<>()).add(m.getName());
      made.add(Map.entry(name, joiner.getClass()));
      scope(name, joiner, List.of(() -> "ok"));
    }
    for (var e : made) {
      var names = new ArrayList<String>();
      for (String n : byClass.get(e.getValue())) names.add("Joiner." + n);
      System.out.println("expected " + e.getKey() + "=" + String.join(" or ", names));
    }
  }

  /** {@code open()} with no joiner and no name. */
  private static void defaultPlain() throws Exception {
    String outcome;
    if (mode.equals("traced")) {
      try (var scope = TracedScope.open(DEFAULT_PLAIN)) {
        scope.fork(() -> "ok");
        outcome = describe(scope::join);
      }
    } else {
      try (var scope = StructuredTaskScope.open()) {
        scope.fork(() -> "ok");
        outcome = describe(scope::join);
      }
    }
    done(DEFAULT_PLAIN, outcome);
  }

  /** {@code open(UnaryOperator)} with no joiner. */
  private static void defaultConfig() throws Exception {
    String outcome;
    if (mode.equals("traced")) {
      try (var scope = TracedScope.open("default-config", cfg -> cfg)) {
        scope.fork(() -> "ok");
        outcome = describe(scope::join);
      }
    } else {
      try (var scope = StructuredTaskScope.open(cfg -> cfg.withName("default-config"))) {
        scope.fork(() -> "ok");
        outcome = describe(scope::join);
      }
    }
    done("default-config", outcome);
  }

  /** A static nested joiner class. */
  static final class FirstWins implements Joiner<Object, Object, RuntimeException> {
    private volatile Object first;

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      if (subtask.state() == Subtask.State.SUCCESS && first == null) {
        first = subtask.get();
        return true;
      }
      return false;
    }

    @Override
    public Object result() {
      return first;
    }

    @Override
    public Object timeout() {
      return first;
    }
  }

  /** Wraps {@code Joiner.anySuccessfulOrThrow()}: named by its own class. */
  static final class Delegating implements Joiner<Object, Object, RuntimeException> {
    private final Joiner<Object, Object, ?> inner = Joiner.anySuccessfulOrThrow();

    @Override
    public boolean onFork(Subtask<Object> subtask) {
      return inner.onFork(subtask);
    }

    @Override
    public boolean onComplete(Subtask<Object> subtask) {
      return inner.onComplete(subtask);
    }

    @Override
    public Object result() {
      try {
        return inner.result();
      } catch (Throwable t) {
        throw new IllegalStateException(t);
      }
    }

    @Override
    public Object timeout() {
      try {
        return inner.timeout();
      } catch (Throwable t) {
        throw new IllegalStateException(t);
      }
    }
  }

  private static void custom() throws Exception {
    record Quorum(int needed) implements Joiner<Object, Object, RuntimeException> {
      @Override
      public Object result() {
        return "quorum";
      }

      @Override
      public Object timeout() {
        return "quorum";
      }
    }
    Joiner<Object, Object, RuntimeException> anonymous =
        new Joiner<>() {
          @Override
          public Object result() {
            return "anonymous";
          }

          @Override
          public Object timeout() {
            return "anonymous";
          }
        };
    Joiner<Object, Void, ?> builtIn = Joiner.awaitAllSuccessfulOrThrow();
    Object proxy =
        Proxy.newProxyInstance(
            ProducerJoinerSubject.class.getClassLoader(),
            new Class<?>[] {Joiner.class},
            (p, m, a) -> {
              if (m.getDeclaringClass() == Object.class) {
                return switch (m.getName()) {
                  case "equals" -> p == a[0];
                  case "hashCode" -> System.identityHashCode(p);
                  default -> "caller-proxy";
                };
              }
              try {
                return m.invoke(builtIn, a);
              } catch (InvocationTargetException e) {
                throw e.getCause();
              }
            });
    System.out.println("proxyClass=" + proxy.getClass().getName());

    scope("first-wins", new FirstWins(), List.of(() -> "ok"));
    scope("anonymous", anonymous, List.of(() -> "ok"));
    scope("quorum", new Quorum(1), List.of(() -> "ok"));
    scope("delegating", new Delegating(), List.of(() -> "ok"));
    scope("caller-proxy", proxy, List.of(() -> "ok"));
  }

  /** A failed task under the default joiner and under {@code allSuccessfulOrThrow}. */
  private static void failures() throws Exception {
    scope("fail-default", Joiner.awaitAllSuccessfulOrThrow(), List.of(ProducerJoinerSubject::boom));
    scope("fail-all", Joiner.allSuccessfulOrThrow(), List.of(ProducerJoinerSubject::boom));
  }

  private static Object boom() {
    throw new IllegalStateException("boom");
  }

  // --- harness ---

  @FunctionalInterface
  interface Join {
    Object join() throws Throwable;
  }

  /** Opens {@code name} with {@code joiner} the mode's way, forks {@code tasks}, joins, closes. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  private static void scope(String name, Object joiner, List<Callable<Object>> tasks)
      throws Exception {
    String outcome;
    if (mode.equals("traced")) {
      try (TracedScope scope = TracedScope.open(name, (Joiner) joiner)) {
        for (Callable<Object> task : tasks) scope.fork(task);
        outcome = describe(scope::join);
      }
    } else {
      try (StructuredTaskScope scope =
          StructuredTaskScope.open((Joiner) joiner, cfg -> cfg.withName(name))) {
        for (Callable<Object> task : tasks) scope.fork(task);
        outcome = describe(scope::join);
      }
    }
    done(name, outcome);
  }

  private static void done(String name, String outcome) {
    SCOPES.incrementAndGet();
    System.out.println("outcome " + name + "=" + outcome);
  }

  /** What {@code join} returned or threw, without identities, so the three runs can compare. */
  private static String describe(Join join) {
    try {
      Object result = join.join();
      if (result instanceof List<?> list) {
        var items = new ArrayList<String>();
        for (Object o : list) {
          items.add(o instanceof Subtask<?> s ? "subtask:" + s.state() : String.valueOf(o));
        }
        return "returned " + items;
      }
      return "returned " + result;
    } catch (Throwable t) {
      Throwable cause = t.getCause();
      return "threw "
          + t.getClass().getName()
          + (cause != null
              ? " caused by " + cause.getClass().getName() + ": " + cause.getMessage()
              : ": " + t.getMessage());
    }
  }

  /** A proxy per interface parameter: {@code false} for a predicate, an exception for a mapping. */
  private static Object[] arguments(Method m) {
    var args = new Object[m.getParameterCount()];
    for (int i = 0; i < args.length; i++) {
      Class<?> type = m.getParameterTypes()[i];
      if (!type.isInterface()) return null;
      args[i] =
          Proxy.newProxyInstance(
              ProducerJoinerSubject.class.getClassLoader(),
              new Class<?>[] {type},
              (proxy, method, a) -> {
                if (method.getDeclaringClass() == Object.class) {
                  return switch (method.getName()) {
                    case "equals" -> proxy == a[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> "argument";
                  };
                }
                if (method.getReturnType() == boolean.class) return false;
                return new IllegalStateException("mapped");
              });
    }
    return args;
  }

  private static Object invoke(Method m, Object[] args) throws Exception {
    try {
      return m.invoke(null, args);
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof Exception x) throw x;
      throw e;
    }
  }

  /**
   * How many times the producer's {@code JoinerNames} has discovered the built-in names: the
   * agent's copy under the agent, core's under {@code TracedScope}; {@code -1} in plain mode.
   */
  private static int discoveries() throws Exception {
    String owner =
        switch (mode) {
          case "agent" -> "com.ionutbanu.scopetracer.agent.util.JoinerNames";
          case "traced" -> "com.ionutbanu.scopetracer.core.JoinerNames";
          default -> null;
        };
    if (owner == null) return -1;
    Field f = Class.forName(owner).getDeclaredField("DISCOVERIES");
    f.setAccessible(true);
    return ((AtomicInteger) f.get(null)).get();
  }
}
