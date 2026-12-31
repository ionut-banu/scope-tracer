package com.ionutbanu.scopetracer.plugin.model;

import static com.ionutbanu.scopetracer.plugin.model.Findings.PAYMENT;
import static com.ionutbanu.scopetracer.plugin.model.Findings.kind;
import static com.ionutbanu.scopetracer.plugin.model.Findings.model;
import static com.ionutbanu.scopetracer.plugin.model.Findings.runs;
import static com.ionutbanu.scopetracer.plugin.model.Findings.scope;
import static com.ionutbanu.scopetracer.plugin.model.Findings.task;
import static org.assertj.core.api.Assertions.assertThat;

import com.ionutbanu.scopetracer.plugin.model.PluginFinding.FailedButAnswered;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.FailedSameWay;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.HiddenFailure;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.HitDeadline;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.IgnoredCancel;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.IgnoredCancel.After;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.Slowest;
import com.ionutbanu.scopetracer.plugin.model.PluginFinding.Unfinished;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.plaf.basic.BasicHTML;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The rows, the line and the tab's name of "What to Look At" (#445). */
class FindingsTableTest {

  private static final String LABEL = "Workload#payment:66";
  private static final Map<String, Integer> ALL_FAILED = Map.of("failed", 40);
  private static final long MS = 1_000_000L;
  private static final String GO = " Double-click a row to go to its code.";

  // ---- the words of each finding

  static Stream<Arguments> words() {
    var boom = "java.lang.RuntimeException";
    return Stream.of(
        words(
            40,
            failed(3, LABEL, boom, "no"),
            "3 of 40 runs failed the same way: payment:66" + " threw RuntimeException: \"no\""),
        words(
            40,
            failed(1, LABEL, boom, "no"),
            "1 of 40 runs failed: payment:66 threw" + " RuntimeException: \"no\""),
        words(
            1,
            failed(1, LABEL, boom, "no"),
            "1 of 1 run failed: payment:66 threw" + " RuntimeException: \"no\""),
        words(
            2000,
            failed(1474, LABEL, boom, "no"),
            "1,474 of 2,000 runs failed the same way:"
                + " payment:66 threw RuntimeException: \"no\""),
        words(
            40,
            failed(3, LABEL, boom, null),
            "3 of 40 runs failed the same way: payment:66" + " threw RuntimeException"),
        words(
            40,
            failed(3, LABEL, boom, " "),
            "3 of 40 runs failed the same way: payment:66" + " threw RuntimeException"),
        words(
            40,
            failed(3, LABEL, null, null),
            "3 of 40 runs failed the same way: payment:66" + " threw an exception"),
        words(
            40,
            failed(3, LABEL, "", "no"),
            "3 of 40 runs failed the same way: payment:66" + " threw an exception: \"no\""),
        words(
            40,
            failed(3, LABEL, "a.B$Declined", null),
            "3 of 40 runs failed the same way:" + " payment:66 threw B$Declined"),
        words(
            40,
            failed(3, LABEL, "Unpackaged", null),
            "3 of 40 runs failed the same way:" + " payment:66 threw Unpackaged"),
        words(
            40,
            new FailedSameWay(runs(3), null, null, null, null),
            "3 of 40 runs failed with" + " no first failure that can be named"),
        words(
            1,
            new FailedSameWay(runs(1), null, null, null, null),
            "1 of 1 run failed with no" + " first failure that can be named"),
        words(
            40,
            ignored(4, new After(5 * MS, false), new After(237 * MS, false)),
            "payment:66 kept running after a cancel in 4 runs, up to 237.00ms"),
        words(
            40,
            ignored(1, new After(1_500 * MS, false)),
            "payment:66 kept running after a cancel in 1 run, up to 1.500s"),
        words(
            40,
            ignored(2, new After(237 * MS, true), new After(5 * MS, false)),
            "payment:66 kept running after a cancel in 2 runs, at least 237.00ms"),
        // the shorter one was still running, so the longest may be longer than 237 ms
        words(
            40,
            ignored(2, new After(237 * MS, false), new After(5 * MS, true)),
            "payment:66 kept running after a cancel in 2 runs, at least 237.00ms"),
        words(
            40,
            new HitDeadline(runs(7), 150 * MS, LABEL, PAYMENT, 9),
            "7 of 40 runs reached"
                + " the 150.00ms deadline; most often still running then: payment:66 (9 tasks)"),
        words(
            40,
            new HitDeadline(runs(1), 150 * MS, LABEL, PAYMENT, 1),
            "1 of 40 runs reached"
                + " the 150.00ms deadline; most often still running then: payment:66 (1 task)"),
        words(
            40,
            new HitDeadline(runs(7), 150 * MS, null, null, 0),
            "7 of 40 runs reached the" + " 150.00ms deadline"),
        words(40, new HitDeadline(runs(7), null, null, null, 0), "7 of 40 runs reached a deadline"),
        words(40, new HitDeadline(runs(7), 0L, null, null, 0), "7 of 40 runs reached a deadline"),
        words(
            40,
            new HitDeadline(runs(7), -1L, LABEL, PAYMENT, 1_474),
            "7 of 40 runs reached a"
                + " deadline; most often still running then: payment:66 (1,474 tasks)"),
        words(
            5,
            new HiddenFailure(runs(5), LABEL, PAYMENT),
            "payment:66 failed in 5 of 5 runs and" + " join() did not throw"),
        words(
            1,
            new HiddenFailure(runs(1), LABEL, PAYMENT),
            "payment:66 failed in 1 of 1 run and" + " join() did not throw"),
        words(40, new Unfinished(runs(2)), "2 of 40 runs are not shown finishing"),
        words(40, new Unfinished(runs(1)), "1 of 40 runs is not shown finishing"),
        words(1, new Unfinished(runs(1)), "1 of 1 run is not shown finishing"),
        words(
            40,
            new Slowest(runs(1), 302 * MS, LABEL, PAYMENT, 1),
            "The slowest run took over" + " 302.00ms; the time came down to payment:66 in it"),
        words(
            40,
            new Slowest(runs(1), 302 * MS, null, null, 0),
            "The slowest run took over" + " 302.00ms"),
        words(
            400,
            new Slowest(runs(19), 292 * MS, LABEL, PAYMENT, 19),
            "The 19 slowest runs took"
                + " over 292.00ms; in all 19 the time came down to payment:66"),
        words(
            400,
            new Slowest(runs(19), 292 * MS, LABEL, PAYMENT, 17),
            "The 19 slowest runs took"
                + " over 292.00ms; in 17 of them the time came down to payment:66"),
        words(
            400,
            new Slowest(runs(19), 292 * MS, null, null, 0),
            "The 19 slowest runs took over" + " 292.00ms"),
        words(
            400,
            new FailedButAnswered(runs(34)),
            "34 of 400 runs had a task fail and another" + " answer"),
        words(1, new FailedButAnswered(runs(1)), "1 of 1 run had a task fail and another answer"));
  }

  @ParameterizedTest(name = "{2}")
  @MethodSource("words")
  void everyFindingReadsAs(int runs, PluginFinding finding, String expected) {
    var row = onlyRow(model(kind("order", runs, Map.of("failed", runs), finding)));

    assertThat(row.cells()).startsWith("order", expected);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "3 | true  | 3 of 40 runs had a task fail the same way: payment:66 threw E: \"no\"",
        "1 | true  | 1 of 40 runs had a task fail: payment:66 threw E: \"no\"",
        "3 | false | 3 of 40 runs had a task fail, with no first failure that can be named"
      })
  void whereJoinMayNotHaveThrownTheRunsHadATaskFail(int n, boolean named, String expected) {
    var finding =
        named ? failed(n, LABEL, "a.E", "no") : new FailedSameWay(runs(n), null, null, null, null);
    var verdicts = Map.of("failed", 39, "failedThrowUnknown", 1);

    assertThat(onlyRow(model(kind("order", 40, verdicts, finding))).cells().get(1))
        .isEqualTo(expected);
  }

  @Test
  void theNumbersDoNotFollowTheDefaultLocale() {
    var before = Locale.getDefault();
    Locale.setDefault(Locale.GERMANY);
    try {
      var kind =
          kind("order", 2000, Map.of("failed", 2000), ignored(1474, new After(5 * MS, false)));

      assertThat(onlyRow(model(kind)).cells().get(1))
          .isEqualTo("payment:66 kept running after a cancel in 1,474 runs, up to 5.00ms");
    } finally {
      Locale.setDefault(before);
    }
  }

  // ---- order, colour, count, line

  @Test
  void problemsComeFirstAndOtherwiseTheOrderIsTheJsons() {
    var a =
        kind(
            "a",
            40,
            ALL_FAILED,
            new Slowest(runs(1), MS, null, null, 0),
            new FailedButAnswered(runs(1)),
            new Unfinished(runs(1)));
    var b =
        kind(
            "b",
            40,
            ALL_FAILED,
            new HiddenFailure(runs(1), LABEL, PAYMENT),
            new Slowest(runs(1), MS, null, null, 0),
            new HitDeadline(runs(1), null, null, null, 0));
    var table = FindingsTable.of(model(List.of(), a, b));

    assertThat(table.rows())
        .extracting(r -> r.cells().get(0) + ": " + r.cells().get(1) + " " + r.problem())
        .containsExactly(
            "a: 1 of 40 runs is not shown finishing true",
            "b: payment:66 failed in 1 of 40 runs and join() did not throw true",
            "b: 1 of 40 runs reached a deadline true",
            "a: The slowest run took over 1.00ms false",
            "a: 1 of 40 runs had a task fail and another answer false",
            "b: The slowest run took over 1.00ms false");
    assertThat(table.tabName()).isEqualTo("What to Look At (3)");
    assertThat(table.line()).isEqualTo("3 things to look at in 80 runs." + GO);
  }

  @Test
  void oneProblemInOneRunIsInTheSingular() {
    var table =
        FindingsTable.of(model(kind("a", 1, Map.of("unfinished", 1), new Unfinished(runs(1)))));

    assertThat(table.line()).isEqualTo("1 thing to look at in 1 run." + GO);
    assertThat(table.tabName()).isEqualTo("What to Look At (1)");
  }

  @Test
  void thereIsARowForEveryFindingAndTheCountsAreGrouped() {
    var findings = new PluginFinding[1_474];
    for (int i = 0; i < findings.length; i++) findings[i] = failed(1, LABEL, "E", "user " + i);
    var table = FindingsTable.of(model(kind("a", 1_474, Map.of("failed", 1_474), findings)));

    assertThat(table.rows()).hasSize(1_474);
    assertThat(table.tabName()).isEqualTo("What to Look At (1,474)");
    assertThat(table.line()).isEqualTo("1,474 things to look at in 1,474 runs." + GO);
  }

  @Test
  void whenEveryRunSucceededNothingWentWrong() {
    var quiet = kind("a", 60, Map.of("succeeded", 60));
    var slow = kind("b", 4, Map.of("succeeded", 4), new Slowest(runs(1), MS, null, null, 0));

    var withoutRows = FindingsTable.of(model(quiet));
    assertThat(withoutRows.line()).isEqualTo("Nothing went wrong in 60 runs.");
    assertThat(withoutRows.tabName()).isEqualTo("What to Look At");
    assertThat(withoutRows.rows()).isEmpty();
    var withRows = FindingsTable.of(model(List.of(), quiet, slow));
    assertThat(withRows.line()).isEqualTo("Nothing went wrong in 64 runs." + GO);
    assertThat(withRows.tabName()).isEqualTo("What to Look At");
    assertThat(FindingsTable.of(model(kind("a", 1, Map.of("succeeded", 1)))).line())
        .isEqualTo("Nothing went wrong in 1 run.");
  }

  @Test
  void runsThatDidNotSucceedAndMakeNoFindingAreSaid() {
    var cancelled = kind("a", 1_474, Map.of("succeeded", 1_471, "cancelled", 3));
    var slow = kind("b", 4, Map.of("succeeded", 4), new Slowest(runs(1), MS, null, null, 0));

    assertThat(FindingsTable.of(model(List.of(), cancelled)).line())
        .isEqualTo("No finding stands out, but 3 of 1,474 runs did not succeed.");
    assertThat(FindingsTable.of(model(List.of(), cancelled, slow)).line())
        .isEqualTo("No finding stands out, but 3 of 1,478 runs did not succeed." + GO);
    assertThat(FindingsTable.of(model(kind("a", 1, Map.of("cancelled", 1)))).line())
        .isEqualTo("No finding stands out, but 1 of 1 run did not succeed.");
  }

  @Test
  void withoutKindsTheTableIsEmptyAndTheLineSaysWhy() {
    var noScopes = FindingsTable.of(model(List.of()));
    var older = FindingsTable.of(new PluginTraceModel(List.of(scope(1, null))));

    assertThat(noScopes.line()).isEqualTo("No scopes found in this recording.");
    assertThat(older.line()).isEqualTo("This analyzer's output does not say what to look at.");
    assertThat(FindingsTable.NO_RECORDING.line())
        .isEqualTo("Open a recording to see what to look at.");
    assertThat(List.of(noScopes, older, FindingsTable.NO_RECORDING))
        .allSatisfy(
            table -> {
              assertThat(table.rows()).isEmpty();
              assertThat(table.tabName()).isEqualTo("What to Look At");
            });
  }

  // ---- names

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " "})
  void aBlankKindIsUnnamed(String key) {
    var row = onlyRow(model(kind(key, 1, Map.of(), new Unfinished(runs(1)))));

    assertThat(row.cells().get(0)).isEqualTo("(unnamed)");
    assertThat(row.tooltip()).contains("(unnamed)");
  }

  @ParameterizedTest
  @CsvSource({
    "Workload#payment:66, payment:66",
    "load user#1:2, load user#1:2",
    "Workload#payment, Workload#payment",
    "fetch-user, fetch-user",
    "(unnamed), (unnamed)"
  })
  void aDerivedLabelLosesItsClassAsOnThePage(String label, String shown) {
    assertThat(hidden(label, null).cells().get(1)).startsWith(shown + " failed in ");
  }

  @Test
  void severalNamesAtOneCallSiteReadAsTheCallSite() {
    var items = CallSite.exact("com.acme.Outer$Batch", "handle", 12);
    var noMethod = CallSite.exact("com.acme.Outer$Job", null, null);
    var noLine = CallSite.exact("com.acme.Outer$Batch", "handle", null);
    var scopes =
        List.of(
            scope(1, null, task(1, "item-1", items), task(2, "a", noMethod), task(3, "x", noLine)),
            scope(2, 1L, task(1, "item-2", items), task(2, "b", noMethod), task(3, "y", noLine)));

    assertThat(sentence(scopes, "item-1", items)).startsWith("handle:12 failed in ");
    assertThat(sentence(scopes, "a", noMethod)).startsWith("Outer$Job failed in ");
    assertThat(sentence(scopes, "x", noLine)).startsWith("handle failed in ");
  }

  @Test
  void oneNameAtACallSiteStaysWhateverIsForkedElsewhere() {
    var here = CallSite.exact("com.acme.Batch", "handle", 12);
    var scopes =
        List.of(
            scope(
                1,
                null,
                task(1, "item", here),
                task(2, "item", here),
                task(3, " ", here),
                task(4, null, here),
                task(5, "other", CallSite.exact("com.acme.Batch", "handle", 13)),
                task(6, "third", CallSite.exact("org.acme.Batch", "handle", 12)),
                task(7, "fourth", null)));

    assertThat(sentence(scopes, "item", here)).startsWith("item failed in ");
  }

  @Test
  void namesAreCutAtSixtyCodePoints() {
    var sixty = "\uD83D\uDE00".repeat(60);
    var longer = sixty + "x";
    var cut = "\uD83D\uDE00".repeat(59) + "…";

    var whole = onlyRow(model(kind(sixty, 1, Map.of(), new HiddenFailure(runs(1), sixty, null))));
    assertThat(whole.cells().get(0)).isEqualTo(sixty);
    assertThat(whole.cells().get(1)).startsWith(sixty + " failed");
    var row = onlyRow(model(kind(longer, 1, Map.of(), new HiddenFailure(runs(1), longer, null))));
    assertThat(row.cells().get(0)).isEqualTo(cut);
    assertThat(row.cells().get(1)).startsWith(cut + " failed");
    assertThat(row.tooltip()).containsSubsequence(longer, longer + " failed").doesNotContain("…");
  }

  @Test
  void lineBreaksBecomeSpaces() {
    var finding = failed(2, "a\r\nb", "x.E\n", "one\n\ntwo\u2028three");
    var row = onlyRow(model(kind("k\nind", 2, ALL_FAILED, finding)));

    assertThat(row.cells())
        .startsWith("k ind", "2 of 2 runs failed the same way: a b threw E : \"one two three\"");
    assertThat(row.tooltip()).doesNotContain("\n", "\r", "\u2028");
  }

  @Test
  void aLongMessageIsCutButNotInsideASurrogatePair() {
    var at200 = "m".repeat(200);
    assertThat(message(at200)).endsWith("\"" + at200 + "\"");
    assertThat(message(at200 + "x")).endsWith("\"" + at200 + "…\"");
    var pairAcross = "m".repeat(199) + "\uD83D\uDE00 and more";
    assertThat(message(pairAcross)).endsWith("\"" + "m".repeat(199) + "…\"");
  }

  @Test
  void theTooltipHoldsAtMostTwoThousandCharactersOfTheMessage() {
    var row = onlyRow(model(kind("a", 1, ALL_FAILED, failed(1, LABEL, "E", "m".repeat(2_001)))));
    var whole = onlyRow(model(kind("a", 1, ALL_FAILED, failed(1, LABEL, "E", "m".repeat(2_000)))));

    assertThat(row.tooltip()).contains("m".repeat(2_000) + "…").doesNotContain("m".repeat(2_001));
    assertThat(whole.tooltip()).contains("m".repeat(2_000)).doesNotContain("…");
  }

  // ---- text from the recording is never HTML

  @Test
  void hostileTextIsLiteralInTheCellsAndEscapedInTheTooltip() throws Exception {
    var hostile = "<html><img src=x>";
    var finding = new FailedSameWay(runs(1), hostile, null, "x.<i>&amp;", "\"</html><b>'&lt;");
    var row = onlyRow(model(kind(hostile, 1, ALL_FAILED, finding)));

    assertThat(row.cells())
        .startsWith(
            hostile, "1 of 1 run failed: " + hostile + " threw <i>&amp;: \"\"</html><b>'&lt;\"");
    var hidden =
        onlyRow(model(kind(hostile, 1, ALL_FAILED, new HiddenFailure(runs(1), hostile, null))));
    for (var r : List.of(row, hidden)) {
      assertThat(r.tooltip()).startsWith("<html>").endsWith("</html>");
      assertThat(r.tooltip().toLowerCase(Locale.ROOT)).doesNotContain("<img", "<i>");
      // what Swing makes of it is the text as it was
      var label = new JLabel(r.tooltip());
      var view = (javax.swing.text.View) label.getClientProperty(BasicHTML.propertyKey);
      assertThat(view).as("the tooltip is HTML").isNotNull();
      var document = view.getDocument();
      var text = document.getText(0, document.getLength());
      assertThat(text).contains(r.cells().get(0)).contains(r.cells().get(1));
    }
    // a cell is drawn with "html.disable"
    var renderer = new LiteralCellRenderer();
    var cell =
        renderer.getTableCellRendererComponent(
            new JTable(1, 1), hidden.cells().get(1), false, false, 0, 0);
    assertThat(((JLabel) cell).getClientProperty(BasicHTML.propertyKey)).isNull();
  }

  // ---- source and call site

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        "com.acme.Workload, payment, 66, Workload:66",
        "com.acme.Outer$Inner, run, 12, Outer$Inner:12",
        "com.acme.Outer$1, run, -, Outer$1",
        "Workload, -, -, Workload"
      })
  void theSourceIsTheClassAndTheLine(String cls, String method, Integer line, String shown) {
    var site = CallSite.exact(cls, method, line);
    var row = hidden("name", site);

    assertThat(row.cells().get(2)).isEqualTo(shown);
    assertThat(row.callSite()).isEqualTo(site);
  }

  @Test
  void withoutACallSiteTheLabelGivesOneAsInTasks() {
    var parsed = hidden("Workload#payment:66", null);
    assertThat(parsed.callSite()).isEqualTo(new CallSite("Workload", "payment", 66));
    assertThat(parsed.cells()).last().isEqualTo("Workload:66");
    var named = hidden("fetch-user", null);
    assertThat(named.callSite()).isNull();
    assertThat(named.cells()).last().isEqualTo("");
    var none = onlyRow(model(kind("a", 1, Map.of(), new Unfinished(runs(1)))));
    assertThat(none.callSite()).isNull();
    assertThat(none.cells()).last().isEqualTo("");
  }

  // ---- runs

  @Test
  void aRowHasTheNumbersOfItsRunsInTheFindingsOrder() {
    var scopes = List.of(scope(50, null), scope(51, 50L), scope(7, null), scope(9, null));
    var kind = kind("a", 3, Map.of(), new Slowest(List.of(9L, 50L, 99L), MS, null, null, 0));
    var row = onlyRow(model(scopes, kind));

    assertThat(row.runNumbers()).containsExactly(3, 1);
    assertThat(FindingsTable.canOpenRun(row, true)).isTrue();
    assertThat(FindingsTable.canOpenRun(row, false)).isFalse();
    assertThat(FindingsTable.canOpenRun(null, true)).isFalse();
    var unknown = onlyRow(model(scopes, kind("a", 1, Map.of(), new Unfinished(List.of(51L)))));
    assertThat(unknown.runNumbers()).isEmpty();
    assertThat(FindingsTable.canOpenRun(unknown, true)).isFalse();
  }

  // ---- the Swing model

  @Test
  void theTableModelIsReadOnlyAndReplacesItsRowsInOneChange() {
    var rows = FindingsTable.of(model(kind("a", 1, Map.of(), new Unfinished(runs(1))))).rows();
    var tableModel = new FindingsTableModel();
    var events = new ArrayList<Integer>();
    tableModel.addTableModelListener(e -> events.add(e.getType()));
    tableModel.setRows(rows);

    assertThat(events).hasSize(1);
    assertThat(List.of(0, 1, 2))
        .extracting(tableModel::getColumnName)
        .containsExactly("Kind of run", "What happened", "Source");
    assertThat(tableModel.getColumnCount()).isEqualTo(3);
    assertThat(tableModel.getRowCount()).isEqualTo(1);
    assertThat(tableModel.getValueAt(0, 1)).isEqualTo("1 of 1 run is not shown finishing");
    assertThat(tableModel.isCellEditable(0, 1)).isFalse();
    assertThat(tableModel.row(0)).isSameAs(rows.get(0));
    assertThat(tableModel.row(1)).isNull();
    assertThat(tableModel.row(-1)).isNull();
  }

  // ---- size

  @Test
  void manyRunsAndFindingsAreBuiltInTime() {
    int runs = 100_000;
    int perFinding = 10;
    var scopes = new ArrayList<PluginScopeRecord>(runs);
    var findings = new PluginFinding[runs / perFinding];
    for (int f = 0; f < findings.length; f++) {
      var site = CallSite.exact("com.acme.Workload", "payment", f);
      var ids = new ArrayList<Long>();
      for (int i = 0; i < perFinding; i++) {
        long id = (long) f * perFinding + i + 1;
        ids.add(id);
        scopes.add(scope(id, null, task(1, "item-" + id, site), task(2, "x", PAYMENT)));
      }
      findings[f] = new FailedSameWay(ids, "item-" + ids.get(0), site, "E", "user " + f);
    }
    var model = model(scopes, kind("a", runs, Map.of("failed", runs), findings));

    long start = System.nanoTime();
    var table = FindingsTable.of(model);
    var took = Duration.ofNanos(System.nanoTime() - start);

    assertThat(took).isLessThan(Duration.ofSeconds(10));
    assertThat(table.rows()).hasSize(10_000);
    var last = table.rows().get(9_999);
    assertThat(last.cells().get(1)).contains(": payment:9999 threw E: \"user 9999\"");
    assertThat(last.runNumbers()).startsWith(99_991).endsWith(100_000).hasSize(10);
  }

  // ---- helpers

  private static Arguments words(int runs, PluginFinding finding, String expected) {
    return Arguments.of(runs, finding, expected);
  }

  private static FailedSameWay failed(int n, String label, String type, String message) {
    return new FailedSameWay(runs(n), label, PAYMENT, type, message);
  }

  private static IgnoredCancel ignored(int n, After... after) {
    return new IgnoredCancel(runs(n), LABEL, PAYMENT, List.of(after));
  }

  private static FindingsTable.Row hidden(String label, CallSite site) {
    return onlyRow(model(kind("a", 1, Map.of(), new HiddenFailure(runs(1), label, site))));
  }

  private static String sentence(List<PluginScopeRecord> scopes, String label, CallSite site) {
    var kind = kind("a", 1, Map.of(), new HiddenFailure(runs(1), label, site));
    return onlyRow(model(scopes, kind)).cells().get(1);
  }

  private static String message(String message) {
    return onlyRow(model(kind("a", 1, ALL_FAILED, failed(1, LABEL, "E", message)))).cells().get(1);
  }

  private static FindingsTable.Row onlyRow(PluginTraceModel model) {
    assertThat(FindingsTable.of(model).rows()).hasSize(1);
    return FindingsTable.of(model).rows().get(0);
  }
}
