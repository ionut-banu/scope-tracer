package com.ionutbanu.scopetracer.analyzer;

/**
 * How {@link AnalyzerMain} shows a path or an exception in one of its stderr lines (#149): one
 * line, no raw control characters, messages bounded, and escaped so that the original text can
 * always be recovered.
 *
 * <p>Escaping, one code point at a time: {@code \} becomes {@code \\}; tab, LF and CR become {@code
 * \t}, {@code \n} and {@code \r}; every other ISO control character, and every code point of type
 * {@code FORMAT}, {@code UNASSIGNED}, {@code SURROGATE} (an unpaired surrogate), {@code
 * LINE_SEPARATOR}, {@code PARAGRAPH_SEPARATOR} or {@code PRIVATE_USE}, becomes {@code \}{@code
 * uXXXX} (four lowercase hex digits) up to U+FFFF and {@code \}{@code u{X...}} (lowercase hex, no
 * leading zeros) above it. Everything else is kept. Every escape starts with {@code \}, and every
 * {@code \} in the output starts an escape.
 *
 * <p>A path is escaped and never cut. A message or a type name is cut at {@link #MAX_PART}
 * characters: the first code point whose escape would pass the limit is not written, and {@code
 * ...} is appended. An escape or a surrogate pair is never split.
 *
 * <p>This is the analyzer's own copy, deliberately not shared with the agent's {@code AgentLog},
 * which follows the same rules in a copy of its own (#136); see {@code _docs/decisions.md}. It uses
 * only JDK classes and never throws.
 */
final class CliText {

  /** The longest a message or a type name may be, before {@code ...}, in characters. */
  static final int MAX_PART = 1_000;

  /** The most throwables a chain shows before {@code ; caused by ...}. */
  private static final int MAX_ENTRIES = 4;

  private static final String UNKNOWN = "unknown error";

  private CliText() {}

  /** {@code s} escaped, never cut: for paths. {@code null} gives the text {@code null}. */
  static String escape(String s) {
    return escape(s, Integer.MAX_VALUE);
  }

  /**
   * {@code s} escaped and cut at {@code max} characters, then {@code ...} if anything was left out.
   * Walks the string and stops at the cut, so nothing is allocated past it.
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

  /**
   * The path as the stdout {@code Report written to} line shows it: unchanged unless it holds a
   * code point that {@link #escape(String)} would escape other than a backslash (a tab, line feed,
   * control or format character and so on), in which case the whole path is escaped, backslashes
   * included, so that the original can be recovered. A backslash alone does not count, so a Windows
   * path stays pastable. Never cut.
   */
  static String stdoutPath(String path) {
    if (path == null) return "null";
    for (int i = 0; i < path.length(); ) {
      int cp = path.codePointAt(i);
      if (cp != '\\' && escapeOf(cp) != null) return escape(path);
      i += Character.charCount(cp);
    }
    return path;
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

  /**
   * {@code t} and its causes for the {@code could not check} warning: entries {@code <Type>} or
   * {@code <Type>: <message>}, joined by {@code ; caused by }, at most four and then {@code ;
   * caused by ...}. {@code null} gives {@code unknown error}.
   */
  static String reason(Throwable t) {
    return chain(t, false);
  }

  /**
   * As {@link #reason}, except that the first entry is its message alone, or its type when the
   * message is left out: for the {@code I/O error} and {@code failed to parse} lines, which showed
   * the message alone before #149.
   */
  static String detail(Throwable t) {
    return chain(t, true);
  }

  /**
   * Walks the cause chain without recursion. Stops at a throwable already shown (identity), after
   * an entry whose {@code getCause()} throws, and after {@link #MAX_ENTRIES}. Never calls {@code
   * toString()} or {@code getLocalizedMessage()} on a throwable, except a cause's {@code
   * toString()} to compare it with the message, and never shows suppressed exceptions or stack
   * traces.
   */
  private static String chain(Throwable top, boolean messageFirst) {
    try {
      if (top == null) return UNKNOWN;
      var sb = new StringBuilder();
      var seen = new Throwable[MAX_ENTRIES];
      int n = 0;
      Throwable current = top;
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
        String message = message(current, cause);
        if (n > 0) sb.append("; caused by ");
        if (n == 0 && messageFirst && message != null) {
          sb.append(escape(message, MAX_PART));
        } else {
          sb.append(escape(typeOf(current), MAX_PART));
          if (message != null) sb.append(": ").append(escape(message, MAX_PART));
        }
        n++;
        current = cause;
      }
      return sb.toString();
    } catch (Throwable ignored) {
      return UNKNOWN;
    }
  }

  private static boolean isIn(Throwable[] seen, int count, Throwable t) {
    for (int i = 0; i < count; i++) {
      if (seen[i] == t) return true;
    }
    return false;
  }

  /**
   * {@code t}'s message, or {@code null} when it is left out: none, blank, equal to the cause's
   * {@code toString()}, or {@code getMessage()} threw.
   */
  private static String message(Throwable t, Throwable cause) {
    String message;
    try {
      message = t.getMessage();
    } catch (Throwable ignored) {
      return null;
    }
    if (message == null || message.isBlank()) return null;
    if (cause != null) {
      try {
        if (message.equals(cause.toString())) return null;
      } catch (Throwable ignored) {
        // the message is kept
      }
    }
    return message;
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
}
