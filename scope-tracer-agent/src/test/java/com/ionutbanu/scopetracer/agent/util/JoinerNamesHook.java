package com.ionutbanu.scopetracer.agent.util;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test-only access to {@link JoinerNames}'s package-private naming hook, for tests outside this
 * package ({@code ScopeOpenAdviceTest}).
 */
public final class JoinerNamesHook {

  private JoinerNamesHook() {}

  /** Makes every naming count itself, then name as usual; returns the count. */
  public static AtomicInteger counting() {
    var count = new AtomicInteger();
    JoinerNames.namer =
        joiner -> {
          count.incrementAndGet();
          return JoinerNames.DEFAULT_NAMER.apply(joiner);
        };
    return count;
  }

  /** Makes every naming throw. */
  public static void failing() {
    JoinerNames.namer =
        joiner -> {
          throw new IllegalStateException("naming fails");
        };
  }

  /** Puts the real naming back. */
  public static void restore() {
    JoinerNames.namer = JoinerNames.DEFAULT_NAMER;
  }
}
