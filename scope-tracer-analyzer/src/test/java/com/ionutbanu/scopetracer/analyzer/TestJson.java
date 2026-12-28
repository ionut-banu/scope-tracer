package com.ionutbanu.scopetracer.analyzer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A minimal strict JSON reader for tests, so a test can read {@link TraceModelJson}'s output back
 * without a JSON library on the analyzer's classpath. An object is a {@link LinkedHashMap} in
 * document order, an array a {@link List}, a string a {@link String}, an integer a {@link Long},
 * {@code true}/{@code false} a {@link Boolean}, {@code null} {@code null}. Numbers with a fraction
 * or an exponent are not read: the analyzer writes none.
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 * var root = TestJson.object(TraceModelJson.toJson(model));
 * List<Object> groups = TestJson.list(root.get("repeatedScopes"));
 * }</pre>
 */
final class TestJson {

  private final String text;
  private int at;

  private TestJson(String text) {
    this.text = text;
  }

  /** Parses {@code json}, which must be one value and nothing else. */
  static Object parse(String json) {
    var reader = new TestJson(json);
    reader.skipSpace();
    Object value = reader.value();
    reader.skipSpace();
    if (reader.at != json.length()) throw reader.error("trailing text");
    return value;
  }

  /** Parses {@code json}, which must be an object. */
  @SuppressWarnings("unchecked")
  static Map<String, Object> object(String json) {
    return (Map<String, Object>) parse(json);
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> object(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  static List<Object> list(Object value) {
    return (List<Object>) value;
  }

  /**
   * {@code text}, the analyzer's JSON or a report that embeds it, without the {@code kinds} key.
   * For a test that compares two models which differ in a joiner or a cancel cause: a run's verdict
   * depends on both, so their kinds differ rightly.
   */
  static String withoutKinds(String text) {
    int from = text.indexOf(",\"kinds\":[");
    int to = text.indexOf(",\"slowCancelNanos\":", from);
    if (from < 0 || to < 0) throw new IllegalArgumentException("no kinds");
    return text.substring(0, from) + text.substring(to);
  }

  private Object value() {
    if (at >= text.length()) throw error("unexpected end");
    char c = text.charAt(at);
    return switch (c) {
      case '{' -> objectValue();
      case '[' -> arrayValue();
      case '"' -> string();
      case 't' -> literal("true", Boolean.TRUE);
      case 'f' -> literal("false", Boolean.FALSE);
      case 'n' -> literal("null", null);
      default -> number();
    };
  }

  private Map<String, Object> objectValue() {
    var map = new LinkedHashMap<String, Object>();
    at++;
    skipSpace();
    if (peek() == '}') {
      at++;
      return map;
    }
    while (true) {
      skipSpace();
      if (peek() != '"') throw error("expected a key");
      String key = string();
      skipSpace();
      expect(':');
      skipSpace();
      if (map.containsKey(key)) throw error("duplicate key " + key);
      map.put(key, value());
      skipSpace();
      if (peek() == ',') {
        at++;
      } else {
        expect('}');
        return map;
      }
    }
  }

  private List<Object> arrayValue() {
    var list = new ArrayList<Object>();
    at++;
    skipSpace();
    if (peek() == ']') {
      at++;
      return list;
    }
    while (true) {
      skipSpace();
      list.add(value());
      skipSpace();
      if (peek() == ',') {
        at++;
      } else {
        expect(']');
        return list;
      }
    }
  }

  private String string() {
    expect('"');
    var out = new StringBuilder();
    while (true) {
      if (at >= text.length()) throw error("unterminated string");
      char c = text.charAt(at++);
      if (c == '"') return out.toString();
      if (c < 0x20) throw error("raw control character in a string");
      if (c != '\\') {
        out.append(c);
        continue;
      }
      char e = text.charAt(at++);
      switch (e) {
        case '"' -> out.append('"');
        case '\\' -> out.append('\\');
        case '/' -> out.append('/');
        case 'b' -> out.append('\b');
        case 'f' -> out.append('\f');
        case 'n' -> out.append('\n');
        case 'r' -> out.append('\r');
        case 't' -> out.append('\t');
        case 'u' -> {
          out.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
          at += 4;
        }
        default -> throw error("bad escape \\" + e);
      }
    }
  }

  private Long number() {
    int start = at;
    if (peek() == '-') at++;
    while (at < text.length() && Character.isDigit(text.charAt(at))) at++;
    if (at == start || (at == start + 1 && text.charAt(start) == '-')) throw error("bad value");
    if (at < text.length() && ".eE".indexOf(text.charAt(at)) >= 0) {
      throw error("a fraction or exponent, which the analyzer never writes");
    }
    return Long.parseLong(text.substring(start, at));
  }

  private Object literal(String word, Object value) {
    if (!text.startsWith(word, at)) throw error("bad literal");
    at += word.length();
    return value;
  }

  private char peek() {
    if (at >= text.length()) throw error("unexpected end");
    return text.charAt(at);
  }

  private void expect(char c) {
    if (peek() != c) throw error("expected '" + c + "'");
    at++;
  }

  private void skipSpace() {
    while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
  }

  private IllegalArgumentException error(String what) {
    return new IllegalArgumentException(what + " at offset " + at);
  }
}
