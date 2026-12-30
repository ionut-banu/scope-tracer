package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ReportFormat.f;
import static com.ionutbanu.scopetracer.analyzer.SvgText.escape;

import com.ionutbanu.scopetracer.analyzer.RepeatedScopeStats.Percentiles;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.ToIntFunction;

/**
 * How long the runs of one kind took, as an SVG: a bar for each length of time that occurs, on a
 * linear axis from zero, with the median and the 95th percentile marked. A bar is a link to its
 * slowest run in the page.
 *
 * <p>A run whose root has no recorded close is in no bar. The words are those of {@link
 * OverviewWords}, and so is which runs ignored a cancel.
 */
final class DurationHistogram {

  /** What a run is counted as: the first of these that applies, stacked from the bottom. */
  enum Outcome {
    IGNORED_CANCEL("ignored"),
    NOT_SUCCEEDED("failed"),
    SUCCEEDED("ok");

    private final String css;

    Outcome(String css) {
      this.css = css;
    }
  }

  /**
   * @param number the run's number in the page, 0 when the page does not hold it.
   */
  private record Timed(long nanos, int number, RunVerdict verdict, Outcome outcome) {}

  /**
   * The time axis, from 0 in bins of {@code step}.
   *
   * @param width how much of the drawing it takes, in percent.
   */
  private record Axis(long step, int bins, double width) {

    /** With the bin of {@code longest} as its last, and at most {@code most} bins. */
    static Axis to(long longest, int most, double width) {
      long step = niceStep(longest, most - 1);
      return new Axis(step, (int) (longest / step) + 1, width);
    }

    long end() {
      return step * bins;
    }

    double x(long nanos) {
      return width * nanos / end();
    }
  }

  private static final int MIN_RUNS = 5;

  private static final int MAX_BINS = 60;
  private static final int MAX_TICK_INTERVALS = 5;

  /** The axis is cut when the slowest run took over this many times the 95th percentile. */
  private static final int FAR_SLOWER = 10;

  // Across, in percent of the width
  private static final double CUT_WIDTH = 85;
  private static final double LAST_BAR_WIDTH = 3;
  private static final double MIDDLE = 50;
  private static final double NEAR_END = 0.94; // of the axis; a centred label would stick out

  // Down, in pixels
  private static final int FIRST_LABEL = 10;
  private static final int SECOND_LABEL = 23;
  private static final int LABEL_HEIGHT = 9;
  private static final int LABEL_GAP = 3; // from a mark to its label
  private static final int TOP = 30;
  private static final int BAR_HEIGHT = 60;
  private static final int BASE = TOP + BAR_HEIGHT;
  private static final int MIN_PART = 3;
  private static final int TICK = 4;
  private static final int TICK_LABEL = BASE + 15;
  private static final int HEIGHT = BASE + 20;
  private static final int SWATCH = 12;

  /**
   * CSS rules for {@link #render}, for a page with {@link ReportStyles#HEAD}, {@link
   * RunTimeline#DEFS} for the stripes and {@link RunTimeline#STYLESHEET}, which colours those.
   */
  static final String STYLESHEET =
      RunStyles.IGNORED_TEXT
          + """
          .kind-times { margin: 0 0 1rem; }
          .kind-times > svg { display: block; }
          .kind-times svg svg { overflow: visible; }
          .kind-times text { font-family: monospace; font-size: 10px; fill: var(--muted); text-anchor: middle; }
          .kind-times text.start { text-anchor: start; }
          .kind-times text.end { text-anchor: end; }
          .kind-times line { stroke: var(--tick); }
          .kind-times .marks, .kind-times .ticks { pointer-events: none; }
          .kind-times .marks text { fill: var(--fg); stroke: var(--bg); stroke-width: 3px; paint-order: stroke; }
          .kind-times .marks line { stroke: var(--fg); stroke-dasharray: 5 3; }
          .kind-times .marks line.p95 { stroke-width: 1.5px; stroke-dasharray: 1.5 2.5; }
          .kind-times rect { x: 10%; width: 80%; }
          .kind-times .ignored { fill: var(--ignored-text); }
          .kind-times .hatch { fill: url(#clock-hatch); stroke: var(--ignored-text); }
          .kind-times .failed { fill: var(--failed-text); }
          .kind-times .ok { fill: var(--success-text); fill-opacity: 0.35; stroke: var(--success-text); }
          .kind-times a:hover .hit, .kind-times g:hover .hit { fill: var(--border); }
          .kind-times a:focus-visible { outline: none; }
          .kind-times a:focus-visible .hit { stroke: var(--link); stroke-width: 2px; }
          """
          + (".kind-times .hit { x: 0; y: "
              + TOP
              + "px; width: 100%; height: "
              + BAR_HEIGHT
              + "px;")
          + " fill: none; pointer-events: all; }\n";

  private DurationHistogram() {}

  /**
   * Appends the drawing of {@code kind}, or nothing when fewer than {@link #MIN_RUNS} of its runs
   * have a recorded end.
   *
   * @param words those of the recording {@code kind} is from.
   * @param number a run's number in the page, or 0 when the page does not hold it.
   */
  static void render(
      StringBuilder sb, KindSummary kind, OverviewWords words, ToIntFunction<Run> number) {
    var took = toShow(kind.duration());
    if (took.n() < MIN_RUNS) return;
    boolean cut = took.p95() != null && took.max() > FAR_SLOWER * took.p95();
    var axis =
        cut ? Axis.to(2 * took.p95(), MAX_BINS - 1, CUT_WIDTH) : Axis.to(took.max(), MAX_BINS, 100);

    // By bin, each slowest first; on a cut axis the one after the last bin holds the rest
    var bars = new TreeMap<Integer, List<Timed>>();
    for (var run : timed(kind, words, number)) {
      int bin = (int) Math.min(run.nanos() / axis.step(), axis.bins());
      bars.computeIfAbsent(bin, b -> new ArrayList<>()).add(run);
    }
    int fullest = bars.values().stream().mapToInt(List::size).max().orElseThrow();

    sb.append("<figure class=\"kind-times\"><svg width=\"100%\" height=\"")
        .append(HEIGHT)
        .append("\" role=\"group\" aria-label=\"")
        .append(escape(OverviewWords.timesName(kind.key(), took)))
        .append("\">\n");
    ticks(sb, axis, cut);
    bars.forEach((bin, runs) -> bar(sb, axis, bin, runs, fullest));
    marks(sb, axis, took);
    sb.append("</svg>");
    legend(sb, bars.values());
    sb.append("</figure>\n");
  }

  /** {@code d} with nothing under 0, and no 95th percentile where that is the slowest run. */
  private static Percentiles toShow(Percentiles d) {
    if (d.n() == 0) return d;
    Long p95 = d.n() < CancelFacts.P95_FROM ? null : Long.valueOf(Math.max(0, d.p95()));
    return new Percentiles(d.n(), Math.max(0, d.p50()), p95, d.p99(), Math.max(0, d.max()));
  }

  /** The runs that closed, slowest first, then by number. */
  private static List<Timed> timed(
      KindSummary kind, OverviewWords words, ToIntFunction<Run> number) {
    Set<Long> ignored = words.ignoredCancel(kind);
    var timed = new ArrayList<Timed>();
    for (var run : kind.runs()) {
      if (run.duration().isEmpty()) continue;
      long nanos = Math.max(0, run.duration().get().toNanos());
      var verdict = RunVerdict.of(run, run.root());
      var outcome =
          ignored.contains(run.root().scopeId())
              ? Outcome.IGNORED_CANCEL
              : verdict == RunVerdict.SUCCEEDED ? Outcome.SUCCEEDED : Outcome.NOT_SUCCEEDED;
      timed.add(new Timed(nanos, number.applyAsInt(run), verdict, outcome));
    }
    timed.sort(Comparator.comparingLong(Timed::nanos).reversed().thenComparing(Timed::number));
    return timed;
  }

  /** The smallest 1, 2 or 5 × 10^k ns that is in {@code length} at most {@code most} times. */
  private static long niceStep(long length, int most) {
    for (long power = 1; ; power *= 10) {
      for (int digit : new int[] {1, 2, 5}) {
        if (length / (digit * power) <= most) return digit * power;
      }
    }
  }

  private static void ticks(StringBuilder sb, Axis axis, boolean cut) {
    sb.append("<g class=\"ticks\" aria-hidden=\"true\">");
    line(sb, "", 0, axis.width(), BASE, BASE);
    long interval = niceStep(axis.end(), MAX_TICK_INTERVALS);
    for (long at = 0; at <= axis.end(); at += interval) {
      double x = axis.x(at);
      line(sb, "", x, x, BASE, BASE + TICK);
      String anchor = at == 0 ? "start" : x > NEAR_END * axis.width() ? "end" : "";
      text(sb, anchor, x, 0, TICK_LABEL, ReportFormat.formatAxisLabel(at));
    }
    if (cut) {
      line(sb, "", 100 - LAST_BAR_WIDTH, 100, BASE, BASE);
      text(sb, "end", 100, 0, TICK_LABEL, OverviewWords.LONGER);
    }
    sb.append("</g>\n");
  }

  private static void bar(StringBuilder sb, Axis axis, int bin, List<Timed> runs, int fullest) {
    var held = runs.stream().filter(r -> r.number() > 0).toList();
    String tag = held.isEmpty() ? "g" : "a";
    if (held.isEmpty()) {
      sb.append("<g role=\"group\">");
    } else {
      sb.append("<a href=\"#run-").append(held.get(0).number()).append("\" data-runs=\"");
      sb.append(String.join(" ", held.stream().map(r -> "" + r.number()).toList())).append("\">");
    }

    boolean last = bin == axis.bins();
    long slowest = runs.get(0).nanos();
    var verdicts = new EnumMap<RunVerdict, Integer>(RunVerdict.class);
    var outcomes = new EnumMap<Outcome, Integer>(Outcome.class);
    for (var run : runs) {
      verdicts.merge(run.verdict(), 1, Integer::sum);
      outcomes.merge(run.outcome(), 1, Integer::sum);
    }
    int ignored = outcomes.getOrDefault(Outcome.IGNORED_CANCEL, 0);
    long from = bin * axis.step();
    String name =
        (last
                ? OverviewWords.lastBar(from, slowest, verdicts, ignored)
                : OverviewWords.bar(from, from + axis.step(), verdicts, ignored))
            + " "
            + OverviewWords.opens(
                runs.size(), !held.isEmpty(), !held.isEmpty() && held.get(0).nanos() == slowest);
    sb.append("<title>").append(escape(name)).append("</title>");

    double width = last ? LAST_BAR_WIDTH : axis.width() / axis.bins();
    double x = last ? 100 - LAST_BAR_WIDTH : bin * width;
    sb.append("<svg x=\"").append(f(x)).append("%\" width=\"").append(f(width)).append("%\">");
    sb.append("<rect class=\"hit\"/>");
    double y = BASE;
    for (var part : heights(outcomes, runs.size(), fullest).entrySet()) {
      y -= part.getValue();
      part(sb, part.getKey(), y, part.getValue());
    }
    sb.append("</svg></").append(tag).append(">\n");
  }

  /** The parts of a bar of {@code runs}: by their counts, but none under {@link #MIN_PART}. */
  private static Map<Outcome, Double> heights(
      Map<Outcome, Integer> outcomes, int runs, int fullest) {
    double left = Math.max((double) BAR_HEIGHT * runs / fullest, MIN_PART * outcomes.size());
    int leftRuns = runs;
    var heights = new EnumMap<Outcome, Double>(Outcome.class);
    // Fewest first: what a small part takes over its share is taken from the larger ones
    for (var part : outcomes.entrySet().stream().sorted(Map.Entry.comparingByValue()).toList()) {
      double height = Math.max(MIN_PART, left * part.getValue() / leftRuns);
      heights.put(part.getKey(), height);
      left -= height;
      leftRuns -= part.getValue();
    }
    return heights;
  }

  private static void part(StringBuilder sb, Outcome outcome, double y, double height) {
    rect(sb, outcome.css, y, height);
    if (outcome == Outcome.IGNORED_CANCEL) rect(sb, "hatch", y, height);
  }

  private static void marks(StringBuilder sb, Axis axis, Percentiles took) {
    double p50 = axis.x(took.p50());
    sb.append("<g class=\"marks\" aria-hidden=\"true\">");
    line(sb, "p50", p50, p50, FIRST_LABEL - LABEL_HEIGHT, BASE);
    if (took.p95() != null) {
      double p95 = axis.x(took.p95());
      line(sb, "p95", p95, p95, SECOND_LABEL - LABEL_HEIGHT, BASE);
      markLabel(sb, p95, SECOND_LABEL, OverviewWords.mostTook(took.p95()));
    }
    markLabel(sb, p50, FIRST_LABEL, OverviewWords.usually(took.p50()));
    sb.append("</g>\n");
  }

  private static void markLabel(StringBuilder sb, double x, int y, String text) {
    boolean right = x > MIDDLE;
    text(sb, right ? "end" : "start", x, right ? -LABEL_GAP : LABEL_GAP, y, text);
  }

  /** What the parts are, unless every run succeeded. */
  private static void legend(StringBuilder sb, Iterable<List<Timed>> bars) {
    var occur = EnumSet.noneOf(Outcome.class);
    for (var runs : bars) for (var run : runs) occur.add(run.outcome());
    if (occur.equals(EnumSet.of(Outcome.SUCCEEDED))) return;
    sb.append("\n<div class=\"legend\">");
    for (var outcome : occur) {
      sb.append("<span class=\"legend-item\"><svg width=\"")
          .append(SWATCH)
          .append("\" height=\"")
          .append(SWATCH)
          .append("\" aria-hidden=\"true\">");
      part(sb, outcome, 1, SWATCH - 2);
      sb.append("</svg>").append(escape(OverviewWords.outcome(outcome))).append("</span>");
    }
    sb.append("</div>");
  }

  private static void rect(StringBuilder sb, String css, double y, double height) {
    sb.append("<rect class=\"").append(css).append("\" y=\"").append(f(y));
    sb.append("\" height=\"").append(f(height)).append("\"/>");
  }

  private static void line(StringBuilder sb, String css, double x1, double x2, int y1, int y2) {
    sb.append("<line");
    if (!css.isEmpty()) sb.append(" class=\"").append(css).append('"');
    sb.append(" x1=\"").append(f(x1)).append("%\" x2=\"").append(f(x2)).append("%\" y1=\"");
    sb.append(y1).append("\" y2=\"").append(y2).append("\"/>");
  }

  private static void text(StringBuilder sb, String css, double x, int dx, int y, String text) {
    sb.append("<text");
    if (!css.isEmpty()) sb.append(" class=\"").append(css).append('"');
    sb.append(" x=\"").append(f(x)).append("%\"");
    if (dx != 0) sb.append(" dx=\"").append(dx).append('"');
    sb.append(" y=\"").append(y).append("\">").append(escape(text)).append("</text>");
  }
}
