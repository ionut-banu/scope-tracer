package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.FindingTest.ALL_UNTIL;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.AWAIT_ALL;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.JOINER;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.TIMEOUT;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.cancelled;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.failed;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.ok;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.running;
import static com.ionutbanu.scopetracer.analyzer.FindingTest.s;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static com.ionutbanu.scopetracer.analyzer.TestRecordings.resource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToIntFunction;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The drawing of how long the runs of a kind took (#430). {@link Drawing#check} holds every drawing
 * a test makes to the rules that are the same for all.
 */
class DurationHistogramTest {

  private static final long US = 1_000;
  private static final long MS = 1_000_000;
  private static final long SECOND = 1_000 * MS;

  private static final int BASE = 90;
  private static final ToIntFunction<Run> BY_ID = run -> (int) run.root().scopeId();
  private static final ToIntFunction<Run> NONE = run -> 0;

  // ── reading a drawing ──────────────────────────────────────────────────────

  /** An element of the figure, whose markup is well-formed XML with four entities. */
  private record Element(
      String tag, Map<String, String> attributes, List<Element> children, StringBuilder text) {

    private static final Pattern TOKEN =
        Pattern.compile("<(/?)([a-z]+)((?: [a-zA-Z0-9-]+=\"[^\"<>]*\")*)(/?)>|([^<>]+)");
    private static final Pattern ATTRIBUTE = Pattern.compile(" ([a-zA-Z0-9-]+)=\"([^\"]*)\"");

    static Element parse(String xml) {
      var top = new Element("", Map.of(), new ArrayList<>(), new StringBuilder());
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
          var attributes = new LinkedHashMap<String, String>();
          var a = ATTRIBUTE.matcher(m.group(3));
          while (a.find()) assertThat(attributes.put(a.group(1), unescape(a.group(2)))).isNull();
          var e = new Element(m.group(2), attributes, new ArrayList<>(), new StringBuilder());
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
      return text.replace("&lt;", "<")
          .replace("&gt;", ">")
          .replace("&quot;", "\"")
          .replace("&amp;", "&");
    }

    String get(String attribute) {
      return attributes.getOrDefault(attribute, "");
    }

    /** Of an attribute in pixels or percent. */
    double number(String attribute) {
      return Double.parseDouble(get(attribute).replaceAll("%$", ""));
    }

    Element first(String tag) {
      return children.stream()
          .filter(c -> c.tag.equals(tag))
          .findFirst()
          .orElseThrow(() -> new AssertionError("no " + tag));
    }
  }

  /** A rectangle of a bar: its class, and its place from the top in pixels. */
  private record Part(String css, double y, double height) {}

  /**
   * @param href nothing when the bar is no link.
   * @param x in percent, as is {@code width}.
   */
  private record Bar(
      String href, List<Integer> runs, String title, double x, double width, List<Part> parts) {

    int count() {
      return Integer.parseInt(title.substring(0, title.indexOf(' ')).replace(",", ""));
    }

    double height() {
      return parts.stream().filter(p -> !p.css().equals("hatch")).mapToDouble(Part::height).sum();
    }

    List<String> css() {
      return parts.stream().map(Part::css).toList();
    }
  }

  private record Drawing(String html, Element figure, List<Bar> bars) {

    static Drawing of(String html) {
      var figure = Element.parse(html);
      var bars = new ArrayList<Bar>();
      for (var e : figure.first("svg").children()) {
        if (e.tag().equals("a") || e.get("role").equals("group")) bars.add(bar(e));
      }
      return new Drawing(html, figure, bars).check();
    }

    private static Bar bar(Element e) {
      var column = e.first("svg");
      var rects = column.children();
      assertThat(rects.get(0).get("class")).isEqualTo("hit");
      var parts =
          rects.stream()
              .skip(1)
              .map(r -> new Part(r.get("class"), r.number("y"), r.number("height")))
              .toList();
      var runs = e.get("data-runs");
      return new Bar(
          e.get("href"),
          runs.isEmpty()
              ? List.of()
              : Arrays.stream(runs.split(" ")).map(Integer::parseInt).toList(),
          e.first("title").text().toString(),
          column.number("x"),
          column.number("width"),
          parts);
    }

    String name() {
      return figure.first("svg").get("aria-label");
    }

    int total() {
      return bars.stream().mapToInt(Bar::count).sum();
    }

    List<Element> of(String group, String tag) {
      return figure.first("svg").children().stream()
          .filter(e -> e.get("class").equals(group))
          .flatMap(e -> e.children().stream())
          .filter(e -> e.tag().equals(tag))
          .toList();
    }

    List<String> ticks() {
      return of("ticks", "text").stream().map(e -> e.text().toString()).toList();
    }

    List<String> marks() {
      return of("marks", "text").stream().map(e -> e.text().toString()).toList();
    }

    /** Where the mark {@code css} is, in percent. */
    double mark(String css) {
      var line = of("marks", "line").stream().filter(e -> e.get("class").equals(css)).toList();
      assertThat(line).hasSize(1);
      assertThat(line.get(0).get("x1")).isEqualTo(line.get(0).get("x2"));
      return line.get(0).number("x1");
    }

    /** The words of the line under the chart, with the parts of their swatches. */
    List<String> legend() {
      return figure.children().stream()
          .filter(e -> e.get("class").equals("legend"))
          .flatMap(e -> e.children().stream())
          .map(
              e ->
                  e.text().toString()
                      + e.first("svg").children().stream().map(r -> r.get("class")).toList())
          .toList();
    }

    /** Every rule that holds for any drawing. */
    private Drawing check() {
      assertThat(html)
          .startsWith("<figure class=\"kind-times\"><svg width=\"100%\" height=\"")
          .endsWith("</figure>\n")
          .doesNotContain("null", "NaN", "Infinity", " id=", "style=", "fill=", "viewBox")
          .doesNotContain("data-scope-id", "data-task-id", "<script")
          .doesNotContainPattern("<[^>]* on[a-z]+=")
          .doesNotContainPattern("[=\"](?!\\d+(\\.\\d\\d)?%\")[\\d.]+%");
      assertThat(figure.first("svg").get("role")).isEqualTo("group");
      for (var group : List.of("ticks", "marks")) {
        assertThat(html).contains("<g class=\"" + group + "\" aria-hidden=\"true\">");
      }
      assertThat(bars).isNotEmpty().hasSizeLessThanOrEqualTo(60);
      assertThat(ticks()).hasSizeBetween(2, 7).startsWith("0").doesNotHaveDuplicates();

      int fullest = bars.stream().mapToInt(Bar::count).max().orElseThrow();
      double right = 0;
      for (var bar : bars) {
        assertThat(bar.x()).isGreaterThanOrEqualTo(right - 0.011);
        right = bar.x() + bar.width();
        assertThat(right).isLessThanOrEqualTo(100.011);
        double y = BASE;
        for (var part : bar.parts()) {
          if (part.css().equals("hatch")) {
            assertThat(part.y()).isEqualTo(y);
          } else {
            assertThat(part.height()).isGreaterThanOrEqualTo(3);
            y -= part.height();
            assertThat(part.y()).isCloseTo(y, within(0.02));
          }
        }
        int kinds = (int) bar.css().stream().filter(c -> !c.equals("hatch")).count();
        assertThat(bar.height())
            .isCloseTo(Math.max(60.0 * bar.count() / fullest, 3 * kinds), within(0.02));
        if (bar.runs().isEmpty()) {
          assertThat(bar.href()).isEmpty();
          assertThat(bar.title()).endsWith(" in this page.");
        } else {
          assertThat(bar.href()).isEqualTo("#run-" + bar.runs().get(0));
          assertThat(bar.title()).contains(". Opens the slowest");
        }
      }
      boolean plain = bars.stream().allMatch(b -> b.css().equals(List.of("ok")));
      assertThat(legend().isEmpty()).isEqualTo(plain);
      return this;
    }
  }

  // ── building ───────────────────────────────────────────────────────────────

  /** The drawings, some of them empty, of the kinds of {@code model} by their keys. */
  static Map<String, String> renderAll(TraceModel model, ToIntFunction<Run> number) {
    var summary = RecordingSummary.of(model, SlowCancel.DEFAULT_THRESHOLD);
    var words = new OverviewWords(summary, SlowCancel.Context.of(model));
    var all = new LinkedHashMap<String, String>();
    for (var kind : summary.kinds()) {
      var sb = new StringBuilder();
      DurationHistogram.render(sb, kind, words, number);
      all.put(kind.key(), sb.toString());
    }
    return all;
  }

  static String html(List<ScopeRecord> scopes, ToIntFunction<Run> number) {
    var all = renderAll(new TraceModel(scopes), number);
    assertThat(all).hasSize(1);
    return all.values().iterator().next();
  }

  static String html(List<ScopeRecord> scopes) {
    return html(scopes, BY_ID);
  }

  private static Drawing draw(List<ScopeRecord> scopes) {
    return Drawing.of(html(scopes));
  }

  private static Drawing draw(ScopeRecord... scopes) {
    return draw(List.of(scopes));
  }

  /** One run of a task that succeeded for each of {@code nanos}, numbered from 1. */
  static List<ScopeRecord> took(LongStream nanos) {
    long[] all = nanos.toArray();
    return IntStream.range(0, all.length).mapToObj(i -> lasting(all[i], s(i + 1).of())).toList();
  }

  private static List<ScopeRecord> took(long... nanos) {
    return took(LongStream.of(nanos));
  }

  private static ScopeRecord lasting(long nanos, ScopeRecord s) {
    return new ScopeRecord(
        s.scopeId(),
        s.name(),
        s.ownerThreadName(),
        s.ownerThreadId(),
        T0,
        T0.plusNanos(nanos),
        s.tasks(),
        s.parent(),
        s.cancelTime(),
        null,
        s.joiner(),
        s.cancelCause(),
        s.timeout());
  }

  static LongStream times(int n, long nanos) {
    return LongStream.range(0, n).map(i -> nanos);
  }

  private static ScopeRecord run(long id, int ms, TaskRecord... tasks) {
    return s(id).joiner(AWAIT_ALL).close(ms).of(tasks);
  }

  /** Kept a cancelled task running for over 100 ms, and failed. */
  private static ScopeRecord ignoredAndFailed(long id, int ms) {
    return s(id)
        .joiner(AWAIT_ALL)
        .close(ms)
        .cancel(5, JOINER)
        .of(failed(1, 1, 0, 5), cancelled(2, 2, 0, ms - 1));
  }

  /** Runs in 60 bins of 10 ms. */
  static List<ScopeRecord> sixtyBins(int n) {
    return IntStream.range(0, n)
        .mapToObj(
            i -> {
              int ms = i % 60 * 10 + 5;
              if (i % 97 == 0 && ms > 150) return ignoredAndFailed(i + 1, ms);
              return i % 10 == 0
                  ? run(i + 1, ms, failed(1, 1, 0, 1))
                  : run(i + 1, ms, ok(1, 1, 0, 1));
            })
        .toList();
  }

  static List<ScopeRecord> withOutlier() {
    return took(
        LongStream.concat(
            LongStream.range(0, 99).map(i -> (90 + i % 20) * MS), LongStream.of(100 * SECOND)));
  }

  // ── which runs ─────────────────────────────────────────────────────────────

  @Test
  void underFiveClosedRunsThereIsNoDrawing() {
    var four = new ArrayList<>(took(times(4, 10 * MS)));
    assertThat(html(four)).isEmpty();

    four.add(s(5).close(null).of());
    assertThat(html(four)).isEmpty();
    assertThat(html(List.of(s(1).close(null).of()))).isEmpty();
  }

  @Test
  void fiveRunsHaveBarsAndTheMedianOnly() {
    var drawing = draw(took(10 * MS, 20 * MS, 30 * MS, 40 * MS, 50 * MS));

    assertThat(drawing.bars()).hasSize(5);
    assertThat(drawing.total()).isEqualTo(5);
    assertThat(drawing.marks()).containsExactly("usually 30.00ms");
    assertThat(drawing.name())
        .isEqualTo("How long 5 runs of a took: usually 30.00ms, the slowest 50.00ms.");
    assertThat(drawing.legend()).isEmpty();
  }

  @Test
  void aRunWithNoRecordedEndIsInNoBar() {
    var scopes = new ArrayList<>(took(times(5, 10 * MS)));
    scopes.add(s(6).close(null).of());

    var drawing = draw(scopes);

    assertThat(drawing.total()).isEqualTo(5);
    assertThat(drawing.bars().get(0).runs()).containsExactly(1, 2, 3, 4, 5);
  }

  @Test
  void aClosedRunWithATaskThatDoesNotEndIsDrawn() {
    var scopes = new ArrayList<>(took(times(5, 10 * MS)));
    scopes.add(run(6, 10, running(1, 1, 0)));

    var bar = draw(scopes).bars().get(0);

    assertThat(bar.title())
        .isEqualTo(
            "6 runs took 10ms or more and under 10.20ms: 5 succeeded, 1 unfinished. Opens the"
                + " slowest.");
    assertThat(bar.css()).containsExactly("failed", "ok");
  }

  @Test
  void aNegativeDurationCountsAsZero() {
    var some = draw(took(-5 * MS, 10, 20, 30, 40));
    assertThat(some.bars().get(0).x()).isZero();
    assertThat(some.total()).isEqualTo(5);

    var all = draw(took(times(20, -MS)));
    assertThat(all.name())
        .isEqualTo(
            "How long 20 runs of a took: usually 0ns, 95% took at most 0ns, the slowest 0ns.");
    assertThat(all.marks()).containsExactly("95% took at most 0ns", "usually 0ns");
    assertThat(all.bars().get(0).title()).startsWith("20 runs took 0 or more and under 1ns: ");
  }

  // ── bars and axis ──────────────────────────────────────────────────────────

  /** The width of a bin in percent is that of a bar. */
  private static void bins(
      String html, int runs, int bins, int bars, int fullest, String... firstTicks) {
    var drawing = Drawing.of(html);
    assertThat(drawing.total()).isEqualTo(runs);
    assertThat(drawing.bars().get(0).width()).isCloseTo(100.0 / bins, within(0.01));
    if (bars > 0) assertThat(drawing.bars()).hasSize(bars);
    if (fullest > 0) {
      assertThat(drawing.bars().stream().mapToInt(Bar::count).max()).hasValue(fullest);
    }
    assertThat(drawing.ticks()).startsWith(firstTicks);
  }

  @Test
  void theFixture() throws Exception {
    var all = renderAll(JfrParser.parse(resource("recordings/v0.8.0-findings.jfr")), BY_ID);
    assertThat(all).containsOnlyKeys("order", "quote", "ship", "audit");

    bins(all.get("order"), 30, 31, 4, 26, "0", "100ms", "200ms", "300ms");
    bins(all.get("audit"), 5, 25, 0, 0, "0");
    bins(all.get("ship"), 30, 53, 0, 0, "0", "10ms", "20ms");
    bins(all.get("quote"), 30, 38, 0, 0, "0", "1ms", "2ms", "3ms");
    assertThat(steps(all.get("order"))).isEqualTo(10 * MS);
    assertThat(steps(all.get("audit"))).isEqualTo(50 * US);
    assertThat(steps(all.get("ship"))).isEqualTo(MS);
    assertThat(steps(all.get("quote"))).isEqualTo(100 * US);
    assertThat(Drawing.of(all.get("order")).legend())
        .containsExactly(
            "ignored a cancel[ignored, hatch]", "did not succeed[failed]", "succeeded[ok]");
  }

  /** From the first bar's words. */
  private static long steps(String html) {
    var m = Pattern.compile("took (\\S+) or more and under (\\S+):").matcher(html);
    assertThat(m.find()).isTrue();
    return nanos(m.group(2)) - nanos(m.group(1));
  }

  private static long nanos(String label) {
    var m = Pattern.compile("([\\d.]+)(ns|µs|ms|s)?").matcher(label);
    assertThat(m.matches()).as(label).isTrue();
    long unit =
        switch (m.group(2)) {
          case "µs" -> US;
          case "ms" -> MS;
          case "s" -> SECOND;
          case null, default -> 1;
        };
    return Math.round(Double.parseDouble(m.group(1)) * unit);
  }

  @Test
  void aRunOnAnEdgeIsInTheBinThatStartsThere() {
    // 60 bins of 10 ms
    var drawing = draw(took(20 * MS - 1, 20 * MS, 30 * MS - 1, 30 * MS, 599 * MS));

    assertThat(drawing.bars()).extracting(Bar::count).containsExactly(1, 2, 1, 1);
    assertThat(drawing.bars().get(1).title())
        .isEqualTo("2 runs took 20ms or more and under 30ms: 2 succeeded. Opens the slowest.");
    assertThat(drawing.bars().get(1).x()).isCloseTo(100 * 2 / 60.0, within(0.01));
    assertThat(drawing.bars().get(3).x() + drawing.bars().get(3).width())
        .isCloseTo(100, within(0.011));
  }

  @Test
  void aStepIsTheSmallestThatGivesAtMostSixtyBins() {
    bins(html(took(times(5, 59 * MS))), 5, 60, 1, 5, "0", "20ms");
    // 61 bins of 1 ms would be needed
    bins(html(took(times(5, 60 * MS))), 5, 31, 1, 5, "0", "20ms");
    bins(html(took(times(5, 60 * MS - 1))), 5, 60, 1, 5, "0", "20ms");
  }

  @Test
  void runsOfOneLengthAreOneBarNearTheEndWithTheMedianInIt() {
    var drawing = draw(took(times(30, 100 * MS)));

    assertThat(drawing.bars()).hasSize(1);
    var bar = drawing.bars().get(0);
    assertThat(bar.x() + bar.width()).isCloseTo(100, within(0.01));
    assertThat(drawing.mark("p50")).isBetween(bar.x() - 0.01, 100.0);
    assertThat(drawing.mark("p95")).isEqualTo(drawing.mark("p50"));
  }

  @Test
  void veryLongAndVeryShortRuns() {
    for (long unit : new long[] {0, 1, 7, 59, 60, 999, 3600 * SECOND, 100_000 * SECOND}) {
      var drawing = draw(took(LongStream.rangeClosed(1, 25).map(i -> i * unit)));
      assertThat(drawing.total()).isEqualTo(25);
      assertThat(drawing.ticks()).hasSizeBetween(2, 6);
    }
    assertThat(draw(took(times(5, 0))).ticks()).containsExactly("0", "1ns");
    assertThat(draw(took(times(5, 5 * 3600 * SECOND))).ticks())
        .containsExactly("0", "5000s", "10000s", "15000s");
  }

  @Test
  void heightsAreLinearAndNoPartIsUnderThreePixels() {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(run(1, 100, failed(1, 1, 0, 1)));
    for (int i = 2; i <= 150; i++) scopes.add(run(i, 100));
    for (int i = 151; i <= 225; i++)
      scopes.add(run(i, 55, i <= 200 ? new TaskRecord[0] : failing()));
    scopes.add(run(226, 30));

    var bars = draw(scopes).bars();

    assertThat(bars).extracting(Bar::count).containsExactly(1, 75, 150);
    assertThat(bars.get(0).parts()).containsExactly(new Part("ok", 87, 3));
    assertThat(bars.get(1).parts())
        .containsExactly(new Part("failed", 80, 10), new Part("ok", 60, 20));
    assertThat(bars.get(2).parts())
        .containsExactly(new Part("failed", 87, 3), new Part("ok", 30, 57));
  }

  @Test
  void theSmallPartOfABarCanBeAnyOfThem() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= 149; i++) scopes.add(run(i, 100, failing()));
    scopes.add(run(150, 100));

    assertThat(draw(scopes).bars().get(0).parts())
        .containsExactly(new Part("failed", 33, 57), new Part("ok", 30, 3));
  }

  private static TaskRecord[] failing() {
    return new TaskRecord[] {failed(1, 1, 0, 1)};
  }

  // ── one run far slower than the rest ───────────────────────────────────────

  @Test
  void oneRunFarSlowerThanTheRestCutsTheAxis() {
    var drawing = draw(withOutlier());

    var bars = drawing.bars();
    var last = bars.get(bars.size() - 1);
    assertThat(last.title())
        .isEqualTo(
            "1 run took 220ms or more, the slowest 100.000s: 1 succeeded. Opens the slowest.");
    assertThat(last.runs()).containsExactly(100);
    assertThat(last.x() + last.width()).isEqualTo(100);
    assertThat(last.x()).isGreaterThan(86);
    assertThat(bars).hasSizeGreaterThan(4);
    assertThat(bars.get(0).width()).isCloseTo(85.0 / 44, within(0.01));
    assertThat(bars.subList(0, bars.size() - 1)).allMatch(b -> b.x() + b.width() < 85.02);
    assertThat(drawing.total()).isEqualTo(100);
    assertThat(drawing.ticks()).containsExactly("0", "50ms", "100ms", "150ms", "200ms", "longer");
    assertThat(drawing.mark("p95")).isCloseTo(85 * 108 / 220.0, within(0.01));
  }

  @Test
  void theAxisIsCutOnlyOverTenTimesThe95thPercentile() {
    var at = draw(took(LongStream.concat(times(99, 10 * MS), LongStream.of(100 * MS))));
    assertThat(at.ticks()).doesNotContain("longer");
    assertThat(at.bars().get(1).x() + at.bars().get(1).width()).isCloseTo(100, within(0.011));

    var over = draw(took(LongStream.concat(times(99, 10 * MS), LongStream.of(100 * MS + 1))));
    assertThat(over.ticks()).endsWith("longer");
    assertThat(over.bars().get(1).title()).contains("the slowest 100.00ms");
  }

  @Test
  void aCutAxisHasAtMostFiftyNineBinsAndTheOneAfter() {
    // To twice the 95th percentile: 59 bins of 2 ns, where 60 would be too many
    var most = draw(took(LongStream.concat(times(99, 58), LongStream.of(SECOND))));
    assertThat(most.ticks()).endsWith("longer");
    assertThat(most.bars().get(0).width()).isCloseTo(85.0 / 59, within(0.01));

    var over = draw(took(LongStream.concat(times(99, 59), LongStream.of(SECOND))));
    assertThat(over.bars().get(0).width()).isCloseTo(85.0 / 24, within(0.01));
  }

  @Test
  void aCutWhenMostRunsTookNoTime() {
    var drawing = draw(took(LongStream.concat(times(30, 0), LongStream.of(5))));

    assertThat(drawing.ticks()).containsExactly("0", "1ns", "longer");
    assertThat(drawing.bars()).extracting(Bar::count).containsExactly(30, 1);
  }

  @Test
  void underTwentyRunsTheAxisIsNeverCut() {
    var drawing = draw(took(LongStream.concat(times(9, 100 * MS), LongStream.of(100 * SECOND))));

    assertThat(drawing.bars()).extracting(Bar::count).containsExactly(9, 1);
    assertThat(drawing.bars().get(0).x()).isZero();
    assertThat(drawing.bars().get(1).x() + drawing.bars().get(1).width())
        .isCloseTo(100, within(0.011));
    assertThat(drawing.ticks()).doesNotContain("longer");
  }

  // ── outcomes ───────────────────────────────────────────────────────────────

  @Test
  void eachRunIsCountedOnceByTheFirstThatApplies() {
    var bar =
        draw(
                ignoredAndFailed(1, 500),
                // Ignored a cancel, but its join() had its answer
                s(2).joiner(ALL_UNTIL).close(500).cancel(5, JOINER).of(cancelled(1, 1, 0, 499)),
                run(3, 500, failed(1, 1, 0, 1)),
                s(4).close(500).cancel(490, TIMEOUT).of(cancelled(1, 1, 0, 495)),
                run(5, 500, ok(1, 1, 0, 1)),
                run(6, 500, ok(1, 1, 0, 1)))
            .bars()
            .get(0);

    assertThat(bar.title())
        .isEqualTo(
            "6 runs took 500ms or more and under 510ms: 3 succeeded, 2 failed, 1 timed out; 2"
                + " ignored a cancel. Opens the slowest.");
    assertThat(bar.parts())
        .containsExactly(
            new Part("ignored", 70, 20),
            new Part("hatch", 70, 20),
            new Part("failed", 50, 20),
            new Part("ok", 30, 20));
  }

  @Test
  void everyOtherVerdictDidNotSucceed() {
    var scopes =
        List.of(
            run(1, 100, failed(1, 1, 0, 1)),
            s(2).joiner(ALL_UNTIL).close(100).of(failed(1, 1, 0, 1)),
            s(3).close(100).of(failed(1, 1, 0, 1)),
            s(4).close(100).cancel(50, TIMEOUT).of(),
            s(5).close(100).cancel(50, "close").of(),
            s(6).close(100).of(cancelled(1, 1, 0, 1)),
            s(7).close(100).of(running(1, 1, 0)));
    assertThat(Run.of(new TraceModel(scopes)))
        .extracting(r -> RunVerdict.of(r, r.root()))
        .doesNotHaveDuplicates()
        .doesNotContain(RunVerdict.SUCCEEDED);

    var drawing = draw(scopes);

    assertThat(drawing.bars().get(0).css()).containsExactly("failed");
    assertThat(drawing.legend()).containsExactly("did not succeed[failed]");
  }

  // ── marks ──────────────────────────────────────────────────────────────────

  @Test
  void the95thPercentileIsMarkedFromTwentyRuns() {
    var nineteen = draw(took(LongStream.rangeClosed(1, 19).map(i -> i * MS)));
    assertThat(nineteen.marks()).containsExactly("usually 10.00ms");
    assertThat(nineteen.name()).doesNotContain("95%");

    var twenty = draw(took(LongStream.rangeClosed(1, 20).map(i -> i * MS)));
    assertThat(twenty.marks()).containsExactly("95% took at most 19.00ms", "usually 10.50ms");
    assertThat(twenty.name())
        .isEqualTo(
            "How long 20 runs of a took: usually 10.50ms, 95% took at most 19.00ms, the slowest"
                + " 20.00ms.");
    // 41 bins of 500 µs
    assertThat(twenty.mark("p50")).isCloseTo(100 * 10.5 / 20.5, within(0.01));
    assertThat(twenty.mark("p95")).isCloseTo(100 * 19 / 20.5, within(0.01));
  }

  @Test
  void aLabelEndsAtALineRightOfTheMiddleAndStartsAtAnyOther() {
    var left = draw(took(MS, MS, MS, 10 * MS, 10 * MS)).of("marks", "text").get(0);
    assertThat(left.get("class")).isEqualTo("start");
    assertThat(left.get("dx")).isEqualTo("3");

    var right = draw(took(MS, 9 * MS, 9 * MS, 10 * MS, 10 * MS)).of("marks", "text").get(0);
    assertThat(right.get("class")).isEqualTo("end");
    assertThat(right.get("dx")).isEqualTo("-3");
  }

  // ── links ──────────────────────────────────────────────────────────────────

  @Test
  void aBarOpensTheSlowestRunThePageHolds() {
    var scopes = took(500 * US, 502 * US, 501 * US, 502 * US, 500 * US, 100 * US, 200 * US);

    assertThat(draw(scopes).bars().get(2).runs()).containsExactly(2, 4, 3, 1, 5);

    // Equally slow runs: opening either opens the slowest
    var one = Drawing.of(html(scopes, r -> r.root().scopeId() == 2 ? 0 : BY_ID.applyAsInt(r)));
    assertThat(one.bars().get(2).runs()).containsExactly(4, 3, 1, 5);
    assertThat(one.bars().get(2).title())
        .isEqualTo("5 runs took 500µs or more and under 510µs: 5 succeeded. Opens the slowest.");

    var some = Drawing.of(html(scopes, r -> r.root().scopeId() == 3 ? 7 : 0));
    assertThat(some.bars().get(2).runs()).containsExactly(7);
    assertThat(some.bars().get(2).title())
        .isEqualTo(
            "5 runs took 500µs or more and under 510µs: 5 succeeded. Opens the slowest that is in"
                + " this page.");
    assertThat(some.bars().get(0).title())
        .isEqualTo(
            "1 run took 100µs or more and under 110µs: 1 succeeded. It is not in this page.");
  }

  @Test
  void barsWithNoHeldRunAreNoLinks() {
    var html = html(sixtyBins(600), NONE);

    assertThat(html).doesNotContain("<a", "href", "data-runs");
    var drawing = Drawing.of(html);
    assertThat(drawing.total()).isEqualTo(600);
    assertThat(drawing.legend()).hasSize(3);
    assertThat(drawing.bars()).allMatch(b -> b.title().endsWith(" None of them is in this page."));
  }

  // ── names, size and locale ─────────────────────────────────────────────────

  private static List<ScopeRecord> named(String name) {
    return LongStream.rangeClosed(1, 5).mapToObj(i -> s(i, name).close(10).of()).toList();
  }

  @Test
  void namesAreEscapedAndCut() {
    assertThat(html(named("<b>&\"\n\uD800")))
        .contains("aria-label=\"How long 5 runs of &lt;b&gt;&amp;&quot;\n\uFFFD took: ");
    assertThat(draw(named("  ")).name()).startsWith("How long 5 runs of (unnamed) took: ");
    assertThat(draw(named("w".repeat(200))).name())
        .startsWith("How long 5 runs of " + "w".repeat(59) + "… took: ");
  }

  @Test
  void theOutputDoesNotDependOnTheLocale() {
    var html = html(sixtyBins(1000));
    var before = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"));
      assertThat(html(sixtyBins(1000))).isEqualTo(html);
    } finally {
      Locale.setDefault(before);
    }
  }

  @Test
  void aThousandRunsAreUnder25Kilobytes() {
    var html = html(sixtyBins(1000));

    assertThat(Drawing.of(html).bars()).hasSize(60);
    assertThat(html.getBytes(StandardCharsets.UTF_8)).hasSizeLessThan(25_000);

    // Only the lists of runs and the counts grow
    var small = html(sixtyBins(6000), NONE).replaceAll("[\\d.,]+", "");
    var large = html(sixtyBins(60_000), NONE).replaceAll("[\\d.,]+", "");
    assertThat(large).hasSameSizeAs(small);
  }

  /** The most words a bar can have: every verdict in each, and one that ignored a cancel. */
  @Test
  void aThousandRunsOfEveryVerdictAreUnder36Kilobytes() {
    var html =
        html(
            IntStream.range(0, 1000)
                .mapToObj(i -> ofVerdict(i / 60 % 9, i + 1, i % 60 * 100 + 50))
                .toList());

    var bars = Drawing.of(html).bars();
    assertThat(bars).hasSize(60);
    assertThat(bars.get(59).title())
        .contains(
            "succeeded", "failed", "timed out", "cancelled", "unfinished", "ignored a cancel");
    assertThat(html.getBytes(StandardCharsets.UTF_8)).hasSizeLessThan(36_000);
  }

  private static ScopeRecord ofVerdict(int which, long id, int ms) {
    return switch (which) {
      case 0 -> run(id, ms, ok(1, 1, 0, 1));
      case 1 -> run(id, ms, failed(1, 1, 0, 1));
      case 2 -> s(id).joiner(ALL_UNTIL).close(ms).of(failed(1, 1, 0, 1));
      case 3 -> s(id).close(ms).of(failed(1, 1, 0, 1));
      case 4 -> s(id).close(ms).cancel(5, TIMEOUT).of();
      case 5 -> s(id).close(ms).cancel(5, "close").of();
      case 6 -> s(id).close(ms).of(cancelled(1, 1, 0, 1));
      case 7 -> s(id).close(ms).of(running(1, 1, 0));
      default -> ignoredAndFailed(id, ms);
    };
  }

  // ── recordings ─────────────────────────────────────────────────────────────

  @Test
  void everyRecordingIsDrawnOrNot() throws Exception {
    int drawn = 0;
    try (var files = Files.list(resource("recordings"))) {
      for (var file : files.filter(f -> f.toString().endsWith(".jfr")).sorted().toList()) {
        var model = JfrParser.parse(file);
        var all = renderAll(model, BY_ID);
        for (var kind : KindSummary.of(Run.of(model), SlowCancel.Context.of(model))) {
          var html = all.get(kind.key());
          if (kind.duration().n() < 5) {
            assertThat(html).isEmpty();
          } else {
            assertThat(Drawing.of(html).total()).isEqualTo(kind.duration().n());
            drawn++;
          }
        }
      }
    }
    assertThat(drawn).isGreaterThanOrEqualTo(4);
  }

  @Test
  void theStylesheetIsOnlyOfTheFigure() {
    var rules = DurationHistogram.STYLESHEET.replace(RunStyles.IGNORED_TEXT, "");
    assertThat(rules).hasSizeLessThan(DurationHistogram.STYLESHEET.length());
    var selectors =
        Pattern.compile("([^{}]+)\\{[^{}]*}")
            .matcher(rules)
            .results()
            .flatMap(m -> Stream.of(m.group(1).split(",")))
            .map(String::strip)
            .toList();
    assertThat(selectors).isNotEmpty().allMatch(s -> s.startsWith(".kind-times"));
    // Colours are variables, or patterns made of them
    assertThat(rules).doesNotContainPattern("(fill|stroke): (?!none|var\\(--|url\\(#clock-hatch)");
  }

  /** The figure has no rules of its own for its legend. */
  @Test
  void theLegendsRulesAreInThePagesStylesheet() {
    assertThat(DurationHistogram.STYLESHEET).doesNotContain("legend");
    assertThat(ReportStyles.HEAD).contains("\n.legend {", "\n.legend-item {");
  }

  @Test
  void theReportOfARecordingOfManyRunsHasIt() throws Exception {
    var model = JfrParser.parse(resource("recordings/v0.8.0-findings.jfr"));
    assertThat(HtmlRenderer.render(model)).contains("<figure class=\"kind-times\"");
  }
}
