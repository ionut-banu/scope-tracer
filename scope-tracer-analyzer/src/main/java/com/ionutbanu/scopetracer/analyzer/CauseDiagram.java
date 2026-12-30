package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.SvgText.characters;
import static com.ionutbanu.scopetracer.analyzer.SvgText.clean;
import static com.ionutbanu.scopetracer.analyzer.SvgText.cut;
import static com.ionutbanu.scopetracer.analyzer.SvgText.escape;
import static com.ionutbanu.scopetracer.analyzer.SvgText.width;

import com.ionutbanu.scopetracer.analyzer.RunStory.Step;
import com.ionutbanu.scopetracer.analyzer.RunStory.StepKind;
import com.ionutbanu.scopetracer.analyzer.TaskWords.State;
import com.ionutbanu.scopetracer.analyzer.TaskWords.TaskKey;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * One run as an SVG: scopes as dashed containers, tasks as boxes, arrows for what opened, cancelled
 * or threw into what, and each step's number on the thing it is about.
 *
 * <p>Nothing is attributed here. The cancelling task, a rethrow and a task that kept running are
 * those of the {@link RunStory} steps, the root cause is {@link RunFacts#rootCause} and a scope's
 * colour and word are its {@link RunVerdict}, so the limits are theirs.
 *
 * <p>The root lays its tasks out in a row, a scope under it in a column, and so on by turns; the
 * scopes a task opened are below its box in a row and to the right of it in a column. Every
 * coordinate is a whole number of pixels, sizes first and positions after.
 */
final class CauseDiagram {

  /** The most boxes a diagram has, a folded one counted once. */
  static final int MAX_BOXES = 40;

  /** The most scopes a diagram has, which bounds the depth of the recursion here. */
  static final int MAX_SCOPES = 40;

  /** A scope with more tasks than this has its equal ones folded. */
  private static final int FOLD_ABOVE = 6;

  /** The font sizes in pixels, in the stylesheet and for {@link SvgText#width}. */
  static final int LABEL_FONT = 13;

  static final double SMALL_FONT = 11.5;

  /** CSS rules for {@link #render} and {@link #DEFS}, for a page with {@link ReportStyles#HEAD}. */
  static final String STYLESHEET =
      RunStyles.IGNORED_TEXT
          + """
      .diagram-note { color: var(--muted); font-size: 0.85rem; }
      .cause-defs { position: absolute; }
      .cause-defs .opens { fill: var(--muted); }
      .cause-defs .cancels { fill: var(--cancelled-text); }
      .cause-defs .throws { fill: var(--failed-text); }
      .cause { overflow-x: auto; margin-bottom: 0.5rem; }
      .cause svg { display: block; }
      .cause text { font-family: monospace; fill: var(--fg); }
      .cause .scope > rect { fill: none; stroke-width: 1.5; stroke-dasharray: 6 4; }
      .cause .scope > rect.neutral { stroke: var(--muted); }
      .cause .scope > rect.failed { stroke: var(--failed-text); }
      .cause .scope > rect.cancelled { stroke: var(--cancelled-text); }
      .cause .scope > rect.unknown { stroke: var(--unknown-text); stroke-dasharray: 2 4; }
      .cause .scope > text.name, .cause .box > text.label { font-weight: bold; }
      .cause .scope > text.about { fill: var(--muted); }
      .cause .box rect { fill: var(--input-bg); stroke-width: 2; }
      .cause .box > rect.failed { stroke: var(--failed-text); }
      .cause .box > rect.cancelled { stroke: var(--cancelled-text); stroke-dasharray: 5 3; }
      .cause .box > rect.ignored { stroke: var(--ignored-text); stroke-width: 3; }
      .cause .box > rect.critical { stroke: var(--critical-text); stroke-width: 3; }
      .cause .box > rect.success { stroke: var(--success-text); }
      .cause .box > rect.unknown { stroke: var(--unknown-text); stroke-dasharray: 2 3; }
      .cause .box > text.failed { fill: var(--failed-text); }
      .cause .box > text.cancelled { fill: var(--cancelled-text); }
      .cause .box > text.ignored { fill: var(--ignored-text); }
      .cause .box > text.critical { fill: var(--critical-text); }
      .cause .box > text.success { fill: var(--success-text); }
      .cause .box > text.unknown { fill: var(--unknown-text); }
      .cause .box > text.not-ended { fill: var(--muted); }
      .cause .not-ended { display: none; }
      .cause .pending .not-ended { display: inline; }
      .cause .pending .state { display: none; }
      .cause .box.pending > rect { stroke: var(--muted); stroke-width: 1.5; stroke-dasharray: none; }
      .cause .arrow path { fill: none; stroke-width: 2; }
      .cause .arrow.opens path { stroke: var(--muted); stroke-width: 1.5; }
      .cause .arrow.cancels path { stroke: var(--cancelled-text); }
      .cause .arrow.throws path { stroke: var(--failed-text); }
      .cause .arrow.opens text { fill: var(--muted); }
      .cause .arrow.cancels text { fill: var(--cancelled-text); }
      .cause .arrow.throws text { fill: var(--failed-text); }
      .cause .pin text { fill: var(--bg); font-weight: bold; }
      .cause .tone-open { fill: var(--link); }
      .cause .tone-fail { fill: var(--failed-text); }
      .cause .tone-cancel { fill: var(--cancelled-text); }
      .cause .tone-ignored { fill: var(--ignored-text); }
      .cause .tone-ok { fill: var(--success-text); }
      .cause .box > text, .cause .pin text { text-anchor: middle; }
      .cause .word.end { text-anchor: end; }
      .cause rect { rx: 5px; }
      """
          + (".cause text { font-size: " + SMALL_FONT + "px; }\n")
          + (".cause .name, .cause .label { font-size: " + LABEL_FONT + "px; }\n");

  /**
   * The arrowheads, once in a page that has diagrams. Of zero size and not {@code display:none},
   * which stops markers working in some browsers.
   */
  static final String DEFS =
      "<svg class=\"cause-defs\" width=\"0\" height=\"0\" aria-hidden=\"true\"><defs>"
          + arrowhead("opens")
          + arrowhead("cancels")
          + arrowhead("throws")
          + "</defs></svg>\n";

  private static final String NOTE =
      "<p class=\"diagram-note\">This run is too large for a diagram. See the steps and the"
          + " clock.</p>";

  // Sizes in pixels
  private static final int BOX_WIDTH = 224; // holds "kept running at least 9999.999s"
  private static final int BOX_HEIGHT = 50;
  private static final int TEXT_MARGIN = 4;

  private static final int MARGIN = 8;
  private static final int PAD = 14;
  private static final int GAP = 24;
  private static final int MIN_SCOPE_WIDTH = 200;
  private static final int MAX_HEADER = 300; // a longer header text does not widen its scope
  private static final int HEADER = 40;
  private static final int CAUSE_LINE = 14;
  private static final int HEADER_X = 12;

  private static final int PIN = 12; // a pin's radius
  private static final int PIN_INSET = 18; // from a scope's corner to the centre of a pin
  private static final int PIN_STEP = 26; // between the centres of two pins side by side
  private static final int PIN_ROW = 28; // over the boxes of a unit with pins

  // Under a box in a row: what the arrows to and from one child scope take
  private static final int BELOW = 58;
  private static final int BELOW_PIN = 32;
  private static final int RAILS = 36; // left of the children, for those after the first
  private static final int THROWS_X = 16;
  private static final int OPENS_AFTER_THROWS = 130;

  // Right of a box in a column: the same
  private static final int BESIDE = 84;
  private static final int BESIDE_WITH_THROWS = 140;
  private static final int OPENS_Y = 14;
  private static final int THROWS_Y = 36;

  // The line all cancels of one scope share: over the boxes of a row, left of those of a column
  private static final int TRUNK_ABOVE = 18; // from the header to the line
  private static final int TRUNK_TO_BOX = 24;
  private static final int TRUNK_LEFT = 74; // from the padding to the boxes
  private static final int TRUNK_TO_COLUMN = 20;

  /** What may share a box within one scope. */
  private record FoldKey(String taskKey, String state) {}

  /** A task, or several equal ones. */
  private static final class Box {
    final ScopeRecord scope;
    final List<TaskRecord> tasks;
    final State state;
    final List<Step> pins = new ArrayList<>();
    int x;
    int y;

    Box(ScopeRecord scope, List<TaskRecord> tasks, State state) {
      this.scope = scope;
      this.tasks = tasks;
      this.state = state;
    }

    TaskRecord first() {
      return tasks.get(0);
    }

    boolean folded() {
      return tasks.size() > 1;
    }

    /** What an arrow calls it. */
    String end() {
      return (folded() ? "fold:" : "task:") + scope.scopeId() + ":" + first().taskId();
    }
  }

  /** A box with the scopes its task opened, or one scope whose opener is not recorded. */
  private static final class Unit {
    final Box box;
    final List<Node> children = new ArrayList<>();

    /** The task's {@code RETHROWN} step, or {@code null}. */
    Step rethrown;

    int width;
    int height;

    Unit(Box box) {
      this.box = box;
    }

    int pinRow() {
      return box == null || box.pins.isEmpty() ? 0 : PIN_ROW;
    }

    boolean throwsFrom(Node child) {
      return rethrown != null && rethrown.causeScopeId() == child.scope.scopeId();
    }
  }

  /** A scope and where it goes. */
  private static final class Node {
    final ScopeRecord scope;
    final RunVerdict verdict;

    /** Whether the tasks are in a row; otherwise in a column. */
    final boolean row;

    final List<Unit> units = new ArrayList<>();
    final List<Step> leftPins = new ArrayList<>();
    final List<Step> rightPins = new ArrayList<>();

    /** The cancelling task's box and the step, when there is a box to draw an arrow to. */
    Box canceller;

    Step cancelled;
    final List<Box> targets = new ArrayList<>();

    String name;
    String about;
    String cause;
    boolean cut;
    int x;
    int y;
    int width;
    int height;

    Node(ScopeRecord scope, RunVerdict verdict, boolean row) {
      this.scope = scope;
      this.verdict = verdict;
      this.row = row;
    }

    int header() {
      return cause == null ? HEADER : HEADER + CAUSE_LINE;
    }

    /** Where the boxes start, below the header and the line of the cancels. */
    int top() {
      int lines = header() + (row && canceller != null ? TRUNK_ABOVE + TRUNK_TO_BOX : 8);
      return row ? lines + units.stream().mapToInt(Unit::pinRow).max().orElse(0) : lines;
    }

    String end() {
      return "scope:" + scope.scopeId();
    }
  }

  private record Pin(Step step, int x, int y) {}

  /**
   * The word at an arrow.
   *
   * @param css {@code word}, or {@code word end} for one that ends at {@code x}.
   */
  private record Word(String text, int x, int y, String css) {}

  private final StringBuilder sb;
  private final Run run;
  private final List<Step> steps;
  private final RunWords words;
  private final SlowCancel.Context context;

  /** Tasks a step is about, or names as the cause. */
  private final Set<TaskKey> inSteps = new HashSet<>();

  /** Not made for a run with too many scopes. */
  private TaskWords taskWords;

  private final Map<Long, Node> nodes = new HashMap<>();
  private final List<Pin> pins = new ArrayList<>();
  private int boxWidth = BOX_WIDTH;

  private CauseDiagram(
      StringBuilder sb, Run run, List<Step> steps, RunWords words, SlowCancel.Context context) {
    this.sb = sb;
    this.run = run;
    this.steps = steps;
    this.words = words;
    this.context = context;
  }

  /**
   * Appends the diagram of {@code run}, or a line that it is too large for one.
   *
   * @param steps the run's {@link RunStory}, made with {@code context}.
   * @return whether the diagram was drawn.
   */
  static boolean render(
      StringBuilder sb, Run run, List<Step> steps, RunWords words, SlowCancel.Context context) {
    return new CauseDiagram(sb, run, steps, words, context).render();
  }

  private boolean render() {
    if (run.scopes().size() > MAX_SCOPES) return tooLarge();
    readSteps();
    var boxes = new HashMap<Long, List<Box>>();
    int count = 0;
    for (var scope : run.scopes()) {
      var own = boxes(scope);
      count += own.size();
      if (count > MAX_BOXES) return tooLarge();
      boxes.put(scope.scopeId(), own);
    }
    // run.scopes() has every scope after its parent
    for (var scope : run.scopes()) addNode(scope, boxes.get(scope.scopeId()));

    var root = nodes.get(run.root().scopeId());
    measure(root);
    place(root, MARGIN, MARGIN);
    write(root);
    return true;
  }

  private boolean tooLarge() {
    sb.append(NOTE);
    return false;
  }

  // ── what to draw ───────────────────────────────────────────────────────────

  private void readSteps() {
    taskWords = new TaskWords(run, steps, context);
    for (var s : steps) {
      inSteps.add(new TaskKey(s.scopeId(), s.taskId()));
      inSteps.add(new TaskKey(s.causeScopeId(), s.causeTaskId()));
    }
  }

  /** The boxes of {@code scope} in fork order, a folded one where its first task would be. */
  private List<Box> boxes(ScopeRecord scope) {
    var tasks = scope.tasks();
    long finishedLast = TaskWords.finishedLast(scope);
    var boxes = new ArrayList<Box>();
    var equal = new HashMap<FoldKey, Box>();
    for (var task : tasks) {
      var state = taskWords.state(scope, task, finishedLast);
      if (tasks.size() <= FOLD_ABOVE
          || inSteps.contains(new TaskKey(scope.scopeId(), task.taskId()))
          || !run.children(scope, task).isEmpty()) {
        boxes.add(new Box(scope, List.of(task), state));
        continue;
      }
      var key = new FoldKey(RepeatedScopeStats.taskKey(task), state.text());
      var box = equal.get(key);
      if (box == null) {
        box = new Box(scope, new ArrayList<>(), state);
        equal.put(key, box);
        boxes.add(box);
      }
      box.tasks.add(task);
    }
    return boxes;
  }

  private void addNode(ScopeRecord scope, List<Box> boxes) {
    var node = new Node(scope, RunVerdict.of(run, scope), run.depth(scope) % 2 == 0);
    nodes.put(scope.scopeId(), node);
    var byTask = new HashMap<Long, Unit>();
    var cancelled = taskWords.cancelled(scope);
    for (var box : boxes) {
      var unit = new Unit(box);
      node.units.add(unit);
      byTask.put(box.first().taskId(), unit);
      unit.rethrown = taskWords.rethrown(scope, box.first());
      if (taskWords.cancelledBy(scope, box.first()) != -1) node.targets.add(box);
      // even, so that the middle is a whole pixel
      int half = (int) Math.ceil(width(box.state.text(), SMALL_FONT) / 2) + TEXT_MARGIN;
      boxWidth = Math.max(boxWidth, 2 * half);
    }
    if (!node.targets.isEmpty()) {
      node.cancelled = cancelled;
      node.canceller = byTask.get(cancelled.causeTaskId()).box;
    }

    for (var s : steps) {
      if (s.scopeId() != scope.scopeId()) continue;
      switch (s.kind()) {
        case OPENED -> node.leftPins.add(s);
        case OPENED_NESTED -> {
          if (run.parentTask(scope).isEmpty()) node.leftPins.add(s);
        }
        case CANCELLED -> {
          if (node.canceller == null) node.rightPins.add(s);
        }
        case CLOSED -> node.rightPins.add(s);
        case FAILED, IGNORED_CANCEL, SET_TIME -> byTask.get(s.taskId()).box.pins.add(s);
        case RETHROWN -> {} // with its arrow
      }
    }

    node.cause = TaskWords.ownersCancel(scope);

    var parent = run.parentScope(scope).map(p -> nodes.get(p.scopeId()));
    if (parent.isEmpty()) return;
    var units = parent.get().units;
    var opener =
        run.parentTask(scope)
            .flatMap(
                t ->
                    units.stream()
                        .filter(u -> u.box != null && u.box.first().taskId() == t.taskId())
                        .findFirst())
            .orElseGet(
                () -> {
                  var alone = new Unit(null);
                  units.add(alone);
                  return alone;
                });
    opener.children.add(node);
  }

  // ── sizes and positions ────────────────────────────────────────────────────

  private void measure(Node node) {
    int width = 0;
    int height = 0;
    for (var unit : node.units) {
      unit.children.forEach(this::measure);
      measure(unit, node);
      if (node.row) {
        width += unit.width + (width == 0 ? 0 : GAP);
        height = Math.max(height, unit.height);
      } else {
        width = Math.max(width, unit.width);
        height += unit.height + (height == 0 ? 0 : GAP);
      }
    }
    node.height = node.top() + height + PAD;
    if (!node.row && node.canceller != null) width += TRUNK_LEFT;
    header(node, width + 2 * PAD);
  }

  private void measure(Unit unit, Node node) {
    var children = unit.children;
    if (unit.box == null) {
      unit.width = children.get(0).width;
      unit.height = children.get(0).height;
      return;
    }
    int widest = children.stream().mapToInt(c -> c.width).max().orElse(0);
    int stacked = children.stream().mapToInt(c -> c.height).sum();
    if (node.row) {
      unit.width = Math.max(boxWidth, rails(unit) + widest);
      unit.height = BOX_HEIGHT + children.size() * BELOW + stacked;
    } else {
      unit.width = boxWidth + (children.isEmpty() ? 0 : beside(node) + widest);
      unit.height =
          unit.pinRow() + Math.max(BOX_HEIGHT, stacked + Math.max(0, children.size() - 1) * GAP);
    }
  }

  private static int rails(Unit unit) {
    return unit.children.size() > 1 ? RAILS : 0;
  }

  private static int beside(Node node) {
    return node.units.stream().anyMatch(u -> u.rethrown != null) ? BESIDE_WITH_THROWS : BESIDE;
  }

  /** The width of {@code node}, at least {@code width}, and its header cut to that. */
  private void header(Node node, int width) {
    String name = clean(words.scopeName(node.scope));
    String verdict = RunWords.verdict(node.verdict);
    String joiner =
        node.scope.joiner() == null || node.scope.joiner().isBlank()
            ? null
            : clean(RunWords.joinerName(node.scope.joiner()));
    String about = joiner == null ? verdict : joiner + " · " + verdict;
    double wanted = Math.max(width(name, LABEL_FONT), width(about, SMALL_FONT));
    if (node.cause != null) wanted = Math.max(wanted, width(node.cause, SMALL_FONT));

    int beside =
        headerX(node) + (node.rightPins.isEmpty() ? PAD : 10 + PIN_STEP * node.rightPins.size());
    node.width =
        Math.max(
            Math.max(width, MIN_SCOPE_WIDTH),
            beside + (int) Math.ceil(Math.min(wanted, MAX_HEADER)));

    int room = node.width - beside;
    node.name = cut(name, characters(room, LABEL_FONT));
    node.about =
        joiner == null
            ? verdict
            : cut(joiner, characters(room, SMALL_FONT) - verdict.length() - 3) + " · " + verdict;
    node.cut = !node.name.equals(name) || !node.about.equals(about);
  }

  private static int headerX(Node node) {
    return node.leftPins.isEmpty() ? HEADER_X : PIN_INSET + PIN + 6;
  }

  private void place(Node node, int x, int y) {
    node.x = x;
    node.y = y;
    int nextX = x + PAD + (!node.row && node.canceller != null ? TRUNK_LEFT : 0);
    int nextY = y + node.top();
    for (var unit : node.units) {
      int childX = nextX;
      int childY = nextY;
      if (unit.box != null) {
        unit.box.x = nextX;
        // the boxes of a row are level, below the pins of any of them
        unit.box.y = node.row ? nextY : nextY + unit.pinRow();
        childX += node.row ? rails(unit) : boxWidth + beside(node);
        childY = node.row ? nextY + BOX_HEIGHT + BELOW : unit.box.y;
      }
      for (var child : unit.children) {
        place(child, childX, childY);
        childY += child.height + (node.row ? BELOW : GAP);
      }
      if (node.row) nextX += unit.width + GAP;
      else nextY += unit.height + GAP;
    }
  }

  // ── markup ─────────────────────────────────────────────────────────────────

  private void write(Node root) {
    int width = root.width + 2 * MARGIN;
    int height = root.height + 2 * MARGIN;
    sb.append("<div class=\"cause\" tabindex=\"0\">\n<svg width=\"")
        .append(width)
        .append("\" height=\"")
        .append(height)
        .append("\" viewBox=\"0 0 ")
        .append(width)
        .append(' ')
        .append(height)
        .append("\" role=\"group\" aria-label=\"Cause diagram of ")
        .append(escape(words.scopeName(root.scope)))
        .append("\">\n");
    writeScope(root);
    for (var scope : run.scopes()) writeArrows(nodes.get(scope.scopeId()));
    pins.sort(Comparator.comparingInt(p -> p.step().number()));
    pins.forEach(this::writePin);
    sb.append("</svg>\n</div>\n");
  }

  /** The container with its header, its boxes and the scopes inside it. */
  private void writeScope(Node node) {
    String name = escape(words.scopeName(node.scope));
    sb.append("<g class=\"scope\" data-for-scope=\"")
        .append(node.scope.scopeId())
        .append("\" role=\"group\" aria-label=\"")
        .append(name)
        .append(", ")
        .append(RunWords.verdict(node.verdict))
        .append("\">");
    if (node.cut) {
      sb.append("<title>").append(name);
      if (node.scope.joiner() != null) sb.append(" · ").append(escape(node.scope.joiner()));
      sb.append("</title>");
    }
    writeRect(outline(node.verdict), node.x, node.y, node.width, node.height);
    int x = node.x + headerX(node);
    SvgText.write(sb, "name", x, node.y + 19, node.name);
    SvgText.write(sb, "about", x, node.y + 34, node.about);
    if (node.cause != null) {
      SvgText.write(sb, "about", x, node.y + 34 + CAUSE_LINE, node.cause);
    }
    sb.append('\n');
    for (int i = 0; i < node.leftPins.size(); i++) {
      pin(node.leftPins.get(i), node.x + PIN_INSET + i * PIN_STEP, node.y + PIN_INSET);
    }
    // the last step, the close, is in the corner
    int right = node.x + node.width - PIN_INSET;
    for (int i = node.rightPins.size() - 1; i >= 0; i--, right -= PIN_STEP) {
      pin(node.rightPins.get(i), right, node.y + PIN_INSET);
    }
    for (var unit : node.units) {
      if (unit.box != null) writeBox(unit.box);
      unit.children.forEach(this::writeScope);
    }
    sb.append("</g>\n");
  }

  private static String outline(RunVerdict verdict) {
    return switch (verdict) {
      case SUCCEEDED -> "neutral";
      case FAILED, FAILED_WITHOUT_THROWING, FAILED_THROW_UNKNOWN -> "failed";
      case TIMED_OUT, CANCELLED, CANCELLED_CAUSE_UNKNOWN -> "cancelled";
      case UNFINISHED -> "unknown";
    };
  }

  private void writeBox(Box box) {
    sb.append("<g class=\"box").append(box.folded() ? " folded" : "").append('"');
    if (!box.folded()) {
      sb.append(" data-scope-id=\"")
          .append(box.scope.scopeId())
          .append("\" data-task-id=\"")
          .append(box.first().taskId())
          .append("\" role=\"button\" tabindex=\"0\"");
    }
    int end = endStep(box);
    if (end != -1) sb.append(" data-end-step=\"").append(end).append('"');
    sb.append("><title>")
        .append(escape(title(box)))
        .append(": ")
        .append(box.state.text())
        .append("</title>");
    writeRect(box.state.css(), box.x, box.y, boxWidth, BOX_HEIGHT);
    int middle = box.x + boxWidth / 2;
    SvgText.write(sb, "label", middle, box.y + 21, label(box));
    int stateY = box.y + 39;
    SvgText.write(sb, "state " + box.state.css(), middle, stateY, box.state.text());
    if (!TaskWords.NEVER_STARTED.equals(box.state.text())) {
      SvgText.write(sb, "not-ended", middle, stateY, "not ended yet");
    }
    sb.append("</g>\n");
    for (int i = 0; i < box.pins.size(); i++) {
      pin(box.pins.get(i), box.x + PIN + i * PIN_STEP, box.y - PIN - 2);
    }
  }

  /** The first step by which every task of the box has ended, 0 for never started, -1 for none. */
  private int endStep(Box box) {
    int last = 0;
    for (var task : box.tasks) {
      if (box.scope.neverStarted(task)) continue;
      var end = task.completionTime();
      if (end == null) return -1;
      int step =
          steps.stream()
              .filter(s -> !s.at().isBefore(end))
              .findFirst()
              .map(Step::number)
              .orElse(steps.size());
      last = Math.max(last, step);
    }
    return last;
  }

  private String label(Box box) {
    int room = characters(boxWidth - 2 * TEXT_MARGIN, LABEL_FONT);
    if (box.folded()) {
      String times = " ×" + box.tasks.size();
      return cut(clean(foldedName(box, RunWords::shortName)), room - times.length()) + times;
    }
    return TaskWords.label(box.first(), room);
  }

  private static String title(Box box) {
    if (box.folded()) {
      return foldedName(box, TaskRecord::taskName) + " ×" + box.tasks.size();
    }
    return TaskWords.title(box.first());
  }

  /**
   * The name all tasks of a folded box have, {@code task} when none has one, and otherwise their
   * common call site.
   */
  private static String foldedName(Box box, Function<TaskRecord, String> nameOf) {
    var names =
        box.tasks.stream()
            .map(t -> TaskWords.unnamed(t) ? "task" : nameOf.apply(t))
            .collect(Collectors.toSet());
    return names.size() == 1
        ? names.iterator().next()
        : RepeatedScopeStats.callSiteLabel(box.first().callSite());
  }

  // ── arrows and pins ────────────────────────────────────────────────────────

  private void writeArrows(Node node) {
    for (var unit : node.units) {
      if (unit.box == null) continue;
      for (int i = 0; i < unit.children.size(); i++) {
        if (node.row) arrowsBelow(unit, unit.children.get(i), i == 0);
        else arrowsBeside(unit, unit.children.get(i), i == 0);
      }
    }
    if (node.canceller == null) return;
    if (node.row) cancelsAbove(node);
    else cancelsLeft(node);
  }

  /**
   * Between a box in a row and a scope under it. To the first scope the arrows are straight; those
   * of a later one go down or up to the left of the scopes before it.
   */
  private void arrowsBelow(Unit unit, Node child, boolean first) {
    var box = unit.box;
    int bottom = box.y + BOX_HEIGHT;
    int gap = child.y - BELOW;
    int throwsX = child.x + THROWS_X;
    boolean thrown = unit.throwsFrom(child);
    int opensX = thrown ? throwsX + OPENS_AFTER_THROWS : box.x + boxWidth / 2;
    String opens =
        first
            ? move(opensX, bottom) + "V" + child.y
            : move(box.x + 24, bottom) + "V" + (gap + 7) + "H" + opensX + "V" + child.y;
    var opensWord = new Word("opens", opensX + PIN + 5, gap + BELOW_PIN + 4, "word");
    arrow("opens", box.end(), child.end(), null, opens, opensWord);
    opened(child, opensX, gap + BELOW_PIN);
    if (!thrown) return;
    String up =
        first
            ? move(throwsX, child.y) + "V" + bottom
            : move(throwsX, child.y) + "V" + (gap + 14) + "H" + (box.x + 10) + "V" + bottom;
    var throwsWord = new Word("join() throws", throwsX + PIN + 5, gap + BELOW_PIN + 4, "word");
    arrow("throws", child.end(), box.end(), unit.rethrown, up, throwsWord);
    pin(unit.rethrown, throwsX, gap + BELOW_PIN);
  }

  /** Between a box in a column and a scope to its right; as {@link #arrowsBelow}, turned. */
  private void arrowsBeside(Unit unit, Node child, boolean first) {
    var box = unit.box;
    int right = box.x + boxWidth;
    int bottom = box.y + BOX_HEIGHT;
    int opensY = child.y + OPENS_Y;
    String start = first ? move(right, opensY) : move(right - 10, bottom) + "V" + opensY;
    var opensWord = new Word("opens", right + PIN_INSET + PIN + 5, opensY - 4, "word");
    arrow("opens", box.end(), child.end(), null, start + "H" + child.x, opensWord);
    opened(child, right + PIN_INSET, opensY);
    if (!unit.throwsFrom(child)) return;
    int throwsY = child.y + THROWS_Y;
    String back = first ? "H" + right : "H" + (right - 24) + "V" + bottom;
    var throwsWord = new Word("join() throws", right + PIN, throwsY + 13, "word");
    String path = move(child.x, throwsY) + back;
    arrow("throws", child.end(), box.end(), unit.rethrown, path, throwsWord);
    pin(unit.rethrown, child.x - PIN_INSET, throwsY);
  }

  private void opened(Node child, int x, int y) {
    steps.stream()
        .filter(s -> s.kind() == StepKind.OPENED_NESTED)
        .filter(s -> s.scopeId() == child.scope.scopeId())
        .forEach(s -> pin(s, x, y));
  }

  /** In a row: up from the cancelling box, along a line over all boxes, down to each target. */
  private void cancelsAbove(Node node) {
    int line = node.y + node.header() + TRUNK_ABOVE;
    int from = node.canceller.x + boxWidth / 2;
    int side = node.targets.stream().anyMatch(t -> t.x > node.canceller.x) ? 1 : -1;
    int x = from + side * 30;
    var word = new Word("cancels", x + side * (PIN + 5), line - 4, side > 0 ? "word" : "word end");
    String start = move(from, node.canceller.y) + "V" + line;
    for (var target : node.targets) {
      cancel(node, target, start + "H" + (target.x + boxWidth / 2) + "V" + target.y, word);
      word = null; // once per scope
    }
    pin(node.cancelled, x, line);
  }

  /** In a column: the same to the left of all boxes. */
  private void cancelsLeft(Node node) {
    int line = node.canceller.x - TRUNK_TO_COLUMN;
    int from = node.canceller.y + BOX_HEIGHT / 2;
    int side = node.targets.stream().anyMatch(t -> t.y > node.canceller.y) ? 1 : -1;
    var word = new Word("cancels", line - 5, from + 4, "word end");
    String start = move(node.canceller.x, from) + "H" + line;
    for (var target : node.targets) {
      cancel(node, target, start + "V" + (target.y + BOX_HEIGHT / 2) + "H" + target.x, word);
      word = null;
    }
    pin(node.cancelled, line, from + side * 36);
  }

  private void cancel(Node node, Box target, String path, Word word) {
    arrow("cancels", node.canceller.end(), target.end(), node.cancelled, path, word);
  }

  private static String move(int x, int y) {
    return "M" + x + "," + y;
  }

  /**
   * @param step the step the arrow is about, or {@code null} for one that is always there.
   * @param word what is written at the arrow, or {@code null}.
   */
  private void arrow(String kind, String from, String to, Step step, String path, Word word) {
    sb.append("<g class=\"arrow ")
        .append(kind)
        .append("\" data-arrow=\"")
        .append(kind)
        .append("\" data-from=\"")
        .append(from)
        .append("\" data-to=\"")
        .append(to)
        .append('"');
    if (step != null) sb.append(" data-step=\"").append(step.number()).append('"');
    sb.append("><path d=\"")
        .append(path)
        .append("\" marker-end=\"url(#cause-")
        .append(kind)
        .append(")\"/>");
    if (word != null) SvgText.write(sb, word.css(), word.x(), word.y(), word.text());
    sb.append("</g>\n");
  }

  private static String arrowhead(String kind) {
    return "<marker id=\"cause-"
        + kind
        + "\" viewBox=\"0 0 8 8\" refX=\"8\" refY=\"4\" markerWidth=\"9\" markerHeight=\"9\""
        + " markerUnits=\"userSpaceOnUse\" orient=\"auto\"><path class=\""
        + kind
        + "\" d=\"M0,0 L8,4 L0,8 z\"/></marker>";
  }

  /** Kept until the end, so that no arrow is drawn over a pin. */
  private void pin(Step step, int x, int y) {
    pins.add(new Pin(step, x, y));
  }

  private void writePin(Pin pin) {
    int number = pin.step().number();
    sb.append("<g class=\"pin\" data-step=\"")
        .append(number)
        .append("\" aria-hidden=\"true\"><circle class=\"tone-")
        .append(RunWords.tone(pin.step()).name().toLowerCase(Locale.ROOT))
        .append("\" cx=\"")
        .append(pin.x())
        .append("\" cy=\"")
        .append(pin.y())
        .append("\" r=\"")
        .append(PIN)
        .append("\"/>");
    SvgText.write(sb, "digits", pin.x(), pin.y() + 4, Integer.toString(number));
    sb.append("</g>\n");
  }

  // ── shapes and text ────────────────────────────────────────────────────────

  private void writeRect(String css, int x, int y, int width, int height) {
    sb.append("<rect class=\"")
        .append(css)
        .append("\" x=\"")
        .append(x)
        .append("\" y=\"")
        .append(y)
        .append("\" width=\"")
        .append(width)
        .append("\" height=\"")
        .append(height)
        .append("\"/>");
  }
}
