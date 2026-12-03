package com.ionutbanu.scopetracer.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Core's {@link JoinerNames} on its own, without a {@code StructuredTaskScope} (#156): the naming
 * rule for classes that are not built-in, the discovery against a fake interface, and that nothing
 * throws. What the JDK's own factories are named is {@code TracedScopeJoinerTest}'s, on a JDK that
 * has them. The agent's copy has the same test ({@code agent.util.JoinerNamesTest}).
 */
class JoinerNamesTest {

  @AfterEach
  void restoreNamer() {
    JoinerNames.namer = JoinerNames.DEFAULT_NAMER;
  }

  // --- the fake interface discovery searches ---

  /** Stands for {@code Joiner}: its public static methods returning it are the "factories". */
  interface Fake {
    /** Throws: skipped. */
    static Fake throwing() {
      throw new IllegalStateException("refuses");
    }

    /** A parameter that is not an interface: skipped, never called. */
    static Fake nonInterface(String s) {
      return new NeverMade();
    }

    /** Two names, one class: the {@code " or "} form. */
    static Fake first() {
      return new Shared();
    }

    static Fake second() {
      return new Shared();
    }

    /** Takes a proxy it would throw if it called; it only keeps it. */
    static Fake keeps(Function<String, String> fn) {
      return new Kept(fn);
    }

    /** The overload of a factory has the factory's name, not a second one. */
    static Fake keeps(Function<String, String> fn, Supplier<String> more) {
      return new Kept(fn);
    }

    /** Calls the proxy it was given, which throws: skipped. */
    static Fake calls(Supplier<String> s) {
      s.get();
      return new NeverMade();
    }

    /** Returns null: skipped. */
    static Fake nothing() {
      return null;
    }

    /** Does not return the interface: not a factory. */
    static Object notAFactory() {
      return new NeverMade();
    }
  }

  static final class Shared implements Fake {}

  static final class NeverMade implements Fake {}

  record Kept(Function<String, String> fn) implements Fake {}

  @Test
  void discoveryNamesEachFactorysClassAndSkipsTheRest() {
    Map<Class<?>, String> names = JoinerNames.discover(Fake.class);

    assertThat(names)
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(
                Shared.class, "Joiner.first or Joiner.second",
                Kept.class, "Joiner.keeps"));
  }

  @Test
  void aDiscoveredClassIsNamedByItsFactories() {
    var names = JoinerNames.discover(Fake.class);

    assertThat(JoinerNames.nameOf(Shared.class, names)).isEqualTo("Joiner.first or Joiner.second");
    assertThat(JoinerNames.nameOf(Kept.class, names)).isEqualTo("Joiner.keeps");
    assertThat(JoinerNames.nameOf(NeverMade.class, names)).isEqualTo(NeverMade.class.getName());
  }

  /** A discovery that fails as a whole gives no built-in names: every joiner is named by class. */
  @Test
  void aDiscoveryThatFailsAsAWholeNamesByClass() {
    var names = JoinerNames.discoverOrEmpty("com.acme.NoSuchJoiner");

    assertThat(names).isEmpty();
    assertThat(JoinerNames.nameOf(Shared.class, names)).isEqualTo(Shared.class.getName());
  }

  // --- the class rule ---

  static final class FirstWins {}

  @Test
  void otherJoinersAreNamedByTheirBinaryName() {
    Object anonymous = new Object() {};
    record Quorum(int needed) {}
    Object proxy =
        Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] {Runnable.class}, (p, m, a) -> null);

    assertThat(JoinerNames.nameOf(FirstWins.class, Map.of()))
        .isEqualTo("com.ionutbanu.scopetracer.core.JoinerNamesTest$FirstWins");
    assertThat(JoinerNames.nameOf(anonymous.getClass(), Map.of()))
        .isEqualTo("com.ionutbanu.scopetracer.core.JoinerNamesTest$1");
    assertThat(JoinerNames.nameOf(Quorum.class, Map.of()))
        .isEqualTo("com.ionutbanu.scopetracer.core.JoinerNamesTest$1Quorum");
    assertThat(JoinerNames.nameOf(proxy.getClass(), Map.of()))
        .isEqualTo(proxy.getClass().getName())
        .contains("$Proxy");
  }

  /** A hidden class (a lambda) is cut at its first {@code /}, the same on every call. */
  @Test
  void aHiddenClassIsCutAtItsFirstSlash() {
    Runnable lambda = () -> {};
    Class<?> hidden = lambda.getClass();
    assertThat(hidden.isHidden()).isTrue();
    assertThat(hidden.getName()).contains("/");

    String name = JoinerNames.nameOf(hidden, Map.of());

    assertThat(name)
        .isEqualTo(hidden.getName().substring(0, hidden.getName().indexOf('/')))
        .startsWith("com.ionutbanu.scopetracer.core.JoinerNamesTest$$Lambda")
        .doesNotContain("/");
    assertThat(JoinerNames.nameOf(hidden, Map.of())).isEqualTo(name);
    assertThat(JoinerNames.name(lambda)).isEqualTo(name);
  }

  // --- never throws ---

  @Test
  void aNamingThatThrowsGivesNull() {
    JoinerNames.namer =
        j -> {
          throw new IllegalStateException("naming fails");
        };

    assertThat(JoinerNames.name(new FirstWins())).isNull();
  }

  @Test
  void aNullJoinerHasNoName() {
    assertThat(JoinerNames.name(null)).isNull();
  }

  /** The first two namings racing on two threads discover once between them, and agree. */
  @Test
  void discoveryRunsOnceWhenTheFirstNamingsRace() throws Exception {
    var ready = new CountDownLatch(2);
    var go = new CountDownLatch(1);
    var names = new ArrayList<String>();
    var threads = new ArrayList<Thread>();
    for (int i = 0; i < 2; i++) {
      threads.add(
          Thread.ofPlatform()
              .start(
                  () -> {
                    ready.countDown();
                    try {
                      go.await();
                    } catch (InterruptedException e) {
                      Thread.currentThread().interrupt();
                    }
                    String n = JoinerNames.name(new FirstWins());
                    synchronized (names) {
                      names.add(n);
                    }
                  }));
    }
    ready.await();
    go.countDown();
    for (var t : threads) t.join();

    assertThat(names).containsExactly(FirstWins.class.getName(), FirstWins.class.getName());
    assertThat(JoinerNames.DISCOVERIES.get()).isEqualTo(1);
    JoinerNames.name(new FirstWins());
    assertThat(JoinerNames.DISCOVERIES.get()).isEqualTo(1);
  }
}
