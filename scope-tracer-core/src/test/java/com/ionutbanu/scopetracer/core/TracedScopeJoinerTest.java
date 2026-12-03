package com.ionutbanu.scopetracer.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.stream.Collectors;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code ScopeOpened.joiner} from {@link TracedScope} (#156), real scopes under a real recording:
 * the JDK's own joiners are {@code Joiner.<factory>}, found here by reflection over the running
 * JDK's {@link Joiner} so that no implementation class is written down and the JDK 28 early-access
 * job checks the same rule; any other joiner is its binary class name; never the forwarding joiner.
 */
class TracedScopeJoinerTest {

  private static final String OPENED = "com.ionutbanu.scopetracer.ScopeOpened";

  @TempDir Path tempDir;

  @AfterEach
  void restoreNamer() {
    JoinerNames.namer = JoinerNames.DEFAULT_NAMER;
  }

  // --- the JDK's own joiners ---

  /** One public static {@code Joiner} factory of the running JDK, with arguments to call it. */
  record Factory(Method method, Object[] args) {
    Object make() throws Exception {
      try {
        return method.invoke(null, args);
      } catch (InvocationTargetException e) {
        if (e.getCause() instanceof Exception x) throw x;
        throw e;
      }
    }

    String scopeName() {
      return "factory-" + method.getName() + "-" + method.getParameterCount();
    }
  }

  /**
   * Every public static method of {@link Joiner} returning {@code Joiner}, each interface parameter
   * given a proxy that answers {@code false} for a predicate and an exception for a mapping
   * function; a factory with any other parameter is not one the rule names.
   */
  static List<Factory> factories() {
    var factories = new ArrayList<Factory>();
    for (Method m : Joiner.class.getDeclaredMethods()) {
      int mods = m.getModifiers();
      if (!Modifier.isPublic(mods) || !Modifier.isStatic(mods) || m.getReturnType() != Joiner.class)
        continue;
      var args = new Object[m.getParameterCount()];
      boolean callable = true;
      for (int i = 0; i < args.length; i++) {
        Class<?> type = m.getParameterTypes()[i];
        if (!type.isInterface()) {
          callable = false;
          break;
        }
        args[i] =
            Proxy.newProxyInstance(
                TracedScopeJoinerTest.class.getClassLoader(),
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
      if (callable) factories.add(new Factory(m, args));
    }
    return factories;
  }

  /**
   * What each factory's joiner must be named, worked out here from the factories themselves: the
   * factory's name, or every name whose factory returns that class, sorted, joined by {@code " or
   * "}.
   */
  static Map<Class<?>, String> expectedNames(List<Factory> factories) throws Exception {
    var byClass = new HashMap<Class<?>, TreeSet<String>>();
    for (var f : factories) {
      byClass.computeIfAbsent(f.make().getClass(), k -> new TreeSet<>()).add(f.method().getName());
    }
    var names = new HashMap<Class<?>, String>();
    byClass.forEach(
        (cls, set) ->
            names.put(
                cls, set.stream().map(n -> "Joiner." + n).collect(Collectors.joining(" or "))));
    return names;
  }

  @Test
  void everyFactoryOfTheRunningJdkIsNamedByItsFactory() throws Exception {
    var factories = factories();
    assertThat(factories)
        .extracting(f -> f.method().getName())
        .contains("awaitAllSuccessfulOrThrow", "anySuccessfulOrThrow", "allSuccessfulOrThrow");
    assertThat(factories)
        .as("a function-taking overload")
        .anySatisfy(f -> assertThat(f.method().getParameterCount()).isPositive());
    var expected = expectedNames(factories);

    var opened =
        joinersByScope(
            () -> {
              for (var f : factories) {
                @SuppressWarnings({"unchecked", "rawtypes"})
                Joiner<Object, Object, Exception> joiner = (Joiner) f.make();
                try (var scope = TracedScope.open(f.scopeName(), joiner)) {
                  scope.fork(() -> "ok");
                  scope.join();
                }
              }
            });

    for (var f : factories) {
      String want = expected.get(f.make().getClass());
      assertThat(want).isNotNull().contains("Joiner." + f.method().getName());
      assertThat(opened).containsEntry(f.scopeName(), want);
    }
  }

  @Test
  void theDefaultJoinerIsAwaitAllSuccessfulOrThrow() throws Exception {
    String want = expectedNames(factories()).get(Joiner.awaitAllSuccessfulOrThrow().getClass());
    assertThat(want).contains("Joiner.awaitAllSuccessfulOrThrow");

    var opened =
        joinersByScope(
            () -> {
              try (var scope = TracedScope.open("default-plain")) {
                scope.fork(() -> "ok");
                scope.join();
              }
              try (var scope = TracedScope.open("default-config", cfg -> cfg)) {
                scope.fork(() -> "ok");
                scope.join();
              }
            });

    assertThat(opened).containsEntry("default-plain", want).containsEntry("default-config", want);
  }

  // --- any other joiner ---

  /** A static nested joiner class. */
  static final class FirstWins implements Joiner<String, String, RuntimeException> {
    private volatile String first;

    @Override
    public boolean onComplete(Subtask<String> subtask) {
      if (subtask.state() == Subtask.State.SUCCESS && first == null) {
        first = subtask.get();
        return true;
      }
      return false;
    }

    @Override
    public String result() {
      return first;
    }

    @Override
    public String timeout() {
      return first;
    }
  }

  /** Wraps a built-in joiner: named by its own class, never the built-in's. */
  static final class Delegating implements Joiner<String, String, RuntimeException> {
    private final Joiner<String, String, ?> inner = Joiner.anySuccessfulOrThrow();

    @Override
    public boolean onFork(Subtask<String> subtask) {
      return inner.onFork(subtask);
    }

    @Override
    public boolean onComplete(Subtask<String> subtask) {
      return inner.onComplete(subtask);
    }

    @Override
    public String result() {
      try {
        return inner.result();
      } catch (Throwable t) {
        throw new IllegalStateException(t);
      }
    }

    @Override
    public String timeout() {
      try {
        return inner.timeout();
      } catch (Throwable t) {
        throw new IllegalStateException(t);
      }
    }
  }

  @Test
  void otherJoinersAreNamedByTheirBinaryClassName() throws Exception {
    record Quorum(int needed) implements Joiner<String, String, RuntimeException> {
      @Override
      public String result() {
        return "quorum";
      }

      @Override
      public String timeout() {
        return "quorum";
      }
    }
    Joiner<String, String, RuntimeException> anonymous =
        new Joiner<>() {
          @Override
          public String result() {
            return "anonymous";
          }

          @Override
          public String timeout() {
            return "anonymous";
          }
        };
    Joiner<String, Void, ?> builtIn = Joiner.awaitAllSuccessfulOrThrow();
    @SuppressWarnings("unchecked")
    Joiner<String, Void, RuntimeException> proxy =
        (Joiner<String, Void, RuntimeException>)
            Proxy.newProxyInstance(
                TracedScopeJoinerTest.class.getClassLoader(),
                new Class<?>[] {Joiner.class},
                (p, m, a) -> {
                  if (m.getDeclaringClass() == Object.class) {
                    return switch (m.getName()) {
                      case "equals" -> p == a[0];
                      case "hashCode" -> System.identityHashCode(p);
                      default -> "proxy";
                    };
                  }
                  try {
                    return m.invoke(builtIn, a);
                  } catch (InvocationTargetException e) {
                    throw e.getCause();
                  }
                });

    var opened =
        joinersByScope(
            () -> {
              try (var scope = TracedScope.open("nested", new FirstWins())) {
                scope.fork(() -> "ok");
                scope.join();
              }
              try (var scope = TracedScope.open("anonymous", anonymous)) {
                scope.fork(() -> "ok");
                scope.join();
              }
              try (var scope = TracedScope.open("local", new Quorum(1))) {
                scope.fork(() -> "ok");
                scope.join();
              }
              try (var scope = TracedScope.open("delegating", new Delegating())) {
                scope.fork(() -> "ok");
                scope.join();
              }
              try (var scope = TracedScope.open("proxy", proxy)) {
                scope.fork(() -> "ok");
                scope.join();
              }
            });

    String self = TracedScopeJoinerTest.class.getName();
    assertThat(opened)
        .containsEntry("nested", self + "$FirstWins")
        .containsEntry("anonymous", anonymous.getClass().getName())
        .containsEntry("local", self + "$1Quorum")
        .containsEntry("delegating", self + "$Delegating")
        .containsEntry("proxy", proxy.getClass().getName());
    assertThat(anonymous.getClass().getName()).matches("\\Q" + self + "\\E\\$\\d+");
    assertThat(proxy.getClass().getName()).contains("$Proxy");
  }

  /** The forwarding joiner never shows: no scope names {@code CancelRecordingJoiner} or a proxy. */
  @Test
  void theForwardingJoinerIsNeverRecorded() throws Exception {
    var opened =
        joinersByScope(
            () -> {
              try (var scope = TracedScope.open("plain")) {
                scope.fork(() -> "ok");
                scope.join();
              }
              try (var scope = TracedScope.open("custom", new FirstWins())) {
                scope.fork(() -> "ok");
                scope.join();
              }
            });

    assertThat(opened.values())
        .hasSize(2)
        .allSatisfy(
            j ->
                assertThat(j)
                    .isNotNull()
                    .doesNotContain("CancelRecordingJoiner")
                    .doesNotContain("$Proxy"));
  }

  /** A naming that fails still commits {@code ScopeOpened}, with {@code joiner} {@code null}. */
  @Test
  void aNamingThatFailsStillOpensTheScope() throws Exception {
    JoinerNames.namer =
        j -> {
          throw new IllegalStateException("naming fails");
        };
    var result = new String[1];

    var events =
        record(
            () -> {
              try (var scope = TracedScope.open("unnamed", new FirstWins())) {
                scope.fork(() -> "ok");
                result[0] = scope.join();
              }
            });

    assertThat(result[0]).isEqualTo("ok");
    var opened = events.stream().filter(e -> e.getEventType().getName().equals(OPENED)).toList();
    assertThat(opened).singleElement().satisfies(e -> assertThat(e.getString("joiner")).isNull());
  }

  // --- harness ---

  @FunctionalInterface
  interface Body {
    void run() throws Exception;
  }

  private List<RecordedEvent> record(Body body) throws Exception {
    var jfr = tempDir.resolve("joiner-" + System.nanoTime() + ".jfr");
    try (var recording = new Recording()) {
      recording.enable("com.ionutbanu.scopetracer.*");
      recording.start();
      try {
        body.run();
      } finally {
        recording.stop();
        recording.dump(jfr);
      }
    }
    return RecordingFile.readAllEvents(jfr);
  }

  /** {@code scopeName -> joiner} of every {@code ScopeOpened} recorded while {@code body} ran. */
  private Map<String, String> joinersByScope(Body body) throws Exception {
    var byScope = new LinkedHashMap<String, String>();
    for (var e : record(body)) {
      if (!e.getEventType().getName().equals(OPENED)) continue;
      assertThat(byScope).as("one scope per name").doesNotContainKey(e.getString("scopeName"));
      byScope.put(e.getString("scopeName"), e.getString("joiner"));
    }
    return byScope;
  }
}
