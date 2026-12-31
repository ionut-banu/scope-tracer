package com.ionutbanu.scopetracer.analyzer;

import java.time.Duration;
import java.util.Locale;

/** Number, duration, text and label formatting shared by the report's renderers. */
final class ReportFormat {

  private ReportFormat() {}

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
}
