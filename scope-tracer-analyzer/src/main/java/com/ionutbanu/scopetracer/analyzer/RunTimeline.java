package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_CRITICAL_STROKE;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_INCOMPLETE;
import static com.ionutbanu.scopetracer.analyzer.HtmlRenderer.COLOR_SCOPE_BAR;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.f;
import static com.ionutbanu.scopetracer.analyzer.ReportFormat.formatDuration;
import static com.ionutbanu.scopetracer.analyzer.SvgText.characters;
import static com.ionutbanu.scopetracer.analyzer.SvgText.clean;
import static com.ionutbanu.scopetracer.analyzer.SvgText.cut;
import static com.ionutbanu.scopetracer.analyzer.SvgText.escape;

import com.ionutbanu.scopetracer.analyzer.RunStory.Step;
import com.ionutbanu.scopetracer.analyzer.TaskWords.TaskKey;
import com.ionutbanu.scopetracer.analyzer.TimeAxis.Tick;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One run on a clock: a row for every scope and every task on one time axis, each with a label, a
 * bar and a note, and each step's number at its time.
 *
 * <p>Nothing is attributed here. What happened to a task is said by {@link TaskWords}, as in the
 * cause diagram, the cancelling task is the one the {@code CANCELLED} step names, and a scope's
 * word is its {@link RunVerdict}, so the limits are theirs. A bar that has no recorded end reaches
 * the recording's end only where {@link SlowCancel#note} says that the task was still running.
 *
 * <p>Nothing here recurses over scopes: a run can be nested thousands deep.
 */
final class RunTimeline {

  private RunTimeline() {}

  /** With more rows than this (scopes plus tasks) the clock starts closed. */
  private static final int MAX_OPEN_ROWS = 200;

  private static final int MAX_TICKS = 9;

  /** The font sizes in pixels, in the stylesheet and for {@link SvgText#width}. */
  static final int FONT = 12;

  static final int SMALL_FONT = 11;

  private static final int PIN_HEIGHT = 18;

  /** CSS rules for {@link #render} and {@link #DEFS}, for a page with {@link ReportStyles#HEAD}. */
  static final String STYLESHEET =
      RunStyles.IGNORED_TEXT
          + """
      :root { --deadline-line: #00796b; }
      @media (prefers-color-scheme: dark) { :root:not([data-theme="light"]) { --deadline-line: #4db6ac; } }
      :root[data-theme="dark"] { --deadline-line: #4db6ac; }
      .clock { margin-bottom: 0.5rem; }
      .clock > summary { cursor: pointer; font-weight: bold; margin-bottom: 0.25rem; }
      .clock-defs { position: absolute; }
      .clock-defs line { stroke: var(--bg); stroke-width: 3; }
      .clock-scroll { overflow-x: auto; }
      .clock svg { display: block; }
      .clock text { font-family: monospace; fill: var(--fg); }
      .clock .grid { stroke: var(--border); stroke-width: 1; }
      .clock .tick-label { fill: var(--muted); }
      .clock .scope > .label { font-weight: bold; }
      .clock .hatch { fill: url(#clock-hatch); pointer-events: none; }
      .clock .hit { fill: none; pointer-events: all; }
      .clock .cancel-marker { stroke: var(--cancel-line); stroke-width: 2; stroke-dasharray: 4 2; }
      .clock .deadline-marker { stroke: var(--deadline-line); stroke-width: 2; }
      .clock .note.failed { fill: var(--failed-text); }
      .clock .note.cancelled { fill: var(--cancelled-text); }
      .clock .note.ignored { fill: var(--ignored-text); }
      .clock .note.critical { fill: var(--critical-text); }
      .clock .note.success { fill: var(--success-text); }
      .clock .note.unknown { fill: var(--unknown-text); }
      .clock .digits { fill: var(--bg); font-weight: bold; }
      .clock .tone-open { fill: var(--link); }
      .clock .tone-fail { fill: var(--failed-text); }
      .clock .tone-cancel { fill: var(--cancelled-text); }
      .clock .tone-ignored { fill: var(--ignored-text); }
      .clock .tone-ok { fill: var(--success-text); }
      .clock .tick-label, .clock .digits { text-anchor: middle; }
      .clock .bar { rx: 2px; }
      """
          + (".clock .pin rect { rx: " + PIN_HEIGHT / 2 + "px; }\n")
          + (".clock text { font-size: " + FONT + "px; }\n")
          + (".clock .tick-label, .clock .digits { font-size: " + SMALL_FONT + "px; }\n");

  /**
   * The hatching, once in a page that has clocks: stripes in the page's colour. Of zero size and
   * not {@code display:none}, which stops patterns working in some browsers.
   */
  static final String DEFS =
      "<svg class=\"clock-defs\" width=\"0\" height=\"0\" aria-hidden=\"true\"><defs>"
          + "<pattern id=\"clock-hatch\" width=\"7\" height=\"7\" patternUnits=\"userSpaceOnUse\""
          + " patternTransform=\"rotate(45)\"><line x1=\"1.5\" y1=\"0\" x2=\"1.5\" y2=\"7\"/>"
          + "</pattern></defs></svg>\n";

  // Sizes in pixels
  private static final int MARGIN = 8;
  private static final int TRACK = 600;
  private static final int MAX_LABEL = 280; // with its indent; a longer one is cut
  private static final int INDENT = 16; // for each level, and half of it for a task
  private static final int MAX_INDENT = 8; // levels

  private static final int AXIS_HEIGHT = 26;
  private static final int TICK_BASELINE = 14;
  private static final int TICK_GAP = 8; // between the labels of two ticks

  private static final int ROW_HEIGHT = 24;
  private static final int BAR_Y = 5;
  private static final int BAR_HEIGHT = 14;

  private static final int PIN_ROW = 20; // over the bar of a row with pins
  private static final int PIN_PAD = 6; // beside the digits
  private static final int PIN_GAP = 2;

  /** What all rows of one scope share. */
  private record Block(
      ScopeRecord scope,
      String name,
      RunVerdict verdict,
      int depth,
      long criticalTaskId,
      long finishedLast,
      long cancellingTaskId) {}

  /** A scope, or one of its tasks. */
  private static final class Row {
    final Block block;

    /** {@code null} in the scope's own row. */
    final TaskRecord task;

    final int indent;
    final List<Step> pins = new ArrayList<>();
    String label;
    String note;

    /** The class that colours the note. */
    String css;

    /** The {@code <title>} of the row, unescaped, or {@code null}. */
    String title;

    /** Where a task's bar ends, or {@code null} for a stub. */
    Instant end;

    int y;

    Row(Block block, TaskRecord task) {
      this.block = block;
      this.task = task;
      indent = INDENT * Math.min(block.depth(), MAX_INDENT) + (task == null ? 0 : INDENT / 2);
    }

    ScopeRecord scope() {
      return block.scope();
    }

    int height() {
      return pins.isEmpty() ? ROW_HEIGHT : ROW_HEIGHT + PIN_ROW;
    }

    int barY() {
      return y + height() - ROW_HEIGHT + BAR_Y;
    }
  }

  /** One drawing: its rows, and where its columns are. */
  private static final class Drawing {
    final StringBuilder sb;
    final Run run;
    final List<Step> steps;
    final RunWords words;
    final SlowCancel.Context context;
    final TaskWords taskWords;

    final List<Row> rows = new ArrayList<>();
    final Map<Long, Row> scopeRows = new HashMap<>();
    final Map<TaskKey, Row> taskRows = new HashMap<>();

    TimeAxis axis;
    List<Tick> ticks;
    int pinWidth;
    int trackX;
    int noteX;
    int width;

    Drawing(
        StringBuilder sb, Run run, List<Step> steps, RunWords words, SlowCancel.Context context) {
      this.sb = sb;
      this.run = run;
      this.steps = steps;
      this.words = words;
      this.context = context;
      taskWords = new TaskWords(run, steps, context);
    }

    // ── what to draw ─────────────────────────────────────────────────────────

    /** Every scope followed by its tasks, each of them by the scopes it opened. */
    void addRows() {
      var openerUnknown = new HashMap<Long, List<ScopeRecord>>();
      for (var scope : run.scopes()) {
        if (run.parentTask(scope).isPresent()) continue;
        run.parentScope(scope)
            .ifPresent(
                p -> openerUnknown.computeIfAbsent(p.scopeId(), k -> new ArrayList<>()).add(scope));
      }
      var stack = new ArrayDeque<Row>();
      stack.push(new Row(block(run.root()), null));
      while (!stack.isEmpty()) {
        var row = stack.pop();
        rows.add(row);
        var scope = row.scope();
        List<ScopeRecord> below;
        if (row.task == null) {
          scopeRows.put(scope.scopeId(), row);
          describeScope(row);
          below = openerUnknown.getOrDefault(scope.scopeId(), List.of());
        } else {
          taskRows.put(new TaskKey(scope.scopeId(), row.task.taskId()), row);
          describeTask(row);
          below = run.children(scope, row.task);
        }
        for (var child : below.reversed()) stack.push(new Row(block(child), null));
        if (row.task != null) continue;
        for (var task : scope.tasks().reversed()) stack.push(new Row(row.block, task));
      }
      for (var step : steps) rowOf(step).pins.add(step);
    }

    private Block block(ScopeRecord scope) {
      return new Block(
          scope,
          clean(words.scopeName(scope)),
          RunVerdict.of(run, scope),
          run.depth(scope),
          HtmlRenderer.criticalTaskId(scope),
          TaskWords.finishedLast(scope),
          taskWords.cancellingTaskId(scope));
    }

    private void describeScope(Row row) {
      var scope = row.scope();
      String name = row.block.name();
      row.label = cut(name, characters(MAX_LABEL - row.indent, FONT));
      if (!row.label.equals(name)) row.title = name;
      var note = new ArrayList<String>();
      if (scope.closeTime() != null && !scope.closeTime().isBefore(scope.openTime())) {
        note.add(formatDuration(Duration.between(scope.openTime(), scope.closeTime())));
      }
      note.add(RunWords.verdict(row.block.verdict()));
      String cause = TaskWords.ownersCancel(scope);
      if (cause != null) note.add(cause);
      if (scope != run.root() && run.parentTask(scope).isEmpty()) note.add("opener not recorded");
      row.note = String.join(" · ", note);
      row.css = "note";
    }

    private void describeTask(Row row) {
      var task = row.task;
      row.label = TaskWords.label(task, characters(MAX_LABEL - row.indent, FONT));
      var state = taskWords.state(row.scope(), task, row.block.finishedLast());
      row.title = TaskWords.title(task) + ": " + state.text();
      row.css = "note " + state.css();
      row.end = end(row.scope(), task);
      if (row.end == null) {
        row.note = state.text();
        return;
      }
      row.note =
          (task.completionTime() == null ? "at least " : "")
              + formatDuration(Duration.between(task.forkTime(), row.end))
              + " · "
              + state.text();
    }

    /** The recording's end only for a task that was still running then; else no guess is made. */
    private Instant end(ScopeRecord scope, TaskRecord task) {
      var end = task.completionTime();
      if (end != null) return end.isBefore(task.forkTime()) ? null : end;
      var note = SlowCancel.note(scope, task, context);
      return note != null && note.stillRunning() ? context.recordingEnd() : null;
    }

    private Row rowOf(Step step) {
      return switch (step.kind()) {
        case OPENED, OPENED_NESTED, CANCELLED, CLOSED -> scopeRows.get(step.scopeId());
        case FAILED, RETHROWN, IGNORED_CANCEL, SET_TIME ->
            taskRows.get(new TaskKey(step.scopeId(), step.taskId()));
      };
    }

    // ── sizes and positions ──────────────────────────────────────────────────

    void layOut() {
      axis = TimeAxis.of(run.scopes(), TRACK);
      double labels = 0;
      int y = AXIS_HEIGHT;
      for (var row : rows) {
        if (row.end != null) axis = axis.reaching(row.end);
        labels = Math.max(labels, row.indent + SvgText.width(row.label, FONT));
        row.y = y;
        y += row.height();
      }
      ticks = ticks();
      String digits = Integer.toString(steps.size());
      pinWidth = Math.max(PIN_HEIGHT, (int) Math.ceil(textWidth(digits)) + PIN_PAD);
      // Beside the track there is room for a pin moved by two others at the axis's first or last
      // time (no row has more than three steps), and for half the label of a tick there
      int side = pinWidth + PIN_GAP + pinWidth / 2;
      for (var tick : ticks) side = Math.max(side, (int) Math.ceil(textWidth(tick.label()) / 2));
      side += MARGIN;
      trackX = MARGIN + (int) Math.ceil(labels) + side;
      noteX = trackX + TRACK + side;
    }

    private static double textWidth(String text) {
      return SvgText.width(text, SMALL_FONT);
    }

    /**
     * The ticks at {@link ReportFormat#niceTickIntervalNs}, or at a multiple of it where they would
     * be too many or too close: that interval stops at 5 s.
     */
    private List<Tick> ticks() {
      var zero = run.root().openTime();
      long nice = ReportFormat.niceTickIntervalNs(axis.lengthNs(), MAX_TICKS - 1);
      for (long ten = 1; ; ten *= 10) {
        for (int times : new int[] {1, 2, 4}) {
          long interval = nice * ten * times;
          if (axis.tickCount(zero, interval) > MAX_TICKS) continue;
          var ticks = axis.ticks(zero, interval);
          if (!crowded(ticks)) return ticks;
        }
      }
    }

    private static boolean crowded(List<Tick> ticks) {
      for (int i = 1; i < ticks.size(); i++) {
        var a = ticks.get(i - 1);
        var b = ticks.get(i);
        double half = (textWidth(a.label()) + textWidth(b.label())) / 2;
        if (b.x() - a.x() < half + TICK_GAP) return true;
      }
      return false;
    }

    private double x(Instant t) {
      return trackX + axis.x(t);
    }

    // ── markup ───────────────────────────────────────────────────────────────

    void write() {
      double notes = 0;
      for (var row : rows) notes = Math.max(notes, SvgText.width(row.note, FONT));
      width = noteX + (int) Math.ceil(notes) + MARGIN;
      var last = rows.get(rows.size() - 1);
      int height = last.y + last.height() + MARGIN;
      boolean open = rows.size() <= MAX_OPEN_ROWS;
      sb.append("<details class=\"clock\"")
          .append(open ? " open=\"\"" : "")
          .append("><summary>The same run on a clock")
          .append(open ? "" : " (" + rows.size() + " rows)")
          .append("</summary>\n<div class=\"clock-scroll\" tabindex=\"0\">\n<svg width=\"")
          .append(width)
          .append("\" height=\"")
          .append(height)
          .append("\" viewBox=\"0 0 ")
          .append(width)
          .append(' ')
          .append(height)
          .append("\" role=\"group\" aria-label=\"")
          .append(escape(rows.get(0).block.name()))
          .append(" on a clock\">\n");
      writeTicks(height - MARGIN);
      for (var row : rows) {
        if (row.task == null) writeScope(row);
        else writeTask(row);
      }
      for (var row : rows) writePins(row);
      sb.append("</svg>\n</div>\n</details>\n");
    }

    private void writeTicks(int bottom) {
      sb.append("<g class=\"axis\" aria-hidden=\"true\">\n");
      for (var tick : ticks) {
        String x = coordinate(trackX + tick.x());
        sb.append("<line class=\"grid\" x1=\"")
            .append(x)
            .append("\" y1=\"")
            .append(TICK_BASELINE + 6)
            .append("\" x2=\"")
            .append(x)
            .append("\" y2=\"")
            .append(bottom)
            .append("\"/><text class=\"tick-label\" x=\"")
            .append(x)
            .append("\" y=\"")
            .append(TICK_BASELINE)
            .append("\">")
            .append(escape(tick.label()))
            .append("</text>\n");
      }
      sb.append("</g>\n");
    }

    private void writeScope(Row row) {
      var scope = row.scope();
      sb.append("<g class=\"row scope\" data-for-scope=\"")
          .append(scope.scopeId())
          .append("\" role=\"group\" aria-label=\"")
          .append(escape(row.block.name()))
          .append(", ")
          .append(RunWords.verdict(row.block.verdict()))
          .append("\">");
      writeLabel(row);
      var end = scope.closeTime() != null ? scope.closeTime() : axis.end();
      writeBar(
          row,
          Math.max(axis.width(scope.openTime(), end), TimeAxis.MIN_SCOPE_W),
          scope.openTime(),
          scope.closeTime() != null ? COLOR_SCOPE_BAR : COLOR_INCOMPLETE,
          HtmlRenderer.scopeBarTitle(scope));
      writeRest(row);
    }

    private void writeTask(Row row) {
      var scope = row.scope();
      var task = row.task;
      sb.append("<g class=\"row task\" data-scope-id=\"")
          .append(scope.scopeId())
          .append("\" data-task-id=\"")
          .append(task.taskId())
          .append("\" role=\"button\" tabindex=\"0\">");
      // The whole row takes the click, not only what is painted in it; first, so it covers nothing.
      // Inside the margins, where the focus ring around it shows
      writeRect("hit", MARGIN, row.y, width - 2 * MARGIN, row.height());
      sb.append("/>");
      writeLabel(row);
      var fork = task.forkTime();
      double width =
          row.end == null ? TimeAxis.STUB_W : Math.max(axis.width(fork, row.end), TimeAxis.STUB_W);
      boolean critical = task.taskId() == row.block.criticalTaskId();
      writeBar(
          row,
          width,
          fork,
          HtmlRenderer.outcomeColor(task.outcome())
              + (critical ? ";stroke:" + COLOR_CRITICAL_STROKE + ";stroke-width:2" : ""),
          HtmlRenderer.taskBarTitle(
              scope, task, row.block.criticalTaskId(), row.block.cancellingTaskId(), context));
      var cancel = scope.cancelTime();
      if (cancel != null && row.end != null) {
        var from = cancel.isAfter(fork) ? cancel : fork;
        if (row.end.isAfter(from)) {
          writeRect("hatch", x(from), row.barY(), x(fork) + width - x(from), BAR_HEIGHT);
          sb.append("/>");
        }
      }
      writeRest(row);
    }

    private void writeLabel(Row row) {
      if (row.title != null) sb.append("<title>").append(escape(row.title)).append("</title>");
      SvgText.write(sb, "label", MARGIN + row.indent, baseline(row), row.label);
    }

    private static int baseline(Row row) {
      return row.barY() + 11;
    }

    /**
     * @param title escaped, but with what XML does not allow still in it.
     */
    private void writeBar(Row row, double width, Instant from, String fill, String title) {
      writeRect("bar", x(from), row.barY(), width, BAR_HEIGHT);
      sb.append(" style=\"fill:")
          .append(fill)
          .append("\"><title>")
          .append(clean(title))
          .append("</title></rect>");
    }

    /** The note, and the segments of the scope's own markers across the row. */
    private void writeRest(Row row) {
      SvgText.write(sb, row.css, noteX, baseline(row), row.note);
      sb.append('\n');
      var scope = row.scope();
      // The dashes of the cancel are drawn over the deadline it can coincide with, so both show
      if (HtmlRenderer.drawsDeadline(scope, HtmlRenderer.scopeTimelineNs(scope))) {
        writeMarker(
            row,
            "deadline-marker",
            scope.openTime().plus(scope.timeout()),
            HtmlRenderer.deadlineMarkerTitle(scope));
      }
      if (scope.cancelTime() != null) {
        writeMarker(
            row, "cancel-marker", scope.cancelTime(), HtmlRenderer.cancelMarkerTitle(scope));
      }
      sb.append("</g>\n");
    }

    /**
     * @param title escaped; it holds no text from the recording.
     */
    private void writeMarker(Row row, String css, Instant at, String title) {
      SvgMarker.line(sb, css, coordinate(x(at)), row.y, row.y + row.height(), title);
    }

    private void writePins(Row row) {
      var wanted = row.pins.stream().mapToDouble(s -> x(s.at())).toArray();
      var at = apart(wanted, pinWidth + PIN_GAP);
      for (int i = 0; i < at.length; i++) {
        var step = row.pins.get(i);
        String tone = RunWords.tone(step).name().toLowerCase(Locale.ROOT);
        int y = row.barY() - PIN_GAP - PIN_HEIGHT;
        sb.append("<g class=\"pin\" data-step=\"")
            .append(step.number())
            .append("\" aria-hidden=\"true\">");
        writeRect("tone-" + tone, at[i] - pinWidth / 2.0, y, pinWidth, PIN_HEIGHT);
        sb.append("/><text class=\"digits\" x=\"")
            .append(coordinate(at[i]))
            .append("\" y=\"")
            .append(y + 13)
            .append("\">")
            .append(step.number())
            .append("</text></g>\n");
      }
    }

    /** An open {@code <rect}, for what else it has. */
    private void writeRect(String css, double x, int y, double width, int height) {
      sb.append("<rect class=\"")
          .append(css)
          .append("\" x=\"")
          .append(coordinate(x))
          .append("\" y=\"")
          .append(y)
          .append("\" width=\"")
          .append(coordinate(width))
          .append("\" height=\"")
          .append(height)
          .append('"');
    }
  }

  /** {@code v} with two decimals, or with none where it is a whole number to that precision. */
  private static String coordinate(double v) {
    String text = f(v);
    return text.endsWith(".00") ? text.substring(0, text.length() - 3) : text;
  }

  /**
   * {@code wanted}, in the order to be kept, moved so that each is {@code step} or more after the
   * one before it, with the least movement: those that would be too close, or that want to be left
   * of the one before (#400), are spread around their middle.
   */
  private static double[] apart(double[] wanted, double step) {
    int n = wanted.length;
    // Groups of neighbours that touch: the sum of where the first of the group would like to be
    var sums = new double[n];
    var sizes = new int[n];
    int groups = 0;
    for (int i = 0; i < n; i++) {
      sums[groups] = wanted[i] - i * step;
      sizes[groups] = 1;
      groups++;
      while (groups > 1
          && sums[groups - 2] / sizes[groups - 2] > sums[groups - 1] / sizes[groups - 1]) {
        groups--;
        sums[groups - 1] += sums[groups];
        sizes[groups - 1] += sizes[groups];
      }
    }
    var placed = new double[n];
    int i = 0;
    for (int g = 0; g < groups; g++) {
      for (int k = 0; k < sizes[g]; k++, i++) placed[i] = sums[g] / sizes[g] + i * step;
    }
    return placed;
  }

  /**
   * Appends the clock of {@code run}, with its heading.
   *
   * @param steps the run's {@link RunStory}, made with {@code context}.
   */
  static void render(
      StringBuilder sb, Run run, List<Step> steps, RunWords words, SlowCancel.Context context) {
    var drawing = new Drawing(sb, run, steps, words, context);
    drawing.addRows();
    drawing.layOut();
    drawing.write();
  }
}
