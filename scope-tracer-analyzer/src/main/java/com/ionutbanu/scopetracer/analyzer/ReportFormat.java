package com.ionutbanu.scopetracer.analyzer;

import java.time.Duration;
import java.util.Locale;

/** Number, duration, text and label formatting shared by the report's renderers. */
final class ReportFormat {

  private ReportFormat() {}

  // Estimated rendered width of a single character at font-size="11" font-family="monospace".
  // Conservative — real metrics vary by browser/font (~6.6px for SF Mono, ~6.8px for Consolas);
  // 7.0 errs slightly toward truncation so we don't over-promise the fit.
  private static final double LABEL_CHAR_WIDTH_PX = 7.0;

  // Horizontal slack reserved inside each bar: 4px left padding (matches <text x="4">) plus
  // 4px right breathing room so labels don't kiss the rounded-corner stroke.
  private static final double LABEL_PADDING_PX = 8.0;

  /**
   * Picks a "nice" tick interval so at most {@code maxTicks} ticks appear on the axis. The interval
   * is always a round number of ns/µs/ms/s to keep labels readable.
   */
  static long niceTickIntervalNs(long durationNs, int maxTicks) {
    long[] candidates = {
      1L,
      2L,
      5L,
      10L,
      20L,
      50L,
      100L,
      200L,
      500L,
      1_000L,
      2_000L,
      5_000L,
      10_000L,
      20_000L,
      50_000L,
      100_000L,
      200_000L,
      500_000L,
      1_000_000L,
      2_000_000L,
      5_000_000L,
      10_000_000L,
      20_000_000L,
      50_000_000L,
      100_000_000L,
      200_000_000L,
      500_000_000L,
      1_000_000_000L,
      2_000_000_000L,
      5_000_000_000L
    };
    long target = Math.max(durationNs / maxTicks, 1L);
    for (long c : candidates) {
      if (c >= target) return c;
    }
    return candidates[candidates.length - 1];
  }

  static String formatAxisLabel(long ns) {
    if (ns == 0) return "0";
    if (ns < 1_000L) return ns + "ns";
    if (ns < 1_000_000L) {
      long v = ns / 1_000L;
      return (ns % 1_000L == 0) ? v + "µs" : String.format(Locale.ROOT, "%.2fµs", ns / 1_000.0);
    }
    if (ns < 1_000_000_000L) {
      long v = ns / 1_000_000L;
      return (ns % 1_000_000L == 0)
          ? v + "ms"
          : String.format(Locale.ROOT, "%.2fms", ns / 1_000_000.0);
    }
    long v = ns / 1_000_000_000L;
    return (ns % 1_000_000_000L == 0)
        ? v + "s"
        : String.format(Locale.ROOT, "%.3fs", ns / 1_000_000_000.0);
  }

  static String formatDuration(Duration d) {
    long ns = d.toNanos();
    if (ns < 1_000L) return ns + "ns";
    if (ns < 1_000_000L) return String.format(Locale.ROOT, "%.2fµs", ns / 1_000.0);
    if (ns < 1_000_000_000L) return String.format(Locale.ROOT, "%.2fms", ns / 1_000_000.0);
    return String.format(Locale.ROOT, "%.3fs", ns / 1_000_000_000.0);
  }

  /**
   * The label for a task's or scope owner's thread: the name when non-blank, else {@code vt-<id>}
   * when the id is known, else {@code <unknown>} - a task with no completion event, whose thread is
   * not in the recording (#203).
   */
  static String displayThread(String threadName, long threadId) {
    if (threadName != null && !threadName.isBlank()) return threadName;
    if (threadId > 0) return "vt-" + threadId;
    return "<unknown>";
  }

  static String escape(String s) {
    if (s == null) return "";
    return s.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;");
  }

  static String f(double v) {
    return String.format(Locale.ROOT, "%.2f", v);
  }

  /**
   * Picks the longest task-bar label variant that fits inside {@code barWidthPx}, using a
   * char-width approximation for the bar's monospace font. Tiers, in order of preference:
   *
   * <ol>
   *   <li>{@code "#N taskName"} — full label
   *   <li>{@code "#N method:line"} — when {@code taskName} contains {@code '#'}, drop the class
   *       prefix. For our {@code Class#method:line} caller-frame format this preserves the
   *       actionable half.
   *   <li>Right-truncate the best surviving candidate (class-dropped form when available, else the
   *       full name) with {@code "…"}. Skipped when fewer than 4 name chars + ellipsis would fit
   *       after {@code "#N "}.
   *   <li>{@code "#N"} alone — guaranteed final fallback.
   * </ol>
   *
   * <p>The bar's nested {@code <svg overflow="hidden">} viewport still hard-clips the result as a
   * safety net for char-width estimation drift across browsers/fonts.
   */
  static String fitBarLabel(long taskId, String taskName, double barWidthPx) {
    String index = "#" + taskId;
    int maxChars = (int) Math.floor((barWidthPx - LABEL_PADDING_PX) / LABEL_CHAR_WIDTH_PX);
    if (maxChars <= 0) return index;
    if (taskName == null || taskName.isBlank()) return index;

    // Tier 1: full label
    String full = index + " " + taskName;
    if (full.length() <= maxChars) return full;

    // Tier 2: drop class prefix (e.g. "LiveOrderProcessingDemo#runFulfillment:160" →
    // "runFulfillment:160")
    int hash = taskName.indexOf('#');
    String shortened = null;
    if (hash > 0 && hash < taskName.length() - 1) {
      shortened = index + " " + taskName.substring(hash + 1);
      if (shortened.length() <= maxChars) return shortened;
    }

    // Tier 3: ellipsis-truncate the best surviving candidate. Require at least
    // "#N " + 4 name chars + "…" to bother.
    String candidate = shortened != null ? shortened : full;
    int minLen = index.length() + 1 + 4 + 1; // "#N " + 4 chars + "…"
    if (maxChars >= minLen) {
      // candidate.substring(0, maxChars - 1) keeps maxChars-1 chars, then "…" makes maxChars total
      return candidate.substring(0, maxChars - 1) + "…";
    }

    // Tier 4: index alone
    return index;
  }
}
