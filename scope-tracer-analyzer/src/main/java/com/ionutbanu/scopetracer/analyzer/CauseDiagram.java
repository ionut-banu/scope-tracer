package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.ScopeLayout.move;
import static com.ionutbanu.scopetracer.analyzer.ScopeLayout.writeRect;
import static com.ionutbanu.scopetracer.analyzer.SvgText.characters;
import static com.ionutbanu.scopetracer.analyzer.SvgText.clean;
import static com.ionutbanu.scopetracer.analyzer.SvgText.cut;
import static com.ionutbanu.scopetracer.analyzer.SvgText.escape;
import static com.ionutbanu.scopetracer.analyzer.SvgText.width;

import com.ionutbanu.scopetracer.analyzer.RunStory.Step;
import com.ionutbanu.scopetracer.analyzer.RunStory.StepKind;
import com.ionutbanu.scopetracer.analyzer.ScopeLayout.Arrow;
import com.ionutbanu.scopetracer.analyzer.ScopeLayout.Node;
import com.ionutbanu.scopetracer.analyzer.ScopeLayout.Unit;
import com.ionutbanu.scopetracer.analyzer.TaskWords.State;
import com.ionutbanu.scopetracer.analyzer.TaskWords.TaskKey;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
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
 * <p>{@link ScopeLayout} says where everything goes but the numbers and the lines of the cancels.
 */
final class CauseDiagram {

  /** The most boxes a diagram has, a folded one counted once. */
  static final int MAX_BOXES = 40;

  /** The most scopes a diagram has, which bounds the depth of the recursion. */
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

  private static final int MAX_HEADER = 300; // a longer header text does not widen its scope
  private static final int HEADER = 40;
  private static final int CAUSE_LINE = 14;
  private static final int HEADER_X = 12;

  private static final int PIN = 12; // a pin's radius
  private static final int PIN_INSET = 18; // from a scope's corner to the centre of a pin
  private static final int PIN_STEP = 26; // between the centres of two pins side by side
  private static final int PIN_ROW = 28; // over the boxes of a unit with pins
  private static final int WORD_GAP = PIN + 5; // from an arrow, over its pin, to its word

  // What "join() throws" takes at an arrow
  private static final int OPENS_AFTER_THROWS = 130;
  private static final int BESIDE = 84;
  private static final int BESIDE_WITH_THROWS = 140;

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

    /** The task's {@code RETHROWN} step, or {@code null}. */
    Step rethrown;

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

    boolean throwsFrom(Container child) {
      return rethrown != null && rethrown.causeScopeId() == child.scope.scopeId();
    }

    /** What an arrow calls it. */
    String end() {
      return (folded() ? "fold:" : "task:") + scope.scopeId() + ":" + first().taskId();
    }
  }

  /** What is drawn of a scope besides its boxes. */
  private static final class Container {
    final ScopeRecord scope;
    final RunVerdict verdict;
    final List<Step> leftPins = new ArrayList<>();
    final List<Step> rightPins = new ArrayList<>();

    /** The cancelling task's box and the step, when there is a box to draw an arrow to. */
    Unit<Container, Box> canceller;

    Step cancelled;
    final List<Unit<Container, Box>> targets = new ArrayList<>();

    /** The lines of the header, uncut; the joiner and the cause can be {@code null}. */
    String name;

    String joiner;
    String cause;

    Container(ScopeRecord scope, RunVerdict verdict) {
      this.scope = scope;
      this.verdict = verdict;
    }

    int header() {
      return cause == null ? HEADER : HEADER + CAUSE_LINE;
    }

    int headerX() {
      return leftPins.isEmpty() ? HEADER_X : PIN_INSET + PIN + 6;
    }

    /** What the header does not have of the width. */
    int besideHeader() {
      return headerX() + (rightPins.isEmpty() ? ScopeLayout.PAD : 10 + PIN_STEP * rightPins.size());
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

  private final Map<Long, Node<Container, Box>> nodes = new HashMap<>();
  private final List<Pin> pins = new ArrayList<>();
  private int boxWidth = BOX_WIDTH;
  private ScopeLayout layout;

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
    layout = new ScopeLayout(boxWidth, BOX_HEIGHT, WORD_GAP, OPENS_AFTER_THROWS);
    layout.place(root);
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
    var container = new Container(scope, RunVerdict.of(run, scope));
    var node = new Node<Container, Box>(container, run.depth(scope) % 2 == 0);
    nodes.put(scope.scopeId(), node);
    var byTask = new HashMap<Long, Unit<Container, Box>>();
    var cancelled = taskWords.cancelled(scope);
    for (var box : boxes) {
      var unit = new Unit<Container, Box>(box);
      node.units.add(unit);
      byTask.put(box.first().taskId(), unit);
      box.rethrown = taskWords.rethrown(scope, box.first());
      if (taskWords.cancelledBy(scope, box.first()) != -1) container.targets.add(unit);
      // even, so that the middle is a whole pixel
      int half = (int) Math.ceil(width(box.state.text(), SMALL_FONT) / 2) + TEXT_MARGIN;
      boxWidth = Math.max(boxWidth, 2 * half);
    }
    if (!container.targets.isEmpty()) {
      container.cancelled = cancelled;
      container.canceller = byTask.get(cancelled.causeTaskId());
    }

    for (var s : steps) {
      if (s.scopeId() != scope.scopeId()) continue;
      switch (s.kind()) {
        case OPENED -> container.leftPins.add(s);
        case OPENED_NESTED -> {
          if (run.parentTask(scope).isEmpty()) container.leftPins.add(s);
        }
        case CANCELLED -> {
          if (container.canceller == null) container.rightPins.add(s);
        }
        case CLOSED -> container.rightPins.add(s);
        case FAILED, IGNORED_CANCEL, SET_TIME -> byTask.get(s.taskId()).box.pins.add(s);
        case RETHROWN -> {} // with its arrow
      }
    }
    readHeader(container);
    askForRoom(node);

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
                  var alone = new Unit<Container, Box>(null);
                  units.add(alone);
                  return alone;
                });
    opener.children.add(node);
  }

  private void readHeader(Container container) {
    var scope = container.scope;
    container.name = clean(words.scopeName(scope));
    if (scope.joiner() != null && !scope.joiner().isBlank()) {
      container.joiner = clean(RunWords.joinerName(scope.joiner()));
    }
    container.cause = TaskWords.ownersCancel(scope);
  }

  /** The room {@code node} needs for its header, its pins and the line of its cancels. */
  private static void askForRoom(Node<Container, Box> node) {
    var container = node.scope;
    double wanted =
        Math.max(width(container.name, LABEL_FONT), width(about(container), SMALL_FONT));
    if (container.cause != null) wanted = Math.max(wanted, width(container.cause, SMALL_FONT));
    node.minWidth =
        Math.max(
            ScopeLayout.MIN_SCOPE_WIDTH,
            container.besideHeader() + (int) Math.ceil(Math.min(wanted, MAX_HEADER)));

    boolean cancels = container.canceller != null;
    node.header = container.header() + (node.row && cancels ? TRUNK_ABOVE + TRUNK_TO_BOX : 8);
    node.left = !node.row && cancels ? TRUNK_LEFT : 0;
    boolean rethrows = node.units.stream().anyMatch(u -> u.box.rethrown != null);
    node.beside = rethrows ? BESIDE_WITH_THROWS : BESIDE;
    for (var unit : node.units) unit.above = unit.box.pins.isEmpty() ? 0 : PIN_ROW;
  }

  /** The second line of the header, uncut. */
  private static String about(Container container) {
    String verdict = RunWords.verdict(container.verdict);
    return container.joiner == null ? verdict : container.joiner + " · " + verdict;
  }

  // ── markup ─────────────────────────────────────────────────────────────────

  private void write(Node<Container, Box> root) {
    int width = root.width + 2 * ScopeLayout.MARGIN;
    int height = root.height + 2 * ScopeLayout.MARGIN;
    sb.append("<div class=\"cause\" tabindex=\"0\">\n<svg width=\"")
        .append(width)
        .append("\" height=\"")
        .append(height)
        .append("\" viewBox=\"0 0 ")
        .append(width)
        .append(' ')
        .append(height)
        .append("\" role=\"group\" aria-label=\"Cause diagram of ")
        .append(escape(words.scopeName(root.scope.scope)))
        .append("\">\n");
    writeScope(root);
    for (var scope : run.scopes()) writeArrows(nodes.get(scope.scopeId()));
    pins.sort(Comparator.comparingInt(p -> p.step().number()));
    pins.forEach(this::writePin);
    sb.append("</svg>\n</div>\n");
  }

  /** The container with its header, its boxes and the scopes inside it. */
  private void writeScope(Node<Container, Box> node) {
    var container = node.scope;
    String name = escape(words.scopeName(container.scope));
    String verdict = RunWords.verdict(container.verdict);
    sb.append("<g class=\"scope\" data-for-scope=\"")
        .append(container.scope.scopeId())
        .append("\" role=\"group\" aria-label=\"")
        .append(name)
        .append(", ")
        .append(verdict)
        .append("\">");
    int room = node.width - container.besideHeader();
    String shownName = cut(container.name, characters(room, LABEL_FONT));
    String about =
        container.joiner == null
            ? verdict
            : cut(container.joiner, characters(room, SMALL_FONT) - verdict.length() - 3)
                + " · "
                + verdict;
    if (!shownName.equals(container.name) || !about.equals(about(container))) {
      sb.append("<title>").append(name);
      if (container.scope.joiner() != null) {
        sb.append(" · ").append(escape(container.scope.joiner()));
      }
      sb.append("</title>");
    }
    writeRect(sb, outline(container.verdict), node.x, node.y, node.width, node.height);
    int x = node.x + container.headerX();
    SvgText.write(sb, "name", x, node.y + 19, shownName);
    SvgText.write(sb, "about", x, node.y + 34, about);
    if (container.cause != null) {
      SvgText.write(sb, "about", x, node.y + 34 + CAUSE_LINE, container.cause);
    }
    sb.append('\n');
    for (int i = 0; i < container.leftPins.size(); i++) {
      pin(container.leftPins.get(i), node.x + PIN_INSET + i * PIN_STEP, node.y + PIN_INSET);
    }
    // the last step, the close, is in the corner
    int right = node.x + node.width - PIN_INSET;
    for (int i = container.rightPins.size() - 1; i >= 0; i--, right -= PIN_STEP) {
      pin(container.rightPins.get(i), right, node.y + PIN_INSET);
    }
    for (var unit : node.units) {
      if (unit.box != null) writeBox(unit);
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

  private void writeBox(Unit<Container, Box> unit) {
    var box = unit.box;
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
    writeRect(sb, box.state.css(), unit.x, unit.y, boxWidth, BOX_HEIGHT);
    int middle = unit.x + boxWidth / 2;
    SvgText.write(sb, "label", middle, unit.y + 21, label(box));
    int stateY = unit.y + 39;
    SvgText.write(sb, "state " + box.state.css(), middle, stateY, box.state.text());
    if (!TaskWords.NEVER_STARTED.equals(box.state.text())) {
      SvgText.write(sb, "not-ended", middle, stateY, "not ended yet");
    }
    sb.append("</g>\n");
    for (int i = 0; i < box.pins.size(); i++) {
      pin(box.pins.get(i), unit.x + PIN + i * PIN_STEP, unit.y - PIN - 2);
    }
  }

  /**
   * The first step by which every task of the box has ended, 0 for never started, -1 for none. A
   * task has ended by a step when no later step is from before its completion: step times need not
   * rise with the numbers ({@link RunStory}). A cancelled task has not ended before the step of the
   * cancel.
   */
  private int endStep(Box box) {
    int last = 0;
    for (var task : box.tasks) {
      if (box.scope.neverStarted(task)) continue;
      var end = task.completionTime();
      if (end == null) return -1;
      int step = 1;
      for (var s : steps) {
        if (s.at().isBefore(end)) step = Math.min(s.number() + 1, steps.size());
      }
      if (task.outcome() instanceof TaskOutcome.Cancelled) {
        step = Math.max(step, cancelStep(box.scope));
      }
      last = Math.max(last, step);
    }
    return last;
  }

  /** The number of the step that cancelled {@code scope}, or 0. */
  private int cancelStep(ScopeRecord scope) {
    return steps.stream()
        .filter(s -> s.kind() == RunStory.StepKind.CANCELLED && s.scopeId() == scope.scopeId())
        .findFirst()
        .map(Step::number)
        .orElse(0);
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

  private void writeArrows(Node<Container, Box> node) {
    for (var unit : node.units) {
      if (unit.box == null) continue;
      for (var child : unit.children) writeArrows(node, unit, child);
    }
    if (node.scope.canceller == null) return;
    if (node.row) cancelsAbove(node);
    else cancelsLeft(node);
  }

  /** Between a box and a scope its task opened. */
  private void writeArrows(
      Node<Container, Box> node, Unit<Container, Box> unit, Node<Container, Box> child) {
    var box = unit.box;
    boolean thrown = box.throwsFrom(child.scope);
    var opens = layout.opens(node, unit, child, thrown);
    arrow("opens", box.end(), child.scope.end(), null, opens.path(), word("opens", opens));
    steps.stream()
        .filter(s -> s.kind() == StepKind.OPENED_NESTED)
        .filter(s -> s.scopeId() == child.scope.scope.scopeId())
        .forEach(s -> pin(s, opens.x(), opens.y()));
    if (!thrown) return;
    var back = layout.throwsBack(node, unit, child);
    var throwsWord = word("join() throws", back);
    arrow("throws", child.scope.end(), box.end(), box.rethrown, back.path(), throwsWord);
    pin(box.rethrown, back.x(), back.y());
  }

  private static Word word(String text, Arrow at) {
    return new Word(text, at.wordX(), at.wordY(), "word");
  }

  /** In a row: up from the cancelling box, along a line over all boxes, down to each target. */
  private void cancelsAbove(Node<Container, Box> node) {
    var container = node.scope;
    int line = node.y + container.header() + TRUNK_ABOVE;
    int from = container.canceller.x + boxWidth / 2;
    int side = container.targets.stream().anyMatch(t -> t.x > container.canceller.x) ? 1 : -1;
    int x = from + side * 30;
    var word = new Word("cancels", x + side * (PIN + 5), line - 4, side > 0 ? "word" : "word end");
    String start = move(from, container.canceller.y) + "V" + line;
    for (var target : container.targets) {
      cancel(container, target, start + "H" + (target.x + boxWidth / 2) + "V" + target.y, word);
      word = null; // once per scope
    }
    pin(container.cancelled, x, line);
  }

  /** In a column: the same to the left of all boxes. */
  private void cancelsLeft(Node<Container, Box> node) {
    var container = node.scope;
    int line = container.canceller.x - TRUNK_TO_COLUMN;
    int from = container.canceller.y + BOX_HEIGHT / 2;
    int side = container.targets.stream().anyMatch(t -> t.y > container.canceller.y) ? 1 : -1;
    var word = new Word("cancels", line - 5, from + 4, "word end");
    String start = move(container.canceller.x, from) + "H" + line;
    for (var target : container.targets) {
      cancel(container, target, start + "V" + (target.y + BOX_HEIGHT / 2) + "H" + target.x, word);
      word = null;
    }
    pin(container.cancelled, line, from + side * 36);
  }

  private void cancel(Container container, Unit<Container, Box> target, String path, Word word) {
    arrow(
        "cancels",
        container.canceller.box.end(),
        target.box.end(),
        container.cancelled,
        path,
        word);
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
}
