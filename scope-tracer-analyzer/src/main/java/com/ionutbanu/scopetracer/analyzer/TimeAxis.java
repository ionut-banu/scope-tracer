package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatAxisLabel;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * One time axis for several rows, with what the tree view and the clock draw on it by the same
 * rule: where a time is, how narrow a bar gets, and the ticks.
 *
 * @param lengthNs the time it covers, at least 1.
 * @param width what that is drawn as; times are scaled to {@code [0, width]}.
 */
record TimeAxis(Instant start, long lengthNs, double width) {

  /** The width of the bar of a task with no completion, and the smallest of any task's. */
  static final double STUB_W = 4.0;

  /** The smallest width a scope's lifetime bar is drawn with. */
  static final double MIN_SCOPE_W = 2.0;

  /**
   * A mark on the axis.
   *
   * @param label its offset from the time the ticks are counted from: {@code 0}, {@code +5ms}.
   */
  record Tick(double x, String label) {}

  /** From the earliest to the latest time of {@code scopes}, at least one, and their tasks. */
  static TimeAxis of(Collection<ScopeRecord> scopes, double width) {
    Instant start = null;
    Instant end = null;
    for (var scope : scopes) {
      for (var t : times(scope)) {
        if (start == null || t.isBefore(start)) start = t;
        if (end == null || t.isAfter(end)) end = t;
      }
    }
    return between(start, end, width);
  }

  private static TimeAxis between(Instant start, Instant end, double width) {
    return new TimeAxis(start, Math.max(Duration.between(start, end).toNanos(), 1L), width);
  }

  /** Every timestamp of a scope and its tasks that the axis must hold. */
  private static List<Instant> times(ScopeRecord scope) {
    var times = new ArrayList<Instant>();
    times.add(scope.openTime());
    if (scope.closeTime() != null) times.add(scope.closeTime());
    if (scope.cancelTime() != null) times.add(scope.cancelTime());
    for (var task : scope.tasks()) {
      times.add(task.forkTime());
      if (task.completionTime() != null) times.add(task.completionTime());
    }
    return times;
  }

  /** This axis, made longer if it ends before {@code t}. */
  TimeAxis reaching(Instant t) {
    return t.isAfter(end()) ? between(start, t, width) : this;
  }

  Instant end() {
    return start.plusNanos(lengthNs);
  }

  double x(Instant t) {
    return width(start, t);
  }

  /** Negative when {@code to} is before {@code from}. */
  double width(Instant from, Instant to) {
    return scaled(Duration.between(from, to).toNanos());
  }

  private double scaled(long ns) {
    return (double) ns / lengthNs * width;
  }

  /** How many {@link #ticks} there are, without making them. */
  long tickCount(Instant zero, long intervalNs) {
    long offset = Duration.between(start, zero).toNanos();
    return offset / intervalNs + (lengthNs - offset) / intervalNs + 1;
  }

  /** The ticks at whole intervals from {@code zero}, a time on this axis. */
  List<Tick> ticks(Instant zero, long intervalNs) {
    long offset = Duration.between(start, zero).toNanos();
    var ticks = new ArrayList<Tick>();
    for (long k = -Math.floorDiv(offset, intervalNs); offset + k * intervalNs <= lengthNs; k++) {
      String label = k == 0 ? "0" : (k > 0 ? "+" : "-") + formatAxisLabel(Math.abs(k) * intervalNs);
      ticks.add(new Tick(scaled(offset + k * intervalNs), label));
    }
    return ticks;
  }
}
