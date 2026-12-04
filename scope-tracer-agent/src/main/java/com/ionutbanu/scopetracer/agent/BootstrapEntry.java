package com.ionutbanu.scopetracer.agent;

import java.io.File;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * Gets the agent onto the bootstrap class path when its manifest's {@code Boot-Class-Path} did not.
 *
 * <p>{@code Boot-Class-Path} names the fat-jar by its original file name, resolved in the directory
 * of the {@code -javaagent} jar. A renamed copy ({@code agent.jar}) leaves the JVM looking for a
 * file that is not there, which it ignores without a word, and loads {@code ScopeTracerAgent} from
 * the application class loader instead. Advice inlined into {@code StructuredTaskScope} cannot see
 * that loader, so nothing would be traced.
 *
 * <p>{@link #enter} is what {@code premain} does in that case, and all it does: it appends the jar
 * the agent was loaded from to the bootstrap search path, then enters the bootstrap loader's copy
 * of {@code ScopeTracerAgent}, which does the real work, and hands it the jar's path: that copy
 * reads the advice bytes from this jar, because the bootstrap loader serves no resources from a jar
 * appended at runtime. It touches no other agent class, because this copy's classes are not the
 * ones the advice will see: state set here would be invisible there, and package-private access
 * between the two copies fails.
 *
 * <p>The jar it appends is the {@code -javaagent} jar, which is not always the jar this class was
 * loaded from. The JVM loads {@code Premain-Class} through the system class loader, which searches
 * {@code -cp} first, and appends the {@code -javaagent} jar to the end of that loader's path, after
 * every {@code -cp} entry and the jars their {@code Class-Path} attributes list. A scope-tracer jar
 * on {@code -cp} (the thin jar, or another copy of the fat-jar) therefore wins, and its code source
 * is the wrong jar (#128). {@link #chooseJar} takes instead the last copy of {@code
 * ScopeTracerAgent.class} the system class loader lists, unless that copy is reachable from {@code
 * java.class.path}: an entry of it, or a jar its entries' manifest {@code Class-Path} attributes
 * list, directly or through a chain. The JVM does not append a jar that is already reachable, so
 * then the last copy may be any of those jars, and the agent refuses rather than guess (#158): with
 * {@code -cp app.jar}, {@code Class-Path: agent.jar thin.jar} and {@code Class-Path: thin.jar
 * agent.jar} list the same copies in the same order. Entries are resolved as the JVM resolves them,
 * with {@code new URL(base, entry)} and the path decoded, so {@code file:thin.jar} and a name
 * {@code java.net.URI} rejects ({@code ^ [ ] { }}) are followed; an entry that cannot be resolved
 * at all counts as reachable. A last copy that names no jar, as the copy reached through a {@code
 * Class-Path} entry with a {@code #fragment} does ({@code jar:file:} with no {@code !/}), was not
 * appended by the JVM, so with two or more copies the agent refuses too (#171). Copies are compared
 * by real path and the JVM drops a duplicate by URL string, so the same jar reached through a
 * symbolic link ({@code /tmp} against {@code /private/tmp}) refuses although the JVM appended it:
 * conservative, and accepted. The manifests are read only when the last copy is not the running
 * copy and not a {@code -cp} entry, so the common case reads none. Only this version's code makes
 * that choice: an earlier release's jar on {@code -cp} runs its own {@code premain}.
 *
 * <p>It never throws. When the jar cannot be found, opened or appended, or cannot be told apart
 * from the class path, it prints one {@code WARN not tracing} line naming the reason and the two
 * fixes, and starts nothing.
 */
final class BootstrapEntry {

  /** The fat-jar's name when its manifest cannot be read. */
  static final String GENERIC_NAME = "scope-tracer-agent-<version>-agent.jar";

  private static final String BOOT_CLASS_PATH = "Boot-Class-Path";

  private BootstrapEntry() {}

  /**
   * Appends the jar {@code source} names to the bootstrap search path and calls {@code
   * ScopeTracerAgent.premainFromAppendedJar(args, inst, jar)} on the bootstrap loader's copy.
   *
   * @param source the code source of the application class loader's {@code ScopeTracerAgent}.
   */
  static void enter(String args, Instrumentation inst, CodeSource source) {
    enter(args, inst, source, BootstrapEntry::systemCopies, System.getProperty("java.class.path"));
  }

  /**
   * {@link #enter(String, Instrumentation, CodeSource)} with the class loader's copies of {@code
   * ScopeTracerAgent.class} and {@code java.class.path} passed in, so a test can supply them.
   *
   * @param copies every URL of {@code ScopeTracerAgent.class} on the system class loader, in its
   *     search order; it may throw.
   * @param classPath the value of {@code java.class.path}; may be {@code null}.
   */
  static void enter(
      String args,
      Instrumentation inst,
      CodeSource source,
      Callable<List<URL>> copies,
      String classPath) {
    try {
      // Load AgentLog into this copy now, while the jar is not yet on the bootstrap path. Once it
      // is, the application class loader finds every agent class it has not loaded yet in the
      // bootstrap copy, and a first call from here to that copy's package-private AgentLog would
      // fail with IllegalAccessError: neither the info line nor a warning would be printed.
      Class.forName(AgentLog.class.getName(), true, BootstrapEntry.class.getClassLoader());
      if (alreadyStarted(args)) {
        return;
      }
      Path jar = appendAgentJar(source, inst, copies, classPath);
      if (jar == null) {
        return;
      }
      // Package-private, on the other copy: both are in unnamed modules, so setAccessible is
      // allowed. The path goes over as an argument, so the advice bytes come from this jar (#123).
      Method entry =
          Class.forName(ScopeTracerAgent.class.getName(), true, null)
              .getDeclaredMethod(
                  "premainFromAppendedJar", String.class, Instrumentation.class, Path.class);
      entry.setAccessible(true);
      entry.invoke(null, args, inst, jar);
    } catch (InvocationTargetException e) {
      // premain never throws, so this is only for safety: an exception out of it aborts the JVM.
      AgentLog.warn("not tracing: agent startup failed: " + AgentLog.describe(e.getCause()));
    } catch (Throwable t) {
      AgentLog.warn("not tracing: agent startup failed: " + AgentLog.describe(t));
    }
  }

  /**
   * Whether an earlier {@code -javaagent} of the agent already started the bootstrap loader's copy
   * of {@code ScopeTracerAgent}; if so, that copy has printed the already-attached warning (#124).
   * Asked before anything is appended, so the jar is appended once. The bootstrap loader has no
   * copy until a jar is on its path, and a copy that cannot be asked counts as not started: the
   * agent then does what it did before #124.
   */
  private static boolean alreadyStarted(String args) {
    try {
      Method refuse =
          Class.forName(ScopeTracerAgent.class.getName(), false, null)
              .getDeclaredMethod("refuseIfStarted", String.class);
      refuse.setAccessible(true);
      return Boolean.TRUE.equals(refuse.invoke(null, args));
    } catch (Throwable t) {
      return false;
    }
  }

  /**
   * Appends the {@code -javaagent} jar to the bootstrap search path, prints the info line and
   * returns the jar's absolute path, or prints the warning and returns {@code null}.
   */
  private static Path appendAgentJar(
      CodeSource source, Instrumentation inst, Callable<List<URL>> copies, String classPath) {
    URL url = source == null ? null : source.getLocation();
    if (url == null) {
      notTracing("the jar it was loaded from is unknown", GENERIC_NAME, null);
      return null;
    }
    if (!"file".equalsIgnoreCase(url.getProtocol())) {
      notTracing(
          "it was loaded from " + AgentLog.path(url) + ", which is not a local file",
          GENERIC_NAME,
          null);
      return null;
    }
    Path jar = null;
    String expectedName = GENERIC_NAME;
    try {
      // Decoded as the JVM decodes it: a %20, a non-ASCII character, or a ^ or [ that URI rejects
      // in a Class-Path-made code source all survive.
      jar = fileOf(url);
      if (jar == null) {
        throw new java.io.FileNotFoundException(url + " names no local file");
      }
      jar = jar.toAbsolutePath();
      jar = chooseJar(jar, copies, classPath);
      if (jar == null) {
        return null;
      }
      // The JVM reads the jar by name; this handle is only for the manifest and the call.
      try (var file = new JarFile(jar.toFile())) {
        expectedName = expectedName(file);
        inst.appendToBootstrapClassLoaderSearch(file);
      }
    } catch (Throwable t) {
      notTracing(
          "cannot add "
              + AgentLog.path(jar != null ? jar : url)
              + " to it: "
              + AgentLog.describe(t),
          expectedName,
          jar);
      return null;
    }
    AgentLog.info(
        "added "
            + AgentLog.copyablePath(jar)
            + " to the bootstrap class path, because the jar is not named "
            + expectedName);
    return jar;
  }

  /** Reads the {@code Class-Path} attribute of a jar's manifest; a test supplies its own. */
  @FunctionalInterface
  interface ClassPathAttribute {
    /**
     * The value of {@code jar}'s manifest {@code Class-Path}, or {@code null}; may throw.
     *
     * @param jar a regular file, by real path.
     */
    String of(Path jar) throws Exception;
  }

  /**
   * The jar to append: {@code running}, the jar this class was loaded from, unless the system class
   * loader lists a later copy of {@code ScopeTracerAgent.class}. That copy is the {@code
   * -javaagent} jar when the JVM appended it, after every {@code -cp} entry and the jars their
   * manifest {@code Class-Path} attributes list, which it does only when the jar is not reachable
   * from the class path already. So the last copy is chosen, with one info line naming both jars,
   * only when it is not reachable from {@code classPath}: not an entry, and not listed, directly or
   * through a chain, by an entry's manifest {@code Class-Path}. When it is reachable, the {@code
   * -javaagent} jar cannot be told apart from the class path: this prints the {@code WARN not
   * tracing} line, naming the jar whose {@code Class-Path} listed the last copy when one did, and
   * returns {@code null}. When the copies cannot be listed, or there is one copy and it names no
   * jar, the answer is {@code running}, as it was before #128; when there are two or more and the
   * last names no jar, it refuses the same way (#171); when the manifests cannot be read, the last
   * copy is taken as not reachable, as it was before #158. Paths are compared by real path. No
   * manifest is read when the running copy is the last copy or the last copy is an entry of {@code
   * classPath}. Never throws.
   */
  static Path chooseJar(Path running, Callable<List<URL>> copies, String classPath) {
    return chooseJar(running, copies, classPath, BootstrapEntry::classPathAttribute);
  }

  /** {@link #chooseJar(Path, Callable, String)} with the manifest reader passed in, for a test. */
  static Path chooseJar(
      Path running, Callable<List<URL>> copies, String classPath, ClassPathAttribute manifests) {
    List<URL> listed;
    URL lastCopy;
    try {
      listed = copies.call();
      lastCopy = lastOf(listed);
      if (lastCopy == null && (listed == null || listed.isEmpty())) {
        return running;
      }
    } catch (Throwable t) {
      return running;
    }
    Path last;
    try {
      last = jarOf(lastCopy);
    } catch (Throwable t) {
      last = null;
    }
    if (last == null) {
      return lastCopyNamesNoJar(running, listed, lastCopy);
    }
    Reach reach;
    try {
      last = realPath(last);
      if (last.equals(realPath(running))) {
        return running;
      }
      reach = reachedFrom(last, classPath, manifests);
    } catch (Throwable t) {
      return running;
    }
    if (reach != null) {
      notTracing(
          "the -javaagent jar cannot be told apart from the class path, which holds the agent at "
              + AgentLog.path(running)
              + " and at "
              + AgentLog.path(last)
              + reach.describe(),
          expectedName(running, last),
          null);
      return null;
    }
    AgentLog.info(
        "ignoring "
            + AgentLog.copyablePath(running)
            + " on the class path: the -javaagent jar is "
            + AgentLog.copyablePath(last));
    return last;
  }

  /**
   * The answer when the last copy names no local jar: a directory, a {@code jrt:} or remote URL, or
   * a {@code jar:file:} URL with no {@code !/}, which is how the system class loader lists a copy
   * reached through a {@code Class-Path} entry with a {@code #fragment} (#171). The JVM appends the
   * {@code -javaagent} jar as a {@code jar:file:...!/} URL after every other copy, so such a last
   * copy means it appended nothing: the {@code -javaagent} jar is reachable from the class path.
   * With one copy that is the running copy, which is kept; with two or more the agent cannot tell
   * which is its own, so it refuses, naming the last copy by its URL, and returns {@code null}. The
   * rename hint is read from the running jar, else from the first other copy that names a jar.
   */
  private static Path lastCopyNamesNoJar(Path running, List<URL> listed, URL lastCopy) {
    try {
      if (listed.size() < 2) {
        return running;
      }
    } catch (Throwable t) {
      return running;
    }
    notTracing(
        "the -javaagent jar cannot be told apart from the class path, which holds the agent at "
            + AgentLog.path(running)
            + " and at "
            + AgentLog.path(lastCopy)
            + ", which names no jar (a Class-Path entry with a #fragment lists its copy so)",
        expectedName(withMappedCopies(running, listed)),
        null);
    return null;
  }

  /** {@code running}, then every copy in {@code listed} that names a local jar, in order. */
  private static Path[] withMappedCopies(Path running, List<URL> listed) {
    var jars = new ArrayList<Path>();
    jars.add(running);
    try {
      for (URL copy : listed) {
        try {
          Path jar = jarOf(copy);
          if (jar != null) {
            jars.add(jar);
          }
        } catch (Throwable t) {
          // a copy that cannot be read gives no name
        }
      }
    } catch (Throwable t) {
      // the names read so far are enough
    }
    return jars.toArray(new Path[0]);
  }

  /**
   * How the last copy is reachable from the class path: {@code via} is the jar itself for a {@code
   * -cp} entry, else the jar whose manifest {@code Class-Path} lists it or, when {@code
   * unresolved}, has an entry that could not be resolved and might name it.
   */
  record Reach(Path jar, Path via, boolean unresolved) {
    String describe() {
      if (via.equals(jar)) {
        return "";
      }
      return unresolved
          ? " (the Class-Path of " + AgentLog.path(via) + " has an entry that cannot be resolved)"
          : " (listed by the Class-Path of " + AgentLog.path(via) + ")";
    }
  }

  /**
   * How {@code jar} is reachable from {@code classPath}, or {@code null} when it is not. Entries
   * are checked first, so a direct entry reads no manifest; then every jar's {@code Class-Path} is
   * followed breadth first, each file once, so a cycle ends. A {@code Class-Path} entry that cannot
   * be resolved counts as reachable, so the agent refuses rather than guesses, unless another jar
   * lists {@code jar} for certain. A {@code -cp} entry or a manifest that cannot be read is
   * skipped, as the JVM skips it. If the walk itself fails, the answer is {@code null}: the last
   * copy is taken as appended by the JVM, as before #158.
   */
  static Reach reachedFrom(Path jar, String classPath, ClassPathAttribute manifests) {
    if (classPath == null) {
      return null;
    }
    var seen = new HashSet<Path>();
    var queue = new ArrayDeque<Path>();
    for (String entry : classPath.split(File.pathSeparator, -1)) {
      try {
        Path path = realPath(Path.of(entry.isEmpty() ? "." : entry));
        if (path.equals(jar)) {
          return new Reach(jar, jar, false);
        }
        if (seen.add(path)) {
          queue.add(path);
        }
      } catch (Throwable t) {
        // an entry that is not a path cannot be the jar, and lists nothing
      }
    }
    Path unresolvedIn = null;
    try {
      while (!queue.isEmpty()) {
        Path listing = queue.remove();
        Listed listed = listedBy(listing, manifests);
        if (listed.unresolved() && unresolvedIn == null) {
          unresolvedIn = listing;
        }
        for (Path path : listed.jars()) {
          if (path.equals(jar)) {
            return new Reach(jar, listing, false);
          }
          if (seen.add(path)) {
            queue.add(path);
          }
        }
      }
    } catch (Throwable t) {
      // the walk failed as a whole: keep the answer from before #158
      return null;
    }
    return unresolvedIn == null ? null : new Reach(jar, unresolvedIn, true);
  }

  /** The jars a manifest {@code Class-Path} names, and whether an entry could not be resolved. */
  private record Listed(List<Path> jars, boolean unresolved) {
    static final Listed NONE = new Listed(List.of(), false);
  }

  /**
   * The local files {@code listing}'s manifest {@code Class-Path} names, by real path, resolved as
   * the JVM resolves them: whitespace-separated, each {@code new URL(<listing's URL>, entry)}, a
   * {@code file:} URL decoded to a path ({@code file:x.jar} is relative, {@code %20} is a space, a
   * {@code ^} or {@code [} is taken as it is, a query is part of the file name, a fragment is
   * dropped). A missing file, a directory, a URL of another scheme and a {@code file:} URL on
   * another host are left out, as the JVM finds nothing there; so is everything when {@code
   * listing} is not a regular file or its manifest cannot be read. An entry that throws anywhere in
   * between is flagged as unresolved.
   */
  @SuppressWarnings("deprecation") // new URL(URL, String) is how the JVM resolves Class-Path
  private static Listed listedBy(Path listing, ClassPathAttribute manifests) {
    String value;
    URL base;
    try {
      if (!Files.isRegularFile(listing)) {
        return Listed.NONE;
      }
      value = manifests.of(listing);
      base = listing.toUri().toURL();
    } catch (Throwable t) {
      return Listed.NONE;
    }
    if (value == null || value.isBlank()) {
      return Listed.NONE;
    }
    var jars = new ArrayList<Path>();
    boolean unresolved = false;
    for (String entry : value.strip().split("\\s+")) {
      try {
        Path path = fileOf(new URL(base, entry));
        if (path == null) {
          continue;
        }
        path = realPath(path);
        if (Files.isRegularFile(path)) {
          jars.add(path);
        }
      } catch (Throwable t) {
        unresolved = true;
      }
    }
    return new Listed(jars, unresolved);
  }

  /**
   * The local file a {@code file:} URL names, decoded as the JVM decodes it ({@code %XX} as UTF-8,
   * every other character as it is, the query part of the name, the fragment dropped), or {@code
   * null} for a URL of another scheme, or on another host where that names no local file. Throws
   * when the URL cannot be decoded to a path.
   */
  static Path fileOf(URL url) throws Exception {
    if (url == null || !"file".equalsIgnoreCase(url.getProtocol())) {
      return null;
    }
    String path = decode(url.getFile());
    String host = url.getHost();
    boolean local = host == null || host.isEmpty() || "localhost".equalsIgnoreCase(host);
    if (File.separatorChar == '/') {
      return local ? Path.of(path) : null;
    }
    // Windows: a drive letter (/C:/...) or a UNC host, which Path.of(URI) knows how to read.
    return Path.of(new URI("file", local ? null : host, path, null));
  }

  /** {@code s} with each run of {@code %XX} decoded as UTF-8; a malformed escape throws. */
  private static String decode(String s) {
    if (s.indexOf('%') < 0) {
      return s;
    }
    var out = new StringBuilder(s.length());
    var bytes = new java.io.ByteArrayOutputStream();
    int i = 0;
    while (i < s.length()) {
      char c = s.charAt(i);
      if (c != '%') {
        out.append(c);
        i++;
        continue;
      }
      bytes.reset();
      while (i < s.length() && s.charAt(i) == '%') {
        if (i + 2 >= s.length()) {
          throw new IllegalArgumentException("truncated escape in " + s);
        }
        int hi = Character.digit(s.charAt(i + 1), 16);
        int lo = Character.digit(s.charAt(i + 2), 16);
        if (hi < 0 || lo < 0) {
          throw new IllegalArgumentException("malformed escape in " + s);
        }
        bytes.write(hi * 16 + lo);
        i += 3;
      }
      out.append(bytes.toString(java.nio.charset.StandardCharsets.UTF_8));
    }
    return out.toString();
  }

  /** The {@code Class-Path} value of {@code jar}'s manifest, or {@code null}. */
  static String classPathAttribute(Path jar) throws Exception {
    try (var file = new JarFile(jar.toFile(), false)) {
      Manifest manifest = file.getManifest();
      return manifest == null
          ? null
          : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
    }
  }

  /** Every copy of {@code ScopeTracerAgent.class} on the system class loader, in search order. */
  static List<URL> systemCopies() throws Exception {
    return Collections.list(
        ClassLoader.getSystemResources(
            ScopeTracerAgent.class.getName().replace('.', '/') + ".class"));
  }

  static URL lastOf(List<URL> urls) {
    return urls == null || urls.isEmpty() ? null : urls.get(urls.size() - 1);
  }

  /**
   * The local jar a {@code jar:file:...!/...} URL points into, or {@code null} for any other URL (a
   * directory, {@code jrt:}, a remote jar).
   */
  static Path jarOf(URL url) throws Exception {
    if (url == null || !"jar".equalsIgnoreCase(url.getProtocol())) {
      return null;
    }
    String spec = url.getFile();
    int separator = spec.indexOf("!/");
    if (separator < 0) {
      return null;
    }
    // new URL, not new URI: the JVM leaves a ^, [ or { in a Class-Path-made URL as it is.
    @SuppressWarnings("deprecation")
    URL inner = new URL(spec.substring(0, separator));
    return fileOf(inner);
  }

  /** {@code path} with symbolic links resolved, or absolute and normalized if it does not exist. */
  static Path realPath(Path path) {
    try {
      return path.toRealPath();
    } catch (Throwable t) {
      return path.toAbsolutePath().normalize();
    }
  }

  /**
   * The original file name from the first of {@code jars} whose manifest lists one, or {@link
   * #GENERIC_NAME}. The refusal reads the running jar first: in {@code -cp agent.jar:thin.jar} the
   * running copy is the fat-jar, and the last copy is the thin jar, which has no {@code
   * Boot-Class-Path}.
   */
  private static String expectedName(Path... jars) {
    for (Path jar : jars) {
      String name = expectedName(jar);
      if (!GENERIC_NAME.equals(name)) {
        return name;
      }
    }
    return GENERIC_NAME;
  }

  /** The original file name read from {@code jar}'s manifest, or {@link #GENERIC_NAME}. */
  static String expectedName(Path jar) {
    try (var file = new JarFile(jar.toFile())) {
      return expectedName(file);
    } catch (Throwable t) {
      return GENERIC_NAME;
    }
  }

  /** The file name the manifest's {@code Boot-Class-Path} gives, or {@link #GENERIC_NAME}. */
  private static String expectedName(JarFile file) {
    try {
      var manifest = file.getManifest();
      String value =
          manifest == null ? null : manifest.getMainAttributes().getValue(BOOT_CLASS_PATH);
      if (value == null || value.isBlank()) return GENERIC_NAME;
      String first = value.strip().split("\\s+")[0];
      return first.substring(first.lastIndexOf('/') + 1);
    } catch (Throwable t) {
      return GENERIC_NAME;
    }
  }

  private static void notTracing(String reason, String expectedName, Path jar) {
    AgentLog.warn(
        "not tracing: the agent jar is not on the bootstrap class path, and "
            + reason
            + "; rename the jar to "
            + AgentLog.path(expectedName)
            + ", or add -Xbootclasspath/a:"
            + (jar != null ? AgentLog.path(jar) : "<path to the jar>"));
  }
}
