package com.ionutbanu.scopetracer.analyzer;

import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.count;
import static com.ionutbanu.scopetracer.analyzer.HtmlRendererEscapingTest.tableRow;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.analyzer.model.JoinFact;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord;
import com.ionutbanu.scopetracer.analyzer.model.ScopeRecord.ParentRef;
import com.ionutbanu.scopetracer.analyzer.model.TaskOutcome;
import com.ionutbanu.scopetracer.analyzer.model.TaskRecord;
import com.ionutbanu.scopetracer.analyzer.model.TraceModel;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The heading, the metadata line and the task table of a scope, in the exact numbers of a run, as
 * literal text (#443).
 */
class ScopeTablesTest {

  private static final Instant T0 = Instant.parse("2024-01-01T10:00:00.007Z");
  private static final String ALL = "Joiner.awaitAllSuccessfulOrThrow";
  private static final String ANY = "Joiner.anySuccessfulOrThrow";
  private static final String SEP = " &nbsp;|&nbsp; ";

  // ── models ─────────────────────────────────────────────────────────────────

  private static Instant ms(long n) {
    return T0.plusMillis(n);
  }

  private static TaskOutcome ok() {
    return new TaskOutcome.Success();
  }

  private static TaskOutcome cancelled() {
    return new TaskOutcome.Cancelled();
  }

  private static TaskOutcome failed(String stackTrace) {
    return new TaskOutcome.Failed("java.lang.IllegalStateException", "no", stackTrace);
  }

  /**
   * Task {@code id}, named {@code t<id>}, on the thread {@code w<id>} with the id {@code 10+id}.
   */
  private static TaskRecord task(long id, Instant fork, Instant end, TaskOutcome outcome) {
    return new TaskRecord(id, "t" + id, "w" + id, 10 + id, fork, end, outcome);
  }

  private static TaskRecord endless(long id, Instant fork) {
    return new TaskRecord(id, "t" + id, null, -1, fork, null, null);
  }

  /** A scope with everything that is not said here left out. */
  private record Scope(
      long id,
      String name,
      Instant close,
      ParentRef parent,
      Instant cancel,
      Long cancelThread,
      String joiner,
      String cause,
      Duration timeout,
      JoinFact join) {

    static Scope of(long id, String name) {
      return new Scope(id, name, ms(40), null, null, null, null, null, null, null);
    }

    Scope closed(Instant at) {
      return new Scope(id, name, at, parent, cancel, cancelThread, joiner, cause, timeout, join);
    }

    Scope under(long scopeId, String scopeName, long taskId) {
      var ref = new ParentRef(scopeId, scopeName, taskId);
      return new Scope(id, name, close, ref, cancel, cancelThread, joiner, cause, timeout, join);
    }

    Scope cancelled(Instant at, long thread, String because) {
      return new Scope(id, name, close, parent, at, thread, joiner, because, timeout, join);
    }

    Scope joiner(String called) {
      return new Scope(id, name, close, parent, cancel, cancelThread, called, cause, timeout, join);
    }

    Scope timeout(Duration of) {
      return new Scope(id, name, close, parent, cancel, cancelThread, joiner, cause, of, join);
    }

    Scope joined(JoinFact as) {
      return new Scope(id, name, close, parent, cancel, cancelThread, joiner, cause, timeout, as);
    }

    ScopeRecord with(TaskRecord... tasks) {
      return new ScopeRecord(
          id,
          name,
          "main",
          1L,
          T0,
          close,
          List.of(tasks),
          parent,
          cancel,
          cancelThread,
          joiner,
          cause,
          timeout,
          join);
    }
  }

  // ── reading a page ─────────────────────────────────────────────────────────

  /** The exact numbers of the first run of the page. */
  private static String exact(ScopeRecord... scopes) {
    return exact(new TraceModel(List.of(scopes)));
  }

  private static String exact(TraceModel model) {
    var html = HtmlRenderer.render(model);
    int start = html.indexOf("<details class=\"exact\">");
    assertThat(start).as("a run view").isNotNegative();
    return html.substring(start, html.indexOf("</article>", start));
  }

  private static List<String> found(String regex, String html) {
    return Pattern.compile(regex).matcher(html).results().map(r -> r.group(1)).toList();
  }

  private static List<String> headings(String html) {
    return found("(<section[^>]*>\n<h2>.*?</h2>)\n", html);
  }

  private static String meta(ScopeRecord scope) {
    var lines = found("<div class=\"scope-meta\">(.*?)</div>\n", exact(scope));
    assertThat(lines).hasSize(1);
    return lines.get(0);
  }

  // ── the heading ────────────────────────────────────────────────────────────

  @Test
  void aRootHasItsLinkAndANestedScopeWhatOpenedIt() {
    var html =
        exact(
            Scope.of(1, "order").with(task(1, ms(1), ms(9), ok()), task(2, ms(1), ms(30), ok())),
            Scope.of(2, "pay").under(1, "order", 2).with(task(1, ms(2), ms(20), ok())),
            Scope.of(3, "bank <b>").under(2, "pay", 1).with());

    assertThat(headings(html))
        .containsExactly(
            "<section id=\"scope-0\" data-scope=\"order\" data-outcome=\"success\">\n"
                + "<h2>order <a class=\"anchor-link\" href=\"#scope-0\""
                + " title=\"copy link to this scope\">#</a></h2>",
            "<section>\n<h2>pay <span class=\"parent-ref\">↳ task 2 of order</span></h2>",
            "<section>\n<h2>bank &lt;b&gt;"
                + " <span class=\"parent-ref\">↳ task 1 of pay</span></h2>");
  }

  /** Its parent is not in the recording, so it is a root, and still says what it was opened by. */
  @Test
  void aRootWithAMissingParentHasBoth() {
    var html =
        HtmlRenderer.render(
            new TraceModel(
                List.of(
                    Scope.of(1, "first").with(),
                    Scope.of(2, "<orphan>&\"").under(99, "<gone>", 7).with())));

    assertThat(headings(html).get(1))
        .isEqualTo(
            "<section id=\"scope-1\" data-scope=\"&lt;orphan&gt;&amp;&quot;\""
                + " data-outcome=\"incomplete\">\n<h2>&lt;orphan&gt;&amp;&quot;"
                + " <a class=\"anchor-link\" href=\"#scope-1\""
                + " title=\"copy link to this scope\">#</a>"
                + " <span class=\"parent-ref\">↳ task 7 of &lt;gone&gt;</span></h2>");
  }

  @Test
  void theOutcomeOfEachRoot() {
    var success = task(1, ms(1), ms(9), ok());
    var failure = task(2, ms(1), ms(9), failed(null));
    var stopped = task(3, ms(1), ms(9), cancelled());
    var html =
        HtmlRenderer.render(
            new TraceModel(
                List.of(
                    Scope.of(1, "all succeeded").with(success),
                    Scope.of(2, "one failed").with(success, failure, stopped),
                    Scope.of(3, "one cancelled").with(success, stopped),
                    Scope.of(4, "no end of a task").with(success, endless(2, ms(1))),
                    Scope.of(5, "not closed").closed(null).with(success),
                    Scope.of(6, "no tasks").with(),
                    Scope.of(7, "answered")
                        .joiner(ANY)
                        .cancelled(ms(9), 11, "joiner")
                        .with(success, failure, stopped),
                    Scope.of(8, "join threw")
                        .joined(new JoinFact("threw", "com.acme.Mine", false))
                        .with(success),
                    Scope.of(9, "deadline passed")
                        .joined(new JoinFact("returned", null, true))
                        .with(success),
                    Scope.of(10, "join interrupted")
                        .joined(new JoinFact("interrupted", null, false))
                        .with(success),
                    Scope.of(11, "a task never started")
                        .cancelled(ms(9), 11, "joiner")
                        .with(success, endless(2, ms(12))))));

    assertThat(found("(data-scope=\"[^\"]*\" data-outcome=\"[^\"]*\")", html))
        .containsExactly(
            "data-scope=\"all succeeded\" data-outcome=\"success\"",
            "data-scope=\"one failed\" data-outcome=\"failed\"",
            "data-scope=\"one cancelled\" data-outcome=\"cancelled\"",
            "data-scope=\"no end of a task\" data-outcome=\"incomplete\"",
            "data-scope=\"not closed\" data-outcome=\"incomplete\"",
            "data-scope=\"no tasks\" data-outcome=\"incomplete\"",
            "data-scope=\"answered\" data-outcome=\"success\"",
            "data-scope=\"join threw\" data-outcome=\"failed\"",
            "data-scope=\"deadline passed\" data-outcome=\"failed\"",
            "data-scope=\"join interrupted\" data-outcome=\"cancelled\"",
            "data-scope=\"a task never started\" data-outcome=\"cancelled\"");
  }

  // ── the metadata line ──────────────────────────────────────────────────────

  @Test
  void theMetadataLineHasItsPartsInOrder() {
    var scope =
        Scope.of(1, "s")
            .joiner(ALL)
            .timeout(Duration.ofMillis(15))
            .cancelled(ms(15), 1, "timeout")
            .with(task(1, ms(1), ms(20), cancelled()), task(2, ms(1), ms(9), ok()));

    assertThat(meta(scope))
        .isEqualTo(
            "thread: main &nbsp;|&nbsp; opened: 10:00:00.007 &nbsp;|&nbsp; duration: 40.00ms"
                + " &nbsp;|&nbsp; tasks: 2"
                + " &nbsp;|&nbsp; joiner: Joiner.awaitAllSuccessfulOrThrow"
                + " &nbsp;|&nbsp; timeout: 15.00ms"
                + " &nbsp;|&nbsp; cancelled: +15.00ms (timed out), closed 25.00ms later");
  }

  @Test
  void aPartWithoutItsValueIsLeftOut() {
    var always = "thread: main" + SEP + "opened: 10:00:00.007" + SEP + "duration: 40.00ms" + SEP;
    var bare = Scope.of(1, "s");

    assertThat(meta(bare.with())).isEqualTo(always + "tasks: 0");
    assertThat(meta(bare.joiner(ANY).with()))
        .isEqualTo(always + "tasks: 0" + SEP + "joiner: " + ANY);
    assertThat(meta(bare.timeout(Duration.ofSeconds(2)).with()))
        .isEqualTo(always + "tasks: 0" + SEP + "timeout: 2.000s");
    assertThat(meta(bare.cancelled(ms(15), 1, "joiner").with()))
        .isEqualTo(always + "tasks: 0" + SEP + "cancelled: +15.00ms, closed 25.00ms later");
    assertThat(meta(bare.cancelled(ms(15), 1, "close").with()))
        .isEqualTo(
            always
                + "tasks: 0"
                + SEP
                + "cancelled: +15.00ms (close() before join()), closed 25.00ms later");
  }

  @Test
  void anUnclosedScopeHasNoTimeOfItsClose() {
    var open = Scope.of(1, "s").closed(null);
    var start =
        "thread: main" + SEP + "opened: 10:00:00.007" + SEP + "duration: no close recorded" + SEP;

    assertThat(meta(open.with(endless(1, ms(1))))).isEqualTo(start + "tasks: 1");
    assertThat(meta(open.cancelled(ms(15), 1, "joiner").with(endless(1, ms(1)))))
        .isEqualTo(start + "tasks: 1" + SEP + "cancelled: +15.00ms");
  }

  @Test
  void aClosedScopeThatLastedNoTimeSaysSo() {
    var empty = Scope.of(1, "s").closed(ms(0));

    assertThat(meta(empty.with(endless(1, ms(1))))).contains(SEP + "duration: 0ns" + SEP);
  }

  @Test
  void theOwnerIsItsNameOrItsIdOrUnknown() {
    assertThat(meta(owned("o<w>ner", 9))).startsWith("thread: o&lt;w&gt;ner" + SEP);
    assertThat(meta(owned(" ", 9))).startsWith("thread: vt-9" + SEP);
    assertThat(meta(owned(null, -1))).startsWith("thread: &lt;unknown&gt;" + SEP);
  }

  private static ScopeRecord owned(String threadName, long threadId) {
    return new ScopeRecord(1L, "s", threadName, threadId, T0, ms(40), List.of(), null);
  }

  // ── the table ──────────────────────────────────────────────────────────────

  @Test
  void aTableInFull() {
    var html =
        exact(
            Scope.of(5, "order").with(task(1, ms(1), ms(9), ok()), task(2, ms(2), ms(30), ok())),
            Scope.of(6, "pay <b>").under(5, "order", 1).with());

    assertThat(html)
        .contains(
            """
            <table>
            <tr><th>#</th><th>name</th><th>thread</th><th>fork offset</th><th>duration</th><th>outcome</th></tr>
            <tr data-scope-id="5" data-task-id="1"><td>1</td><td>t1</td><td>w1</td><td>+1.00ms</td><td>8.00ms</td><td><span class="outcome-success">success</span> <span class="nested-scope-ref">↳ pay &lt;b&gt;</span></td></tr>
            <tr data-scope-id="5" data-task-id="2"><td>2</td><td>t2</td><td>w2</td><td>+2.00ms</td><td>28.00ms</td><td><span class="outcome-success">success</span> <span class="critical-path-note">← critical path +30.00ms</span></td></tr>
            </table>
            </section>
            """)
        // and that of a scope with no tasks
        .contains("<th>outcome</th></tr>\n</table>\n</section>\n");
  }

  @Test
  void aDurationIsInTheLargestUnitItReaches() {
    long[] nanos = {0, 999, 1_000, 999_994, 1_000_000, 999_994_999, 1_000_000_000, 61_500_000_000L};
    var tasks = new TaskRecord[nanos.length + 1];
    for (int i = 0; i < nanos.length; i++) {
      var fork = T0.plusNanos(nanos[i]);
      tasks[i] = task(i + 1, fork, fork.plusNanos(nanos[i]), ok());
    }
    tasks[nanos.length] = endless(nanos.length + 1, T0);
    var html = exact(Scope.of(1, "s").closed(ms(200_000)).with(tasks));

    assertThat(found("<td>\\+(.*?</td><td>.*?)</td>", html))
        .containsExactly(
            "0ns</td><td>0ns",
            "999ns</td><td>999ns",
            "1.00µs</td><td>1.00µs",
            "999.99µs</td><td>999.99µs",
            "1.00ms</td><td>1.00ms",
            "999.99ms</td><td>999.99ms",
            "1.000s</td><td>1.000s",
            "61.500s</td><td>61.500s",
            "0ns</td><td>—");
  }

  @Test
  void whatIsNotRecordedHasAPlaceholder() {
    var tasks =
        new TaskRecord[] {
          new TaskRecord(1, null, " ", 21, ms(1), ms(9), ok()),
          new TaskRecord(2, "  ", null, -1, ms(1), null, null),
          new TaskRecord(3, "a<b>", "w<b>", 23, ms(1), ms(9), ok())
        };
    var html = exact(Scope.of(1, "s").with(tasks));

    var none = "<span class=\"outcome-unknown\">—</span>";
    assertThat(tableRow(html, 1, 1)).contains("<td>1</td><td>" + none + "</td><td>vt-21</td>");
    assertThat(tableRow(html, 1, 2))
        .endsWith(
            "<td>2</td><td>"
                + none
                + "</td><td>&lt;unknown&gt;</td><td>+1.00ms</td><td>—</td><td>"
                + none
                + "</td>");
    assertThat(tableRow(html, 1, 3)).contains("<td>3</td><td>a&lt;b&gt;</td><td>w&lt;b&gt;</td>");
  }

  /** The cell after the duration, of a task forked at 1 ms in a scope cancelled at 15 ms. */
  private static String outcome(TaskRecord... tasks) {
    var scope = Scope.of(1, "s").closed(ms(900)).cancelled(ms(15), 11, "joiner").with(tasks);
    var row = tableRow(exact(scope), 1, tasks[tasks.length - 1].taskId());
    return row.substring(row.lastIndexOf("<td>") + "<td>".length(), row.lastIndexOf("</td>"));
  }

  @Test
  void aTaskThatRanOnAfterTheCancelSaysHowLongAndWhenItWasSlow() {
    var first = task(1, ms(1), ms(15), failed(null));
    var by = "<span class=\"outcome-cancelled\">cancelled ← #1</span>";
    var slow = " <span class=\"slow-cancel\">slow</span>";

    assertThat(outcome(first, task(2, ms(1), ms(17), cancelled())))
        .isEqualTo(by + " <span class=\"after-cancel\">stopped +2.00ms after cancel</span>");
    assertThat(outcome(first, task(2, ms(1), ms(115), cancelled())))
        .isEqualTo(by + " <span class=\"after-cancel\">stopped +100.00ms after cancel</span>");
    assertThat(outcome(first, task(2, ms(1), ms(116), cancelled())))
        .isEqualTo(
            by + " <span class=\"after-cancel\">stopped +101.00ms after cancel</span>" + slow);
    assertThat(outcome(first, task(2, ms(1), ms(20), ok())))
        .isEqualTo(
            "<span class=\"outcome-success\">success</span>"
                + " <span class=\"after-cancel\">returned +5.00ms after cancel</span>");
    assertThat(outcome(first, task(2, ms(1), ms(20), failed(null))))
        .isEqualTo(
            "<span class=\"outcome-failed\">failed: java.lang.IllegalStateException: no</span>"
                + " <span class=\"after-cancel\">threw +5.00ms after cancel</span>");
    // ended before the cancel, at it, and forked after it
    assertThat(outcome(first, task(2, ms(1), ms(14), cancelled())))
        .isEqualTo("<span class=\"outcome-cancelled\">cancelled</span>");
    assertThat(outcome(first, task(2, ms(1), ms(15), cancelled()))).isEqualTo(by);
    assertThat(outcome(first, task(2, ms(16), ms(20), ok())))
        .isEqualTo("<span class=\"outcome-success\">success</span>");
  }

  @Test
  void aTaskStillRunningAtTheEndOfTheRecordingHasALowerBound() {
    var scope = Scope.of(1, "s").closed(null).cancelled(ms(15), 1, "joiner");
    var tasks = List.of(scope.with(endless(1, ms(1))));

    assertThat(exact(new TraceModel(tasks, TraceModel.LeftOut.NONE, ms(115))))
        .contains(
            "<td>—</td><td><span class=\"outcome-unknown\">—</span> <span class=\"after-cancel\">"
                + "still running at least +100.00ms after cancel</span></td></tr>");
    assertThat(exact(new TraceModel(tasks, TraceModel.LeftOut.NONE, ms(116))))
        .contains(
            "still running at least +101.00ms after cancel</span>"
                + " <span class=\"slow-cancel\">slow</span></td></tr>");
  }

  @Test
  void theForkThatCancelledItsScopeNeverStarted() {
    var scope =
        Scope.of(1, "s")
            .cancelled(ms(15), 1, "joiner") // on the owner's thread
            .with(task(1, ms(1), ms(16), cancelled()), endless(2, ms(14)));
    var html = exact(scope);

    assertThat(tableRow(html, 1, 1)).contains(">cancelled ← #2</span>");
    assertThat(tableRow(html, 1, 2))
        .endsWith(
            "<td>&lt;unknown&gt;</td><td>+14.00ms</td><td>—</td><td><span class=\"outcome-unknown\">"
                + "never started: its fork cancelled the scope</span></td>");
  }

  @Test
  void onlyAScopeThatWaitedForAllItsTasksHasACriticalPath() {
    var tasks = new TaskRecord[] {task(1, ms(1), ms(20), ok()), task(2, ms(1), ms(30), ok())};
    var note = "<span class=\"critical-path-note\">";

    assertThat(count(exact(Scope.of(1, "s").with(tasks)), note)).isEqualTo(1);
    assertThat(exact(Scope.of(1, "s").closed(null).with(tasks))).doesNotContain(note);
    assertThat(exact(Scope.of(1, "s").cancelled(ms(35), 1, "joiner").with(tasks)))
        .doesNotContain(note);
    assertThat(exact(Scope.of(1, "s").with(tasks[0], task(2, ms(1), ms(30), failed(null)))))
        .doesNotContain(note);
  }

  // ── stack traces ───────────────────────────────────────────────────────────

  @Test
  void aStackTraceIsInAClosedBlockUnderItsFailedTask() {
    var trace =
        "java.lang.IllegalStateException: <b>&\"no\"\n\tat com.acme.Shop.pay(Shop.java:42)\n";
    var html =
        exact(
            Scope.of(1, "s")
                .with(task(1, ms(1), ms(9), failed(trace)), task(2, ms(1), ms(9), ok())));

    assertThat(tableRow(html, 1, 1))
        .endsWith(
            "<td><span class=\"outcome-failed\">failed: java.lang.IllegalStateException: no</span>"
                + "<details class=\"stack-trace\"><summary>stack trace</summary>"
                + "<pre class=\"stack-trace-body\">java.lang.IllegalStateException:"
                + " &lt;b&gt;&amp;&quot;no&quot;\n\tat com.acme.Shop.pay(Shop.java:42)\n"
                + "</pre></details></td>");
    assertThat(count(html, "<pre")).isEqualTo(1);
  }

  @Test
  void withoutAStackTraceThereIsNoBlock() {
    for (var none : new String[] {null, "", " \n "}) {
      assertThat(exact(Scope.of(1, "s").with(task(1, ms(1), ms(9), failed(none)))))
          .contains("IllegalStateException: no</span></td>")
          .doesNotContain("stack-trace", "<pre");
    }
  }
}
