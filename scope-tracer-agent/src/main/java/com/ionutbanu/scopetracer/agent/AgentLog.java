package com.ionutbanu.scopetracer.agent;

/**
 * Minimal logger for {@code [scope-tracer]}-prefixed user-facing messages emitted by the agent
 * itself.
 *
 * <p>The agent is loaded on the JVM bootstrap classloader and may run alongside a host application
 * that brings its own SLF4J binding. To avoid binding-version conflicts and noisy multi-binding
 * warnings, the agent does <b>not</b> go through SLF4J for its own diagnostics. Messages are
 * written to {@code System.err} with a fixed prefix so operators can grep for them. The host app's
 * own logging is untouched.
 *
 * <p>Levels:
 *
 * <ul>
 *   <li>{@code info} — always emitted. Used for one-off operational confirmations (e.g. "HTML
 *       report written to ...").
 *   <li>{@code warn} — always emitted, one line. Used for recoverable errors that did not crash the
 *       JVM (e.g. auto-HTML failure). A line that names an exception builds its reason with {@link
 *       #describe}, never a stack trace.
 *   <li>{@code debug} — the verbose-only lines (why an auto-HTML report was skipped). Gated on the
 *       parsed {@code verbose} agent argument, set by {@code ScopeTracerAgent.start}; until then,
 *       and when the argument is absent or malformed, on {@code -Dscopetracer.agent.verbose=true}.
 *       {@code verbose=false} beats the property. Otherwise dropped.
 * </ul>
 *
 * <p>Every path, argument value, type name and message in a WARN line goes through {@link #escape},
 * which follows the same rules as the analyzer's {@code CliText} (#136), so the two tools' stderr
 * lines read the same way. INFO and DEBUG lines print a path as it is unless it contains a code
 * point that would be escaped other than {@code \}, and then escape it whole ({@link
 * #copyablePath}, #135).
 */
final class AgentLog {

  private static final String PREFIX = "[scope-tracer] ";
  private static final boolean PROPERTY = Boolean.getBoolean("scopetracer.agent.verbose");

  /**
   * The parsed {@code verbose} value, or {@code null} until {@code start} sets it. Volatile: it is
   * read on the auto-HTML thread and on JFR's shutdown-hook thread.
   */
  private static volatile Boolean verbose;

  private AgentLog() {}

  /** Sets the debug gate from the parsed arguments; {@code null} goes back to the property. */
  static void setVerbose(Boolean value) {
    verbose = value;
  }

  static void info(String msg) {
    System.err.println(PREFIX + msg);
  }

  static void warn(String msg) {
    System.err.println(PREFIX + "WARN " + msg);
  }

  /**
   * Longest an escaped type name or message gets in {@link #describe}, before {@code ...}: the same
   * bound as the analyzer's {@code CliText.MAX_PART} (#136).
   */
  static final int MAX_PART = 1_000;

  /** Entries {@link #describe} prints: the throwable and three causes. */
  private static final int MAX_ENTRIES = 4;

  /**
   * The reason a WARN line gives for {@code t}: {@code Type: message}, then {@code ; caused by
   * Type: message} for each cause, at most four entries and then {@code ; caused by ...}. It never
   * throws, never prints a stack trace or suppressed exceptions, and never calls {@code toString()}
   * or {@code getLocalizedMessage()} except to leave out a message that only repeats its cause.
   *
   * <p>{@code Type} is the simple class name, or the binary name when that is empty. A {@code null}
   * or blank message is left out with its {@code : }. Types and messages are {@link #escape
   * escaped} and cut at {@value #MAX_PART} characters. The chain stops at a throwable already
   * printed. A {@code null} gives {@code unknown error}.
   */
  static String describe(Throwable t) {
    try {
      if (t == null) return "unknown error";
      var sb = new StringBuilder();
      var seen = new Throwable[MAX_ENTRIES];
      int n = 0;
      Throwable current = t;
      while (current != null) {
        if (isIn(seen, n, current)) break;
        if (n == MAX_ENTRIES) {
          sb.append("; caused by ...");
          break;
        }
        seen[n] = current;
        Throwable cause = null;
        try {
          cause = current.getCause();
        } catch (Throwable ignored) {
          // the chain stops after this entry
        }
        String message = null;
        try {
          message = current.getMessage();
        } catch (Throwable ignored) {
          // this entry is its type alone
        }
        if (n > 0) sb.append("; caused by ");
        sb.append(escape(typeOf(current), MAX_PART));
        if (message != null && !message.isBlank() && !repeatsCause(message, cause)) {
          sb.append(": ").append(escape(message, MAX_PART));
        }
        current = cause;
        n++;
      }
      return sb.toString();
    } catch (Throwable ignored) {
      return "unknown error";
    }
  }

  private static boolean isIn(Throwable[] seen, int count, Throwable t) {
    for (int i = 0; i < count; i++) {
      if (seen[i] == t) return true;
    }
    return false;
  }

  private static String typeOf(Throwable t) {
    Class<?> type = t.getClass();
    try {
      String simple = type.getSimpleName();
      if (!simple.isEmpty()) return simple;
    } catch (Throwable ignored) {
      // a malformed nested name: fall back to the binary name
    }
    return type.getName();
  }

  /**
   * Whether {@code message} is exactly {@code cause.toString()}, as {@code Throwable(Throwable)}.
   */
  private static boolean repeatsCause(String message, Throwable cause) {
    if (cause == null) return false;
    try {
      return message.equals(cause.toString());
    } catch (Throwable ignored) {
      return false;
    }
  }

  /**
   * {@code s} escaped and cut at {@code max} characters, then {@code ...} if anything was left out.
   * Pass {@link Integer#MAX_VALUE} to escape without cutting, as for a path. {@code null} gives the
   * text {@code null}.
   *
   * <p>One code point at a time: {@code \} becomes {@code \\}; tab, LF and CR become {@code \t},
   * {@code \n} and {@code \r}; every other ISO control character, and every code point of type
   * {@code FORMAT}, {@code UNASSIGNED}, {@code SURROGATE} (an unpaired surrogate), {@code
   * LINE_SEPARATOR}, {@code PARAGRAPH_SEPARATOR} or {@code PRIVATE_USE}, becomes {@code \}{@code
   * uXXXX} (four lowercase hex digits) up to U+FFFF and {@code \}{@code u{X...}} (lowercase hex, no
   * leading zeros) above it. Everything else is kept. Every {@code \} in the output starts an
   * escape, so the original can always be recovered.
   *
   * <p>The first code point whose escape would make the result longer than {@code max} is not
   * written: an escape or a surrogate pair is never split, and the part before {@code ...} is never
   * longer than {@code max}. Walks the string and stops at the cut, so nothing is allocated past
   * it. The same rules as the analyzer's {@code CliText} (#149, #136), in a copy of its own: this
   * class is pre-loaded on the bootstrap loader and uses only JDK classes.
   */
  static String escape(String s, int max) {
    if (s == null) return "null";
    var sb = new StringBuilder(Math.max(0, Math.min(s.length(), max)) + 3);
    int i = 0;
    while (i < s.length()) {
      int cp = s.codePointAt(i);
      String escaped = escapeOf(cp);
      int added = escaped != null ? escaped.length() : Character.charCount(cp);
      if (sb.length() + added > max) {
        sb.append("...");
        break;
      }
      if (escaped != null) sb.append(escaped);
      else sb.appendCodePoint(cp);
      i += Character.charCount(cp);
    }
    return sb.toString();
  }

  /** The escape for {@code cp}, or {@code null} when it is kept as it is. */
  private static String escapeOf(int cp) {
    switch (cp) {
      case '\\':
        return "\\\\";
      case '\t':
        return "\\t";
      case '\n':
        return "\\n";
      case '\r':
        return "\\r";
      default:
        break;
    }
    if (!needsEscape(cp)) return null;
    String hex = Integer.toHexString(cp);
    if (cp > 0xFFFF) return "\\u{" + hex + "}";
    return "\\u" + "0000".substring(hex.length()) + hex;
  }

  private static boolean needsEscape(int cp) {
    if (Character.isISOControl(cp)) return true;
    return switch (Character.getType(cp)) {
      case Character.FORMAT,
          Character.UNASSIGNED,
          Character.SURROGATE,
          Character.LINE_SEPARATOR,
          Character.PARAGRAPH_SEPARATOR,
          Character.PRIVATE_USE ->
          true;
      default -> false;
    };
  }

  /** A path or other value in a WARN prefix: escaped, never cut. */
  static String path(Object value) {
    return escape(String.valueOf(value), Integer.MAX_VALUE);
  }

  /**
   * A path in an INFO or DEBUG line, which people copy from the terminal (#135): the path as it is
   * when no code point in it would be escaped except {@code \} (so a Windows path stays pastable),
   * otherwise {@link #path escaped} whole, backslashes doubled, so a newline or an escape sequence
   * in a file name can neither split the line nor reach the terminal.
   */
  static String copyablePath(Object value) {
    String s = String.valueOf(value);
    for (int i = 0; i < s.length(); ) {
      int cp = s.codePointAt(i);
      if (cp != '\\' && escapeOf(cp) != null) return escape(s, Integer.MAX_VALUE);
      i += Character.charCount(cp);
    }
    return s;
  }

  static void debug(String msg) {
    Boolean v = verbose;
    if (v != null ? v : PROPERTY) System.err.println(PREFIX + "DEBUG " + msg);
  }
}
