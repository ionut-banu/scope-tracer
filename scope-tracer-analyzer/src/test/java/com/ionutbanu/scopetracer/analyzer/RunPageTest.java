package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.count;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.withoutTraceData;
import static com.ionutbanu.scopetracer.analyzer.RepeatedScopeStatsTest.T0;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ionutbanu.scopetracer.analyzer.model.CallSite;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import com.ionutbanu.scopetracer.core.events.ScopeCancelledEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The run view as a page (#414): what is in it, in what order and under which ids. What its script
 * does is in {@link RunPageBrowserTest}, its colours in {@link RunPageThemeTest}.
 */
class RunPageTest {

  private static final Duration SLOW = SlowCancel.DEFAULT_THRESHOLD;
  private static final String AWAIT_ALL = "Joiner.awaitAllSuccessfulOrThrow";
  private static final String JOINER = ScopeCancelledEvent.CAUSE_JOINER;
  private static final Pattern ID = Pattern.compile("\\sid=\"([^\"]*)\"");

  // ── models, also those of the browser and theme tests ──────────────────────

  static String render(TraceModel model) {
    return render(model, SLOW);
  }

  static String render(TraceModel model, Duration slowCancel) {
    return RunPage.render(model, Run.of(model), slowCancel);
  }

  static TaskRecord ok(long id, String name, int forkMs, int endMs) {
    return task(id, name, forkMs, endMs, new TaskOutcome.Success());
  }

  static TaskRecord task(long id, String name, int forkMs, Integer endMs, TaskOutcome outcome) {
    return RepeatedScopeStatsTest.task(id, name, null, forkMs, endMs, outcome);
  }

  private static TaskRecord failed(long id, String name, int forkMs, int endMs) {
    return task(id, name, forkMs, endMs, new TaskOutcome.Failed("java.lang.Error", "no", "at x"));
  }

  static ScopeRecord scope(long id, String name, int openMs, Integer closeMs, TaskRecord... tasks) {
    return scope(id, name, openMs, closeMs, null, -1, null, tasks);
  }

  /**
   * A scope that awaits all.
   *
   * @param cancelMs its joiner's cancel, made by the task {@code by}, or {@code null}.
   */
  static ScopeRecord scope(
      long id,
      String name,
      int openMs,
      Integer closeMs,
      Integer cancelMs,
      long by,
      ScopeRecord.ParentRef parent,
      TaskRecord... tasks) {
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
        cancelMs == null ? null : 100 + by,
        AWAIT_ALL,
        cancelMs == null ? null : JOINER,
        null);
  }

  /**
   * A run that fails, of three scopes with ids {@code id}, {@code id + 1} and {@code id + 2}. Task
   * 2 opens a scope in which task 1 fails; that cancels the task beside it, task 2 rethrows, and
   * the root's joiner cancels task 3, which runs on for 200 ms. Task 4 never starts, and task 1 had
   * returned.
   */
  static List<ScopeRecord> failingRun(long id, String name, int at) {
    var stop = new TaskOutcome.Cancelled();
    return List.of(
        scope(
            id,
            name,
            at,
            at + 300,
            at + 60,
            2,
            null,
            ok(1, "prepare", at + 1, at + 20),
            failed(2, "pay", at + 2, at + 60),
            task(3, "ship", at + 3, at + 260, stop),
            task(4, "late", at + 61, null, null)),
        scope(
            id + 1,
            "payment",
            at + 10,
            at + 55,
            at + 50,
            1,
            new ScopeRecord.ParentRef(id, name, 2),
            failed(1, "fraud", at + 11, at + 50),
            task(2, "card", at + 12, at + 52, stop)),
        scope(
            id + 2,
            "shipping",
            at + 11,
            at + 250,
            new ScopeRecord.ParentRef(id, name, 3),
            ok(1, "label", at + 12, at + 40)));
  }

  private static ScopeRecord scope(
      long id,
      String name,
      int openMs,
      int closeMs,
      ScopeRecord.ParentRef parent,
      TaskRecord... tasks) {
    return scope(id, name, openMs, closeMs, null, -1, parent, tasks);
  }

  static TraceModel model(ScopeRecord... scopes) {
    return new TraceModel(List.of(scopes));
  }

  private static ScopeRecord good(long id, String name) {
    int at = (int) id * 1000;
    return scope(id, name, at, at + 50, ok(1, "a", at + 1, at + 20), ok(2, "b", at + 1, at + 40));
  }

  private static ScopeRecord unclosed(long id, String name) {
    int at = (int) id * 1000;
    return scope(id, name, at, null, task(1, "a", at + 1, null, null));
  }

  private static TraceModel goodRuns(int n) {
    return new TraceModel(IntStream.rangeClosed(1, n).mapToObj(i -> good(i, "r" + i)).toList());
  }

  /** One scope of which {@code failures} tasks fail, so with one step for each and two more. */
  static ScopeRecord manySteps(long id, String name, int at, int failures) {
    return scope(
        id,
        name,
        at,
        at + failures + 50,
        IntStream.rangeClosed(1, failures)
            .mapToObj(i -> failed(i, "part-" + i, at + 1, at + 1 + i))
            .toArray(TaskRecord[]::new));
  }

  private static List<TraceModel> recordings() throws Exception {
    try (var files = Files.list(TestRecordings.resource("recordings"))) {
      var models = new ArrayList<TraceModel>();
      for (var jfr : files.filter(p -> p.toString().endsWith(".jfr")).sorted().toList()) {
        var model = JfrParser.parse(jfr);
        int runs = Run.of(model).size();
        if (runs > 0 && runs <= RunPage.MAX_RUNS) models.add(model);
      }
      return models;
    }
  }

  // ── reading a page ─────────────────────────────────────────────────────────

  private static List<String> articles(String html) {
    var all = new ArrayList<String>();
    int at = html.indexOf("<article");
    while (at >= 0) {
      int end = html.indexOf("</article>", at);
      all.add(html.substring(at, end));
      at = html.indexOf("<article", end);
    }
    return all;
  }

  private static String between(String text, String from, String to) {
    int start = text.indexOf(from);
    assertThat(start).as(from).isNotNegative();
    int end = text.indexOf(to, start + from.length());
    assertThat(end).as(to).isNotNegative();
    return text.substring(start + from.length(), end);
  }

  /** The body, without the head: the stylesheet has the names of classes a page may not use. */
  private static String body(String html) {
    return html.substring(html.indexOf("<body>"));
  }

  private static void inOrder(String text, String... parts) {
    int at = 0;
    for (var part : parts) {
      int next = text.indexOf(part, at);
      assertThat(next).as("%s, after the part before it", part).isNotNegative();
      at = next + part.length();
    }
  }

  private static List<String> found(Pattern pattern, String text) {
    return pattern.matcher(text).results().map(r -> r.group(1)).toList();
  }

  /** The parts of one run as the merged classes write them. */
  private record Parts(Run run, List<RunStory.Step> steps, RunWords words, SlowCancel.Context c) {
    static Parts of(TraceModel model, int n) {
      var context = new SlowCancel.Context(model.recordingEnd(), SLOW);
      var run = Run.of(model).get(n - 1);
      var steps = RunStory.of(run, context);
      return new Parts(run, steps, new RunWords(run, steps, context), context);
    }

    String diagram() {
      var sb = new StringBuilder();
      CauseDiagram.render(sb, run, steps, words, c);
      return sb.toString();
    }

    String clock() {
      var sb = new StringBuilder();
      RunTimeline.render(sb, run, steps, words, c);
      return sb.toString();
    }
  }

  // ── the range, and the same page each time ─────────────────────────────────

  @Test
  void onlyOneToTwelveRunsAreRendered() {
    assertThat(RunPage.MAX_RUNS).isEqualTo(12);
    assertThatThrownBy(() -> render(model())).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> render(goodRuns(13))).isInstanceOf(IllegalArgumentException.class);
    assertThat(articles(render(goodRuns(1)))).hasSize(1);
    assertThat(articles(render(goodRuns(12)))).hasSize(12);
  }

  @Test
  void theSameModelGivesTheSamePageUnderAnyLocale() {
    var model = new TraceModel(failingRun(1, "order", 0));
    var page = render(model);
    var before = Locale.getDefault();
    try {
      Locale.setDefault(Locale.GERMANY);
      assertThat(render(model)).isEqualTo(page);
    } finally {
      Locale.setDefault(before);
    }
  }

  // ── the page from the top ──────────────────────────────────────────────────

  @Test
  void thePartsAreInOrder() {
    var scopes = new ArrayList<>(failingRun(1, "order", 0));
    scopes.addAll(failingRun(4, "order", 1000));
    scopes.add(unclosed(9, "open"));
    var html = render(new TraceModel(scopes));

    inOrder(
        html,
        "<head>",
        ReportScript.cspMeta(ReportScript.RUN_SCRIPT),
        "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">",
        ReportStyles.HEAD,
        CauseDiagram.STYLESHEET,
        RunTimeline.STYLESHEET,
        "</style>",
        "<body>",
        "<h1>scope-tracer report</h1>",
        "<div id=\"recording-notice\"",
        "<p class=\"summary\">",
        "<nav aria-label=\"Runs\"",
        "<article class=\"run\" id=\"run-1\"",
        "<article class=\"run\" id=\"run-2\"",
        "<article class=\"run\" id=\"run-3\"",
        "<section id=\"repeated-scopes\">",
        "id=\"export-json\"",
        "<script type=\"application/json\" id=\"trace-data\">",
        "<script>" + ReportScript.RUN_SCRIPT + "</script>",
        "</html>");
    assertThat(body(html))
        .doesNotContain("class=\"legend\"")
        .doesNotContain("id=\"search\"")
        .doesNotContain("filter-bar")
        .doesNotContain("overview-label")
        .doesNotContain("class=\"tree\"")
        .doesNotContain("class=\"timeline\"");
  }

  @Test
  void aRunIsToldInOrderByTheMergedParts() {
    var model = new TraceModel(failingRun(1, "order", 0));
    var parts = Parts.of(model, 1);
    var article = articles(render(model)).get(0);

    inOrder(
        article,
        "<h2 class=\"headline\">" + parts.words().headline() + "</h2>",
        parts.words().lede(),
        parts.diagram(),
        "<ol class=\"steps\"",
        parts.clock(),
        "<details class=\"exact\"><summary>Exact numbers</summary>");
    assertThat(count(article, "<h2 class=\"headline\">")).isEqualTo(1);
    assertThat(count(article, "The same run on a clock")).isEqualTo(1);
  }

  @Test
  void anEmptyLedeHasNoElement() {
    var plain = model(scope(1, "one", 0, 50));
    assertThat(Parts.of(plain, 1).words().lede()).isEmpty();
    assertThat(render(plain)).doesNotContain("<p class=\"lede\">");
    assertThat(render(new TraceModel(failingRun(1, "order", 0)))).contains("<p class=\"lede\">");
  }

  @Test
  void oneRunHasNoStrip() {
    var html = body(render(new TraceModel(failingRun(1, "order", 0))));
    assertThat(html).doesNotContain("<nav").doesNotContain("class=\"summary\"");
  }

  @Test
  void severalRunsHaveAStripInOrder() {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(good(1, "same"));
    scopes.addAll(failingRun(2, "same", 2000));
    scopes.add(unclosed(5, "open"));
    scopes.add(scope(6, "backwards", 6000, 5990, ok(1, "a", 6001, 6002)));
    scopes.add(good(7, " "));
    var model = new TraceModel(scopes);

    var links = between(render(model), "<nav", "</nav>").split("<a ", -1);
    assertThat(links).hasSize(6);
    var runs = Run.of(model);
    for (int n = 1; n <= 5; n++) {
      var parts = Parts.of(model, n);
      var root = runs.get(n - 1).root();
      var link = links[n];
      assertThat(link).startsWith("href=\"#run-" + n + "\"");
      var text = text("<a " + link);
      assertThat(text)
          .startsWith(n + " " + parts.words().scopeName(root).strip())
          .contains(RunWords.verdict(RunVerdict.of(runs.get(n - 1), root)));
    }
    assertThat(text("<a " + links[1])).isEqualTo("1 same succeeded 50.00ms");
    assertThat(text("<a " + links[2])).isEqualTo("2 same failed 300.00ms");
    assertThat(text("<a " + links[3])).isEqualTo("3 open unfinished");
    assertThat(text("<a " + links[4])).isEqualTo("4 backwards succeeded");
    assertThat(text("<a " + links[5])).startsWith("5 scope #7 ");
  }

  private static String text(String html) {
    return html.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").strip();
  }

  @Test
  void theColourOfALinkFollowsTheVerdict() {
    var css =
        Map.of(
            RunVerdict.SUCCEEDED, "success",
            RunVerdict.FAILED, "failed",
            RunVerdict.FAILED_WITHOUT_THROWING, "failed",
            RunVerdict.FAILED_THROW_UNKNOWN, "failed",
            RunVerdict.TIMED_OUT, "cancelled",
            RunVerdict.CANCELLED, "cancelled",
            RunVerdict.CANCELLED_CAUSE_UNKNOWN, "cancelled",
            RunVerdict.UNFINISHED, "unknown");
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(good(1, "good"));
    scopes.add(ended(2, AWAIT_ALL, null, true));
    scopes.add(ended(3, "Joiner.allUntil", null, true));
    scopes.add(ended(4, "com.acme.Mine", null, true));
    scopes.add(ended(5, AWAIT_ALL, ScopeCancelledEvent.CAUSE_TIMEOUT, false));
    scopes.add(ended(6, AWAIT_ALL, ScopeCancelledEvent.CAUSE_CLOSE, false));
    scopes.add(ended(7, AWAIT_ALL, "new-cause", false));
    scopes.add(unclosed(8, "open"));
    var model = new TraceModel(scopes);
    var runs = Run.of(model);
    var links = between(render(model), "<nav", "</nav>").split("<a ", -1);
    var seen = new HashSet<RunVerdict>();
    for (int i = 0; i < runs.size(); i++) {
      var verdict = RunVerdict.of(runs.get(i), runs.get(i).root());
      seen.add(verdict);
      assertThat(links[i + 1])
          .as(verdict.name())
          .startsWith("href=\"#run-" + (i + 1) + "\" class=\"" + css.get(verdict) + "\"");
    }
    assertThat(seen).containsExactlyInAnyOrder(RunVerdict.values());
  }

  private static ScopeRecord ended(long id, String joiner, String cause, boolean fails) {
    int at = (int) id * 1000;
    var task =
        fails ? failed(1, "a", at, at + 5) : task(1, "a", at, at + 9, new TaskOutcome.Cancelled());
    return new ScopeRecord(
        id,
        "e" + id,
        "main",
        1L,
        T0.plusMillis(at),
        T0.plusMillis(at + 10),
        List.of(task),
        null,
        cause == null ? null : T0.plusMillis(at + 8),
        cause == null ? null : 1L,
        joiner,
        cause,
        null);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        "v0.1.0-nested-failed-cancelled; 2 scope(s) | 1 success · 1 failed | median: 3.87ms"
            + " | wall: 7.85ms",
        "v0.6.0-contract; 4 scope(s) | 2 success · 1 failed | median: 5.26ms | wall: 23.27ms",
        "v0.7.0-cancelled; 3 scope(s) | 1 success · 1 failed · 1 cancelled | median: 731.21µs"
            + " | wall: 11.96ms",
        "v0.7.0-joiners; 11 scope(s) | 11 success | median: 119.13µs | p95: 6.05ms"
            + " | wall: 11.80ms",
        "v0.7.0-repeated; 6 scope(s) | 5 success · 1 failed | median: 355.15µs | p95: 7.01ms"
            + " | wall: 11.57ms",
        "v0.8.0-join-outcome; 8 scope(s) | 2 success · 4 failed · 1 cancelled | median: 9.47ms"
            + " | p95: 24.60ms | wall: 87.18ms"
      })
  void theSummaryLineOfARecording(String recording, String expected) throws Exception {
    var jfr = TestRecordings.resource("recordings/" + recording + ".jfr");
    assertThat(summary(JfrParser.parse(jfr))).isEqualTo(expected);
  }

  @Test
  void theSummaryLineIsTodays() {
    // two scopes with one id, of which only the first is a run; both are in the line
    assertThat(summary(model(good(1, "a"), good(2, "b"), good(2, "again"))))
        .isEqualTo("3 scope(s) | 3 success | median: 50.00ms | wall: 1.050s");
    // a scope on a parent loop is in no run, but takes its time on the wall
    var loop = scope(8, "loop", 0, 90_000, new ScopeRecord.ParentRef(8, "loop", 1));
    assertThat(summary(model(good(1, "a"), good(2, "b"), loop)))
        .isEqualTo("2 scope(s) | 2 success | median: 50.00ms | wall: 90.000s");
    // a scope whose parent is not in the recording is a root of its own
    var orphan = scope(3, "orphan", 3000, 3900, new ScopeRecord.ParentRef(99, "gone", 1));
    assertThat(summary(model(good(1, "a"), good(2, "b"), orphan)))
        .isEqualTo("3 scope(s) | 2 success | median: 50.00ms | wall: 2.900s");
  }

  /** The summary line as text. */
  private static String summary(TraceModel model) {
    return plain(between(render(model), "<p class=\"summary\">", "</p>"));
  }

  private static String plain(String html) {
    return html.replaceAll("<[^>]*>", "").replace("&nbsp;", " ").replaceAll("\\s+", " ").strip();
  }

  @Test
  void theRecordingNoticeIsShown() {
    var model = HtmlRendererTest.modelWithEveryCountNonZero();
    var notice = new StringBuilder();
    ReportSummary.renderRecordingNotice(notice, model.missingEvents());
    assertThat(notice).isNotEmpty();
    assertThat(render(model)).contains("</h1>\n" + notice);
    assertThat(render(goodRuns(2))).doesNotContain("recording-notice");
  }

  @Test
  void theArrowheadsAndTheHatchingAreWrittenOnceWhereNothingHidesThem() {
    var html = render(goodRuns(3));
    var top = between(html, "<body>", "<h1>");
    for (var defs : List.of(CauseDiagram.DEFS, RunTimeline.DEFS)) {
      assertThat(count(html, defs)).isEqualTo(1);
      assertThat(top).contains(defs);
    }
    assertThat(top.replace(CauseDiagram.DEFS, "").replace(RunTimeline.DEFS, "")).isBlank();
  }

  // ── without the script, and the first run ──────────────────────────────────

  @Test
  void onlyWhatNeedsTheScriptIsWrittenHidden() {
    var html = body(render(new TraceModel(failingRun(1, "order", 0))));
    var hidden =
        Pattern.compile("<([a-z]+)([^>]*)\\shidden(?:=\"\")?[\\s>]").matcher(html).results();
    assertThat(hidden.map(r -> r.group(1) + r.group(2)))
        .containsExactly("div class=\"player\"", "button type=\"button\" id=\"export-json\"");
    var player = between(html, "<div class=\"player\" hidden>", "</div>");
    inOrder(player, ">Back</button>", ">Next</button>", ">Show all</button>", "All 9 steps");
    assertThat(player).contains("aria-live=\"polite\"");
    assertThat(html).doesNotContain("class=\"later").doesNotContain("display:none");
  }

  @Test
  void aRunOfOneStepSaysSo() {
    var html = body(render(new TraceModel(List.of(unclosed(1, "open")))));

    assertThat(html).contains("<span aria-live=\"polite\">1 step</span>");
  }

  @Test
  void theFirstRunThatDidNotSucceedIsShown() {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(good(1, "a"));
    scopes.add(good(2, "b"));
    scopes.add(unclosed(3, "open"));
    scopes.addAll(failingRun(4, "order", 9000));
    assertThat(first(new TraceModel(scopes))).isEqualTo(3);
  }

  /** The verdict decides, not today's outcome of the scope: a task that failed is no problem. */
  @Test
  void anAnsweredRunIsNoProblem() {
    var answered = ended(1, "Joiner.anySuccessfulOrThrow", null, true);
    var tasks = List.of(answered.tasks().get(0), ok(2, "b", 1000, 1008));
    var root =
        new ScopeRecord(
            1L,
            "any",
            "main",
            1L,
            answered.openTime(),
            answered.closeTime(),
            tasks,
            null,
            null,
            null,
            answered.joiner());
    var failing = ended(2, AWAIT_ALL, null, true);
    assertThat(first(model(root, failing))).isEqualTo(2);
  }

  @Test
  void theFirstRunWhenAllSucceeded() {
    assertThat(first(goodRuns(3))).isEqualTo(1);
  }

  private static int first(TraceModel model) {
    var html = render(model);
    assertThat(count(body(html).replace(ReportScript.RUN_SCRIPT, ""), "data-first")).isEqualTo(1);
    var articles = articles(html);
    for (int i = 0; i < articles.size(); i++) {
      if (articles.get(i).split(">", 2)[0].contains(" data-first")) return i + 1;
    }
    throw new AssertionError("no first run");
  }

  // ── exact numbers ──────────────────────────────────────────────────────────

  private static final Pattern SCOPE =
      Pattern.compile(
          "<section[^>]*>\n<h2>(.*?)</h2>\n<div class=\"scope-meta\">(.*?)</div>\n"
              + "<table>\n<tr>(.*?)</tr>\n(.*?)</table>\n",
          Pattern.DOTALL);

  private static final String COLUMNS = "#; name; thread; fork offset; duration; outcome";

  /** The heading, the metadata line and the rows of every scope, as text, without the traces. */
  private static List<String> numbers(TraceModel model) {
    var lines = new ArrayList<String>();
    var html = render(model).replaceAll("(?s)<pre class=\"stack-trace-body\">.*?</pre>", "");
    SCOPE
        .matcher(html)
        .results()
        .forEach(
            m -> {
              lines.add(plain(m.group(1)));
              lines.add(plain(m.group(2)));
              assertThat(cells(m.group(3))).isEqualTo(COLUMNS);
              m.group(4).lines().map(RunPageTest::cells).forEach(lines::add);
            });
    return lines;
  }

  private static String cells(String row) {
    return plain(row.replaceAll("</t[dh]><t[dh]>", "; "));
  }

  @Test
  void everyNumberOfTodaysReportIsInThePage() throws Exception {
    var recorded = TestRecordings.resource("recordings/v0.7.0-cancelled.jfr");
    assertThat(numbers(JfrParser.parse(recorded)))
        .containsExactly(
            "fail-fast #",
            "thread: main | opened: 10:00:30.847 | duration: 9.95ms | tasks: 3"
                + " | cancelled: +7.46ms, closed 2.49ms later",
            "1; Fails; vt-38; +1.53ms; 4.91ms; failed: java.lang.IllegalStateException: fail-fast"
                + " failurestack trace",
            "2; Interrupted; vt-40; +4.11ms; 4.95ms; cancelled ← #1 stopped +1.60ms after cancel",
            "3; Stubborn; vt-41; +4.43ms; 4.84ms; success returned +1.81ms after cancel",
            "race #",
            "thread: main | opened: 10:00:30.857 | duration: 731.21µs | tasks: 2"
                + " | cancelled: +632.17µs, closed 99.04µs later",
            "1; Loser; vt-44; +325.50µs; 373.17µs; cancelled ← #2 stopped +66.50µs after cancel",
            "2; Winner; vt-45; +550.13µs; 38.71µs; success",
            "calm #",
            "thread: main | opened: 10:00:30.858 | duration: 578.42µs | tasks: 2",
            "1; Calm1; vt-46; +256.50µs; 46.21µs; success",
            "2; Calm2; vt-47; +511.63µs; 37.96µs; success ← critical path +549.58µs");

    String joiner = " | joiner: Joiner.awaitAllSuccessfulOrThrow";
    assertThat(numbers(new TraceModel(failingRun(1, "order", 0))))
        .containsExactly(
            "order #",
            "thread: main | opened: 10:00:00.000 | duration: 300.00ms | tasks: 4"
                + joiner
                + " | cancelled: +60.00ms, closed 240.00ms later",
            "1; prepare; worker-1; +1.00ms; 19.00ms; success",
            "2; pay; worker-2; +2.00ms; 58.00ms; failed: java.lang.Error: nostack trace ↳ payment",
            "3; ship; worker-3; +3.00ms; 257.00ms; cancelled ← #2 stopped +200.00ms after cancel"
                + " slow ↳ shipping",
            "4; late; worker-4; +61.00ms; —; —",
            "payment ↳ task 2 of order",
            "thread: main | opened: 10:00:00.010 | duration: 45.00ms | tasks: 2"
                + joiner
                + " | cancelled: +40.00ms, closed 5.00ms later",
            "1; fraud; worker-1; +1.00ms; 39.00ms; failed: java.lang.Error: nostack trace",
            "2; card; worker-2; +2.00ms; 40.00ms; cancelled ← #1 stopped +2.00ms after cancel",
            "shipping ↳ task 3 of order",
            "thread: main | opened: 10:00:00.011 | duration: 239.00ms | tasks: 1" + joiner,
            "1; label; worker-1; +1.00ms; 28.00ms; success ← critical path +29.00ms");
  }

  /** One task that opened two scopes: its row names the last. */
  @Test
  void aRowNamesTheLastScopeItsTaskOpened() {
    var parent = new ScopeRecord.ParentRef(1, "root", 1);
    var model =
        model(
            scope(1, "root", 0, 90, ok(1, "a", 1, 80)),
            scope(2, "one", 5, 10, parent),
            scope(3, "two", 15, 20, parent));
    assertThat(numbers(model))
        .contains("1; a; worker-1; +1.00ms; 79.00ms; success ← critical path +80.00ms ↳ two")
        .noneMatch(line -> line.contains("↳ one"));
  }

  /** Every scope and every task of every recording has its place, and no other has. */
  @Test
  void everyScopeAndTaskOfARecordingIsInTheExactNumbers() throws Exception {
    var models = recordings();
    assertThat(models).hasSizeGreaterThan(4);
    for (var model : models) {
      var lines = numbers(model);
      int tasks = 0;
      for (var scope : model.scopes()) {
        tasks += scope.tasks().size();
        var name = plain(ReportFormat.escape(scope.name()));
        assertThat(lines)
            .anyMatch(line -> line.startsWith(name + " "))
            .anyMatch(line -> line.contains(" | tasks: " + scope.tasks().size()));
        for (var task : scope.tasks()) {
          assertThat(ReportParts.tableRow(render(model), scope.scopeId(), task.taskId()))
              .contains("<td>" + task.taskId() + "</td>");
        }
      }
      assertThat(lines).hasSize(2 * model.scopes().size() + tasks);
    }
  }

  @Test
  void scopesAreNestedAsTodayAndTheRootHasTodaysAnchor() {
    var scopes = new ArrayList<ScopeRecord>();
    scopes.add(good(9, "first"));
    scopes.addAll(failingRun(1, "order", 0));
    var model = new TraceModel(scopes);
    var run = Run.of(model).get(1);
    var context = new SlowCancel.Context(null, SLOW);
    var names = Map.of(1L, Map.of(2L, "payment", 3L, "shipping"));

    var expected = new StringBuilder();
    for (var scope : run.scopes()) {
      boolean root = scope == run.root();
      if (!root) expected.append("<div class=\"child-scope\">\n");
      ScopeTables.scopeHeader(expected, scope, root ? "scope-1" : null);
      ScopeTables.taskTable(
          expected,
          scope,
          names.getOrDefault(scope.scopeId(), Map.of()),
          context,
          HtmlRenderer.cancellingTaskId(scope));
      expected.append("</section>\n");
      if (!root) expected.append("</div>\n");
    }
    assertThat(expected).contains("cancelled ← #2").contains("↳ payment");
    var article = articles(render(model)).get(1);
    assertThat(article.substring(article.indexOf("<details class=\"exact\">"))).contains(expected);
  }

  /** A scope's block holds the blocks of the scopes under it, and ends before its sibling's. */
  @Test
  void aThirdLevelIsInsideTheSecond() {
    var model =
        model(
            scope(1, "a", 0, 90, ok(1, "t", 1, 80), ok(2, "u", 1, 80)),
            scope(2, "b", 2, 70, new ScopeRecord.ParentRef(1, "a", 1), ok(1, "t", 3, 60)),
            scope(3, "c", 4, 50, new ScopeRecord.ParentRef(2, "b", 1), ok(1, "t", 5, 40)),
            scope(4, "d", 3, 70, new ScopeRecord.ParentRef(1, "a", 2), ok(1, "t", 4, 60)));
    var exact = render(model);
    exact = exact.substring(exact.indexOf("<details class=\"exact\">"));
    var shape = new StringBuilder();
    var tags =
        Pattern.compile("<div class=\"child-scope\">|<h2>([abcd])[ <]|</section>\n((?:</div>\n)*)");
    var m = tags.matcher(exact);
    while (m.find()) {
      if (m.group(1) != null) shape.append(m.group(1));
      else if (m.group(2) != null) shape.append(")".repeat(count(m.group(2), "</div>")));
      else shape.append('(');
    }
    // the last ) closes the block around all scopes of the run
    assertThat(shape).hasToString("a(b(c))(d))");
  }

  /** The patterns of {@code ReportRows} in the demos, which reads the gallery's reports. */
  @Test
  void theGallerysReaderFindsTheSameScopesAndRows() throws Exception {
    for (var model : recordings()) {
      var found = observe(render(model));
      assertThat(found.stream().map(s -> s.get(0).replaceAll(" <.*", "")).toList())
          .containsExactlyInAnyOrderElementsOf(
              model.scopes().stream().map(s -> ReportFormat.escape(s.name())).toList());
      assertThat(found.stream().flatMap(s -> s.stream().skip(1)))
          .hasSize(model.scopes().stream().mapToInt(s -> s.tasks().size()).sum());
    }
    var found = observe(render(new TraceModel(failingRun(1, "order", 0))));
    assertThat(found.stream().map(s -> s.stream().map(RunPageTest::plain).toList()).toList())
        .containsExactly(
            List.of(
                "order #",
                "prepare success",
                "pay failed: java.lang.Error: nostack traceat x ↳ payment",
                "ship cancelled ← #2 stopped +200.00ms after cancel slow ↳ shipping",
                "late —"),
            List.of(
                "payment ↳ task 2 of order",
                "fraud failed: java.lang.Error: nostack traceat x",
                "card cancelled ← #1 stopped +2.00ms after cancel"),
            List.of("shipping ↳ task 3 of order", "label success ← critical path +29.00ms"));
  }

  private static List<List<String>> observe(String html) {
    var section =
        Pattern.compile("<section[^>]*>\\s*<h2>(.*?)</h2>(.*?)</section>", Pattern.DOTALL);
    var row =
        Pattern.compile(
            "<tr[^>]*><td>\\d+</td><td>(.*?)</td><td>.*?</td><td>\\+.*?</td><td>.*?</td>"
                + "<td>(.*?)</td></tr>",
            Pattern.DOTALL);
    var scopes = new ArrayList<List<String>>();
    var m = section.matcher(html);
    while (m.find()) {
      var scope = new ArrayList<String>();
      scope.add(m.group(1));
      row.matcher(m.group(2)).results().forEach(r -> scope.add(r.group(1) + " " + r.group(2)));
      scopes.add(scope);
    }
    return scopes;
  }

  @Test
  void theOnlySectionsAreTheScopesAndTheRepeatedOnes() {
    var scopes = new ArrayList<>(failingRun(1, "order", 0));
    scopes.addAll(failingRun(4, "order", 1000));
    var html = render(new TraceModel(scopes));
    assertThat(count(html, "<section")).isEqualTo(7);
    assertThat(Pattern.compile("<section[^>]*>\\s*<h2>").matcher(html).results().count())
        .isEqualTo(6);
  }

  @Test
  void repeatedScopesStayReachable() throws Exception {
    var repeated = JfrParser.parse(TestRecordings.resource("recordings/v0.7.0-repeated.jfr"));
    var scopes = new ArrayList<>(failingRun(1, "order", 0));
    scopes.addAll(failingRun(4, "order", 1000));
    var models = new ArrayList<>(List.of(new TraceModel(scopes)));
    if (Run.of(repeated).size() <= RunPage.MAX_RUNS) models.add(repeated);
    for (var model : models) {
      var section = new StringBuilder();
      RepeatedScopesSection.render(section, RepeatedScopeStats.of(model));
      var html = render(model);
      assertThat(section).isNotEmpty();
      assertThat(html)
          .containsPattern(
              "<details[^>]*><summary>Repeated scopes</summary>\n"
                  + Pattern.quote(section.toString())
                  + "</details>")
          .doesNotContainPattern("<details[^>]*open[^>]*><summary>Repeated scopes")
          .contains(RepeatedScopesSection.STYLESHEET);
    }
    assertThat(render(goodRuns(2)))
        .doesNotContain("Repeated scopes")
        .doesNotContain(RepeatedScopesSection.STYLESHEET);
  }

  /** What the exact numbers are coloured with. */
  @Test
  void theClassesOfTheTablesAreDeclaredAsToday() {
    var css = between(render(new TraceModel(failingRun(1, "order", 0))), "<style>", "</style>");
    for (var rule :
        List.of(
            ".after-cancel { color: var(--muted); font-size: 0.75rem; margin-left: 0.3rem; }",
            ".slow-cancel { color: var(--failed-text); font-size: 0.75rem; font-weight: bold; margin-left: 0.3rem; }",
            ".critical-path-note { color: var(--critical-text); font-size: 0.75rem; margin-left: 0.3rem; }",
            ".nested-scope-ref { font-size: 0.75rem; color: var(--link); margin-left: 0.5rem; }",
            ".outcome-success   { color: var(--success-text); font-weight: bold; }",
            ".outcome-failed    { color: var(--failed-text); font-weight: bold; }",
            ".outcome-cancelled { color: var(--cancelled-text); font-weight: bold; }",
            ".outcome-unknown   { color: var(--unknown-text); }")) {
      assertThat(css.lines().map(String::strip).filter(rule::equals)).as(rule).hasSize(1);
      var selector = rule.substring(0, rule.indexOf('{'));
      assertThat(css.lines().map(String::strip).filter(l -> l.startsWith(selector)))
          .as(selector)
          .hasSize(1);
    }
  }

  // ── steps ──────────────────────────────────────────────────────────────────

  @Test
  void everyStepHasItsSentenceAndAButton() {
    var model = new TraceModel(failingRun(1, "order", 0));
    var parts = Parts.of(model, 1);
    var items = between(articles(render(model)).get(0), "<ol class=\"steps\"", "</ol>");
    var expected = new ArrayList<String>();
    for (var step : parts.steps()) {
      expected.add(
          "<li><button type=\"button\" class=\"tone-"
              + RunWords.tone(step).name().toLowerCase(Locale.ROOT)
              + "\" aria-label=\"Show step "
              + step.number()
              + "\">"
              + step.number()
              + "</button><span>"
              + parts.words().step(step)
              + "</span></li>\n");
    }
    assertThat(items).endsWith(">\n" + String.join("", expected));
    assertThat(parts.steps()).hasSize(9);
  }

  @Test
  void aHundredStepsThenDetails() {
    // the open and the close are steps too
    var hundred = articles(render(model(manySteps(1, "many", 0, 98)))).get(0);
    assertThat(steps(hundred)).isEqualTo(100);
    assertThat(hundred).doesNotContain("more step");

    var one = articles(render(model(manySteps(1, "many", 0, 99)))).get(0);
    var rest = between(one, "<summary>1 more step</summary>", "</details>");
    assertThat(steps(one)).isEqualTo(101);
    assertThat(steps(rest)).isEqualTo(1);
    assertThat(rest).contains("start=\"101\"").contains("aria-label=\"Show step 101\"");
    assertThat(one).doesNotContainPattern("<details[^>]*open[^>]*><summary>1 more step");

    assertThat(render(model(manySteps(1, "many", 0, 120)))).contains("<summary>22 more steps<");
  }

  private static int steps(String html) {
    return count(html, "aria-label=\"Show step ");
  }

  @Test
  void aRunWithoutADiagramHasNoControls() {
    var html = render(model(good(1, "a"), manySteps(2, "many", 5000, 60)));
    var articles = articles(html);
    assertThat(articles.get(0)).contains("class=\"player\"").contains("class=\"cause\"");
    assertThat(articles.get(1))
        .contains("class=\"diagram-note\"")
        .contains("<ol class=\"steps\"")
        .doesNotContain("class=\"player\"")
        .doesNotContain("aria-live");
    // only next to a diagram do the steps have a place beside it
    assertThat(articles.get(0)).contains("<div class=\"story beside\">");
    assertThat(articles.get(1)).contains("<div class=\"story\">");
  }

  // ── ids ────────────────────────────────────────────────────────────────────

  @Test
  void onlyTasksCarryBothIds() {
    var model = new TraceModel(failingRun(1, "order", 0));
    var tags = Pattern.compile("<([a-z]+)\\b[^>]*>").matcher(body(render(model)));
    var seen = new HashMap<String, Integer>();
    while (tags.find()) {
      var tag = tags.group();
      if (!tag.contains(" data-scope-id=") || !tag.contains(" data-task-id=")) continue;
      var css = found(Pattern.compile("class=\"([^\"]*)\""), tag);
      seen.merge(tags.group(1) + css, 1, Integer::sum);
    }
    assertThat(seen)
        .containsOnly(Map.entry("g[box]", 7), Map.entry("g[row task]", 7), Map.entry("tr[]", 7));
  }

  @Test
  void noIdOccursTwice() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 12; i++) scopes.addAll(failingRun(1 + 3 * i, "order", 1000 * i));
    var html = body(withoutTraceData(render(new TraceModel(scopes))));
    var expected =
        new ArrayList<>(
            List.of(
                "cause-opens",
                "cause-cancels",
                "cause-throws",
                "clock-hatch",
                "repeated-scopes",
                "trace-data",
                "export-json"));
    for (int n = 1; n <= 12; n++) expected.addAll(List.of("run-" + n, "scope-" + (n - 1)));
    assertThat(found(ID, html.replace(ReportScript.RUN_SCRIPT, "")))
        .containsExactlyInAnyOrderElementsOf(expected);
  }

  // ── policy and escaping ────────────────────────────────────────────────────

  @Test
  void thePolicyHoldsTheRunScriptsHash() throws Exception {
    var html = render(goodRuns(2));
    var embedded = html.substring(html.lastIndexOf("<script>") + 8, html.lastIndexOf("</script>"));
    assertThat(embedded).isEqualTo(ReportScript.RUN_SCRIPT);
    var hash =
        Base64.getEncoder()
            .encodeToString(
                MessageDigest.getInstance("SHA-256")
                    .digest(embedded.getBytes(StandardCharsets.UTF_8)));
    var policy =
        "<meta http-equiv=\"Content-Security-Policy\" content=\"script-src 'sha256-"
            + hash
            + "'\"/>\n";
    assertThat(count(html, "Content-Security-Policy")).isEqualTo(1);
    assertThat(html.indexOf(policy))
        .isBetween(
            html.indexOf("<head>"), Math.min(html.indexOf("<style"), html.indexOf("<script")));
  }

  @Test
  void noInlineHandlers() {
    var html = render(new TraceModel(failingRun(1, "order", 0)));
    assertThat(count(html, "<script")).isEqualTo(2);
    assertThat(html)
        .doesNotContainPattern("(?i)<[^>]*\\son[a-z]+\\s*=")
        .doesNotContain("javascript:");
    assertThat(ReportScript.RUN_SCRIPT)
        .doesNotContain("</script")
        .doesNotContain("<!--")
        .doesNotContain("innerHTML")
        .doesNotContain("document.write")
        .doesNotContain("eval(")
        .doesNotContain("Function(")
        .doesNotContain("stopPropagation")
        .doesNotContain("stopImmediatePropagation")
        .doesNotContain("smooth")
        .doesNotContain("history")
        .doesNotContainPattern(
            "location\\s*=[^=]|location\\.\\w+\\s*=[^=]|location\\.(assign|replace)");
  }

  /** The two addresses are links to the documentation and an XML namespace, which load nothing. */
  @Test
  void nothingIsLoadedFromOutsideTheFile() {
    var html = render(HtmlRendererTest.modelWithEveryCountNonZero());
    assertThat(html).doesNotContain("@import").doesNotContain(" src=").doesNotContain("<link");
    assertThat(found(Pattern.compile("url\\(([^)]*)\\)"), html)).allMatch(u -> u.startsWith("#"));
    assertThat(found(Pattern.compile("(https?://[^\"<\\s]*)"), html))
        .allMatch(u -> u.equals(AnalyzerMain.BUFFER_TUNING_URL));
  }

  @Test
  void theTraceIsEmbeddedAsToday() {
    var model = new TraceModel(failingRun(1, "order", 0));
    for (var slow : List.of(SLOW, Duration.ofMillis(500))) {
      assertThat(HtmlRendererEscapingTest.traceData(render(model, slow)))
          .isEqualTo(HtmlRenderer.embeddedJson(model, slow));
    }
  }

  /** The threshold reaches the tables: the task ran on for 200 ms. */
  @Test
  void theThresholdDecidesWhatIsSlow() {
    var model = new TraceModel(failingRun(1, "order", 0));
    var mark = "<span class=\"slow-cancel\">slow</span>";
    assertThat(render(model, Duration.ofMillis(199))).contains(mark);
    assertThat(render(model, Duration.ofMillis(200))).doesNotContain(mark);
  }

  @Test
  void everythingFromTheRecordingIsEscaped() {
    var evil = "<b>&\"'</b></script><script>alert(1)</script>";
    var site = new CallSite(evil, evil, 3);
    var failed =
        new TaskRecord(
            1,
            evil,
            evil,
            101,
            T0,
            T0.plusMillis(5),
            new TaskOutcome.Failed(evil, evil, evil),
            site);
    var stopped =
        new TaskRecord(2, evil, evil, 102, T0, T0.plusMillis(9), new TaskOutcome.Cancelled(), site);
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 0; i < 2; i++) {
      long id = 1 + 10L * i;
      scopes.add(
          new ScopeRecord(
              id,
              evil,
              evil,
              1L,
              T0,
              T0.plusMillis(20),
              List.of(failed, stopped),
              null,
              T0.plusMillis(6),
              1L,
              evil,
              evil,
              null));
      scopes.add(
          new ScopeRecord(
              id + 1,
              evil,
              evil,
              101L,
              T0.plusMillis(1),
              T0.plusMillis(4),
              List.of(stopped),
              new ScopeRecord.ParentRef(id, evil, 1),
              T0.plusMillis(3),
              1L,
              evil,
              evil,
              null));
    }
    // folded: seven equal ones, named by their call site
    var many =
        IntStream.rangeClosed(1, 7)
            .mapToObj(
                i ->
                    new TaskRecord(
                        i,
                        evil + i,
                        evil,
                        i,
                        T0,
                        T0.plusMillis(1),
                        new TaskOutcome.Success(),
                        site))
            .toList();
    scopes.add(new ScopeRecord(30L, evil, evil, 1L, T0, T0.plusMillis(9), many, null, null));
    var html = render(new TraceModel(scopes));

    assertThat(count(html, "<script")).isEqualTo(2);
    assertThat(count(html, "</script")).isEqualTo(2);
    assertThat(html).doesNotContain("<b>").doesNotContain("</b></script>").doesNotContain("&\"'");
    var escaped =
        "&lt;b&gt;&amp;&quot;'&lt;/b&gt;&lt;/script&gt;&lt;script&gt;alert(1)&lt;/script&gt;";
    assertThat(count(withoutTraceData(html), escaped)).isGreaterThan(30);
    // no tag holds one half-escaped: quotes in every tag are in pairs
    for (var tag :
        found(
            Pattern.compile("(<[a-z][^>]*>)"),
            withoutTraceData(body(html)).replace(ReportScript.RUN_SCRIPT, ""))) {
      assertThat(count(tag, "\"") % 2).as(tag).isZero();
    }
    assertThat(between(html, "<nav", "</nav>")).contains(escaped);
  }

  // ── agreement, missing events, old recordings, large runs ──────────────────

  @Test
  void allPartsNameTheSameCancellingTask() {
    var article = articles(render(new TraceModel(failingRun(1, "order", 0)))).get(0);
    assertThat(between(article, "<h2 class=\"headline\">", "</h2>")).contains("fraud");
    // the root's joiner cancelled task 3 after task 2
    assertThat(between(article, "<table>", "</table>"))
        .containsPattern("data-task-id=\"3\">.*cancelled ← #2");
    var diagram = between(article, "<div class=\"cause\"", "</div>");
    assertThat(diagram).contains("data-from=\"task:1:2\" data-to=\"task:1:3\"");
    assertThat(article).contains("<b class=\"task\">pay</b> failed, so the joiner of");
    // and the nested scope's cancelled its task 2 after task 1
    assertThat(diagram).contains("data-from=\"task:2:1\" data-to=\"task:2:2\"");
    var clock = between(article, "<details class=\"clock\"", "</details>");
    assertThat(clock).containsPattern("data-scope-id=\"2\" data-task-id=\"2\"[^\n]*cancelled ← #1");
    var nested = article.substring(article.indexOf("<div class=\"child-scope\">"));
    assertThat(nested).containsPattern("data-scope-id=\"2\" data-task-id=\"2\">.*cancelled ← #1");
  }

  /** Every recording with events taken out, one kind at a time. */
  @Test
  void missingEventsGiveNoExceptionAndNoNull() throws Exception {
    var models = new ArrayList<>(recordings());
    models.add(new TraceModel(failingRun(1, "order", 0)));
    for (var model : models) {
      for (var gone : List.of("nothing", "close", "completion", "fork", "cancel", "open")) {
        var cut = without(model, gone);
        if (Run.of(cut).isEmpty() || Run.of(cut).size() > RunPage.MAX_RUNS) continue;
        var html = withoutTraceData(render(cut));
        assertThat(body(html).replace(ReportScript.RUN_SCRIPT, ""))
            .as("without %s", gone)
            .doesNotContainPattern("\\bnull\\b")
            .doesNotContain("NaN");
      }
    }
  }

  /** {@code model} without the first event of one kind in each scope. */
  private static TraceModel without(TraceModel model, String gone) {
    var scopes = new ArrayList<ScopeRecord>();
    for (var s : model.scopes()) {
      if (gone.equals("open") && s.parent() == null && model.scopes().size() > 1) {
        if (s == model.scopes().get(0)) continue;
      }
      var tasks = new ArrayList<>(s.tasks());
      if (gone.equals("fork") && !tasks.isEmpty()) tasks.remove(0);
      if (gone.equals("completion") && !tasks.isEmpty()) {
        var t = tasks.get(0);
        tasks.set(
            0,
            new TaskRecord(
                t.taskId(),
                t.taskName(),
                t.threadName(),
                t.threadId(),
                t.forkTime(),
                null,
                null,
                t.callSite()));
      }
      boolean cancel = !gone.equals("cancel");
      scopes.add(
          new ScopeRecord(
              s.scopeId(),
              s.name(),
              s.ownerThreadName(),
              s.ownerThreadId(),
              s.openTime(),
              gone.equals("close") ? null : s.closeTime(),
              tasks,
              s.parent(),
              cancel ? s.cancelTime() : null,
              cancel ? s.cancelThreadId() : null,
              s.joiner(),
              cancel ? s.cancelCause() : null,
              s.timeout()));
    }
    return new TraceModel(scopes, model.leftOut(), model.recordingEnd());
  }

  @Test
  void theOldestRecordingsRender() throws Exception {
    for (var name : List.of("v0.1.0-nested-failed-cancelled", "v0.2.0-nested-and-failed")) {
      var jfr = TestRecordings.resource("recordings/" + name + ".jfr");
      var model = JfrParser.parse(jfr);
      assertThat(articles(render(model))).as(name).hasSameSizeAs(Run.of(model)).isNotEmpty();
    }
  }

  @Test
  @Timeout(30)
  void aThousandNestedScopesRender() {
    var scopes = new ArrayList<ScopeRecord>();
    for (int i = 1; i <= 1000; i++) {
      var parent = i == 1 ? null : new ScopeRecord.ParentRef(i - 1, "s", 1);
      scopes.add(scope(i, "s", i, 5000 - i, parent, ok(1, "t", i, 4999 - i)));
    }
    var html = render(new TraceModel(scopes));
    assertThat(count(html, "<div class=\"child-scope\">")).isEqualTo(999);
    assertThat(count(html, "<tr data-scope-id=")).isEqualTo(1000);
    assertThat(count(html, "<div")).isEqualTo(count(html, "</div>"));
  }

  @Test
  @Timeout(30)
  void fiveThousandTasksRenderWithEveryRow() {
    var tasks =
        IntStream.rangeClosed(1, 5000)
            .mapToObj(i -> i % 10 == 0 ? failed(i, "t", 1, i) : ok(i, "t", 1, i))
            .toArray(TaskRecord[]::new);
    var html = render(model(scope(1, "big", 0, 6000, tasks)));
    assertThat(count(html, "<tr data-scope-id=")).isEqualTo(5000);
    assertThat(steps(html)).isEqualTo(502);
  }
}
