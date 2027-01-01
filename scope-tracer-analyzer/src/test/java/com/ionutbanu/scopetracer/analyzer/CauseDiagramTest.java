package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.LOAD;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.PAY;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The cause diagram of a run (#403). The output is parsed as XML, and {@link Drawing#check} holds
 * every drawing a test makes to the rules that are the same for all: what sits inside what, what
 * may not overlap, where arrows end and that each step has its number.
 */
class CauseDiagramTest {

  private static final String AWAIT_ALL = "Joiner.awaitAllSuccessfulOrThrow";
  private static final String ANY = "Joiner.anySuccessfulOrThrow";
  private static final String CUSTOM = "com.acme.MyJoiner";

  private static final String JOINER = ScopeCancelledEvent.CAUSE_JOINER;
  private static final String TIMEOUT = ScopeCancelledEvent.CAUSE_TIMEOUT;
  private static final String INTERRUPTED = ScopeCancelledEvent.CAUSE_OWNER_INTERRUPTED;
  private static final String CLOSE = ScopeCancelledEvent.CAUSE_CLOSE;

  private static final String NOTE =
      "<p class=\"diagram-note\">This run is too large for a diagram. See the steps and the"
          + " clock.</p>";

  private static final double EPS = 0.01;

  private static final DrawingCss CSS = new DrawingCss(CauseDiagram.STYLESHEET);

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

  private static TaskRecord at(TaskRecord t, CallSite site) {
    return new TaskRecord(
        t.taskId(),
        t.taskName(),
        t.threadName(),
        t.threadId(),
        t.forkTime(),
        t.completionTime(),
        t.outcome(),
        site);
  }

  /** A scope named {@code s<id>}, opened at 0 ms and closed at 1000 ms, with no joiner. */
  private static final class Scope {
    final long id;
    String name;
    String joiner;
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
          cause);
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

    /** From the point to the nearest point of the rectangle, 0 inside. */
    double distance(double px, double py) {
      return Math.hypot(
          Math.max(0, Math.max(x - px, px - right())),
          Math.max(0, Math.max(y - py, py - bottom())));
    }

    /** Whether the point is on the outline, within the width of a stroke. */
    boolean onEdge(double px, double py) {
      var inner = new Rect(x + 2, y + 2, w - 4, h - 4);
      return distance(px, py) <= 2 && inner.distance(px, py) > 0;
    }
  }

  private record Pin(int step, double x, double y, double r, Element element) {
    Rect box() {
      return new Rect(x - r, y - r, 2 * r, 2 * r);
    }
  }

  private record Arrow(
      String kind, String from, String to, String step, List<double[]> points, Element element) {

    /** Each straight part, as a rectangle with no width. */
    List<Rect> parts() {
      var parts = new ArrayList<Rect>();
      for (int i = 1; i < points.size(); i++) {
        var a = points.get(i - 1);
        var b = points.get(i);
        parts.add(
            new Rect(
                Math.min(a[0], b[0]),
                Math.min(a[1], b[1]),
                Math.abs(a[0] - b[0]),
                Math.abs(a[1] - b[1])));
      }
      return parts;
    }

    double distance(double x, double y) {
      return parts().stream().mapToDouble(p -> p.distance(x, y)).min().orElseThrow();
    }

    String ends() {
      return from + " -> " + to;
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

  private static Rect rect(Element g) {
    var r = child(g, "rect");
    return new Rect(number(r, "x"), number(r, "y"), number(r, "width"), number(r, "height"));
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

  /** The diagram of one run, with the run and the steps it was drawn from. */
  private record Drawing(Run run, List<Step> steps, String html, Element div) {

    Element svg() {
      return child(div, "svg");
    }

    List<Element> scopes() {
      return ofClass(div, "scope");
    }

    List<Element> boxes() {
      return ofClass(div, "box");
    }

    List<Element> folded() {
      return ofClass(div, "folded");
    }

    Element scope(long id) {
      var found = elements(div, e -> e.getAttribute("data-for-scope").equals(Long.toString(id)));
      assertThat(found).as("scope %d", id).hasSize(1);
      return found.get(0);
    }

    Element box(long scopeId, long taskId) {
      var found =
          boxes().stream()
              .filter(b -> b.getAttribute("data-scope-id").equals(Long.toString(scopeId)))
              .filter(b -> b.getAttribute("data-task-id").equals(Long.toString(taskId)))
              .toList();
      assertThat(found).as("box %d:%d", scopeId, taskId).hasSize(1);
      return found.get(0);
    }

    /** The first line of a box. */
    static String label(Element box) {
      return child(box, "text").getTextContent();
    }

    static String state(Element box) {
      var states = ofClass(box, "state");
      assertThat(states).hasSize(1);
      return states.get(0).getTextContent();
    }

    String state(long scopeId, long taskId) {
      return state(box(scopeId, taskId));
    }

    /** The lines of a scope's header. */
    List<String> header(long scopeId) {
      return scope(scopeId).children.stream()
          .filter(e -> e.tag.equals("text"))
          .map(Element::getTextContent)
          .toList();
    }

    List<Arrow> arrows() {
      var arrows = new ArrayList<Arrow>();
      for (var e : elements(div, e -> e.hasAttribute("data-arrow"))) {
        arrows.add(
            new Arrow(
                e.getAttribute("data-arrow"),
                e.getAttribute("data-from"),
                e.getAttribute("data-to"),
                e.getAttribute("data-step"),
                points(child(e, "path").getAttribute("d")),
                e));
      }
      return arrows;
    }

    List<String> arrows(String kind) {
      return arrows().stream().filter(a -> a.kind().equals(kind)).map(Arrow::ends).toList();
    }

    private static List<double[]> points(String d) {
      var points = new ArrayList<double[]>();
      double x = 0;
      double y = 0;
      var m = Pattern.compile("([MHV])(-?[\\d.]+)(?:,(-?[\\d.]+))?").matcher(d);
      while (m.find()) {
        double v = Double.parseDouble(m.group(2));
        switch (m.group(1)) {
          case "H" -> x = v;
          case "V" -> y = v;
          default -> {
            x = v;
            y = Double.parseDouble(m.group(3));
          }
        }
        points.add(new double[] {x, y});
      }
      return points;
    }

    List<Pin> pins() {
      return ofClass(div, "pin").stream()
          .map(
              e -> {
                var c = child(e, "circle");
                return new Pin(
                    Integer.parseInt(e.getAttribute("data-step")),
                    number(c, "cx"),
                    number(c, "cy"),
                    number(c, "r"),
                    e);
              })
          .toList();
    }

    Step step(StepKind kind, long scopeId) {
      var found = steps.stream().filter(s -> s.kind() == kind && s.scopeId() == scopeId).toList();
      assertThat(found).as("%s of scope %d", kind, scopeId).hasSize(1);
      return found.get(0);
    }

    Pin pin(Step step) {
      var found = pins().stream().filter(p -> p.step() == step.number()).toList();
      assertThat(found).as("pins of step %d", step.number()).hasSize(1);
      return found.get(0);
    }

    Arrow arrow(String kind, int step) {
      return arrows().stream()
          .filter(a -> a.kind().equals(kind) && a.step().equals(Integer.toString(step)))
          .findFirst()
          .orElseThrow();
    }

    /** The outline at one end of an arrow; a folded box is the one the arrow points at. */
    private Rect end(String name) {
      var parts = name.split(":");
      long scopeId = Long.parseLong(parts[1]);
      return switch (parts[0]) {
        case "scope" -> rect(scope(scopeId));
        case "task" -> rect(box(scopeId, Long.parseLong(parts[2])));
        default -> null;
      };
    }

    private static Element container(Element e) {
      var p = e.parent;
      while (p != null && !p.hasAttribute("data-for-scope")) p = p.parent;
      return p;
    }

    /** The scope whose container an arrow or pin has to stay in. */
    private long home(Arrow a) {
      var end = a.kind().equals("throws") ? a.to() : a.from();
      return Long.parseLong(end.split(":")[1]);
    }

    private long home(Step s) {
      if (s.kind() != StepKind.OPENED_NESTED) return s.scopeId();
      return s.causeTaskId() == -1 ? s.scopeId() : s.causeScopeId();
    }

    /** Every rule that holds for any drawing. */
    Drawing check() {
      assertThat(html).doesNotContain("NaN", "Infinity", "null", " id=\"", "style=", "fill=");
      assertThat(html).doesNotContain("stroke=");
      assertThat(html).doesNotContain(" font-size=", " text-anchor=", " rx=");
      checkElements();
      checkContainers();
      checkText();
      checkArrows();
      checkPins();
      return this;
    }

    private void checkElements() {
      assertThat(div.getAttribute("class")).isEqualTo("cause");
      assertThat(div.getAttribute("tabindex")).isEqualTo("0");
      assertThat(elements(div, e -> e.getTagName().equals("svg"))).hasSize(1);
      assertThat(svg().getAttribute("viewBox"))
          .isEqualTo("0 0 " + svg().getAttribute("width") + " " + svg().getAttribute("height"));
      assertThat(svg().getAttribute("role")).isEqualTo("group");
      assertThat(svg().getAttribute("aria-label")).isNotBlank();
      assertThat(scopes().stream().map(e -> e.getAttribute("data-for-scope")))
          .containsExactlyInAnyOrderElementsOf(
              run.scopes().stream().map(s -> Long.toString(s.scopeId())).toList());
      assertThat(scopes())
          .allSatisfy(
              e -> {
                assertThat(e.getTagName()).isEqualTo("g");
                assertThat(e.getAttribute("aria-label")).isNotBlank();
              });
      long inFolds =
          folded().stream()
              .mapToLong(b -> Long.parseLong(label(b).replaceAll("(?s).*×", "")))
              .sum();
      assertThat(boxes().size() - folded().size() + inFolds).isEqualTo(run.tasks().count());
      assertThat(elements(div, e -> e.hasAttribute("data-scope-id"))).allMatch(boxes()::contains);
      for (var e : elements(div, e -> e.hasAttribute("data-step"))) {
        assertThat(
                e.getAttribute("class").equals("pin")
                    || List.of("cancels", "throws").contains(e.getAttribute("data-arrow")))
            .isTrue();
      }
      for (var b : boxes()) {
        assertThat(b.getTagName()).isEqualTo("g");
        assertThat(child(b, "title")).isNotNull();
        assertThat(child(b, "title").getTextContent()).endsWith(state(b));
        boolean neverStarted = state(b).equals("never started");
        assertThat(ofClass(b, "not-ended").stream().map(Element::getTextContent))
            .isEqualTo(neverStarted ? List.of() : List.of("not ended yet"));
      }
    }

    private void checkContainers() {
      var page = new Rect(0, 0, number(svg(), "width"), number(svg(), "height"));
      for (var scope : scopes()) {
        var parent = container(scope);
        assertThat((parent == null ? page : rect(parent)).holds(rect(scope))).isTrue();
        for (var other : scopes()) {
          if (scope != other && container(other) == parent) {
            assertThat(rect(scope).meets(rect(other))).as("sibling containers").isFalse();
          }
        }
      }
      var boxes = boxes();
      for (var box : boxes) {
        assertThat(rect(container(box)).holds(rect(box))).as("box in its scope").isTrue();
        for (var other : boxes) {
          if (box != other) assertThat(rect(box).meets(rect(other))).as("two boxes").isFalse();
        }
        for (var scope : scopes()) {
          if (container(scope) == container(box)) {
            assertThat(rect(scope).meets(rect(box))).as("box and child scope").isFalse();
          }
        }
      }
    }

    private void checkText() {
      for (var g : Stream.concat(scopes().stream(), boxes().stream()).toList()) {
        var in = rect(g);
        for (var e : g.children) {
          if (!e.tag.equals("text")) continue;
          var text = textRect(e);
          assertThat(text.x()).as(e.getTextContent()).isGreaterThanOrEqualTo(in.x() + 4 - EPS);
          assertThat(text.right()).isLessThanOrEqualTo(in.right() - 4 + EPS);
          assertThat(in.holds(text)).isTrue();
        }
      }
    }

    /** Header and arrow texts; those of a box are inside it, so its rectangle stands for them. */
    private List<Element> looseTexts() {
      return elements(
          div,
          e ->
              e.getTagName().equals("text")
                  && !ofClass(div, "pin").contains(e.parent)
                  && !boxes().contains(e.parent));
    }

    private void checkArrows() {
      var texts = looseTexts();
      for (var a : arrows()) {
        var home = rect(scope(home(a)));
        var from = end(a.from());
        var to = end(a.to());
        var first = a.points().get(0);
        var last = a.points().get(a.points().size() - 1);
        assertThat(from.onEdge(first[0], first[1])).as("start of %s", a.ends()).isTrue();
        if (to == null) {
          to =
              folded().stream()
                  .map(CauseDiagramTest::rect)
                  .filter(r -> r.onEdge(last[0], last[1]))
                  .findFirst()
                  .orElseThrow();
        }
        assertThat(to.onEdge(last[0], last[1])).as("end of %s", a.ends()).isTrue();
        for (var part : a.parts()) {
          assertThat(home.holds(part)).as("%s inside its scope", a.ends()).isTrue();
          for (var box : boxes()) {
            assertThat(rect(box).meets(part)).as("%s through a box", a.ends()).isFalse();
          }
          for (var scope : scopes()) {
            if (rect(scope).holds(home)) continue;
            assertThat(rect(scope).meets(part)).as("%s through a scope", a.ends()).isFalse();
          }
          for (var text : texts) {
            assertThat(textRect(text).meets(part))
                .as("%s through '%s'", a.ends(), text.getTextContent())
                .isFalse();
          }
        }
        for (var text : elements(a.element(), e -> e.getTagName().equals("text"))) {
          assertThat(home.holds(textRect(text))).as("word of %s", a.ends()).isTrue();
        }
      }
      for (var kind : Map.of("opens", "opens", "throws", "join() throws").entrySet()) {
        assertThat(arrows().stream().filter(a -> a.kind().equals(kind.getKey())))
            .allSatisfy(a -> assertThat(a.element().getTextContent()).isEqualTo(kind.getValue()));
      }
      for (var scope : run.scopes()) {
        var cancels =
            arrows().stream()
                .filter(a -> a.kind().equals("cancels") && home(a) == scope.scopeId())
                .toList();
        if (!cancels.isEmpty()) {
          assertThat(cancels.stream().map(a -> a.element().getTextContent()))
              .filteredOn(t -> !t.isEmpty())
              .containsExactly("cancels");
        }
      }
      for (int i = 0; i < texts.size(); i++) {
        for (int j = 0; j < i; j++) {
          assertThat(textRect(texts.get(i)).meets(textRect(texts.get(j)))).isFalse();
        }
      }
    }

    private void checkPins() {
      var pins = pins();
      assertThat(pins.stream().map(Pin::step))
          .containsExactlyInAnyOrderElementsOf(steps.stream().map(Step::number).toList());
      for (var pin : pins) {
        var step = steps.get(pin.step() - 1);
        assertThat(pin.element().getAttribute("aria-hidden")).isEqualTo("true");
        assertThat(child(pin.element(), "text").getTextContent()).isEqualTo("" + pin.step());
        assertThat(child(pin.element(), "circle").getAttribute("class"))
            .isEqualTo("tone-" + RunWords.tone(step).name().toLowerCase(Locale.ROOT));
        assertThat(rect(scope(home(step))).holds(pin.box())).as("pin %d", pin.step()).isTrue();
        for (var other : pins) {
          if (pin == other) continue;
          assertThat(Math.hypot(pin.x() - other.x(), pin.y() - other.y()))
              .as("pins %d and %d", pin.step(), other.step())
              .isGreaterThanOrEqualTo(2 * pin.r());
        }
        for (var text : looseTexts()) {
          assertThat(textRect(text).meets(pin.box()))
              .as("pin %d over '%s'", pin.step(), text.getTextContent())
              .isFalse();
        }
        for (var box : boxes()) {
          assertThat(rect(box).meets(pin.box())).as("pin %d over a box", pin.step()).isFalse();
        }
        checkPlace(pin, step);
      }
    }

    private double toOtherBoxes(Pin pin, Element own) {
      return boxes().stream()
          .filter(b -> b != own)
          .mapToDouble(b -> rect(b).distance(pin.x(), pin.y()))
          .min()
          .orElse(Double.MAX_VALUE);
    }

    private void checkPlace(Pin pin, Step step) {
      switch (step.kind()) {
        case OPENED -> onHeader(pin, step.scopeId(), true);
        case CLOSED -> onHeader(pin, step.scopeId(), false);
        case OPENED_NESTED -> {
          if (step.causeTaskId() == -1) {
            onHeader(pin, step.scopeId(), true);
          } else {
            var opens =
                arrows().stream()
                    .filter(a -> a.kind().equals("opens"))
                    .filter(a -> a.to().equals("scope:" + step.scopeId()))
                    .findFirst()
                    .orElseThrow();
            onArrow(pin, opens);
          }
        }
        case FAILED, IGNORED_CANCEL, SET_TIME -> {
          var own = box(step.scopeId(), step.taskId());
          double distance = rect(own).distance(pin.x(), pin.y());
          assertThat(distance).isLessThanOrEqualTo(pin.r() + 4).isLessThan(toOtherBoxes(pin, own));
        }
        case RETHROWN -> onArrow(pin, arrow("throws", step.number()));
        case CANCELLED -> {
          if (arrows().stream()
              .anyMatch(a -> a.step().equals("" + step.number()) && a.kind().equals("cancels"))) {
            onArrow(pin, arrow("cancels", step.number()));
          } else {
            onHeader(pin, step.scopeId(), false);
          }
        }
      }
    }

    private void onArrow(Pin pin, Arrow arrow) {
      assertThat(
              arrows().stream()
                  .filter(a -> a.kind().equals(arrow.kind()) && a.step().equals(arrow.step()))
                  .mapToDouble(a -> a.distance(pin.x(), pin.y()))
                  .min()
                  .orElseThrow())
          .isLessThanOrEqualTo(pin.r())
          .isLessThan(toOtherBoxes(pin, null));
    }

    private void onHeader(Pin pin, long scopeId, boolean left) {
      var r = rect(scope(scopeId));
      assertThat(pin.y() - r.y()).isLessThan(2 * pin.r());
      assertThat(left ? pin.x() - r.x() : r.right() - pin.x())
          .isLessThan(left || steps.get(pin.step() - 1).kind() == StepKind.CLOSED ? 24 : 50);
    }
  }

  private static SlowCancel.Context context() {
    return new SlowCancel.Context(T0.plusMillis(2000), Duration.ofMillis(100));
  }

  /** What {@code render} appends, after checking what it returns. */
  private static String render(Run run, SlowCancel.Context context, boolean drawn) {
    var steps = RunStory.of(run, context);
    var sb = new StringBuilder("before");
    assertThat(CauseDiagram.render(sb, run, steps, new RunWords(run, steps, context), context))
        .isEqualTo(drawn);
    assertThat(sb).startsWith("before");
    return sb.substring("before".length());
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
    var html = render(run, context, true);
    return new Drawing(run, RunStory.of(run, context), html, parse(html)).check();
  }

  private static Drawing draw(ScopeRecord... scopes) {
    return draw(run(scopes), context());
  }

  private static void drawsTheNote(ScopeRecord... scopes) {
    assertThat(render(run(scopes), context(), false)).isEqualTo(NOTE);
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

  /** One failure under fail-fast and the tasks it cancelled, all with fork points of their own. */
  private static ScopeRecord oneCancelsTheRest(Scope scope, int targets) {
    return scope
        .cancel(5, JOINER)
        .by(1)
        .of(
            tasks(
                Stream.concat(
                    Stream.of(failed(1, 5)),
                    LongStream.rangeClosed(2, targets + 1).mapToObj(i -> cancelledTask(i, 6)))));
  }

  // ── interface and markup ───────────────────────────────────────────────────

  @Test
  void boxesSitInsideTheirScopeAndNeverOverlap() {
    var drawing = draw(threeLevels());

    assertThat(drawing.scopes()).hasSize(7);
    assertThat(drawing.boxes()).hasSize(15);
  }

  @Test
  void theOutputDoesNotDependOnTheLocale() {
    var run = run(threeLevels());
    var before = Locale.getDefault();
    try {
      Locale.setDefault(Locale.ROOT);
      var expected = render(run, context(), true);
      Locale.setDefault(Locale.GERMANY);
      assertThat(render(run, context(), true)).isEqualTo(expected);
    } finally {
      Locale.setDefault(before);
    }
  }

  @Test
  void everyBoxCarriesItsIds() {
    var drawing = draw(threeLevels());

    assertThat(drawing.boxes())
        .allSatisfy(
            b -> {
              assertThat(b.getAttribute("class")).isEqualTo("box");
              assertThat(b.getAttribute("role")).isEqualTo("button");
              assertThat(b.getAttribute("tabindex")).isEqualTo("0");
              assertThat(b.hasAttribute("data-end-step")).isTrue();
            });
    var ids =
        drawing.boxes().stream()
            .map(b -> b.getAttribute("data-scope-id") + ":" + b.getAttribute("data-task-id"))
            .toList();
    assertThat(ids).doesNotHaveDuplicates();
    assertThat(ids).contains("1:1", "2:1", "3:1", "3:2");
    for (var scope : drawing.run().scopes()) {
      for (var task : scope.tasks()) {
        var container = Drawing.container(drawing.box(scope.scopeId(), task.taskId()));
        assertThat(container.getAttribute("data-for-scope")).isEqualTo("" + scope.scopeId());
      }
    }
  }

  @Test
  void noBoxEndsBeforeTheCancelThatStoppedItsTasks() {
    // Cancelled at 4 ms, the open recorded at 10 ms: 1 opens, 2 cancel, 3 close
    var drawing =
        draw(
            s(1).open(10)
                .cancel(4, TIMEOUT)
                .of(cancelledTask(1, 5), cancelledTask(2, 4), ok(3, 3)));

    assertThat(drawing.box(1, 1).getAttribute("data-end-step")).isEqualTo("3");
    assertThat(drawing.box(1, 2).getAttribute("data-end-step")).isEqualTo("2");
    assertThat(drawing.box(1, 3).getAttribute("data-end-step")).isEqualTo("1");
  }

  @Test
  void theEndStepIsTheFirstStepAtOrAfterTheEnd() {
    // 1 opened, 2 failed and 3 cancelled at 5, 4 closed at 1000
    var drawing =
        draw(
            s(1).cancel(5, JOINER)
                .by(2)
                .of(ok(1, 3), failed(2, 5), cancelledTask(3, 6), lateFork(4)));

    assertThat(drawing.steps()).hasSize(4);
    assertThat(drawing.box(1, 1).getAttribute("data-end-step")).isEqualTo("2");
    assertThat(drawing.box(1, 2).getAttribute("data-end-step")).isEqualTo("2");
    assertThat(drawing.box(1, 3).getAttribute("data-end-step")).isEqualTo("4");
    assertThat(drawing.box(1, 4).getAttribute("data-end-step")).isEqualTo("0");
  }

  @Test
  void aTaskThatEndsAfterTheLastStepTakesItsNumber() {
    var drawing = draw(s(1).close(null).of(ok(1, 7), running(2)));

    assertThat(drawing.box(1, 1).getAttribute("data-end-step")).isEqualTo("1");
    assertThat(drawing.box(1, 2).hasAttribute("data-end-step")).isFalse();
  }

  // ── scopes ─────────────────────────────────────────────────────────────────

  @Test
  void theHeaderNamesTheScopeItsJoinerAndItsVerdict() {
    var drawing =
        draw(
            s(1).name("order").joiner(AWAIT_ALL).of(ok(1, 5)),
            s(2).name("order").under(1, 1).open(2).close(4).of(),
            s(3).name("pay").joiner(CUSTOM).under(1, 1).open(5).close(null).of());

    assertThat(drawing.header(1))
        .containsExactly("order (1)", "awaitAllSuccessfulOrThrow · succeeded");
    assertThat(drawing.header(2)).containsExactly("order (2)", "succeeded");
    assertThat(drawing.header(3)).containsExactly("pay", "com.acme.MyJoiner · unfinished");
    assertThat(drawing.scope(2).getAttribute("aria-label")).isEqualTo("order (2), succeeded");
    assertThat(drawing.svg().getAttribute("aria-label")).contains("order (1)");
  }

  @Test
  void anOwnersCancelSaysHow() {
    assertThat(draw(s(1).cancel(5, INTERRUPTED).of(cancelledTask(1, 6))).header(1))
        .containsExactly("s1", "cancelled", CancelCause.OWNER_INTERRUPTED_TEXT);
    assertThat(draw(s(1).cancel(5, CLOSE).of(cancelledTask(1, 6))).header(1))
        .containsExactly("s1", "cancelled", CancelCause.CLOSE_TEXT);
    assertThat(draw(s(1).cancel(5, TIMEOUT).of(cancelledTask(1, 6))).header(1))
        .containsExactly("s1", "timed out");
  }

  @Test
  void theOutlineFollowsTheVerdict() {
    assertThat(outline(s(1).of(ok(1, 5)))).isEqualTo("neutral");
    assertThat(outline(s(1).joiner(AWAIT_ALL).of(failed(1, 5)))).isEqualTo("failed");
    assertThat(outline(s(1).joiner("Joiner.allUntil").of(failed(1, 5)))).isEqualTo("failed");
    assertThat(outline(s(1).of(failed(1, 5)))).isEqualTo("failed");
    assertThat(outline(s(1).cancel(5, TIMEOUT).of(cancelledTask(1, 6)))).isEqualTo("cancelled");
    assertThat(outline(s(1).cancel(5, CLOSE).of(cancelledTask(1, 6)))).isEqualTo("cancelled");
    assertThat(outline(s(1).of(cancelledTask(1, 6)))).isEqualTo("cancelled");
    assertThat(outline(s(1).close(null).of())).isEqualTo("unknown");
  }

  private static String outline(ScopeRecord scope) {
    return child(draw(scope).scope(1), "rect").getAttribute("class");
  }

  @Test
  void levelsAlternateBetweenRowsAndColumns() {
    var drawing = draw(threeLevels());

    var root = Stream.of(1, 2, 3, 4).map(t -> rect(drawing.box(1, t))).toList();
    assertThat(root).extracting(Rect::y).containsOnly(root.get(0).y());
    assertThat(root).extracting(Rect::x).isSorted();
    var nested = Stream.of(1, 2, 3).map(t -> rect(drawing.box(2, t))).toList();
    assertThat(nested).extracting(Rect::x).containsOnly(nested.get(0).x());
    assertThat(nested).extracting(Rect::y).isSorted();
    var deepest = Stream.of(1, 2).map(t -> rect(drawing.box(3, t))).toList();
    assertThat(deepest).extracting(Rect::y).containsOnly(deepest.get(0).y());

    assertThat(rect(drawing.scope(2)).y()).isGreaterThan(root.get(1).bottom());
    assertThat(rect(drawing.scope(3)).x()).isGreaterThan(nested.get(1).right());
    // two scopes of one task, in the order it opened them
    assertThat(rect(drawing.scope(5)).y()).isGreaterThan(rect(drawing.scope(4)).bottom());
    assertThat(rect(drawing.scope(7)).y()).isGreaterThan(rect(drawing.scope(6)).bottom());
  }

  @Test
  void aScopeWithNoRecordedOpenerIsDrawnAfterTheTasksWithNoArrow() {
    var drawing =
        draw(
            s(1).of(ok(1, 5), ok(2, 6)),
            s(2).under(1, 9).open(2).close(4).of(ok(1, 3), ok(2, 3)),
            s(3).under(2, 9).open(2).close(4).of(ok(1, 3)));

    assertThat(drawing.arrows()).isEmpty();
    assertThat(rect(drawing.scope(2)).x()).isGreaterThan(rect(drawing.box(1, 2)).right());
    assertThat(rect(drawing.scope(3)).y()).isGreaterThan(rect(drawing.box(2, 2)).bottom());
  }

  @Test
  void aScopeWithNoTasksIsAnEmptyContainer() {
    var drawing = draw(s(1).of());

    assertThat(drawing.scopes()).hasSize(1);
    assertThat(drawing.boxes()).isEmpty();
  }

  // ── task states ────────────────────────────────────────────────────────────

  @Test
  void aTaskThatKeptRunning() {
    var drawing =
        draw(
            s(1).cancel(5, JOINER)
                .by(1)
                .of(failed(1, 5), cancelledTask(2, 255), ok(3, 305), failed(4, 405)));

    assertThat(drawing.state(1, 2)).isEqualTo("kept running 250.00ms");
    assertThat(drawing.state(1, 3)).isEqualTo("kept running 300.00ms");
    assertThat(drawing.state(1, 4)).isEqualTo("kept running 400.00ms");
    assertThat(boxOutline(drawing, 2)).isEqualTo("ignored");
    // it was cancelled all the same
    assertThat(drawing.arrows("cancels")).containsExactly("task:1:1 -> task:1:2");
  }

  @Test
  void aTaskStillRunningAtTheEndOfTheRecording() {
    var drawing = draw(s(1).close(null).cancel(500, TIMEOUT).of(running(1)));

    assertThat(drawing.state(1, 1)).isEqualTo("kept running at least 1.500s");
    assertThat(boxOutline(drawing, 1)).isEqualTo("ignored");
  }

  @Test
  void aTaskThatOnlyWaitedOnASlowOneIsNotSaidToKeepRunning() {
    var drawing =
        draw(
            s(1).cancel(5, TIMEOUT).of(cancelledTask(1, 400)),
            s(2).under(1, 1).open(2).cancel(6, INTERRUPTED).close(390).of(cancelledTask(1, 380)));

    assertThat(drawing.state(1, 1)).isEqualTo("cancelled");
    assertThat(drawing.state(2, 1)).isEqualTo("kept running 374.00ms");
  }

  @Test
  void aTaskThatNeverStarted() {
    var drawing = draw(s(1).cancel(5, JOINER).by(1).of(failed(1, 5), lateFork(2)));

    assertThat(drawing.state(1, 2)).isEqualTo("never started");
    assertThat(boxOutline(drawing, 2)).isEqualTo("unknown");
    assertThat(drawing.arrows("cancels")).isEmpty();
  }

  @Test
  void aTaskWithNoEnd() {
    var drawing = draw(s(1).of(running(1)));

    assertThat(drawing.state(1, 1)).isEqualTo("no end recorded");
    assertThat(boxOutline(drawing, 1)).isEqualTo("unknown");
  }

  @Test
  void rootCauseBoxIsTheNestedTask() {
    var drawing = draw(threeLevels());

    assertThat(drawing.state(3, 1)).isEqualTo("failed (root cause)");
    assertThat(drawing.boxes().stream().map(Drawing::state))
        .filteredOn("failed (root cause)"::equals)
        .hasSize(1);
    assertThat(child(drawing.box(3, 1), "rect").getAttribute("class")).isEqualTo("failed");
  }

  @Test
  void noRootCauseInARunThatDidNotFail() {
    // the failure is RunFacts.rootCause in both, but neither run failed
    var closed = s(1).cancel(9, CLOSE).of(failed(1, 5), cancelledTask(2, 10));
    var unfinished = s(1).close(null).of(failed(1, 5));
    for (var scope : List.of(closed, unfinished)) {
      assertThat(RunFacts.rootCause(run(scope))).isPresent();
      assertThat(draw(scope).state(1, 1)).isEqualTo("failed");
    }
  }

  @Test
  void aTimedOutAllUntilNamesItsRootCause() {
    var scope =
        s(1).joiner("Joiner.allUntil").cancel(9, TIMEOUT).of(failed(1, 5), cancelledTask(2, 10));

    assertThat(draw(scope).state(1, 1)).isEqualTo("failed (root cause)");
  }

  @Test
  void aTaskThatRethrew() {
    var drawing = draw(threeLevels());

    assertThat(drawing.state(1, 2)).isEqualTo("failed (rethrown)");
    assertThat(drawing.state(2, 2)).isEqualTo("failed (rethrown)");
    assertThat(boxOutline(drawing, 2)).isEqualTo("failed");
  }

  @Test
  void aRethrowAfterTheCancelSaysRethrown() {
    var drawing =
        draw(
            s(1).cancel(5, JOINER).by(1).of(failed(1, 5), failed(2, 20)),
            s(2).joiner(AWAIT_ALL).under(1, 2).open(2).close(15).of(failed(1, 10)));

    assertThat(RunFacts.afterCancel(drawing.run().root(), drawing.run().root().tasks().get(1)))
        .isTrue();
    assertThat(drawing.state(1, 2)).isEqualTo("failed (rethrown)");
  }

  @Test
  void aFailureAfterTheCancel() {
    var drawing = draw(s(1).cancel(5, JOINER).by(1).of(failed(1, 5), failed(2, 8)));

    assertThat(drawing.state(1, 2)).isEqualTo("failed after the cancel");
    assertThat(boxOutline(drawing, 2)).isEqualTo("failed");
  }

  @Test
  void anotherFailure() {
    var drawing = draw(s(1).joiner("Joiner.allUntil").of(failed(1, 5), failed(2, 8)));

    assertThat(drawing.state(1, 1)).isEqualTo("failed (root cause)");
    assertThat(drawing.state(1, 2)).isEqualTo("failed");
    assertThat(boxOutline(drawing, 2)).isEqualTo("failed");
  }

  @Test
  void aTaskCancelledByAnother() {
    var drawing = draw(oneCancelsTheRest(s(1), 1));

    assertThat(drawing.state(1, 2)).isEqualTo("cancelled ← #1");
    assertThat(boxOutline(drawing, 2)).isEqualTo("cancelled");
  }

  @Test
  void aCancelledTask() {
    var drawing = draw(s(1).cancel(5, TIMEOUT).of(cancelledTask(1, 6)));

    assertThat(drawing.state(1, 1)).isEqualTo("cancelled");
    assertThat(boxOutline(drawing, 1)).isEqualTo("cancelled");
  }

  @Test
  void aSuccessAfterTheCancel() {
    var drawing = draw(s(1).cancel(5, JOINER).by(1).of(failed(1, 5), ok(2, 8)));

    assertThat(drawing.state(1, 2)).isEqualTo("success after the cancel");
    assertThat(boxOutline(drawing, 2)).isEqualTo("success");
  }

  @Test
  void theTaskThatFinishedLast() {
    var drawing = draw(s(1).of(ok(1, 5), ok(2, 8)));

    assertThat(drawing.state(1, 1)).isEqualTo("success");
    assertThat(drawing.state(1, 2)).isEqualTo("success, finished last");
    assertThat(boxOutline(drawing, 1)).isEqualTo("success");
    assertThat(boxOutline(drawing, 2)).isEqualTo("critical");
  }

  @Test
  void aSuccessThatNothingWaitedFor() {
    assertThat(draw(s(1).of(ok(1, 5))).state(1, 1)).isEqualTo("success");
    assertThat(draw(s(1).joiner(ANY).of(ok(1, 5), ok(2, 8))).state(1, 2)).isEqualTo("success");
  }

  private static String boxOutline(Drawing drawing, long taskId) {
    return child(drawing.box(1, taskId), "rect").getAttribute("class");
  }

  @Test
  void aBoxNamesItsNumberOnce() {
    var drawing =
        draw(
            s(1).of(
                    named(ok(1, 5), "com.acme.Order#load:12"),
                    named(ok(2, 5), "com.acme.Order#load:12"),
                    named(ok(3, 5), null),
                    named(ok(4, 6), "order #12")));

    assertThat(drawing.boxes().stream().map(Drawing::label))
        .containsExactly("#1 load:12", "#2 load:12", "task #3", "#4 order #12");
    assertThat(drawing.boxes().stream().map(b -> child(b, "title").getTextContent()))
        .containsExactly(
            "#1 com.acme.Order#load:12: success",
            "#2 com.acme.Order#load:12: success",
            "#3: success",
            "#4 order #12: success, finished last");
  }

  // ── arrows ─────────────────────────────────────────────────────────────────

  @Test
  void arrowsJoinTheRightBoxes() {
    // every scope has one name and every task one label
    var named =
        Arrays.stream(threeLevels())
            .map(
                s ->
                    new ScopeRecord(
                        s.scopeId(),
                        "same",
                        "main",
                        1L,
                        s.openTime(),
                        s.closeTime(),
                        s.tasks().stream().map(t -> named(t, "same")).toList(),
                        s.parent(),
                        s.cancelTime(),
                        s.cancelThreadId(),
                        s.joiner(),
                        s.cancelCause()))
            .toArray(ScopeRecord[]::new);

    var drawing = draw(named);

    assertThat(drawing.arrows("opens"))
        .containsExactlyInAnyOrder(
            "task:1:2 -> scope:2",
            "task:2:2 -> scope:3",
            "task:1:3 -> scope:4",
            "task:1:3 -> scope:5",
            "task:2:1 -> scope:6",
            "task:2:1 -> scope:7");
    assertThat(drawing.arrows("cancels"))
        .containsExactlyInAnyOrder(
            "task:1:2 -> task:1:3",
            "task:1:2 -> task:1:4",
            "task:2:2 -> task:2:1",
            "task:2:2 -> task:2:3",
            "task:3:1 -> task:3:2");
    assertThat(drawing.arrows("throws"))
        .containsExactlyInAnyOrder("scope:2 -> task:1:2", "scope:3 -> task:2:2");
  }

  @Test
  void theThrowComesFromTheScopeThatFailedAmongSeveral() {
    for (int which : new int[] {2, 3, 4}) {
      var scopes = new ArrayList<ScopeRecord>();
      scopes.add(s(1).joiner(AWAIT_ALL).of(failed(1, 90)));
      for (int id = 2; id <= 4; id++) {
        scopes.add(
            s(id)
                .joiner(AWAIT_ALL)
                .under(1, 1)
                .open(id * 10)
                .close(id * 10 + 5)
                .of(id == which ? failed(1, id * 10 + 2) : ok(1, id * 10 + 2)));
      }
      // the same one level down, where the scopes are to the right of the task
      var deeper = new ArrayList<ScopeRecord>();
      deeper.add(s(9).joiner(AWAIT_ALL).of(failed(7, 95)));
      for (var scope : scopes) {
        deeper.add(
            scope.scopeId() == 1
                ? s(1).joiner(AWAIT_ALL).under(9, 7).close(92).of(failed(1, 90))
                : scope);
      }

      assertThat(draw(scopes.toArray(ScopeRecord[]::new)).arrows("throws"))
          .containsExactly("scope:" + which + " -> task:1:1");
      assertThat(draw(deeper.toArray(ScopeRecord[]::new)).arrows("throws"))
          .containsExactlyInAnyOrder("scope:1 -> task:9:7", "scope:" + which + " -> task:1:1");
    }
  }

  @Test
  void noThrowArrowWhenUnknown() {
    // the parent task was cancelled, so nothing shows what the custom joiner's join() did
    var drawing =
        draw(
            s(1).cancel(30, TIMEOUT).of(cancelledTask(1, 31)),
            s(2).joiner(CUSTOM).under(1, 1).open(2).close(20).of(failed(1, 10)));

    assertThat(JoinThrow.of(drawing.run(), drawing.run().scopes().get(1)))
        .isEqualTo(JoinThrow.UNKNOWN);
    assertThat(drawing.arrows("throws")).isEmpty();
    assertThat(drawing.arrows("opens")).containsExactly("task:1:1 -> scope:2");
  }

  @Test
  void noCancelArrowWithoutAttribution() {
    for (var cause : List.of(TIMEOUT, INTERRUPTED, CLOSE, "a-later-cause")) {
      assertThat(draw(s(1).cancel(5, cause).by(1).of(failed(1, 5), cancelledTask(2, 6))).arrows())
          .as(cause)
          .isEmpty();
    }
    // the joiner's, but on a thread no task completed on
    assertThat(draw(s(1).cancel(5, JOINER).by(9).of(failed(1, 5), cancelledTask(2, 6))).arrows())
        .isEmpty();
    // no ScopeCancelled
    assertThat(draw(s(1).of(failed(1, 5), cancelledTask(2, 6))).arrows()).isEmpty();
    // cancelled before the scope was
    assertThat(draw(s(1).cancel(5, JOINER).by(1).of(failed(1, 5), cancelledTask(2, 4))).arrows())
        .isEmpty();
  }

  @Test
  void aForkThatNeverStartedCanBeTheSource() {
    var drawing = draw(s(1).cancel(12, JOINER).byOwner().of(cancelledTask(1, 13), lateFork(2)));

    assertThat(drawing.state(1, 2)).isEqualTo("never started");
    assertThat(drawing.arrows("cancels")).containsExactly("task:1:2 -> task:1:1");
  }

  @Test
  void aCancelledOpenerGetsNoArrowForIt() {
    var drawing =
        draw(
            s(1).cancel(5, JOINER).by(1).of(failed(1, 5), cancelledTask(2, 9)),
            s(2).under(1, 2).open(2).cancel(6, INTERRUPTED).close(8).of(cancelledTask(1, 7)));

    assertThat(drawing.arrows())
        .extracting(Arrow::kind)
        .containsExactlyInAnyOrder("opens", "cancels");
  }

  @Test
  void oneTaskCanCancelThirtyNine() {
    var row = draw(oneCancelsTheRest(s(1), 39));
    assertThat(row.arrows("cancels")).hasSize(39);

    var column =
        draw(s(9).of(failed(1, 990)), oneCancelsTheRest(s(1).under(9, 1).open(1).close(9), 38));
    assertThat(column.arrows("cancels")).hasSize(38);
  }

  @Test
  void cancelsGoAroundTheScopesOfTheirTargets() {
    for (int source : new int[] {1, 2, 3}) {
      for (boolean column : new boolean[] {false, true}) {
        var scopes = new ArrayList<ScopeRecord>();
        var tasks =
            tasks(
                IntStream.rangeClosed(1, 3)
                    .mapToObj(i -> i == source ? failed(i, 5) : cancelledTask(i, 9)));
        var scope = s(1).cancel(5, JOINER).by(source);
        if (column) {
          scopes.add(s(9).of(ok(1, 995)));
          scope.under(9, 1);
        }
        scopes.add(scope.of(tasks));
        for (int i = 1; i <= 3; i++) {
          scopes.add(s(10 + i).under(1, i).open(2).close(4).of(ok(1, 3)));
          scopes.add(s(20 + i).under(1, i).open(4).close(5).of(ok(1, 4)));
        }
        assertThat(draw(scopes.toArray(ScopeRecord[]::new)).arrows("cancels")).hasSize(2);
      }
    }
  }

  // ── step numbers ───────────────────────────────────────────────────────────

  @Test
  void theNumberOfOpenedIsAtTheRootsTopLeft() {
    var drawing = draw(s(1).of(ok(1, 5)));
    var pin = drawing.pin(drawing.step(StepKind.OPENED, 1));
    var root = rect(drawing.scope(1));

    assertThat(pin.x() - root.x()).isLessThan(2 * pin.r());
    assertThat(pin.y() - root.y()).isLessThan(2 * pin.r());
  }

  @Test
  void theNumberOfClosedIsAtTheRootsTopRight() {
    var drawing = draw(s(1).cancel(5, TIMEOUT).of(cancelledTask(1, 6)));
    var pin = drawing.pin(drawing.step(StepKind.CLOSED, 1));
    var root = rect(drawing.scope(1));

    assertThat(root.right() - pin.x()).isLessThan(2 * pin.r());
    assertThat(pin.y() - root.y()).isLessThan(2 * pin.r());
  }

  @Test
  void theNumberOfANestedOpenIsOnItsArrow() {
    var drawing = draw(threeLevels());

    for (long id = 2; id <= 7; id++) {
      long scopeId = id;
      var pin = drawing.pin(drawing.step(StepKind.OPENED_NESTED, id));
      var arrow =
          drawing.arrows().stream()
              .filter(a -> a.kind().equals("opens") && a.to().equals("scope:" + scopeId))
              .findFirst()
              .orElseThrow();
      assertThat(arrow.distance(pin.x(), pin.y())).isZero();
    }
  }

  @Test
  void theNumberOfANestedOpenWithNoOpenerIsOnTheContainer() {
    var drawing = draw(s(1).of(), s(2).under(1, 9).open(2).close(4).of());

    var pin = drawing.pin(drawing.step(StepKind.OPENED_NESTED, 2));
    assertThat(rect(drawing.scope(2)).holds(pin.box())).isTrue();
  }

  @Test
  void theNumbersOfATaskAreAtItsBox() {
    // 1:2 failed long after the cancel, so it has two
    var drawing = draw(s(1).cancel(5, JOINER).by(1).of(failed(1, 5), failed(2, 400), ok(3, 6)));

    var two =
        drawing.steps().stream()
            .filter(s -> s.taskId() == 2)
            .peek(
                s -> {
                  var pin = drawing.pin(s);
                  assertThat(rect(drawing.box(1, 2)).distance(pin.x(), pin.y()))
                      .isLessThanOrEqualTo(pin.r() + 4);
                })
            .map(Step::kind)
            .toList();
    assertThat(two).containsExactly(StepKind.FAILED, StepKind.IGNORED_CANCEL);
  }

  @Test
  void theNumberOfARethrowIsOnItsArrow() {
    var drawing = draw(threeLevels());

    for (long id : new long[] {1, 2}) {
      var step = drawing.step(StepKind.RETHROWN, id);
      var pin = drawing.pin(step);
      assertThat(drawing.arrow("throws", step.number()).distance(pin.x(), pin.y())).isZero();
    }
  }

  @Test
  void theNumberOfACancelIsOnItsArrows() {
    var drawing = draw(oneCancelsTheRest(s(1), 3));
    var step = drawing.step(StepKind.CANCELLED, 1);
    var pin = drawing.pin(step);

    assertThat(drawing.arrows()).allMatch(a -> a.step().equals("" + step.number()));
    assertThat(drawing.arrows()).anyMatch(a -> a.distance(pin.x(), pin.y()) == 0);
  }

  @Test
  void theNumberOfACancelWithNoArrowIsOnTheContainer() {
    for (var scope :
        List.of(
            s(1).cancel(5, TIMEOUT).of(cancelledTask(1, 6)),
            s(1).cancel(5, INTERRUPTED).of(cancelledTask(1, 6)),
            s(1).cancel(5, CLOSE).of(cancelledTask(1, 6)),
            s(1).cancel(5, "a-later-cause").of(cancelledTask(1, 6)),
            s(1).cancel(5, JOINER).of(cancelledTask(1, 6)),
            s(1).cancel(5, JOINER).by(1).of(failed(1, 5)))) {
      var drawing = draw(scope);
      var pin = drawing.pin(drawing.step(StepKind.CANCELLED, 1));

      assertThat(pin.y() - rect(drawing.scope(1)).y()).isLessThan(2 * pin.r());
    }
  }

  @Test
  void theNumberOfTheSetterIsAtItsBox() {
    var drawing = draw(s(1).of(ok(1, 5), ok(2, 8)));
    var pin = drawing.pin(drawing.step(StepKind.SET_TIME, 1));

    assertThat(rect(drawing.box(1, 2)).distance(pin.x(), pin.y())).isLessThan(pin.r() + 4);
  }

  @Test
  void everyStepHasOneNumber() throws Exception {
    // Drawing.check() compares pins and steps
    assertThat(everyRecordedRun()).isNotEmpty();
  }

  @Test
  void numbersDoNotCoverEachOther() throws Exception {
    for (var drawing : everyRecordedRun()) {
      var pins = drawing.pins();
      for (var a : pins) {
        for (var b : pins) {
          if (a != b) assertThat(Math.hypot(a.x() - b.x(), a.y() - b.y())).isGreaterThan(2 * a.r());
        }
      }
    }
    draw(threeLevels());
  }

  // ── folding ────────────────────────────────────────────────────────────────

  @Test
  void equalForksFoldIntoOneBox() {
    var tasks = new ArrayList<TaskRecord>();
    for (long id = 1; id <= 500; id++) {
      tasks.add(
          named(at(id == 7 ? failed(id, 5) : cancelledTask(id, 6), LOAD), "Checkout#load:12"));
    }

    var drawing = draw(s(1).joiner(AWAIT_ALL).cancel(5, JOINER).by(7).of(tasks(tasks.stream())));

    assertThat(drawing.boxes()).hasSize(2);
    // where its first task would be
    assertThat(Drawing.label(drawing.boxes().get(0))).isEqualTo("load:12 ×499");
    assertThat(Drawing.state(drawing.boxes().get(0))).isEqualTo("cancelled ← #7");
    assertThat(Drawing.label(drawing.boxes().get(1))).isEqualTo("#7 load:12");
    assertThat(drawing.arrows("cancels")).hasSize(1);
  }

  @Test
  void aFoldedBoxCarriesNone() {
    var drawing =
        draw(s(1).of(tasks(LongStream.rangeClosed(1, 8).mapToObj(CauseDiagramTest::load))));

    assertThat(drawing.folded()).hasSize(1);
    var fold = drawing.folded().get(0);
    assertThat(fold.getAttribute("class")).isEqualTo("box folded");
    assertThat(List.of("data-scope-id", "data-task-id", "role", "tabindex"))
        .noneMatch(fold::hasAttribute);
    // the largest: task 7 ends at 17, before the setter at 18
    assertThat(fold.getAttribute("data-end-step")).isEqualTo("2");
  }

  /** A success forked at {@code LOAD}, ending at 10 + id ms. */
  private static TaskRecord load(long id) {
    return at(named(ok(id, 10 + (int) id), "Checkout#load:12"), LOAD);
  }

  @Test
  void aFoldWithATaskThatHasNoEndHasNoEndStep() {
    var drawing =
        draw(
            s(1).close(null)
                .of(
                    tasks(
                        LongStream.rangeClosed(1, 7)
                            .mapToObj(i -> at(named(running(i), "x"), LOAD)))));

    assertThat(drawing.boxes()).hasSize(1);
    assertThat(drawing.folded().get(0).hasAttribute("data-end-step")).isFalse();
  }

  @Test
  void aFoldEndsWithTheLastOfItsTasks() {
    // 1..7 end at 11..17, around the step of a scope that 8 opens at 14
    var tasks = new ArrayList<TaskRecord>();
    for (long id = 1; id <= 7; id++) tasks.add(load(id));
    tasks.add(at(ok(8, 100), PAY));

    var drawing = draw(s(1).of(tasks(tasks.stream())), s(2).under(1, 8).open(14).close(90).of());

    assertThat(drawing.step(StepKind.OPENED_NESTED, 2).number()).isEqualTo(2);
    assertThat(drawing.step(StepKind.SET_TIME, 1).number()).isEqualTo(3);
    assertThat(drawing.folded()).hasSize(1);
    assertThat(drawing.folded().get(0).getAttribute("data-end-step")).isEqualTo("3");
  }

  @Test
  void tasksOfOneColourButTwoStatesDoNotFold() {
    // cancelled before and after the scope was, then success before and after it
    var tasks = new ArrayList<TaskRecord>();
    for (long id = 1; id <= 2; id++) tasks.add(at(cancelledTask(id, 10), LOAD));
    for (long id = 3; id <= 4; id++) tasks.add(at(cancelledTask(id, 30), LOAD));
    for (long id = 5; id <= 6; id++) tasks.add(at(ok(id, 10), PAY));
    for (long id = 7; id <= 8; id++) tasks.add(at(ok(id, 30), PAY));
    tasks.add(failed(9, 20));

    var drawing = draw(s(1).cancel(20, JOINER).by(9).of(tasks(tasks.stream())));

    assertThat(drawing.folded().stream().map(Drawing::state))
        .containsExactly("cancelled", "cancelled ← #9", "success", "success after the cancel");
  }

  @Test
  void theCancellingTaskDoesNotFold() {
    // 2 cancelled the scope in its onFork and has no step of its own; 3..9 were forked afterwards,
    // so all eight never started
    var tasks = new ArrayList<TaskRecord>();
    tasks.add(at(cancelledTask(1, 13), PAY));
    tasks.add(at(lateFork(2), LOAD));
    for (long id = 3; id <= 9; id++) {
      tasks.add(RepeatedScopeStatsTest.task(id, "t" + id, LOAD, 20, null, null));
    }

    var drawing = draw(s(1).cancel(12, JOINER).byOwner().of(tasks(tasks.stream())));

    assertThat(drawing.state(1, 2)).isEqualTo("never started");
    assertThat(drawing.arrows("cancels")).containsExactly("task:1:2 -> task:1:1");
    assertThat(drawing.folded().stream().map(Drawing::state)).containsExactly("never started");
  }

  @Test
  void aTaskThatOpenedAScopeDoesNotFold() {
    var run =
        run(
            s(1).of(tasks(LongStream.rangeClosed(1, 8).mapToObj(CauseDiagramTest::load))),
            s(2).under(1, 3).open(2).close(4).of());
    // without the step that names the opener, only its child keeps it out of the fold
    var steps =
        RunStory.of(run, context()).stream()
            .filter(s -> s.kind() != StepKind.OPENED_NESTED)
            .toList();
    var sb = new StringBuilder();

    CauseDiagram.render(sb, run, steps, new RunWords(run, steps, context()), context());

    var drawing = new Drawing(run, steps, sb.toString(), parse(sb.toString()));
    assertThat(Drawing.label(drawing.box(1, 3))).isEqualTo("#3 load:12");
  }

  @Test
  void sixTasksDoNotFold() {
    assertThat(
            draw(s(1).of(tasks(LongStream.rangeClosed(1, 6).mapToObj(CauseDiagramTest::load))))
                .folded())
        .isEmpty();
  }

  @Test
  void onlyEqualTasksFold() {
    // 1..3 ran before the cancel, 4 made it, 5..7 were cancelled, 8 is alone at its line, 9 opened
    // a scope
    var tasks = new ArrayList<TaskRecord>();
    for (long id = 1; id <= 3; id++) tasks.add(at(ok(id, 4), LOAD));
    tasks.add(at(failed(4, 20), LOAD));
    for (long id = 5; id <= 7; id++) tasks.add(at(cancelledTask(id, 21), LOAD));
    tasks.add(at(cancelledTask(8, 21), PAY));
    tasks.add(at(cancelledTask(9, 21), LOAD));

    var drawing =
        draw(
            s(1).cancel(20, JOINER).by(4).of(tasks(tasks.stream())),
            s(2).under(1, 9).open(5).close(9).of(ok(1, 6)));

    assertThat(drawing.boxes().stream().map(b -> Drawing.label(b) + "|" + Drawing.state(b)))
        .containsExactlyInAnyOrder(
            // names differ, so the call site as the repeated-scopes section has it
            "Checkout#load:12 ×3|success",
            "#4 t4|failed (root cause)",
            "Checkout#load:12 ×3|cancelled ← #4",
            "#8 t8|cancelled ← #4",
            "#9 t9|cancelled ← #4",
            "#1 t1|success");
    assertThat(drawing.arrows("cancels")).hasSize(3);
  }

  @Test
  void unnamedTasksFoldAsTask() {
    var drawing =
        draw(
            s(1).of(
                    tasks(
                        LongStream.rangeClosed(1, 7)
                            .mapToObj(i -> named(cancelledTask(i, 6), null)))));

    assertThat(Drawing.label(drawing.boxes().get(0))).isEqualTo("task ×7");
  }

  // ── limits ─────────────────────────────────────────────────────────────────

  @Test
  void tooManyBoxesDrawNoDiagram() {
    var forty = tasks(LongStream.rangeClosed(1, 40).mapToObj(i -> ok(i, 5)));
    var more = tasks(LongStream.rangeClosed(1, 41).mapToObj(i -> ok(i, 5)));

    assertThat(draw(s(1).of(forty)).boxes()).hasSize(40);
    drawsTheNote(s(1).of(more));
  }

  @Test
  void theBoxesOfAllScopesCountTogether() {
    var thirty = tasks(LongStream.rangeClosed(1, 30).mapToObj(i -> ok(i, 5)));
    var ten = tasks(LongStream.rangeClosed(1, 10).mapToObj(i -> ok(i, 5)));
    var eleven = tasks(LongStream.rangeClosed(1, 11).mapToObj(i -> ok(i, 5)));

    assertThat(draw(s(1).of(thirty), s(2).under(1, 1).open(2).close(4).of(ten)).boxes())
        .hasSize(40);
    drawsTheNote(s(1).of(thirty), s(2).under(1, 1).open(2).close(4).of(eleven));
  }

  /** A chain: each scope has one task, which opened the next. */
  private static ScopeRecord[] chain(int scopes) {
    return IntStream.rangeClosed(1, scopes)
        .mapToObj(
            i -> {
              var scope = s(i);
              if (i > 1) scope.under(i - 1, 1);
              return scope.of(ok(1, 900));
            })
        .toArray(ScopeRecord[]::new);
  }

  @Test
  void tooManyScopesDrawNoDiagram() {
    assertThat(draw(chain(40)).scopes()).hasSize(40);
    // no task is recorded, so there are no boxes to count
    var empty =
        IntStream.rangeClosed(1, 41)
            .mapToObj(i -> i == 1 ? s(1).of() : s(i).under(i - 1, 1).of())
            .toArray(ScopeRecord[]::new);
    drawsTheNote(empty);
    assertThat(draw(Arrays.copyOf(empty, 40)).scopes()).hasSize(40);
  }

  @Test
  void deepNestingDoesNotOverflow() {
    org.junit.jupiter.api.Assertions.assertTimeout(
        Duration.ofSeconds(10), () -> drawsTheNote(chain(10_000)));

    var wide = tasks(LongStream.rangeClosed(1, 10_000).mapToObj(i -> cancelledTask(i, 6)));
    org.junit.jupiter.api.Assertions.assertTimeout(
        Duration.ofSeconds(10), () -> drawsTheNote(s(1).cancel(5, TIMEOUT).of(wide)));
    var folds = tasks(LongStream.rangeClosed(1, 10_000).mapToObj(i -> at(lateFork(i), LOAD)));
    org.junit.jupiter.api.Assertions.assertTimeout(
        Duration.ofSeconds(10),
        () ->
            assertThat(draw(s(1).cancel(10, JOINER).byOwner().of(folds)).boxes().size())
                .isLessThan(4));
  }

  // ── long text and escaping ─────────────────────────────────────────────────

  @Test
  void longTextIsCutAndKeptWholeInATitle() {
    String longName = "order".repeat(40);
    var tasks = new ArrayList<TaskRecord>();
    tasks.add(named(ok(1, 6), longName));
    for (long id = 2; id <= 9; id++) tasks.add(named(ok(id, 5), longName + "x"));

    var drawing =
        draw(s(1).name(longName).joiner("com.acme." + longName).of(tasks(tasks.stream())));

    assertThat(Drawing.label(drawing.boxes().get(0))).startsWith("#1 order").endsWith("…");
    assertThat(Drawing.label(drawing.boxes().get(1))).startsWith("order").endsWith("… ×8");
    assertThat(child(drawing.box(1, 1), "title").getTextContent()).contains(longName);
    assertThat(drawing.header(1).get(0)).endsWith("…");
    assertThat(drawing.header(1).get(1)).startsWith("com.acme.order").endsWith("… · succeeded");
    assertThat(child(drawing.scope(1), "title").getTextContent())
        .contains(longName, "com.acme." + longName);
    assertThat(child(draw(s(1).of()).scope(1), "title")).isNull();
  }

  @Test
  void aSurrogatePairIsNotSplit() {
    for (int lead = 0; lead < 2; lead++) {
      String name = "x".repeat(lead) + "😀".repeat(200);
      var drawing = draw(s(1).name(name).joiner(name).of(named(ok(1, 5), name)));

      var shown = new ArrayList<>(drawing.header(1));
      shown.add(Drawing.label(drawing.box(1, 1)));
      assertThat(shown)
          .allSatisfy(
              t -> {
                assertThat(t).contains("😀…");
                assertThat(t.codePoints()).noneMatch(c -> c >= 0xD800 && c <= 0xDFFF);
              });
    }
  }

  @Test
  void aWideCharacterCountsTwice() {
    // Han, a Han beyond U+FFFF, hiragana, katakana with its long mark, Hangul, a Hangul jamo,
    // fullwidth, CJK punctuation, emoji and a symbol that a variation selector makes one
    for (String wide : List.of("注", "𠀋", "し", "ー", "결", "ᄒ", "Ａ", "。", "😀", "✅", "❤")) {
      var drawing = draw(s(1).of(named(ok(1, 5), wide.repeat(100))));

      // 27 characters: "#1 ", 11 wide ones and the …
      assertThat(Drawing.label(drawing.box(1, 1))).isEqualTo("#1 " + wide.repeat(11) + "…");
    }
    // digits, # and * are emoji to Unicode, and as narrow as any ASCII
    for (String narrow : List.of("é", "ж", "×", "7", "#", "*")) {
      var drawing = draw(s(1).of(named(ok(1, 5), narrow.repeat(100))));

      assertThat(Drawing.label(drawing.box(1, 1))).isEqualTo("#1 " + narrow.repeat(23) + "…");
    }
  }

  @Test
  void aWideNameWithFewCharactersIsStillCut() {
    // 15 characters would fit, their widths do not
    var drawing = draw(s(1).of(named(ok(1, 5), "注".repeat(15))));

    assertThat(Drawing.label(drawing.box(1, 1))).isEqualTo("#1 " + "注".repeat(11) + "…");
  }

  @Test
  void aScopeWidensForAWideNameBeforeCuttingIt() {
    String name = "注文".repeat(9);

    assertThat(draw(s(1).name(name).of(ok(1, 5))).header(1).get(0)).isEqualTo(name);
  }

  @Test
  void wideNamesStayInTheirBoxesAndHeaders() {
    for (String name : List.of("支払い処理", "ユーザー情報", "결제 처리", "😀🚀👩‍💻")) {
      for (int times : new int[] {1, 20}) {
        String text = name.repeat(times);
        var tasks = new ArrayList<TaskRecord>();
        tasks.add(named(ok(1, 6), text));
        for (long id = 2; id <= 9; id++) tasks.add(at(named(ok(id, 5), text), LOAD));

        var drawing = draw(s(1).name(text).joiner("com.acme." + text).of(tasks(tasks.stream())));

        // check() holds every header and box text to its rectangle, counting wide ones twice
        assertThat(drawing.boxes()).hasSize(2);
        assertThat(child(drawing.box(1, 1), "title").getTextContent()).contains(text);
      }
    }
  }

  @Test
  void aScopeWithOnlyItsJoinerCutHasATitle() {
    String joiner = "com.acme." + "Quorum".repeat(20);

    var drawing = draw(s(1).name("order").joiner(joiner).of(ok(1, 5)));

    assertThat(drawing.header(1).get(0)).isEqualTo("order");
    assertThat(drawing.header(1).get(1)).endsWith("… · succeeded");
    assertThat(child(drawing.scope(1), "title").getTextContent()).isEqualTo("order · " + joiner);
  }

  @Test
  void aStateIsNeverCut() {
    // a task id of five digits, and times up to 9999.999s and beyond
    var ids = draw(s(1).cancel(5, JOINER).by(99999).of(failed(99999, 5), cancelledTask(1, 6)));
    assertThat(ids.state(1, 1)).isEqualTo("cancelled ← #99999");
    double width = rect(ids.box(1, 1)).w();
    assertThat("kept running at least 9999.999s".length() * 0.6 * stateSize(ids))
        .isLessThanOrEqualTo(width - 8);

    var run = run(s(1).close(null).cancel(5, TIMEOUT).of(running(1)));
    var weeks =
        new SlowCancel.Context(T0.plusMillis(5).plusSeconds(9_999_999), Duration.ofMillis(100));
    assertThat(draw(run, weeks).state(1, 1)).isEqualTo("kept running at least 9999999.000s");
  }

  private static double stateSize(Drawing drawing) {
    return CSS.pixels("font-size", path(ofClass(drawing.div(), "state").get(0)));
  }

  @Test
  void labelsAndTitlesAreEscaped() {
    String bad = "<b>&\"'";
    var site = new CallSite("com.acme.C" + bad, bad, 3);
    var tasks = new ArrayList<TaskRecord>();
    for (long id = 1; id <= 8; id++) tasks.add(at(named(cancelledTask(id, 9), bad + id), site));
    tasks.add(named(failed(9, 5), bad));

    var drawing =
        draw(
            s(1).name(bad).joiner(bad).cancel(5, JOINER).by(9).of(tasks(tasks.stream())),
            s(2).name(bad + "y".repeat(90)).joiner(bad).under(1, 9).open(2).close(4).of());

    assertThat(drawing.html()).doesNotContain("<b>", "&\"").contains("&lt;b&gt;&amp;&quot;");
    assertThat(drawing.header(1)).containsExactly(bad, bad + " · task failed");
    assertThat(drawing.scope(1).getAttribute("aria-label")).isEqualTo(bad + ", task failed");
    assertThat(Drawing.label(drawing.folded().get(0))).contains(bad).endsWith("×8");
    assertThat(Drawing.label(drawing.box(1, 9))).isEqualTo("#9 " + bad);
    assertThat(child(drawing.box(1, 9), "title").getTextContent()).contains(bad);
    assertThat(child(drawing.scope(2), "title").getTextContent()).contains(bad);
  }

  @Test
  void charactersXmlDoesNotAllowAreReplaced() {
    var drawing = draw(s(1).name("a\u0000b").joiner("c\uD83D").of(named(ok(1, 5), "d\u001be")));

    assertThat(drawing.header(1)).containsExactly("a\uFFFDb", "c\uFFFD · succeeded");
    assertThat(Drawing.label(drawing.box(1, 1))).isEqualTo("#1 d\uFFFDe");
  }

  // ── missing events and recordings ──────────────────────────────────────────

  @Test
  void missingEventsLeaveThingsOut() {
    var noFork = new TaskRecord(3, null, null, -1, null, T0.plusMillis(7), null);
    var noCompletion =
        new TaskRecord(4, "t4", null, -1, T0, null, new TaskOutcome.Failed(null, null, null));
    var bare =
        new ScopeRecord(1, null, null, -1, T0, null, List.of(noFork, noCompletion), null, null);

    var drawing =
        draw(
            bare,
            s(2).name(" ")
                .joiner(" ")
                .under(1, 4)
                .open(3)
                .close(null)
                .cancel(5, JOINER)
                .of(running(1)),
            s(3).under(1, 8).open(3).close(null).of());

    assertThat(drawing.state(1, 3)).isEqualTo("no end recorded");
    assertThat(drawing.state(1, 4)).isEqualTo("failed");
    assertThat(drawing.header(1)).containsExactly("scope #1", "unfinished");
    assertThat(drawing.header(2)).containsExactly("scope #2", "unfinished");
    assertThat(drawing.arrows()).extracting(Arrow::ends).containsExactly("task:1:4 -> scope:2");
  }

  /** The drawings of every recorded run small enough for one; each has been checked. */
  private static List<Drawing> everyRecordedRun() throws Exception {
    var drawings = new ArrayList<Drawing>();
    var directory = TestRecordings.resource("recordings/v0.2.0-nested-and-failed.jfr").getParent();
    try (var list = Files.list(directory)) {
      for (var file : list.filter(f -> f.toString().endsWith(".jfr")).sorted().toList()) {
        var model = JfrParser.parse(file);
        var context = SlowCancel.Context.of(model);
        for (var run : Run.of(model)) {
          var steps = RunStory.of(run, context);
          var sb = new StringBuilder();
          if (CauseDiagram.render(sb, run, steps, new RunWords(run, steps, context), context)) {
            drawings.add(draw(run, context));
          } else {
            assertThat(sb.toString()).isEqualTo(NOTE);
          }
        }
      }
    }
    return drawings;
  }

  @Test
  void anOldRecordingShowsWhatItHolds() throws Exception {
    var model = JfrParser.parse(TestRecordings.resource("recordings/v0.2.0-nested-and-failed.jfr"));

    for (var run : Run.of(model)) {
      var drawing = draw(run, SlowCancel.Context.of(model));
      assertThat(drawing.arrows("cancels")).isEmpty();
      for (var scope : run.scopes()) {
        assertThat(drawing.header(scope.scopeId()))
            .containsExactly(
                new RunWords(run, drawing.steps(), context()).scopeName(scope),
                RunWords.verdict(RunVerdict.of(run, scope)));
      }
    }
  }

  // ── themes and accessibility ───────────────────────────────────────────────

  @Test
  void theArrowheadsAreHiddenButNotFromTheMarkers() {
    var defs = parse(CauseDiagram.DEFS);

    assertThat(defs.getTagName()).isEqualTo("svg");
    assertThat(defs.getAttribute("width")).isEqualTo("0");
    assertThat(defs.getAttribute("height")).isEqualTo("0");
    assertThat(CauseDiagram.DEFS).doesNotContain("fill=", "stroke=", "style=", "display");
    var ids =
        elements(defs, e -> e.hasAttribute("id")).stream().map(e -> e.getAttribute("id")).toList();
    assertThat(ids).isNotEmpty().allMatch(id -> id.startsWith("cause-"));
    var used = new HashSet<String>();
    for (var a : draw(threeLevels()).arrows()) {
      used.add(child(a.element(), "path").getAttribute("marker-end"));
    }
    assertThat(used)
        .containsExactlyInAnyOrderElementsOf(ids.stream().map(id -> "url(#" + id + ")").toList());
  }

  @Test
  void aPendingBoxSaysNotEndedYet() {
    var css = CauseDiagram.STYLESHEET.replaceAll("\\s+", " ");

    assertThat(css)
        .contains(".cause .not-ended { display: none; }")
        .contains(".cause .pending .not-ended { display: inline; }")
        .contains(".cause .pending .state { display: none; }");
    assertThat(CauseDiagram.STYLESHEET).doesNotContain("<");
  }

  /** The size, the anchor and the corners of an element, by the stylesheet. */
  private static String shape(Element e) {
    if (e.tag.equals("rect")) return "rx " + CSS.pixels("rx", path(e));
    return CSS.pixels("font-size", path(e)) + " " + CSS.value("text-anchor", "start", path(e));
  }

  private static Set<String> shapes(Drawing drawing, String cls) {
    var found = ofClass(drawing.div(), cls).stream().map(CauseDiagramTest::shape);
    return new HashSet<>(found.toList());
  }

  /** The sizes are those the widths are worked out with (#422). */
  @Test
  void theStylesheetHasTheSizesAnchorsAndCorners() {
    double large = CauseDiagram.LABEL_FONT;
    double small = CauseDiagram.SMALL_FONT;
    var folded = tasks(LongStream.rangeClosed(1, 8).mapToObj(i -> ok(i, 5)));
    for (var drawing :
        List.of(
            draw(threeLevels()),
            draw(s(1).cancel(9, INTERRUPTED).of(at(ok(1, 5), LOAD))),
            draw(s(1).of(folded)))) {
      assertThat(shapes(drawing, "name")).containsExactly(large + " start");
      assertThat(shapes(drawing, "about")).containsExactly(small + " start");
      assertThat(shapes(drawing, "label")).containsExactly(large + " middle");
      assertThat(shapes(drawing, "state")).containsExactly(small + " middle");
      assertThat(shapes(drawing, "not-ended")).containsExactly(small + " middle");
      assertThat(shapes(drawing, "digits")).containsExactly(small + " middle");
      assertThat(elements(drawing.div(), e -> e.tag.equals("rect")))
          .isNotEmpty()
          .allSatisfy(e -> assertThat(shape(e)).isEqualTo("rx 5.0"));
    }
  }

  @Test
  void theWordAtAnArrowIsAnchoredOnTheSideOfItsNumber() {
    var right = draw(s(1).cancel(5, JOINER).by(1).of(failed(1, 5), cancelledTask(2, 6)));
    var left = draw(s(1).cancel(5, JOINER).by(2).of(cancelledTask(1, 6), failed(2, 5)));
    double small = CauseDiagram.SMALL_FONT;

    assertThat(shapes(right, "word")).containsExactly(small + " start");
    assertThat(shapes(left, "word")).containsExactly(small + " end");
    var levels = draw(threeLevels());
    assertThat(shapes(levels, "word")).containsExactlyInAnyOrder(small + " start", small + " end");
    // each word is next to its number, on the side that is free
    for (var drawing : List.of(right, left)) {
      var pin = drawing.pin(drawing.step(StepKind.CANCELLED, 1));
      var word = textRect(ofClass(drawing.div(), "word").get(0));
      assertThat(word.distance(pin.x(), pin.y())).isLessThan(pin.r() + 6);
    }
  }

  @Test
  void everyLengthOfTheStylesheetHasItsUnit() {
    assertThat(CauseDiagram.STYLESHEET)
        .containsPattern("font-size: \\d")
        .containsPattern("rx: \\d")
        .doesNotContainPattern("(font-size|rx): [\\d.]+(?!px|rem)[^\\d.]");
  }

  @Test
  void everyColourMeetsItsContrastInBothPalettes() {
    var css = CauseDiagram.STYLESHEET;
    var palettes = new HashMap<String, Map<String, String>>();
    for (var opener :
        List.of(":root {", ":root:not([data-theme=\"light\"]) {", ":root[data-theme=\"dark\"] {")) {
      var vars = colours(ReportStyles.HEAD, opener);
      var own = colours(css, opener);
      assertThat(own).containsOnlyKeys("--ignored-text");
      vars.putAll(own);
      palettes.put(opener, vars);
    }
    var light = palettes.get(":root {");
    var dark = palettes.get(":root[data-theme=\"dark\"] {");
    assertThat(palettes.get(":root:not([data-theme=\"light\"]) {")).isEqualTo(dark);
    // outside the palettes, no colour
    assertThat(css.replaceAll("--ignored-text: #[0-9a-f]{6};", ""))
        .doesNotContainPattern("#[0-9a-f]{3}");

    // The page is behind containers, arrows and pins; a box is --input-bg
    Set<String> used = new HashSet<>();
    var m = Pattern.compile("(?:fill|stroke): var\\((--[a-z-]+)\\)").matcher(css);
    while (m.find()) used.add(m.group(1));
    assertThat(used)
        .contains(
            "--fg",
            "--failed-text",
            "--cancelled-text",
            "--ignored-text",
            "--critical-text",
            "--success-text",
            "--unknown-text");
    used.removeAll(Set.of("--bg", "--input-bg"));
    for (var p : List.of(light, dark)) {
      for (var name : used) {
        // enough for a text; an outline needs 3. Against --bg it is also a pin's digits on its fill
        assertThat(ratio(p.get(name), p.get("--bg"))).as(name).isGreaterThanOrEqualTo(4.5);
        assertThat(ratio(p.get(name), p.get("--input-bg"))).as(name).isGreaterThanOrEqualTo(4.5);
      }
    }
    assertThat(css).contains(".cause .pin text { fill: var(--bg);");
    assertThat(css).contains(".cause .box rect { fill: var(--input-bg);");
  }

  @Test
  void everyClassDrawnHasItsColour() {
    var css = CauseDiagram.STYLESHEET;
    for (var outline : List.of("failed", "cancelled", "neutral", "unknown")) {
      assertThat(css).contains(".cause .scope > rect." + outline);
    }
    for (var state : List.of("failed", "cancelled", "ignored", "critical", "success", "unknown")) {
      assertThat(css)
          .contains(".cause .box > rect." + state)
          .contains(".cause .box > text." + state);
    }
    for (var tone : RunWords.Tone.values()) {
      assertThat(css).contains(".cause .tone-" + tone.name().toLowerCase(Locale.ROOT));
    }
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
