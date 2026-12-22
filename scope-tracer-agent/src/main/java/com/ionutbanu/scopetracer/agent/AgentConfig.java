package com.ionutbanu.scopetracer.agent;

import com.ionutbanu.scopetracer.agent.util.Glob;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parsed agent arguments. Constructed via {@link #parse(String)} from the raw {@code -javaagent}
 * argument string. An unknown key (keys are case-sensitive), a key with no name, a boolean key
 * ({@code record}, {@code html}, {@code verbose}) with a value that is not {@code true} or {@code
 * false}, a key that needs a value and has none, and a number out of range or malformed each log
 * one warning via {@link AgentLog} and are otherwise ignored or clamped; the other arguments still
 * apply. Parsing never throws: {@code premain} must not.
 *
 * @param record whether the agent starts its own recording ({@code record}, {@code record=true} or
 *     {@code record=<path>}). A JDK tool starts none whatever this says ({@link
 *     AgentRecording#isJdkTool}).
 * @param recordPath where that recording goes as given, or {@code null} for the default file name
 *     in the working directory; resolved by {@link AgentRecording#resolveDestination}.
 * @param maxSizeBytes the size cap of that recording, in bytes ({@code maxsize}); {@link
 *     AgentRecording#MAX_SIZE_BYTES} when not given or not valid. Always positive.
 * @param maxAge how long that recording keeps events ({@code maxage}), or {@code null} for no age
 *     limit, the default. Never zero or negative.
 */
record AgentConfig(
    boolean verbose,
    boolean generateHtml,
    Path outputDir,
    String outputSuffix,
    int minScopes,
    CaptureFilter filter,
    boolean record,
    Path recordPath,
    long maxSizeBytes,
    Duration maxAge) {

  /** Every key the agent understands; the unknown-key check and its warning are built from it. */
  static final List<String> KNOWN_KEYS =
      List.of(
          "record",
          "maxsize",
          "maxage",
          "html",
          "verbose",
          "output.dir",
          "output.suffix",
          "min.scopes",
          "include.name",
          "exclude.name",
          "include.package",
          "exclude.package",
          "sample.rate");

  /**
   * A warning never repeats more of an argument than this, so a huge value stays one short line.
   */
  private static final int MAX_SHOWN = 100;

  /** {@code <digits>[k|kb|m|mb|g|gb]}, case-insensitive; no unit means bytes, as in JFR. */
  private static final Pattern SIZE =
      Pattern.compile("(\\d+)(?:(k|m|g)b?)?", Pattern.CASE_INSENSITIVE);

  /** {@code <digits><ns|us|ms|s|m|h|d>}; the unit is required and lower case, as in JFR. */
  private static final Pattern AGE = Pattern.compile("(\\d+)(ns|us|ms|s|m|h|d)");

  /**
   * A size in JFR's syntax ({@code 250MB}, {@code 512k}, {@code 1g}, a bare number of bytes).
   *
   * @return the bytes, or {@code -1} when {@code text} is malformed, zero (JFR's "no limit", which
   *     the agent does not offer) or too large for a {@code long}.
   */
  static long parseSize(String text) {
    Matcher m = SIZE.matcher(text);
    if (!m.matches()) return -1;
    try {
      long n = Long.parseLong(m.group(1));
      long unit =
          switch (m.group(2) == null ? "" : m.group(2).toLowerCase(java.util.Locale.ROOT)) {
            case "k" -> 1024L;
            case "m" -> 1024L * 1024;
            case "g" -> 1024L * 1024 * 1024;
            default -> 1L;
          };
      long bytes = Math.multiplyExact(n, unit);
      return bytes > 0 ? bytes : -1;
    } catch (ArithmeticException | NumberFormatException e) {
      return -1;
    }
  }

  /**
   * A duration in JFR's syntax ({@code 1h}, {@code 30m}, {@code 90s}; units {@code ns us ms s m h
   * d}, required).
   *
   * @return the duration, or {@code null} when {@code text} is malformed, zero (JFR's "no limit",
   *     which is already the default) or too long to express in nanoseconds.
   */
  static Duration parseAge(String text) {
    Matcher m = AGE.matcher(text);
    if (!m.matches()) return null;
    try {
      long n = Long.parseLong(m.group(1));
      Duration d =
          switch (m.group(2)) {
            case "ns" -> Duration.ofNanos(n);
            case "us" -> Duration.ofNanos(Math.multiplyExact(n, 1_000L));
            case "ms" -> Duration.ofMillis(n);
            case "s" -> Duration.ofSeconds(n);
            case "m" -> Duration.ofMinutes(n);
            case "h" -> Duration.ofHours(n);
            default -> Duration.ofDays(n);
          };
      d.toNanos(); // JFR works in nanoseconds: throws for a duration that does not fit
      return d.isPositive() ? d : null;
    } catch (ArithmeticException | NumberFormatException e) {
      return null;
    }
  }

  static AgentConfig parse(String args) {
    boolean verbose = Boolean.getBoolean("scopetracer.agent.verbose");
    boolean generateHtml = true;
    Path outputDir = null;
    String outputSuffix = ".html";
    int minScopes = 1;
    Pattern includeName = null;
    Pattern excludeName = null;
    Pattern includePackage = null;
    Pattern excludePackage = null;
    double sampleRate = 1.0;
    boolean record = false;
    Path recordPath = null;
    long maxSizeBytes = AgentRecording.MAX_SIZE_BYTES;
    Duration maxAge = null;
    boolean capGiven = false;

    if (args != null) {
      for (String raw : args.split(",")) {
        String token = raw.trim();
        if (token.isEmpty()) continue;
        String[] kv = token.split("=", 2);
        String key = kv[0].trim();
        String value = kv.length > 1 ? kv[1].trim() : "";
        if (key.isEmpty()) {
          if (!value.isEmpty()) {
            AgentLog.warn("ignoring agent argument with no key: '" + shown(token) + "'");
          }
          continue;
        }
        if (!KNOWN_KEYS.contains(key)) {
          AgentLog.warn(
              "ignoring unknown agent argument '"
                  + shown(key)
                  + "'; known arguments: "
                  + String.join(", ", KNOWN_KEYS));
          continue;
        }
        switch (key) {
          case "verbose" -> verbose = bool(key, value, verbose);
          case "maxsize" -> {
            if (needsValue(key, value)) {
              long bytes = parseSize(value);
              if (bytes > 0) {
                maxSizeBytes = bytes;
                capGiven = true;
              } else {
                AgentLog.warn(
                    "ignoring maxsize value '"
                        + shown(value)
                        + "' (expected a positive size such as 250MB, 512k or 1g), keeping "
                        + sizeText(maxSizeBytes));
              }
            }
          }
          case "maxage" -> {
            if (needsValue(key, value)) {
              Duration age = parseAge(value);
              if (age != null) {
                maxAge = age;
                capGiven = true;
              } else {
                AgentLog.warn(
                    "ignoring maxage value '"
                        + shown(value)
                        + "' (expected a positive duration with a unit, such as 1h, 30m or 90s),"
                        + " keeping "
                        + (maxAge == null ? "no age limit" : maxAge));
              }
            }
          }
          case "html" -> generateHtml = bool(key, value, generateHtml);
          case "output.dir" -> {
            if (needsValue(key, value)) outputDir = toPath(key, value, outputDir);
          }
          case "output.suffix" -> {
            if (needsValue(key, value)) {
              outputSuffix = value.startsWith(".") ? value : "." + value;
            }
          }
          case "min.scopes" -> {
            if (needsValue(key, value)) {
              try {
                int n = Integer.parseInt(value);
                if (n < 1) AgentLog.warn("min.scopes must be at least 1, using 1");
                minScopes = Math.max(1, n);
              } catch (NumberFormatException e) {
                AgentLog.warn("ignoring malformed min.scopes value: " + shown(value));
              }
            }
          }
          case "include.name" -> includeName = compileGlob(key, value, includeName);
          case "exclude.name" -> excludeName = compileGlob(key, value, excludeName);
          case "include.package" -> includePackage = unionGlob(key, value, includePackage);
          case "exclude.package" -> excludePackage = unionGlob(key, value, excludePackage);
          case "sample.rate" -> {
            if (needsValue(key, value)) {
              try {
                double r = Double.parseDouble(value);
                if (Double.isNaN(r)) {
                  AgentLog.warn("ignoring malformed sample.rate value: " + shown(value));
                } else {
                  sampleRate = Math.max(0.0, Math.min(1.0, r));
                  if (r < 0.0 || r > 1.0) {
                    AgentLog.warn("sample.rate must be between 0.0 and 1.0, using " + sampleRate);
                  }
                }
              } catch (NumberFormatException e) {
                AgentLog.warn("ignoring malformed sample.rate value: " + shown(value));
              }
            }
          }
          case "record" -> {
            if (value.isEmpty() || value.equalsIgnoreCase("true")) {
              record = true;
              recordPath = null;
            } else if (value.equalsIgnoreCase("false")) {
              record = false;
              recordPath = null;
            } else {
              Path path = toPath(key, value, null);
              record = path != null;
              recordPath = path;
            }
          }
          default -> {
            // unreachable: every key in KNOWN_KEYS has a case above
          }
        }
      }
    }

    if (capGiven && !record) {
      AgentLog.warn(
          "maxsize and maxage only apply to the agent's own recording and have no effect without"
              + " record; for your own recording use -XX:StartFlightRecording=maxsize=...,maxage=...");
    }

    CaptureFilter filter;
    if (includeName == null
        && excludeName == null
        && includePackage == null
        && excludePackage == null
        && sampleRate >= 1.0) {
      filter = CaptureFilter.PASSTHROUGH;
    } else {
      filter =
          new CaptureFilter(includeName, excludeName, includePackage, excludePackage, sampleRate);
    }

    return new AgentConfig(
        verbose,
        generateHtml,
        outputDir,
        outputSuffix,
        minScopes,
        filter,
        record,
        recordPath,
        maxSizeBytes,
        maxAge);
  }

  private static String sizeText(long bytes) {
    return bytes % (1024L * 1024) == 0 ? bytes / (1024L * 1024) + "MB" : bytes + " bytes";
  }

  /** {@code true} or {@code false}, ignoring case; a bare key or an empty value is {@code true}. */
  private static boolean bool(String key, String value, boolean current) {
    if (value.isEmpty() || value.equalsIgnoreCase("true")) return true;
    if (value.equalsIgnoreCase("false")) return false;
    AgentLog.warn(
        "ignoring malformed " + key + " value: '" + shown(value) + "' (expected true or false)");
    return current;
  }

  /** Whether {@code value} is present; warns when it is not, for a key that needs one. */
  private static boolean needsValue(String key, String value) {
    if (!value.isEmpty()) return true;
    AgentLog.warn("ignoring " + key + " with no value");
    return false;
  }

  /**
   * {@code s} as one safe line: control and other non-printable characters escaped, and cut short.
   */
  static String shown(String s) {
    return AgentLog.escape(s, MAX_SHOWN);
  }

  private static Path toPath(String key, String value, Path current) {
    try {
      return Path.of(value);
    } catch (InvalidPathException e) {
      AgentLog.warn(
          "ignoring "
              + key
              + " value that is not a valid path: "
              + shown(String.valueOf(e.getReason())));
      return current;
    }
  }

  /**
   * Like {@link #compileGlob}, but a glob given again is added to {@code current} (a match of
   * either) instead of replacing it. A malformed or empty one warns and leaves {@code current}.
   */
  private static Pattern unionGlob(String key, String value, Pattern current) {
    Pattern added = compileGlob(key, value, null);
    if (added == null) return current;
    if (current == null) return added;
    return Pattern.compile(
        "(?:" + current.pattern() + ")|(?:" + added.pattern() + ")", current.flags());
  }

  private static Pattern compileGlob(String key, String value, Pattern current) {
    if (!needsValue(key, value)) return current;
    try {
      return Glob.toRegex(value);
    } catch (IllegalArgumentException e) {
      AgentLog.warn("ignoring malformed " + key + " value: " + shown(value));
      return current;
    }
  }
}
