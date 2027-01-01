package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.ionutbanu.scopetracer.analyzer.RunStory.Step;
import com.ionutbanu.scopetracer.analyzer.RunStory.StepKind;
import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.CancelCause;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A run on one clock (#411). The output is parsed as XML, and {@link Drawing#check} holds every
 * drawing a test makes to the rules that are the same for all: which rows there are and in what
 * order, where each bar, marker and number is, and that no text runs into anything.
 */
class RunTimelineTest {

  private static final String AWAIT_ALL = "Joiner.awaitAllSuccessfulOrThrow";
  private static final String ANY = "Joiner.anySuccessfulOrThrow";

  private static final String JOINER = ScopeCancelledEvent.CAUSE_JOINER;
  private static final String TIMEOUT = ScopeCancelledEvent.CAUSE_TIMEOUT;
  private static final String INTERRUPTED = ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED;
  private static final String CLOSE = ScopeCancelledEvent.CAUSE_CLOSE;

  private static final String GREEN = "fill:#4caf50";
  private static final String RED = "fill:#e53935";
  private static final String ORANGE = "fill:#fb8c00";
  private static final String GREY = "fill:#9e9e9e";
  private static final String BLUE = "fill:#1565c0";
  private static final String OUTLINE = ";stroke:#d97706;stroke-width:2";

  /** The narrowest bar of a task and of a scope. */
  private static final double STUB = 4;

  private static final double MIN_SCOPE = 2;

  private static final double EPS = 0.06;

  private static final DrawingCss CSS = new DrawingCss(RunTimeline.STYLESHEET);

  // ── builders ───────────────────────────────────────────────────────────────

  /** A task forked at 1 ms on thread {@code 100 + id}; {@code endMs} null: no completion. */
  private static TaskRecord task(
      long id, String name, CallSite site, Integer endMs, TaskOutcome outcome) {
    return RepeatedScopeStatsTest.task(id, name, site, 1, endMs, outcome);
  }

  private static TaskRecord ok(long id, int endMs) {
    return task(id, "t" + id, null, endMs, new TaskOutcome.Success());
  }

  private static TaskRecord failed(long id, int endMs) {
    return task(id, "t" + id, null, endMs, RepeatedScopeStatsTest.failure());
  }

  private static TaskRecord cancelledTask(long id, int endMs) {
    return task(id, "t" + id, null, endMs, new TaskOutcome.Cancelled());
  }

  private static TaskRecord running(long id) {
    return task(id, "t" + id, null, null, null);
  }

  /** Never started: forked at 10 ms, for a scope cancelled before that. */
  private static TaskRecord lateFork(long id) {
    return RepeatedScopeStatsTest.task(id, "t" + id, null, 10, null, null);
  }

  private static TaskRecord named(TaskRecord t, String name) {
    return new TaskRecord(
        t.taskId(),
        name,
        t.threadName(),
        t.threadId(),
        t.forkTime(),
        t.completionTime(),
        t.outcome(),
        t.callSite());
  }

  /** {@code t} forked at {@code forkMs}. */
  private static TaskRecord forked(int forkMs, TaskRecord t) {
    return new TaskRecord(
        t.taskId(),
        t.taskName(),
        t.threadName(),
        t.threadId(),
        T0.plusMillis(forkMs),
        t.completionTime(),
        t.outcome(),
        t.callSite());
  }

  /** A scope named {@code s<id>}, opened at 0 ms and closed at 1000 ms, with no joiner. */
  private static final class Scope {
    final long id;
    String name;
    String joiner;
    Duration timeout;
    Integer closeMs = 1000;
    Integer cancelMs;
    Long cancelThread;
    String cause;
    int openMs;
    ScopeRecord.ParentRef parent;

    Scope(long id) {
      this.id = id;
      this.name = "s" + id;
    }

    Scope name(String name) {
      this.name = name;
      return this;
    }

    Scope joiner(String joiner) {
      this.joiner = joiner;
      return this;
    }

    Scope timeout(int ms) {
      this.timeout = Duration.ofMillis(ms);
      return this;
    }

    Scope open(int openMs) {
      this.openMs = openMs;
      return this;
    }

    Scope close(Integer closeMs) {
      this.closeMs = closeMs;
      return this;
    }

    Scope cancel(int cancelMs, String cause) {
      this.cancelMs = cancelMs;
      this.cause = cause;
      return this;
    }

    /** The thread of task {@code taskId} asked for the cancel. */
    Scope by(long taskId) {
      this.cancelThread = 100 + taskId;
      return this;
    }

    Scope byOwner() {
      this.cancelThread = 1L;
      return this;
    }

    Scope under(long parentId, long taskId) {
      this.parent = new ScopeRecord.ParentRef(parentId, "s", taskId);
      return this;
    }

    ScopeRecord of(TaskRecord... tasks) {
      return new ScopeRecord(
          id,
          name,
          "main",
          1L,
          T0.plusMillis(openMs),
          closeMs == null ? null : T0.plusMillis(closeMs),
          List.of(tasks),
          parent,
          cancelMs == null ? null : T0.plusMillis(cancelMs),
          cancelThread,
          joiner,
          cause,
          timeout);
    }
  }

  private static Scope s(long id) {
    return new Scope(id);
  }

  private static TaskRecord[] tasks(Stream<TaskRecord> tasks) {
    return tasks.toArray(TaskRecord[]::new);
  }

  // ── reading a drawing ──────────────────────────────────────────────────────

  private record Rect(double x, double y, double w, double h) {
    double right() {
      return x + w;
    }

    double bottom() {
      return y + h;
    }

    boolean holds(Rect o) {
      return o.x >= x - EPS
          && o.y >= y - EPS
          && o.right() <= right() + EPS
          && o.bottom() <= bottom() + EPS;
    }

    /** Whether the insides meet; touching edges do not count. */
    boolean meets(Rect o) {
      return x < o.right() - EPS
          && o.x < right() - EPS
          && y < o.bottom() - EPS
          && o.y < bottom() - EPS;
    }
  }

  /**
   * An XML element. The analyzer's module does not read {@code java.xml}, so {@link #parse} calls
   * the JDK's {@code DocumentBuilder} by reflection, which needs no {@code requires}, and copies
   * what it read into these.
   */
  private static final class Element {
    final String tag;
    final Element parent;
    final Map<String, String> attributes = new LinkedHashMap<>();
    final List<Element> children = new ArrayList<>();
    final StringBuilder text = new StringBuilder();

    Element(Object dom, Element parent) throws ReflectiveOperationException {
      this.parent = parent;
      tag = (String) node(dom, "getNodeName");
      var named = node(dom, "getAttributes");
      for (int i = 0; i < length("NamedNodeMap", named); i++) {
        var attribute = item("NamedNodeMap", named, i);
        attributes.put(
            (String) node(attribute, "getNodeName"), (String) node(attribute, "getNodeValue"));
      }
      var nodes = node(dom, "getChildNodes");
      for (int i = 0; i < length("NodeList", nodes); i++) {
        var child = item("NodeList", nodes, i);
        if (Class.forName("org.w3c.dom.Element").isInstance(child)) {
          children.add(new Element(child, this));
        }
      }
      text.append((String) node(dom, "getTextContent"));
    }

    private static Object node(Object dom, String method) throws ReflectiveOperationException {
      return Class.forName("org.w3c.dom.Node").getMethod(method).invoke(dom);
    }

    private static int length(String type, Object list) throws ReflectiveOperationException {
      return (int) Class.forName("org.w3c.dom." + type).getMethod("getLength").invoke(list);
    }

    private static Object item(String type, Object list, int i)
        throws ReflectiveOperationException {
      return Class.forName("org.w3c.dom." + type).getMethod("item", int.class).invoke(list, i);
    }

    boolean hasAttribute(String name) {
      return attributes.containsKey(name);
    }

    /** The empty string for one it does not have. */
    String getAttribute(String name) {
      return attributes.getOrDefault(name, "");
    }

    String getTagName() {
      return tag;
    }

    String getTextContent() {
      return text.toString();
    }
  }

  /** The elements under {@code root}, in document order. */
  private static List<Element> elements(Element root, Predicate<Element> wanted) {
    var found = new ArrayList<Element>();
    for (var child : root.children) {
      if (wanted.test(child)) found.add(child);
      found.addAll(elements(child, wanted));
    }
    return found;
  }

  private static List<Element> ofClass(Element root, String cls) {
    return elements(root, e -> List.of(e.getAttribute("class").split(" ")).contains(cls));
  }

  private static Element child(Element parent, String tag) {
    return parent.children.stream().filter(e -> e.tag.equals(tag)).findFirst().orElse(null);
  }

  private static double number(Element e, String attribute) {
    return Double.parseDouble(e.getAttribute(attribute));
  }

  /**
   * The characters {@code text} takes: two for a wide one. Good for the texts of these tests only,
   * where all from U+1100 on is wide but for the signs named here.
   */
  private static int cells(String text) {
    return text.codePoints().map(c -> c >= 0x1100 && "…←\u200D\uFFFD".indexOf(c) < 0 ? 2 : 1).sum();
  }

  /** The element after those it is in, as {@link DrawingCss} takes them. */
  private static List<String> path(Element e) {
    var path = new ArrayList<String>();
    for (var at = e; at != null; at = at.parent) {
      var css = at.getAttribute("class");
      path.add(0, at.tag + (css.isEmpty() ? "" : "." + css.replace(' ', '.')));
    }
    return path;
  }

  /** Where a text is estimated to be: 0.6 of the font size for each of its {@link #cells}. */
  private static Rect textRect(Element text) {
    double size = CSS.pixels("font-size", path(text));
    String content = text.getTextContent();
    double w = 0.6 * size * cells(content);
    double x =
        switch (CSS.value("text-anchor", "start", path(text))) {
          case "middle" -> number(text, "x") - w / 2;
          case "end" -> number(text, "x") - w;
          case "start" -> number(text, "x");
          case String other -> throw new AssertionError(other);
        };
    return new Rect(x, number(text, "y") - 0.75 * size, w, size);
  }

  private static Rect rect(Element r) {
    return new Rect(number(r, "x"), number(r, "y"), number(r, "width"), number(r, "height"));
  }

  /** A row: the scope's own when {@code task} is null. */
  private record Row(ScopeRecord scope, TaskRecord task, Element element) {
    Rect bar() {
      return rect(barElement());
    }

    Element barElement() {
      var bars = ofClass(element, "bar");
      assertThat(bars).hasSize(1);
      return bars.get(0);
    }

    String style() {
      return barElement().getAttribute("style");
    }

    String barTitle() {
      return child(barElement(), "title").getTextContent();
    }

    Element text(String cls) {
      var texts = ofClass(element, cls);
      assertThat(texts).as(cls).hasSize(1);
      assertThat(texts.get(0).tag).isEqualTo("text");
      return texts.get(0);
    }

    String label() {
      return text("label").getTextContent();
    }

    String note() {
      return text("note").getTextContent();
    }

    /** The hatched part, or null. */
    Rect hatch() {
      var found = ofClass(element, "hatch");
      assertThat(found).hasSizeLessThan(2);
      return found.isEmpty() ? null : rect(found.get(0));
    }

    List<Element> markers(String cls) {
      return ofClass(element, cls);
    }

    String title() {
      var title = child(element, "title");
      return title == null ? null : title.getTextContent();
    }
  }

  private record Pin(int step, Rect box, Element element) {
    double x() {
      return box.x + box.w / 2;
    }
  }

  private record Tick(double x, long ns, Element text) {}

  /** What a run's clock is, with what it was drawn from. */
  private record Drawing(
      Run run, List<Step> steps, SlowCancel.Context context, String html, Element details) {

    Element svg() {
      return child(child(details, "div"), "svg");
    }

    /** In the order drawn. */
    List<Row> rows() {
      var rows = new ArrayList<Row>();
      for (var e : ofClass(details, "row")) {
        boolean task = ofClass(e.parent, "task").contains(e);
        long id = Long.parseLong(e.getAttribute(task ? "data-scope-id" : "data-for-scope"));
        var scope = run.scopes().stream().filter(s -> s.scopeId() == id).findFirst().orElseThrow();
        rows.add(
            new Row(
                scope,
                task ? find(scope, Long.parseLong(e.getAttribute("data-task-id"))) : null,
                e));
      }
      return rows;
    }

    private static TaskRecord find(ScopeRecord scope, long id) {
      return scope.tasks().stream().filter(t -> t.taskId() == id).findFirst().orElseThrow();
    }

    /** {@code 1} for a scope's row and {@code 1:2} for a task's. */
    List<String> order() {
      return rows().stream()
          .map(r -> r.scope.scopeId() + (r.task == null ? "" : ":" + r.task.taskId()))
          .toList();
    }

    Row row(long scopeId) {
      var found =
          rows().stream().filter(r -> r.task == null && r.scope.scopeId() == scopeId).toList();
      assertThat(found).as("row of scope %d", scopeId).hasSize(1);
      return found.get(0);
    }

    Row row(long scopeId, long taskId) {
      var found =
          rows().stream()
              .filter(r -> r.task != null && r.scope.scopeId() == scopeId)
              .filter(r -> r.task.taskId() == taskId)
              .toList();
      assertThat(found).as("row of task %d:%d", scopeId, taskId).hasSize(1);
      return found.get(0);
    }

    List<Pin> pins() {
      return ofClass(details, "pin").stream()
          .map(
              e ->
                  new Pin(Integer.parseInt(e.getAttribute("data-step")), rect(child(e, "rect")), e))
          .toList();
    }

    Pin pin(StepKind kind, long scopeId) {
      var step =
          steps.stream()
              .filter(s -> s.kind() == kind && s.scopeId() == scopeId)
              .findFirst()
              .orElseThrow();
      return pins().stream().filter(p -> p.step == step.number()).findFirst().orElseThrow();
    }

    List<Tick> ticks() {
      return ofClass(details, "tick-label").stream()
          .map(e -> new Tick(number(e, "x"), nanos(e.getTextContent()), e))
          .toList();
    }

    List<String> tickLabels() {
      return ticks().stream().map(t -> t.text.getTextContent()).toList();
    }

    private static long nanos(String label) {
      if (label.equals("0")) return 0;
      var m = Pattern.compile("([+-])([\\d.]+)(ns|µs|ms|s)").matcher(label);
      assertThat(m.matches()).as(label).isTrue();
      double unit =
          switch (m.group(3)) {
            case "ns" -> 1;
            case "µs" -> 1e3;
            case "ms" -> 1e6;
            default -> 1e9;
          };
      return Math.round(Double.parseDouble(m.group(1) + m.group(2)) * unit);
    }

    /** Where {@code t} is, by the axis's own labels. */
    double x(Instant t) {
      var ticks = ticks();
      var zero = ticks.stream().filter(k -> k.ns == 0).findFirst().orElseThrow();
      var far =
          ticks.stream().max((a, b) -> Long.compare(Math.abs(a.ns), Math.abs(b.ns))).orElseThrow();
      assertThat(far.ns).isNotZero();
      return zero.x
          + (double) Duration.between(run.root().openTime(), t).toNanos()
              * (far.x - zero.x)
              / far.ns;
    }

    /** The time a task's bar ends at, or null for a stub. */
    Instant end(ScopeRecord scope, TaskRecord task) {
      if (task.completionTime() != null) {
        return task.completionTime().isBefore(task.forkTime()) ? null : task.completionTime();
      }
      return stillRunning(scope, task) ? context.recordingEnd() : null;
    }

    boolean stillRunning(ScopeRecord scope, TaskRecord task) {
      var note = SlowCancel.note(scope, task, context);
      return note != null && note.stillRunning();
    }

    private List<Instant> range() {
      var times = new ArrayList<Instant>();
      for (var s : run.scopes()) {
        times.add(s.openTime());
        times.add(s.closeTime());
        times.add(s.cancelTime());
        for (var t : s.tasks()) {
          times.add(t.forkTime());
          times.add(end(s, t));
          times.add(t.completionTime());
        }
      }
      times.removeIf(t -> t == null);
      times.sort(null);
      return List.of(times.get(0), times.get(times.size() - 1));
    }

    double axisLeft() {
      return x(range().get(0));
    }

    double axisRight() {
      var range = range();
      return range.get(0).equals(range.get(1)) ? x(range.get(1).plusNanos(1)) : x(range.get(1));
    }

    /** Every rule that holds for any drawing. */
    Drawing check() {
      checkMarkup();
      checkOrder();
      for (var row : rows()) {
        if (row.task == null) checkScope(row);
        else checkTask(row);
        checkMarkers(row);
      }
      checkTicks();
      checkPins();
      checkTexts();
      return this;
    }

    private void checkMarkup() {
      assertThat(html).doesNotContain("NaN", "Infinity", "null", " id=\"", "fill=", "stroke=");
      assertThat(html).doesNotContain("data-end-step", "<a", "<button");
      assertThat(html).doesNotContain(" font-size=", " text-anchor=", " rx=");
      for (var e : elements(details, e -> true)) {
        for (var name : List.of("x", "x1", "x2", "width")) {
          if (!e.hasAttribute(name)) continue;
          assertThat(e.getAttribute(name)).as(name).matches("\\d+(\\.\\d\\d)?");
          assertThat(e.getAttribute(name)).as(name).doesNotEndWith(".00");
        }
      }
      assertThat(details.tag).isEqualTo("details");
      assertThat(details.getAttribute("class")).isEqualTo("clock");
      assertThat(details.children.stream().map(e -> e.tag)).containsExactly("summary", "div");
      var div = child(details, "div");
      assertThat(div.getAttribute("class")).isEqualTo("clock-scroll");
      assertThat(div.getAttribute("tabindex")).isEqualTo("0");
      assertThat(elements(details, e -> e.tag.equals("svg"))).containsExactly(svg());
      assertThat(svg().getAttribute("viewBox"))
          .isEqualTo("0 0 " + svg().getAttribute("width") + " " + svg().getAttribute("height"));
      assertThat(svg().getAttribute("role")).isEqualTo("group");
      assertThat(svg().getAttribute("aria-label"))
          .contains(attribute(words().scopeName(run.root())));

      var styled = elements(details, e -> e.hasAttribute("style"));
      assertThat(styled).allMatch(e -> e.getAttribute("class").equals("bar"));
      assertThat(styled.stream().map(e -> e.getAttribute("style").replace(OUTLINE, "")))
          .isSubsetOf(GREEN, RED, ORANGE, GREY, BLUE);
      assertThat(elements(details, e -> e.hasAttribute("data-step")))
          .containsExactlyElementsOf(ofClass(details, "pin"));
      assertThat(
              elements(
                  details, e -> e.hasAttribute("data-scope-id") || e.hasAttribute("data-task-id")))
          .allMatch(e -> e.getAttribute("class").equals("row task"));
    }

    RunWords words() {
      return new RunWords(run, steps, context);
    }

    private void checkOrder() {
      var wanted = new ArrayList<String>();
      block(run.root(), wanted);
      assertThat(order()).isEqualTo(wanted);
      double last = 0;
      for (var row : rows()) {
        assertThat(row.bar().y).isGreaterThan(last);
        last = row.bar().bottom();
      }
    }

    private void block(ScopeRecord scope, List<String> out) {
      out.add("" + scope.scopeId());
      for (var t : scope.tasks()) {
        out.add(scope.scopeId() + ":" + t.taskId());
        for (var child : run.children(scope, t)) block(child, out);
      }
      for (var other : run.scopes()) {
        if (run.parentScope(other).orElse(null) == scope && run.parentTask(other).isEmpty()) {
          block(other, out);
        }
      }
    }

    private void checkScope(Row row) {
      var scope = row.scope;
      double from = x(scope.openTime());
      double to = scope.closeTime() == null ? axisRight() : x(scope.closeTime());
      assertThat(row.bar().x).isCloseTo(from, within(EPS));
      assertThat(row.bar().w).isCloseTo(Math.max(to - from, MIN_SCOPE), within(EPS));
      assertThat(row.style()).isEqualTo(scope.closeTime() == null ? GREY : BLUE);
      assertThat(row.hatch()).isNull();
      assertThat(row.barTitle()).isEqualTo(unescaped(HtmlRenderer.scopeBarTitle(scope)));
      assertThat(row.element.tag).isEqualTo("g");
      assertThat(row.element.getAttribute("aria-label"))
          .isEqualTo(
              attribute(words().scopeName(scope))
                  + ", "
                  + RunWords.verdict(RunVerdict.of(run, scope)));
      String shown = row.label();
      String full = SvgText.clean(words().scopeName(scope));
      if (shown.equals(full)) return;
      assertThat(shown).endsWith("…");
      assertThat(full).startsWith(shown.substring(0, shown.length() - 1));
      assertThat(row.title()).isEqualTo(full);
    }

    private void checkTask(Row row) {
      var scope = row.scope;
      var task = row.task;
      var end = end(scope, task);
      double from = x(task.forkTime());
      double width = end == null ? STUB : Math.max(x(end) - from, STUB);
      assertThat(row.bar().x).isCloseTo(from, within(EPS));
      assertThat(row.bar().w).isCloseTo(width, within(EPS)).isGreaterThanOrEqualTo(STUB);
      long critical = HtmlRenderer.criticalTaskId(scope);
      assertThat(row.style())
          .isEqualTo(
              "fill:"
                  + HtmlRenderer.outcomeColor(task.outcome())
                  + (task.taskId() == critical ? OUTLINE : ""));
      var cancel = scope.cancelTime();
      if (cancel != null && end != null && end.isAfter(cancel) && end.isAfter(task.forkTime())) {
        assertThat(row.hatch()).isNotNull();
        assertThat(row.hatch().x).isCloseTo(Math.max(from, x(cancel)), within(EPS));
        assertThat(row.hatch().right()).isCloseTo(row.bar().right(), within(EPS));
        assertThat(row.hatch().y).isEqualTo(row.bar().y);
        assertThat(row.hatch().h).isEqualTo(row.bar().h);
      } else {
        assertThat(row.hatch()).isNull();
      }
      assertThat(row.barTitle())
          .isEqualTo(
              unescaped(
                  HtmlRenderer.taskBarTitle(scope, task, critical, cancelling(scope), context)));
      assertThat(row.element.tag).isEqualTo("g");
      assertThat(row.element.getAttribute("role")).isEqualTo("button");
      assertThat(row.element.getAttribute("tabindex")).isEqualTo("0");
      boolean named = task.taskName() != null && !task.taskName().isBlank();
      String number = "#" + task.taskId();
      String state = row.note().substring(row.note().lastIndexOf(" · ") + 1).replace("· ", "");
      assertThat(row.title())
          .isEqualTo(number + (named ? " " + SvgText.clean(task.taskName()) : "") + ": " + state);
      if (named) assertThat(row.label()).startsWith(number + " ");
      else assertThat(row.label()).isEqualTo("task " + number);
    }

    private long cancelling(ScopeRecord scope) {
      return steps.stream()
          .filter(s -> s.kind() == StepKind.CANCELLED && s.scopeId() == scope.scopeId())
          .mapToLong(Step::causeTaskId)
          .findFirst()
          .orElse(-1);
    }

    private void checkMarkers(Row row) {
      var scope = row.scope;
      var wanted = new HashMap<String, Instant>();
      if (scope.cancelTime() != null) wanted.put("cancel-marker", scope.cancelTime());
      if (HtmlRenderer.drawsDeadline(scope, HtmlRenderer.scopeTimelineNs(scope))) {
        wanted.put("deadline-marker", scope.openTime().plus(scope.timeout()));
      }
      for (var cls : List.of("cancel-marker", "deadline-marker")) {
        var found = row.markers(cls);
        assertThat(found).as(cls).hasSize(wanted.containsKey(cls) ? 1 : 0);
        if (found.isEmpty()) continue;
        var line = found.get(0);
        assertThat(number(line, "x1")).isCloseTo(x(wanted.get(cls)), within(EPS));
        assertThat(line.getAttribute("x2")).isEqualTo(line.getAttribute("x1"));
        assertThat(number(line, "y1")).isLessThan(row.bar().y);
        assertThat(number(line, "y2")).isGreaterThan(row.bar().bottom());
        assertThat(child(line, "title").getTextContent())
            .isEqualTo(
                unescaped(
                    cls.startsWith("cancel")
                        ? HtmlRenderer.cancelMarkerTitle(scope)
                        : HtmlRenderer.deadlineMarkerTitle(scope)));
        for (var other : rows()) {
          if (other.scope == scope && other.task == row.task) continue;
          assertThat(
                  other.bar().y >= number(line, "y2") || other.bar().bottom() <= number(line, "y1"))
              .as("a marker in the row of another")
              .isTrue();
        }
      }
    }

    private void checkTicks() {
      var ticks = ticks();
      assertThat(ticks).hasSizeBetween(2, 9);
      assertThat(tickLabels()).contains("0").doesNotHaveDuplicates();
      long interval = ticks.get(1).ns - ticks.get(0).ns;
      double nice =
          ReportFormat.niceTickIntervalNs(
              Math.max(Duration.between(range().get(0), range().get(1)).toNanos(), 1), 8);
      assertThat(interval / nice).isEqualTo(Math.rint(interval / nice)).isPositive();
      for (var tick : ticks) {
        assertThat(tick.ns % interval).isZero();
        assertThat(tick.x).isBetween(axisLeft() - EPS, axisRight() + EPS);
        assertThat(hidden(tick.text)).isTrue();
        assertThat(tick.x).isCloseTo(x(run.root().openTime().plusNanos(tick.ns)), within(EPS));
      }
      // none is left out at either end
      double spacing = ticks.get(1).x - ticks.get(0).x;
      assertThat(ticks.get(0).x - spacing).isLessThan(axisLeft() + EPS);
      assertThat(ticks.get(ticks.size() - 1).x + spacing).isGreaterThan(axisRight() - EPS);
    }

    private static boolean hidden(Element e) {
      for (var p = e; p != null; p = p.parent) {
        if (p.getAttribute("aria-hidden").equals("true")) return true;
      }
      return false;
    }

    /** The row the issue's table gives. */
    private Row rowOf(Step s) {
      return switch (s.kind()) {
        case OPENED, CLOSED -> row(run.root().scopeId());
        case OPENED_NESTED, CANCELLED -> row(s.scopeId());
        case FAILED, RETHROWN, IGNORED_CANCEL, SET_TIME -> row(s.scopeId(), s.taskId());
      };
    }

    private void checkPins() {
      var pins = pins();
      assertThat(pins.stream().map(Pin::step))
          .containsExactlyInAnyOrderElementsOf(steps.stream().map(Step::number).toList());
      var byRow = new LinkedHashMap<String, List<Pin>>();
      for (var pin : pins) {
        var step = steps.get(pin.step - 1);
        assertThat(pin.element.tag).isEqualTo("g");
        assertThat(pin.element.getAttribute("aria-hidden")).isEqualTo("true");
        assertThat(pin.element.hasAttribute("role")).isFalse();
        assertThat(pin.element.hasAttribute("tabindex")).isFalse();
        assertThat(child(pin.element, "text").getTextContent()).isEqualTo("" + pin.step);
        assertThat(child(pin.element, "rect").getAttribute("class"))
            .isEqualTo("tone-" + RunWords.tone(step).name().toLowerCase(Locale.ROOT));
        assertThat(pin.box.holds(textRect(child(pin.element, "text")))).as("digits").isTrue();
        for (var other : pins) {
          if (pin != other) assertThat(pin.box.meets(other.box)).as("two pins").isFalse();
        }
        // just over the bar of its own row, and under the bar of the one before
        var rows = rows();
        var own = rowOf(step);
        int at =
            order()
                .indexOf(own.scope.scopeId() + (own.task == null ? "" : ":" + own.task.taskId()));
        assertThat(pin.box.bottom()).isBetween(own.bar().y - 6, own.bar().y);
        if (at > 0) assertThat(pin.box.y).isGreaterThan(rows.get(at - 1).bar().bottom());
        byRow.computeIfAbsent("" + at, k -> new ArrayList<>()).add(pin);
      }
      byRow.values().forEach(this::checkPlaces);
    }

    /** At its time, or pushed by a neighbour; as many pixels one way as the other. */
    private void checkPlaces(List<Pin> pins) {
      pins.sort((a, b) -> Integer.compare(a.step, b.step));
      double off = 0;
      for (int i = 0; i < pins.size(); i++) {
        var pin = pins.get(i);
        off += pin.x() - x(steps.get(pin.step - 1).at());
        if (i + 1 < pins.size()) {
          assertThat(pins.get(i + 1).x()).isGreaterThan(pin.x());
          if (pins.get(i + 1).box.x - pin.box.right() < 3) continue;
        }
        assertThat(off).as("pin %d", pin.step).isCloseTo(0, within(4 * EPS));
        off = 0;
      }
    }

    private void checkTexts() {
      var page = new Rect(0, 0, number(svg(), "width"), number(svg(), "height"));
      double left = axisLeft();
      double right = axisRight();
      var texts = elements(svg(), e -> e.tag.equals("text"));
      for (var text : texts)
        assertThat(page.holds(textRect(text))).as(text.getTextContent()).isTrue();
      for (var shape : elements(svg(), e -> e.tag.equals("rect"))) {
        assertThat(page.holds(rect(shape))).isTrue();
        assertThat(rect(shape).w).isNotNegative();
      }
      for (var row : rows()) {
        var label = textRect(row.text("label"));
        var note = textRect(row.text("note"));
        assertThat(label.right()).isLessThan(left);
        assertThat(note.x).isGreaterThan(right + STUB);
        for (var text : List.of(label, note)) {
          assertThat(text.y + text.h / 2).isBetween(row.bar().y, row.bar().bottom());
          assertThat(pins()).noneMatch(p -> p.box.meets(text));
          assertThat(ticks()).noneMatch(t -> textRect(t.text).meets(text));
        }
      }
      double labels =
          rows().stream().mapToDouble(r -> textRect(r.text("label")).right()).max().orElseThrow();
      double notes =
          rows().stream().mapToDouble(r -> number(r.text("note"), "x")).min().orElseThrow();
      var top = rows().get(0);
      for (var tick : ticks()) {
        var box = textRect(tick.text);
        assertThat(box.x).isGreaterThan(labels);
        assertThat(box.right()).isLessThan(notes);
        assertThat(box.bottom()).isLessThan(top.bar().y);
        assertThat(pins()).noneMatch(p -> p.box.meets(box));
        assertThat(ticks())
            .noneMatch(t -> t != tick && !t.text.equals(tick.text) && textRect(t.text).meets(box));
      }
      for (var pin : pins()) {
        assertThat(pin.box.x).isGreaterThan(labels);
        assertThat(pin.box.right()).isLessThan(notes);
      }
    }

    /** The text of the diagram's box for a task, by {@code scopeId:taskId}. */
    Map<String, String> diagramStates() {
      var sb = new StringBuilder();
      var states = new HashMap<String, String>();
      if (!CauseDiagram.render(sb, run, steps, words(), context)) return states;
      for (var box : ofClass(parse(sb.toString()), "box")) {
        if (!box.hasAttribute("data-task-id")) continue;
        states.put(
            box.getAttribute("data-scope-id") + ":" + box.getAttribute("data-task-id"),
            ofClass(box, "label").get(0).getTextContent()
                + "|"
                + ofClass(box, "state").get(0).getTextContent());
      }
      return states;
    }
  }

  /** What an XML parser reads an attribute as: line breaks and tabs are spaces. */
  private static String attribute(String text) {
    return SvgText.clean(text).replaceAll("[\\t\\n\\r]", " ");
  }

  private static String unescaped(String html) {
    return SvgText.clean(html)
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&amp;", "&");
  }

  private static SlowCancel.Context context() {
    return new SlowCancel.Context(T0.plusMillis(2000), Duration.ofMillis(100));
  }

  private static String render(Run run, List<Step> steps, SlowCancel.Context context) {
    var sb = new StringBuilder("before");
    RunTimeline.render(sb, run, steps, new RunWords(run, steps, context), context);
    assertThat(sb).startsWith("before");
    return sb.substring("before".length());
  }

  private static String render(Run run, SlowCancel.Context context) {
    return render(run, RunStory.of(run, context), context);
  }

  private static Run run(ScopeRecord... scopes) {
    var runs = Run.of(new TraceModel(Arrays.asList(scopes)));
    assertThat(runs).hasSize(1);
    return runs.get(0);
  }

  private static Element parse(String xml) {
    try {
      var factories = Class.forName("javax.xml.parsers.DocumentBuilderFactory");
      var factory = factories.getMethod("newInstance").invoke(null);
      var builder = factories.getMethod("newDocumentBuilder").invoke(factory);
      var document =
          Class.forName("javax.xml.parsers.DocumentBuilder")
              .getMethod("parse", InputStream.class)
              .invoke(builder, new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
      return new Element(
          Class.forName("org.w3c.dom.Document").getMethod("getDocumentElement").invoke(document),
          null);
    } catch (Exception e) {
      throw new AssertionError(xml, e);
    }
  }

  private static Drawing draw(Run run, SlowCancel.Context context) {
    var steps = RunStory.of(run, context);
    var html = render(run, steps, context);
    return new Drawing(run, steps, context, html, parse(html)).check();
  }

  private static Drawing draw(ScopeRecord... scopes) {
    return draw(run(scopes), context());
  }

  private static String note(ScopeRecord scope, long taskId) {
    return draw(scope).row(scope.scopeId(), taskId).note();
  }

  // ── scenarios ──────────────────────────────────────────────────────────────

  /**
   * Three levels with several tasks each. The nested failure of 3:1 fails 2:2, which fails 1:2;
   * every scope has a cancelled task, and 1:3 opens two scopes.
   */
  private static ScopeRecord[] threeLevels() {
    return new ScopeRecord[] {
      s(1).joiner(AWAIT_ALL)
          .cancel(60, JOINER)
          .by(2)
          .of(ok(1, 5), failed(2, 60), cancelledTask(3, 400), cancelledTask(4, 61)),
      s(2).joiner(AWAIT_ALL)
          .under(1, 2)
          .open(6)
          .cancel(40, JOINER)
          .by(2)
          .close(50)
          .of(cancelledTask(1, 41), failed(2, 40), cancelledTask(3, 41)),
      s(3).joiner(AWAIT_ALL)
          .under(2, 2)
          .open(8)
          .cancel(20, JOINER)
          .by(1)
          .close(30)
          .of(failed(1, 20), cancelledTask(2, 21)),
      s(4).under(1, 3).open(9).close(12).of(ok(1, 10), ok(2, 11)),
      s(5).under(1, 3).open(13).cancel(60, INTERRUPTED).close(390).of(cancelledTask(1, 380)),
      s(6).under(2, 1).open(9).close(12).of(ok(1, 10)),
      s(7).under(2, 1).open(14).close(18).of(ok(1, 15), ok(2, 16))
    };
  }

  /** One of each state, and the tasks of {@link #threeLevels}. */
  private static List<Run> scenarios() {
    return List.of(
        run(threeLevels()),
        run(
            s(1).cancel(9, JOINER)
                .by(1)
                .of(
                    failed(1, 9),
                    ok(2, 20),
                    failed(3, 20),
                    cancelledTask(4, 20),
                    ok(5, 5),
                    lateFork(6),
                    cancelledTask(7, 400),
                    cancelledTask(8, 5))),
        run(s(1).of(ok(1, 5), ok(2, 8))),
        run(s(1).joiner(ANY).of(ok(1, 5), ok(2, 8))),
        run(s(1).joiner("Joiner.allUntil").of(failed(1, 5), failed(2, 8), running(3))),
        run(s(1).close(null).cancel(500, TIMEOUT).of(running(1), ok(2, 5))),
        run(s(1).close(null).cancel(1950, TIMEOUT).of(running(1), ok(2, 5))),
        run(
            s(1).cancel(5, JOINER).by(1).of(failed(1, 5), failed(2, 20)),
            s(2).joiner(AWAIT_ALL).under(1, 2).open(2).close(15).of(failed(1, 10))));
  }

  // ── interface ──────────────────────────────────────────────────────────────

  @Test
  void theHeadingAndTheScrollingContainer() {
    var html = render(run(threeLevels()), context());

    assertThat(html)
        .startsWith(
            "<details class=\"clock\" open=\"\"><summary>The same run on a clock</summary>");
    assertThat(html).contains("<div class=\"clock-scroll\" tabindex=\"0\">");
    assertThat(RunTimeline.STYLESHEET.replaceAll("\\s+", " "))
        .contains(".clock-scroll { overflow-x: auto;")
        .doesNotContain("<");
  }

  @Test
  void moreThan200RowsStartClosed() {
    var most = tasks(LongStream.rangeClosed(1, 199).mapToObj(i -> ok(i, 5)));
    var more = tasks(LongStream.rangeClosed(1, 200).mapToObj(i -> ok(i, 5)));

    var open = parse(render(run(s(1).of(most)), context()));
    assertThat(ofClass(open, "row")).hasSize(200);
    assertThat(open.hasAttribute("open")).isTrue();
    assertThat(child(open, "summary").getTextContent()).isEqualTo("The same run on a clock");

    var closed = parse(render(run(s(1).of(more)), context()));
    assertThat(ofClass(closed, "row")).hasSize(201);
    assertThat(closed.hasAttribute("open")).isFalse();
    assertThat(child(closed, "summary").getTextContent())
        .isEqualTo("The same run on a clock (201 rows)");

    // the rows of all scopes count
    var both = parse(render(run(s(1).of(most), s(2).under(1, 1).open(2).close(4).of()), context()));
    assertThat(both.hasAttribute("open")).isFalse();
  }

  @Test
  void theOutputIsTheSameInAnyLocaleAndEveryTime() {
    var before = Locale.getDefault();
    try {
      for (var run : scenarios()) {
        Locale.setDefault(Locale.ROOT);
        var expected = render(run, context());
        assertThat(render(run, context())).isEqualTo(expected);
        Locale.setDefault(Locale.GERMANY);
        assertThat(render(run, context())).isEqualTo(expected);
        Locale.setDefault(Locale.forLanguageTag("ar-EG"));
        assertThat(render(run, context())).isEqualTo(expected);
      }
    } finally {
      Locale.setDefault(before);
    }
  }

  @Test
  void theCancellingTaskIsTheOneTheStepNames() {
    var run = run(s(1).cancel(9, JOINER).by(1).of(failed(1, 9), ok(2, 5), cancelledTask(3, 12)));
    var steps =
        RunStory.of(run, context()).stream()
            .map(
                s ->
                    s.kind() != StepKind.CANCELLED
                        ? s
                        : new Step(s.number(), s.at(), s.kind(), 1, -1, 1, 2, false))
            .toList();
    var html = render(run, steps, context());

    var row = new Drawing(run, steps, context(), html, parse(html)).check().row(1, 3);

    assertThat(row.note()).isEqualTo("11.00ms · cancelled ← #2");
    assertThat(row.barTitle()).contains("cancelled ← #2");
  }

  @Test
  void largeRunsAreDrawnInTime() {
    var chain =
        run(
            IntStream.rangeClosed(1, 10_000)
                .mapToObj(i -> (i > 1 ? s(i).under(i - 1, 1) : s(i)).of(ok(1, 900)))
                .toArray(ScopeRecord[]::new));
    // no task is recorded, so every opener is unknown
    var empty =
        run(
            IntStream.rangeClosed(1, 10_000)
                .mapToObj(i -> (i > 1 ? s(i).under(i - 1, 1) : s(i)).of())
                .toArray(ScopeRecord[]::new));
    var wide =
        run(
            s(1).cancel(5, TIMEOUT)
                .of(
                    tasks(
                        LongStream.rangeClosed(1, 10_000)
                            .mapToObj(i -> i % 2 == 0 ? cancelledTask(i, 400) : failed(i, 900)))));
    var opened = new ArrayList<ScopeRecord>();
    opened.add(s(1).of(tasks(LongStream.rangeClosed(1, 10_000).mapToObj(i -> ok(i, 900)))));
    for (int i = 1; i <= 10_000; i++) opened.add(s(i + 1).under(1, i).open(2).close(4).of());
    var parents = run(opened.toArray(ScopeRecord[]::new));
    var never =
        run(
            s(1).cancel(10, JOINER)
                .byOwner()
                .of(tasks(LongStream.rangeClosed(1, 10_000).mapToObj(i -> lateFork(i)))));

    inTime(chain, 20_000);
    inTime(empty, 10_000);
    inTime(wide, 10_001);
    inTime(parents, 20_001);
    inTime(never, 10_001);
  }

  private static void inTime(Run run, int rows) {
    var steps = RunStory.of(run, context());
    var html =
        org.junit.jupiter.api.Assertions.assertTimeout(
            Duration.ofSeconds(10), () -> render(run, steps, context()));
    assertThat(Pattern.compile("<g class=\"row ").matcher(html).results().count()).isEqualTo(rows);
    assertThat(Pattern.compile("<g class=\"pin\"").matcher(html).results().count())
        .isEqualTo(steps.size());
  }

  // ── rows and order ─────────────────────────────────────────────────────────

  @Test
  void childScopesFollowTheTaskThatOpenedThem() {
    assertThat(draw(threeLevels()).order())
        .containsExactly(
            "1", "1:1", "1:2", "2", "2:1", "6", "6:1", "7", "7:1", "7:2", "2:2", "3", "3:1", "3:2",
            "2:3", "1:3", "4", "4:1", "4:2", "5", "5:1", "1:4");
  }

  @Test
  void rowsAreInForkOrderAndScopesOfOneTaskInOpenOrder() {
    var drawing =
        draw(
            s(1).of(ok(3, 900), ok(1, 5)),
            s(5).under(1, 3).open(20).close(30).of(),
            s(6).under(1, 3).open(10).close(15).of());

    assertThat(drawing.order()).containsExactly("1", "1:3", "6", "5", "1:1");
  }

  @Test
  void aScopeWithNoRecordedOpenerComesAfterTheTasks() {
    var drawing =
        draw(
            s(1).of(ok(1, 5), ok(2, 6)),
            s(2).under(1, 9).open(2).close(4).of(ok(1, 3)),
            s(3).under(1, 8).open(3).close(4).of(),
            s(4).under(2, 1).open(2).close(3).of(),
            s(5).under(2, 7).open(2).close(3).cancel(3, CLOSE).of());

    assertThat(drawing.order()).containsExactly("1", "1:1", "1:2", "2", "2:1", "4", "5", "3");
    assertThat(drawing.row(2).note()).isEqualTo("2.00ms · succeeded · opener not recorded");
    assertThat(drawing.row(3).note()).isEqualTo("1.00ms · succeeded · opener not recorded");
    assertThat(drawing.row(4).note()).isEqualTo("1.00ms · succeeded");
    assertThat(drawing.row(5).note())
        .isEqualTo("1.00ms · cancelled · close() before join() · opener not recorded");
    assertThat(drawing.row(1).note()).isEqualTo("1.000s · succeeded");
    assertThat(drawing.pin(StepKind.OPENED_NESTED, 2)).isNotNull();
  }

  @Test
  void aScopeWithNoTasksIsOneRow() {
    assertThat(draw(s(1).of()).order()).containsExactly("1");
  }

  @Test
  void theLabelsIndentUpToEightLevels() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= 11; i++) {
      scopes.add((i > 1 ? s(i).under(i - 1, 1) : s(i)).open(i).close(1000 - i).of(ok(1, 900)));
    }
    var drawing = draw(scopes.toArray(ScopeRecord[]::new));

    double first = number(drawing.row(1).text("label"), "x");
    double step = number(drawing.row(2).text("label"), "x") - first;
    assertThat(step).isPositive();
    for (int depth = 0; depth <= 10; depth++) {
      double x = first + step * Math.min(depth, 8);
      assertThat(number(drawing.row(depth + 1).text("label"), "x")).isEqualTo(x);
      assertThat(number(drawing.row(depth + 1, 1).text("label"), "x")).isEqualTo(x + step / 2);
    }
  }

  @Test
  void thePinsOfAScopeCancelledBeforeItOpenedReadInStepOrder() {
    var drawing = draw(s(1).open(10).cancel(4, TIMEOUT).of(cancelledTask(1, 12)));

    var pins = new ArrayList<>(drawing.pins());
    pins.sort((a, b) -> Integer.compare(a.step(), b.step()));
    assertThat(pins).extracting(Pin::step).containsExactly(1, 2, 3);
    for (int i = 1; i < pins.size(); i++) {
      assertThat(pins.get(i).box().x()).isGreaterThanOrEqualTo(pins.get(i - 1).box().right());
    }
  }

  // ── the axis ───────────────────────────────────────────────────────────────

  @Test
  void everyRowIsOnTheOneAxis() {
    var drawing =
        draw(
            s(1).open(0).close(100).of(forked(10, ok(1, 60)), forked(50, ok(2, 100))),
            s(2).under(1, 1).open(20).close(40).of(forked(25, ok(1, 40))));
    double left = drawing.row(1).bar().x;
    double ms = drawing.row(1).bar().w / 100;

    assertThat(ms).isGreaterThan(4);
    assertThat(drawing.row(1, 1).bar().x).isCloseTo(left + 10 * ms, within(EPS));
    assertThat(drawing.row(1, 1).bar().right()).isCloseTo(left + 60 * ms, within(EPS));
    assertThat(drawing.row(1, 2).bar().x).isCloseTo(left + 50 * ms, within(EPS));
    assertThat(drawing.row(2).bar().x).isCloseTo(left + 20 * ms, within(EPS));
    assertThat(drawing.row(2).bar().right()).isCloseTo(left + 40 * ms, within(EPS));
    assertThat(drawing.row(2, 1).bar().x).isCloseTo(left + 25 * ms, within(EPS));
    // the drawing is as wide whatever the run took
    var longer = draw(s(1).close(5000).of(ok(1, 60)));
    assertThat(longer.row(1).bar().w).isCloseTo(drawing.row(1).bar().w, within(EPS));
  }

  /** The offsets in ms of the two ends of the axis from the root's open. */
  private static void axisIs(Drawing drawing, double from, double to) {
    var ticks = drawing.ticks();
    double ms = (ticks.get(1).x - ticks.get(0).x) / (ticks.get(1).ns - ticks.get(0).ns) * 1e6;
    double zero = ticks.stream().filter(t -> t.ns == 0).findFirst().orElseThrow().x;
    double reference = draw(s(1).close(100).of()).row(1).bar().w;
    assertThat((to - from) * ms).isCloseTo(reference, within(0.2));
    assertThat(ticks.get(0).x - (ticks.get(0).ns / 1e6 - from) * ms)
        .isCloseTo(zero + from * ms, within(0.2));
  }

  @Test
  void theAxisHoldsEveryTime() {
    // the latest is, in turn, a close, a completion, a cancel and a fork
    axisIs(draw(s(1).close(80).of(ok(1, 5))), 0, 80);
    axisIs(draw(s(1).close(80).of(ok(1, 90))), 0, 90);
    axisIs(draw(s(1).close(80).cancel(95, CLOSE).of(ok(1, 5))), 0, 95);
    axisIs(draw(s(1).close(80).of(forked(97, running(1)))), 0, 97);
    // and the earliest a fork, a completion, a cancel, a nested open and a close
    axisIs(draw(s(1).open(20).close(80).of(forked(4, ok(1, 30)))), -16, 60);
    axisIs(draw(s(1).open(20).close(80).of(forked(30, ok(1, 6)))), -14, 60);
    axisIs(draw(s(1).open(20).close(80).cancel(10, CLOSE).of()), -10, 60);
    axisIs(
        draw(s(1).open(20).close(80).of(ok(1, 70)), s(2).under(1, 1).open(0).close(30).of()),
        -20,
        60);
    axisIs(draw(s(1).open(20).close(12).of(forked(80, ok(1, 90)))), -8, 70);
  }

  @Test
  void theRecordingsEndWidensTheAxisOnlyForABarThatReachesIt() {
    // the recording ends at 2000
    axisIs(draw(s(1).close(null).of(running(1), ok(2, 50))), 0, 50);
    axisIs(draw(s(1).close(null).cancel(40, TIMEOUT).of(ok(2, 50))), 0, 50);
    axisIs(draw(s(1).close(null).cancel(40, TIMEOUT).of(running(1), ok(2, 50))), 0, 2000);
    // a scope that is not closed ends with the axis
    var drawing =
        draw(
            s(1).cancel(40, TIMEOUT).close(null).of(running(1)),
            s(2).under(1, 1).open(5).close(null).of());
    axisIs(drawing, 0, 2000);
    assertThat(drawing.row(2).bar().right())
        .isCloseTo(drawing.row(1, 1).bar().right(), within(EPS));
    // the recording's end is not after the last event
    var end = new SlowCancel.Context(T0.plusMillis(50), Duration.ofMillis(100));
    var early = run(s(1).close(null).cancel(40, TIMEOUT).of(running(1), ok(2, 90)));
    axisIs(draw(early, end), 0, 90);
  }

  @Test
  void ticksAreWholeIntervalsFromTheRootsOpen() {
    assertThat(draw(s(1).close(40).of()).tickLabels())
        .containsExactly(
            "0", "+5ms", "+10ms", "+15ms", "+20ms", "+25ms", "+30ms", "+35ms", "+40ms");
    assertThat(draw(s(1).open(12).close(32).cancel(0, CLOSE).of()).tickLabels())
        .containsExactly("-10ms", "-5ms", "0", "+5ms", "+10ms", "+15ms", "+20ms");
  }

  @Test
  void thereAreNeverMoreThanNineTicks() {
    assertThat(draw(s(1).close(40_000).of()).tickLabels()).hasSize(9).contains("+5s");
    assertThat(draw(s(1).close(44_999).of()).tickLabels()).hasSize(9).contains("+5s");
    assertThat(draw(s(1).close(45_000).of()).tickLabels())
        .containsExactly("0", "+10s", "+20s", "+30s", "+40s");
    assertThat(draw(s(1).close(90_000).of()).tickLabels()).contains("+20s").doesNotContain("+10s");
    assertThat(draw(s(1).open(40_000).close(45_000).cancel(0, CLOSE).of()).tickLabels())
        .contains("-40s", "0");
    // check() holds each of these to the limit and to a multiple of the shared interval
    for (int length : new int[] {60_000, 100_000, 3_600_000, 86_400_000, Integer.MAX_VALUE}) {
      draw(s(1).close(length).of());
      draw(s(1).open(length / 3).close(length).cancel(0, CLOSE).of());
    }
    for (long ns = 1; ns < 200; ns++) draw(run(nanos(ns)), context());
    draw(run(nanos(Duration.ofDays(20_000).toNanos())), context());
  }

  private static ScopeRecord nanos(long length) {
    return new ScopeRecord(1, "s1", "main", 1, T0, T0.plusNanos(length), List.of(), null);
  }

  @Test
  void aRunOfZeroLengthHasNoNanWidth() {
    var at = T0.plusMillis(1);
    var tasks =
        List.of(
            new TaskRecord(1, "a", "w", 101, at, at, new TaskOutcome.Failed("E", null, null)),
            new TaskRecord(2, "b", "w", 102, at, at, new TaskOutcome.Cancelled()),
            new TaskRecord(3, "c", "w", 103, at, null, null));
    var drawing =
        draw(new ScopeRecord(1, "s1", "main", 1, at, at, tasks, null, at, 101L, null, JOINER));

    assertThat(drawing.steps).hasSize(4);
    assertThat(drawing.row(1).bar().w).isEqualTo(MIN_SCOPE);
    for (int i = 1; i <= 3; i++) assertThat(drawing.row(1, i).bar().w).isEqualTo(STUB);
    assertThat(drawing.row(1).note()).isEqualTo("0ns · task failed");
    assertThat(drawing.row(1, 1).note()).isEqualTo("0ns · failed (root cause)");
  }

  // ── bars ───────────────────────────────────────────────────────────────────

  @Test
  void aScopesBarIsItsLifetime() {
    var drawing =
        draw(
            s(1).of(ok(1, 900), ok(2, 950)),
            s(2).under(1, 1).open(300).close(null).of(),
            s(3).under(1, 1).open(400).close(400).of(),
            s(4).under(1, 1).open(400).close(100).of());

    assertThat(drawing.row(1).style()).isEqualTo(BLUE);
    assertThat(drawing.row(2).style()).isEqualTo(GREY);
    assertThat(drawing.row(2).bar().right()).isCloseTo(drawing.row(1).bar().right(), within(EPS));
    assertThat(drawing.row(3).bar().w).isEqualTo(MIN_SCOPE);
    assertThat(drawing.row(3).style()).isEqualTo(BLUE);
    assertThat(drawing.row(4).bar().w).isEqualTo(MIN_SCOPE);
    assertThat(drawing.row(4).bar().x).isCloseTo(drawing.row(3).bar().x, within(EPS));
  }

  @Test
  void aTasksBarHasTheColourOfItsOutcome() {
    var drawing = draw(s(1).of(ok(1, 5), failed(2, 200), cancelledTask(3, 300), running(4)));

    assertThat(drawing.row(1, 1).style()).isEqualTo(GREEN);
    assertThat(drawing.row(1, 2).style()).isEqualTo(RED);
    assertThat(drawing.row(1, 3).style()).isEqualTo(ORANGE);
    assertThat(drawing.row(1, 4).style()).isEqualTo(GREY);
    // 4 ms of 1000 is less than the narrowest bar
    assertThat(drawing.row(1, 1).bar().w).isEqualTo(STUB);
  }

  @Test
  void aCompletionBeforeTheForkIsAStub() {
    var row = draw(s(1).cancel(300, TIMEOUT).of(forked(500, ok(1, 400)))).row(1, 1);

    assertThat(row.bar().w).isEqualTo(STUB);
    assertThat(row.style()).isEqualTo(GREEN);
    assertThat(row.hatch()).isNull();
    assertThat(row.note()).isEqualTo("success after the cancel");
    // at the fork is a duration
    assertThat(note(s(1).of(forked(500, ok(1, 500))), 1)).isEqualTo("0ns · success");
  }

  @Test
  void stillRunningIsALowerBound() {
    var scope = s(1).close(null).cancel(500, TIMEOUT).of(running(1), ok(2, 100));
    var drawing = draw(scope);
    var row = drawing.row(1, 1);

    assertThat(row.note()).isEqualTo("at least 1.999s · kept running at least 1.500s");
    assertThat(row.style()).isEqualTo(GREY);
    assertThat(row.bar().right()).isCloseTo(drawing.axisRight(), within(EPS));
    assertThat(row.hatch().right()).isCloseTo(drawing.axisRight(), within(EPS));

    // at or under the slow threshold
    var context = new SlowCancel.Context(T0.plusMillis(600), Duration.ofMillis(100));
    assertThat(draw(run(scope), context).row(1, 1).note())
        .isEqualTo("at least 599.00ms · no end recorded");
  }

  @Test
  void anyOtherTaskWithNoCompletionIsAStub() {
    var unknownEnd = new SlowCancel.Context(null, Duration.ofMillis(100));
    var never = draw(s(1).cancel(5, JOINER).by(1).of(failed(1, 5), lateFork(2))).row(1, 2);
    var dropped = draw(s(1).cancel(5, JOINER).by(1).of(failed(1, 5), running(2))).row(1, 2);
    var noCancel = draw(s(1).close(null).of(running(1), ok(2, 50))).row(1, 1);
    var noEnd =
        draw(run(s(1).close(null).cancel(500, TIMEOUT).of(running(1))), unknownEnd).row(1, 1);
    var afterwards =
        draw(s(1).close(null).cancel(5, TIMEOUT).of(ok(1, 50), forked(10, running(2)))).row(1, 2);

    for (var row : List.of(never, dropped, noCancel, noEnd, afterwards)) {
      assertThat(row.bar().w).isEqualTo(STUB);
      assertThat(row.style()).isEqualTo(GREY);
      assertThat(row.hatch()).isNull();
    }
    assertThat(never.note()).isEqualTo("never started");
    for (var row : List.of(dropped, noCancel, noEnd, afterwards)) {
      assertThat(row.note()).isEqualTo("no end recorded");
    }
  }

  @Test
  void theOutlineIsOnEachScopesOwnCriticalTask() {
    // the root failed, and 2 and 3 did not; 3 has one task, and 4 does not record which answered
    var drawing =
        draw(
            s(1).joiner(AWAIT_ALL).of(ok(1, 900), failed(2, 950)),
            s(2).under(1, 1).open(5).close(100).of(ok(1, 50), ok(2, 90)),
            s(3).under(1, 1).open(110).close(200).of(ok(1, 190)),
            s(4).joiner(ANY).under(1, 1).open(210).close(400).of(ok(1, 300), ok(2, 390)));

    assertThat(
            drawing.rows().stream()
                .filter(r -> r.style().contains("stroke"))
                .map(r -> r.scope.scopeId() + ":" + (r.task == null ? "" : r.task.taskId())))
        .containsExactly("2:2", "3:1");
    assertThat(drawing.row(2, 2).barTitle()).contains("critical path");
  }

  @Test
  void theTimeAfterACancelIsHatched() {
    var drawing =
        draw(
            s(1).cancel(200, JOINER)
                .by(1)
                .of(
                    failed(1, 200),
                    cancelledTask(2, 400),
                    forked(300, ok(3, 600)),
                    ok(4, 100),
                    forked(300, running(5)),
                    forked(200, cancelledTask(6, 200))),
            // open across the cancel of 1, and not cancelled itself
            s(2).under(1, 2).open(5).close(390).of(ok(1, 380)));

    var row = drawing.row(1, 2);
    assertThat(row.hatch().x - row.bar().x).isGreaterThan(50);
    assertThat(row.hatch().right()).isCloseTo(row.bar().right(), within(EPS));
    assertThat(row.hatch().x)
        .isCloseTo(number(row.markers("cancel-marker").get(0), "x1"), within(EPS));
    // forked after it: all of the bar
    assertThat(drawing.row(1, 3).hatch()).isEqualTo(drawing.row(1, 3).bar());
    for (var other :
        List.of(drawing.row(1, 1), drawing.row(1, 4), drawing.row(1, 5), drawing.row(1, 6))) {
      assertThat(other.hatch()).isNull();
    }
    assertThat(drawing.row(1).hatch()).isNull();
    assertThat(drawing.row(2).hatch()).isNull();
    assertThat(drawing.row(2, 1).hatch()).isNull();
  }

  @Test
  void barTitlesAreTheExactNumbersTitles() {
    var context = context();
    var scope =
        s(1).joiner(AWAIT_ALL)
            .cancel(9, JOINER)
            .by(1)
            .of(failed(1, 9), cancelledTask(2, 400), ok(3, 5));
    var drawing = draw(scope);

    assertThat(drawing.html)
        .contains("<title>" + HtmlRenderer.scopeBarTitle(scope) + "</title>")
        .contains("<title>" + HtmlRenderer.cancelMarkerTitle(scope) + "</title>");
    for (var task : scope.tasks()) {
      assertThat(drawing.html)
          .contains(
              "<title>" + HtmlRenderer.taskBarTitle(scope, task, -1, 1, context) + "</title>");
    }
    assertThat(drawing.row(1, 2).barTitle())
        .isEqualTo(
            "task 2 | t2 | worker-2 | cancelled ← #1 · stopped +391.00ms after cancel · slow");
  }

  // ── markers ────────────────────────────────────────────────────────────────

  @Test
  void cancelAndDeadlineMarkersCoverTheirScopesRowsOnly() {
    var drawing =
        draw(
            s(1).timeout(300).cancel(310, TIMEOUT).close(500).of(cancelledTask(1, 400), ok(2, 20)),
            s(2).timeout(50)
                .under(1, 1)
                .open(10)
                .cancel(70, TIMEOUT)
                .close(90)
                .of(cancelledTask(1, 80)),
            s(3).timeout(9000).under(1, 1).open(100).close(200).of(ok(1, 150)));

    for (var cls : List.of("cancel-marker", "deadline-marker")) {
      var titles = new HashMap<String, Integer>();
      for (var e : ofClass(drawing.details, cls)) {
        titles.merge(child(e, "title").getTextContent(), 1, Integer::sum);
      }
      assertThat(titles)
          .isEqualTo(
              cls.startsWith("cancel")
                  ? Map.of(
                      "scope cancelled +310.00ms (timed out)", 3,
                      "scope cancelled +60.00ms (timed out)", 2)
                  : Map.of("deadline +300.00ms", 3, "deadline +50.00ms", 2));
    }
    // the segments of one row meet those of the next, so they read as one line
    var root = drawing.row(1).markers("cancel-marker").get(0);
    var first = drawing.row(1, 1).markers("cancel-marker").get(0);
    assertThat(root.getAttribute("y2")).isEqualTo(first.getAttribute("y1"));
  }

  @Test
  void noDeadlineMarkerWhereTodaysReportHasNone() {
    var open = draw(s(1).timeout(300).close(null).cancel(310, TIMEOUT).of(cancelledTask(1, 400)));
    var late = draw(s(1).timeout(1001).of(ok(1, 5)));
    var last = draw(s(1).timeout(1000).of(ok(1, 5)));
    var zero = draw(s(1).timeout(0).of(ok(1, 5)));

    assertThat(ofClass(open.details, "deadline-marker")).isEmpty();
    assertThat(ofClass(late.details, "deadline-marker")).isEmpty();
    assertThat(ofClass(zero.details, "deadline-marker")).isEmpty();
    assertThat(ofClass(last.details, "deadline-marker")).hasSize(2);
  }

  @Test
  void aCancelRecordedBeforeTheOpenIsOnTheAxis() {
    var drawing =
        draw(s(1).open(50).close(100).cancel(20, CLOSE).of(forked(60, cancelledTask(1, 90))));

    double x = number(drawing.row(1).markers("cancel-marker").get(0), "x1");
    assertThat(x).isLessThan(drawing.row(1).bar().x).isCloseTo(drawing.axisLeft(), within(EPS));
  }

  // ── labels and notes ───────────────────────────────────────────────────────

  @Test
  void aRowIsNamedAsInTheStepsAndTheDiagram() {
    var drawing =
        draw(
            s(1).name("order")
                .of(
                    named(ok(1, 5), "com.acme.Order#load:12"),
                    named(ok(2, 5), "com.acme.Order#load:12"),
                    named(ok(3, 5), null),
                    named(ok(4, 6), "order #12"),
                    named(ok(5, 5), " ")),
            s(2).name("order").under(1, 1).open(2).close(4).of(),
            s(3).name(" ").under(1, 1).open(4).close(5).of());

    assertThat(drawing.rows().stream().map(Row::label))
        .containsExactly(
            "order (1)",
            "#1 load:12",
            "order (2)",
            "scope #3",
            "#2 load:12",
            "task #3",
            "#4 order #12",
            "task #5");
    assertThat(drawing.row(1, 1).title()).isEqualTo("#1 com.acme.Order#load:12: success");
    assertThat(drawing.row(1, 3).title()).isEqualTo("#3: success");
    assertThat(drawing.row(1, 4).title()).isEqualTo("#4 order #12: success, finished last");
    assertThat(drawing.row(1, 5).title()).isEqualTo("#5: success");
  }

  @Test
  void aTasksNoteIsItsDurationAndItsState() {
    var drawing = draw(scenarios().get(1), context());

    assertThat(drawing.rows().stream().map(Row::note))
        .containsExactly(
            "1.000s · task failed",
            "8.00ms · failed (root cause)",
            "19.00ms · success after the cancel",
            "19.00ms · failed after the cancel",
            "19.00ms · cancelled ← #1",
            "4.00ms · success",
            "never started",
            "399.00ms · kept running 391.00ms",
            "4.00ms · cancelled");
    assertThat(note(s(1).of(ok(1, 5), ok(2, 8)), 2)).isEqualTo("7.00ms · success, finished last");
    assertThat(draw(threeLevels()).row(1, 2).note()).isEqualTo("59.00ms · failed (rethrown)");
    assertThat(draw(scenarios().get(4), context()).row(1, 2).note()).isEqualTo("7.00ms · failed");
  }

  @Test
  void theStateIsTheDiagrams() throws Exception {
    var drawings = everyRecordedRun();
    for (var run : scenarios()) drawings.add(draw(run, context()));
    var seen = new HashSet<String>();
    for (var drawing : drawings) {
      var states = drawing.diagramStates();
      for (var row : drawing.rows()) {
        if (row.task == null) continue;
        var box = states.get(row.scope.scopeId() + ":" + row.task.taskId());
        if (box == null) continue;
        String state = box.substring(box.indexOf('|') + 1);
        var end = drawing.end(row.scope, row.task);
        String took =
            end == null
                ? ""
                : (drawing.stillRunning(row.scope, row.task) ? "at least " : "")
                    + ReportFormat.formatDuration(Duration.between(row.task.forkTime(), end))
                    + " · ";
        assertThat(row.note()).isEqualTo(took + state);
        if (!box.contains("…"))
          assertThat(row.label()).isEqualTo(box.substring(0, box.indexOf('|')));
        assertThat(row.title()).endsWith(": " + state);
        seen.add(state.replaceAll("[\\d.]+m?s$", "D").replaceAll("#\\d+", "#N"));
      }
    }
    assertThat(seen)
        .contains(
            "kept running D",
            "kept running at least D",
            "never started",
            "no end recorded",
            "failed (root cause)",
            "failed (rethrown)",
            "failed after the cancel",
            "failed",
            "cancelled ← #N",
            "cancelled",
            "success after the cancel",
            "success, finished last",
            "success");
  }

  @Test
  void aScopesNoteIsItsDurationAndItsVerdict() {
    assertThat(draw(s(1).of(ok(1, 5))).row(1).note()).isEqualTo("1.000s · succeeded");
    assertThat(draw(s(1).close(null).of(ok(1, 5))).row(1).note()).isEqualTo("unfinished");
    assertThat(draw(s(1).open(50).close(40).of()).row(1).note()).isEqualTo("succeeded");
    assertThat(draw(s(1).open(50).close(50).of()).row(1).note()).isEqualTo("0ns · succeeded");
    assertThat(draw(s(1).cancel(5, INTERRUPTED).of(cancelledTask(1, 6))).row(1).note())
        .isEqualTo("1.000s · cancelled · " + CancelCause.OWNER_INTERRUPTED_TEXT);
    assertThat(draw(s(1).cancel(5, CLOSE).of(cancelledTask(1, 6))).row(1).note())
        .isEqualTo("1.000s · cancelled · " + CancelCause.CLOSE_TEXT);
    assertThat(draw(s(1).cancel(5, TIMEOUT).of(cancelledTask(1, 6))).row(1).note())
        .isEqualTo("1.000s · timed out");
    assertThat(draw(s(1).cancel(5, "later").of(cancelledTask(1, 6))).row(1).note())
        .isEqualTo("1.000s · tasks cancelled");
  }

  @Test
  void theRootTookWhatTheLastStepSays() {
    for (var run : scenarios()) {
      if (run.root().closeTime() == null) continue;
      var drawing = draw(run, context());
      String took = drawing.row(1).note().split(" · ")[0];
      assertThat(drawing.words().step(drawing.steps.get(drawing.steps.size() - 1)))
          .contains(" closes after " + took + ".");
    }
  }

  @Test
  void aLongNameIsCutAndWholeInATitle() {
    String name = "order".repeat(40);
    var drawing = draw(s(1).name(name).of(named(ok(123, 5), name), ok(2, 6)));

    assertThat(drawing.row(1).label()).startsWith("orderorder").endsWith("…");
    assertThat(drawing.row(1).title()).isEqualTo(name);
    assertThat(drawing.row(1, 123).label()).startsWith("#123 orderorder").endsWith("…");
    assertThat(drawing.row(1, 123).title()).isEqualTo("#123 " + name + ": success");
    assertThat(draw(s(1).of()).row(1).title()).isNull();
    // the label column is no wider than its labels need
    assertThat(draw(s(1).of()).row(1).bar().x).isLessThan(drawing.row(1).bar().x - 100);
  }

  @Test
  void theNumberOfATaskIsNeverCut() {
    var scopes = new ArrayList<ScopeRecord>();
    long id = Long.MAX_VALUE;
    for (int i = 1; i <= 10; i++) {
      scopes.add(
          (i > 1 ? s(i).under(i - 1, id) : s(i))
              .of(named(ok(id, 5), "a rather long name"), named(ok(id - 1, 5), null)));
    }
    var drawing = draw(scopes.toArray(ScopeRecord[]::new));

    assertThat(drawing.row(10, id).label()).startsWith("#" + id + " ").endsWith("…");
    assertThat(drawing.row(10, id - 1).label()).isEqualTo("task #" + (id - 1));
  }

  @Test
  void aNoteIsNeverCut() {
    var weeks = new SlowCancel.Context(T0.plusSeconds(99_999_999), Duration.ofMillis(100));
    var running = draw(run(s(1).close(null).cancel(5, TIMEOUT).of(running(1))), weeks);
    assertThat(running.row(1, 1).note())
        .isEqualTo("at least 99999998.999s · kept running at least 99999998.995s");

    var scope =
        draw(s(1).of(), s(2).under(1, 7).open(5).cancel(6, INTERRUPTED).close(9).of()).row(2);
    assertThat(scope.note())
        .isEqualTo("4.00ms · cancelled · close() after interrupted join() · opener not recorded");
  }

  @Test
  void aSurrogatePairIsNotSplit() {
    for (int lead = 0; lead < 2; lead++) {
      String name = "x".repeat(lead) + "😀".repeat(200);
      var drawing = draw(s(1).name(name).of(named(ok(1, 5), name)));

      for (var row : drawing.rows()) {
        assertThat(row.label()).contains("😀…");
        assertThat(row.label().codePoints()).noneMatch(c -> c >= 0xD800 && c <= 0xDFFF);
      }
    }
  }

  @Test
  void wideNamesStayInTheirColumn() {
    for (String name : List.of("支払い処理", "订单服务", "ユーザー情報", "결제 처리", "ＦＵＬＬ", "😀🚀👩‍💻")) {
      for (int times : new int[] {1, 3, 30}) {
        String text = name.repeat(times);
        var scopes = new ArrayList<ScopeRecord>();
        for (int i = 1; i <= 11; i++) {
          scopes.add(
              (i > 1 ? s(i).under(i - 1, 1) : s(i)).name(text).of(named(ok(1, 5), text), ok(2, 9)));
        }
        // check() holds every text to its column, counting wide ones twice
        var drawing = draw(scopes.toArray(ScopeRecord[]::new));
        if (times != 3) {
          assertThat(drawing.row(1, 1).label().endsWith("…")).isEqualTo(times == 30);
        }
      }
    }
  }

  // ── step numbers ───────────────────────────────────────────────────────────

  @Test
  void everyStepHasItsNumberOnItsRow() {
    var kinds = new HashSet<StepKind>();
    for (var run : scenarios()) {
      // check() has the table of rows
      var drawing = draw(run, context());
      drawing.steps.forEach(s -> kinds.add(s.kind()));
    }
    assertThat(kinds).containsExactlyInAnyOrder(StepKind.values());
  }

  @Test
  void twoNumbersAtOneTimeAreSideBySide() {
    // it failed long after the cancel, so it also kept running until then
    var drawing = draw(s(1).cancel(5, JOINER).by(1).of(failed(1, 5), failed(2, 400)));
    var two =
        drawing.pins().stream().filter(p -> drawing.steps.get(p.step - 1).taskId() == 2).toList();

    assertThat(two).hasSize(2);
    double end = drawing.row(1, 2).bar().right();
    assertThat((two.get(0).x() + two.get(1).x()) / 2).isCloseTo(end, within(EPS));
    double apart = two.get(1).x() - two.get(0).x();
    assertThat(apart).isBetween(two.get(0).box.w, two.get(0).box.w + 3);
  }

  @Test
  void aRootThatOpensIsCancelledAndClosesAtOnce() {
    // at the first time of the axis, and at the last
    var first = draw(s(1).close(0).cancel(0, CLOSE).of(ok(1, 900)));
    var last = draw(s(1).open(900).close(900).cancel(900, CLOSE).of(ok(1, 900)));

    for (var drawing : List.of(first, last)) {
      var pins = drawing.pins();
      double at = drawing.row(1).bar().x;
      assertThat(pins).hasSize(3);
      assertThat(pins.get(1).x()).isCloseTo(at, within(EPS));
      assertThat(at - pins.get(0).x()).isCloseTo(pins.get(2).x() - at, within(EPS));
      // a gap between them, so that two numbers do not read as one
      assertThat(pins.get(1).box.x - pins.get(0).box.right()).isCloseTo(2, within(EPS));
    }
  }

  @Test
  void aNumberMovesOnlyWhenAnotherIsInTheWay() {
    // the open and the cancel are close to each other, the close is not
    var drawing = draw(s(1).cancel(10, CLOSE).of());
    var pins = drawing.pins();

    assertThat(pins.get(2).x()).isCloseTo(drawing.axisRight(), within(EPS));
    double off = pins.get(1).x() - drawing.x(T0.plusMillis(10));
    assertThat(off).isPositive().isLessThan(pins.get(0).box.w / 2 + 2);
    assertThat(drawing.x(T0) - pins.get(0).x()).isCloseTo(off, within(EPS));

    var apart = draw(s(1).cancel(100, CLOSE).of());
    assertThat(apart.pins().get(0).x()).isCloseTo(apart.x(T0), within(EPS));
    assertThat(apart.pins().get(1).x()).isCloseTo(apart.x(T0.plusMillis(100)), within(EPS));
  }

  @Test
  void aNumberOfManyDigitsFitsItsPin() {
    var drawing =
        draw(
            s(1).cancel(5, JOINER)
                .by(1)
                .of(
                    tasks(
                        LongStream.rangeClosed(1, 60)
                            .mapToObj(i -> i == 1 ? failed(1, 5) : failed(i, 400)))));

    // check() holds the digits to the pin, and the pins to their column and apart
    assertThat(drawing.pins()).hasSizeGreaterThan(100);
    assertThat(drawing.pins().get(0).box.w).isGreaterThan(draw(s(1).of()).pins().get(0).box.w);
  }

  // ── markup ─────────────────────────────────────────────────────────────────

  @Test
  void barsCarryTheirIds() {
    var drawing = draw(threeLevels());
    int tasks = 0;
    for (var scope : drawing.run.scopes()) {
      for (var task : scope.tasks()) {
        var row = drawing.row(scope.scopeId(), task.taskId()).element;
        assertThat(row.getAttribute("class")).isEqualTo("row task");
        assertThat(ofClass(row, "label")).hasSize(1);
        assertThat(ofClass(row, "bar")).hasSize(1);
        assertThat(ofClass(row, "note")).hasSize(1);
        tasks++;
      }
      var row = drawing.row(scope.scopeId()).element;
      assertThat(row.getAttribute("class")).isEqualTo("row scope");
      assertThat(row.hasAttribute("role") && row.getAttribute("role").equals("button")).isFalse();
    }
    assertThat(elements(drawing.details, e -> e.hasAttribute("data-task-id"))).hasSize(tasks);
    assertThat(elements(drawing.details, e -> e.hasAttribute("data-for-scope"))).hasSize(7);
  }

  @Test
  void labelsAndNotesAreEscaped() {
    String bad = "<b>&\"'";
    var tasks =
        new TaskRecord[] {
          new TaskRecord(
              1,
              bad,
              bad,
              101,
              T0,
              T0.plusMillis(5),
              new TaskOutcome.Failed(bad, bad, bad),
              new CallSite(bad, bad, 3)),
          named(cancelledTask(2, 9), bad)
        };
    var drawing =
        draw(
            s(1).name(bad).joiner(bad).cancel(5, JOINER).by(1).of(tasks),
            s(2).name(bad + "y".repeat(90))
                .joiner(bad)
                .under(1, 2)
                .open(2)
                .close(8)
                .cancel(3, bad)
                .of());

    assertThat(drawing.html).doesNotContain("<b>", "&\"", "\"'\"").contains("&lt;b&gt;&amp;&quot;");
    assertThat(drawing.row(1).label()).isEqualTo(bad);
    assertThat(drawing.row(1, 1).label()).isEqualTo("#1 " + bad);
    assertThat(drawing.row(1, 1).barTitle()).contains(bad + ": " + bad).contains(bad + " | " + bad);
    assertThat(drawing.row(1).barTitle()).contains("joiner: " + bad);
    assertThat(drawing.svg().getAttribute("aria-label")).contains(bad);
    assertThat(drawing.row(2).title()).startsWith(bad);
  }

  @Test
  void charactersXmlDoesNotAllowAreReplaced() {
    String bad = "a\u0000b\uD83D\u001b";
    String good = "a\uFFFDb\uFFFD\uFFFD";
    var task =
        new TaskRecord(
            1, bad, bad, 101, T0, T0.plusMillis(5), new TaskOutcome.Failed(bad, bad, null));
    var drawing = draw(s(1).name(bad).joiner(bad).cancel(5, bad).of(task));

    assertThat(drawing.row(1).label()).isEqualTo(good);
    assertThat(drawing.row(1).barTitle()).startsWith(good).endsWith(good);
    assertThat(drawing.row(1, 1).label()).isEqualTo("#1 " + good);
    assertThat(drawing.row(1, 1).title()).startsWith("#1 " + good);
    assertThat(drawing.row(1, 1).barTitle()).contains(good + " | " + good + " | failed: " + good);
    assertThat(drawing.svg().getAttribute("aria-label")).contains(good);
  }

  // ── missing events and recordings ──────────────────────────────────────────

  /** The clock of every recorded run; each has been checked. */
  private static List<Drawing> everyRecordedRun() throws Exception {
    var drawings = new ArrayList<Drawing>();
    var directory = TestRecordings.resource("recordings/v0.2.0-nested-and-failed.jfr").getParent();
    try (var list = Files.list(directory)) {
      for (var file : list.filter(f -> f.toString().endsWith(".jfr")).sorted().toList()) {
        var model = JfrParser.parse(file);
        for (var run : Run.of(model)) drawings.add(draw(run, SlowCancel.Context.of(model)));
      }
    }
    return drawings;
  }

  @Test
  void everyRecordedRunIsDrawn() throws Exception {
    assertThat(everyRecordedRun()).hasSizeGreaterThan(20);
  }

  @Test
  void anOldRecordingHasNoMarkersAndNoHatching() throws Exception {
    var model = JfrParser.parse(TestRecordings.resource("recordings/v0.2.0-nested-and-failed.jfr"));

    for (var run : Run.of(model)) {
      var drawing = draw(run, SlowCancel.Context.of(model));
      for (var cls : List.of("cancel-marker", "deadline-marker", "hatch")) {
        assertThat(ofClass(drawing.details, cls)).isEmpty();
      }
    }
  }

  @Test
  void missingNamesAndThreadsLeaveNoNull() {
    var noCompletion = new TaskRecord(4, null, null, -1, T0, null, null);
    var bare = new ScopeRecord(1, null, null, -1, T0, null, List.of(noCompletion), null, null);

    var drawing =
        draw(bare, s(2).name(null).under(1, 4).open(3).close(null).cancel(5, JOINER).of());

    assertThat(drawing.rows().stream().map(Row::label))
        .containsExactly("scope #1", "task #4", "scope #2");
    assertThat(drawing.rows().stream().map(Row::note))
        .containsExactly("unfinished", "no end recorded", "unfinished");
  }

  // ── themes and accessibility ───────────────────────────────────────────────

  @Test
  void theHatchIsDefinedOnceForAPage() {
    var defs = parse(RunTimeline.DEFS);

    assertThat(defs.tag).isEqualTo("svg");
    assertThat(defs.getAttribute("width")).isEqualTo("0");
    assertThat(defs.getAttribute("height")).isEqualTo("0");
    assertThat(defs.getAttribute("aria-hidden")).isEqualTo("true");
    assertThat(RunTimeline.DEFS).doesNotContain("fill=", "stroke=", "style=", "display");
    var ids =
        elements(defs, e -> e.hasAttribute("id")).stream().map(e -> e.getAttribute("id")).toList();
    assertThat(ids).containsExactly("clock-hatch");
    assertThat(elements(defs, e -> e.tag.equals("pattern"))).hasSize(1);
    assertThat(css()).contains(".clock .hatch { fill: url(#clock-hatch);");
    assertThat(css()).containsPattern("\\.clock-defs line \\{ stroke: var\\(--[a-z]+\\);");
  }

  /** The size and the anchor of a text, or the corners of a rectangle, by the stylesheet. */
  private static String shape(Element e) {
    if (e.tag.equals("rect")) return "rx " + CSS.value("rx", "none", path(e));
    return CSS.pixels("font-size", path(e)) + " " + CSS.value("text-anchor", "start", path(e));
  }

  /** The sizes are those the widths are worked out with (#422). */
  @Test
  void theStylesheetHasTheSizesAnchorsAndCorners() {
    double size = RunTimeline.FONT;
    double small = RunTimeline.SMALL_FONT;
    var fills = new HashSet<String>();
    for (var run : scenarios()) {
      var drawing = draw(run, context());
      for (var row : drawing.rows()) {
        assertThat(shape(row.text("label"))).isEqualTo(size + " start");
        assertThat(shape(row.text("note"))).isEqualTo(size + " start");
        assertThat(shape(row.barElement())).isEqualTo("rx 2px");
        fills.add(row.style());
      }
      for (var tick : drawing.ticks()) assertThat(shape(tick.text)).isEqualTo(small + " middle");
      for (var pin : drawing.pins()) {
        assertThat(shape(child(pin.element, "text"))).isEqualTo(small + " middle");
        assertThat(shape(child(pin.element, "rect"))).isEqualTo("rx 9px");
        assertThat(pin.box.h).as("a round end").isEqualTo(18);
      }
      for (var cls : List.of("hatch", "hit")) {
        assertThat(ofClass(drawing.details, cls))
            .allSatisfy(e -> assertThat(shape(e)).isEqualTo("rx none"));
      }
    }
    // a bar of each colour was among them, and one with the outline of the root cause
    assertThat(fills).contains(GREEN, RED, ORANGE, GREY, BLUE);
    assertThat(fills).anyMatch(style -> style.endsWith(OUTLINE));
  }

  @Test
  void everyLengthOfTheStylesheetHasItsUnit() {
    assertThat(RunTimeline.STYLESHEET)
        .containsPattern("font-size: \\d")
        .containsPattern("rx: \\d")
        .doesNotContainPattern("(font-size|rx): [\\d.]+(?!px|rem)[^\\d.]");
  }

  /** The axis is 600 px for these 1000 ms, so 0.6 px for each, from a whole pixel. */
  @Test
  void aWholeCoordinateHasNoDecimalsAndAFractionHasTwo() {
    var drawing =
        draw(
            s(1).cancel(505, INTERRUPTED)
                .of(
                    RepeatedScopeStatsTest.task(1, "t1", null, 100, 600, new TaskOutcome.Success()),
                    ok(2, 5)));

    int left = Integer.parseInt(drawing.row(1).barElement().getAttribute("x"));
    assertThat(drawing.row(1).barElement().getAttribute("width")).isEqualTo("600");
    var whole = drawing.row(1, 1).barElement();
    assertThat(whole.getAttribute("x")).isEqualTo(Integer.toString(left + 60));
    assertThat(whole.getAttribute("width")).isEqualTo("300");
    assertThat(drawing.row(1, 2).barElement().getAttribute("x")).isEqualTo(left + ".60");
    var cancel = drawing.row(1).markers("cancel-marker").get(0);
    assertThat(cancel.getAttribute("x1")).isEqualTo(Integer.toString(left + 303));
    assertThat(cancel.getAttribute("x2")).isEqualTo(Integer.toString(left + 303));
    assertThat(drawing.ticks()).anyMatch(t -> t.text.getAttribute("x").equals("" + left));
  }

  private static String css() {
    return RunTimeline.STYLESHEET.replaceAll("\\s+", " ");
  }

  @Test
  void everyColourMeetsItsContrastInBothPalettes() {
    var css = RunTimeline.STYLESHEET;
    var palettes = new HashMap<String, Map<String, String>>();
    for (var opener :
        List.of(":root {", ":root:not([data-theme=\"light\"]) {", ":root[data-theme=\"dark\"] {")) {
      var vars = colours(ReportStyles.HEAD, opener);
      int before = vars.size();
      // each of the two in a rule of its own
      for (int at = css.indexOf(opener); at >= 0; at = css.indexOf(opener, at + 1)) {
        vars.putAll(colours(css.substring(at), opener));
      }
      assertThat(vars).hasSize(before + 2).containsKeys("--ignored-text", "--deadline-line");
      palettes.put(opener, vars);
    }
    var light = palettes.get(":root {");
    var dark = palettes.get(":root[data-theme=\"dark\"] {");
    assertThat(palettes.get(":root:not([data-theme=\"light\"]) {")).isEqualTo(dark);
    // today's values, and one definition with the diagram
    assertThat(light).containsEntry("--deadline-line", "#00796b");
    assertThat(dark).containsEntry("--deadline-line", "#4db6ac");
    assertThat(css).contains(RunStyles.IGNORED_TEXT);
    assertThat(CauseDiagram.STYLESHEET).startsWith(RunStyles.IGNORED_TEXT);
    // outside the palettes, no colour
    assertThat(css.replaceAll("--(ignored-text|deadline-line): #[0-9a-f]{6};", ""))
        .doesNotContainPattern("#[0-9a-f]{3}");

    // The page is behind everything but the digits, which are on their pin in the page's colour
    for (var p : List.of(light, dark)) {
      int texts = 0;
      var m = Pattern.compile("([^{}]*)\\{([^}]*)}").matcher(css);
      while (m.find()) {
        var colour =
            Pattern.compile("(fill|stroke|color): var\\((--[a-z-]+)\\)").matcher(m.group(2));
        if (!colour.find()) continue;
        String value = p.get(colour.group(2));
        assertThat(value).as(colour.group(2)).isNotNull();
        if (m.group(1).matches("(?s).*\\.(grid|clock-defs|digits).*")) continue;
        double least = m.group(1).contains("-marker") ? 3 : 4.5;
        assertThat(ratio(value, p.get("--bg"))).as(m.group(1)).isGreaterThanOrEqualTo(least);
        texts++;
      }
      assertThat(texts).isGreaterThan(10);
    }
    assertThat(css()).contains(".clock .digits { fill: var(--bg);");
  }

  @Test
  void everythingDrawnHasItsColour() {
    var css = css();
    for (var tone : RunWords.Tone.values()) {
      assertThat(css).contains(".clock .tone-" + tone.name().toLowerCase(Locale.ROOT) + " {");
    }
    var states = new HashSet<String>();
    for (var run : scenarios()) {
      for (var note : ofClass(draw(run, context()).details, "note")) {
        states.add(note.getAttribute("class"));
      }
    }
    assertThat(states)
        .containsExactlyInAnyOrder(
            "note",
            "note failed",
            "note cancelled",
            "note ignored",
            "note critical",
            "note success",
            "note unknown");
    states.remove("note");
    for (var state : states) assertThat(css).contains(".clock ." + state.replace(' ', '.') + " {");
    assertThat(css)
        .containsPattern("\\.clock text \\{[^}]*fill: var\\(--fg\\)")
        .containsPattern("\\.clock text \\{[^}]*font-family: monospace")
        .containsPattern("\\.clock \\.tick-label \\{ fill: var")
        .containsPattern(
            "\\.clock \\.cancel-marker \\{[^}]*stroke-width: 2; stroke-dasharray: 4 2;")
        .containsPattern("\\.clock \\.deadline-marker \\{[^}]*stroke-width: 2; }");
  }

  private static Map<String, String> colours(String css, String opener) {
    int start = css.indexOf(opener);
    assertThat(start).as(opener).isNotNegative();
    var vars = new HashMap<String, String>();
    var m =
        Pattern.compile("(--[a-z-]+):\\s*(#[0-9a-f]{6})")
            .matcher(css.substring(start, css.indexOf('}', start)));
    while (m.find()) vars.put(m.group(1), m.group(2));
    return vars;
  }

  private static double ratio(String a, String b) {
    double la = luminance(a);
    double lb = luminance(b);
    return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
  }

  private static double luminance(String hex) {
    int v = Integer.parseInt(hex.substring(1), 16);
    double[] c = {(v >> 16 & 255) / 255.0, (v >> 8 & 255) / 255.0, (v & 255) / 255.0};
    for (int i = 0; i < 3; i++) {
      c[i] = c[i] <= 0.03928 ? c[i] / 12.92 : Math.pow((c[i] + 0.055) / 1.055, 2.4);
    }
    return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
  }
}
