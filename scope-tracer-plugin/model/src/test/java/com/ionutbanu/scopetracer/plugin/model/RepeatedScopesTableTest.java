package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The rows of the "Tasks" view's "Repeated scopes" block (#263), as plain strings. */
class RepeatedScopesTableTest {

  private static final long MS = 1_000_000L;

  private static PluginRepeatedTask task(
      String label, int runs, int succeeded, int failed, int critical) {
    return new PluginRepeatedTask(
        label,
        runs,
        failed,
        0,
        runs - succeeded - failed,
        new PluginPercentiles(succeeded, 2 * MS, null, null, 5 * MS),
        critical,
        null);
  }

  /** {@code order}: 3 instances, 1 failed, 2 with a critical path, two task rows. */
  private static PluginRepeatedScope order() {
    return new PluginRepeatedScope(
        "order",
        3,
        2,
        1,
        0,
        0,
        new PluginPercentiles(3, 50_500_000L, null, null, 1_500_000_000L),
        2,
        List.of(task("load", 3, 3, 0, 2), task("price", 3, 2, 1, 0)));
  }

  @Test
  void theColumnsAreInTheIssuesOrder() {
    assertThat(RepeatedScopesTable.COLUMNS)
        .containsExactly(
            "Scope / Task",
            "Runs",
            "Success",
            "Failed",
            "Cancelled",
            "Unfinished",
            "p50",
            "p95",
            "p99",
            "Max",
            "Critical Path");
  }

  @Test
  void theHeadingAndTheNoteAreTheReports() {
    assertThat(RepeatedScopesTable.HEADING).isEqualTo("Repeated scopes");
    assertThat(RepeatedScopesTable.NOTE)
        .isEqualTo(
            "These numbers describe the scopes in this recording and nothing else: a recording"
                + " made with the agent's sample.rate or a package filter holds only the scopes it"
                + " kept, so the numbers describe that sample.");
  }

  @Test
  void aGroupRowShowsItsCountsRatesPercentilesAndCriticalPathCount() {
    var row = RepeatedScopesTable.rows(List.of(order())).get(0);

    assertThat(row.group()).isTrue();
    assertThat(row.cells())
        .hasSize(RepeatedScopesTable.COLUMNS.size())
        .containsExactly(
            "order",
            "3",
            "2",
            "1 (33.3%)",
            "0 (0.0%)",
            "0",
            "50.50ms",
            "—",
            "—",
            "1.500s",
            "2 of 3");
    assertThat(row.tooltip())
        .isEqualTo("duration over 3 closed; 2 of 3 instances have a critical path");
  }

  @Test
  void taskRowsFollowTheirGroupIndentedInJsonOrder() {
    var rows = RepeatedScopesTable.rows(List.of(order()));

    assertThat(rows).hasSize(3);
    assertThat(rows.get(1).group()).isFalse();
    assertThat(rows.get(1).cells())
        .hasSize(RepeatedScopesTable.COLUMNS.size())
        .containsExactly(
            "    load", "3", "3", "0", "0", "0", "2.00ms", "—", "—", "5.00ms", "2 of 2 (100.0%)");
    assertThat(rows.get(2).cells())
        .containsExactly(
            "    price", "3", "2", "1", "0", "0", "2.00ms", "—", "—", "5.00ms", "0 of 2 (0.0%)");
    assertThat(rows.get(1).tooltip()).isNull();
  }

  @Test
  void groupsKeepTheirOrderAndEachIsFollowedByItsOwnRows() {
    var fetch =
        new PluginRepeatedScope(
            "order › fetch",
            3,
            3,
            0,
            0,
            0,
            new PluginPercentiles(3, MS, null, null, MS),
            3,
            List.of(task("get", 3, 3, 0, 3)));
    var zeta =
        new PluginRepeatedScope(
            "zeta", 2, 2, 0, 0, 0, new PluginPercentiles(2, MS, null, null, MS), 2, List.of());

    var rows = RepeatedScopesTable.rows(List.of(zeta, order(), fetch));

    assertThat(rows)
        .extracting(r -> r.cells().get(0))
        .containsExactly("zeta", "order", "    load", "    price", "order › fetch", "    get");
  }

  /** With no instance on a critical path, a task row's share is a dash, not a division by 0. */
  @Test
  void aGroupWithNoCriticalPathShowsADashForEveryTaskShare() {
    var group =
        new PluginRepeatedScope(
            "mirror",
            2,
            0,
            0,
            2,
            0,
            new PluginPercentiles(2, 10 * MS, null, null, 20 * MS),
            0,
            List.of(task("fast", 2, 2, 0, 0)));

    var rows = RepeatedScopesTable.rows(List.of(group));

    assertThat(rows.get(0).cells().get(4)).isEqualTo("2 (100.0%)");
    assertThat(rows.get(0).cells().get(10)).isEqualTo("0 of 2");
    assertThat(rows.get(1).cells().get(10)).isEqualTo("—");
  }

  /** {@code null} percentiles are dashes; {@code n} 0 is shown as 0. */
  @Test
  void nullPercentilesAreDashes() {
    var group =
        new PluginRepeatedScope(
            "open",
            2,
            0,
            0,
            0,
            2,
            new PluginPercentiles(0, null, null, null, null),
            0,
            List.of(
                new PluginRepeatedTask(
                    "a", 2, 0, 0, 2, new PluginPercentiles(0, null, null, null, null), 0, null)));

    var rows = RepeatedScopesTable.rows(List.of(group));

    assertThat(rows.get(0).cells().subList(6, 10)).containsOnly("—");
    assertThat(rows.get(0).tooltip()).startsWith("duration over 0 closed;");
    assertThat(rows.get(1).cells().get(2)).isEqualTo("0");
    assertThat(rows.get(1).cells().subList(6, 11)).containsOnly("—");
  }

  /** A p99 is shown when the analyzer gives one, as given. */
  @Test
  void everyPercentileTheAnalyzerGivesIsShown() {
    var group =
        new PluginRepeatedScope(
            "req",
            100,
            100,
            0,
            0,
            0,
            new PluginPercentiles(100, 50_500_000L, 95 * MS, 99 * MS, 100 * MS),
            100,
            List.of());

    assertThat(RepeatedScopesTable.rows(List.of(group)).get(0).cells().subList(6, 10))
        .containsExactly("50.50ms", "95.00ms", "99.00ms", "100.00ms");
  }

  /** The plugin computes no statistic: inconsistent numbers are shown exactly as given. */
  @Test
  void inconsistentNumbersAreShownAsGiven() {
    var group =
        new PluginRepeatedScope(
            "odd",
            2,
            7,
            5,
            0,
            9,
            new PluginPercentiles(1, 900 * MS, 3 * MS, null, 2 * MS),
            1,
            List.of(
                new PluginRepeatedTask(
                    "t", 1, 4, 0, 0, new PluginPercentiles(8, 2 * MS, null, null, MS), 3, null)));

    var rows = RepeatedScopesTable.rows(List.of(group));

    assertThat(rows.get(0).cells())
        .containsExactly(
            "odd",
            "2",
            "7",
            "5 (250.0%)",
            "0 (0.0%)",
            "9",
            "900.00ms",
            "3.00ms",
            "—",
            "2.00ms",
            "1 of 2");
    assertThat(rows.get(1).cells())
        .containsExactly(
            "    t", "1", "8", "4", "0", "0", "2.00ms", "—", "—", "1.00ms", "3 of 1 (300.0%)");
  }

  @ParameterizedTest
  @CsvSource({
    "0, 0ns",
    "999, 999ns",
    "1000, 1.00µs",
    "999999, 1000.00µs",
    "1000000, 1.00ms",
    "50500000, 50.50ms",
    "999999999, 1000.00ms",
    "1500000000, 1.500s"
  })
  void aDurationReadsAsTheReportWritesIt(long nanos, String text) {
    assertThat(RepeatedScopesTable.duration(nanos)).isEqualTo(text);
  }

  @Test
  void aNullDurationIsAnEmDash() {
    assertThat(RepeatedScopesTable.duration(null)).isEqualTo("—");
  }

  @ParameterizedTest
  @CsvSource({"0, 3, 0.0%", "1, 3, 33.3%", "2, 3, 66.7%", "3, 3, 100.0%", "1, 8, 12.5%"})
  void aPercentageHasOneDecimal(int part, int whole, String text) {
    assertThat(RepeatedScopesTable.percent(part, whole)).isEqualTo(text);
  }

  @Test
  void nullOrEmptyRepeatedScopesGiveNoRowsAndNoBlock() {
    assertThat(RepeatedScopesTable.rows(null)).isEmpty();
    assertThat(RepeatedScopesTable.rows(List.of())).isEmpty();
    assertThat(RepeatedScopesTable.shown(new PluginTraceModel(List.of(), null, null))).isFalse();
    assertThat(RepeatedScopesTable.shown(new PluginTraceModel(List.of(), null, List.of())))
        .isFalse();
    assertThat(RepeatedScopesTable.shown(new PluginTraceModel(List.of(), null, List.of(order()))))
        .isTrue();
  }

  /** A name beginning with {@code <html>} is kept as its literal text; the panel disables HTML. */
  @Test
  void anHtmlNameIsKeptAsLiteralText() {
    var group =
        new PluginRepeatedScope(
            "<html><b>x</b>",
            2,
            2,
            0,
            0,
            0,
            new PluginPercentiles(2, MS, null, null, MS),
            2,
            List.of(task("<html><i>t</i>", 2, 2, 0, 2)));

    var rows = RepeatedScopesTable.rows(List.of(group));

    assertThat(rows.get(0).cells().get(0)).isEqualTo("<html><b>x</b>");
    assertThat(rows.get(1).cells().get(0)).isEqualTo("    <html><i>t</i>");
  }

  /** A double-click goes to a task row's call site, exact; a group row and a bare row have none. */
  @Test
  void onlyATaskRowWithACallSiteHasOneToGoTo() {
    var site = CallSite.exact("com.acme.Checkout", "load", 12);
    var withSite =
        new PluginRepeatedTask(
            "load", 1, 0, 0, 0, new PluginPercentiles(1, MS, null, null, MS), 0, site);
    var bare =
        new PluginRepeatedTask(
            "x", 1, 0, 0, 0, new PluginPercentiles(1, MS, null, null, MS), 0, null);
    var group =
        new PluginRepeatedScope(
            "g",
            2,
            2,
            0,
            0,
            0,
            new PluginPercentiles(2, MS, null, null, MS),
            2,
            List.of(withSite, bare));

    var rows = RepeatedScopesTable.rows(List.of(group));

    assertThat(rows)
        .extracting(RepeatedScopesTable.Row::callSite)
        .containsExactly(null, site, null);
    assertThat(rows.get(1).callSite().exact()).isTrue();
  }
}
