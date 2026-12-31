package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.FindingTest.ALL_UNTIL;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.ANY;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.AWAIT_ALL;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.JOINER;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.cancelled;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.failed;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.ok;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.running;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.s;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The drawing of the shape of a kind (#429). {@link Drawing#check} holds every drawing a test makes
 * to the rules that are the same for all: what is inside what, what may not overlap, and where
 * arrows end.
 */
class ShapeDiagramTest {

  private static final String ALL = "Joiner.allSuccessfulOrThrow";
  private static final String CUSTOM = "com.acme.Quorum";
  private static final String TOO_LARGE =
      "<p class=\"diagram-note\">This shape is too large to draw: it has more than 40 fork points"
          + " or more than 40 scopes.</p>\n";
  private static final String ABOUT_TIME =
      " Each box is one fork point in the code. Its time is the median of the tasks that"
          + " succeeded.";

  private static final double EPS = 0.01;
  private static final DrawingCss CSS = new DrawingCss(ShapeDiagram.STYLESHEET);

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

    boolean onEdge(double[] p) {
      boolean inside = p[0] >= x && p[0] <= right() && p[1] >= y && p[1] <= bottom();
      return inside && (p[0] == x || p[0] == right() || p[1] == y || p[1] == bottom());
    }
  }

  /** An element of the figure, whose markup is well-formed XML with four entities. */
  private static final class Element {
    private static final Pattern TOKEN =
        Pattern.compile("<(/?)([a-z]+)((?: [a-zA-Z-]+=\"[^\"<>]*\")*)(/?)>|([^<>]+)");
    private static final Pattern ATTRIBUTE = Pattern.compile(" ([a-zA-Z-]+)=\"([^\"]*)\"");

    final String tag;
    final Element parent;
    final Map<String, String> attributes = new LinkedHashMap<>();
    final List<Element> children = new ArrayList<>();
    final StringBuilder text = new StringBuilder();
    private Rect place;

    Element(String tag, Element parent) {
      this.tag = tag;
      this.parent = parent;
    }

    static Element parse(String xml) {
      var top = new Element("", null);
      var open = new ArrayDeque<>(List.of(top));
      var m = TOKEN.matcher(xml);
      int at = 0;
      while (m.find()) {
        assertThat(m.start()).as(xml.substring(at)).isEqualTo(at);
        at = m.end();
        if (m.group(5) != null) {
          open.peek().text.append(unescape(m.group(5)));
        } else if (!m.group(1).isEmpty()) {
          assertThat(open.pop().tag).isEqualTo(m.group(2));
        } else {
          var e = new Element(m.group(2), open.peek());
          var a = ATTRIBUTE.matcher(m.group(3));
          while (a.find()) assertThat(e.attributes.put(a.group(1), unescape(a.group(2)))).isNull();
          open.peek().children.add(e);
          if (m.group(4).isEmpty()) open.push(e);
        }
      }
      assertThat(at).isEqualTo(xml.length());
      assertThat(open).containsExactly(top);
      assertThat(top.children).hasSize(1);
      return top.children.get(0);
    }

    private static String unescape(String text) {
      assertThat(text).doesNotContainPattern("&(?!(lt|gt|quot|amp);)");
      assertThat(text.codePoints())
          .allMatch(
              c ->
                  c == '\n'
                      || c == '\t'
                      || c >= 0x20 && c < 0xD800
                      || c >= 0xE000 && c < 0xFFFE
                      || c > 0xFFFF);
      return text.replace("&lt;", "<")
          .replace("&gt;", ">")
          .replace("&quot;", "\"")
          .replace("&amp;", "&");
    }

    String get(String attribute) {
      return attributes.getOrDefault(attribute, "");
    }

    double number(String attribute) {
      return Double.parseDouble(get(attribute));
    }

    boolean is(String css) {
      return List.of(get("class").split(" ")).contains(css);
    }

    List<Element> children(String css) {
      return children.stream().filter(e -> e.is(css)).toList();
    }

    Stream<Element> all() {
      return Stream.concat(Stream.of(this), children.stream().flatMap(Element::all));
    }

    Element first(String tag) {
      return children.stream().filter(e -> e.tag.equals(tag)).findFirst().orElse(null);
    }

    List<String> texts() {
      return children.stream()
          .filter(e -> e.tag.equals("text"))
          .map(e -> e.text.toString())
          .toList();
    }

    /** That of the {@code rect} in it. */
    Rect rect() {
      var r = first("rect");
      return new Rect(r.number("x"), r.number("y"), r.number("width"), r.number("height"));
    }

    private List<String> path() {
      var path = new ArrayList<String>();
      for (var e = this; !e.tag.isEmpty(); e = e.parent) {
        path.add(
            0, e.tag + (e.get("class").isEmpty() ? "" : "." + e.get("class").replace(' ', '.')));
      }
      return path;
    }

    /** Where a text is estimated to be: 0.6 of the font size for a character, twice for a wide. */
    Rect textRect() {
      if (place == null) place = place();
      return place;
    }

    private Rect place() {
      double size = CSS.pixels("font-size", path());
      int cells = text.codePoints().map(c -> c >= 0x1100 && "…\uFFFD".indexOf(c) < 0 ? 2 : 1).sum();
      return new Rect(number("x"), number("y") - 0.75 * size, 0.6 * size * cells, size);
    }

    /** The straight parts of the line of an arrow, as rectangles with no width. */
    List<Rect> parts() {
      var points = points();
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

    List<double[]> points() {
      var points = new ArrayList<double[]>();
      double x = 0;
      double y = 0;
      var m = Pattern.compile("([MHV])(\\d+)(?:,(\\d+))?").matcher(first("path").get("d"));
      while (m.find()) {
        int v = Integer.parseInt(m.group(2));
        if (m.group(1).equals("V")) y = v;
        else x = v;
        if (m.group(3) != null) y = Integer.parseInt(m.group(3));
        points.add(new double[] {x, y});
      }
      return points;
    }
  }

  private record Drawing(String html, Element figure) {

    Element svg() {
      return figure.children("scroll").get(0).first("svg");
    }

    List<Element> of(String css) {
      return figure.all().filter(e -> e.is(css)).toList();
    }

    List<Element> scopes() {
      return of("scope");
    }

    List<Element> boxes() {
      return of("box");
    }

    /** The scope whose name is {@code name}. */
    Element scope(String name) {
      var found = scopes().stream().filter(e -> e.texts().get(0).equals(name)).toList();
      assertThat(found).as(name).hasSize(1);
      return found.get(0);
    }

    Element box(String label) {
      var found = boxes().stream().filter(e -> e.texts().get(0).equals(label)).toList();
      assertThat(found)
          .as("%s in %s", label, boxes().stream().map(Element::texts).toList())
          .hasSize(1);
      return found.get(0);
    }

    /** The lines of a box after its label, and its colour. */
    List<String> lines(String label) {
      var box = box(label);
      var lines = new ArrayList<>(box.texts().subList(1, box.texts().size()));
      lines.add(box.first("rect").get("class"));
      return lines;
    }

    List<String> words(String css) {
      return of("arrow").stream().filter(e -> e.is(css)).map(e -> e.texts().get(0)).toList();
    }

    String caption() {
      return figure
          .first("figcaption")
          .all()
          .map(e -> e.text.toString())
          .reduce("", String::concat);
    }

    /** Every rule that holds for any drawing. */
    Drawing check() {
      assertThat(html).doesNotContain("null", "NaN", " id=", "style=", "fill=", "stroke=");
      assertThat(html).doesNotContain("data-", "role=\"button\"", "cursor");
      assertThat(html).doesNotContainPattern("<[^>]* on[a-z]+=");
      assertThat(figure.all().filter(e -> !e.get("tabindex").isEmpty()))
          .containsExactlyElementsOf(figure.children("scroll"));
      assertThat(svg().get("role")).isEqualTo("group");
      assertThat(svg().get("viewBox"))
          .isEqualTo("0 0 " + svg().get("width") + " " + svg().get("height"));
      checkFrames();
      checkBoxes();
      checkArrows();
      return this;
    }

    private void checkFrames() {
      var page = new Rect(0, 0, svg().number("width"), svg().number("height"));
      for (var scope : scopes()) {
        assertThat(scope.get("role")).isEqualTo("group");
        assertThat((scope.parent.is("scope") ? scope.parent.rect() : page).holds(scope.rect()))
            .isTrue();
        assertThat(scope.first("rect").get("class")).isEqualTo("neutral");
        var inside = Stream.of("scope", "box").flatMap(c -> scope.children(c).stream()).toList();
        for (var a : inside) {
          assertThat(scope.rect().holds(a.rect())).isTrue();
          for (var b : inside) if (a != b) assertThat(a.rect().meets(b.rect())).isFalse();
          for (var text : scope.children) {
            if (text.tag.equals("text")) {
              assertThat(text.textRect().meets(a.rect())).isFalse();
            }
          }
        }
      }
      var texts = figure.all().filter(e -> e.tag.equals("text")).toList();
      for (var a : texts) {
        if (!a.parent.is("arrow")) {
          assertThat(a.parent.rect().holds(a.textRect())).as(a.text.toString()).isTrue();
        }
        for (var b : texts) {
          if (a != b) assertThat(a.textRect().meets(b.textRect())).as("%s", a.text).isFalse();
        }
      }
    }

    private void checkBoxes() {
      var sizes = new HashSet<String>();
      for (var box : boxes()) {
        sizes.add(box.rect().w() + "x" + box.rect().h());
        assertThat(box.get("role")).isEqualTo("group");
        for (var line : box.texts().subList(1, box.texts().size())) {
          assertThat(box.get("aria-label")).contains(", " + line);
        }
        assertThat(box.texts()).hasSizeBetween(2, 5);
        // Colour is never the only sign
        var colour = box.first("rect").get("class");
        if (!colour.equals("neutral")) assertThat(box.children(colour)).isNotEmpty();
      }
      assertThat(sizes).hasSizeLessThan(2);
    }

    private void checkArrows() {
      var arrows = new ArrayDeque<>(of("arrow"));
      for (var scope : scopes()) {
        Element box = null;
        for (var child : scope.children) {
          if (child.is("box")) box = child;
          if (!child.is("scope")) continue;
          checkArrow(arrows.pop(), "opens", box, child, scope);
          boolean threw = child.get("aria-label").contains("join() threw");
          if (threw) checkArrow(arrows.pop(), "throws", child, box, scope);
        }
      }
      assertThat(arrows).isEmpty();
    }

    private void checkArrow(Element arrow, String css, Element from, Element to, Element home) {
      assertThat(arrow.get("class")).isEqualTo("arrow " + css);
      assertThat(arrow.get("aria-hidden")).isEqualTo("true");
      assertThat(arrow.first("path").get("marker-end")).isEqualTo("url(#cause-" + css + ")");
      assertThat(from.rect().onEdge(arrow.points().get(0))).as("start").isTrue();
      assertThat(to.rect().onEdge(arrow.points().get(arrow.points().size() - 1))).isTrue();
      var word = arrow.first("text").textRect();
      assertThat(home.rect().holds(word)).isTrue();
      for (var other : home.children) {
        if (other.first("rect") == null) continue;
        assertThat(other.rect().meets(word)).as("%s over a box", arrow.texts()).isFalse();
        for (var part : arrow.parts()) {
          assertThat(home.rect().holds(part)).isTrue();
          assertThat(other.rect().meets(part)).as("%s through a box", css).isFalse();
        }
      }
      for (var text : figure.all().filter(e -> e.tag.equals("text")).toList()) {
        for (var part : arrow.parts()) {
          assertThat(text.textRect().meets(part)).as("%s through %s", css, text.text).isFalse();
        }
      }
    }
  }

  // ── builders ───────────────────────────────────────────────────────────────

  private static String render(TraceModel model, KindSummary kind, OverviewWords words) {
    var sb = new StringBuilder("before");
    boolean drawn = ShapeDiagram.render(sb, kind, words);
    assertThat(sb).startsWith("before");
    String html = sb.substring("before".length());
    assertThat(html.equals(TOO_LARGE)).isEqualTo(!drawn);
    return html;
  }

  /** What is drawn for each kind of {@code model}, by its key. */
  private static Map<String, String> renderAll(TraceModel model) {
    var summary = RecordingSummary.of(model, SlowCancel.DEFAULT_THRESHOLD);
    var words = new OverviewWords(summary, SlowCancel.Context.of(model));
    var all = new LinkedHashMap<String, String>();
    for (var kind : summary.kinds()) all.put(kind.key(), render(model, kind, words));
    return all;
  }

  private static TraceModel model(List<ScopeRecord> scopes) {
    return new TraceModel(scopes, TraceModel.LeftOut.NONE, T0.plusMillis(2000));
  }

  /** The one kind of {@code scopes}, unchecked. */
  static String html(List<ScopeRecord> scopes) {
    var all = renderAll(model(scopes));
    assertThat(all).hasSize(1);
    return all.values().iterator().next();
  }

  private static Drawing draw(List<ScopeRecord> scopes) {
    return read(html(scopes));
  }

  private static Drawing draw(ScopeRecord... scopes) {
    return draw(List.of(scopes));
  }

  private static Drawing read(String html) {
    return new Drawing(html, Element.parse(html.stripTrailing())).check();
  }

  /** The scopes of {@code n} runs, each with ids from its number on, 100 apart. */
  private static List<ScopeRecord> runs(int n, IntFunction<List<ScopeRecord>> run) {
    return IntStream.rangeClosed(1, n).mapToObj(i -> run.apply(i)).flatMap(List::stream).toList();
  }

  private static ScopeRecord under(long id, String name, long parent, long task, TaskRecord... of) {
    return s(id, name).joiner(AWAIT_ALL).under(parent, task).close(900).of(of);
  }

  private static TaskRecord named(long id, String name, CallSite site) {
    return RepeatedScopeStatsTest.ok(id, name, site, 0, 5);
  }

  /**
   * Runs where most things happen: a row, columns and a row again, a box with two scopes, throws
   * from both, and every fact with counts, which are longer than percentages.
   */
  static List<ScopeRecord> busy(int n) {
    return runs(
        n,
        i -> {
          int id = 100 * i;
          boolean bad = i % 2 == 1;
          return List.of(
              s(id, "busy-" + i)
                  .joiner(AWAIT_ALL)
                  .cancel(300, JOINER)
                  .of(
                      ok(1, 1, 0, 100),
                      bad ? failed(2, 2, 0, 300) : ok(2, 2, 0, 290),
                      cancelled(3, 3, 0, 800)),
              under(id + 1, "first", id, 2, bad ? failed(1, 4, 0, 100) : ok(1, 4, 0, 99)),
              under(
                  id + 2,
                  "second",
                  id,
                  2,
                  ok(1, 5, 0, 100),
                  bad ? failed(2, 6, 0, 250) : ok(2, 6, 0, 240),
                  cancelled(3, 7, 0, 260)),
              under(id + 3, "deep-a", id + 2, 2, bad ? failed(1, 8, 0, 200) : ok(1, 8, 0, 9)),
              under(id + 4, "deep-b", id + 2, 2, bad ? failed(1, 9, 0, 220) : ok(1, 9, 0, 9)),
              under(id + 5, "deep-c", id + 2, 1, ok(1, 10, 0, 50), ok(2, 11, 0, 51)));
        });
  }

  /** {@code boxes} fork points in the root of one run. */
  static List<ScopeRecord> row(int boxes) {
    return List.of(
        s(1, "row")
            .of(
                IntStream.rangeClosed(1, boxes)
                    .mapToObj(i -> ok(i, i, 0, 5))
                    .toArray(TaskRecord[]::new)));
  }

  private static List<ScopeRecord> chain(int scopes) {
    return IntStream.rangeClosed(1, scopes)
        .mapToObj(
            i ->
                i == 1
                    ? s(1, "deep").of(ok(1, 1, 0, 950))
                    : s(i, "deep").under(i - 1, 1).of(ok(1, 1, 0, 950)))
        .toList();
  }

  // ── the recording with findings ────────────────────────────────────────────

  /** The facts of each box: its lines from the third on, as all its fork points are in all runs. */
  @Test
  void theFixture() throws Exception {
    var all = renderAll(JfrParser.parse(resource("recordings/v0.8.0-findings.jfr")));
    assertThat(all).containsOnlyKeys("order", "quote", "ship", "audit");

    var order = read(all.get("order"));
    facts(order, "order:41", "neutral");
    facts(order, "order:42", "fails in 20%", "finishes last in 33%", "neutral");
    facts(order, "order:43", "finishes last in 67%", "cancelled in 20%", "critical");
    facts(order, "pay:55", "fails in 20%", "failed");
    facts(order, "pay:56", "finishes last in 100%", "critical");
    facts(order, "stock:78", "cancelled in 20%", "neutral");
    facts(order, "stock:79", "ignored a cancel 2 times", "finishes last in 100%", "ignored");
    assertThat(order.boxes()).hasSize(7);
    assertThat(order.scope("order").texts())
        .hasSize(4)
        .startsWith("order", "awaitAllSuccessfulOrThrow")
        .endsWith("join() threw in 20%");
    assertThat(order.scope("order").texts().get(2)).startsWith("usually ");
    assertThat(order.scope("payment").texts()).hasSize(3);
    assertThat(order.words("throws")).containsExactly("join() threw in 20%");
    assertThat(order.words("opens")).hasSize(2);
    assertThat(order.scope("payment").get("aria-label")).endsWith(", join() threw in 20%");
    assertThat(order.svg().get("aria-label")).isEqualTo("Shape of the runs of order");
    assertThat(order.caption()).isEqualTo("Every run of  has this shape." + ABOUT_TIME + "order");
    assertThat(all.get("order").getBytes(StandardCharsets.UTF_8)).hasSizeLessThan(12_000);

    var audit = read(all.get("audit"));
    facts(audit, "audit:177", "neutral");
    facts(audit, "audit:178", "fails 5 of 5 times", "failed");

    var ship = read(all.get("ship"));
    facts(ship, "ship:156", "neutral");
    facts(ship, "ship:157", "finishes last in 96%", "cancelled in 10%", "critical");

    var quote = read(all.get("quote"));
    facts(quote, "quote:117", "fails in 10%", "answers first in 90%", "critical");
    facts(quote, "quote:118", "cancelled in 90%", "neutral");
    facts(quote, "quote:119", "cancelled in 100%", "neutral");
    assertThat(quote.lines("quote:119")).startsWith("no success recorded");
  }

  private static void facts(Drawing drawing, String label, String... factsAndColour) {
    var lines = drawing.lines(label);
    assertThat(lines.get(0)).matches("usually \\S+|no success recorded");
    assertThat(lines.subList(1, lines.size())).as(label).containsExactly(factsAndColour);
  }

  // ── lines ──────────────────────────────────────────────────────────────────

  @Test
  void aForkOnlySomeRunsMake() {
    var some =
        draw(
            runs(
                5,
                i ->
                    List.of(
                        i < 3
                            ? s(i).of(ok(1, 1, 0, 9), ok(2, 2, 0, 5))
                            : s(i).of(ok(1, 1, 0, 9)))));

    assertThat(some.lines("run:2")).startsWith("usually 5.00ms", "in 2 of 5 runs");
    assertThat(some.lines("run:1"))
        .containsExactly("usually 9.00ms", "ends the wait 5 of 5 times", "critical");
    assertThat(some.caption())
        .contains("Not every run of  has all of this: what is not in every run says how many it")
        .doesNotContain("Every run");
  }

  @Test
  void aForkInALoop() {
    var everywhere = draw(runs(2, i -> List.of(s(i).of(ok(1, 1, 0, 5), ok(2, 1, 0, 9)))));
    assertThat(everywhere.lines("run:1").get(1)).isEqualTo("4 tasks in 2 runs");
    assertThat(everywhere.caption()).startsWith("Every run of ");

    var somewhere =
        draw(s(1).of(ok(1, 1, 0, 5), ok(2, 1, 0, 9)), s(2).of(ok(1, 1, 0, 9)), s(3).of());
    assertThat(somewhere.lines("run:1").get(1)).isEqualTo("3 tasks in 2 of 3 runs");
    assertThat(somewhere.caption()).startsWith("Not every run");

    assertThat(draw(s(1).of(ok(1, 1, 0, 5), ok(2, 1, 0, 9))).lines("run:1").get(1))
        .isEqualTo("2 tasks in 1 run");
  }

  @Test
  void aNestedScopeOpenedByEachTaskOfALoop() {
    var drawing =
        draw(
            runs(
                2,
                i ->
                    List.of(
                        s(100 * i).of(ok(1, 1, 0, 50), ok(2, 1, 0, 60)),
                        s(100 * i + 1, "in").under(100 * i, 1).of(ok(1, 2, 0, 5), ok(2, 3, 0, 9)),
                        s(100 * i + 2, "in").under(100 * i, 2).of(ok(1, 2, 0, 5)))));

    assertThat(drawing.scope("in").texts())
        .containsExactly("in", "usually 1.000s", "4 times in 2 runs");
    assertThat(drawing.lines("run:2")).startsWith("usually 5.00ms", "4 tasks in 2 runs");
    assertThat(drawing.lines("run:3")).startsWith("usually 9.00ms", "in 2 of 4 scopes");
    assertThat(drawing.caption()).startsWith("Not every run");
  }

  @Test
  void theLinesOfAScope() {
    var once = draw(s(1, "one").joiner(CUSTOM).close(12).of(ok(1, 1, 0, 9)));
    assertThat(once.scope("one").texts()).containsExactly("one", CUSTOM, "took 12.00ms");
    assertThat(once.lines("run:1").get(0)).isEqualTo("took 9.00ms");
    assertThat(once.caption()).isEqualTo("The shape of the one run of ." + ABOUT_TIME + "one");

    assertThat(draw(s(1, " ").close(null).of()).scope("(unnamed)").texts())
        .containsExactly("(unnamed)", "no end recorded");

    var threw =
        draw(
            runs(
                3,
                i ->
                    i == 1
                        ? List.of(s(1).joiner(AWAIT_ALL).of(ok(1, 1, 0, 9)))
                        : List.of(
                            s(100 * i).joiner(AWAIT_ALL).of(failed(1, 1, 0, 50)),
                            under(100 * i + 1, "in", 100 * i, 1, failed(1, 2, 0, 9)))));
    assertThat(threw.scope("a").texts())
        .containsExactly(
            "a", "awaitAllSuccessfulOrThrow", "usually 1.000s", "join() threw 2 of 3 times");
    assertThat(threw.scope("in").texts())
        .containsExactly("in", "awaitAllSuccessfulOrThrow", "usually 900.00ms", "in 2 of 3 runs");
    assertThat(threw.words("throws")).containsExactly("join() threw 2 of 2 times");
    // The task that rethrew is not where the failure started
    assertThat(threw.lines("run:1"))
        .endsWith("fails 2 of 3 times", "finishes last once", "neutral");
    assertThat(threw.lines("run:2")).endsWith("fails 2 of 2 times", "failed");
  }

  @Test
  void theWordsForWhatSetsTheTime() {
    assertThat(setter(null)).endsWith("ends the wait once", "critical");
    assertThat(setter(CUSTOM)).endsWith("ends the wait once", "critical");
    assertThat(setter(ALL_UNTIL)).endsWith("ends the wait once", "critical");
    assertThat(setter(AWAIT_ALL)).endsWith("finishes last once", "critical");
    assertThat(setter(ALL)).endsWith("finishes last once", "critical");
    // Without a cancel event the last to finish is not known to be the answer
    assertThat(setter(ANY)).containsExactly("took 9.00ms", "neutral");
    assertThat(draw(answered(1, 1)).lines("run:1")).endsWith("answers first once", "critical");
  }

  private static List<String> setter(String joiner) {
    return draw(s(1).joiner(joiner).of(ok(1, 1, 0, 9), ok(2, 2, 0, 5))).lines("run:1");
  }

  /** Answered by the task on {@code line}, 1 or 2, while the other ran. */
  private static ScopeRecord answered(long id, int line) {
    var s = s(id).joiner(ANY).cancel(5, JOINER).of(ok(1, line, 0, 5), cancelled(2, 3 - line, 0, 6));
    return new ScopeRecord(
        s.scopeId(),
        s.name(),
        s.ownerThreadName(),
        s.ownerThreadId(),
        s.openTime(),
        s.closeTime(),
        s.tasks(),
        s.parent(),
        s.cancelTime(),
        101L,
        s.joiner(),
        s.cancelCause());
  }

  @Test
  void oneScopeThatDoesNotSayWhichAnswerItTookSilencesAll() {
    var all =
        renderAll(
            model(
                List.of(
                    answered(1, 1),
                    s(2, "old").of(ok(1, 3, 0, 20)),
                    s(3, "in").joiner(ANY).under(2, 1).of(ok(1, 4, 0, 5), ok(2, 5, 0, 9)))));

    assertThat(read(all.get("a")).lines("run:1")).containsExactly("took 5.00ms", "neutral");
    assertThat(all.get("old")).doesNotContain("answers first").contains("ends the wait");
  }

  @Test
  void aTaskThatSeldomSetsTheTimeHasNoLineForIt() {
    assertThat(lastOf(5, 1).lines("run:1")).endsWith("ends the wait 1 of 5 times", "neutral");
    assertThat(lastOf(6, 1).lines("run:1")).containsExactly("usually 5.00ms", "neutral");
    // Half is not most
    assertThat(lastOf(4, 2).lines("run:1")).endsWith("ends the wait 2 of 4 times", "neutral");
    assertThat(lastOf(20, 11).lines("run:1")).endsWith("ends the wait in 55%", "critical");
    // The only fork point of its scope is no choice
    assertThat(draw(s(1).of(ok(1, 1, 0, 5))).lines("run:1"))
        .endsWith("ends the wait once", "neutral");
  }

  /** Two tasks a run, of which the one on line 1 finished last in {@code n} of the runs. */
  private static Drawing lastOf(int runs, int n) {
    return draw(runs(runs, i -> List.of(s(i).of(ok(1, 1, 0, i <= n ? 9 : 5), ok(2, 2, 0, 7)))));
  }

  @Test
  void percentagesFromABaseOfTwenty() {
    assertThat(failing(19, 1)).contains("fails 1 of 19 times");
    assertThat(failing(20, 1)).contains("fails in 5%");
    assertThat(failing(1000, 1)).contains("fails in under 1%");
    assertThat(failing(1000, 999)).contains("fails in over 99%");
  }

  private static List<String> failing(int runs, int n) {
    return draw(runs(runs, i -> List.of(s(i).of(i <= n ? failed(1, 1, 0, 5) : ok(1, 1, 0, 5)))))
        .lines("run:1");
  }

  @Test
  void atMostTwoFactsInTheirOrder() {
    var drawing = draw(runs(4, ShapeDiagramTest::everyFact));

    assertThat(drawing.lines("run:1"))
        .containsExactly("usually 9.00ms", "fails 1 of 4 times", "ignored a cancel once", "failed");
    assertThat(drawing.lines("run:2"))
        .containsExactly(
            "usually 5.00ms", "ignored a cancel once", "ends the wait 1 of 2 times", "ignored");
  }

  /** One run each in which line 1 fails, ignores a cancel, sets the time; and line 2 as well. */
  private static List<ScopeRecord> everyFact(int run) {
    return List.of(
        switch (run) {
          case 1 -> s(1).of(failed(1, 1, 0, 9), ok(2, 2, 0, 5));
          case 2 -> s(2).cancel(10, JOINER).of(cancelled(1, 1, 0, 500), cancelled(2, 2, 0, 500));
          case 3 -> s(3).of(ok(1, 1, 0, 9), ok(2, 2, 0, 5));
          case 4 -> s(4).of(ok(1, 1, 0, 9), ok(2, 2, 0, 12));
          default -> throw new AssertionError(run);
        });
  }

  // ── layout ─────────────────────────────────────────────────────────────────

  @Test
  void levelsAlternateBetweenRowsAndColumns() {
    var drawing = draw(busy(3));

    assertThat(drawing.scopes()).hasSize(6);
    assertThat(drawing.words("throws"))
        .containsExactly(
            "join() threw 2 of 3 times",
            "join() threw 2 of 3 times",
            "join() threw 2 of 3 times",
            "join() threw 2 of 3 times");
    level(drawing.scope("busy"), true);
    level(drawing.scope("second"), false);
    level(drawing.scope("deep-c"), true);
    draw(busy(30));
  }

  private static void level(Element scope, boolean row) {
    var boxes = scope.children("box").stream().map(Element::rect).toList();
    for (int i = 1; i < boxes.size(); i++) {
      var a = boxes.get(i - 1);
      var b = boxes.get(i);
      if (row) assertThat(b.y() == a.y() && b.x() > a.right()).isTrue();
      else assertThat(b.x() == a.x() && b.y() > a.bottom()).isTrue();
    }
  }

  @Test
  void theLongestLinesHaveRoom() {
    // 19 runs, the most with counts, of tasks with an hour and names cut in every place
    String wide = "界".repeat(80);
    var drawing =
        draw(
            runs(
                19,
                i ->
                    List.of(
                        s(100 * i, wide)
                            .joiner("com." + "J".repeat(100))
                            .close(3_600_000)
                            .of(failed(1, 1, 0, 3_599_999), failed(2, 1, 0, 3_599_999)),
                        s(100 * i + 1, wide + "a")
                            .joiner(AWAIT_ALL)
                            .under(100 * i, 1)
                            .of(
                                FindingTest.task(
                                    1, wide, 2, 0, 9, RepeatedScopeStatsTest.failure())),
                        s(100 * i + 2, wide + "b")
                            .joiner(AWAIT_ALL)
                            .under(100 * i, 1)
                            .of(
                                FindingTest.task(
                                    1, wide, 3, 0, 9, RepeatedScopeStatsTest.failure())),
                        under(100 * i + 3, "x", 100 * i + 2, 1, failed(1, 4, 0, 5)),
                        under(100 * i + 4, "y", 100 * i + 2, 1, failed(1, 5, 0, 5)))));

    assertThat(drawing.words("throws")).hasSize(4).contains("join() threw 19 of 19 times");
    assertThat(drawing.lines("run:1")).contains("38 tasks in 19 runs", "fails in 100%");
    assertThat(drawing.scopes().get(0).texts().get(0)).endsWith("界…");
    assertThat(drawing.scopes().get(0).first("title").text.toString())
        .isEqualTo(wide + ", com." + "J".repeat(100));
  }

  /** A scope that forked nothing is narrow, but the arrow to it starts in the middle of a box. */
  @Test
  void anEmptyScopeUnderAWideBox() {
    var type = "com.acme." + "Long".repeat(20);
    var drawing =
        draw(
            s(1).of(
                    named(1, "load", new CallSite(type, "run", 1)),
                    named(2, "load", new CallSite(type, "run", 2))),
            s(2, "in").under(1, 1).close(4).of(),
            s(3, "in").under(1, 2).close(4).of());

    assertThat(drawing.boxes().stream().map(b -> b.texts().get(0)))
        .containsExactly(
            "load (" + "Long".repeat(20) + "#run:1)", "load (" + "Long".repeat(20) + "#run:2)");
  }

  // ── limits ─────────────────────────────────────────────────────────────────

  @Test
  void fortyForkPointsDrawAndFortyOneDoNot() {
    var forty = draw(row(40));
    assertThat(forty.boxes()).hasSize(40);
    assertThat(forty.svg().number("width")).isBetween(9_000.0, 11_000.0);
    assertThat(forty.html().getBytes(StandardCharsets.UTF_8)).hasSizeLessThan(45_000);
    assertThat(html(row(41))).isEqualTo(TOO_LARGE);
    // Of all scopes together
    var two = new ArrayList<>(row(20));
    two.add(s(2, "in").under(1, 1).of(row(20).get(0).tasks().toArray(TaskRecord[]::new)));
    assertThat(draw(two).boxes()).hasSize(40);
    two.set(1, s(2, "in").under(1, 1).of(row(21).get(0).tasks().toArray(TaskRecord[]::new)));
    assertThat(html(two)).isEqualTo(TOO_LARGE);
  }

  @Test
  void fortyScopesDrawAndFortyOneDoNot() {
    assertThat(draw(chain(40)).scopes()).hasSize(40);
    // One fork point that opened them all
    var many = new ArrayList<>(List.of(s(1, "root").of(ok(1, 1, 0, 900))));
    IntStream.rangeClosed(2, 40)
        .forEach(i -> many.add(s(i, "in" + (char) ('A' + i)).under(1, 1).of()));
    assertThat(draw(many).scopes()).hasSize(40);
    many.add(s(41, "last").under(1, 1).of());
    assertThat(html(many)).isEqualTo(TOO_LARGE);
  }

  @Test
  void aShapeThatIsNotDrawnIsOnlyCounted() throws Exception {
    assertTimeoutPreemptively(
        Duration.ofSeconds(10), () -> assertThat(html(row(500))).isEqualTo(TOO_LARGE));

    var deep = chain(10_000);
    var html = new AtomicReference<String>();
    // A stack too small for one frame per level
    var thread = new Thread(null, () -> html.set(html(deep)), "deep", 256 * 1024);
    assertTimeoutPreemptively(
        Duration.ofSeconds(10),
        () -> {
          thread.start();
          thread.join();
        });
    assertThat(html.get()).isEqualTo(TOO_LARGE);

    // With words that know no kind and no label, as none is asked for
    var model = model(row(41));
    var context = SlowCancel.Context.of(model);
    var none = RecordingSummary.of(model(List.of()), SlowCancel.DEFAULT_THRESHOLD);
    var kind = KindSummary.of(Run.of(model), context).get(0);
    assertThat(render(model, kind, new OverviewWords(none, context))).isEqualTo(TOO_LARGE);
  }

  @Test
  void theSameShapeOfTenThousandRunsDiffersOnlyInItsNumbers() {
    // Percentages in both, also of the half of the runs that did not fail
    var few = html(busy(40)).replaceAll("\\d[\\d.,]*", "0");
    var many = html(busy(10_000)).replaceAll("\\d[\\d.,]*", "0");
    assertThat(many).isEqualTo(few);
  }

  // ── names and escaping ─────────────────────────────────────────────────────

  @Test
  void aNameTooLongIsCutAndKeptWholeInATitle() {
    String pair = "\uD83D\uDE00";
    var drawing = draw(s(1).of(named(1, "x" + pair.repeat(40), null), named(2, "short", null)));

    var box = drawing.boxes().get(1);
    var cut = drawing.boxes().stream().filter(b -> b.first("title") != null).toList();
    assertThat(cut).hasSize(1);
    assertThat(cut.get(0).texts().get(0)).startsWith("x" + pair).endsWith(pair + "…");
    assertThat(cut.get(0).first("title").text.toString()).isEqualTo("x" + pair.repeat(40));
    assertThat(cut.get(0).get("aria-label")).startsWith("x" + pair.repeat(40) + ", took");
    assertThat(box).isNotNull();
  }

  @Test
  void namesCutAlikeAreToldApart() {
    String name = "a-name-too-long-for-its-box-";
    var drawing = draw(s(1).of(named(1, name + "one", null), named(2, name + "two", null)));

    assertThat(drawing.boxes().stream().map(b -> b.texts().get(0)))
        .containsExactly("a-name-too-long-for-i… (1)", "a-name-too-long-for-i… (2)");
    assertThat(drawing.boxes().stream().map(b -> b.first("title").text.toString()))
        .containsExactly(name + "one (1)", name + "two (2)");
  }

  @Test
  void aSuffixStaysWholeAndTheNameBeforeItIsCut() {
    String name = "a-name-too-long-for-its-box";
    var drawing =
        draw(
            s(1).of(
                    named(1, name, new CallSite("com.acme.AnOrdinaryClassName", "run", 1)),
                    named(2, name, new CallSite("com.acme.AnOrdinaryClassName", "run", 2))));

    assertThat(drawing.boxes().stream().map(b -> b.texts().get(0)))
        .allSatisfy(
            label -> assertThat(label).matches("a-name.*… \\(AnOrdinaryClassName#run:[12]\\)"))
        .doesNotHaveDuplicates();
  }

  @Test
  void everyRecordedStringIsEscaped() {
    String bad = "<b>&\"\n\uD800";
    String shown = "<b>&\"\n\uFFFD";
    var tagged = named(1, bad + "task", new CallSite("com." + bad, bad + "site", 1));
    var other = named(2, null, new CallSite("com." + bad, bad + "other", 2));
    var html =
        html(
            List.of(
                s(1, bad + "kind").joiner(bad + "joiner").of(tagged, other),
                s(2, bad + "nested").joiner(bad + "joiner").under(1, 1).close(4).of()));
    var drawing = new Drawing(html, Element.parse(html.stripTrailing()));

    assertThat(drawing.svg().get("aria-label")).isEqualTo("Shape of the runs of " + shown + "kind");
    assertThat(drawing.scope(shown + "kind").texts().get(1)).isEqualTo(shown + "joiner");
    assertThat(drawing.scope(shown + "nested").get("aria-label"))
        .isEqualTo(shown + "nested, " + shown + "joiner, took 4.00ms");
    assertThat(drawing.box(shown + "task").get("aria-label")).startsWith(shown + "task, took");
    assertThat(drawing.box(shown + "#" + shown + "other:2").first("title").text.toString())
        .isEqualTo("com." + shown + "#" + shown + "other:2");
    assertThat(drawing.caption()).endsWith(shown + "kind");
  }

  @Test
  void theOutputDoesNotDependOnTheLocaleNorOnTheCall() {
    var html = html(busy(30));
    var before = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"));
      assertThat(html(busy(30))).isEqualTo(html);
    } finally {
      Locale.setDefault(before);
    }
  }

  // ── missing events and old recordings ──────────────────────────────────────

  @Test
  void missingEventsLeaveThingsOut() {
    var drawing =
        draw(
            runs(
                2,
                i ->
                    List.of(
                        s(100 * i).close(null).of(ok(1, 1, 0, 9), running(2, 2, 0)),
                        // Its opener was dropped
                        s(100 * i + 1, "lost").under(100 * i, 99).of(ok(1, 3, 0, 5)))));

    assertThat(drawing.scopes()).hasSize(1);
    assertThat(drawing.scope("a").texts()).containsExactly("a", "no end recorded");
    assertThat(drawing.lines("run:2")).containsExactly("no success recorded", "neutral");
  }

  @Test
  void everyRecordingIsDrawn() throws Exception {
    int drawn = 0;
    try (var files = Files.list(resource("recordings"))) {
      for (var file : files.filter(f -> f.toString().endsWith(".jfr")).sorted().toList()) {
        for (var html : renderAll(JfrParser.parse(file)).values()) {
          if (html.equals(TOO_LARGE)) continue;
          read(html);
          drawn++;
        }
      }
    }
    assertThat(drawn).isGreaterThan(20);
  }

  @Test
  void anOldRecordingHasNoJoinersToTellBy() throws Exception {
    var all = renderAll(JfrParser.parse(resource("recordings/v0.2.0-nested-and-failed.jfr")));

    assertThat(all).isNotEmpty();
    for (var html : all.values()) {
      assertThat(html).doesNotContain("Throw<", "answers first", "finishes last");
      for (var scope : read(html).scopes()) {
        assertThat(scope.texts().get(1)).matches("(took|usually) .*|no end recorded");
      }
    }
  }

  // ── stylesheet ─────────────────────────────────────────────────────────────

  @Test
  void theStylesheetIsOnlyOfTheFigure() {
    var css = ShapeDiagram.STYLESHEET;
    for (var rule : css.split("}")) {
      if (!rule.isBlank()) assertThat(rule.strip()).startsWith(".kind-shape ");
    }
    assertThat(css)
        .doesNotContainPattern("#[0-9a-f]{3}")
        .contains("font-size: " + CauseDiagram.SMALL_FONT + "px")
        .contains("font-size: " + CauseDiagram.LABEL_FONT + "px");
    // A number without a unit is a zero
    assertThat(css).doesNotContainPattern("[ :][1-9][\\d.]*[ ;]");
    var known = ReportStyles.HEAD + CauseDiagram.STYLESHEET;
    var variables = Pattern.compile("var\\((--[a-z-]+)\\)").matcher(css);
    while (variables.find()) assertThat(known).contains(variables.group(1) + ":");
    for (var colour : List.of("failed", "ignored", "critical")) {
      assertThat(css)
          .contains(".kind-shape .box > rect." + colour + " {")
          .contains(".kind-shape text." + colour + " {");
    }
  }

  @Test
  void theReportOfARecordingOfManyRunsHasIt() throws Exception {
    var model = JfrParser.parse(resource("recordings/v0.8.0-findings.jfr"));
    assertThat(HtmlRenderer.render(model)).contains(" class=\"kind-shape\"");
  }
}
