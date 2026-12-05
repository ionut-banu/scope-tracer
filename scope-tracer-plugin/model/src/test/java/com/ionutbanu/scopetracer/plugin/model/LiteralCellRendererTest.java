package com.ionutbanu.scopetracer.plugin.model;

import static org.assertj.core.api.Assertions.assertThat;

import javax.swing.JLabel;
import javax.swing.JTable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The "Tasks" table shows names from the traced program as written (#275). */
class LiteralCellRendererTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "<html><b>x</b>",
        "<HTML><img src=\"http://example.invalid/x.png\">",
        "    #1 <html>task"
      })
  void aValueBeginningWithHtmlIsNotRenderedAsHtml(String value) {
    var renderer = new LiteralCellRenderer();
    var table = new JTable(1, 1);
    var cell = (JLabel) renderer.getTableCellRendererComponent(table, value, false, false, 0, 0);
    assertThat(cell.getText()).isEqualTo(value);
    assertThat(cell.getClientProperty("html.disable")).isEqualTo(Boolean.TRUE);
  }
}
