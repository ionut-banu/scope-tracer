package com.ionutbanu.scopetracer.agent;

import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Run by {@link AgentPoolFlagIT} in a child JVM with the agent attached. It reaches the agent's
 * {@code PreviewClassFileReader.POOL} on the bootstrap class path by reflection (the agent's own
 * package is not relocated, ByteBuddy is), hands the pool's reader a class file whose version is
 * above ByteBuddy's latest with the preview minor {@code 0xFFFF}, through the one-argument {@code
 * make} the pool calls, and prints {@code read} or {@code refused: <message>}.
 *
 * <p>ByteBuddy reads such a class file only when its experimental flag is set, which {@code
 * premain} does; the flag is frozen in a static the first time ByteBuddy reads a class.
 */
public final class PoolFlagSubject {

  static final String READ = "read";
  static final String REFUSED = "refused: ";

  private PoolFlagSubject() {}

  public static void main(String[] args) throws Exception {
    byte[] bytes;
    try (InputStream in = PoolFlagSubject.class.getResourceAsStream("PoolFlagSubject.class")) {
      bytes = in.readAllBytes();
    }
    // major 100, minor 0xFFFF: above any ByteBuddy release, and a preview class file
    bytes[4] = (byte) 0xFF;
    bytes[5] = (byte) 0xFF;
    bytes[6] = 0;
    bytes[7] = 100;

    Class<?> reader =
        Class.forName("com.ionutbanu.scopetracer.agent.PreviewClassFileReader", true, null);
    var poolField = reader.getDeclaredField("POOL");
    poolField.setAccessible(true);
    Object pool = poolField.get(null);
    Method readerOfPool = pool.getClass().getDeclaredMethod("reader");
    readerOfPool.setAccessible(true);
    Object factory = readerOfPool.invoke(pool);
    Method make = factory.getClass().getDeclaredMethod("make", byte[].class);
    make.setAccessible(true);
    try {
      make.invoke(factory, (Object) bytes);
      System.out.println(READ);
    } catch (InvocationTargetException e) {
      System.out.println(REFUSED + e.getCause());
    }
  }
}
