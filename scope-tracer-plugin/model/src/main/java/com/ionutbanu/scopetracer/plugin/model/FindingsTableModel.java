package com.ionutbanu.scopetracer.plugin.model;

import java.util.List;
import javax.swing.table.AbstractTableModel;

/**
 * The rows of a {@link FindingsTable} for a {@code JTable} (#445): read only, and all replaced in
 * one change, which also clears the table's selection. On the EDT.
 *
 * <pre>{@code
 * var model = new FindingsTableModel();
 * var table = new JTable(model);
 * model.setRows(findings.rows());
 * }</pre>
 */
public final class FindingsTableModel extends AbstractTableModel {

  private transient List<FindingsTable.Row> rows = List.of();

  /** Shows {@code rows} and nothing of what was shown before. */
  public void setRows(List<FindingsTable.Row> rows) {
    this.rows = rows;
    fireTableDataChanged();
  }

  /** The row at {@code index}, or {@code null} when there is none, as for no selection, -1. */
  public FindingsTable.Row row(int index) {
    return index < 0 || index >= rows.size() ? null : rows.get(index);
  }

  @Override
  public int getRowCount() {
    return rows.size();
  }

  @Override
  public int getColumnCount() {
    return FindingsTable.COLUMNS.size();
  }

  @Override
  public String getColumnName(int column) {
    return FindingsTable.COLUMNS.get(column);
  }

  @Override
  public Object getValueAt(int row, int column) {
    return rows.get(row).cells().get(column);
  }
}
