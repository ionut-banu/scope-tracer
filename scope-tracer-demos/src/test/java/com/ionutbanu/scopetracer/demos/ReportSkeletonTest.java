package com.ionutbanu.scopetracer.demos;

import static com.ionutbanu.scopetracer.demos.TestModels.cancelled;
import static com.ionutbanu.scopetracer.demos.TestModels.failure;
import static com.ionutbanu.scopetracer.demos.TestModels.model;
import static com.ionutbanu.scopetracer.demos.TestModels.ok;
import static com.ionutbanu.scopetracer.demos.TestModels.task;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.HtmlRenderer;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** What {@code GalleryMain --check} ignores and what it does not. */
class ReportSkeletonTest {

  private static String render(TraceModel model) {
    return HtmlRenderer.render(model);
  }

  private static boolean sameSkeleton(String a, String b) {
    return ReportSkeleton.firstDifference(a, b) == null;
  }

  @Test
  void aChangedDurationAndTimestampAreIgnored() {
    var fast = render(TestModels.simple(0, 10, 100));
    var slow = render(TestModels.simple(86_400_000, 10, 640));

    assertThat(fast).isNotEqualTo(slow);
    assertThat(sameSkeleton(fast, slow)).isTrue();
  }

  @Test
  void aChangedTickCountIsIgnored() {
    // 100 ms and 40 s scopes draw a different number of axis ticks.
    var short1 = render(TestModels.simple(0, 10, 100));
    var long1 = render(TestModels.simple(0, 10, 40_000));

    assertThat(long1.length()).isNotEqualTo(short1.length());
    assertThat(sameSkeleton(short1, long1)).isTrue();
  }

  @Test
  void aChangedThreadIdAndNameAreIgnored() {
    var a = render(TestModels.simple(0, 10, 100));
    var b = render(TestModels.simple(0, 4711, 100));

    assertThat(a).isNotEqualTo(b);
    assertThat(sameSkeleton(a, b)).isTrue();
  }

  /** A row's thread is masked whatever its name, not only its digits (#190). */
  @Test
  void aRowsThreadRenamedToAnotherNameIsIgnored() {
    var a = render(TestModels.simple(0, 10, 100));
    var b =
        a.replaceFirst(
            "(<tr[^>]*><td>\\d+</td><td>[^<]*</td><td>)[^<]*(</td>)", "$1ForkJoinPool-worker-Z$2");

    assertThat(b).isNotEqualTo(a).contains("ForkJoinPool-worker-Z");
    assertThat(sameSkeleton(a, b)).isTrue();
  }

  @Test
  void aJdkFrameInAStackTraceIsIgnored() {
    var withFrames =
        stackTraceReport(
            "java.lang.IllegalStateException: boom\n\tat app.Main.run(Main.java:12)\n"
                + "\tat java.base/java.lang.VirtualThread.run(VirtualThread.java:470)");
    var otherJdk =
        stackTraceReport(
            "java.lang.IllegalStateException: boom\n\tat app.Main.run(Main.java:12)\n"
                + "\tat java.base/java.lang.VirtualThread.run(VirtualThread.java:512)\n"
                + "\tat java.base/jdk.internal.misc.Foo.bar(Foo.java:9)");

    assertThat(withFrames).isNotEqualTo(otherJdk);
    assertThat(sameSkeleton(withFrames, otherJdk)).isTrue();
  }

  private static String stackTraceReport(String stackTrace) {
    var failed =
        new com.ionutbanu.scopetracer.analyzer.model.TaskOutcome.Failed(
            "java.lang.IllegalStateException", "boom", stackTrace);
    return render(model(TestModels.scope(1, "s", 0, 50, null, task(1, "a", 1, 0, 40, failed))));
  }

  @Test
  void aNoteThatMovedIsIgnoredOnlyForAScopeWhereItMayMove() {
    // Two tasks that end within a millisecond of each other: the amber note moves.
    var aLast = twoSucceeded(40, 41);
    var bLast = twoSucceeded(41, 40);

    assertThat(aLast).isNotEqualTo(bLast);
    assertThat(ReportSkeleton.firstDifference(aLast, bLast, true)).isNull();
    assertThat(ReportSkeleton.firstDifference(aLast, bLast, false)).isNotNull();
  }

  @Test
  void aDifferentNoteDeltaIsIgnored() {
    assertThat(sameSkeleton(twoSucceeded(40, 100), twoSucceeded(45, 130))).isTrue();
  }

  @Test
  void aReportThatLosesTheCriticalPathNoteIsDetectedWhereverItMayMove() {
    var with = twoSucceeded(40, 100);
    var without = with.replaceAll(" ?<span class=\"critical-path-note\">.*?</span>", "");

    assertThat(with).isNotEqualTo(without);
    assertThat(ReportSkeleton.firstDifference(with, without, false)).isNotNull();
    assertThat(ReportSkeleton.firstDifference(with, without, true)).isNotNull();
  }

  @Test
  void aRendererThatNoLongerWritesTheNoteIsDetected() {
    // what a change to HtmlRenderer that dropped the note would produce
    var rendered = twoSucceeded(40, 100);
    var dropped =
        rendered.replaceAll("critical-path-note", "removed").replaceAll("← critical path", "");

    assertThat(sameSkeleton(rendered, dropped)).isFalse();
  }

  private static String twoSucceeded(long aEnd, long bEnd) {
    return render(
        model(
            TestModels.scope(
                1,
                "s",
                0,
                50,
                null,
                task(1, "a", 1, 0, aEnd, ok()),
                task(2, "b", 2, 0, bEnd, ok()))));
  }

  @Test
  void aChangedTaskNameIsDetected() {
    var original = render(TestModels.simple(0, 10, 100));
    var renamed = original.replace("<td>a</td>", "<td>renamed</td>");

    assertThat(sameSkeleton(original, renamed)).isFalse();
    assertThat(ReportSkeleton.firstDifference(original, renamed)).contains("renamed");
  }

  @Test
  void aChangedOutcomeClassIsDetected() {
    var original = render(TestModels.simple(0, 10, 100));
    var changed = original.replaceFirst("outcome-success\">success", "outcome-failed\">success");

    assertThat(sameSkeleton(original, changed)).isFalse();
  }

  @Test
  void aDeletedRowIsDetected() {
    var original = render(TestModels.simple(0, 10, 100));
    int row = original.lastIndexOf("<tr", original.indexOf("><td>2</td>"));
    var withoutRow =
        original.substring(0, row) + original.substring(original.indexOf("</tr>", row) + 6);

    assertThat(sameSkeleton(original, withoutRow)).isFalse();
  }

  @Test
  void aChangedCssClassIsDetected() {
    var original = render(TestModels.simple(0, 10, 100));
    var changed =
        original.replace("critical-path-note", "critical-note").replace("scope-meta", "scope-info");

    assertThat(sameSkeleton(original, changed)).isFalse();
  }

  @Test
  void siblingChildScopesAreComparedWhateverTheirOrder() {
    var parentRef = new ScopeRecord.ParentRef(1, "root", 1);
    var parentRef2 = new ScopeRecord.ParentRef(1, "root", 2);
    TaskRecord first = task(1, "left", 1, 0, 50, ok());
    TaskRecord second = task(2, "right", 2, 0, 50, ok());
    var ab =
        model(
            TestModels.scope(1, "root", 0, 60, null, first, second),
            TestModels.scope(2, "child-a", 1, 40, parentRef, task(1, "x", 3, 1, 30, ok())),
            TestModels.scope(3, "child-b", 2, 40, parentRef2, task(1, "y", 4, 2, 30, ok())));
    var ba =
        model(
            TestModels.scope(1, "root", 0, 60, null, first, second),
            TestModels.scope(3, "child-b", 1, 40, parentRef2, task(1, "y", 4, 1, 30, ok())),
            TestModels.scope(2, "child-a", 2, 40, parentRef, task(1, "x", 3, 2, 30, ok())));

    assertThat(render(ab)).isNotEqualTo(render(ba));
    assertThat(sameSkeleton(render(ab), render(ba))).isTrue();
  }

  @Test
  void aCancelledTaskThatBecomesASuccessIsDetected() {
    var a =
        render(model(TestModels.scope(1, "s", 0, 50, null, task(1, "a", 1, 0, 40, cancelled()))));
    var b = render(model(TestModels.scope(1, "s", 0, 50, null, task(1, "a", 1, 0, 40, ok()))));

    assertThat(sameSkeleton(a, b)).isFalse();
  }

  @Test
  void aFailureWithAnotherExceptionIsDetected() {
    var a =
        render(
            model(TestModels.scope(1, "s", 0, 50, null, task(1, "a", 1, 0, 40, failure("boom")))));
    var b =
        render(
            model(TestModels.scope(1, "s", 0, 50, null, task(1, "a", 1, 0, 40, failure("bang")))));

    assertThat(sameSkeleton(a, b)).isFalse();
  }

  // ── the steps of a run ─────────────────────────────────────────────────────

  private static final Pattern STEP = Pattern.compile("<li><button .*?</li>\\n");

  private static List<String> steps(String html) {
    return STEP.matcher(html).results().map(MatchResult::group).toList();
  }

  /** {@code html} with {@code a} and {@code b}, each in it once, in each other's place. */
  private static String swap(String html, String a, String b) {
    assertThat(html).containsOnlyOnce(a).containsOnlyOnce(b);
    return html.replace(a, "\0").replace(b, a).replace("\0", b);
  }

  private static ScopeRecord twoTasks(long id, String name, long at) {
    return TestModels.scope(
        id,
        name,
        at,
        100,
        null,
        task(1, name + "-a", 1, at, 40, ok()),
        task(2, name + "-b", 2, at, 80, failure("boom")));
  }

  @Test
  void theStepsOfARunAreComparedWhateverTheirOrder() {
    var html = render(model(twoTasks(1, "one", 0)));
    var steps = steps(html);
    assertThat(steps).hasSize(3);

    var moved = swap(html, steps.get(0), steps.get(1));

    assertThat(sameSkeleton(html, moved)).isTrue();
  }

  @Test
  void aStepThatMovedBetweenTheFirstStepsAndTheOtherStepsIsIgnored() {
    var tasks =
        IntStream.rangeClosed(1, 110)
            .mapToObj(i -> task(i, "part-" + (char) ('a' + i % 26), i, 0, 10 + i, failure("boom")))
            .toArray(TaskRecord[]::new);
    var html = render(model(TestModels.scope(1, "s", 0, 200, null, tasks)));
    var steps = steps(html);
    int more = html.indexOf("<details class=\"more-steps\">");
    assertThat(html.indexOf(steps.get(98))).isLessThan(more);
    assertThat(html.indexOf(steps.get(105))).isGreaterThan(more);

    var moved = swap(html, steps.get(98), steps.get(105));

    assertThat(sameSkeleton(html, moved)).isTrue();
  }

  @Test
  void aStepWhoseSentenceChangedIsDetected() {
    var html = render(model(twoTasks(1, "one", 0)));
    var changed = html.replace("</b> throws ", "</b> ignores ");

    assertThat(changed).isNotEqualTo(html);
    assertDetectedWhereverTheNoteMayMove(html, changed);
  }

  @Test
  void anAddedStepIsDetected() {
    var html = render(model(twoTasks(1, "one", 0)));
    var step = steps(html).get(1);

    assertDetectedWhereverTheNoteMayMove(html, html.replace(step, step + step));
  }

  @Test
  void aRemovedStepIsDetected() {
    var html = render(model(twoTasks(1, "one", 0)));

    assertDetectedWhereverTheNoteMayMove(html, html.replace(steps(html).get(1), ""));
  }

  @Test
  void aStepThatMovedToAnotherRunIsDetected() {
    var html = render(model(twoTasks(1, "one", 0), twoTasks(2, "two", 1000)));
    var steps = steps(html);
    assertThat(steps).hasSize(6);
    assertThat(steps.get(1)).contains("one-b");
    assertThat(steps.get(4)).contains("two-b");

    assertDetectedWhereverTheNoteMayMove(html, swap(html, steps.get(1), steps.get(4)));
  }

  private static void assertDetectedWhereverTheNoteMayMove(String a, String b) {
    assertThat(ReportSkeleton.firstDifference(a, b, false)).isNotNull();
    assertThat(ReportSkeleton.firstDifference(a, b, true)).isNotNull();
  }

  // ── which task finished last ───────────────────────────────────────────────

  /** {@code html} with {@code from}, in it once, replaced. */
  private static String edit(String html, String from, String to) {
    assertThat(html).containsOnlyOnce(from);
    return html.replace(from, to);
  }

  private static void assertIgnoredOnlyWhereTheNoteMayMove(String a, String b) {
    assertThat(ReportSkeleton.firstDifference(a, b, false)).isNotNull();
    assertThat(ReportSkeleton.firstDifference(a, b, true)).isNull();
  }

  @Test
  void theTaskThatFinishedLastCountsOnlyWhereTheNoteMayNotMove() {
    var html = twoSucceeded(40, 41);

    assertIgnoredOnlyWhereTheNoteMayMove(
        html, edit(html, "b</b> finished last", "a</b> finished last"));
    assertIgnoredOnlyWhereTheNoteMayMove(
        html, edit(html, "b</b> finishes last", "a</b> finishes last"));
  }

  /** The step of an {@code anySuccessfulOrThrow} scope says "returns", not "finishes last". */
  @Test
  void theTaskThatReturnsAndSetTheTimeCountsOnlyWhereTheNoteMayNotMove() {
    var scope =
        new ScopeRecord(
            1,
            "s",
            "main",
            1,
            TestModels.T0,
            TestModels.T0.plusMillis(50),
            List.of(task(1, "a", 1, 0, 40, ok()), task(2, "b", 2, 0, 41, ok())),
            null,
            // cancelled by its joiner on the thread of b, which is then the one that set the time
            TestModels.T0.plusMillis(42),
            2L,
            "Joiner.anySuccessfulOrThrow",
            "joiner");
    var html = render(model(scope));

    assertIgnoredOnlyWhereTheNoteMayMove(
        html, edit(html, "\"task\">b</b> returns, 4", "\"task\">a</b> returns, 4"));
  }

  @Test
  void aSentenceAboutTheLastTaskThatIsGoneIsDetected() {
    var html = twoSucceeded(40, 41);

    assertDetectedWhereverTheNoteMayMove(
        html, edit(html, "</b> finished last", "</b> finished first"));
    assertDetectedWhereverTheNoteMayMove(html, edit(html, "</b> finishes last", "</b> returns"));
  }

  @Test
  void aHeadlineAStateAndACancellingTaskAreComparedWhereTheNoteMayMove() {
    var scope =
        new ScopeRecord(
            1,
            "s",
            "main",
            1,
            TestModels.T0,
            TestModels.T0.plusMillis(100),
            List.of(
                task(1, "a", 11, 0, 40, failure("boom")),
                task(2, "b", 12, 0, 41, cancelled()),
                task(3, "c", 13, 0, 20, ok())),
            null,
            TestModels.T0.plusMillis(40),
            11L,
            "Joiner.awaitAllSuccessfulOrThrow",
            "joiner");
    var html = render(model(scope));

    assertDetectedWhereverTheNoteMayMove(
        html,
        edit(html, "failed because <b class=\"task\">a<", "failed because <b class=\"task\">b<"));
    assertDetectedWhereverTheNoteMayMove(
        html,
        edit(html, "<span class=\"outcome-success\">success", "<span class=\"outcome-unknown\">—"));
    var step =
        steps(html).stream().filter(s -> s.contains("tone-cancel")).findFirst().orElseThrow();
    assertThat(step).contains("<b class=\"task\">a</b>");
    assertDetectedWhereverTheNoteMayMove(
        html,
        html.replace(step, step.replace("<b class=\"task\">a</b>", "<b class=\"task\">b</b>")));
  }
}
